package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.PushRowResult
import com.example.core.account.RemoteStorePort
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.QuarantinedRecord
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase1PerfReliabilityTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private class FakeRemoteStore(
        private val pushHandler: (List<EncryptedEnvelope>) -> List<PushRowResult> = { batch ->
            batch.map { PushRowResult.Accepted(it, it) }
        },
        private val pullRows: List<EncryptedEnvelope> = emptyList()
    ) : RemoteStorePort {
        override suspend fun pushBatch(
            accountId: String,
            deviceId: String,
            envelopes: List<EncryptedEnvelope>
        ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(envelopes)

        override suspend fun pushBatchTyped(
            accountId: String,
            deviceId: String,
            envelopes: List<EncryptedEnvelope>
        ): AppResult<List<PushRowResult>> = AppResult.Ok(pushHandler(envelopes))

        override suspend fun pullSince(
            accountId: String,
            deviceId: String,
            sinceUpdatedAt: Long
        ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(pullRows)

        override suspend fun pullSinceSeq(
            accountId: String,
            deviceId: String,
            sinceSeq: Long,
            limit: Int
        ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(pullRows.filter { it.serverSeq > sinceSeq }.take(limit))

        override suspend fun inspectRawStoredEnvelopes(accountId: String): List<EncryptedEnvelope> = pullRows
    }

    @Test
    fun syncEngine_tracksPushPullTimestamps_andRetriesAllQuarantinedWithoutDroppingOutbox() = runTest {
        val outbox = InMemorySyncOutboxStore()
        val remote = FakeRemoteStore()
        val engine = SyncEngine(remoteStore = remote, isCloudConfigured = true, outboxStore = outbox)
        val dek = CryptoEngine.generateDek()
        val accId = "acc-test-1"

        val rec = PlainSyncRecord(
            accountId = accId,
            recordType = SyncRecordSerializer.TYPE_NOTE,
            recordId = "note-1",
            jsonPayload = JSONObject().put("id", "note-1").put("title", "تست").toString(),
            version = 1L,
            updatedAt = 1_700_000_000_000L
        )
        assertTrue(engine.enqueueEncrypted(rec, dek, "dev-1") is AppResult.Ok)
        assertEquals(1, outbox.countOutbox(accId))

        // Quarantine one marker alongside the pending outbox entry.
        outbox.upsertQuarantine(
            accId,
            QuarantinedRecord(SyncRecordSerializer.TYPE_NOTE, "note-1", "خطای آزمایشی", 1_700_000_001_000L)
        )
        engine.refreshStatus(accId)
        assertEquals(1, engine.status.value.quarantinedCount)

        val cleared = engine.retryAllQuarantined(accId)
        assertEquals(1, cleared)
        assertEquals(0, engine.status.value.quarantinedCount)
        // Outbox row must NEVER be dropped by retryAllQuarantined.
        assertEquals(1, outbox.countOutbox(accId))

        val res = engine.syncOnce(accId, "dev-1", dek, isOnWifi = true, wifiOnly = false, force = true)
        assertEquals(1, res.pushedCount)
        assertEquals(0, outbox.countOutbox(accId))
        assertNotNull(engine.status.value.lastPushAt)
        assertNotNull(engine.status.value.lastPullAt)
    }

    @Test
    fun backupVerifyIntegrity_passesValidBackup_andCatchesTamperingAndWrongPassphrase() {
        val payload = JSONObject().apply {
            put("senders", JSONArray())
            put("bankAccounts", JSONArray())
            put("categories", JSONArray())
            put("transactions", JSONArray().put(JSONObject().put("id", "tx-1").put("amountRial", 10000L)))
            put("notes", JSONArray())
            put("reminders", JSONArray())
            put("debts", JSONArray())
            put("debtPayments", JSONArray())
            put("vault", JSONArray())
            put("suggestionRules", JSONArray())
            put("rejectedLinks", JSONArray())
            put("otherAssets", JSONArray())
        }
        val exported = EncryptedBackupManager.exportEncrypted(
            contentJson = payload,
            passphrase = "test-passphrase-123",
            accountDisplayName = "کاربر آزمایشی",
            kdfIterations = 10_000
        )
        assertTrue(exported is AppResult.Ok)
        val fileText = (exported as AppResult.Ok).value

        val validReport = EncryptedBackupManager.verifyIntegrity(fileText, "test-passphrase-123")
        assertTrue(validReport.valid)
        assertEquals(2, validReport.formatVersion)
        assertEquals(1, validReport.totalRecords)
        assertTrue(validReport.issuesFa.isEmpty())

        val wrongPwReport = EncryptedBackupManager.verifyIntegrity(fileText, "wrong-passphrase")
        assertFalse(wrongPwReport.valid)
        assertTrue(wrongPwReport.issuesFa.isNotEmpty())

        // Tamper ciphertext so GCM auth tag fails.
        val tampered = JSONObject(fileText).apply {
            val origCt = getString("ciphertext")
            val flipped = (if (origCt.first() == 'A') "B" else "A") + origCt.drop(1)
            put("ciphertext", flipped)
        }.toString()
        val tamperedReport = EncryptedBackupManager.verifyIntegrity(tampered, "test-passphrase-123")
        assertFalse(tamperedReport.valid)

        // Corrupt magic header.
        val badMagic = JSONObject(fileText).put("magic", "NOT_LOCKET").toString()
        val badMagicReport = EncryptedBackupManager.verifyIntegrity(badMagic, "test-passphrase-123")
        assertFalse(badMagicReport.valid)

        // Count mismatch inside encrypted envelope.
        val salt = CryptoEngine.generateRandomBytes(16)
        val key = CryptoEngine.deriveKey("test-passphrase-123", salt, 10_000)
        val mismatchedEnvelope = JSONObject()
            .put("formatVersion", 2)
            .put("createdAt", 1_700_000_000_000L)
            .put("counts", JSONObject().put("transactions", 9))
            .put("data", JSONObject().put("transactions", JSONArray().put(JSONObject().put("id", "tx-1"))))
        val enc = CryptoEngine.encryptString(mismatchedEnvelope.toString(), key)
        val mismatchFile = JSONObject()
            .put("magic", "LOCKET_ENCRYPTED_BACKUP")
            .put("version", 2)
            .put("salt", CryptoEngine.b64Encode(salt))
            .put("iterations", 10_000)
            .put("iv", enc.ivBase64)
            .put("ciphertext", enc.ciphertextBase64)
            .toString()
        val mismatchReport = EncryptedBackupManager.verifyIntegrity(mismatchFile, "test-passphrase-123")
        assertFalse(mismatchReport.valid)
        assertTrue(mismatchReport.issuesFa.any { it.contains("هم‌خوانی") })
    }

    @Test
    fun pinLockout_survivesSimulatedProcessRestart() {
        val ks = InMemoryKeystoreProvider()
        val manager1 = PinLockManager(context, ks, pinKdfIterations = 10_000)
        assertTrue(manager1.setPin("1234") is AppResult.Ok)

        // Trigger lockout via 5 consecutive failed attempts.
        var lastError: AppError? = null
        repeat(5) {
            val res = manager1.verifyPin("9999")
            if (res is AppResult.Err) lastError = res.error
        }
        assertNotNull(lastError)
        val remainingBefore = manager1.remainingLockoutMs()
        assertTrue("Expected positive lockout after 5 wrong PINs, got $remainingBefore", remainingBefore > 0L)

        // Simulate process restart with a fresh PinLockManager instance reading the same SharedPreferences.
        val manager2 = PinLockManager(context, ks, pinKdfIterations = 10_000)
        val remainingAfter = manager2.remainingLockoutMs()
        assertTrue("Expected lockout to persist across restart, got $remainingAfter", remainingAfter > 0L)
        assertEquals(3, manager2.failedAttempts)
    }
}
