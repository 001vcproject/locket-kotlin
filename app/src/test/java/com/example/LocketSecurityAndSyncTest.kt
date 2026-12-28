package com.example

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.LocalMockBackend
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.LocketDatabase
import com.example.core.notifications.LocketNotifications
import com.example.core.sync.RoomSyncOutboxStore
import com.example.core.sync.SyncEngine
import com.example.core.util.AppError
import com.example.core.util.JalaliDate
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.accounting.RawSmsInput
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.ReminderKind
import com.example.modules.vault.TotpAlgorithm
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocketSecurityAndSyncTest {

    @Test
    fun `pin wraps both random db key and account dek and rejects wrong pin`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pinLock = PinLockManager(context, InMemoryKeystoreProvider(), pinKdfIterations = 2_000)
        val dek = CryptoEngine.generateDek()
        val dbKey = pinLock.generateDatabaseKey()
        val accId = "acc_wrap_test"

        assertTrue(pinLock.setPin("2580").isOk)
        assertTrue(pinLock.storePinWrappedKeys(accId, "2580", dek, dbKey).isOk)
        assertTrue(pinLock.hasPinWrappedKeys(accId))

        // Wrong PIN fails and cannot unwrap keys
        val bad = pinLock.unlockKeysWithPin(accId, "9999")
        assertFalse(bad.isOk)
        assertEquals(1, pinLock.failedAttempts)

        // Persian digits for the right PIN succeed and recover exact 32-byte keys
        val good = pinLock.unlockKeysWithPin(accId, "۲۵۸۰")
        assertTrue(good.isOk)
        val unlocked = good.getOrNull()!!
        assertArrayEquals(dek, unlocked.accountDek)
        assertArrayEquals(dbKey, unlocked.databaseKey)
        assertEquals(0, pinLock.failedAttempts)

        // Rotating PIN re-wraps the same keys cleanly
        assertTrue(pinLock.rotatePinWrapping(accId, "2580", "135790").isOk)
        assertFalse(pinLock.unlockKeysWithPin(accId, "2580").isOk)
        val rotated = pinLock.unlockKeysWithPin(accId, "135790").getOrNull()!!
        assertArrayEquals(dek, rotated.accountDek)
        assertArrayEquals(dbKey, rotated.databaseKey)
        rotated.zeroize()
        unlocked.zeroize()
    }

    @Test
    fun `pin lockout enforces monotonic exponential backoff schedule`() {
        assertEquals(0L, PinLockManager.computeLockoutPenaltyMs(1))
        assertEquals(0L, PinLockManager.computeLockoutPenaltyMs(2))
        assertEquals(15_000L, PinLockManager.computeLockoutPenaltyMs(3))
        assertEquals(30_000L, PinLockManager.computeLockoutPenaltyMs(4))
        assertEquals(60_000L, PinLockManager.computeLockoutPenaltyMs(5))
        assertEquals(180_000L, PinLockManager.computeLockoutPenaltyMs(6))
        assertEquals(600_000L, PinLockManager.computeLockoutPenaltyMs(7))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val pinLock = PinLockManager(context, InMemoryKeystoreProvider(), pinKdfIterations = 1_000)
        pinLock.setPin("123456")
        repeat(3) { pinLock.verifyPin("000000") }
        assertTrue(pinLock.remainingLockoutMs() > 0L)
        val blocked = pinLock.verifyPin("123456")
        assertTrue(blocked.errorOrNull() is AppError.Validation)
    }

    @Test
    fun `locked sms spool stores only ciphertext and shreds immediately after drain`() {
        val tempDir: File = Files.createTempDirectory("locket_spool_test").toFile()
        try {
            val spool = LockedSmsSpool(tempDir, InMemoryKeystoreProvider())
            val secretSms = "واریز مبلغ 87654321 ریال مانده 98765432 ریال حساب ***4321"
            spool.enqueue(RawSmsInput("BANKMELLAT", secretSms, 1_750_000_000_000L))
            assertEquals(1, spool.pendingCount())

            val rawFile = File(tempDir, "pending_encrypted_sms_v1.json")
            assertTrue(rawFile.exists())
            val diskContent = rawFile.readText()
            assertFalse("Plaintext amount leaked to spool", diskContent.contains("87654321"))
            assertFalse("Plaintext bank leaked to spool", diskContent.contains("BANKMELLAT"))

            val drained = spool.drainAll()
            assertEquals(1, drained.size)
            assertEquals("BANKMELLAT", drained.first().sender)
            assertEquals(secretSms, drained.first().body)

            // File shredded immediately after drain
            assertEquals(0, spool.pendingCount())
            assertFalse(rawFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `persistent outbox survives restart and enqueues every mutation across all three modules`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "locket_sync_persist_test.db"
        val mockDir = Files.createTempDirectory("locket_remote_persist").toFile()
        val db = LocketDatabase.buildForTests(context, name = dbName)
        try {
            val backend = LocalMockBackend(mockDir, kdfIterations = 2_000)
            val reg = backend.register("owner@example.test", "رمزـقویـ۹۹۸۸", "مینا", null, "TestPhone").getOrNull()!!
            val session = reg.first
            val accId = session.profile.id
            val devId = session.deviceId
            val dek = session.dek

            val outboxStore = RoomSyncOutboxStore { db.syncDao() }
            val syncEngine1 = SyncEngine(backend, isCloudConfigured = false, outboxStore = outboxStore)
            val hook: suspend (com.example.core.sync.PlainSyncRecord) -> Unit = { rec ->
                syncEngine1.enqueueEncrypted(rec, dek, devId)
            }

            val accountingRepo = AccountingRepository(db.accountingDao(), db.alertsDao(), onRecordChanged = hook)
            val notebookRepo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao(), onRecordChanged = hook)
            val vaultRepo = VaultRepository(db.vaultDao(), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), onRecordChanged = hook)

            // 1. Accounting mutation: import SMS + approve sender + re-import
            accountingRepo.ingestRawTextBlock(
                accId,
                "BANKMELLAT",
                "واریز مبلغ 4,500,000 ریال مانده 9,500,000 ریال حساب ***1234"
            )
            val pendingSender = db.accountingDao().getSendersOnce(accId).first()
            accountingRepo.approveSender(pendingSender)
            accountingRepo.ingestRawTextBlock(
                accId,
                "BANKMELLAT",
                "برداشت مبلغ 500,000 ریال مانده 9,000,000 ریال فروشگاه: کافه تست حساب ***1234"
            )
            // 2. Notebook mutations: note + reminder + debt + delete note tombstone
            val note = notebookRepo.saveNote(accId, dek, null, "یادداشت محرمانه", "NOTE", "متن محرمانه ۱۲۳۴۵")
            notebookRepo.saveReminder(accId, "داروی صبح", ReminderKind.MEDICATION, JalaliDate(1404, 3, 15), 8, 30, "DAILY")
            val debt = notebookRepo.saveDebtOrCheck(accId, "DEBT", "I_OWE", "رضا", "قرض آزمایشی", 2_000_000L, JalaliDate(1404, 4, 1)).getOrNull()!!
            notebookRepo.recordPayment(accId, debt.id, 500_000L, "CASH")
            notebookRepo.deleteNoteForever(note)

            // 3. Vault mutations: save + favorite + permanent delete tombstone
            val vaultItem = vaultRepo.saveItem(
                accId, dek, "LOGIN", "ایمیل نمونه", "user@sample.test", "https://sample.test",
                "UltraSecretPassword!77", "یادداشت خصوصی", TotpAlgorithm.SHA1
            ).getOrNull()!!
            vaultRepo.toggleFavorite(vaultItem)

            val pendingBeforeRestart = syncEngine1.pendingCount(accId)
            assertTrue("Expected full record outbox items across all modules", pendingBeforeRestart >= 10)

            // Simulate process restart: brand new SyncEngine instance over same Room outbox table!
            val syncEngine2 = SyncEngine(backend, isCloudConfigured = false, outboxStore = outboxStore)
            syncEngine2.refreshStatus(accId)
            assertEquals(pendingBeforeRestart, syncEngine2.pendingCount(accId))

            val cycle = syncEngine2.syncOnce(accId, devId, dek, isOnWifi = true, wifiOnly = true, force = true)
            assertEquals(pendingBeforeRestart, cycle.pushedCount)
            assertEquals(0, syncEngine2.pendingCount(accId))
            assertTrue("Pull watermark must advance after sync", syncEngine2.lastPulledAt(accId) > 0L)

            // Verify zero plaintext ever reached mock remote across ALL 3 modules!
            val rawRemote = backend.inspectRawStoredEnvelopes(accId)
            assertEquals(pendingBeforeRestart, rawRemote.size)
            for (env in rawRemote) {
                assertFalse(env.ciphertextBase64.contains("کافه تست"))
                assertFalse(env.ciphertextBase64.contains("UltraSecretPassword!77"))
                assertFalse(env.ciphertextBase64.contains("متن محرمانه"))
                assertFalse(env.ciphertextBase64.contains("4500000"))
                assertFalse(env.ciphertextBase64.contains("رضا"))
            }

            // Subsequent pull with unchanged remote returns 0 records (watermark works!)
            val secondCycle = syncEngine2.syncOnce(accId, devId, dek, isOnWifi = true, wifiOnly = true, force = true)
            assertEquals(0, secondCycle.pushedCount)
            assertEquals(0, secondCycle.pulledRecords.size)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
            mockDir.deleteRecursively()
        }
    }

    @Test
    fun `deterministic conflict resolution handles version, tombstone, updatedAt, and deviceId`() {
        val base = EncryptedEnvelope("a", "note", "1", "ct1", "iv1", version = 2, updatedAt = 1000L, deleted = false, originDeviceId = "devA")

        // Higher version wins regardless of timestamp
        assertEquals(3L, LocalMockBackend.resolveDeterministicWinner(base, base.copy(version = 3, updatedAt = 500L)).version)
        // Same version: delete tombstone ALWAYS beats non-delete even if older
        assertTrue(LocalMockBackend.resolveDeterministicWinner(base, base.copy(deleted = true, updatedAt = 100L)).deleted)
        assertTrue(LocalMockBackend.resolveDeterministicWinner(base.copy(deleted = true, updatedAt = 100L), base.copy(deleted = false, updatedAt = 9999L)).deleted)
        // Same version & deleted state: newer updatedAt wins
        assertEquals("ctNew", LocalMockBackend.resolveDeterministicWinner(base, base.copy(ciphertextBase64 = "ctNew", updatedAt = 2000L)).ciphertextBase64)
        // Complete tie: lexicographically higher originDeviceId wins deterministically
        assertEquals("devB", LocalMockBackend.resolveDeterministicWinner(base, base.copy(originDeviceId = "devB")).originDeviceId)
    }

    @Test
    fun `neutral silent transaction notification leaks zero bank, direction, or amount details`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LocketNotifications.ensureChannels(context)
        val notif = LocketNotifications.buildSilentTransactionNotification(context, "tx_abc_123")
        val title = notif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

        assertEquals(context.getString(R.string.tx_notif_neutral_title), title)
        assertEquals(context.getString(R.string.tx_notif_neutral_text), text)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notif.visibility)
        assertEquals(LocketNotifications.GROUP_BANK_SMS, notif.group)

        // Ensure zero sensitive terms appear
        val combined = "$title $text"
        listOf("ملت", "ملی", "سامان", "بلو", "واریز", "برداشت", "تومان", "ریال").forEach { forbidden ->
            assertFalse("Notification leaked '$forbidden'", combined.contains(forbidden))
        }
    }

    @Test
    fun `backup and restore roundtrip preserves all modules and rejects wrong passphrase`() {
        val payload = JSONObject().apply {
            put("transactions", JSONArray().put(JSONObject().put("id", "t1").put("amountRial", 500_000L)))
            put("notes", JSONArray().put(JSONObject().put("id", "n1").put("title", "یادداشت").put("body", "محتوای آزمایشی")))
            put("reminders", JSONArray().put(JSONObject().put("id", "r1").put("title", "تولد")))
            put("debts", JSONArray().put(JSONObject().put("id", "d1").put("person", "علی").put("totalRial", 900_000L)))
            put("vault", JSONArray().put(JSONObject().put("id", "v1").put("title", "سرویس").put("secret", "TopSecret99")))
            put("pin", "4321")
            put("rawSms", "SHOULD_BE_STRIPPED")
        }

        val blob = EncryptedBackupManager.exportEncrypted(payload, "رمزـبکاپـقوی!", "مینا", kdfIterations = 2_000).getOrNull()!!
        assertFalse(blob.contains("TopSecret99"))
        assertFalse(blob.contains("4321"))
        assertFalse(blob.contains("SHOULD_BE_STRIPPED"))

        assertFalse(EncryptedBackupManager.decryptAndPreview(blob, "wrong").isOk)

        val restored = EncryptedBackupManager.decryptAndPreview(blob, "رمزـبکاپـقوی!").getOrNull()!!
        assertEquals(1, restored.preview.transactionCount)
        assertEquals(1, restored.preview.noteCount)
        assertEquals(1, restored.preview.reminderCount)
        assertEquals(1, restored.preview.debtCount)
        assertEquals(1, restored.preview.vaultCount)
        assertFalse(restored.payloadJson.has("pin"))
        assertFalse(restored.payloadJson.has("rawSms"))
        assertEquals("TopSecret99", restored.payloadJson.getJSONArray("vault").getJSONObject(0).getString("secret"))
    }

    @Test
    fun `migration 1 to 2 creates sync tables without touching existing records`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "locket_mig_test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.delete()
        try {
            val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbName)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL("CREATE TABLE IF NOT EXISTS `dummy_keep` (`id` TEXT PRIMARY KEY NOT NULL)")
                            db.execSQL("INSERT INTO `dummy_keep` (`id`) VALUES ('keep_me')")
                        }
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )
            val raw = helper.writableDatabase
            LocketDatabase.MIGRATION_1_2.migrate(raw)
            val checkKeep = raw.query("SELECT id FROM dummy_keep")
            assertTrue(checkKeep.moveToFirst())
            assertEquals("keep_me", checkKeep.getString(0))
            checkKeep.close()

            listOf("sync_outbox", "sync_quarantine", "sync_meta").forEach { table ->
                val cursor = raw.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$table'")
                assertTrue("Expected table $table after migration 1->2", cursor.moveToFirst())
                cursor.close()
            }
            helper.close()

            // Verify raw header detector works accurately on standard plaintext SQLite
            assertTrue(LocketDatabase.hasPlaintextSqliteHeader(dbFile))
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `T01 sign out clears pin keys while preserving per-account DB key recovery for re-sign-in`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pinLock = PinLockManager(context, InMemoryKeystoreProvider(), pinKdfIterations = 1_000)
        val accA = "acc_a_t01"
        val accB = "acc_b_t01"
        val dekA = CryptoEngine.generateDek()
        val dbKeyA = pinLock.generateDatabaseKey()
        val dekB = CryptoEngine.generateDek()

        // Account names map to distinct isolated DB files
        assertNotEquals(
            LocketDatabase.databaseNameForAccount(accA),
            LocketDatabase.databaseNameForAccount(accB)
        )

        pinLock.setPin("2468")
        pinLock.storePinWrappedKeys(accA, "2468", dekA, dbKeyA)
        pinLock.storeDekWrappedDatabaseKey(accA, dekA, dbKeyA)

        // Sign-out clears PIN/biometric wrapping so device unlock is blocked
        pinLock.clearAccountKeys(accA)
        assertFalse(pinLock.hasPinWrappedKeys(accA))

        // Signing back in with wrong DEK fails; right DEK recovers EXACT same DB key
        assertNull(pinLock.unwrapDatabaseKeyWithDek(accA, dekB))
        val recovered = pinLock.unwrapDatabaseKeyWithDek(accA, dekA)
        assertNotNull(recovered)
        assertArrayEquals(dbKeyA, recovered)
        pinLock.deleteDekWrappedDatabaseKey(accA)
        assertFalse(pinLock.hasDekWrappedDatabaseKey(accA))
    }

    @Test
    fun `T02 orphan account database files are deleted cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accId = "acc_orphan_t02"
        val dbFile = LocketDatabase.databaseFileForAccount(context, accId)
        dbFile.parentFile?.mkdirs()
        dbFile.writeText("orphan")
        File(dbFile.path + "-wal").writeText("wal")
        assertTrue(dbFile.exists())

        LocketDatabase.deleteDatabaseFilesForAccount(context, accId)
        assertFalse(dbFile.exists())
        assertFalse(File(dbFile.path + "-wal").exists())
    }

    @Test
    fun `T03 full database backup exports wipes and restores all 9 record types idempotently`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "locket_t03_backup_test.db"
        val db = LocketDatabase.buildForTests(context, name = dbName)
        try {
            val accId = "acc_t03"
            val dek = CryptoEngine.generateDek()
            val accounting = AccountingRepository(db.accountingDao(), db.alertsDao())
            val notebook = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao())
            val vault = VaultRepository(db.vaultDao(), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

            // Populate ALL 9 record types (including trashed note, checklist, TOTP meta, vault notes, debt payment)
            accounting.ingestRawTextBlock(accId, "BANKMELLAT", "واریز مبلغ 1,500,000 ریال مانده 4,500,000 ریال حساب ***4567")
            val sender = db.accountingDao().getSendersOnce(accId).first()
            accounting.approveSender(sender)
            accounting.ingestRawTextBlock(accId, "BANKMELLAT", "برداشت مبلغ 500,000 ریال مانده 4,000,000 ریال فروشگاه: کافه تست حساب ***4567")
            val trashedNote = notebook.saveNote(accId, dek, null, "یادداشت سطل زباله", "NOTE", "متن داخل زباله‌دان")
            notebook.moveToTrash(trashedNote)
            notebook.saveNote(
                accId, dek, null, "چک‌لیست خرید", "CHECKLIST", "",
                listOf(com.example.modules.notebook.ChecklistItem(text = "شیر", checked = true), com.example.modules.notebook.ChecklistItem(text = "نان", checked = false))
            )
            notebook.saveReminder(accId, "تولد دوست", ReminderKind.BIRTHDAY, JalaliDate(1404, 6, 12), 10, 15, "YEARLY_JALALI", birthYearJalali = 1370)
            val debt = notebook.saveDebtOrCheck(accId, "DEBT", "I_OWE", "مریم", "وام آزمایشی", 3_000_000L, JalaliDate(1404, 8, 1)).getOrNull()!!
            notebook.recordPayment(accId, debt.id, 1_000_000L, "CASH", note = "قسط اول")
            vault.saveItem(
                accId, dek, "TOTP", "ورود تستی", "user@test.ir", "https://test.ir",
                "JBSWY3DPEHPK3PXP", "یادداشت خصوصی گاوصندوق", TotpAlgorithm.SHA256, totpDigits = 8, totpPeriod = 60
            )

            // Export with full codec
            val payload = EncryptedBackupManager.buildFullDatabasePayload(db, accId, dek)
            val blob = EncryptedBackupManager.exportEncrypted(payload, "پاس‌فریزـبکاپـقوی", "سارا", kdfIterations = 1_500).getOrNull()!!
            assertFalse(blob.contains("JBSWY3DPEHPK3PXP"))
            assertFalse(blob.contains("متن داخل زباله‌دان"))

            // Wipe DB completely
            kotlinx.coroutines.withContext(Dispatchers.IO) { db.clearAllTables() }
            assertTrue(db.accountingDao().getTransactionsOnce(accId).isEmpty())
            assertTrue(db.notebookDao().getNotesOnce(accId).isEmpty())
            assertTrue(db.vaultDao().getVaultItemsOnce(accId).isEmpty())

            // Restore using a DIFFERENT account DEK (simulating fresh device/account)
            val freshDek = CryptoEngine.generateDek()
            val decrypted = EncryptedBackupManager.decryptAndPreview(blob, "پاس‌فریزـبکاپـقوی").getOrNull()!!
            assertEquals(1, decrypted.preview.senderCount)
            assertEquals(1, decrypted.preview.bankAccountCount)
            assertTrue(decrypted.preview.categoryCount > 0)
            assertEquals(2, decrypted.preview.transactionCount)
            assertEquals(2, decrypted.preview.noteCount)
            assertEquals(2, decrypted.preview.reminderCount)
            assertEquals(1, decrypted.preview.debtCount)
            assertEquals(1, decrypted.preview.debtPaymentCount)
            assertEquals(1, decrypted.preview.vaultCount)

            val summary1 = EncryptedBackupManager.restoreFullDatabasePayload(db, accId, freshDek, decrypted.payloadJson)
            assertTrue(summary1.total >= 9)

            // Re-run restore -> strictly idempotent (zero duplicates)
            EncryptedBackupManager.restoreFullDatabasePayload(db, accId, freshDek, decrypted.payloadJson)
            assertEquals(1, db.accountingDao().getSendersOnce(accId).size)
            assertEquals(1, db.accountingDao().getBankAccountsOnce(accId).size)
            assertEquals(2, db.accountingDao().getTransactionsOnce(accId).size)
            assertEquals(2, db.notebookDao().getNotesOnce(accId).size)
            assertEquals(2, db.notebookDao().getRemindersOnce(accId).size)
            assertEquals(1, db.notebookDao().getDebtsOnce(accId).size)
            assertEquals(1, db.notebookDao().getActivePaymentsForDebt(debt.id).size)
            assertEquals(1, db.vaultDao().getVaultItemsOnce(accId).size)

            // Verify trashed state, checklist items, TOTP metadata, and vault notes survived intact
            val restoredTrashed = db.notebookDao().getNotesOnce(accId).first { it.trashed }
            assertEquals("متن داخل زباله‌دان", notebook.decryptNote(restoredTrashed, freshDek).bodyText)
            val restoredChecklist = db.notebookDao().getNotesOnce(accId).first { it.noteType == "CHECKLIST" }
            assertEquals(2, notebook.decryptNote(restoredChecklist, freshDek).checklistItems.size)
            val restoredVault = db.vaultDao().getVaultItemsOnce(accId).first()
            val decVault = vault.decryptItem(restoredVault, freshDek).getOrNull()!!
            assertEquals("JBSWY3DPEHPK3PXP", decVault.secret)
            assertEquals("یادداشت خصوصی گاوصندوق", decVault.notes)
            val totpCfg = decVault.totpConfig!!
            assertEquals(TotpAlgorithm.SHA256, totpCfg.algorithm)
            assertEquals(8, totpCfg.digits)
            assertEquals(60, totpCfg.periodSeconds)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }
}
