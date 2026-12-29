package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.LocketDatabase
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.RawSmsInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Repository-level checks for the SMS parser fixes; all numbers are made up. */
@RunWith(RobolectricTestRunner::class)
class SmsParserRepositoryFixTest {
    private fun db(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    @Test
    fun rescanRepairsWrongDateWithoutDuplicating() = runBlocking {
        val db = db()
        try {
            val acc = "acc_date_repair"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val arrival = JalaliCalendar.toEpochMillis(JalaliDate(1405, 10, 5), 12, 0, 0)
            val msg = RawSmsInput(
                sender = "700717",
                body = "بانك ملي ايران\nسود سهام عدالت:14,015,371+\nحساب:11111\nمانده:15,814,873\n0927-01:35",
                receivedAtMillis = arrival
            )
            repo.importMessages(acc, listOf(msg), 0L, false, false)
            repo.approveSender(db.accountingDao().getSendersOnce(acc).single())
            val stored = db.accountingDao().getTransactionsOnce(acc).single()
            val expected = JalaliCalendar.toEpochMillis(JalaliDate(1405, 9, 27), 1, 35, 0)
            assertEquals(expected, stored.occurredAt)

            // Simulate a row written by the older parser: arrival date instead of stamp date.
            db.accountingDao().upsertTransaction(stored.copy(occurredAt = arrival))

            repo.importMessages(acc, listOf(msg), 0L, false, false)
            val after = db.accountingDao().getTransactionsOnce(acc)
            assertEquals(1, after.size)
            assertEquals(expected, after.single().occurredAt)
        } finally { db.close() }
    }

    @Test
    fun otpMerchantAttachesOnlyToSameAmountOutflowWithin15Minutes() = runBlocking {
        val db = db()
        try {
            val acc = "acc_otp_hint"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val base = System.currentTimeMillis()
            val minute = 60_000L
            fun melli(body: String, at: Long) = RawSmsInput("700717", body, at)
            val messages = listOf(
                RawSmsInput(
                    sender = "blubank",
                    body = "بلو\nبفرمایید رمز پویا\nخرید\nاسنپ پي\nمبلغ: 9,050,000 ریال\nرمز: 123456\n16:56",
                    receivedAtMillis = base
                ),
                // Same amount, outflow, 5 minutes later: merchant attaches.
                melli("بانك ملي ايران\nانتقال:9,050,000-\nحساب:11111\nمانده:1,000,000", base + 5 * minute),
                // Different amount: no attach.
                melli("بانك ملي ايران\nانتقال:1,000,000-\nحساب:11111\nمانده:2,000,000", base + 6 * minute),
                // Same amount but inflow: no attach.
                melli("بانك ملي ايران\nواریز:9,050,000+\nحساب:11111\nمانده:3,000,000", base + 7 * minute),
                // Same amount outflow but 20 minutes later: outside the window.
                melli("بانك ملي ايران\nانتقال:9,050,000-\nحساب:11111\nمانده:4,000,000", base + 20 * minute)
            )
            repo.importMessages(acc, messages, 0L, false, false)
            db.accountingDao().getSendersOnce(acc).forEach { repo.approveSender(it) }

            val txs = db.accountingDao().getTransactionsOnce(acc)
            assertEquals(4, txs.size)
            val withMerchant = txs.filter { it.merchantOrCounterparty.isNotBlank() }
            assertEquals(1, withMerchant.size)
            assertEquals("اسنپ پی", withMerchant.single().merchantOrCounterparty)
            assertEquals("OUT", withMerchant.single().direction)
            assertEquals(9_050_000L, withMerchant.single().amountRial)
            assertTrue(txs.none { it.merchantOrCounterparty.contains("123456") })
        } finally { db.close() }
    }
}
