package com.example

import android.app.Application
import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.LocalMockBackend
import com.example.core.backup.BackupDecryptException
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.KeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.BankAccountEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.data.LocketDatabase
import com.example.core.data.NoteEntity
import com.example.core.data.RejectedLinkEntity
import com.example.core.data.SuggestionRuleEntity
import com.example.core.data.VaultItemEntity
import com.example.core.util.AppResult
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.modules.accounting.BalanceSeries
import com.example.modules.accounting.BankSmsBroadcastReceiver
import com.example.modules.accounting.DefaultCategories
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.accounting.RawSmsInput
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.ReminderScheduler
import com.example.modules.vault.VaultRepository
import com.example.ui.AppGateState
import com.example.ui.ExternalActivityExemption
import com.example.ui.ExternalActivityKind
import com.example.ui.LocketViewModel
import com.example.ui.PermissionUiState
import com.example.ui.autoLockDelayMs
import com.example.ui.permissionUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Regression tests for Phase 2 of the Claude audit (H-01, H-02, H-04…H-13). */
@RunWith(RobolectricTestRunner::class)
class Phase2HighFixesTest {

    private fun newDb(): LocketDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private class RecordingScheduler : ReminderScheduler {
        val scheduled = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        override fun schedule(reminder: com.example.core.data.ReminderEntity) {
            scheduled.add(reminder.id)
        }
        override fun cancel(reminderId: String) {
            cancelled.add(reminderId)
        }
    }

    // ---- H-01 / H-02: auto-lock delay + scoped exemption ----

    @Test
    fun `H-01 auto-lock delay maps minutes and immediate`() {
        assertEquals(0L, autoLockDelayMs(0))
        assertEquals(60_000L, autoLockDelayMs(1))
        assertEquals(15 * 60_000L, autoLockDelayMs(15))
    }

    @Test
    fun `H-02 exemption is scoped to one launch and cleared on result`() {
        val exemption = ExternalActivityExemption(maxDurationMs = 90_000L)
        assertFalse(exemption.isActive(1_000L))
        exemption.begin(ExternalActivityKind.FILE_PICKER, nowMs = 1_000L)
        assertTrue(exemption.isActive(2_000L))
        assertEquals(ExternalActivityKind.FILE_PICKER, exemption.activeKind(2_000L))
        // Result callback clears it: the next backgrounding is not exempt.
        exemption.clear()
        assertFalse(exemption.isActive(3_000L))
        // A launch that never returns a result expires instead of exempting forever.
        exemption.begin(ExternalActivityKind.PERMISSION_REQUEST, nowMs = 10_000L)
        assertFalse(exemption.isActive(10_000L + 90_001L))
        // BiometricPrompt has no exemption kind at all.
        assertEquals(
            setOf("FILE_PICKER", "PERMISSION_REQUEST"),
            ExternalActivityKind.entries.map { it.name }.toSet()
        )
    }

    @Test
    fun `H-01 lockNow closes DB and SMS after lock goes to encrypted spool`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>() as LocketApplication
        val store = app.container.settingsStore
        val previous = store.settings.value
        val tempDir: File = Files.createTempDirectory("locket_phase2_spool").toFile()
        try {
            store.update {
                it.copy(
                    setupCompleted = true, smsTrackingEnabled = true,
                    activeAccountId = "acc_phase2_lock"
                )
            }
            val vm = LocketViewModel(app)
            vm.lockNow()
            assertEquals(AppGateState.LOCKED, vm.gate.value)
            assertNull(app.container.database)
            assertNull(vm.activeDek.value)

            val spool = LockedSmsSpool(
                tempDir, com.example.core.crypto.InMemoryKeystoreProvider()
            )
            BankSmsBroadcastReceiver.handleIncomingSms(
                app,
                listOf(
                    RawSmsInput(
                        "TESTBANK",
                        "واریز مبلغ 2,000,000 ریال مانده 8,000,000 ریال حساب ***0001",
                        1_750_000_000_000L
                    )
                ),
                spoolOverride = spool
            )
            assertEquals(1, spool.pendingCount())
        } finally {
            store.update { previous }
            tempDir.deleteRecursively()
        }
    }

    // ---- H-04: linked debt/installment reminders ----

    @Test
    fun `H-04 paying a debt completes its reminder and undo reopens it`() = runBlocking {
        val db = newDb()
        try {
            val scheduler = RecordingScheduler()
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                reminderScheduler = scheduler
            )
            val debt = repo.saveDebtOrCheck(
                "acc", "DEBT", "I_OWE", "مریم", "وام", 1_000_000L, JalaliDate(1405, 2, 1)
            ).getOrNull()!!
            val reminderId = debt.linkedReminderId!!
            assertFalse(db.notebookDao().findReminderById(reminderId)!!.completed)

            val payment = repo.recordPayment("acc", debt.id, 1_000_000L, "CASH").getOrNull()!!
            val completed = db.notebookDao().findReminderById(reminderId)!!
            assertTrue("settled debt reminder must complete", completed.completed)
            assertTrue(scheduler.cancelled.contains(reminderId))

            repo.undoPayment(payment.id)
            val reopened = db.notebookDao().findReminderById(reminderId)!!
            assertFalse("undo must reopen the reminder", reopened.completed)
            assertEquals(1_000_000L, reopened.amountRial)
        } finally {
            db.close()
        }
    }

    @Test
    fun `H-04 installment payment completes only that installment reminder`() = runBlocking {
        val db = newDb()
        try {
            val repo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao())
            val debt = repo.saveDebtOrCheck(
                "acc", "INSTALLMENT_PLAN", "I_OWE", "بانک", "اقساط", 300_000L,
                JalaliDate(1405, 2, 1), installmentCount = 3
            ).getOrNull()!!
            repo.recordPayment("acc", debt.id, 100_000L, "CASH")
            val reminders = db.notebookDao().getRemindersOnce("acc")
                .filter { it.linkedDebtId == debt.id }
                .sortedBy { it.nextTriggerAt }
            assertEquals(3, reminders.size)
            assertTrue(reminders[0].completed)
            assertFalse(reminders[1].completed)
            assertFalse(reminders[2].completed)
            assertEquals(100_000L, reminders[1].amountRial)
        } finally {
            db.close()
        }
    }

    @Test
    fun `H-04 editing a debt rebuilds its linked reminder`() = runBlocking {
        val db = newDb()
        try {
            val scheduler = RecordingScheduler()
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                reminderScheduler = scheduler
            )
            val debt = repo.saveDebtOrCheck(
                "acc", "DEBT", "I_OWE", "مریم", "وام قدیمی", 1_000_000L, JalaliDate(1405, 2, 1)
            ).getOrNull()!!
            val edited = repo.saveDebtOrCheck(
                "acc", "DEBT", "I_OWE", "سارا", "وام جدید", 2_000_000L,
                JalaliDate(1405, 5, 10), existing = db.notebookDao().findDebtById(debt.id)
            ).getOrNull()!!
            val reminder = db.notebookDao().findReminderById(edited.linkedReminderId!!)!!
            assertTrue(reminder.title.contains("وام جدید"))
            assertTrue(reminder.title.contains("سارا"))
            assertEquals(2_000_000L, reminder.amountRial)
            assertEquals(1405, reminder.targetJalaliYear)
            assertEquals(5, reminder.targetJalaliMonth)
            assertEquals(10, reminder.targetJalaliDay)
            assertEquals(
                JalaliCalendar.toEpochMillis(JalaliDate(1405, 5, 10), 9, 0, 0),
                reminder.nextTriggerAt
            )
            assertTrue(scheduler.scheduled.contains(reminder.id))
        } finally {
            db.close()
        }
    }

    // ---- H-05: decrypt failures are loud, never empty fallbacks ----

    @Test
    fun `H-05 note decrypt failure is flagged instead of empty`() = runBlocking {
        val db = newDb()
        try {
            val repo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao())
            val dek = CryptoEngine.generateDek()
            val otherDek = CryptoEngine.generateDek()
            val enc = CryptoEngine.encryptString("متن اصلی", otherDek)
            val corrupt = NoteEntity(
                id = "note_corrupt", accountId = "acc", title = "خراب", noteType = "NOTE",
                bodyEncrypted = enc.ciphertextBase64, bodyIv = enc.ivBase64,
                createdAt = 1L, updatedAt = 1L
            )
            assertTrue(repo.decryptNote(corrupt, dek).decryptFailed)

            val checklistEnc = CryptoEngine.encryptString("not json", dek)
            val badChecklist = corrupt.copy(
                id = "note_bad_checklist", noteType = "CHECKLIST",
                bodyEncrypted = checklistEnc.ciphertextBase64, bodyIv = checklistEnc.ivBase64
            )
            assertTrue(repo.decryptNote(badChecklist, dek).decryptFailed)

            val good = repo.saveNote("acc", dek, null, "سالم", "NOTE", "متن سالم")
            val decrypted = repo.decryptNote(good, dek)
            assertFalse(decrypted.decryptFailed)
            assertEquals("متن سالم", decrypted.bodyText)
        } finally {
            db.close()
        }
    }

    @Test
    fun `H-05 backup export fails loudly on undecryptable note or vault item`() = runBlocking {
        val db = newDb()
        try {
            val dek = CryptoEngine.generateDek()
            val otherDek = CryptoEngine.generateDek()
            val enc = CryptoEngine.encryptString("متن", otherDek)
            db.notebookDao().upsertNote(
                NoteEntity(
                    id = "n1", accountId = "acc", title = "خراب", noteType = "NOTE",
                    bodyEncrypted = enc.ciphertextBase64, bodyIv = enc.ivBase64,
                    createdAt = 1L, updatedAt = 1L
                )
            )
            assertThrows(BackupDecryptException::class.java) {
                runBlocking { EncryptedBackupManager.buildFullDatabasePayload(db, "acc", dek) }
            }
            db.notebookDao().deleteNotePermanently("n1")
            db.vaultDao().upsertItem(
                VaultItemEntity(
                    id = "v1", accountId = "acc", itemKind = "LOGIN", title = "خراب",
                    secretEncrypted = enc.ciphertextBase64, secretIv = enc.ivBase64,
                    createdAt = 1L, updatedAt = 1L
                )
            )
            assertThrows(BackupDecryptException::class.java) {
                runBlocking { EncryptedBackupManager.buildFullDatabasePayload(db, "acc", dek) }
            }
        } finally {
            db.close()
        }
        Unit
    }

    // ---- H-06: restore merge / remap / missing tables / callbacks ----

    @Test
    fun `H-06 merge rule and category remap`() {
        assertTrue(EncryptedBackupManager.shouldApplyRestored(null, null, 1L, 1L))
        assertTrue(EncryptedBackupManager.shouldApplyRestored(1L, 100L, 2L, 50L))
        assertFalse(EncryptedBackupManager.shouldApplyRestored(2L, 50L, 1L, 999L))
        assertTrue(EncryptedBackupManager.shouldApplyRestored(1L, 100L, 1L, 200L))
        assertFalse(EncryptedBackupManager.shouldApplyRestored(1L, 100L, 1L, 100L))
        assertEquals(
            "new_acc_exp_food",
            EncryptedBackupManager.remapCategoryId("old_acc_exp_food", "new_acc")
        )
        assertEquals(
            "new_acc_neutral_internal_transfer",
            EncryptedBackupManager.remapCategoryId("old_neutral_internal_transfer", "new_acc")
        )
        val uuid = UUID.randomUUID().toString()
        assertEquals(uuid, EncryptedBackupManager.remapCategoryId(uuid, "new_acc"))
        assertNull(EncryptedBackupManager.remapCategoryId(null, "new_acc"))
    }

    @Test
    fun `H-06 restore remaps categories includes rules and rejected links and enqueues sync`() =
        runBlocking {
            val db = newDb()
            try {
                val dek = CryptoEngine.generateDek()
                val oldAcc = "acc_old"
                val newAcc = "acc_new"
                db.accountingDao().upsertCategories(
                    DefaultCategories.createDefaults(oldAcc, 1_000L)
                )
                db.accountingDao().upsertCategories(
                    DefaultCategories.createDefaults(newAcc, 2_000L)
                )
                val now = System.currentTimeMillis()
                db.accountingDao().upsertTransaction(
                    BankTransactionEntity(
                        id = "tx1", accountId = oldAcc, bankAccountId = "ba1", bankId = "mellat",
                        fingerprint = "fp1", direction = "OUT", amountRial = 100_000L,
                        occurredAt = now, arrivalAt = now, txType = "POS", channel = "",
                        categoryId = "${oldAcc}_exp_food",
                        suggestedCategoryId = "${oldAcc}_exp_transport",
                        createdAt = now, updatedAt = now
                    )
                )
                db.accountingDao().upsertSuggestionRule(
                    SuggestionRuleEntity("rule1", oldAcc, "کافه", "${oldAcc}_exp_food", 3, now)
                )
                db.notebookDao().insertRejectedLink(
                    RejectedLinkEntity(oldAcc, "tx1", "debt1", now)
                )
                val notebook = NotebookRepository(
                    db.notebookDao(), db.accountingDao(), db.alertsDao()
                )
                notebook.saveNote(oldAcc, dek, null, "یادداشت", "NOTE", "متن")

                val payload = EncryptedBackupManager.buildFullDatabasePayload(db, oldAcc, dek)
                assertEquals(1, payload.getJSONArray("suggestionRules").length())
                assertEquals(1, payload.getJSONArray("rejectedLinks").length())

                // Restore into a fresh database (the real device-migration case):
                // same ids under the old account must not block application.
                val db2 = newDb()
                try {
                db2.accountingDao().upsertCategories(
                    DefaultCategories.createDefaults(newAcc, 2_000L)
                )
                val notebook2 = NotebookRepository(
                    db2.notebookDao(), db2.accountingDao(), db2.alertsDao()
                )
                val enqueued = mutableListOf<String>()
                var afterRestoreRan = false
                val summary = EncryptedBackupManager.restoreFullDatabasePayload(
                    db2, newAcc, dek, payload,
                    onRecordChanged = { enqueued.add(it.recordType) },
                    afterRestore = { afterRestoreRan = true }
                )
                assertTrue(afterRestoreRan)
                assertTrue("applied rows must be enqueued for sync", enqueued.isNotEmpty())
                assertEquals(1, summary.restoredSuggestionRules)
                assertEquals(1, summary.restoredRejectedLinks)

                val newCategories = db2.accountingDao().getCategoriesOnce(newAcc)
                assertEquals(
                    "no duplicate defaults under the old account prefix",
                    DefaultCategories.createDefaults(newAcc, 0L).size, newCategories.size
                )
                assertTrue(newCategories.all { it.id.startsWith("${newAcc}_") })
                val restoredTx = db2.accountingDao().getTransactionsOnce(newAcc).single()
                assertEquals("${newAcc}_exp_food", restoredTx.categoryId)
                assertEquals("${newAcc}_exp_transport", restoredTx.suggestedCategoryId)
                val rule = db2.accountingDao().getSuggestionRules(newAcc).single()
                assertEquals("${newAcc}_exp_food", rule.categoryId)
                assertEquals(1, db2.notebookDao().getRejectedLinks(newAcc).size)

                // Newer local edit must survive a second restore of the old backup.
                val localNote = db2.notebookDao().getNotesOnce(newAcc).single()
                val edited = notebook2.saveNote(
                    newAcc, dek, localNote, "ویرایش جدیدتر", "NOTE", "متن جدیدتر"
                )
                val second = EncryptedBackupManager.restoreFullDatabasePayload(
                    db2, newAcc, dek, payload
                )
                val after = db2.notebookDao().findNoteById(edited.id)!!
                assertEquals("ویرایش جدیدتر", after.title)
                assertTrue(second.skippedNewerLocal > 0)
                } finally {
                    db2.close()
                }
            } finally {
                db.close()
            }
        }

    // ---- H-08: biometric invalidation ----

    private class InvalidatingKeystore : KeystoreProvider {
        private val deviceKey = CryptoEngine.generateDek()
        var biometricDeleted = false
        override fun encryptWithDeviceKey(plaintext: ByteArray): CipherPayload =
            CryptoEngine.encryptAesGcm(plaintext, deviceKey)
        override fun decryptWithDeviceKey(payload: CipherPayload) =
            CryptoEngine.decryptAesGcm(payload, deviceKey)
        override fun createBiometricEncryptCipher(): Cipher? =
            throw KeyPermanentlyInvalidatedException("invalidated")
        override fun createBiometricDecryptCipher(ivBase64: String): Cipher? =
            throw KeyPermanentlyInvalidatedException("invalidated")
        override fun deleteBiometricKey() {
            biometricDeleted = true
        }
        override fun clearDeviceKey() {
            deviceKey.fill(0)
        }
    }

    @Test
    fun `H-08 invalidated biometric key deletes alias and blob and disables setting`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val keystore = InvalidatingKeystore()
        val mgr = PinLockManager(ctx, keystore, pinKdfIterations = 1_000)
        val accId = "acc_bio_${UUID.randomUUID()}"
        val dek = CryptoEngine.generateDek()
        val dbKey = mgr.generateDatabaseKey()
        // Enroll a blob with a plain AES cipher first.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(CryptoEngine.generateDek(), "AES"))
        assertTrue(mgr.finishBiometricEnrollment(accId, dek, dbKey, cipher) is AppResult.Ok)
        assertTrue(mgr.hasBiometricBlob(accId))
        assertTrue(mgr.fingerprintEnabled)

        // New biometric enrollment invalidated the key: prepare must clean up.
        assertNull(mgr.prepareBiometricUnlockCipher(accId))
        assertTrue(keystore.biometricDeleted)
        assertFalse(mgr.hasBiometricBlob(accId))
        assertFalse(mgr.fingerprintEnabled)
        assertTrue(mgr.consumeBiometricInvalidationNotice())
        assertFalse(mgr.consumeBiometricInvalidationNotice())

        // Enroll path cleans up the same way instead of reusing the dead alias.
        assertNull(mgr.prepareBiometricEnrollCipher(accId))
        assertTrue(mgr.consumeBiometricInvalidationNotice())
    }

    // ---- H-09: vault edit through saveItem(existing) ----

    @Test
    fun `H-09 editing a vault item keeps id and updates notes`() = runBlocking {
        val db = newDb()
        try {
            val vault = VaultRepository(
                db.vaultDao(), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            )
            val dek = CryptoEngine.generateDek()
            val created = vault.saveItem(
                "acc", dek, "LOGIN", "بانک", "user1", "bank.ir", "old-secret", "یادداشت قدیمی"
            ).getOrNull()!!
            val edited = vault.saveItem(
                "acc", dek, "LOGIN", "بانک جدید", "user2", "bank.ir", "new-secret",
                "یادداشت جدید", existing = created
            ).getOrNull()!!
            assertEquals(created.id, edited.id)
            assertEquals(created.version + 1, edited.version)
            val decrypted = vault.decryptItem(edited, dek).getOrNull()!!
            assertEquals("new-secret", decrypted.secret)
            assertEquals("یادداشت جدید", decrypted.notes)
            assertEquals("user2", edited.usernameOrLabel)
            assertEquals(1, db.vaultDao().getVaultItemsOnce("acc").size)
        } finally {
            db.close()
        }
    }

    // ---- H-10: recovery reset preserves DEK and new PIN wraps the keys ----

    @Test
    fun `H-10 recovery reset then new PIN unlocks the same keys`() = runBlocking {
        val tempDir: File = Files.createTempDirectory("locket_phase2_h10").toFile()
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val backend = LocalMockBackend(tempDir, kdfIterations = 2_000)
            val (session, recoveryKey) = backend.register(
                "h10@example.test", "StrongPass99", "سارا", null, "TestPhone"
            ).getOrNull()!!
            val recovered = backend.resetPasswordWithRecoveryKey(
                "h10@example.test", recoveryKey, "NewPassword123"
            ).getOrNull()!!
            assertTrue(session.dek.contentEquals(recovered.dek))
            // New password works, old does not.
            assertTrue(backend.signIn("h10@example.test", "NewPassword123", "TestPhone").isOk)
            assertFalse(backend.signIn("h10@example.test", "StrongPass99", "TestPhone").isOk)

            val pinLock = PinLockManager(
                ctx, com.example.core.crypto.InMemoryKeystoreProvider(),
                pinKdfIterations = 1_000
            )
            val dbKey = pinLock.generateDatabaseKey()
            assertTrue(pinLock.setPin("246810") is AppResult.Ok)
            assertTrue(
                pinLock.storePinWrappedKeys(
                    session.profile.id, "246810", recovered.dek, dbKey
                ) is AppResult.Ok
            )
            val unlocked = pinLock.unlockKeysWithPin(session.profile.id, "246810").getOrNull()
            assertNotNull(unlocked)
            assertTrue(recovered.dek.contentEquals(unlocked!!.accountDek))
            assertTrue(dbKey.contentEquals(unlocked.databaseKey))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---- H-12: balance series ----

    @Test
    fun `H-12 home series totals latest balances per day and respects hidden accounts`() {
        fun account(id: String, hidden: Boolean = false, include: Boolean = true) =
            BankAccountEntity(
                id = id, accountId = "acc", bankId = "mellat", displayName = id,
                maskedTail = "0001", hidden = hidden, includeInTotal = include,
                createdAt = 0L, updatedAt = 0L
            )
        fun tx(id: String, accountId: String, day: JalaliDate, balance: Long) =
            BankTransactionEntity(
                id = id, accountId = "acc", bankAccountId = accountId, bankId = "mellat",
                fingerprint = id, direction = "IN", amountRial = 0L,
                resultingBalanceRial = balance,
                occurredAt = JalaliCalendar.toEpochMillis(day, 12, 0, 0),
                arrivalAt = 0L, txType = "OTHER", channel = "",
                createdAt = 0L, updatedAt = 0L
            )
        val day1 = JalaliDate(1405, 1, 1)
        val day2 = JalaliDate(1405, 1, 2)
        val accounts = listOf(
            account("a1"), account("a2"),
            account("hidden", hidden = true), account("excluded", include = false)
        )
        val txs = listOf(
            tx("t1", "a1", day1, 100L),
            tx("t2", "a2", day1, 50L),
            tx("t3", "hidden", day1, 999L),
            tx("t4", "excluded", day2, 888L),
            tx("t5", "a1", day2, 130L)
        )
        val series = BalanceSeries.perDayTotalLatestBalances(txs, accounts)
        assertEquals(listOf(day1 to 150L, day2 to 180L), series)
    }

    // ---- H-13: permission UI state ----

    @Test
    fun `H-13 permission state distinguishes denied and permanently denied`() {
        assertEquals(
            PermissionUiState.GRANTED,
            permissionUiState(granted = true, hasRequested = false, shouldShowRationale = false)
        )
        assertEquals(
            PermissionUiState.NOT_REQUESTED,
            permissionUiState(granted = false, hasRequested = false, shouldShowRationale = false)
        )
        assertEquals(
            PermissionUiState.DENIED,
            permissionUiState(granted = false, hasRequested = true, shouldShowRationale = true)
        )
        assertEquals(
            PermissionUiState.PERMANENTLY_DENIED,
            permissionUiState(granted = false, hasRequested = true, shouldShowRationale = false)
        )
    }
}
