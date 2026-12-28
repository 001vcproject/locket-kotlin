package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.LocketDatabase
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.RawSmsInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RejectedSenderAccountsTest {
    private fun db(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    private fun sms(sender: String, tail: String, at: Long) = RawSmsInput(
        sender = sender,
        body = "بانک ملی\nواریز 200,000 ریال\nحساب $tail\nمانده 900,000 ریال\n1404/05/10 13:30",
        receivedAtMillis = at
    )

    @Test
    fun pendingAndRejectedSendersNeverShowAccounts_reapproveAndReimportRestores() = runBlocking {
        val db = db()
        try {
            val acc = "acc_rejected"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val msg = sms("982000444", "5678", 1_750_000_060_000L)
            repo.importMessages(acc, listOf(msg), 0L, false, false)
            // Pending: no account shown
            assertEquals(0, db.accountingDao().observeBankAccounts(acc).first().size)

            val sender = db.accountingDao().getSendersOnce(acc).single()
            repo.rejectSender(sender)
            assertEquals(0, db.accountingDao().observeBankAccounts(acc).first().size)
            assertEquals(0, db.accountingDao().getTransactionsOnce(acc).size)

            // Re-import while rejected: still nothing enters accounts
            repo.importMessages(acc, listOf(msg), 0L, false, false)
            assertEquals(0, db.accountingDao().observeBankAccounts(acc).first().size)
            assertEquals(0, db.accountingDao().getTransactionsOnce(acc).size)

            // Re-approve + re-import restores account and transaction
            val rejected = db.accountingDao().getSendersOnce(acc).single()
            repo.approveSender(rejected)
            repo.importMessages(acc, listOf(msg), 0L, false, false)
            assertEquals(1, db.accountingDao().observeBankAccounts(acc).first().size)
            assertEquals(1, db.accountingDao().getTransactionsOnce(acc).size)

            // Revoking an approved sender hides account+tx; re-approve restores
            val approved = db.accountingDao().getSendersOnce(acc).single()
            repo.revokeSender(approved)
            assertEquals(0, db.accountingDao().observeBankAccounts(acc).first().size)
            assertEquals(0, db.accountingDao().getTransactionsOnce(acc).size)
            val revoked = db.accountingDao().getSendersOnce(acc).single()
            repo.approveSender(revoked)
            assertEquals(1, db.accountingDao().observeBankAccounts(acc).first().size)
            assertEquals(1, db.accountingDao().getTransactionsOnce(acc).size)
            assertTrue(db.accountingDao().observeBankAccounts(acc).first().single().includeInTotal)
        } finally { db.close() }
    }
}
