package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.SupabaseBackend
import com.example.core.account.SupabaseSessionStore
import com.example.core.account.SupabaseTransport
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.BankSmsBroadcastReceiver
import com.example.modules.accounting.IranianBankSmsParser
import com.example.modules.accounting.IranianBanks
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.accounting.RawSmsInput
import com.example.modules.accounting.SmsParseOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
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
class Stage2RecoveryAndSmsPrivacyTest {
    private lateinit var db: LocketDatabase
    private lateinit var repo: AccountingRepository
    private val now = 1_750_000_000_000L
    private val accountId = "acc-stage2"

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = AccountingRepository(db.accountingDao(), db.alertsDao(), database = db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `C-04 recovery verifier is domain-separated and cloud reset unwraps DEK locally`() = runTest {
        val uid = "11111111-1111-1111-1111-111111111111"
        val deviceId = "dddddddd-dddd-dddd-dddd-dddddddddddd"
        val dek = CryptoEngine.generateDek()
        val recoveryKey = CryptoEngine.generateRecoveryKey()
        val normalized = CryptoEngine.normalizeRecoveryKey(recoveryKey)
        val recSalt = CryptoEngine.generateRandomBytes(16)
        val verifier = CryptoEngine.deriveRecoveryVerifier(recoveryKey, recSalt, 10_000)

        // Verifier must NOT equal the raw DEK wrapping key derived from the same salt/iterations.
        val rawDerived = CryptoEngine.b64Encode(CryptoEngine.deriveKey(normalized, recSalt, 10_000))
        assertNotEquals(rawDerived, verifier)

        val recWrap = CryptoEngine.wrapDekWithSecret(dek, normalized, 10_000)
        var currentPwWrap = CryptoEngine.wrapDekWithSecret(dek, "old-password-1", 10_000)
        val calls = mutableListOf<Pair<String, String?>>()

        val transport = object : SupabaseTransport {
            override fun request(
                method: String,
                url: String,
                headers: Map<String, String>,
                body: String?
            ): SupabaseTransport.Response {
                calls.add(url to body)
                return when {
                    url.endsWith("/functions/v1/recovery-reset") -> {
                        val req = JSONObject(body!!)
                        if (req.getString("action") == "prepare") {
                            SupabaseTransport.Response(
                                200,
                                JSONObject()
                                    .put("verifier_salt", CryptoEngine.b64Encode(recSalt))
                                    .put("verifier_iterations", 10_000)
                                    .put("recovery_wrapped_dek", recWrap.wrappedBase64)
                                    .put("recovery_kdf_salt", recWrap.saltBase64)
                                    .put("recovery_kdf_iterations", recWrap.iterations)
                                    .put("recovery_wrap_iv", recWrap.ivBase64)
                                    .put("key_version", 1)
                                    .toString()
                            )
                        } else {
                            assertEquals(verifier, req.getString("recovery_verifier"))
                            assertFalse(body.contains(normalized))
                            assertFalse(body.contains(recoveryKey))
                            currentPwWrap = com.example.core.crypto.WrappedKey(
                                wrappedBase64 = req.getString("password_wrapped_dek"),
                                ivBase64 = req.getString("password_wrap_iv"),
                                saltBase64 = req.getString("password_kdf_salt"),
                                iterations = req.getInt("password_kdf_iterations")
                            )
                            SupabaseTransport.Response(200, """{"ok":true,"key_version":2}""")
                        }
                    }
                    url.contains("grant_type=password") -> SupabaseTransport.Response(
                        200,
                        JSONObject()
                            .put("access_token", "tok").put("refresh_token", "ref").put("expires_in", 3600)
                            .put("user", JSONObject().put("id", uid).put("email", "owner@example.test"))
                            .toString()
                    )
                    url.contains("/rpc/register_device") -> SupabaseTransport.Response(
                        200, JSONObject().put("id", deviceId).toString()
                    )
                    url.contains("/rest/v1/profiles") -> SupabaseTransport.Response(
                        200,
                        JSONArray().put(
                            JSONObject().put("id", uid).put("email", "owner@example.test")
                                .put("display_name", "مالک").put("avatar_initial", "م")
                                .put("role", "main_admin").put("created_at", 1L).put("updated_at", 1L)
                        ).toString()
                    )
                    url.contains("/rest/v1/key_wraps") -> SupabaseTransport.Response(
                        200,
                        JSONArray().put(
                            JSONObject()
                                .put("password_wrapped_dek", currentPwWrap.wrappedBase64)
                                .put("password_kdf_salt", currentPwWrap.saltBase64)
                                .put("password_kdf_iterations", currentPwWrap.iterations)
                                .put("password_wrap_iv", currentPwWrap.ivBase64)
                                .put("recovery_wrapped_dek", recWrap.wrappedBase64)
                                .put("recovery_kdf_salt", recWrap.saltBase64)
                                .put("recovery_kdf_iterations", recWrap.iterations)
                                .put("recovery_wrap_iv", recWrap.ivBase64)
                                .put("key_version", 2)
                        ).toString()
                    )
                    else -> SupabaseTransport.Response(404, "{}")
                }
            }
        }

        val backend = SupabaseBackend(
            projectUrl = "https://example.supabase.co",
            anonKey = "anon",
            transport = transport,
            sessionStore = object : SupabaseSessionStore {
                var v: String? = null
                override fun load() = v
                override fun save(json: String?) { v = json }
            },
            kdfIterations = 10_000
        )

        val res = backend.resetPasswordWithRecoveryKey("owner@example.test", recoveryKey, "new-strong-pass-1")
        assertTrue(res is AppResult.Ok)
        assertArrayEquals(dek, (res as AppResult.Ok).value.dek)
    }

    @Test
    fun `C-04 cloud recovery reset returns honest error when Edge Function is not deployed`() = runTest {
        val backend = SupabaseBackend(
            projectUrl = "https://example.supabase.co",
            anonKey = "anon",
            transport = object : SupabaseTransport {
                override fun request(
                    method: String,
                    url: String,
                    headers: Map<String, String>,
                    body: String?
                ) = SupabaseTransport.Response(404, """{"code":"NOT_FOUND"}""")
            },
            sessionStore = object : SupabaseSessionStore {
                override fun load(): String? = null
                override fun save(json: String?) = Unit
            },
            kdfIterations = 10_000
        )
        val res = backend.resetPasswordWithRecoveryKey(
            "owner@example.test",
            CryptoEngine.generateRecoveryKey(),
            "new-strong-pass-1"
        )
        assertTrue(res is AppResult.Err)
        assertTrue((res as AppResult.Err).error.userMessageFa.contains("فعال نیست"))
    }

    @Test
    fun `H-01 OTP MerchantHintOnly is never written to LockedSmsSpool while locked`() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settingsStore = AppSettingsStore(ctx)
        settingsStore.update {
            it.copy(setupCompleted = true, smsTrackingEnabled = true, activeAccountId = accountId)
        }
        val dir = Files.createTempDirectory("spool_otp_test").toFile()
        val spool = LockedSmsSpool(dir, InMemoryKeystoreProvider())

        // Direct spool defense-in-depth rejects OTP messages
        assertNull(spool.enqueue(RawSmsInput("SAMAN", "رمز دوم پویا: 482910 فروشگاه: کافه نمونه", now)))
        assertEquals(0, spool.pendingCount())

        // BroadcastReceiver locked path also drops MerchantHintOnly
        BankSmsBroadcastReceiver.handleIncomingSms(
            context = ctx,
            inputs = listOf(RawSmsInput("SAMAN", "رمز123456 مبلغ 450,000 ریال فروشگاه: کافه نمونه", now)),
            spoolOverride = spool
        )
        assertEquals(0, spool.pendingCount())
        dir.deleteRecursively()
    }

    @Test
    fun `H-02 broadened OTP regex catches all Persian and English OTP wordings without storing code`() {
        val otpSamples = listOf(
            "رمز دوم پویا: 482910",
            "کد شما 482910",
            "رمز ورود: 482910",
            "482910 کد تایید شماست",
            "رمز پویای شما: 731904",
            "کد تایید: 551209",
            "کد تأیید: 551209",
            "کد ورود: 8821",
            "کد یکبار مصرف: 441122",
            "کد احراز هویت: 993311",
            "پویا: 654321",
            "رمز دوم یکبار مصرف 112233",
            "Your verification code is: 482910",
            "OTP: 774411",
            "کد: 123456"
        )
        for (sample in otpSamples) {
            assertTrue("Expected OTP detection for: $sample", IranianBankSmsParser.isOtpMessage(sample))
            val parsed = IranianBankSmsParser.parse("SAMAN", sample, now)
            assertFalse(
                "OTP message must never parse as Transaction: $sample",
                parsed is SmsParseOutcome.Transaction
            )
            assertFalse(
                "OTP message must never parse as NeedsReview: $sample",
                parsed is SmsParseOutcome.NeedsReview
            )
        }
        // Real transaction with tracking code must NOT be misclassified as OTP
        val realTx = IranianBankSmsParser.parse(
            "MELLAT",
            "برداشت 250,000 ریال مانده 1,250,000 ریال کد پیگیری 123456",
            now
        )
        assertTrue(realTx is SmsParseOutcome.Transaction)
    }

    @Test
    fun `H-03 personal mobile numbers and bare bank words are rejected`() {
        val personal = listOf("09123456789", "+989351112233", "۰۹۱۲۳۴۵۶۷۸۹")
        for (sender in personal) {
            val res = IranianBankSmsParser.parse(
                sender,
                "بانک ملت\nواریز 500,000 ریال مانده 1,500,000 ریال",
                now
            )
            assertTrue("Expected Ignored for personal sender $sender", res is SmsParseOutcome.Ignored)
        }

        // Bare bank word inside unrelated text must NOT create a bank transaction or review item
        val bareSamples = listOf(
            "مسکن ارزان در تهران خرید و فروش 500,000 تومان",
            "سامان عزیز مبلغ 200,000 تومان واریز شد",
            "ملت ایران جشن بزرگ 100,000 ریال"
        )
        for (body in bareSamples) {
            val res = IranianBankSmsParser.parse("30001234", body, now)
            assertFalse("Bare word must not become Transaction: $body", res is SmsParseOutcome.Transaction)
        }
    }

    @Test
    fun `H-04 every bodyKeyword in IranianBanks matches after Persian normalization`() {
        for (bank in IranianBanks.ALL) {
            for (kw in bank.bodyKeywords) {
                val body = "$kw\nواریز 500,000 ریال\nمانده 1,500,000 ریال"
                val parsed = IranianBankSmsParser.parse("30009999", body, now)
                assertTrue(
                    "Keyword '$kw' for bank '${bank.id}' failed to parse as Transaction: $parsed",
                    parsed is SmsParseOutcome.Transaction
                )
                val tx = (parsed as SmsParseOutcome.Transaction).tx
                // Shared keywords like Blu/Saman BIN or exact names must resolve to a valid bank, not UNKNOWN.
                assertNotEquals(
                    "Keyword '$kw' for bank '${bank.id}' resolved to UNKNOWN",
                    IranianBanks.UNKNOWN.id,
                    tx.bankId
                )
            }
        }
        // Spot-check alef-madda banks explicitly (Karafarin & Ayandeh)
        val karafarin = IranianBankSmsParser.parse(
            "30009999",
            "بانک کارآفرین\nبرداشت 200,000 ریال\nمانده 800,000 ریال",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals("karafarin", karafarin.tx.bankId)

        val ayandeh = IranianBankSmsParser.parse(
            "30009999",
            "بانک آینده\nواریز 200,000 ریال\nمانده 800,000 ریال",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals("ayandeh", ayandeh.tx.bankId)
    }

    @Test
    fun `H-05 rejected sender clears queued review items, skips future reviews, and blocks manual approval`() = runTest {
        // First, an ambiguous SMS from sender MELLAT creates a review item
        repo.importMessages(
            accountId = accountId,
            messages = listOf(RawSmsInput("MELLAT", "اطلاع‌رسانی تراکنش حساب شما ثبت شد", now)),
            windowSinceMillis = 0L,
            detectInternalTransfers = false,
            autoSuggest = false
        )
        val initialQueue = repo.observeReviewQueue(accountId).first()
        assertEquals(1, initialQueue.size)

        // Create and reject sender MELLAT
        repo.importMessages(
            accountId = accountId,
            messages = listOf(RawSmsInput("MELLAT", "واریز 100,000 ریال مانده 500,000 ریال", now + 1000)),
            windowSinceMillis = 0L,
            detectInternalTransfers = false,
            autoSuggest = false
        )
        val sender = repo.observeSenders(accountId).first().first { it.senderAddress == "MELLAT" }
        repo.rejectSender(sender)

        // Queued review items for that sender must be cleared
        assertTrue(repo.observeReviewQueue(accountId).first().isEmpty())

        // Future NeedsReview SMS from rejected sender must NOT be queued
        repo.importMessages(
            accountId = accountId,
            messages = listOf(RawSmsInput("MELLAT", "اطلاع‌رسانی تراکنش حساب شما ثبت شد", now + 2000)),
            windowSinceMillis = 0L,
            detectInternalTransfers = false,
            autoSuggest = false
        )
        assertTrue(repo.observeReviewQueue(accountId).first().isEmpty())

        // Even calling resolveReviewItem directly for a rejected sender must NOT create a transaction or account
        val staleItem = initialQueue.first()
        repo.resolveReviewItem(staleItem, approveAsTransaction = true, direction = "IN", amountRial = 250_000L)
        assertTrue(repo.observeTransactions(accountId).first().isEmpty())
        assertTrue(repo.observeBankAccounts(accountId).first().isEmpty())
    }

    @Test
    fun `H-12 spool returns id and retains entry until removeByIds succeeds`() {
        val dir = Files.createTempDirectory("spool_h12_test").toFile()
        val spool = LockedSmsSpool(dir, InMemoryKeystoreProvider())
        val txSms = RawSmsInput("MELLAT", "واریز 500,000 ریال مانده 1,500,000 ریال", now)

        val id = spool.enqueue(txSms)
        assertNotNull(id)
        assertEquals(1, spool.pendingCount())

        // Simulate failure/timeout before removeByIds: entry remains intact
        assertEquals(1, spool.peekAll().size)

        // Only after commit do we remove by ID
        spool.removeByIds(setOf(id!!))
        assertEquals(0, spool.pendingCount())
        dir.deleteRecursively()
    }
}
