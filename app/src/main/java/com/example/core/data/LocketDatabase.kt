package com.example.core.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Versioned local Room database for Locket (single source of truth on device).
 *
 * Security notes:
 * - Excluded from Android OS cloud backup and device transfer.
 * - Sensitive fields (note bodies, vault secrets, TOTP keys, vault notes) are stored strictly
 *   as AES-256-GCM ciphertext encrypted with the per-account DEK.
 * - Never stores OTP codes, raw bank SMS text, full account numbers, PINs, or master keys.
 */
@Database(
    entities = [
        BankSenderEntity::class,
        BankAccountEntity::class,
        BankTransactionEntity::class,
        CategoryEntity::class,
        SuggestionRuleEntity::class,
        ReviewQueueEntity::class,
        DiscrepancyEntity::class,
        OtpMerchantHintEntity::class,
        NoteEntity::class,
        ReminderEntity::class,
        DebtEntity::class,
        DebtPaymentEntity::class,
        RejectedLinkEntity::class,
        VaultItemEntity::class,
        AppAlertEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class LocketDatabase : RoomDatabase() {
    abstract fun accountingDao(): AccountingDao
    abstract fun notebookDao(): NotebookDao
    abstract fun vaultDao(): VaultDao
    abstract fun alertsDao(): AlertsDao

    companion object {
        @Volatile private var instance: LocketDatabase? = null

        fun getInstance(context: Context): LocketDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    LocketDatabase::class.java,
                    "locket_local.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { instance = it }
            }
    }
}
