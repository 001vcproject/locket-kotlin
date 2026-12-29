package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.SupabaseBackend
import com.example.core.account.SupabaseSessionStore
import com.example.core.account.SupabaseTransport
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.data.*
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppResult
import com.example.modules.notebook.ReminderScheduler
import com.example.modules.vault.TotpEngine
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Stage3CrossDeviceTest {
    private lateinit var db: LocketDatabase
    private val accountId = "acc-stage3"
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
    fun `H-06 concurrent debt payments from two phones converge to full sum`() = runTest {
        val applier = SyncRecordApplier(db)
        val baseDebt = DebtEntity(
            id = "debt-1",
            accountId = accountId,
            itemKind = "DEBT",
            direction = "I_OWE",
            personName = "علی",
            title = "قرض",
            totalAmountRial = 10_000_000L,
            paidAmountRial = 0L,
            dueJalaliYear = 1404,
            dueJalaliMonth = 12,
            dueJalaliDay = 20,
            status = "OPEN",
            createdAt = now,
            updatedAt = now,
            version = 1L
        )
        db.notebookDao().upsertDebt(baseDebt)

        // Phone A recorded payment 1 (3,000,000) and pushed debt v2 with paid=3,000,000
        val p1 = DebtPaymentEntity(
            id = "pay-1",
            accountId = accountId,
            debtId = "debt-1",
            amountRial = 3_000_000L,
            sourceKind = "CASH",
            paidAt = now + 1000L,
            createdAt = now + 1000L
        )
        val debtPhoneA = baseDebt.copy(paidAmountRial = 3_000_000L, updatedAt = now + 1000L, version = 2L)

        // Phone B concurrently recorded payment 2 (4,000,000) and pushed debt v2 with paid=4,000,000
        val p2 = DebtPaymentEntity(
            id = "pay-2",
            accountId = accountId,
            debtId = "debt-1",
            amountRial = 4_000_000L,
            sourceKind = "CASH",
            paidAt = now + 2000L,
            createdAt = now + 2000L
        )
        val debtPhoneB = baseDebt.copy(paidAmountRial = 4_000_000L, updatedAt = now + 2000L, version = 2L)

        applier.applyPulledRecords(
            listOf(
                SyncRecordSerializer.fromDebt(debtPhoneA),
                SyncRecordSerializer.fromDebtPayment(p1),
                SyncRecordSerializer.fromDebt(debtPhoneB),
                SyncRecordSerializer.fromDebtPayment(p2)
            )
        )

        val merged = db.notebookDao().findDebtById("debt-1")!!
        assertEquals(7_000_000L, merged.paidAmountRial)
        assertEquals("OPEN", merged.status)

        // Final payment settles the debt cleanly
        val p3 = DebtPaymentEntity(
            id = "pay-3",
            accountId = accountId,
            debtId = "debt-1",
            amountRial = 3_000_000L,
            sourceKind = "CASH",
            paidAt = now + 3000L,
            createdAt = now + 3000L
        )
        applier.applyPulledRecords(listOf(SyncRecordSerializer.fromDebtPayment(p3)))
        val settled = db.notebookDao().findDebtById("debt-1")!!
        assertEquals(10_000_000L, settled.paidAmountRial)
        assertEquals("SETTLED", settled.status)
    }

    @Test
    fun `H-07 backup restore into non-empty DB remaps bank account and transaction IDs`() = runTest {
        val dek = CryptoEngine.generateDek()
        // Local DB already has Mellat card ending 1234 with local UUID "local-acc-id"
        val localAcc = BankAccountEntity(
            id = "local-acc-id",
            accountId = accountId,
            bankId = "mellat",
            displayName = "ملت من",
            maskedTail = "1234",
            latestBalanceRial = 500_000L,
            latestBalanceAt = now,
            createdAt = now,
            updatedAt = now,
            version = 1L
        )
        db.accountingDao().upsertBankAccount(localAcc)

        val localTx = BankTransactionEntity(
            id = "local-tx-1",
            accountId = accountId,
            bankAccountId = "local-acc-id",
            bankId = "mellat",
            fingerprint = "fp-same-tx",
            direction = "OUT",
            amountRial = 100_000L,
            occurredAt = now,
            arrivalAt = now,
            txType = "PURCHASE",
            channel = "POS",
            createdAt = now,
            updatedAt = now,
            version = 1L
        )
        db.accountingDao().upsertTransaction(localTx)

        // Backup came from another phone with foreign UUIDs for the SAME card and tx, plus a new tx and payment link
        val backupJson = JSONObject()
            .put("bankAccounts", JSONArray().put(
                JSONObject()
                    .put("id", "foreign-acc-id")
                    .put("bankId", "mellat")
                    .put("displayName", "ملت پشتیبان")
                    .put("maskedTail", "1234")
                    .put("latestBalanceRial", 900_000L)
                    .put("latestBalanceAt", now + 5000L)
                    .put("createdAt", now)
                    .put("updatedAt", now + 5000L)
                    .put("version", 2L)
            ))
            .put("transactions", JSONArray()
                .put(
                    JSONObject()
                        .put("id", "foreign-tx-1")
                        .put("bankAccountId", "foreign-acc-id")
                        .put("bankId", "mellat")
                        .put("fingerprint", "fp-same-tx")
                        .put("direction", "OUT")
                        .put("amountRial", 100_000L)
                        .put("maskedTail", "1234")
                        .put("occurredAt", now)
                        .put("arrivalAt", now)
                        .put("createdAt", now)
                        .put("updatedAt", now + 5000L)
                        .put("version", 2L)
                )
                .put(
                    JSONObject()
                        .put("id", "foreign-tx-2")
                        .put("bankAccountId", "foreign-acc-id")
                        .put("bankId", "mellat")
                        .put("fingerprint", "fp-new-tx")
                        .put("direction", "IN")
                        .put("amountRial", 500_000L)
                        .put("maskedTail", "1234")
                        .put("occurredAt", now + 1000L)
                        .put("arrivalAt", now + 1000L)
                        .put("internalTransferPairId", "foreign-tx-1")
                        .put("createdAt", now + 1000L)
                        .put("updatedAt", now + 1000L)
                        .put("version", 1L)
                )
            )
            .put("debtPayments", JSONArray().put(
                JSONObject()
                    .put("id", "pay-linked")
                    .put("debtId", "debt-x")
                    .put("amountRial", 100_000L)
                    .put("sourceKind", "BANK_LINK")
                    .put("linkedTransactionId", "foreign-tx-1")
                    .put("paidAt", now)
                    .put("createdAt", now)
            ))

        val summary = EncryptedBackupManager.restoreFullDatabasePayload(db, accountId, dek, backupJson)
        assertEquals(1, summary.restoredBankAccounts)
        assertEquals(2, summary.restoredTransactions)

        // Must preserve single local account UUID (no duplicate card, no unique index crash)
        val accounts = db.accountingDao().getBankAccountsOnce(accountId)
        assertEquals(1, accounts.size)
        assertEquals("local-acc-id", accounts[0].id)
        assertEquals(900_000L, accounts[0].latestBalanceRial)

        // Restored transactions must attach to "local-acc-id" and remap internalTransferPairId to "local-tx-1"
        val txs = db.accountingDao().getTransactionsOnce(accountId)
        assertEquals(2, txs.size)
        assertTrue(txs.all { it.bankAccountId == "local-acc-id" })
        val tx2 = txs.first { it.id == "foreign-tx-2" }
        assertEquals("local-tx-1", tx2.internalTransferPairId)

        // Linked debt payment must point at the canonical local transaction ID
        val payment = db.notebookDao().findPaymentById("pay-linked")!!
        assertEquals("local-tx-1", payment.linkedTransactionId)
    }

    @Test
    fun `H-08 otpauth parser preserves non-30s period`() {
        val parsed = TotpEngine.parseOtpAuthUri(
            "otpauth://totp/Example:user@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Example&algorithm=SHA256&digits=8&period=60"
        )
        assertTrue(parsed is AppResult.Ok)
        val cfg = (parsed as AppResult.Ok).value
        assertEquals(60, cfg.periodSeconds)
        assertEquals(8, cfg.digits)
    }

    @Test
    fun `H-09 sync applier schedules active reminder and cancels deleted reminder after commit`() = runTest {
        val scheduledIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        val fakeScheduler = object : ReminderScheduler {
            override fun schedule(reminder: ReminderEntity) {
                scheduledIds.add(reminder.id)
            }
            override fun cancel(reminderId: String) {
                cancelledIds.add(reminderId)
            }
        }
        val applier = SyncRecordApplier(db, fakeScheduler)

        val med = ReminderEntity(
            id = "rem-med",
            accountId = accountId,
            title = "دارو",
            reminderType = "MEDICATION",
            targetJalaliYear = 1404,
            targetJalaliMonth = 12,
            targetJalaliDay = 15,
            anchorDay = 15,
            hourOfDay = 8,
            minuteOfHour = 0,
            recurrence = "DAILY",
            nextTriggerAt = now + 60_000L,
            createdAt = now,
            updatedAt = now,
            version = 1L,
            deleted = false
        )
        val deletedRem = med.copy(
            id = "rem-del",
            title = "یادآور حذف‌شده",
            reminderType = "APPOINTMENT",
            deleted = true,
            version = 2L
        )

        val pageRes = applier.applyPageAndCommitCursor(
            accountId = accountId,
            items = listOf(
                1L to SyncRecordSerializer.fromReminder(med),
                2L to SyncRecordSerializer.fromReminder(deletedRem)
            ),
            previousSeqCursor = 0L,
            previousWatermark = 0L,
            previousSeenSeqs = emptySet(),
            minDecryptFailedSeq = null,
            nowMillis = now
        )
        assertEquals(2, pageRes.appliedCount)
        assertEquals(listOf("rem-med"), scheduledIds)
        assertEquals(listOf("rem-del"), cancelledIds)
    }

    @Test
    fun `H-11 auth secret and DEK wrap secret are separated and legacy account migrates safely`() = runTest {
        val email = "owner@example.test"
        val rawPassword = "SuperSecretPassword!1"
        val authSecret = CryptoEngine.deriveAuthSecret(rawPassword, email, 10_000)
        val wrapSecret = CryptoEngine.deriveDekWrappingSecret(rawPassword)

        assertNotEquals(rawPassword, authSecret)
        assertNotEquals(rawPassword, wrapSecret)
        assertNotEquals(authSecret, wrapSecret)
        assertFalse(wrapSecret.contains(authSecret))

        val uid = "11111111-1111-1111-1111-111111111111"
        val deviceId = "dddddddd-dddd-dddd-dddd-dddddddddddd"
        val dek = CryptoEngine.generateDek()
        // Simulate existing legacy main_admin account (GoTrue uses rawPassword, key_wraps uses rawPassword)
        var serverGoTruePassword = rawPassword
        var serverPwWrap = CryptoEngine.wrapDekWithSecret(dek, rawPassword, 10_000)
        var serverKeyVersion = 1
        var patchCount = 0
        var userPutCount = 0
        val rawUrlsAndBodies = mutableListOf<Pair<String, String?>>()

        val transport = object : SupabaseTransport {
            override fun request(
                method: String,
                url: String,
                headers: Map<String, String>,
                body: String?
            ): SupabaseTransport.Response {
                rawUrlsAndBodies.add("$method $url" to body)
                return when {
                    url.contains("grant_type=password") -> {
                        val req = JSONObject(body!!)
                        if (req.getString("password") == serverGoTruePassword) {
                            SupabaseTransport.Response(
                                200,
                                JSONObject()
                                    .put("access_token", "tok").put("refresh_token", "ref").put("expires_in", 3600)
                                    .put("user", JSONObject().put("id", uid).put("email", email))
                                    .toString()
                            )
                        } else {
                            SupabaseTransport.Response(400, """{"error":"invalid_grant","error_description":"Invalid login credentials"}""")
                        }
                    }
                    url.contains("/rpc/register_device") ->
                        SupabaseTransport.Response(200, JSONObject().put("id", deviceId).toString())
                    url.contains("/rest/v1/profiles") ->
                        SupabaseTransport.Response(
                            200,
                            JSONArray().put(
                                JSONObject().put("id", uid).put("email", email)
                                    .put("display_name", "مالک").put("avatar_initial", "م")
                                    .put("role", "main_admin").put("created_at", now).put("updated_at", now)
                            ).toString()
                        )
                    method == "GET" && url.contains("/rest/v1/key_wraps") ->
                        SupabaseTransport.Response(
                            200,
                            JSONArray().put(
                                JSONObject()
                                    .put("password_wrapped_dek", serverPwWrap.wrappedBase64)
                                    .put("password_kdf_salt", serverPwWrap.saltBase64)
                                    .put("password_kdf_iterations", serverPwWrap.iterations)
                                    .put("password_wrap_iv", serverPwWrap.ivBase64)
                                    .put("recovery_wrapped_dek", serverPwWrap.wrappedBase64)
                                    .put("recovery_kdf_salt", serverPwWrap.saltBase64)
                                    .put("recovery_kdf_iterations", serverPwWrap.iterations)
                                    .put("recovery_wrap_iv", serverPwWrap.ivBase64)
                                    .put("key_version", serverKeyVersion)
                            ).toString()
                        )
                    method == "PATCH" && url.contains("/rest/v1/key_wraps") -> {
                        patchCount++
                        val p = JSONObject(body!!)
                        serverPwWrap = com.example.core.crypto.WrappedKey(
                            wrappedBase64 = p.getString("password_wrapped_dek"),
                            ivBase64 = p.getString("password_wrap_iv"),
                            saltBase64 = p.getString("password_kdf_salt"),
                            iterations = p.getInt("password_kdf_iterations")
                        )
                        serverKeyVersion = p.getInt("key_version")
                        SupabaseTransport.Response(
                            200,
                            JSONArray().put(JSONObject().put("account_id", uid)).toString()
                        )
                    }
                    method == "PUT" && url.endsWith("/auth/v1/user") -> {
                        userPutCount++
                        serverGoTruePassword = JSONObject(body!!).getString("password")
                        SupabaseTransport.Response(200, "{}")
                    }
                    else -> SupabaseTransport.Response(404, "{}")
                }
            }
        }

        val store = object : SupabaseSessionStore {
            var v: String? = null
            override fun load(): String? = v
            override fun save(json: String?) { v = json }
        }
        val b = SupabaseBackend(
            projectUrl = "https://example.supabase.co",
            anonKey = "anon-key",
            transport = transport,
            sessionStore = store,
            kdfIterations = 10_000
        )

        // First sign-in transparently migrates legacy account to separated authSecret + wrapSecret
        val firstRes = b.signIn(email, rawPassword, "Phone")
        assertTrue(firstRes is AppResult.Ok)
        assertArrayEquals(dek, (firstRes as AppResult.Ok).value.dek)
        assertEquals(1, patchCount)
        assertEquals(1, userPutCount)
        assertEquals(authSecret, serverGoTruePassword)
        assertTrue(CryptoEngine.unwrapDekWithSecret(serverPwWrap, wrapSecret) is AppResult.Ok)
        assertTrue(CryptoEngine.unwrapDekWithSecret(serverPwWrap, rawPassword) is AppResult.Err)

        // Second sign-in never sends rawPassword at all!
        rawUrlsAndBodies.clear()
        val secondRes = b.signIn(email, rawPassword, "Phone 2")
        assertTrue(secondRes is AppResult.Ok)
        assertArrayEquals(dek, (secondRes as AppResult.Ok).value.dek)
        assertTrue(rawUrlsAndBodies.none { it.second?.contains(rawPassword) == true })
    }
}
