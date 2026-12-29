package com.example

import com.example.core.data.BankSenderEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.PersianFormat
import com.example.modules.accounting.IranianBankSmsParser
import com.example.modules.accounting.ReconciliationEngine
import com.example.modules.accounting.SenderApprovalEngine
import com.example.modules.accounting.SenderDecision
import com.example.modules.accounting.SmsParseOutcome
import com.example.modules.accounting.TxDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage-1 SMS audit fixes. All numbers, codes and names are made up.
 * Guardrails under test: Blu needs explicit approval, personal numbers are
 * ignored, OTP codes are never stored, fee tolerance stays 5,000 Toman.
 */
class Stage1SmsFixesTest {
    private val arrival = JalaliCalendar.toEpochMillis(JalaliDate(1405, 10, 5), 12, 0, 0)

    private fun tx(sender: String, body: String) =
        (IranianBankSmsParser.parse(sender, body, arrival) as SmsParseOutcome.Transaction).tx

    private fun sender(addr: String, bank: String, status: String) = BankSenderEntity(
        id = addr + bank, accountId = "acc1", senderAddress = addr, bankId = bank,
        status = status, createdAt = 1L, updatedAt = 1L
    )

    // --- Canonical sender addresses ---

    @Test
    fun `sender address spellings canonicalize to one key`() {
        val bluForms = listOf(
            "+989999987641", "00989999987641", "09999987641",
            "9999987641", "۰۹۹۹۹۹۸۷۶۴۱", "+98 999 998 7641"
        )
        assertTrue(bluForms.all { PersianFormat.canonicalSenderAddress(it) == "9999987641" })
        assertEquals("200033", PersianFormat.canonicalSenderAddress("+98200033"))
        assertEquals("200033", PersianFormat.canonicalSenderAddress("0098200033"))
        assertEquals("200033", PersianFormat.canonicalSenderAddress("200033"))
        assertEquals("BANKMELLAT", PersianFormat.canonicalSenderAddress("Bank Mellat"))
        assertEquals("BANKMELLAT", PersianFormat.canonicalSenderAddress("bank-mellat"))
        // A short national bulk ID starting with 98 must not collapse onto 3000.
        assertEquals("983000", PersianFormat.canonicalSenderAddress("983000"))
        assertTrue(PersianFormat.isPersonalMobileNumber("09120001122"))
        assertTrue(PersianFormat.isPersonalMobileNumber("+989120001122"))
        assertFalse(PersianFormat.isPersonalMobileNumber("3000"))
    }

    // --- Approval keyed by (address, bank) ---

    @Test
    fun `shared bulk approval does not carry across banks`() {
        val approvedMellat = listOf(sender("3000", "mellat", "APPROVED"))
        assertEquals(
            SenderDecision.APPROVE,
            SenderApprovalEngine.evaluateNewSender("3000", "mellat", approvedMellat)
        )
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender("3000", "saman", approvedMellat)
        )
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender("3000", "unknown", approvedMellat)
        )
    }

    @Test
    fun `rejection cannot be bypassed by address format variants`() {
        val rejected = listOf(sender("+98200033", "mellat", "REJECTED"))
        assertEquals(
            SenderDecision.KEEP_REJECTED,
            SenderApprovalEngine.evaluateNewSender("200033", "mellat", rejected)
        )
        assertEquals(
            SenderDecision.KEEP_REJECTED,
            SenderApprovalEngine.evaluateNewSender("۲۰۰۰۳۳", "mellat", rejected)
        )
        // ...but the same number for another bank is a fresh decision.
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender("200033", "saman", rejected)
        )
        val rejectedAlpha = listOf(sender("Bank Mellat", "mellat", "REJECTED"))
        assertEquals(
            SenderDecision.KEEP_REJECTED,
            SenderApprovalEngine.evaluateNewSender("bank-mellat", "mellat", rejectedAlpha)
        )
    }

    @Test
    fun `blu mobile sender still needs explicit approval in every spelling`() {
        val approvedBluName = listOf(sender("blubank", "blu", "APPROVED"))
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender("09999987641", "blu", approvedBluName)
        )
        val approvedBluNumber = listOf(sender("+989999987641", "blu", "APPROVED"))
        assertEquals(
            SenderDecision.APPROVE,
            SenderApprovalEngine.evaluateNewSender("09999987641", "blu", approvedBluNumber)
        )
    }

    // --- OTP coverage ---

    @Test
    fun `otp phrasings are all detected and never stored`() {
        val bodies = listOf(
            "رمز عبور شما: 123456",
            "رمز یکبار مصرف شما 123456 است",
            "رمز یک‌بار مصرف شما: 123456",
            "رمز پویا شما: 123456",
            "رمز پویای شما 123456",
            "کد پیامکی: 123456",
            "کد پیامکی شما 123 456",
            "رمز عبور: 123 456",
            "رمز: 1234-5678",
            "Your code is 123456",
            "OTP is 123456",
            "PIN: 1234",
            "Your PIN is 123456"
        )
        bodies.forEach { assertTrue(it, IranianBankSmsParser.isOtpMessage(it)) }

        val outcome = IranianBankSmsParser.parse(
            "MELLAT", "رمز عبور شما: 123456 مبلغ 500,000 ریال فروشگاه: کافه نمونه", arrival
        )
        assertTrue(outcome is SmsParseOutcome.MerchantHintOnly)
        assertFalse(outcome.toString().contains("123456"))

        assertFalse(IranianBankSmsParser.isOtpMessage("رمز عبور شما با موفقیت تغییر کرد"))
        assertFalse(IranianBankSmsParser.isOtpMessage("برداشت 500,000 ریال مانده 900,000 ریال"))
    }

    // --- Amount == balance ---

    @Test
    fun `amount equal to resulting balance is not dropped`() {
        val labeled = tx("MELLAT", "واریز مبلغ: 500,000 ریال مانده: 500,000 ریال")
        assertEquals(500_000L, labeled.amountRial)
        assertEquals(500_000L, labeled.resultingBalanceRial)

        val blu = tx(
            "3000",
            "بلو\nواریز پول\nنمونه عزیز، 500,000 ریال به حساب شما نشست.\nموجودی: 500,000 ریال"
        )
        assertEquals("blu", blu.bankId)
        assertEquals(500_000L, blu.amountRial)

        val signed = tx("MELLI", "بانک ملی\nواریز:+500,000\nمانده:500,000")
        assertEquals(TxDirection.IN, signed.direction)
        assertEquals(500_000L, signed.amountRial)
    }

    // --- Signed fee / balance hijack, negative balance ---

    @Test
    fun `signed fee never hijacks amount or direction`() {
        val deposit = tx("MELLAT", "واریز 500,000 ریال کارمزد: -5,000 ریال مانده: 1,495,000 ریال")
        assertEquals(TxDirection.IN, deposit.direction)
        assertEquals(500_000L, deposit.amountRial)
        assertEquals(5_000L, deposit.feeRial)
        assertEquals(1_495_000L, deposit.resultingBalanceRial)

        val withdrawal = tx("MELLAT", "برداشت 200,000 ریال کارمزد: -5,000 ریال مانده: 795,000 ریال")
        assertEquals(200_000L, withdrawal.amountRial)
        assertEquals(5_000L, withdrawal.feeRial)
    }

    @Test
    fun `negative balance parses as negative and does not hijack`() {
        val leading = tx("MELLAT", "واریز 500,000 ریال مانده: -100,000 ریال")
        assertEquals(TxDirection.IN, leading.direction)
        assertEquals(500_000L, leading.amountRial)
        assertEquals(-100_000L, leading.resultingBalanceRial)

        val trailing = tx("MELLAT", "برداشت 200,000 ریال مانده: 100,000- ریال")
        assertEquals(200_000L, trailing.amountRial)
        assertEquals(-100_000L, trailing.resultingBalanceRial)

        // Glued dash is a label separator, not a minus sign.
        val glued = tx("REFAH", "بانک رفاه\nحساب123456789\nخرید-250,000\nمانده-900,000\n09/05-10:00")
        assertEquals(900_000L, glued.resultingBalanceRial)
        assertEquals(250_000L, glued.amountRial)
    }

    // --- Balance label forms ---

    @Test
    fun `balance label qualifier forms parse`() {
        val forms = listOf(
            "موجودی حساب: 900,000 ریال",
            "مانده حساب شما: 900,000 ریال",
            "موجودی حساب شما 900,000 ریال",
            "مانده فعلی حساب شما: 900,000 ریال",
            "موجودی قابل برداشت: 900,000 ریال",
            "باقیمانده حساب: 900,000 ریال"
        )
        forms.forEach { form ->
            val parsed = tx("MELLAT", "برداشت 100,000 ریال\n$form")
            assertEquals(form, 900_000L, parsed.resultingBalanceRial)
            assertEquals(form, 100_000L, parsed.amountRial)
        }
    }

    // --- BIN collisions ---

    @Test
    fun `shared bin needs corroboration`() {
        val samanBin = "خرید 100,000 ریال کارت 621986******1234 مانده 900,000 ریال"
        assertEquals("unknown", tx("3000", samanBin).bankId)
        assertEquals("saman", tx("3000", "$samanBin\nبانک سامان").bankId)

        val mellatBin = "خرید 100,000 ریال کارت 610433******1234 مانده 900,000 ریال"
        assertEquals("unknown", tx("3000", mellatBin).bankId)
        assertEquals("dima", tx("3000", "$mellatBin\nدیما").bankId)

        // Unambiguous BIN still identifies on its own.
        assertEquals(
            "melli",
            tx("3000", "خرید 100,000 ریال کارت 603799******1234 مانده 900,000 ریال").bankId
        )
    }

    // --- ZWNJ folding ---

    @Test
    fun `zwnj spellings match like spaced spellings`() {
        assertEquals(
            "post_bank",
            tx("3000", "پست‌بانک\nواریز 500,000 ریال مانده 900,000 ریال").bankId
        )
        assertEquals(
            "iran_zamin",
            tx("3000", "بانک ایران‌زمین\nبرداشت 100,000 ریال مانده 900,000 ریال").bankId
        )
        assertTrue(IranianBankSmsParser.isOtpMessage("کد یک‌بار مصرف: 123456"))
    }

    // --- Merchant digit guard ---

    @Test
    fun `merchant never carries a code-like digit run`() {
        val parsed = tx("SAMAN", "خرید 200,000 ریال فروشگاه: نمونه 123456 مانده 800,000 ریال")
        assertFalse(parsed.merchantOrCounterparty.contains("123456"))

        val otpOutcome = IranianBankSmsParser.parse(
            "blubank", "بلو\nخرید\n123456\nمبلغ: 9,050,000 ریال\nرمز: 654321", arrival
        )
        assertFalse(otpOutcome.toString().contains("123456"))
        assertFalse(otpOutcome.toString().contains("654321"))

        // Short digits that are part of a real name survive.
        val named = tx("SAMAN", "خرید 200,000 ریال فروشگاه: نمونه ۲۴ مانده 800,000 ریال")
        assertTrue(named.merchantOrCounterparty.contains("24"))
    }

    // --- Exact money parsing ---

    @Test
    fun `money parsing is exact beyond double precision`() {
        val big = tx(
            "MELLAT",
            "واریز مبلغ: 9,007,199,254,740,993 ریال مانده: 9,007,199,254,740,993 ریال"
        )
        assertEquals(9_007_199_254_740_993L, big.amountRial)
        assertEquals(9_007_199_254_740_993L, big.resultingBalanceRial)

        val decimal = tx("BLU", "خرید 1250.50 تومان مانده 10000.00 تومان")
        assertEquals(12_505L, decimal.amountRial)
        assertEquals(100_000L, decimal.resultingBalanceRial)

        val dotGrouped = tx("MELLAT", "واریز 1.250.000 ریال مانده 2.500.000 ریال")
        assertEquals(1_250_000L, dotGrouped.amountRial)
        assertEquals(2_500_000L, dotGrouped.resultingBalanceRial)
    }

    // --- Date sanity ---

    @Test
    fun `gregorian stamp converts and future stamps fall back to arrival`() {
        val gregorian = tx("MELLAT", "واریز 500,000 ریال مانده 900,000 ریال 2025/12/29 10:00")
        assertEquals(
            JalaliDate(1404, 10, 8),
            JalaliCalendar.fromEpochMillis(gregorian.occurredAtMillis)
        )

        val futureJalali = tx("MELLAT", "واریز 500,000 ریال مانده 900,000 ریال 1405/12/29 10:00")
        assertEquals(arrival, futureJalali.occurredAtMillis)

        val futureGregorian = tx("MELLAT", "واریز 500,000 ریال مانده 900,000 ریال 2026/12/29 10:00")
        assertTrue(futureGregorian.occurredAtMillis <= arrival + 24L * 3_600_000L)

        val pastJalali = tx("MELLAT", "واریز 500,000 ریال مانده 900,000 ریال 1405/09/29 10:00")
        assertEquals(
            JalaliDate(1405, 9, 29),
            JalaliCalendar.fromEpochMillis(pastJalali.occurredAtMillis)
        )
    }

    // --- Reconciliation fee ---

    private fun btx(
        id: String, dir: String, amount: Long, bal: Long?, ts: Long,
        fee: Long = 0L, type: String = "TRANSFER"
    ) = BankTransactionEntity(
        id = id, accountId = "acc1", bankAccountId = "ba1", bankId = "mellat",
        fingerprint = "fp_$id", direction = dir, amountRial = amount,
        resultingBalanceRial = bal, feeRial = fee, occurredAt = ts, arrivalAt = ts,
        txType = type, channel = "شتاب", createdAt = ts, updatedAt = ts
    )

    @Test
    fun `reconciliation accounts for feeRial within the same tolerance`() {
        // Withdrawal: balance moves by amount + fee (fee alone > tolerance).
        assertTrue(
            ReconciliationEngine.reconcileAccount(
                "ba1",
                listOf(
                    btx("1", "IN", 1_000_000, 1_000_000, 1_000),
                    btx("2", "OUT", 200_000, 740_000, 2_000, fee = 60_000)
                ),
                fullHistory = true
            ).second.isEmpty()
        )
        // Deposit: balance moves by amount - fee.
        assertTrue(
            ReconciliationEngine.reconcileAccount(
                "ba1",
                listOf(
                    btx("1", "IN", 1_000_000, 1_000_000, 1_000),
                    btx("2", "IN", 200_000, 1_140_000, 2_000, fee = 60_000)
                ),
                fullHistory = true
            ).second.isEmpty()
        )
        // Fee-only: amount already is the fee, never counted twice.
        assertTrue(
            ReconciliationEngine.reconcileAccount(
                "ba1",
                listOf(
                    btx("1", "IN", 1_000_000, 1_000_000, 1_000),
                    btx("2", "OUT", 60_000, 940_000, 2_000, fee = 60_000, type = "FEE")
                ),
                fullHistory = true
            ).second.isEmpty()
        )
        // Tolerance is still exactly 50,000 Rial (5,000 Toman).
        assertTrue(
            ReconciliationEngine.reconcileAccount(
                "ba1",
                listOf(
                    btx("1", "IN", 1_000_000, 1_000_000, 1_000),
                    btx("2", "OUT", 200_000, 750_000, 2_000)
                ),
                fullHistory = true
            ).second.isEmpty()
        )
        assertEquals(
            1,
            ReconciliationEngine.reconcileAccount(
                "ba1",
                listOf(
                    btx("1", "IN", 1_000_000, 1_000_000, 1_000),
                    btx("2", "OUT", 200_000, 749_999, 2_000)
                ),
                fullHistory = true
            ).second.size
        )
    }
}
