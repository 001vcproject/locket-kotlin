package com.example

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.LocalMockBackend
import com.example.core.data.BankAccountEntity
import com.example.core.data.BankSenderEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.data.LocketDatabase
import com.example.core.data.MarketRateEntity
import com.example.core.data.NoteEntity
import com.example.core.data.OtherAssetEntity
import com.example.core.data.VaultItemEntity
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.Money
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.MarketRatesRepository
import com.example.modules.assets.MarketRatesStatus
import com.example.modules.assets.OtherAssetsRepository
import com.example.modules.assets.TgjuRateClient
import com.example.ui.screens.BankAccountsOverviewSection
import com.example.ui.screens.DailyRatesCard
import com.example.ui.screens.OtherAssetsSection
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocketTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h800dp")
class LocketAssetsAndSyncTest {

    @get:Rule
    val composeRule = createComposeRule()

    // --- Pillar 2: AssetCatalog & exact BigDecimal valuation math ---

    @Test
    fun `AssetCatalog parseQuantityInput accepts Persian Arabic Latin decimals and rejects invalid values`() {
        assertEquals(2.5, AssetCatalog.parseQuantityInput("2.5")!!, 0.00001)
        assertEquals(2.5, AssetCatalog.parseQuantityInput("۲٫۵")!!, 0.00001)
        assertEquals(3.75, AssetCatalog.parseQuantityInput("٣,٧٥")!!, 0.00001)
        assertEquals(12.0, AssetCatalog.parseQuantityInput("۱۲")!!, 0.00001)
        assertNull(AssetCatalog.parseQuantityInput(""))
        assertNull(AssetCatalog.parseQuantityInput("0"))
        assertNull(AssetCatalog.parseQuantityInput("-5"))
        assertNull(AssetCatalog.parseQuantityInput("abc"))
        assertNull(AssetCatalog.parseQuantityInput("1000000001"))
    }

    @Test
    fun `AssetCatalog formatQuantityFa trims noisy zeros and formats Persian digits`() {
        assertEquals("۲ گرم", AssetCatalog.formatQuantityFa(2.0, "گرم"))
        assertEquals("۲٫۵ گرم", AssetCatalog.formatQuantityFa(2.5, "گرم"))
        assertEquals("۳ عدد", AssetCatalog.formatQuantityFa(3.0, "عدد"))
        assertEquals("۱۰۰ دلار", AssetCatalog.formatQuantityFa(100.0, "دلار"))
    }

    @Test
    fun `OtherAssetsRepository computes exact BigDecimal valuation and never invents missing prices`() {
        val now = 1_750_000_000_000L
        val rates = mapOf(
            "geram18" to MarketRateEntity("geram18", 65_000_000L, 1.5, "UP", "12:00", now),
            "price_dollar_rl" to MarketRateEntity("price_dollar_rl", 850_000L, -0.4, "DOWN", "12:00", now)
        )
        val gold = OtherAssetEntity(
            id = "a1", accountId = "acc", assetKey = "geram18", unitFa = "گرم",
            quantity = 2.5, createdAt = now, updatedAt = now
        )
        val usd = OtherAssetEntity(
            id = "a2", accountId = "acc", assetKey = "price_dollar_rl", unitFa = "دلار",
            quantity = 100.0, createdAt = now, updatedAt = now
        )
        val unpricedCoin = OtherAssetEntity(
            id = "a3", accountId = "acc", assetKey = "sekee", unitFa = "عدد",
            quantity = 1.0, createdAt = now, updatedAt = now
        )
        val customPriced = OtherAssetEntity(
            id = "a4", accountId = "acc", assetKey = AssetCatalog.CUSTOM_KEY,
            customName = "صندوق طلا", unitFa = "سهم",
            quantity = 10.0, manualUnitPriceRial = 5_000_000L,
            createdAt = now, updatedAt = now
        )
        val deletedGold = gold.copy(id = "a5", quantity = 999.0, deleted = true)

        // 2.5 * 65,000,000 = 162,500,000 Rial
        assertEquals(162_500_000L, OtherAssetsRepository.computeHoldingValueRial(gold, rates))
        // 100 * 850,000 = 85,000,000 Rial
        assertEquals(85_000_000L, OtherAssetsRepository.computeHoldingValueRial(usd, rates))
        // Missing TGJU rate MUST return null (never 0 or fake price)
        assertNull(OtherAssetsRepository.computeHoldingValueRial(unpricedCoin, rates))
        // Custom asset uses manual price
        assertEquals(50_000_000L, OtherAssetsRepository.computeHoldingValueRial(customPriced, rates))

        val portfolio = OtherAssetsRepository.computePortfolioValuation(
            listOf(gold, usd, unpricedCoin, customPriced, deletedGold),
            rates
        )
        assertEquals(162_500_000L + 85_000_000L + 50_000_000L, portfolio.totalRial)
        assertEquals(3, portfolio.valuedCount)
        assertEquals(1, portfolio.unpricedCount)
        assertTrue(portfolio.hasAnyRate)

        // Decimal rounding check: 0.333 * 1000 = 333
        assertEquals(333L, OtherAssetsRepository.computeHoldingValueRial(0.333, 1000L))
        // Invalid quantity / price return null
        assertNull(OtherAssetsRepository.computeHoldingValueRial(0.0, 1000L))
        assertNull(OtherAssetsRepository.computeHoldingValueRial(-1.0, 1000L))
        assertNull(OtherAssetsRepository.computeHoldingValueRial(1.0, 0L))
        assertNull(OtherAssetsRepository.computeHoldingValueRial(1.0, null))
    }

    // --- Pillar 2: TGJU JSON parser & MarketRatesRepository caching/offline ---

    @Test
    fun `TgjuRateClient parses current payload sanitizes HTML and rejects invalid zero negative prices`() {
        val sampleJson = """
            {
              "current": {
                "geram18": {"p": "65,430,000", "dp": "1.25", "dt": "high", "t": "<b>14:30:12</b>"},
                "price_dollar_rl": {"p": "855,000", "dp": "0.8", "dt": "low", "t": "14:29"},
                "sekee": {"p": "0", "dp": "0", "dt": "", "t": "14:00"},
                "nim": {"p": "-100", "dp": "0", "dt": "", "t": "14:00"},
                "rob": {"p": "not_a_number", "dp": "0", "dt": "", "t": "14:00"},
                "price_eur": {"p": "920,000", "dp": "0", "dt": "", "t": "14:28"}
              }
            }
        """.trimIndent()

        val rates = TgjuRateClient.parseTgjuJson(sampleJson, fetchedAtMillis = 5000L).associateBy { it.assetKey }
        assertEquals(3, rates.size)
        val g18 = rates["geram18"]!!
        assertEquals(65_430_000L, g18.priceRial)
        assertEquals("UP", g18.changeDirection)
        assertEquals(1.25, g18.changePercent!!, 0.001)
        assertEquals("14:30:12", g18.sourceTimeText)

        val usd = rates["price_dollar_rl"]!!
        assertEquals(855_000L, usd.priceRial)
        assertEquals("DOWN", usd.changeDirection)
        assertEquals(-0.8, usd.changePercent!!, 0.001)

        val eur = rates["price_eur"]!!
        assertEquals(920_000L, eur.priceRial)
        assertEquals("FLAT", eur.changeDirection)

        // Zero, negative, and non-numeric entries MUST be dropped
        assertNull(rates["sekee"])
        assertNull(rates["nim"])
        assertNull(rates["rob"])

        // Flat payload without "current" wrapper also works
        val flat = TgjuRateClient.parseTgjuJson(
            """{"geram18":{"p":"70,000,000","dp":"2","dt":"high","t":"15:00"}}""",
            fetchedAtMillis = 9000L
        )
        assertEquals(1, flat.size)
        assertEquals(70_000_000L, flat.first().priceRial)
    }

    @Test
    fun `MarketRatesRepository respects 15m TTL 30s manual cooldown and preserves cached quote when offline`() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java).build()
        try {
            var now = 1_750_000_000_000L
            var fetchCalls = 0
            var shouldFail = false
            var priceToReturn = 60_000_000L

            val repo = MarketRatesRepository(
                assetsDao = db.assetsDao(),
                fetcher = { ts ->
                    fetchCalls++
                    if (shouldFail) AppResult.Err(AppError.NetworkOffline)
                    else AppResult.Ok(
                        listOf(MarketRateEntity("geram18", priceToReturn, 0.5, "UP", "12:00", ts))
                    )
                },
                clock = { now }
            )

            // 1. Initial fetch succeeds
            assertTrue(repo.refreshIfNeeded(force = false))
            assertEquals(1, fetchCalls)
            assertEquals(60_000_000L, repo.observeRates().first().first().priceRial)
            val firstFetchedAt = now
            assertEquals(firstFetchedAt, repo.status.value.lastFetchedAt)

            // 2. Auto-refresh 5 min later is skipped (under 15 min TTL)
            now += 5 * 60_000L
            assertFalse(repo.refreshIfNeeded(force = false))
            assertEquals(1, fetchCalls)

            // 3. Manual refresh 10 sec after last attempt is skipped (30s cooldown)
            now = firstFetchedAt + 10_000L
            assertFalse(repo.refreshIfNeeded(force = true))
            assertEquals(1, fetchCalls)

            // 4. Manual refresh after 31s while OFFLINE fails honestly & preserves cached price + original timestamp
            now = firstFetchedAt + 31_000L
            shouldFail = true
            priceToReturn = 99_999_999L
            assertFalse(repo.refreshIfNeeded(force = true))
            assertEquals(2, fetchCalls)
            assertTrue(repo.status.value.isOfflineOrError)
            assertEquals(firstFetchedAt, repo.status.value.lastFetchedAt)
            val preserved = repo.observeRates().first().single()
            assertEquals(60_000_000L, preserved.priceRial)
            assertEquals(firstFetchedAt, preserved.fetchedAt)

            // 5. After 15 min TTL and online again, auto-refresh updates price
            now = firstFetchedAt + MarketRatesRepository.MIN_AUTO_REFRESH_INTERVAL_MS + 1_000L
            shouldFail = false
            priceToReturn = 62_000_000L
            assertTrue(repo.refreshIfNeeded(force = false))
            assertEquals(3, fetchCalls)
            assertFalse(repo.status.value.isOfflineOrError)
            assertEquals(62_000_000L, repo.observeRates().first().single().priceRial)
            assertEquals(now, repo.status.value.lastFetchedAt)
        } finally {
            db.close()
        }
    }

    // --- Database Migration 4 -> 5 ---

    @Test
    fun `MIGRATION_4_5 creates other_assets and market_rates without losing existing data`() {
        val dbName = "migration_4_5_test.db"
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `bank_accounts` (`id` TEXT NOT NULL PRIMARY KEY, `displayName` TEXT NOT NULL)")
                        db.execSQL("INSERT INTO `bank_accounts` (`id`, `displayName`) VALUES ('keep-1', 'ملت اصلی')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val sqlDb = helper.writableDatabase
            LocketDatabase.MIGRATION_4_5.migrate(sqlDb)

            sqlDb.query("SELECT id, displayName FROM bank_accounts").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("keep-1", c.getString(0))
                assertEquals("ملت اصلی", c.getString(1))
            }
            // Verify both new tables exist and accept writes
            sqlDb.execSQL(
                "INSERT INTO `other_assets` (`id`,`accountId`,`assetKey`,`customName`,`unitFa`,`quantity`,`manualUnitPriceRial`,`note`,`createdAt`,`updatedAt`,`version`,`deleted`) " +
                    "VALUES ('oa1','acc1','geram18','','گرم',2.5,NULL,'',10,10,1,0)"
            )
            sqlDb.execSQL(
                "INSERT INTO `market_rates` (`assetKey`,`priceRial`,`changePercent`,`changeDirection`,`sourceTimeText`,`fetchedAt`) " +
                    "VALUES ('geram18',65000000,1.0,'UP','12:00',10)"
            )
            sqlDb.query("SELECT COUNT(*) FROM other_assets").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            sqlDb.query("SELECT priceRial FROM market_rates WHERE assetKey='geram18'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(65_000_000L, c.getLong(0))
            }
        } finally {
            helper.close()
            ctx.deleteDatabase(dbName)
        }
    }

    // --- Pillar 4: Two-Device Union-Merge Sync Simulation ---

    @Test
    fun `two devices with different accounts and overlapping cards union-merge without overwrites duplicates or resurrection`() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("locket_union_sync").toFile()
        val dbA = Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java).build()
        val dbB = Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java).build()
        try {
            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            val reg = backend.register("family@example.test", "StrongPass!9", "تست", null, "PhoneA").getOrNull()!!
            val accId = reg.first.profile.id
            val dek = reg.first.dek
            val devA = reg.first.deviceId
            val devB = "device-b-second-phone"

            val engineA = SyncEngine(backend, isCloudConfigured = false, outboxStore = InMemorySyncOutboxStore())
            val engineB = SyncEngine(backend, isCloudConfigured = false, outboxStore = InMemorySyncOutboxStore())
            val applierA = SyncRecordApplier(dbA)
            val applierB = SyncRecordApplier(dbB)

            // Seed Device A: Mellat 1234 (UUID mellat-a, older createdAt=100), Saman 5678, shared TX + unique TX, Gold holding, Note A, Vault A
            val mellatA = BankAccountEntity("mellat-a", accId, "mellat", "ملت اصلی", "1234", 50_000_000L, 1_000L, createdAt = 100L, updatedAt = 1_000L, version = 1L)
            val samanA = BankAccountEntity("saman-a", accId, "saman", "سامان پس‌انداز", "5678", 20_000_000L, 1_000L, createdAt = 150L, updatedAt = 1_000L, version = 1L)
            val sharedSenderA = BankSenderEntity("snd-a", accId, "20004", "mellat", "APPROVED", lastMessageAt = 1_000L, messageCount = 2, createdAt = 100L, updatedAt = 1_000L, version = 1L)
            val sharedTxA = BankTransactionEntity("tx-shared-a", accId, "mellat-a", "mellat", "fp-shared-1", "OUT", 5_000_000L, 50_000_000L, maskedTail = "1234", occurredAt = 1_000L, arrivalAt = 1_000L, txType = "PURCHASE", channel = "POS", createdAt = 100L, updatedAt = 1_000L, version = 1L)
            val uniqueTxA = BankTransactionEntity("tx-only-a", accId, "saman-a", "saman", "fp-only-a", "IN", 20_000_000L, 20_000_000L, maskedTail = "5678", occurredAt = 1_010L, arrivalAt = 1_010L, txType = "SALARY", channel = "BANK", createdAt = 110L, updatedAt = 1_010L, version = 1L)
            val goldA = OtherAssetEntity("asset-gold-a", accId, "geram18", "", "گرم", 2.5, createdAt = 120L, updatedAt = 1_020L, version = 1L)
            val noteA = NoteEntity("note-a", accId, "یادداشت گوشی اول", "NOTE", "ctA", "ivA", createdAt = 130L, updatedAt = 1_030L, version = 1L)
            val vaultA = VaultItemEntity("vault-a", accId, "LOGIN", "ایمیل اول", "a@b.c", "https://a.test", "sA", "iA", createdAt = 140L, updatedAt = 1_040L, version = 1L)

            dbA.accountingDao().upsertSender(sharedSenderA)
            dbA.accountingDao().upsertBankAccount(mellatA)
            dbA.accountingDao().upsertBankAccount(samanA)
            dbA.accountingDao().upsertTransaction(sharedTxA)
            dbA.accountingDao().upsertTransaction(uniqueTxA)
            dbA.assetsDao().upsertOtherAsset(goldA)
            dbA.notebookDao().upsertNote(noteA)
            dbA.vaultDao().upsertItem(vaultA)

            // Seed Device B: Mellat 1234 (DIFFERENT UUID mellat-b, newer balance=75M at t=2000!), Melli 9012, duplicate SMS TX (same fp-shared-1!), unique Melli TX, Dollar holding, Note B, Vault B
            val mellatB = BankAccountEntity("mellat-b", accId, "mellat", "ملت همراه", "1234", 75_000_000L, 2_000L, createdAt = 200L, updatedAt = 2_000L, version = 1L)
            val melliB = BankAccountEntity("melli-b", accId, "melli", "ملی حقوق", "9012", 30_000_000L, 2_000L, createdAt = 250L, updatedAt = 2_000L, version = 1L)
            val sharedSenderB = BankSenderEntity("snd-b", accId, "20004", "mellat", "APPROVED", lastMessageAt = 2_000L, messageCount = 5, createdAt = 200L, updatedAt = 2_000L, version = 1L)
            val sharedTxB = BankTransactionEntity("tx-shared-b", accId, "mellat-b", "mellat", "fp-shared-1", "OUT", 5_000_000L, 50_000_000L, maskedTail = "1234", occurredAt = 1_000L, arrivalAt = 1_000L, txType = "PURCHASE", channel = "POS", createdAt = 200L, updatedAt = 1_000L, version = 1L)
            val uniqueTxB = BankTransactionEntity("tx-only-b", accId, "melli-b", "melli", "fp-only-b", "IN", 30_000_000L, 30_000_000L, maskedTail = "9012", occurredAt = 2_010L, arrivalAt = 2_010L, txType = "TRANSFER", channel = "BANK", createdAt = 210L, updatedAt = 2_010L, version = 1L)
            val usdB = OtherAssetEntity("asset-usd-b", accId, "price_dollar_rl", "", "دلار", 150.0, createdAt = 220L, updatedAt = 2_020L, version = 1L)
            val noteB = NoteEntity("note-b", accId, "یادداشت گوشی دوم", "NOTE", "ctB", "ivB", createdAt = 230L, updatedAt = 2_030L, version = 1L)
            val vaultB = VaultItemEntity("vault-b", accId, "LOGIN", "ایمیل دوم", "x@y.z", "https://b.test", "sB", "iB", createdAt = 240L, updatedAt = 2_040L, version = 1L)

            dbB.accountingDao().upsertSender(sharedSenderB)
            dbB.accountingDao().upsertBankAccount(mellatB)
            dbB.accountingDao().upsertBankAccount(melliB)
            dbB.accountingDao().upsertTransaction(sharedTxB)
            dbB.accountingDao().upsertTransaction(uniqueTxB)
            dbB.assetsDao().upsertOtherAsset(usdB)
            dbB.notebookDao().upsertNote(noteB)
            dbB.vaultDao().upsertItem(vaultB)

            // Push Device A → Pull into Device B → Push Device B → Pull into Device A
            listOf(
                SyncRecordSerializer.fromSender(sharedSenderA),
                SyncRecordSerializer.fromBankAccount(mellatA),
                SyncRecordSerializer.fromBankAccount(samanA),
                SyncRecordSerializer.fromTransaction(sharedTxA),
                SyncRecordSerializer.fromTransaction(uniqueTxA),
                SyncRecordSerializer.fromOtherAsset(goldA),
                SyncRecordSerializer.fromNote(noteA),
                SyncRecordSerializer.fromVaultItem(vaultA)
            ).forEach { engineA.enqueueEncrypted(it, dek, devA) }
            engineA.syncOnce(accId, devA, dek, isOnWifi = true, wifiOnly = true, force = true)

            listOf(
                SyncRecordSerializer.fromSender(sharedSenderB),
                SyncRecordSerializer.fromBankAccount(mellatB),
                SyncRecordSerializer.fromBankAccount(melliB),
                SyncRecordSerializer.fromTransaction(sharedTxB),
                SyncRecordSerializer.fromTransaction(uniqueTxB),
                SyncRecordSerializer.fromOtherAsset(usdB),
                SyncRecordSerializer.fromNote(noteB),
                SyncRecordSerializer.fromVaultItem(vaultB)
            ).forEach { engineB.enqueueEncrypted(it, dek, devB) }
            val pullB = engineB.syncOnce(accId, devB, dek, isOnWifi = true, wifiOnly = true, force = true)
            applierB.applyPulledRecords(pullB.pulledRecords)

            val pullA = engineA.syncOnce(accId, devA, dek, isOnWifi = true, wifiOnly = true, force = true)
            applierA.applyPulledRecords(pullA.pulledRecords)

            // Assert exact UNION on BOTH devices
            val accountsA = dbA.accountingDao().getBankAccountsOnce(accId).sortedBy { it.bankId }
            val accountsB = dbB.accountingDao().getBankAccountsOnce(accId).sortedBy { it.bankId }
            assertEquals(listOf("mellat", "melli", "saman"), accountsA.map { it.bankId })
            assertEquals(listOf("mellat", "melli", "saman"), accountsB.map { it.bankId })

            // Mellat 1234 converged to the SAME canonical ID ("mellat-a", earliest createdAt) and kept NEWER balance (75M)
            val mergedMellatA = accountsA.first { it.bankId == "mellat" }
            val mergedMellatB = accountsB.first { it.bankId == "mellat" }
            assertEquals("mellat-a", mergedMellatA.id)
            assertEquals("mellat-a", mergedMellatB.id)
            assertEquals(75_000_000L, mergedMellatA.latestBalanceRial)
            assertEquals(75_000_000L, mergedMellatB.latestBalanceRial)

            // Transactions: exact union of 3 (fp-shared-1 deduplicated, zero orphans!)
            val txsA = dbA.accountingDao().getTransactionsIncludingDeleted(accId)
            val txsB = dbB.accountingDao().getTransactionsIncludingDeleted(accId)
            assertEquals(setOf("fp-shared-1", "fp-only-a", "fp-only-b"), txsA.map { it.fingerprint }.toSet())
            assertEquals(setOf("fp-shared-1", "fp-only-a", "fp-only-b"), txsB.map { it.fingerprint }.toSet())
            assertEquals(3, txsA.size)
            assertEquals(3, txsB.size)
            val accountIdsA = accountsA.map { it.id }.toSet()
            val accountIdsB = accountsB.map { it.id }.toSet()
            assertTrue(txsA.all { it.bankAccountId in accountIdsA })
            assertTrue(txsB.all { it.bankAccountId in accountIdsB })

            // Sender deduplicated and merged max telemetry
            val sendersA = dbA.accountingDao().getSendersOnce(accId)
            val sendersB = dbB.accountingDao().getSendersOnce(accId)
            assertEquals(1, sendersA.size)
            assertEquals(1, sendersB.size)
            assertEquals(5, sendersA.single().messageCount)
            assertEquals(5, sendersB.single().messageCount)

            // Other assets, Notes, Vault items: exact union
            assertEquals(setOf("asset-gold-a", "asset-usd-b"), dbA.assetsDao().getOtherAssetsIncludingDeleted(accId).map { it.id }.toSet())
            assertEquals(setOf("asset-gold-a", "asset-usd-b"), dbB.assetsDao().getOtherAssetsIncludingDeleted(accId).map { it.id }.toSet())
            assertEquals(setOf("note-a", "note-b"), dbA.notebookDao().getNotesIncludingDeleted(accId).map { it.id }.toSet())
            assertEquals(setOf("note-a", "note-b"), dbB.notebookDao().getNotesIncludingDeleted(accId).map { it.id }.toSet())
            assertEquals(setOf("vault-a", "vault-b"), dbA.vaultDao().getVaultItemsIncludingDeleted(accId).map { it.id }.toSet())
            assertEquals(setOf("vault-a", "vault-b"), dbB.vaultDao().getVaultItemsIncludingDeleted(accId).map { it.id }.toSet())

            // Re-sync is strictly idempotent (0 duplicates, 0 changes)
            val rePullA = engineA.syncOnce(accId, devA, dek, isOnWifi = true, wifiOnly = true, force = true)
            applierA.applyPulledRecords(rePullA.pulledRecords)
            assertEquals(3, dbA.accountingDao().getBankAccountsOnce(accId).size)
            assertEquals(3, dbA.accountingDao().getTransactionsIncludingDeleted(accId).size)

            // Tombstone check: Device A deletes Gold holding, Note A, Vault A, and Melli account (version = 2, deleted = true)
            val tombstoneGold = goldA.copy(deleted = true, version = 2L, updatedAt = 3_000L)
            val tombstoneNote = noteA.copy(deleted = true, version = 2L, updatedAt = 3_000L)
            val tombstoneVault = vaultA.copy(deleted = true, version = 2L, updatedAt = 3_000L)
            val tombstoneMelli = melliB.copy(deleted = true, version = 2L, updatedAt = 3_000L)
            listOf(
                SyncRecordSerializer.fromOtherAsset(tombstoneGold),
                SyncRecordSerializer.fromNote(tombstoneNote),
                SyncRecordSerializer.fromVaultItem(tombstoneVault),
                SyncRecordSerializer.fromBankAccount(tombstoneMelli)
            ).forEach { engineA.enqueueEncrypted(it, dek, devA) }
            engineA.syncOnce(accId, devA, dek, isOnWifi = true, wifiOnly = true, force = true)

            val tombPullB = engineB.syncOnce(accId, devB, dek, isOnWifi = true, wifiOnly = true, force = true)
            applierB.applyPulledRecords(tombPullB.pulledRecords)

            // Deleted items are hidden from active observers on Device B and never resurrect on stale re-delivery
            assertEquals(listOf("mellat", "saman"), dbB.accountingDao().getBankAccountsOnce(accId).filter { !it.deleted }.map { it.bankId }.sorted())
            assertEquals(listOf("asset-usd-b"), dbB.assetsDao().observeOtherAssets(accId).first().map { it.id })
            assertTrue(dbB.notebookDao().getNotesIncludingDeleted(accId).first { it.id == "note-a" }.deleted)
            assertTrue(dbB.vaultDao().getVaultItemsIncludingDeleted(accId).first { it.id == "vault-a" }.deleted)

            // Attempting to re-apply older non-deleted v1 record MUST be ignored
            assertFalse(
                applierB.applyPulledRecords(
                    listOf(
                        SyncRecordSerializer.fromOtherAsset(goldA),
                        SyncRecordSerializer.fromNote(noteA),
                        SyncRecordSerializer.fromBankAccount(melliB)
                    )
                ) > 0
            )
            assertEquals(listOf("asset-usd-b"), dbB.assetsDao().observeOtherAssets(accId).first().map { it.id })
        } finally {
            dbA.close()
            dbB.close()
            dir.deleteRecursively()
        }
    }

    // --- Compose UI Tests ---

    @Test
    fun `DailyRatesCard renders live TGJU rates honest offline status and masks personal total under hideAmounts`() {
        val now = System.currentTimeMillis()
        val rates = mapOf(
            "geram18" to MarketRateEntity("geram18", 65_000_000L, 1.2, "UP", "12:00", now),
            "price_dollar_rl" to MarketRateEntity("price_dollar_rl", 850_000L, -0.5, "DOWN", "12:00", now)
        )
        val personalTotalRial = 162_500_000L
        val personalFormatted = Money.formatTomanFromRial(personalTotalRial, hideAmounts = false)
        var openedAssets = false
        var refreshed = false

        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    DailyRatesCard(
                        rates = rates,
                        status = MarketRatesStatus(isRefreshing = false, lastFetchedAt = now, isOfflineOrError = true),
                        otherAssetsValuation = com.example.modules.assets.PortfolioValuation(
                            totalRial = personalTotalRial,
                            valuedCount = 1,
                            unpricedCount = 0,
                            hasAnyRate = true
                        ),
                        hideAmounts = true,
                        onRefresh = { refreshed = true },
                        onOpenOtherAssets = { openedAssets = true }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("home_daily_rates_card").assertIsDisplayed()
        composeRule.onNodeWithText("نرخ روز").assertIsDisplayed()
        composeRule.onNodeWithText("آفلاین").assertIsDisplayed()
        // Public market rate stays legible
        composeRule.onNodeWithContentDescription(
            Money.formatTomanFromRial(65_000_000L, hideAmounts = false),
            substring = true
        ).assertIsDisplayed()
        // Personal portfolio total MUST be masked under hideAmounts
        composeRule.onNodeWithText(personalFormatted, substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("refresh_daily_rates").performClick()
        composeRule.onNodeWithTag("daily_rates_open_assets").performClick()
        assertTrue(refreshed)
        assertTrue(openedAssets)
    }

    @Test
    fun `OtherAssetsSection renders honest missing-rate state and shows valued holdings`() {
        val now = System.currentTimeMillis()
        val gold = OtherAssetEntity(
            id = "g1", accountId = "acc", assetKey = "geram18", unitFa = "گرم",
            quantity = 2.0, createdAt = now, updatedAt = now
        )
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    OtherAssetsSection(
                        assets = listOf(gold),
                        rates = emptyMap(),
                        status = MarketRatesStatus(isOfflineOrError = true, lastFetchedAt = null),
                        hideAmounts = false,
                        onRefreshRates = {},
                        onSaveAsset = { _, _, _, _, _, _, _, done -> done(null) },
                        onDeleteAsset = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("other_assets_total_card").assertIsDisplayed()
        composeRule.onNodeWithText("نرخ روز برای محاسبه ارزش در دسترس نیست").assertIsDisplayed()
        composeRule.onNodeWithTag("other_asset_row_g1").assertIsDisplayed()
        composeRule.onNodeWithTag("add_other_asset_button").assertIsDisplayed()
    }

    @Test
    fun `BankAccountsOverviewSection renders deck and all transactions with no duplicate ribbon`() {
        val now = System.currentTimeMillis()
        val a1 = BankAccountEntity("a1", "acc", "mellat", "ملت اصلی", "1111", 50_000_000L, now, createdAt = 1L, updatedAt = 1L)
        val a2 = BankAccountEntity("a2", "acc", "saman", "سامان پس‌انداز", "2222", 25_000_000L, now, createdAt = 2L, updatedAt = 2L)
        val tx1 = BankTransactionEntity("t1", "acc", "a1", "mellat", "fp1", "OUT", 1_000_000L, 50_000_000L, merchantOrCounterparty = "سوپرمارکت بهار", occurredAt = now, arrivalAt = now, txType = "PURCHASE", channel = "POS", createdAt = now, updatedAt = now)
        val tx2 = BankTransactionEntity("t2", "acc", "a2", "saman", "fp2", "IN", 5_000_000L, 25_000_000L, merchantOrCounterparty = "واریز حقوق", occurredAt = now - 10_000L, arrivalAt = now - 10_000L, txType = "SALARY", channel = "BANK", createdAt = now - 10_000L, updatedAt = now - 10_000L)
        var opened: String? = null

        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountsOverviewSection(
                        accounts = listOf(a1, a2),
                        transactions = listOf(tx1, tx2),
                        categories = emptyList(),
                        hideAmounts = false,
                        query = "",
                        dirFilter = "ALL",
                        selectedAccountId = "a1",
                        onQueryChange = {},
                        onDirFilterChange = {},
                        onSelectAccountInDeck = {},
                        onOpenAccountDetail = { opened = it.id },
                        onSelectTransaction = {},
                        onEditAccount = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("accounts_wallet_stack").assertIsDisplayed()
        composeRule.onNodeWithTag("wallet_ribbon_stack").assertDoesNotExist()
        composeRule.onNodeWithTag("accounts_mode_LIST").assertDoesNotExist()
        composeRule.onNodeWithText("همه تراکنش‌ها").assertIsDisplayed()
        composeRule.onNodeWithText("سوپرمارکت بهار").assertIsDisplayed()
        composeRule.onNodeWithText("واریز حقوق").assertIsDisplayed()

        composeRule.onNodeWithTag("bank_deck_card_a1").performClick()
        assertEquals("a1", opened)
    }
}
