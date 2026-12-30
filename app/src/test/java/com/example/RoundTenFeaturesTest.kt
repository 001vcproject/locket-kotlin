package com.example

import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.LocalMockBackend
import com.example.core.crypto.CryptoEngine
import com.example.core.data.AppSettingsStore
import com.example.core.data.AppThemeMode
import com.example.core.data.LocketDatabase
import com.example.core.data.LocketSettings
import com.example.core.data.VaultItemEntity
import com.example.core.notifications.LocketNotifications
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.modules.vault.TotpAlgorithm
import com.example.modules.vault.VaultCopyFormatter
import com.example.modules.vault.VaultHierarchyBuilder
import com.example.modules.vault.VaultItemKind
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoundTenFeaturesTest {

    private val accountId = "acc-round10-test"
    private val dek = CryptoEngine.generateDek()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun newDb(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    @Test
    fun newTransactionNotificationIsNoOpAndPostsNothing() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
        LocketNotifications.showSilentTransactionNotification(ctx, "tx-fake-001")
        assertTrue(
            "No phone notification should be posted for a new transaction",
            shadowOf(nm).allNotifications.isEmpty()
        )
    }

    @Test
    fun deviceSessionTracksFirstSeenAndRevokedDeviceLosesAccess() = runBlocking {
        val tempDir = File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "round10_mock_${System.nanoTime()}"
        )
        try {
            var now = 1_700_000_000_000L
            val backend = LocalMockBackend(tempDir, kdfIterations = 1_000, clockMillis = { now })
            val reg = backend.register(
                email = "owner@fake.test",
                password = "FakePassword123!",
                displayName = "تست",
                inviteCode = null,
                deviceName = "Primary Phone"
            ) as AppResult.Ok
            val session1 = reg.value.first
            val firstSeen1 = now

            now += 60_000L
            val signIn2 = backend.signIn(
                email = "owner@fake.test",
                password = "FakePassword123!",
                deviceName = "Secondary Phone"
            ) as AppResult.Ok
            val session2 = signIn2.value
            val firstSeen2 = now

            val devices = (backend.listDevices(session1.profile.id, session1.deviceId) as AppResult.Ok).value
            assertEquals(2, devices.size)
            val d1 = devices.first { it.id == session1.deviceId }
            val d2 = devices.first { it.id == session2.deviceId }
            assertEquals(firstSeen1, d1.firstSeenAt)
            assertEquals(firstSeen2, d2.firstSeenAt)
            assertTrue(d1.isCurrent)
            assertFalse(d2.isCurrent)

            // Reload from disk and verify firstSeenAt persisted cleanly
            val reloaded = LocalMockBackend(tempDir, kdfIterations = 1_000, clockMillis = { now })
            val reloadedDevices = (reloaded.listDevices(session1.profile.id, session1.deviceId) as AppResult.Ok).value
            assertEquals(firstSeen1, reloadedDevices.first { it.id == session1.deviceId }.firstSeenAt)
            assertEquals(firstSeen2, reloadedDevices.first { it.id == session2.deviceId }.firstSeenAt)

            // Revoke secondary phone -> pushBatchTyped & pullSinceSeq reject with DeviceRevoked
            reloaded.revokeDevice(session1.profile.id, session2.deviceId)
            assertTrue(reloaded.isDeviceRevoked(session1.profile.id, session2.deviceId))
            val pushRes = reloaded.pushBatchTyped(session1.profile.id, session2.deviceId, emptyList())
            assertTrue(pushRes is AppResult.Err && pushRes.error is AppError.DeviceRevoked)
            val pullRes = reloaded.pullSinceSeq(session1.profile.id, session2.deviceId, 0L, 50)
            assertTrue(pullRes is AppResult.Err && pullRes.error is AppError.DeviceRevoked)

            // Primary phone still works
            val okPull = reloaded.pullSinceSeq(session1.profile.id, session1.deviceId, 0L, 50)
            assertTrue(okPull is AppResult.Ok)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun settingsSyncRecordAppliesLwwWithoutTouchingLocalOnlyFields() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = AppSettingsStore(ctx)
        store.update {
            LocketSettings(
                hideAmounts = false,
                autoCategorySuggestions = true,
                detectInternalTransfers = true,
                quietHoursEnabled = true,
                themeMode = AppThemeMode.LIGHT,
                fingerprintEnabled = true,
                autoLockMinutes = 5,
                settingsSyncVersion = 2L,
                settingsSyncUpdatedAt = 1_000L
            )
        }

        val db = newDb()
        try {
            val applier = SyncRecordApplier(db, settingsStore = store)

            // Older version must be rejected
            val staleRecord = SyncRecordSerializer.fromSettings(
                accountId = accountId,
                settings = LocketSettings(
                    hideAmounts = true,
                    themeMode = AppThemeMode.DARK,
                    settingsSyncVersion = 1L,
                    settingsSyncUpdatedAt = 500L
                )
            )
            assertEquals(0, applier.applyPulledRecords(listOf(staleRecord)))
            assertFalse(store.settings.value.hideAmounts)
            assertEquals(AppThemeMode.LIGHT, store.settings.value.themeMode)

            // Newer version must be accepted while preserving device-local fields
            val newerRecord = SyncRecordSerializer.fromSettings(
                accountId = accountId,
                settings = LocketSettings(
                    hideAmounts = true,
                    autoCategorySuggestions = false,
                    detectInternalTransfers = false,
                    quietHoursEnabled = false,
                    themeMode = AppThemeMode.DARK,
                    settingsSyncVersion = 3L,
                    settingsSyncUpdatedAt = 2_000L
                )
            )
            assertEquals(1, applier.applyPulledRecords(listOf(newerRecord)))
            val after = store.settings.value
            assertTrue(after.hideAmounts)
            assertFalse(after.autoCategorySuggestions)
            assertFalse(after.detectInternalTransfers)
            assertFalse(after.quietHoursEnabled)
            assertEquals(AppThemeMode.DARK, after.themeMode)
            assertEquals(3L, after.settingsSyncVersion)
            assertEquals(2_000L, after.settingsSyncUpdatedAt)
            // Device-local fields untouched
            assertTrue(after.fingerprintEnabled)
            assertEquals(5, after.autoLockMinutes)
        } finally {
            db.close()
        }
    }

    @Test
    fun vaultMigrationFlattensNestedSitesAndOrphansLosslessly() = runBlocking {
        val db = newDb()
        try {
            val repo = VaultRepository(db.vaultDao(), scope, database = db)
            val email = (repo.saveEmail(
                accountId, dek, "flat@fake.test", "Flat", "fake-email-pw", "inbox-note"
            ) as AppResult.Ok).value

            // Simulate legacy nested site (LOGIN under email) + TOKEN & TOTP under that site
            val encSite = CryptoEngine.encryptString("fake-site-pw", dek)
            val encNote = CryptoEngine.encryptString("site-note", dek)
            val legacySite = VaultItemEntity(
                id = "legacy-site-1", accountId = accountId, parentId = email.id,
                itemKind = VaultItemKind.LOGIN, title = "Example Service",
                usernameOrLabel = "flat", websiteOrApp = "service.test",
                secretEncrypted = encSite.ciphertextBase64, secretIv = encSite.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "",
                notesEncrypted = encNote.ciphertextBase64, notesIv = encNote.ivBase64,
                createdAt = 10L, updatedAt = 10L, version = 1L
            )
            db.vaultDao().upsertItem(legacySite)

            val encTok = CryptoEngine.encryptString("fake-tok-val", dek)
            val encTokNote = CryptoEngine.encryptString("tok-note", dek)
            val nestedToken = VaultItemEntity(
                id = "legacy-nested-tok-1", accountId = accountId, parentId = legacySite.id,
                itemKind = VaultItemKind.TOKEN, title = "API Token",
                usernameOrLabel = "ci", websiteOrApp = "service.test",
                secretEncrypted = encTok.ciphertextBase64, secretIv = encTok.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "",
                notesEncrypted = encTokNote.ciphertextBase64, notesIv = encTokNote.ivBase64,
                createdAt = 11L, updatedAt = 11L, version = 1L
            )
            db.vaultDao().upsertItem(nestedToken)

            val encTotp = CryptoEngine.encryptString("JBSWY3DPEHPK3PXP", dek)
            val encTotpMeta = CryptoEngine.encryptString(
                """{"algorithm":"SHA1","digits":6,"period":30,"issuer":"Example Service"}""",
                dek
            )
            val nestedTotp = VaultItemEntity(
                id = "legacy-nested-totp-1", accountId = accountId, parentId = legacySite.id,
                itemKind = VaultItemKind.TOTP, title = "2FA",
                usernameOrLabel = "flat", websiteOrApp = "service.test",
                secretEncrypted = encTotp.ciphertextBase64, secretIv = encTotp.ivBase64,
                totpMetaEncrypted = encTotpMeta.ciphertextBase64, totpMetaIv = encTotpMeta.ivBase64,
                notesEncrypted = "", notesIv = "",
                createdAt = 11L, updatedAt = 11L, version = 1L
            )
            db.vaultDao().upsertItem(nestedTotp)

            // Orphaned legacy LOGIN pointing to a missing email
            val encOrphan = CryptoEngine.encryptString("fake-orphan-pw", dek)
            val orphanLogin = VaultItemEntity(
                id = "orphan-login-1", accountId = accountId, parentId = "missing-email-id",
                itemKind = VaultItemKind.LOGIN, title = "Orphan Entry",
                usernameOrLabel = "orphan", websiteOrApp = "orphan.test",
                secretEncrypted = encOrphan.ciphertextBase64, secretIv = encOrphan.ivBase64,
                totpMetaEncrypted = "", totpMetaIv = "", notesEncrypted = "", notesIv = "",
                createdAt = 12L, updatedAt = 12L, version = 1L
            )
            db.vaultDao().upsertItem(orphanLogin)

            val changed = repo.migrateLegacyItemsIfNeeded(accountId, dek)
            assertTrue(changed > 0)

            val allAfter = db.vaultDao().getVaultItemsOnce(accountId)
            val siteRow = allAfter.first { it.id == legacySite.id }
            val tokenRow = allAfter.first { it.id == nestedToken.id }
            val totpRow = allAfter.first { it.id == nestedTotp.id }
            val orphanRow = allAfter.first { it.id == orphanLogin.id }

            // All active items under the email are flattened directly to email.id with secrets preserved
            assertEquals(VaultItemKind.TOKEN, siteRow.itemKind)
            assertEquals(email.id, siteRow.parentId)
            assertEquals("fake-site-pw", repo.decryptItem(siteRow, dek).getOrNull()?.secret)
            assertEquals("site-note", repo.decryptItem(siteRow, dek).getOrNull()?.notes)

            assertEquals(email.id, tokenRow.parentId)
            assertEquals("fake-tok-val", repo.decryptItem(tokenRow, dek).getOrNull()?.secret)
            assertEquals(email.id, totpRow.parentId)
            assertEquals("JBSWY3DPEHPK3PXP", repo.decryptItem(totpRow, dek).getOrNull()?.secret)

            // Orphaned LOGIN becomes TOKEN under UNASSIGNED_PARENT_ID (never deleted or hidden)
            assertEquals(VaultItemKind.TOKEN, orphanRow.itemKind)
            assertEquals(VaultHierarchyBuilder.UNASSIGNED_PARENT_ID, orphanRow.parentId)
            assertEquals("fake-orphan-pw", repo.decryptItem(orphanRow, dek).getOrNull()?.secret)

            // Hierarchy exposes all three fields under the email and orphan in unassigned
            val h = VaultHierarchyBuilder.build(allAfter)
            assertEquals(1, h.inboxes.size)
            assertEquals(setOf(legacySite.id, nestedToken.id, nestedTotp.id), h.inboxes.single().extraFields.map { it.id }.toSet())
            assertEquals(listOf(orphanLogin.id), h.unassignedItems.map { it.id })

            // Idempotent
            assertEquals(0, repo.migrateLegacyItemsIfNeeded(accountId, dek))
        } finally {
            db.close()
        }
    }

    @Test
    fun copyAllFormatterProducesCleanBundleAndOmitsBlanks() {
        val full = VaultCopyFormatter.formatEmailBundle(
            email = "  demo@fake.test ",
            password = "fake-password-123",
            fields = listOf(
                "GitHub Token" to "ghp_fake_token_1",
                "Empty Field" to "",
                "" to "val_without_label"
            )
        )
        assertEquals(
            "Email: demo@fake.test\nPassword: fake-password-123\nGitHub Token: ghp_fake_token_1\nToken: val_without_label",
            full
        )

        val noPass = VaultCopyFormatter.formatEmailBundle(
            email = "demo@fake.test",
            password = "",
            fields = listOf("API" to "fake-api-key")
        )
        assertEquals("Email: demo@fake.test\nAPI: fake-api-key", noPass)
        assertFalse(noPass.contains("Password:"))
    }
}
