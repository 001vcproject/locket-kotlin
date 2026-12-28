package com.example

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.KeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.LocketDatabase
import com.example.core.data.ReminderEntity
import com.example.core.notifications.LocketNotifications
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.accounting.RawSmsInput
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.ReminderKind
import com.example.modules.notebook.ReminderScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID
import javax.crypto.Cipher

@RunWith(RobolectricTestRunner::class)
class Stage2ReliabilityTest {

    private class FakeKeystore : KeystoreProvider {
        private val deviceKey = CryptoEngine.generateDek()
        override fun encryptWithDeviceKey(plaintext: ByteArray): CipherPayload =
            CryptoEngine.encryptAesGcm(plaintext, deviceKey)
        override fun decryptWithDeviceKey(payload: CipherPayload) =
            CryptoEngine.decryptAesGcm(payload, deviceKey)
        override fun createBiometricEncryptCipher(): Cipher? = null
        override fun createBiometricDecryptCipher(ivBase64: String): Cipher? = null
        override fun clearDeviceKey() { deviceKey.fill(0) }
    }

    private class RecordingReminderScheduler : ReminderScheduler {
        val scheduled = mutableListOf<ReminderEntity>()
        val cancelled = mutableListOf<String>()
        override fun schedule(reminder: ReminderEntity) { scheduled.add(reminder) }
        override fun cancel(reminderId: String) { cancelled.add(reminderId) }
    }

    private fun newInMemoryDb(): LocketDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @Test
    fun t08_pendingSenderHidesTransactionsUntilApprovedAndDiscardsOnReject() = runBlocking {
        val db = newInMemoryDb()
        try {
            val accId = "acc_t08"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val sms1 = RawSmsInput(
                sender = "982000333",
                body = "بانک ملت\nبرداشت 150,000 ریال\nحساب 1234\nمانده 500,000 ریال\n1404/05/10 12:30",
                receivedAtMillis = 1_750_000_000_000L
            )
            val sms2 = RawSmsInput(
                sender = "982000444",
                body = "بانک ملی\nواریز 200,000 ریال\nحساب 5678\nمانده 900,000 ریال\n1404/05/10 13:30",
                receivedAtMillis = 1_750_000_060_000L
            )
            repo.importMessages(
                accountId = accId,
                messages = listOf(sms1, sms2),
                windowSinceMillis = 0L,
                detectInternalTransfers = false,
                autoSuggest = false
            )

            // Hidden from ledger while sender is PENDING
            assertEquals(0, db.accountingDao().getTransactionsOnce(accId).size)
            val pendingSenders = db.accountingDao().getSendersOnce(accId)
            assertEquals(2, pendingSenders.size)

            val mellat = pendingSenders.first { it.senderAddress == "982000333" }
            val melli = pendingSenders.first { it.senderAddress == "982000444" }

            // Approving activates pending transaction immediately
            val activated = repo.approveSender(mellat)
            assertEquals(1, activated)
            assertEquals(1, db.accountingDao().getTransactionsOnce(accId).size)

            // Rejecting discards pending transaction permanently
            repo.rejectSender(melli)
            assertEquals(0, db.accountingDao().getPendingTransactionsForSender(accId, "982000444").size)
            assertEquals(1, db.accountingDao().getTransactionsOnce(accId).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun t09_repeatedReconcileCreatesSingleDeterministicDiscrepancyAndAlert() = runBlocking {
        val db = newInMemoryDb()
        try {
            val accId = "acc_t09"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val sms1 = RawSmsInput(
                sender = "982000555",
                body = "بانک ملت\nواریز 100,000 ریال\nحساب 1111\nمانده 1,000,000 ریال\n1404/05/10 10:00",
                receivedAtMillis = 1_750_000_000_000L
            )
            val sms2 = RawSmsInput(
                sender = "982000555",
                body = "بانک ملت\nبرداشت 100,000 ریال\nحساب 1111\nمانده 500,000 ریال\n1404/05/10 11:00",
                receivedAtMillis = 1_750_000_100_000L
            )
            repo.importMessages(
                accountId = accId,
                messages = listOf(sms1, sms2),
                windowSinceMillis = 0L,
                detectInternalTransfers = false,
                autoSuggest = false
            )
            val mellat = db.accountingDao().getSendersOnce(accId).first()
            repo.approveSender(mellat)
            val baId = db.accountingDao().getBankAccountsOnce(accId).first().id

            repo.reconcileBankAccount(accId, baId, fullHistory = true)
            repo.reconcileBankAccount(accId, baId, fullHistory = true)
            repo.reconcileBankAccount(accId, baId, fullHistory = true)

            val discs = db.accountingDao().observeDiscrepancies(accId).first()
            val alerts = db.alertsDao().observeAlerts(accId).first()
                .filter { it.alertKind == "DISCREPANCY" }
            assertEquals("Expected exactly 1 deterministic discrepancy", 1, discs.size)
            assertEquals("Expected exactly 1 deterministic discrepancy alert", 1, alerts.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun t11_lockedSmsSpoolPeekAndRemoveByIdsIsCrashSafe() {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "spool_test_${UUID.randomUUID()}")
        try {
            val spool = LockedSmsSpool(dir, FakeKeystore())
            spool.enqueue(RawSmsInput("BANK1", "برداشت 100,000 ریال", 1000L))
            spool.enqueue(RawSmsInput("BANK2", "واریز 200,000 ریال", 2000L))

            // Peek must NOT delete entries
            val peeked1 = spool.peekAll()
            assertEquals(2, peeked1.size)
            assertEquals(2, spool.pendingCount())

            // Simulate committing only the first entry
            spool.removeByIds(setOf(peeked1.first().id))
            val peeked2 = spool.peekAll()
            assertEquals(1, peeked2.size)
            assertEquals("BANK2", peeked2.first().input.sender)

            // Removing the last entry shreds the file
            spool.removeByIds(setOf(peeked2.first().id))
            assertEquals(0, spool.pendingCount())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun t07_alarmIndexStoresOnlyMinimalMetadataAndCancelsCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val remId = "rem_t07_${UUID.randomUUID()}"
        val futureMs = System.currentTimeMillis() + 3_600_000L
        val rem = ReminderEntity(
            id = remId,
            accountId = "acc_t07",
            title = "قرص محرمانه قلب",
            reminderType = ReminderKind.MEDICATION.id,
            targetJalaliYear = 1405,
            targetJalaliMonth = 1,
            targetJalaliDay = 15,
            anchorDay = 15,
            hourOfDay = 8,
            minuteOfHour = 30,
            nextTriggerAt = futureMs,
            notes = "جزئیات خصوصی",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        LocketNotifications.scheduleReminderAlarm(ctx, rem)
        val rawPrefs = ctx.getSharedPreferences("locket_alarm_index_v1", Context.MODE_PRIVATE).all
        val serialized = rawPrefs[remId] as? String
        assertNotNull(serialized)
        assertFalse("Alarm index must NOT contain title", serialized!!.contains("قرص"))
        assertFalse("Alarm index must NOT contain notes", serialized.contains("خصوصی"))

        val entry = LocketNotifications.readAlarmIndex(ctx).firstOrNull { it.id == remId }
        assertNotNull(entry)
        assertEquals(futureMs, entry!!.triggerAtMillis)
        assertTrue(entry.exemptFromQuietHours)

        LocketNotifications.cancelReminderAlarm(ctx, remId)
        assertNull(LocketNotifications.readAlarmIndex(ctx).firstOrNull { it.id == remId })
    }

    @Test
    fun t12_installmentPlanSchedulesAndCancelsOneReminderPerInstallment() = runBlocking {
        val db = newInMemoryDb()
        val scheduler = RecordingReminderScheduler()
        try {
            val accId = "acc_t12"
            val repo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao(), reminderScheduler = scheduler)
            val saved = repo.saveDebtOrCheck(
                accountId = accId,
                itemKind = "INSTALLMENT_PLAN",
                direction = "I_OWE",
                personName = "بانک",
                title = "وام مسکن",
                totalAmountRial = 30_000_000L,
                dueDate = JalaliDate(1405, 1, 15),
                installmentCount = 3
            ).getOrNull()
            assertNotNull(saved)
            assertEquals("Should schedule 1 reminder per installment", 3, scheduler.scheduled.size)
            val reminders = db.notebookDao().getRemindersOnce(accId).filter { !it.completed }
            assertEquals(3, reminders.size)

            repo.deleteDebtAndFreeLinks(saved!!)
            assertEquals("Should cancel all 3 installment reminders on delete", 3, scheduler.cancelled.size)
            assertEquals(0, db.notebookDao().getRemindersOnce(accId).filter { !it.completed }.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun t18_installmentPaidStateRevertsProperlyAfterUndo() = runBlocking {
        val db = newInMemoryDb()
        try {
            val accId = "acc_t18"
            val repo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao())
            val debt = repo.saveDebtOrCheck(
                accountId = accId,
                itemKind = "INSTALLMENT_PLAN",
                direction = "I_OWE",
                personName = "فروشگاه",
                title = "خرید قسطی",
                totalAmountRial = 2_000_000L,
                dueDate = JalaliDate(1405, 2, 1),
                installmentCount = 2
            ).getOrNull()!!

            val payRes = repo.recordPayment(accId, debt.id, 1_000_000L, "CASH").getOrNull()!!
            val schedule = NotebookRepository.parseInstallments(debt.installmentScheduleJson)
            val afterPay = NotebookRepository.deriveInstallmentsWithPaidState(
                schedule,
                db.notebookDao().getActivePaymentsForDebt(debt.id)
            )
            assertTrue(afterPay[0].isPaid)
            assertFalse(afterPay[1].isPaid)

            repo.undoPayment(payRes.id)
            val afterUndo = NotebookRepository.deriveInstallmentsWithPaidState(
                schedule,
                db.notebookDao().getActivePaymentsForDebt(debt.id)
            )
            assertFalse("First installment must revert to unpaid after undo", afterUndo[0].isPaid)
            assertEquals(0L, afterUndo[0].paidRial)
        } finally {
            db.close()
        }
    }

    @Test
    fun t21_jalaliAnchorDayDoesNotDriftAcrossShortAndLongMonths() {
        // Day 31 in Shahrivar (month 6, 31 days) -> Mehr (month 7, 30 days) -> Farvardin next year (month 1, 31 days)
        val mehr = JalaliCalendar.addMonthsWithAnchor(1404, 6, 31, 1)
        assertEquals(JalaliDate(1404, 7, 30), mehr)

        val esfand = JalaliCalendar.addMonthsWithAnchor(1404, 6, 31, 6)
        assertEquals(1404, esfand.year)
        assertEquals(12, esfand.month)
        assertEquals(29, esfand.day) // 1404 is common year (29 days in Esfand)

        val farvardin = JalaliCalendar.addMonthsWithAnchor(1404, 6, 31, 7)
        assertEquals(JalaliDate(1405, 1, 31), farvardin)
    }

    @Test
    fun u01_recoveryKeyWrapsAndUnwrapsBothKeysAndWipeDeletesAll() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = PinLockManager(ctx, FakeKeystore(), pinKdfIterations = 1_000)
        val accId = "acc_u01_${UUID.randomUUID()}"
        val dek = CryptoEngine.generateDek()
        val dbKey = mgr.generateDatabaseKey()
        val rk = "ABCD-1234-EFGH-5678"

        mgr.storeRecoveryWrappedKeys(accId, rk, dek, dbKey)
        assertTrue(mgr.hasRecoveryWrappedKeys(accId))

        // Works with lowercase / spaces / no dashes
        val recovered = mgr.unlockKeysWithRecoveryKey(accId, " abcd 1234 efgh 5678 ").getOrNull()
        assertNotNull(recovered)
        assertTrue(dek.contentEquals(recovered!!.accountDek))
        assertTrue(dbKey.contentEquals(recovered.databaseKey))

        // Wrong recovery key fails
        assertTrue(mgr.unlockKeysWithRecoveryKey(accId, "XXXX-9999-YYYY-0000") is com.example.core.util.AppResult.Err)

        // Wipe deletes everything
        mgr.wipeAccountCompletely(accId)
        assertFalse(mgr.hasRecoveryWrappedKeys(accId))
        assertFalse(mgr.hasPin)
    }

    @Test
    fun migration2To3PreservesExistingTablesAndAddsNewColumns() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "mig_test_${UUID.randomUUID()}.db"
        val dbFile = ctx.getDatabasePath(dbName)
        try {
            val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(ctx)
                    .name(dbName)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                            db.execSQL("CREATE TABLE bank_transactions (id TEXT PRIMARY KEY NOT NULL, accountId TEXT NOT NULL)")
                            db.execSQL("CREATE TABLE reminders (id TEXT PRIMARY KEY NOT NULL, targetJalaliDay INTEGER NOT NULL)")
                            db.execSQL("CREATE TABLE sync_meta (accountId TEXT PRIMARY KEY NOT NULL)")
                            db.execSQL("INSERT INTO reminders (id, targetJalaliDay) VALUES ('r1', 31)")
                            db.execSQL("INSERT INTO sync_meta (accountId) VALUES ('a1')")
                        }
                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )
            val sqlite = helper.writableDatabase
            LocketDatabase.MIGRATION_2_3.migrate(sqlite)

            val txCursor = sqlite.query("PRAGMA table_info(bank_transactions)")
            val txCols = mutableSetOf<String>()
            while (txCursor.moveToNext()) txCols.add(txCursor.getString(1))
            txCursor.close()
            assertTrue(txCols.contains("pendingApproval"))
            assertTrue(txCols.contains("senderAddress"))

            val remCursor = sqlite.query("SELECT anchorDay FROM reminders WHERE id='r1'")
            assertTrue(remCursor.moveToFirst())
            assertEquals(31, remCursor.getInt(0))
            remCursor.close()

            val metaCursor = sqlite.query("PRAGMA table_info(sync_meta)")
            val metaCols = mutableSetOf<String>()
            while (metaCursor.moveToNext()) metaCols.add(metaCursor.getString(1))
            metaCursor.close()
            assertTrue(metaCols.contains("lastPulledSeq"))
            helper.close()
        } finally {
            dbFile.delete()
        }
    }
}
