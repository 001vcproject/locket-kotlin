package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.LocketDatabase
import com.example.core.data.ReminderEntity
import com.example.core.util.AppResult
import com.example.core.util.JalaliDate
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.RawSmsInput
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.ReminderKind
import com.example.modules.notebook.ReminderScheduler
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage5UxAndPerfTest {

    private class RecordingScheduler : ReminderScheduler {
        val scheduled = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        override fun schedule(reminder: ReminderEntity) { scheduled.add(reminder.id) }
        override fun cancel(reminderId: String) { cancelled.add(reminderId) }
    }

    private fun newDb(): LocketDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @Test
    fun t19_cachedImportHandlesRepeatedSendersAccountsAndOtpHintsConsistently() = runBlocking {
        val db = newDb()
        try {
            val accId = "acc_t19"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val messages = listOf(
                RawSmsInput(
                    sender = "982000777",
                    body = "بانک ملت\nواریز 500,000 ریال\nحساب 4321\nمانده 1,500,000 ریال\n1404/06/01 10:00",
                    receivedAtMillis = 1_755_000_000_000L
                ),
                RawSmsInput(
                    sender = "982000777",
                    body = "بانک ملت\nبرداشت 100,000 ریال\nحساب 4321\nمانده 1,400,000 ریال\n1404/06/01 10:15",
                    receivedAtMillis = 1_755_000_900_000L
                ),
                RawSmsInput(
                    sender = "982000777",
                    body = "بانک ملت\nبرداشت 200,000 ریال\nحساب 4321\nمانده 1,200,000 ریال\n1404/06/01 10:30",
                    receivedAtMillis = 1_755_001_800_000L
                )
            )
            repo.importMessages(
                accountId = accId,
                messages = messages,
                windowSinceMillis = 0L,
                detectInternalTransfers = false,
                autoSuggest = true
            )
            val senders = db.accountingDao().getSendersOnce(accId)
            assertEquals("Same sender must collapse into 1 row", 1, senders.size)
            assertEquals(3, senders.first().messageCount)

            val accounts = db.accountingDao().getBankAccountsOnce(accId)
            assertEquals("Same bank+tail must collapse into 1 cached bank account", 1, accounts.size)

            val activated = repo.approveSender(senders.first())
            assertEquals(3, activated)
            assertEquals(3, db.accountingDao().getTransactionsOnce(accId).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun u05_debtEditPreservesPaymentsAndRejectsLowerTotal() = runBlocking {
        val db = newDb()
        try {
            val accId = "acc_u05_debt"
            val repo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao())
            val created = repo.saveDebtOrCheck(
                accountId = accId,
                itemKind = "INSTALLMENT_PLAN",
                direction = "I_OWE",
                personName = "علی رضایی",
                title = "لپ‌تاپ",
                totalAmountRial = 30_000_000L,
                dueDate = JalaliDate(1405, 1, 10),
                installmentCount = 3
            ).getOrNull()!!

            repo.recordPayment(accId, created.id, 10_000_000L, "CASH")
            val paidDebt = db.notebookDao().findDebtById(created.id)!!
            assertEquals(10_000_000L, paidDebt.paidAmountRial)

            // Reject total smaller than already-paid amount
            val badEdit = repo.saveDebtOrCheck(
                accountId = accId,
                itemKind = paidDebt.itemKind,
                direction = paidDebt.direction,
                personName = paidDebt.personName,
                title = "لپ‌تاپ",
                totalAmountRial = 5_000_000L,
                dueDate = JalaliDate(1405, 1, 10),
                existing = paidDebt
            )
            assertTrue(badEdit is AppResult.Err)

            // Valid edit updates title/note while preserving paidAmountRial and installmentScheduleJson
            val goodEdit = repo.saveDebtOrCheck(
                accountId = accId,
                itemKind = paidDebt.itemKind,
                direction = paidDebt.direction,
                personName = "علی رضایی",
                title = "لپ‌تاپ کاری",
                totalAmountRial = 32_000_000L,
                dueDate = JalaliDate(1405, 1, 15),
                installmentCount = 6, // must be ignored since payments exist
                note = "به‌روزرسانی‌شده",
                existing = paidDebt
            ).getOrNull()!!

            assertEquals("لپ‌تاپ کاری", goodEdit.title)
            assertEquals(10_000_000L, goodEdit.paidAmountRial)
            assertEquals(paidDebt.installmentScheduleJson, goodEdit.installmentScheduleJson)
            assertEquals(paidDebt.version + 1L, goodEdit.version)
        } finally {
            db.close()
        }
    }

    @Test
    fun u05_deleteReminderSnapshotAndRestoreReschedulesAlarm() = runBlocking {
        val db = newDb()
        val scheduler = RecordingScheduler()
        try {
            val accId = "acc_u05_rem"
            val repo = NotebookRepository(db.notebookDao(), db.accountingDao(), db.alertsDao(), reminderScheduler = scheduler)
            val saved = repo.saveReminder(
                accountId = accId,
                title = "داروی شب",
                kind = ReminderKind.MEDICATION,
                date = JalaliDate(1405, 2, 1),
                hour = 21,
                minute = 17,
                recurrence = "CUSTOM_DAYS",
                customDays = 2,
                advanceNoticeMinutes = 15,
                notes = "بعد از شام"
            ).getOrNull()!!

            assertEquals(17, saved.minuteOfHour)
            assertEquals(2, saved.customIntervalDays)
            assertEquals(15, saved.advanceNoticeMinutes)
            assertEquals(1, scheduler.scheduled.size)

            val snapshot = repo.deleteReminder(saved.id)
            assertNotNull(snapshot)
            assertEquals(0, db.notebookDao().getRemindersOnce(accId).size)
            assertEquals(1, scheduler.cancelled.size)

            repo.restoreReminder(snapshot!!)
            val restored = db.notebookDao().findReminderById(saved.id)
            assertNotNull(restored)
            assertEquals("داروی شب", restored!!.title)
            // M-04: delete writes a tombstone at saved+1, restore must outrank
            // it at saved+2 so other devices accept the undo.
            assertEquals(saved.version + 2L, restored.version)
            assertEquals(2, scheduler.scheduled.size)
        } finally {
            db.close()
        }
    }
}
