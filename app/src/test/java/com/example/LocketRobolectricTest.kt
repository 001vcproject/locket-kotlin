package com.example

import com.example.core.account.AccountRole
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.LocalMockBackend
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncEngine
import com.example.core.util.AppError
import com.example.core.util.JalaliDate
import com.example.modules.notebook.NotebookRepository
import com.example.modules.vault.TotpEngine
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import android.Manifest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocketRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `persian password wrapping and recovery key reset preserve data key`() {
        val dek = CryptoEngine.generateDek()
        val persianPw = "رمزـامنـمنـ۱۳۷۵!"
        val wrapped = CryptoEngine.wrapDekWithSecret(dek, persianPw, iterations = 5_000)
        val unwrapped = CryptoEngine.unwrapDekWithSecret(wrapped, persianPw).getOrNull()
        assertNotNull(unwrapped)
        assertArrayEquals(dek, unwrapped)
        assertNull(CryptoEngine.unwrapDekWithSecret(wrapped, "رمزـغلط").getOrNull())
    }

    @Test
    fun `local mock backend enforces first admin, single-use invite, revocation, and ciphertext-only sync`() = runTest {
        val tempDir: File = Files.createTempDirectory("locket_mock_test").toFile()
        try {
            val backend = LocalMockBackend(tempDir, kdfIterations = 2_000)

            // 1. First account automatically becomes MAIN_ADMIN without invite
            val reg1 = backend.register("admin@example.test", "رمزـقویـ۱۲۳۴", "سارا", null, "TestPhone")
            assertTrue(reg1.isOk)
            val (session1, recoveryKey) = reg1.getOrNull()!!
            assertEquals(AccountRole.MAIN_ADMIN, session1.profile.role)

            // 2. Second account without invite MUST fail
            val noInvite = backend.register("guest@example.test", "StrongPass99", "مهدی", null, "Phone2")
            assertEquals(AppError.InviteRequired, noInvite.errorOrNull())

            // 3. Admin issues single-use email-bound 30-day invite
            val inv = backend.createInvite(session1.profile.id, "guest@example.test").getOrNull()!!
            val reg2 = backend.register("guest@example.test", "StrongPass99", "مهدی", inv.plainCodeOnce, "Phone2")
            assertTrue(reg2.isOk)
            assertEquals(AccountRole.MEMBER, reg2.getOrNull()!!.first.profile.role)

            // 4. Reusing same invite fails
            val reuse = backend.register("other@example.test", "StrongPass99", "رضا", inv.plainCodeOnce, "Phone3")
            assertEquals(AppError.InviteInvalidOrExpired, reuse.errorOrNull())

            // 5. SyncEngine sends ONLY unreadable ciphertext to mock remote
            val sync = SyncEngine(backend, isCloudConfigured = false)
            val secretNote = "یادداشت فوق محرمانه 123456789 تومان"
            sync.enqueueEncrypted(
                PlainSyncRecord(session1.profile.id, "note", "11111111-1111-1111-1111-111111111111", secretNote, 1, 1000L),
                session1.dek, session1.deviceId
            )
            // Also inject a corrupt unreadable record to verify quarantine never stalls sync
            backend.pushBatch(
                session1.profile.id, session1.deviceId,
                listOf(
                    EncryptedEnvelope(
                        session1.profile.id, "vault", "22222222-2222-2222-2222-222222222222",
                        "CORRUPT_NOT_BASE64!!!", "AAAA", 1, 1001L, false, session1.deviceId
                    )
                )
            )
            val cycle = sync.syncOnce(session1.profile.id, session1.deviceId, session1.dek, isOnWifi = true, wifiOnly = true, force = true)
            assertEquals(1, cycle.pushedCount)
            assertEquals(1, cycle.quarantined.size)
            assertEquals(1, cycle.pulledRecords.size)
            assertEquals(secretNote, cycle.pulledRecords.first().jsonPayload)

            // Prove zero readable plaintext reached mock remote
            val rawRemote = backend.inspectRawStoredEnvelopes(session1.profile.id)
            assertTrue(rawRemote.none { it.ciphertextBase64.contains("محرمانه") || it.ciphertextBase64.contains("123456789") })

            // 6. Soft delete never resurrects older version
            val delWinner = LocalMockBackend.resolveDeterministicWinner(
                existing = rawRemote.first().copy(version = 2, deleted = true, updatedAt = 2000L),
                incoming = rawRemote.first().copy(version = 2, deleted = false, updatedAt = 3000L)
            )
            assertTrue(delWinner.deleted)

            // 7. Device revocation blocks access immediately
            backend.revokeDevice(session1.profile.id, session1.deviceId)
            val blocked = backend.pullSince(session1.profile.id, session1.deviceId, 0L)
            assertEquals(AppError.DeviceRevoked, blocked.errorOrNull())

            // 8. Recovery key reset unwraps and re-wraps DEK cleanly
            val recovered = backend.resetPasswordWithRecoveryKey("admin@example.test", recoveryKey, "NewPass12345")
            assertTrue(recovered.isOk)
            assertArrayEquals(session1.dek, recovered.getOrNull()!!.dek)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `encrypted backup strips forbidden secrets and previews accurately`() {
        val raw = JSONObject().apply {
            put("pin", "1234")
            put("deviceKey", "BAD")
            put("masterSyncKey", "BAD")
            put("rawSms", "SHOULD_BE_STRIPPED")
            put("notes", JSONArray().put(JSONObject().put("title", "Sample")))
        }
        val exported = EncryptedBackupManager.exportEncrypted(raw, "BackupPass123", "سارا", kdfIterations = 2_000).getOrNull()!!
        assertFalse(exported.contains("SHOULD_BE_STRIPPED"))
        assertFalse(exported.contains("Sample"))

        assertTrue(EncryptedBackupManager.decryptAndPreview(exported, "WrongPass").errorOrNull() != null)

        val preview = EncryptedBackupManager.decryptAndPreview(exported, "BackupPass123").getOrNull()!!
        assertEquals(1, preview.preview.noteCount)
        assertEquals("سارا", preview.preview.accountDisplayName)
        assertFalse(preview.payloadJson.has("pin"))
        assertFalse(preview.payloadJson.has("deviceKey"))
        assertFalse(preview.payloadJson.has("masterSyncKey"))
        assertFalse(preview.payloadJson.has("rawSms"))
    }

    @Test
    fun `otpauth uri parser extracts config and warns on malformed uri`() {
        val valid = TotpEngine.parseOtpAuthUri("otpauth://totp/Example:user@example.test?secret=GEZDGNBVGY3TQOJQ&issuer=Example&algorithm=SHA256&digits=6&period=30")
        assertTrue(valid.isOk)
        assertEquals("SHA256", valid.getOrNull()!!.algorithm.name)

        assertFalse(TotpEngine.parseOtpAuthUri("https://not-an-otpauth-link").isOk)
    }

    @Test
    fun `jalali installment schedule sums exactly to total rial`() {
        val schedule = NotebookRepository.buildExactInstallmentSchedule(10_000_003L, 3, JalaliDate(1404, 1, 31))
        assertEquals(3, schedule.size)
        assertEquals(10_000_003L, schedule.sumOf { it.amountRial })
        assertEquals(1404, schedule[1].year)
        assertEquals(2, schedule[1].month)
    }

    @Test
    fun `request permission launcher works on FragmentActivity with large request codes`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = controller.get()
        val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
        controller.start().resume()
        // Regression test for androidx.fragment 1.2.5 throwing "Can only use lower 16 bits for requestCode"
        androidx.core.app.ActivityCompat.requestPermissions(
            activity,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            0x0001_2345
        )
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        controller.destroy()
    }

    @Test
    fun `MainActivity launches into setup wizard without crashing`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithText("راه‌اندازی لاکت").assertExists()
        composeRule.onNodeWithText("اجازه اعلان").performClick()
        composeRule.waitForIdle()
    }
}
