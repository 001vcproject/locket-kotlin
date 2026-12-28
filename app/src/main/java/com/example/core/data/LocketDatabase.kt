package com.example.core.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

/**
 * Versioned SQLCipher-encrypted local Room database for Locket (single source of truth on device).
 *
 * Security invariants:
 * - Entire SQLite file is encrypted at rest via SQLCipher (AES-256-CBC + HMAC-SHA512).
 * - The 32-byte random database master key is NEVER stored in plaintext: it is wrapped by
 *   (a) a PBKDF2-HMAC-SHA256 key derived from the user's 4/6-digit PIN, and
 *   (b) a Strong BiometricPrompt `CryptoObject` key inside Android Keystore.
 * - Sensitive fields (note bodies, vault secrets, TOTP keys, vault notes) are additionally
 *   encrypted with the per-account DEK using AES-256-GCM.
 * - Excluded from Android OS cloud backup and device transfer.
 * - Versioned migrations only — zero destructive fallbacks.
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
        AppAlertEntity::class,
        SyncOutboxEntity::class,
        SyncQuarantineEntity::class,
        SyncMetaEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class LocketDatabase : RoomDatabase() {
    abstract fun accountingDao(): AccountingDao
    abstract fun notebookDao(): NotebookDao
    abstract fun vaultDao(): VaultDao
    abstract fun alertsDao(): AlertsDao
    abstract fun syncDao(): SyncDao

    companion object {
        const val DB_NAME = "locket_local.db"

        /**
         * Explicit versioned migration 1 -> 2:
         * Adds persistent encrypted sync outbox, quarantine table, and per-account pull watermark.
         * Preserves all existing Accounting, Notebook, Vault, and Alert records untouched.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_outbox` (
                        `accountId` TEXT NOT NULL,
                        `recordType` TEXT NOT NULL,
                        `recordId` TEXT NOT NULL,
                        `ciphertextBase64` TEXT NOT NULL,
                        `ivBase64` TEXT NOT NULL,
                        `version` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deleted` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL,
                        `enqueuedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`, `recordType`, `recordId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_outbox_accountId_enqueuedAt` ON `sync_outbox` (`accountId`, `enqueuedAt`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_quarantine` (
                        `accountId` TEXT NOT NULL,
                        `recordType` TEXT NOT NULL,
                        `recordId` TEXT NOT NULL,
                        `reasonFa` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`, `recordType`, `recordId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_meta` (
                        `accountId` TEXT NOT NULL,
                        `lastPulledAt` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Explicit versioned migration 2 -> 3:
         * - bank_transactions: adds pendingApproval & senderAddress for safe deferred sender approval (T08).
         * - reminders: adds anchorDay to eliminate short-month recurrence drift (T21).
         * - sync_meta: adds lastPulledSeq for monotonic server sequence pagination (T14).
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `bank_transactions` ADD COLUMN `pendingApproval` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `bank_transactions` ADD COLUMN `senderAddress` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `reminders` ADD COLUMN `anchorDay` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `reminders` SET `anchorDay` = `targetJalaliDay` WHERE `anchorDay` = 0")
                db.execSQL("ALTER TABLE `sync_meta` ADD COLUMN `lastPulledSeq` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

        @Volatile private var instance: LocketDatabase? = null
        @Volatile private var activeDbName: String? = null

        @Volatile private var nativeSqlCipherLoaded = false

        private fun ensureSqlCipherLoaded() {
            if (!nativeSqlCipherLoaded) {
                synchronized(this) {
                    if (!nativeSqlCipherLoaded) {
                        System.loadLibrary("sqlcipher")
                        nativeSqlCipherLoaded = true
                    }
                }
            }
        }

        /** Deterministic, path-safe per-account database filename (prevents cross-account DB collisions). */
        fun databaseNameForAccount(accountId: String): String {
            val hash = com.example.core.crypto.CryptoEngine.sha256Hex(accountId).take(16)
            return "locket_acc_$hash.db"
        }

        fun databaseFile(context: Context): File = context.getDatabasePath(DB_NAME)

        fun databaseFileForAccount(context: Context, accountId: String): File =
            context.getDatabasePath(databaseNameForAccount(accountId))

        /** Deletes database file and SQLite sidecar files (-wal, -shm, -journal) for an account. */
        fun deleteDatabaseFilesForAccount(context: Context, accountId: String) {
            val dbName = databaseNameForAccount(accountId)
            val base = context.getDatabasePath(dbName)
            synchronized(this) {
                if (activeDbName == dbName) {
                    runCatching { instance?.close() }
                    instance = null
                    activeDbName = null
                }
            }
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                val f = File(base.path + suffix)
                if (f.exists()) runCatching { f.delete() }
            }
        }

        /** Deletes legacy single-file DB if an incomplete setup left it behind. */
        fun deleteLegacyDatabaseFiles(context: Context) {
            val base = context.getDatabasePath(DB_NAME)
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                val f = File(base.path + suffix)
                if (f.exists()) runCatching { f.delete() }
            }
        }

        /** Returns the currently open encrypted database handle, or null while locked. */
        fun getOpenInstanceOrNull(): LocketDatabase? = instance

        fun isCurrentlyOpen(): Boolean = instance != null

        /**
         * Opens (or returns) the SQLCipher-encrypted database using [passphraseBytes].
         * When [accountId] is provided, opens that account's isolated DB file.
         * Immediately runs `SELECT 1` to prove the key unlocks the file; on failure, closes
         * cleanly and rethrows so callers never swallow a corrupted/wrong-key open.
         * NEVER falls back to unencrypted SQLite.
         */
        fun openEncrypted(
            context: Context,
            passphraseBytes: ByteArray,
            accountId: String? = null
        ): LocketDatabase {
            require(passphraseBytes.isNotEmpty()) { "Database key must not be empty" }
            ensureSqlCipherLoaded()
            val dbName = if (!accountId.isNullOrBlank()) databaseNameForAccount(accountId) else DB_NAME
            return synchronized(this) {
                val existing = instance
                if (existing != null && activeDbName == dbName) {
                    return@synchronized existing
                }
                if (existing != null) {
                    runCatching { existing.close() }
                    instance = null
                    activeDbName = null
                }
                val db = buildWithFactory(
                    context = context.applicationContext,
                    dbName = dbName,
                    factory = SupportOpenHelperFactory(passphraseBytes.copyOf())
                )
                try {
                    db.openHelper.writableDatabase.query("SELECT 1").use { cursor ->
                        check(cursor.moveToFirst()) { "Encrypted database verification query returned empty." }
                    }
                    instance = db
                    activeDbName = dbName
                    db
                } catch (t: Throwable) {
                    runCatching { db.close() }
                    instance = null
                    activeDbName = null
                    throw t
                }
            }
        }

        /** Test-only constructor allowing a custom [SupportSQLiteOpenHelper.Factory] in Robolectric JVM tests. */
        internal fun buildForTests(
            context: Context,
            name: String = DB_NAME,
            factory: SupportSQLiteOpenHelper.Factory? = null
        ): LocketDatabase {
            val builder = Room.databaseBuilder(
                context.applicationContext,
                LocketDatabase::class.java,
                name
            ).addMigrations(*ALL_MIGRATIONS)
            if (factory != null) {
                builder.openHelperFactory(factory)
            }
            return builder.build()
        }

        private fun buildWithFactory(
            context: Context,
            dbName: String,
            factory: SupportSQLiteOpenHelper.Factory
        ): LocketDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                LocketDatabase::class.java,
                dbName
            )
                .openHelperFactory(factory)
                .addMigrations(*ALL_MIGRATIONS)
                .build()

        /** Closes the active SQLCipher database handle and clears the in-memory reference on lock/sign-out. */
        fun closeAndRelease() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
                activeDbName = null
            }
        }

        /** Reads the raw first 16 bytes of the SQLite file to verify encryption header state. */
        fun hasPlaintextSqliteHeader(file: File): Boolean {
            if (!file.exists() || file.length() < 16L) return false
            val header = ByteArray(16)
            file.inputStream().use { input ->
                val read = input.read(header)
                if (read < 16) return false
            }
            val magic = String(header, Charsets.US_ASCII)
            return magic == "SQLite format 3\u0000"
        }
    }
}
