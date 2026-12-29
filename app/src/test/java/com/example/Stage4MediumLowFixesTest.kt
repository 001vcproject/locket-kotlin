package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.data.*
import com.example.core.util.AppResult
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.modules.accounting.IranianBankSmsParser
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.accounting.RawSmsInput
import com.example.modules.accounting.SmsParseOutcome
import com.example.modules.assets.MarketRatesRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Stage4MediumLowFixesTest {
    private lateinit var db: LocketDatabase
    private val accountId = "acc-stage4"
    private val now = 1_750_000_000_000L

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `corrupt encrypted SMS spool is preserved as bad file instead of wiped`() {
        val dir = Files.createTempDirectory("spool_bad_test").toFile()
        try {
            val spoolFile = File(dir, "pending_encrypted_sms_v1.json")
            spoolFile.writeText("{not valid json!!!")
            val spool = LockedSmsSpool(dir, InMemoryKeystoreProvider())

            val items = spool.peekAll()
            assertTrue(items.isEmpty())

            val badFile = File(dir, "pending_encrypted_sms_v1.json.bad")
            assertTrue(badFile.exists())
            assertEquals("{not valid json!!!", badFile.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `year-less Jalali date in Esfand received in early Farvardin resolves to previous year`() {
        val arrivalMillis = JalaliCalendar.toEpochMillis(JalaliDate(1405, 1, 2), 9, 0, 0)
        val outcome = IranianBankSmsParser.parse(
            senderRaw = "BankMellat",
            bodyRaw = "برداشت: 500,000 ریال\nمانده: 1,200,000 ریال\n12/29 22:15",
            arrivalAtMillis = arrivalMillis
        )
        assertTrue(outcome is SmsParseOutcome.Transaction)
        val tx = (outcome as SmsParseOutcome.Transaction).tx
        val occurredDate = JalaliCalendar.fromEpochMillis(tx.occurredAtMillis)
        assertEquals(1404, occurredDate.year)
        assertEquals(12, occurredDate.month)
        assertEquals(29, occurredDate.day)
        assertTrue(tx.occurredAtMillis < arrivalMillis)
    }

    @Test
    fun `market rates filter rejects implausible single-refresh jumps and detects item staleness`() = runTest {
        val base = MarketRateEntity(
            assetKey = "price_dollar_rl",
            priceRial = 800_000L,
            changePercent = 0.0,
            changeDirection = "FLAT",
            sourceTimeText = "12:00",
            fetchedAt = now
        )
        val glitch = base.copy(priceRial = 2_000_000L, fetchedAt = now + 20 * 60_000L) // +150%
        val plausible = base.copy(priceRial = 840_000L, fetchedAt = now + 20 * 60_000L) // +5%

        val cachedMap = mapOf(base.assetKey to base)
        assertTrue(MarketRatesRepository.filterPlausibleRates(listOf(glitch), cachedMap, now + 20 * 60_000L).isEmpty())
        assertEquals(1, MarketRatesRepository.filterPlausibleRates(listOf(plausible), cachedMap, now + 20 * 60_000L).size)

        assertFalse(MarketRatesRepository.isItemStale(base, now + 2 * 60 * 60_000L))
        assertTrue(MarketRatesRepository.isItemStale(base, now + MarketRatesRepository.STALE_THRESHOLD_MS + 60_000L))
    }

    @Test
    fun `backup export includes pending non-deleted transactions and preview counts other assets`() = runTest {
        val dek = CryptoEngine.generateDek()
        db.accountingDao().upsertTransaction(
            BankTransactionEntity(
                id = "tx-pending",
                accountId = accountId,
                bankAccountId = "acc-1",
                bankId = "mellat",
                fingerprint = "fp-pending",
                direction = "OUT",
                amountRial = 250_000L,
                occurredAt = now,
                arrivalAt = now,
                txType = "POS",
                channel = "کارتخوان",
                pendingApproval = true,
                createdAt = now,
                updatedAt = now,
                version = 1L
            )
        )
        db.assetsDao().upsertOtherAsset(
            OtherAssetEntity(
                id = "asset-1",
                accountId = accountId,
                assetKey = "geram18",
                customName = "",
                unitFa = "گرم",
                quantity = 5.0,
                manualUnitPriceRial = null,
                createdAt = now,
                updatedAt = now,
                version = 1L
            )
        )

        val payload = EncryptedBackupManager.buildFullDatabasePayload(db, accountId, dek)
        assertEquals(1, payload.getJSONArray("transactions").length())
        assertEquals(1, payload.getJSONArray("otherAssets").length())

        val exported = EncryptedBackupManager.exportEncrypted(payload, "pass1234", "تست", kdfIterations = 10_000)
        assertTrue(exported is AppResult.Ok)
        val preview = EncryptedBackupManager.decryptAndPreview((exported as AppResult.Ok).value, "pass1234")
        assertTrue(preview is AppResult.Ok)
        assertEquals(1, (preview as AppResult.Ok).value.preview.transactionCount)
        assertEquals(1, preview.value.preview.otherAssetCount)
    }
}
