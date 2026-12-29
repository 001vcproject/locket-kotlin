package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.BankAccountEntity
import com.example.core.data.LocketDatabase
import com.example.core.sync.SyncRecordApplier
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.sync.SyncRecordSerializer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Card details: migration 6->7 keeps rows; sync round-trips the new fields. */
@RunWith(RobolectricTestRunner::class)
class CardDetailsMigrationSyncTest {

    @Test
    fun migration6To7PreservesAccountAndDefaultsCardDetails() {
        val dbName = "migration_6_7_test.db"
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `bank_accounts` (" +
                                "`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, " +
                                "`bankId` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                                "`maskedTail` TEXT NOT NULL, `latestBalanceRial` INTEGER NOT NULL, " +
                                "`latestBalanceAt` INTEGER NOT NULL, `includeInTotal` INTEGER NOT NULL, " +
                                "`hidden` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                                "`updatedAt` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                                "`deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "INSERT INTO `bank_accounts` VALUES " +
                                "('ba1','acc1','mellat','Mellat','1234',1000,1,1,0,1,1,1,0)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val sqlDb = helper.writableDatabase
            LocketDatabase.MIGRATION_6_7.migrate(sqlDb)
            sqlDb.query(
                "SELECT cardNumber, accountNumber, iban, expiry, cvv2, latestBalanceRial " +
                    "FROM bank_accounts WHERE id='ba1'"
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("", c.getString(0))
                assertEquals("", c.getString(1))
                assertEquals("", c.getString(2))
                assertEquals("", c.getString(3))
                assertEquals("", c.getString(4))
                assertEquals(1000L, c.getLong(5))
            }
        } finally {
            helper.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun syncRoundTripPreservesCardDetails() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val entity = BankAccountEntity(
                id = "ba_card", accountId = "acc_card", bankId = "mellat",
                displayName = "Mellat", maskedTail = "1234",
                createdAt = 1L, updatedAt = 2L, version = 3L,
                cardNumber = "6037990000001234", accountNumber = "1234567890",
                iban = "123456789012345678901234", expiry = "0907", cvv2 = "123"
            )
            val record = SyncRecordSerializer.fromBankAccount(entity)
            SyncRecordApplier(db).applyPulledRecords(listOf(record))
            val loaded = db.accountingDao().observeBankAccounts("acc_card").first().single()
            assertEquals(entity.cardNumber, loaded.cardNumber)
            assertEquals(entity.accountNumber, loaded.accountNumber)
            assertEquals(entity.iban, loaded.iban)
            assertEquals(entity.expiry, loaded.expiry)
            assertEquals(entity.cvv2, loaded.cvv2)
        } finally { db.close() }
    }

    @Test
    fun backupRoundTripPreservesCardDetails() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val entity = BankAccountEntity(
                id = "ba_backup", accountId = "acc_backup", bankId = "mellat",
                displayName = "Mellat", maskedTail = "1234",
                createdAt = 1L, updatedAt = 2L,
                cardNumber = "6037990000001234", accountNumber = "1234567890",
                iban = "123456789012345678901234", expiry = "0907", cvv2 = "123"
            )
            db.accountingDao().upsertBankAccount(entity)
            val dek = CryptoEngine.generateDek()
            val payload = EncryptedBackupManager.buildFullDatabasePayload(db, "acc_backup", dek)
            val blob = EncryptedBackupManager.exportEncrypted(
                payload, "BackupPass123", "test", kdfIterations = 1_500
            ).getOrNull()!!
            val decrypted = EncryptedBackupManager.decryptAndPreview(blob, "BackupPass123").getOrNull()!!
            db.clearAllTables()
            EncryptedBackupManager.restoreFullDatabasePayload(
                db, "acc_backup", CryptoEngine.generateDek(), decrypted.payloadJson
            )
            val loaded = db.accountingDao().getBankAccountsOnce("acc_backup").single()
            assertEquals(entity.cardNumber, loaded.cardNumber)
            assertEquals(entity.accountNumber, loaded.accountNumber)
            assertEquals(entity.iban, loaded.iban)
            assertEquals(entity.expiry, loaded.expiry)
            assertEquals(entity.cvv2, loaded.cvv2)
        } finally { db.close() }
    }
}
