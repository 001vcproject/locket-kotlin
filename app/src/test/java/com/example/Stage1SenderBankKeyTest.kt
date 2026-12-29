package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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

/**
 * Sender approval is keyed by (canonical address, bank): a shared bulk
 * number must not let one bank's approval/rejection leak into another,
 * and address format variants must hit the same record.
 */
@RunWith(RobolectricTestRunner::class)
class Stage1SenderBankKeyTest {
    private fun db(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    @Test
    fun sharedBulkNumberApprovesPerBankOnly() = runBlocking {
        val db = db()
        try {
            val acc = "acc_shared_bulk"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val at = 1_750_000_060_000L
            repo.importMessages(
                acc,
                listOf(
                    RawSmsInput(
                        "3000",
                        "بانک ملت\nواریز 200,000 ریال\nحساب 1111\nمانده 900,000 ریال",
                        at
                    ),
                    RawSmsInput(
                        "3000",
                        "بانک سامان\nواریز 300,000 ریال\nحساب 2222\nمانده 800,000 ریال",
                        at + 60_000L
                    )
                ),
                0L, false, false
            )

            // One sender record per bank on the same number, both pending.
            val senders = db.accountingDao().getSendersOnce(acc)
            assertEquals(2, senders.size)
            assertEquals(setOf("mellat", "saman"), senders.map { it.bankId }.toSet())
            assertTrue(senders.all { it.status == "PENDING" })
            assertEquals(0, db.accountingDao().getTransactionsOnce(acc).size)

            // Approving Mellat activates only the Mellat transaction.
            repo.approveSender(senders.single { it.bankId == "mellat" })
            val visible = db.accountingDao().getTransactionsOnce(acc)
            assertEquals(1, visible.size)
            assertEquals("mellat", visible.single().bankId)
            assertEquals(1, db.accountingDao().observeBankAccounts(acc).first().size)

            // Rejecting Saman on the same number leaves Mellat untouched.
            val saman = db.accountingDao().getSendersOnce(acc).single { it.bankId == "saman" }
            repo.rejectSender(saman)
            assertEquals(1, db.accountingDao().getTransactionsOnce(acc).size)
            val after = db.accountingDao().getSendersOnce(acc)
            assertEquals("APPROVED", after.single { it.bankId == "mellat" }.status)
            assertEquals("REJECTED", after.single { it.bankId == "saman" }.status)
        } finally { db.close() }
    }

    @Test
    fun rejectedSenderCannotReturnUnderAddressVariant() = runBlocking {
        val db = db()
        try {
            val acc = "acc_variant_reject"
            val repo = AccountingRepository(db.accountingDao(), db.alertsDao())
            val at = 1_750_000_060_000L
            val body = "بانک ملت\nواریز 200,000 ریال\nحساب 1111\nمانده 900,000 ریال"
            repo.importMessages(acc, listOf(RawSmsInput("+98200033", body, at)), 0L, false, false)
            val sender = db.accountingDao().getSendersOnce(acc).single()
            repo.rejectSender(sender)

            // Same sender, national spelling: still rejected, nothing stored.
            repo.importMessages(
                acc,
                listOf(RawSmsInput("200033", body.replace("200,000", "250,000"), at + 60_000L)),
                0L, false, false
            )
            val senders = db.accountingDao().getSendersOnce(acc)
            assertEquals(1, senders.size)
            assertEquals("REJECTED", senders.single().status)
            assertEquals(0, db.accountingDao().getTransactionsOnce(acc).size)
            assertEquals(0, db.accountingDao().observeBankAccounts(acc).first().size)
        } finally { db.close() }
    }

    @Test
    fun migration5To6AllowsSameAddressForTwoBanks() {
        val dbName = "migration_5_6_test.db"
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `bank_senders` (" +
                                "`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, " +
                                "`senderAddress` TEXT NOT NULL, `bankId` TEXT NOT NULL, " +
                                "`status` TEXT NOT NULL, `autoApproved` INTEGER NOT NULL, " +
                                "`lastBalanceRial` INTEGER, `lastAmountRial` INTEGER, " +
                                "`lastDirection` TEXT, `lastMessageAt` INTEGER NOT NULL, " +
                                "`messageCount` INTEGER NOT NULL, `maskedTail` TEXT, " +
                                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                                "`version` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX IF NOT EXISTS " +
                                "`index_bank_senders_accountId_senderAddress` " +
                                "ON `bank_senders` (`accountId`, `senderAddress`)"
                        )
                        db.execSQL(
                            "INSERT INTO `bank_senders` VALUES " +
                                "('s1','acc1','3000','mellat','APPROVED',0,NULL,NULL,NULL,0,1,NULL,1,1,1,0)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val sqlDb = helper.writableDatabase
            LocketDatabase.MIGRATION_5_6.migrate(sqlDb)
            // Existing row preserved; same address for another bank now fits.
            sqlDb.execSQL(
                "INSERT INTO `bank_senders` VALUES " +
                    "('s2','acc1','3000','saman','PENDING',0,NULL,NULL,NULL,0,1,NULL,1,1,1,0)"
            )
            sqlDb.query("SELECT COUNT(*) FROM bank_senders").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(2, c.getInt(0))
            }
        } finally {
            helper.close()
            ctx.deleteDatabase(dbName)
        }
    }
}
