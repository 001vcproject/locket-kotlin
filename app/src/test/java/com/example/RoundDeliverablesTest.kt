package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.DeviceSession
import com.example.core.account.DeviceSessionCleanup
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.LocalMockBackend
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.AppSettingsStore
import com.example.core.data.BankAccountEntity
import com.example.core.data.BankSenderEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.data.CategoryEntity
import com.example.core.data.LocketDatabase
import com.example.core.data.NoteEntity
import com.example.core.data.OtherAssetEntity
import com.example.core.data.ReminderEntity
import com.example.core.data.VaultItemEntity
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordCrypto
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.JalaliCalendar
import com.example.modules.accounting.CategoryRule
import com.example.modules.accounting.CategoryRuleStore
import com.example.modules.accounting.MonthlyReport
import com.example.modules.accounting.MonthlyReportExporter
import com.example.modules.notebook.ReminderScheduler
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoundDeliverablesTest {

    private val accountId = "acc-round-deliverables-test"
    private val dek = CryptoEngine.generateDek()

    private fun newDb(): LocketDatabase =
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LocketDatabase::class.java
        ).allowMainThreadQueries().build()

    // ------------------------------------------------------------------ 1. Multi-page PDF report

    @Test
    fun multiPagePdfReportIncludesAllCategoriesMerchantsAndTransactionsWithoutTruncation() {
        val year = 1405
        val month = 1
        val (mStart, _) = JalaliCalendar.monthBoundsMillis(year, month)

        val categories = (1..20).map { idx ->
            CategoryEntity(
                id = "cat-$idx",
                accountId = accountId,
                nameFa = "دسته‌بندی آزمایشی شماره $idx",
                kind = "EXPENSE",
                sortOrder = idx,
                updatedAt = mStart
            )
        }

        val longMerchant = "فروشگاه زنجیره‌ای بسیار بزرگ نمونه برای بررسی شکست خط در گزارش پی‌دی‌اف ماهانه لاکت شعبه مرکزی تهران"
        val txs = (1..65).map { idx ->
            val cat = categories[(idx - 1) % categories.size]
            val merchant = if (idx == 1) longMerchant else "پذیرنده شماره ${(idx - 1) % 20 + 1}"
            BankTransactionEntity(
                id = "tx-$idx",
                accountId = accountId,
                bankAccountId = "bank-1",
                bankId = "mellat",
                fingerprint = "fp-$idx",
                direction = if (idx % 7 == 0) "IN" else "OUT",
                amountRial = 1_000_000L * idx,
                feeRial = if (idx % 3 == 0) 60_000L else 0L,
                occurredAt = mStart + idx * 3_600_000L * 6,
                arrivalAt = mStart + idx * 3_600_000L * 6,
                txType = if (idx % 7 == 0) "TRANSFER" else "POS",
                channel = "POS",
                merchantOrCounterparty = merchant,
                categoryId = cat.id,
                createdAt = mStart,
                updatedAt = mStart
            )
        }

        val report = MonthlyReport(
            jalaliYear = year,
            jalaliMonth = month,
            incomeRial = txs.filter { it.direction == "IN" }.sumOf { it.amountRial },
            expenseRial = txs.filter { it.direction == "OUT" }.sumOf { it.amountRial },
            netRial = 0L,
            prevMonthNetRial = 0L,
            feeRial = txs.sumOf { it.feeRial },
            internalTransferRial = 0L,
            adjustmentRial = 0L,
            // Deliberately capped to simulate AccountingRepository.topMerchants (.take(5))
            categoryBreakdown = categories.take(5).map { it.nameFa to 10_000_000L },
            dailyBreakdown = emptyList(),
            topMerchants = (1..5).map { "پذیرنده شماره $it" to 5_000_000L }
        )

        val pages = MonthlyReportExporter.buildPdfLayout(
            report = report,
            forecast = null,
            transactions = txs,
            categories = categories,
            measureMerchant = { it.length * 4.6f },
            generatedAtLabel = "۱۵ فروردین ۱۴۰۵"
        )

        assertTrue("Expected multi-page PDF layout (>1 page), got ${pages.size}", pages.size > 1)
        val allItems = pages.flatMap { it.items }

        // ALL 20 categories present (no .take(12) cap)
        val kvLabels = allItems.filterIsInstance<MonthlyReportExporter.PdfLineItem.KeyValue>().map { it.label }
        for (cat in categories) {
            assertTrue("Missing category in PDF: ${cat.nameFa}", kvLabels.any { it.contains(cat.nameFa) })
        }

        // ALL 20 distinct merchants present (no .take(5)/.take(10) cap)
        assertTrue("Missing long merchant in PDF", kvLabels.any { it.contains("فروشگاه زنجیره‌ای") })
        for (m in 2..20) {
            assertTrue("Missing merchant #$m in PDF", kvLabels.any { it.contains("پذیرنده شماره $m") })
        }

        // ALL 65 transactions present
        val txRows = allItems.filterIsInstance<MonthlyReportExporter.PdfLineItem.TxRow>()
        assertEquals("PDF must include every single transaction without truncation", 65, txRows.size)

        // Long Persian merchant wraps across multiple lines
        val wrappedLong = txRows.first { it.merchantLines.joinToString(" ").contains("فروشگاه زنجیره‌ای") }
        assertTrue("Long Persian merchant should wrap into multiple lines", wrappedLong.merchantLines.size > 1)

        // Continuation pages with transactions repeat TxTableHeader
        val pagesWithTxRows = pages.filter { p -> p.items.any { it is MonthlyReportExporter.PdfLineItem.TxRow } }
        assertTrue("Transactions should span multiple pages", pagesWithTxRows.size > 1)
        for (page in pagesWithTxRows) {
            assertTrue(
                "Page ${page.pageNumber} with transaction rows must repeat TxTableHeader",
                page.items.any { it is MonthlyReportExporter.PdfLineItem.TxTableHeader }
            )
        }
    }

    @Test
    fun wrapTextLinesHandlesEmptyLongWordAndNormalPersianText() {
        assertEquals(listOf("—"), MonthlyReportExporter.wrapTextLines("   ", 100f) { it.length * 5f })
        val wrapped = MonthlyReportExporter.wrapTextLines("ABCDEFGHIJKLMNOPQRSTUVWXYZ", 30f) { it.length * 5f }
        assertTrue("Single oversized token must break safely across lines", wrapped.size > 1)
    }

    // ------------------------------------------------------------------ 2. Category rules sync + backup

    @Test
    fun categoryRulesRoundTripSyncCryptoAndTombstoneMerge() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val settingsStore = AppSettingsStore(ctx)
        val db = newDb()
        try {
            val rule = CategoryRule(
                id = "rule-snapp",
                keyword = "اسنپ",
                categoryId = "cat-transport",
                enabled = true,
                version = 2L,
                updatedAt = 2_000L,
                deleted = false
            )
            // Serializer + AAD v2 crypto round-trip
            val plain = SyncRecordSerializer.fromCategoryRule(accountId, rule)
            assertEquals(SyncRecordSerializer.TYPE_CATEGORY_RULE, plain.recordType)
            val cipher = SyncRecordCrypto.encrypt(plain, dek)
            val env = EncryptedEnvelope(
                accountId = accountId,
                recordType = plain.recordType,
                recordId = plain.recordId,
                ciphertextBase64 = cipher.ciphertextBase64,
                ivBase64 = cipher.ivBase64,
                version = plain.version,
                updatedAt = plain.updatedAt,
                deleted = plain.deleted,
                originDeviceId = "phone-a"
            )
            val decrypted = SyncRecordCrypto.decrypt(env, dek)
            assertTrue(decrypted is AppResult.Ok)

            // Apply on second device via SyncRecordApplier
            settingsStore.update { it.copy(categoryRulesJson = "[]") }
            val applier = SyncRecordApplier(db, settingsStore = settingsStore)
            val applied = applier.applyPulledRecords(
                listOf(plain.copy(jsonPayload = (decrypted as AppResult.Ok).value))
            )
            assertEquals(1, applied)
            val activeAfterAdd = CategoryRuleStore.parse(settingsStore.settings.value.categoryRulesJson)
            assertEquals(1, activeAfterAdd.size)
            assertEquals("اسنپ", activeAfterAdd.first().keyword)

            // Older version must NOT overwrite
            val staleRule = rule.copy(keyword = "قدیمی", version = 1L, updatedAt = 9_999L)
            applier.applyPulledRecords(listOf(SyncRecordSerializer.fromCategoryRule(accountId, staleRule)))
            assertEquals("اسنپ", CategoryRuleStore.parse(settingsStore.settings.value.categoryRulesJson).first().keyword)

            // Tombstone at equal version wins and clears sensitive payload
            val tombstone = rule.copy(version = 2L, updatedAt = 2_000L, deleted = true)
            val tombPlain = SyncRecordSerializer.fromCategoryRule(accountId, tombstone)
            assertTrue(tombPlain.deleted)
            assertFalse(tombPlain.jsonPayload.contains("اسنپ"))
            applier.applyPulledRecords(listOf(tombPlain))
            assertTrue("Tombstone must hide rule from active parse()", CategoryRuleStore.parse(settingsStore.settings.value.categoryRulesJson).isEmpty())
            assertTrue("Tombstone must remain in parseAll()", CategoryRuleStore.parseAll(settingsStore.settings.value.categoryRulesJson).any { it.id == "rule-snapp" && it.deleted })
        } finally {
            db.close()
        }
    }

    @Test
    fun encryptedBackupRoundTripsCategoryRulesAndStillRestoresLegacyV2WithoutThem() = runBlocking {
        val db = newDb()
        val restoreDb = newDb()
        try {
            val rules = listOf(
                CategoryRule(id = "r1", keyword = "دیجی‌کالا", categoryId = "cat-shop", enabled = true, version = 3L, updatedAt = 3_000L),
                CategoryRule(id = "r2", keyword = "قبض", categoryId = "cat-bills", enabled = false, version = 2L, updatedAt = 2_500L),
                CategoryRule(id = "r3", keyword = "حذف‌شده", categoryId = "cat-x", enabled = false, version = 4L, updatedAt = 4_000L, deleted = true)
            )
            val rulesJson = CategoryRuleStore.encode(rules)
            val payload = EncryptedBackupManager.buildFullDatabasePayload(db, accountId, dek, rulesJson)
            val exported = EncryptedBackupManager.exportEncrypted(
                contentJson = payload,
                passphrase = "SafePassword123!",
                accountDisplayName = "کاربر نمونه",
                kdfIterations = 10_000
            )
            assertTrue(exported is AppResult.Ok)
            val backupText = (exported as AppResult.Ok).value

            val verify = EncryptedBackupManager.verifyIntegrity(backupText, "SafePassword123!")
            assertTrue("Backup verifyIntegrity failed: ${verify.issuesFa}", verify.valid)

            val preview = EncryptedBackupManager.decryptAndPreview(backupText, "SafePassword123!")
            assertTrue(preview is AppResult.Ok)
            val decrypted = (preview as AppResult.Ok).value
            assertEquals(3, decrypted.preview.categoryRuleCount) // counts array length including tombstone

            var mergedOut: List<CategoryRule>? = null
            val summary = EncryptedBackupManager.restoreFullDatabasePayload(
                db = restoreDb,
                accountId = accountId,
                dek = dek,
                data = decrypted.payloadJson,
                existingCategoryRulesJson = CategoryRuleStore.encode(
                    listOf(CategoryRule(id = "r-local", keyword = "اسنپ", categoryId = "cat-move", version = 1L, updatedAt = 1_000L))
                ),
                onCategoryRulesMerged = { mergedOut = it }
            )
            assertEquals(3, summary.restoredCategoryRules)
            assertNotNull(mergedOut)
            val merged = mergedOut!!
            assertTrue("Local rule must be preserved via union merge", merged.any { it.id == "r-local" })
            assertTrue("Backup rule r1 must be restored", merged.any { it.id == "r1" && it.keyword == "دیجی‌کالا" })
            assertTrue("Tombstone r3 must stay tombstoned", merged.any { it.id == "r3" && it.deleted })

            // Legacy v2 backup JSON without "categoryRules" must restore cleanly without wiping local rules
            val legacyJson = EncryptedBackupManager.buildFullDatabasePayload(db, accountId, dek, "[]").apply {
                remove("categoryRules")
            }
            var legacyCallbackInvoked = false
            val legacySummary = EncryptedBackupManager.restoreFullDatabasePayload(
                db = restoreDb,
                accountId = accountId,
                dek = dek,
                data = legacyJson,
                existingCategoryRulesJson = CategoryRuleStore.encode(
                    listOf(CategoryRule(id = "keep-me", keyword = "مترو", categoryId = "cat-move", version = 1L, updatedAt = 1_000L))
                ),
                onCategoryRulesMerged = { legacyCallbackInvoked = true }
            )
            assertEquals(0, legacySummary.restoredCategoryRules)
            assertFalse("Legacy backup without categoryRules must leave local rules untouched", legacyCallbackInvoked)
        } finally {
            db.close()
            restoreDb.close()
        }
    }

    // ------------------------------------------------------------------ 3. Old devices cleanup

    @Test
    fun deviceSessionCleanupFlagsStaleAndDuplicatesWhileProtectingCurrent() {
        val now = 1_800_000_000_000L
        val day = 86_400_000L
        val devices = listOf(
            DeviceSession("cur", accountId, "Pixel 9", "android", now - 90 * day, now - 40 * day, null, isCurrent = true),
            DeviceSession("dup-of-cur", accountId, "  pixel   9  ", "ANDROID", now - 50 * day, now - 10 * day, null, isCurrent = false),
            DeviceSession("fresh-other", accountId, "Laptop", "windows", now - 5 * day, now - 1 * day, null, isCurrent = false),
            DeviceSession("dup-old", accountId, "Laptop", "windows", now - 20 * day, now - 12 * day, null, isCurrent = false),
            DeviceSession("stale-only", accountId, "Old Tablet", "android", now - 100 * day, now - 35 * day, null, isCurrent = false),
            DeviceSession("revoked-stale", accountId, "Revoked Phone", "android", now - 120 * day, now - 60 * day, now - 55 * day, isCurrent = false)
        )

        val result = DeviceSessionCleanup.classify(devices, now, staleThresholdDays = 30L)
        assertFalse("Current device must NEVER be stale-flagged", "cur" in result.staleIds)
        assertFalse("Current device must NEVER be duplicate-flagged", "cur" in result.duplicateIds)
        assertTrue("Duplicate of current must be flagged", "dup-of-cur" in result.duplicateIds)
        assertTrue("Older duplicate Laptop must be flagged", "dup-old" in result.duplicateIds)
        assertFalse("Newest Laptop must be kept", "fresh-other" in result.cleanupTargetIds)
        assertTrue("35-day-inactive tablet must be flagged stale", "stale-only" in result.staleIds)
        assertFalse("Already revoked device must be ignored", "revoked-stale" in result.cleanupTargetIds)
    }

    // ------------------------------------------------------------------ 4. Two-device merge hardening

    @Test
    fun twoDeviceUnionMergeProtectsLiveRecordsFromCrossIdTombstonesAndSchedulesRemindersAfterCommit() = runBlocking {
        val dbA = newDb()
        val dbB = newDb()
        try {
            val now = 1_750_000_000_000L
            // Device A creates canonical bank account, sender, asset, note, vault item, and reminder
            val accA = BankAccountEntity(
                id = "acc-mellat-canon", accountId = accountId, bankId = "mellat",
                displayName = "ملت اصلی", maskedTail = "1234",
                latestBalanceRial = 50_000_000L, latestBalanceAt = now,
                createdAt = now - 10_000L, updatedAt = now, version = 2L
            )
            val senderA = BankSenderEntity(
                id = "snd-mellat-canon", accountId = accountId, senderAddress = "+98200033",
                bankId = "mellat", status = "APPROVED",
                createdAt = now - 10_000L, updatedAt = now, version = 2L
            )
            val assetA = OtherAssetEntity(
                id = "asset-a", accountId = accountId, assetKey = "geram18",
                unitFa = "گرم", quantity = 5.0,
                createdAt = now - 5_000L, updatedAt = now, version = 1L
            )
            val noteEnc = CryptoEngine.encryptString("یادداشت گوشی اول", dek)
            val noteA = NoteEntity(
                id = "note-a", accountId = accountId, title = "یادداشت A", noteType = "NOTE",
                bodyEncrypted = noteEnc.ciphertextBase64, bodyIv = noteEnc.ivBase64,
                createdAt = now - 5_000L, updatedAt = now, version = 1L
            )
            val vaultEnc = CryptoEngine.encryptString("fake-pass-a", dek)
            val vaultA = VaultItemEntity(
                id = "vault-a", accountId = accountId, itemKind = "EMAIL", title = "a@example.com",
                usernameOrLabel = "a@example.com", websiteOrApp = "example.com",
                secretEncrypted = vaultEnc.ciphertextBase64, secretIv = vaultEnc.ivBase64,
                createdAt = now - 5_000L, updatedAt = now, version = 1L
            )
            val remA = ReminderEntity(
                id = "rem-a", accountId = accountId, title = "یادآور مشترک",
                reminderType = "CUSTOM", targetJalaliYear = 1405, targetJalaliMonth = 2,
                targetJalaliDay = 10, nextTriggerAt = now + 86_400_000L,
                createdAt = now - 5_000L, updatedAt = now, version = 1L
            )

            dbA.accountingDao().upsertBankAccount(accA)
            dbA.accountingDao().upsertSender(senderA)
            dbA.assetsDao().upsertOtherAsset(assetA)
            dbA.notebookDao().upsertNote(noteA)
            dbA.vaultDao().upsertItem(vaultA)
            dbA.notebookDao().upsertReminder(remA)

            val scheduledIds = mutableListOf<String>()
            val cancelledIds = mutableListOf<String>()
            val fakeScheduler = object : ReminderScheduler {
                override fun schedule(reminder: ReminderEntity) { scheduledIds.add(reminder.id) }
                override fun cancel(reminderId: String) { cancelledIds.add(reminderId) }
            }

            val applierB = SyncRecordApplier(dbB, reminderScheduler = fakeScheduler)
            val fromA = listOf(
                SyncRecordSerializer.fromBankAccount(accA),
                SyncRecordSerializer.fromSender(senderA),
                SyncRecordSerializer.fromOtherAsset(assetA),
                SyncRecordSerializer.fromNote(noteA),
                SyncRecordSerializer.fromVaultItem(vaultA),
                SyncRecordSerializer.fromReminder(remA)
            )
            assertEquals(6, applierB.applyPulledRecords(fromA))
            assertEquals(listOf("rem-a"), scheduledIds)

            // Regression check for Bug #1 & #2:
            // A tombstone for a DIFFERENT duplicate recordId must NOT delete live canonical records on Device B!
            val dupAccTombstone = SyncRecordSerializer.fromBankAccount(
                accA.copy(id = "acc-mellat-dup-other-id", deleted = true, version = 9L, updatedAt = now + 90_000L)
            )
            val dupSenderTombstone = SyncRecordSerializer.fromSender(
                senderA.copy(id = "snd-mellat-dup-other-id", deleted = true, version = 9L, updatedAt = now + 90_000L)
            )
            applierB.applyPulledRecords(listOf(dupAccTombstone, dupSenderTombstone))
            val bAccounts = dbB.accountingDao().getBankAccountsIncludingDeleted(accountId)
            val bCanonAcc = bAccounts.firstOrNull { it.id == "acc-mellat-canon" }
            assertNotNull("Expected acc-mellat-canon in $bAccounts", bCanonAcc)
            assertFalse("Cross-ID bank account tombstone must NOT delete live canonical account", bCanonAcc!!.deleted)

            val bSenders = dbB.accountingDao().getSendersIncludingDeleted(accountId)
            val bCanonSender = bSenders.firstOrNull { it.id == "snd-mellat-canon" }
            assertNotNull("Expected snd-mellat-canon in $bSenders", bCanonSender)
            assertFalse("Cross-ID bank sender tombstone must NOT delete live canonical sender", bCanonSender!!.deleted)

            // Device B adds its own records; union-merge onto Device A without losing A's records
            val assetB = OtherAssetEntity(
                id = "asset-b", accountId = accountId, assetKey = "price_dollar_rl",
                unitFa = "دلار", quantity = 200.0,
                createdAt = now + 1_000L, updatedAt = now + 1_000L, version = 1L
            )
            dbB.assetsDao().upsertOtherAsset(assetB)
            val applierA = SyncRecordApplier(dbA)
            applierA.applyPulledRecords(listOf(SyncRecordSerializer.fromOtherAsset(assetB)))
            assertEquals(2, dbA.assetsDao().getOtherAssetsOnce(accountId).size)

            // Matching-ID tombstone on reminder DOES propagate & cancels OS alarm
            val remTomb = SyncRecordSerializer.fromReminder(
                remA.copy(deleted = true, version = 2L, updatedAt = now + 2_000L)
            )
            applierB.applyPulledRecords(listOf(remTomb))
            val bReminders = dbB.notebookDao().getRemindersIncludingDeleted(accountId)
            val bRemA = bReminders.firstOrNull { it.id == "rem-a" }
            assertNotNull("Expected rem-a in $bReminders", bRemA)
            assertTrue(bRemA!!.deleted)
            assertEquals(listOf("rem-a"), cancelledIds)
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun wrongInviteCodeIsRejectedAndOfflinePinUnlockWorksWithoutNetwork() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "invite_test_${System.nanoTime()}")
        try {
            val backend = LocalMockBackend(tempDir, kdfIterations = 1_000)
            // First account creates admin (no invite required for bootstrap)
            val admin = backend.register("admin@fake.test", "AdminPass123!", "مدیر", null, "Admin Phone")
            assertTrue(admin is AppResult.Ok)
            // Second account with wrong invite code must be rejected
            val bad = backend.register("second@fake.test", "SecondPass123!", "دوم", "INVALID-CODE", "Second Phone")
            assertTrue(
                "Wrong invite code must fail registration, got $bad",
                bad is AppResult.Err && (bad.error is AppError.InviteInvalidOrExpired || bad.error is AppError.InviteRequired)
            )

            // Offline PIN unlock works strictly from local wrapped key material
            val pinManager = PinLockManager(ctx, InMemoryKeystoreProvider(), pinKdfIterations = 1_000)
            val testAccount = "offline-pin-test-${System.nanoTime()}"
            val accountDek = CryptoEngine.generateDek()
            val dbKey = pinManager.generateDatabaseKey()
            pinManager.storePinWrappedKeys(testAccount, "2580", accountDek, dbKey)
            val unlocked = pinManager.unlockKeysWithPin(testAccount, "2580")
            assertTrue("Offline PIN unlock should succeed", unlocked is AppResult.Ok)
            val material = (unlocked as AppResult.Ok).value
            assertTrue(material.accountDek.contentEquals(accountDek))
            assertTrue(material.databaseKey.contentEquals(dbKey))
            material.zeroize()
            pinManager.wipeAccountCompletely(testAccount)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
