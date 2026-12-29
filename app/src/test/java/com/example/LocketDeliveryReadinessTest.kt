package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MedicalServices
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.*
import com.example.core.modules.LocketModuleDescriptor
import com.example.core.modules.ModuleAttentionItem
import com.example.core.modules.ModuleRegistry
import com.example.core.modules.ModuleSearchHit
import com.example.core.notifications.LocketNotifications
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.modules.accounting.BankSmsBroadcastReceiver
import com.example.modules.accounting.DirectAndroidSmsSource
import com.example.modules.accounting.RawSmsInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocketDeliveryReadinessTest {

    @Test
    fun `manifest declares direct SMS permissions and passive exported receiver`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS)

        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue("RECEIVE_SMS must be declared for direct-install intake", perms.contains(Manifest.permission.RECEIVE_SMS))
        assertTrue("READ_SMS must be declared for 3-month import", perms.contains(Manifest.permission.READ_SMS))

        val receiver = pkgInfo.receivers?.firstOrNull { it.name == BankSmsBroadcastReceiver::class.java.name }
        assertNotNull("BankSmsBroadcastReceiver must be registered in manifest", receiver)
        assertTrue("Receiver must be exported for system SMS broadcasts", receiver!!.exported)
        assertEquals("android.permission.BROADCAST_SMS", receiver.permission)

        val resolved = pm.queryBroadcastReceivers(Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION), 0)
        val match = resolved.firstOrNull { it.activityInfo.name == BankSmsBroadcastReceiver::class.java.name }
        assertNotNull("Receiver must match SMS_RECEIVED_ACTION", match)
        assertTrue("Passive receiver must NOT use high priority; found ${match!!.priority}", match.priority <= 0)
    }

    @Test
    fun `persistent status notification shows Locket title with two-rate card and stays shade-only`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LocketNotifications.ensureChannels(context)
        val notif = LocketNotifications.buildPersistentStatusNotification(context)

        val title = notif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals("لاکت فعال است", title)
        assertFalse("Fallback text should summarize the two public rates", text.isNullOrBlank())
        assertTrue("Default fallback text should include USD", text!!.contains("دلار"))
        assertTrue("Default fallback text should include 18k Gold", text.contains("طلا ۱۸"))
        assertNotNull("Custom collapsed RemoteViews should be attached", notif.contentView)
        assertNotNull("Custom expanded RemoteViews should be attached", notif.bigContentView)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notif.visibility)
        assertTrue((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertEquals(LocketNotifications.GROUP_BANK_SMS, notif.group)
        assertTrue((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
    }

    @Test
    fun `direct SMS receiver spools encrypted candidates when locked and drops OTPs`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>() as LocketApplication
        val settingsStore = AppSettingsStore(app)
        val tempDir = java.nio.file.Files.createTempDirectory("locket_rx_spool").toFile()
        try {
            val spool = com.example.modules.accounting.LockedSmsSpool(
                tempDir,
                com.example.core.crypto.InMemoryKeystoreProvider()
            )

            // 1. Setup incomplete or tracking disabled => ignored
            settingsStore.update { it.copy(setupCompleted = false, smsTrackingEnabled = false) }
            val bankSms = RawSmsInput("TESTBANK", "واریز مبلغ 2,000,000 ریال مانده 8,000,000 ریال حساب ***0001", 1_750_000_000_000L)
            BankSmsBroadcastReceiver.handleIncomingSms(app, listOf(bankSms), spoolOverride = spool)
            assertEquals(0, spool.pendingCount())

            // 2. Enabled + DB locked => OTP ignored, bank SMS sealed in encrypted spool
            settingsStore.update { it.copy(setupCompleted = true, smsTrackingEnabled = true, activeAccountId = "acc_test_spool") }
            val otpSms = RawSmsInput("TESTBANK", "کد تایید شما: 998877 رمز پویا یکبار مصرف", 1_750_000_000_100L)
            BankSmsBroadcastReceiver.handleIncomingSms(app, listOf(otpSms, bankSms), spoolOverride = spool)
            assertEquals("Only bank transaction SMS should be queued; OTP must be dropped", 1, spool.pendingCount())

            val spoolFile = java.io.File(tempDir, "pending_encrypted_sms_v1.json")
            assertTrue(spoolFile.exists())
            val rawDisk = spoolFile.readText()
            assertFalse("Plaintext amount leaked to disk", rawDisk.contains("2,000,000"))
            assertFalse("Plaintext OTP leaked to disk", rawDisk.contains("998877"))
            assertFalse("Plaintext sender leaked to disk", rawDisk.contains("TESTBANK"))

            val drained = spool.drainAll()
            assertEquals(1, drained.size)
            assertEquals("TESTBANK", drained.first().sender)
            assertEquals(0, spool.pendingCount())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `direct SMS inbox source handles denied permission and filters 90-day window`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val source = DirectAndroidSmsSource(app)
        val now = 1_760_000_000_000L
        val since = now - DirectAndroidSmsSource.THREE_MONTHS_MS

        // Register a fake SMS inbox ContentProvider in Robolectric
        val rows = listOf(
            arrayOf<Any>("OLDBANK", "واریز قدیمی 100,000 ریال", since - 10_000L),
            arrayOf<Any>("NEWBANK", "واریز جدید 250,000 ریال مانده 500,000 ریال حساب ***0002", since + 10_000L)
        )
        ShadowContentResolver.registerProviderInternal(
            Telephony.Sms.Inbox.CONTENT_URI.authority,
            object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?
                ): Cursor {
                    val minDate = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                    val cursor = MatrixCursor(arrayOf(Telephony.Sms.Inbox.ADDRESS, Telephony.Sms.Inbox.BODY, Telephony.Sms.Inbox.DATE))
                    for (r in rows) {
                        if ((r[2] as Long) >= minDate) cursor.addRow(r)
                    }
                    return cursor
                }
                override fun getType(uri: Uri): String? = null
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
        )

        // Denied => empty gracefully
        shadowOf(app).denyPermissions(Manifest.permission.READ_SMS)
        assertTrue(source.readMessagesInWindow(since).isEmpty())

        // Granted => only messages inside 90-day window returned
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val imported = source.readMessagesInWindow(since)
        assertEquals(1, imported.size)
        assertEquals("NEWBANK", imported.first().sender)
    }

    @Test
    fun `sync record applier applies all modules deterministically and skips corrupt records`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "locket_applier_test.db"
        val db = LocketDatabase.buildForTests(context, name = dbName)
        try {
            val applier = SyncRecordApplier(db)
            val accId = "acc_sync_apply"

            val sender = BankSenderEntity("s1", accId, "TESTBANK", "mellat", "APPROVED", createdAt = 1500L, version = 2, updatedAt = 2000L)
            val bankAcc = BankAccountEntity("ba1", accId, "mellat", "حساب آزمایشی", "0001", 5_000_000L, 2000L, createdAt = 1500L, version = 1, updatedAt = 2000L)
            val tx = BankTransactionEntity(
                "tx1", accId, "ba1", "mellat", "fp_1", "CREDIT", 1_000_000L, 5_000_000L,
                occurredAt = 1500L, arrivalAt = 1500L, txType = "TRANSFER", channel = "SMS",
                createdAt = 1500L, version = 1, updatedAt = 2000L
            )
            val cat = CategoryEntity("${accId}_cat_test", accId, "تست", "EXPENSE", version = 1, updatedAt = 2000L)
            val note = NoteEntity("n1", accId, "یادداشت تست", "NOTE", "ct", "iv", createdAt = 1500L, version = 2, updatedAt = 2000L)
            val reminder = ReminderEntity(
                "r1", accId, "یادآور تست", "APPOINTMENT", targetJalaliYear = 1404,
                targetJalaliMonth = 5, targetJalaliDay = 10, nextTriggerAt = 3000L,
                createdAt = 1500L, version = 1, updatedAt = 2000L
            )
            val debt = DebtEntity(
                "d1", accId, "DEBT", "I_OWE", "شخص نمونه", "قرض تست", 3_000_000L,
                dueJalaliYear = 1404, dueJalaliMonth = 6, dueJalaliDay = 1,
                createdAt = 1500L, version = 1, updatedAt = 2000L
            )
            val payment = DebtPaymentEntity("p1", accId, "d1", 500_000L, "CASH", paidAt = 2500L, createdAt = 2500L)
            val vault = VaultItemEntity(
                "v1", accId, "LOGIN", "ورود نمونه", "user@test.local", secretEncrypted = "ct", secretIv = "iv",
                createdAt = 1500L, version = 1, updatedAt = 2000L
            )

            val records = listOf(
                SyncRecordSerializer.fromSender(sender),
                SyncRecordSerializer.fromBankAccount(bankAcc),
                SyncRecordSerializer.fromTransaction(tx),
                SyncRecordSerializer.fromCategory(cat),
                SyncRecordSerializer.fromNote(note),
                SyncRecordSerializer.fromReminder(reminder),
                SyncRecordSerializer.fromDebt(debt),
                SyncRecordSerializer.fromDebtPayment(payment),
                SyncRecordSerializer.fromVaultItem(vault),
                PlainSyncRecord(accId, SyncRecordSerializer.TYPE_NOTE, "bad_note", "{NOT_VALID_JSON", 1, 1000L)
            )

            val appliedCount = applier.applyPulledRecords(records)
            assertEquals(9, appliedCount)

            assertEquals("TESTBANK", db.accountingDao().getSendersOnce(accId).single().senderAddress)
            assertEquals(5_000_000L, db.accountingDao().getBankAccountsOnce(accId).single().latestBalanceRial)
            assertEquals(1_000_000L, db.accountingDao().findTransactionById("tx1")?.amountRial)
            assertEquals("تست", db.accountingDao().getCategoriesOnce(accId).single().nameFa)
            assertEquals("یادداشت تست", db.notebookDao().findNoteById("n1")?.title)
            assertEquals("یادآور تست", db.notebookDao().findReminderById("r1")?.title)
            assertEquals("قرض تست", db.notebookDao().findDebtById("d1")?.title)
            assertEquals(500_000L, db.notebookDao().findPaymentById("p1")?.amountRial)
            assertEquals("ورود نمونه", db.vaultDao().findById("v1")?.title)

            // Equal version tombstone beats non-deleted record and prevents resurrection
            val tombstone = SyncRecordSerializer.fromNote(note.copy(version = 2, deleted = true, updatedAt = 1000L))
            assertEquals(1, applier.applyPulledRecords(listOf(tombstone)))
            assertTrue(db.notebookDao().findNoteById("n1")!!.deleted)

            val staleResurrect = SyncRecordSerializer.fromNote(note.copy(version = 2, deleted = false, updatedAt = 9999L))
            assertEquals(0, applier.applyPulledRecords(listOf(staleResurrect)))
            assertTrue(db.notebookDao().findNoteById("n1")!!.deleted)

            // Strictly higher version supersedes
            val newerVersion = SyncRecordSerializer.fromNote(note.copy(title = "جدیدتر", version = 3, deleted = false, updatedAt = 5000L))
            assertEquals(1, applier.applyPulledRecords(listOf(newerVersion)))
            assertEquals("جدیدتر", db.notebookDao().findNoteById("n1")?.title)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `module registry plugs in a sixth custom module without touching existing ones`() {
        val baseModule = object : LocketModuleDescriptor {
            override val moduleId = "accounting"
            override val titleFa = "حسابداری"
            override val route = "accounting"
            override val icon = Icons.Rounded.MedicalServices
            override val order = 1
            override val syncRecordTypes = listOf("bank_transaction")
            override val backupSectionKeys = listOf("transactions")
        }
        val registry = ModuleRegistry(listOf(baseModule))

        val healthModule = object : LocketModuleDescriptor {
            override val moduleId = "health"
            override val titleFa = "سلامت"
            override val route = "health"
            override val icon = Icons.Rounded.MedicalServices
            override val order = 2
            override val syncRecordTypes = listOf("health_metric")
            override val backupSectionKeys = listOf("health")
        }
        registry.register(healthModule)
        registry.registerSearchProvider("health") { q ->
            if ("ویزیت".contains(q)) listOf(ModuleSearchHit("ویزیت پزشک", "فردا", "سلامت", "health")) else emptyList()
        }
        registry.registerAttentionProvider("health") {
            listOf(ModuleAttentionItem("h1", "چکاپ دوره‌ای", "نزدیک به موعد", "health", isUrgent = true))
        }
        registry.registerBadgeProvider("health") { 2 }

        assertEquals(2, registry.allModules().size)
        assertEquals("سلامت", registry.findById("health")?.titleFa)
        assertEquals(setOf("bank_transaction", "health_metric"), registry.allSyncRecordTypes())
        assertEquals(listOf("transactions", "health"), registry.allBackupSectionKeys())
        assertEquals(2, registry.badgeCountFor("health"))
        assertEquals(1, registry.searchAll("ویزیت").size)
        assertEquals(1, registry.collectAttentionItems().size)
    }

    @Test
    fun `rate limit and server errors never falsely claim wrong password or pin`() {
        val nonCredentialErrors = listOf(
            AppError.RateLimited,
            AppError.ServerUnavailable,
            AppError.NetworkOffline,
            AppError.ServerNotConfigured,
            AppError.Storage()
        )
        for (err in nonCredentialErrors) {
            val msg = err.userMessageFa
            assertFalse("Error ${err::class.simpleName} must not blame password: $msg", msg.contains("رمز عبور اشتباه"))
            assertFalse("Error ${err::class.simpleName} must not blame PIN: $msg", msg.contains("پین اشتباه"))
            assertFalse("Error ${err::class.simpleName} must not say wrong credentials: $msg", msg.contains("ایمیل یا رمز"))
        }
    }
}
