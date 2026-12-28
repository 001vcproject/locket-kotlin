package com.example

import com.example.modules.accounting.IranianBankSmsParser
import com.example.modules.accounting.SmsParseOutcome
import com.example.modules.accounting.TxDirection
import org.junit.Assert.*
import org.junit.Test

/**
 * Comprehensive synthetic Iranian bank SMS parser tests (zero real numbers or secrets).
 */
class IranianBankSmsParserTest {
    private val now = 1_750_000_000_000L

    @Test
    fun `parses synthetic mellat deposit with persian digits and arabic letters`() {
        val res = IranianBankSmsParser.parse(
            "BANKMELLAT",
            "واريز به حساب ***4567 مبلغ: ۱٬۵۰۰٬۰۰۰ ريال مانده: ۲٬۵۰۰٬۰۰۰ ريال 1404/03/15 12:30",
            now
        )
        assertTrue(res is SmsParseOutcome.Transaction)
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertEquals("mellat", tx.bankId)
        assertEquals(TxDirection.IN, tx.direction)
        assertEquals(1_500_000L, tx.amountRial)
        assertEquals(2_500_000L, tx.resultingBalanceRial)
        assertEquals("4567", tx.maskedTail)
    }

    @Test
    fun `legacy ansar and ghavamin senders map to sepah`() {
        val ansar = IranianBankSmsParser.parse("ANSAR", "برداشت 250,000 ریال مانده 900,000 ریال", now)
        assertEquals("sepah", (ansar as SmsParseOutcome.Transaction).tx.bankId)

        val ghavamin = IranianBankSmsParser.parse("GHAVAMIN", "واریز 500,000 ریال مانده 1,400,000 ریال", now)
        assertEquals("sepah", (ghavamin as SmsParseOutcome.Transaction).tx.bankId)
    }

    @Test
    fun `supports blu and dima digital banks`() {
        val blu = IranianBankSmsParser.parse("BLU", "خرید 120,000 تومان از فروشگاه نمونه مانده 880,000 تومان", now)
        val bluTx = (blu as SmsParseOutcome.Transaction).tx
        assertEquals("blu", bluTx.bankId)
        assertEquals(1_200_000L, bluTx.amountRial) // Toman converted to exact Rial
        assertEquals(8_800_000L, bluTx.resultingBalanceRial)

        val dima = IranianBankSmsParser.parse("DIMA", "واریز 500,000 ریال موجودی 1,000,000 ریال", now)
        assertEquals("dima", (dima as SmsParseOutcome.Transaction).tx.bankId)
    }

    @Test
    fun `destination bank name inside transfer body does not steal bank identity`() {
        val res = IranianBankSmsParser.parse(
            "MELLI",
            "برداشت از حساب شما به بانک صادرات مبلغ 300,000 ریال مانده 700,000 ریال",
            now
        )
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertEquals("melli", tx.bankId)
        assertEquals(TxDirection.OUT, tx.direction)
    }

    @Test
    fun `promotional link sms and balance substring trap are ignored`() {
        val promo = IranianBankSmsParser.parse(
            "MELLAT",
            "تخفیف ویژه! موجودی انبار محدود است همین حالا خرید کنید https://example.ir/promo",
            now
        )
        assertTrue(promo is SmsParseOutcome.Ignored)

        val welcome = IranianBankSmsParser.parse("SAMAN", "به سامانه اینترنت بانک خوش آمدید.", now)
        assertTrue(welcome is SmsParseOutcome.Ignored)
    }

    @Test
    fun `card number after balance label is never treated as balance`() {
        val res = IranianBankSmsParser.parse(
            "SAMAN",
            "خرید مبلغ 200,000 ریال موجودی: 6219861012345678",
            now
        )
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertNull(tx.resultingBalanceRial)
        assertEquals(200_000L, tx.amountRial)
    }

    @Test
    fun `fee only message is parsed as withdrawal`() {
        val res = IranianBankSmsParser.parse(
            "TEJARAT",
            "کارمزد مبلغ 12,000 ریال کسر شد مانده 488,000 ریال",
            now
        )
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertEquals(TxDirection.OUT, tx.direction)
        assertEquals(12_000L, tx.amountRial)
        assertEquals("FEE", tx.txType)
    }

    @Test
    fun `trailing minus overdraft format parses as withdrawal`() {
        val res = IranianBankSmsParser.parse(
            "PASARGAD",
            "حساب ***1122 مبلغ 350,000- ریال مانده 1,200,000 ریال",
            now
        )
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertEquals(TxDirection.OUT, tx.direction)
        assertEquals(350_000L, tx.amountRial)
    }

    @Test
    fun `latest balance wins when multiple balances appear`() {
        val res = IranianBankSmsParser.parse(
            "SADERAT",
            "برداشت 100,000 ریال مانده: 900,000 ریال کارمزد کسر شد مانده: 890,000 ریال",
            now
        )
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertEquals(890_000L, tx.resultingBalanceRial)
    }

    @Test
    fun `otp purchase sms extracts merchant hint without ever storing otp code`() {
        val res = IranianBankSmsParser.parse(
            "SAMAN",
            "رمز123456 مبلغ 450,000 ریال فروشگاه: کافه نمونه",
            now
        )
        assertTrue(res is SmsParseOutcome.MerchantHintOnly)
        val hint = (res as SmsParseOutcome.MerchantHintOnly).hint
        assertTrue(hint.merchantName.contains("کافه"))
        assertFalse(hint.toString().contains("123456"))

        val glued = IranianBankSmsParser.parse("BLU", "code998877 مبلغ 100000 ریال پذیرنده: سوپر نمونه", now)
        assertTrue(glued is SmsParseOutcome.MerchantHintOnly)
        assertFalse(glued.toString().contains("998877"))
    }

    @Test
    fun `ambiguous bank sms goes to review queue and never crashes`() {
        val review = IranianBankSmsParser.parse("MELLAT", "اطلاع‌رسانی تراکنش حساب شما ثبت شد", now)
        assertTrue(review is SmsParseOutcome.NeedsReview)

        val garbage = IranianBankSmsParser.parse("", "\u0000\n\t!!!???###", now)
        assertTrue(garbage is SmsParseOutcome.Ignored)
    }

    @Test
    fun `legacy mellat sms without bank name still recognized`() {
        val res = IranianBankSmsParser.parse(
            "3000999",
            "حساب ***2233 برداشت 100,000 ریال مانده: 500,000 ریال 03/15-14:20",
            now
        )
        assertTrue(res is SmsParseOutcome.Transaction)
        assertEquals("mellat", (res as SmsParseOutcome.Transaction).tx.bankId)
    }

    @Test
    fun `identical sms produces deterministic fingerprint regardless of digit script or arabic letters`() {
        val a = IranianBankSmsParser.parse(
            "BANKMELLAT",
            "واريز مبلغ: ۱٬۲۵۰٬۰۰۰ ريال مانده: ۳٬۰۰۰٬۰۰۰ ريال 1404/02/10 10:15",
            now
        ) as SmsParseOutcome.Transaction
        val b = IranianBankSmsParser.parse(
            "BANKMELLAT",
            "واریز مبلغ: 1,250,000 ریال مانده: 3,000,000 ریال 1404/02/10 10:15",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals(a.tx.fingerprint, b.tx.fingerprint)
    }

    @Test
    fun `fake loan promo containing digits and bank name is ignored`() {
        val res = IranianBankSmsParser.parse(
            "MELLI",
            "وام فوری 500,000,000 ریالی بانک ملی! برای ثبت نام به لینک https://promo.example.test مراجعه کنید",
            now
        )
        assertTrue(res is SmsParseOutcome.Ignored)
    }

    @Test
    fun `negative balance or overdraft marker parses safely without crashing`() {
        val res = IranianBankSmsParser.parse(
            "PASARGAD",
            "برداشت 750,000 ریال مانده: 1,500,000 ریال کارت ***9012 1404/05/01 18:45",
            now
        )
        assertTrue(res is SmsParseOutcome.Transaction)
        val tx = (res as SmsParseOutcome.Transaction).tx
        assertEquals("9012", tx.maskedTail)
        assertEquals(750_000L, tx.amountRial)
        assertEquals(1_500_000L, tx.resultingBalanceRial)
    }

    @Test
    fun `T04 iso date and compact dash time never trigger trailing minus amount or direction`() {
        val iso = IranianBankSmsParser.parse(
            "MELLAT",
            "واریز مبلغ 500,000 ریال مانده 1,500,000 ریال تاریخ 1404-05-12",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals(TxDirection.IN, iso.tx.direction)
        assertEquals(500_000L, iso.tx.amountRial)
        assertEquals(1_500_000L, iso.tx.resultingBalanceRial)

        val dashTime = IranianBankSmsParser.parse(
            "SAMAN",
            "واریز 250,000 ریال مانده 900,000 ریال 0512-14:30",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals(TxDirection.IN, dashTime.tx.direction)
        assertEquals(250_000L, dashTime.tx.amountRial)
        assertEquals(900_000L, dashTime.tx.resultingBalanceRial)
    }

    @Test
    fun `T05 balance and amount regexes never merge digits across newlines`() {
        val res = IranianBankSmsParser.parse(
            "MELLI",
            "برداشت 500,000 ریال\nمانده 1,000,000\n1404/05/12",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals(500_000L, res.tx.amountRial)
        assertEquals(1_000_000L, res.tx.resultingBalanceRial)

        val nextLineDate = IranianBankSmsParser.parse(
            "MELLI",
            "واریز 300,000 ریال\nمانده: 2,400,000 ریال\n123456",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals(300_000L, nextLineDate.tx.amountRial)
        assertEquals(2_400_000L, nextLineDate.tx.resultingBalanceRial)
    }

    @Test
    fun `T15 merchant regex does not match substring inside bank name saderat`() {
        val res = IranianBankSmsParser.parse(
            "SADERAT",
            "بانک صادرات ایران\nبرداشت 500,000 ریال\nمانده 1,000,000",
            now
        ) as SmsParseOutcome.Transaction
        assertEquals("saderat", res.tx.bankId)
        assertEquals("", res.tx.merchantOrCounterparty)
    }

    @Test
    fun `sample templates sepah refah mellat blu melli tejarat all recognized`() {
        // Sanitized synthetic templates from owner samples (invented numbers).
        val sepah = IranianBankSmsParser.parse("3000", "بانک سپه\nخرید پایانه فروش: 250,000\nحساب: 1234567890123\nمانده:900,000\n5/09-10:00", now) as SmsParseOutcome.Transaction
        assertEquals("sepah", sepah.tx.bankId); assertEquals(250_000L, sepah.tx.amountRial); assertEquals("0123", sepah.tx.maskedTail)

        val refah = IranianBankSmsParser.parse("3000", "بانک رفاه\nحساب123456789\nخرید-250,000\nمانده900,000\n09/05-10:00", now) as SmsParseOutcome.Transaction
        assertEquals("refah", refah.tx.bankId); assertEquals(TxDirection.OUT, refah.tx.direction); assertEquals("6789", refah.tx.maskedTail)

        val refahIn = IranianBankSmsParser.parse("3000", "بانك رفاه\nحساب 123456789\nواریز+250,000\nمانده900,000\n5/09/05-10:00", now) as SmsParseOutcome.Transaction
        assertEquals("refah", refahIn.tx.bankId); assertEquals(TxDirection.IN, refahIn.tx.direction)

        val mellat = IranianBankSmsParser.parse("3000", "حساب1234567890\nبرداشت250,000\nمانده900,000\n05/09/05-10:00", now) as SmsParseOutcome.Transaction
        assertEquals("mellat", mellat.tx.bankId); assertEquals(250_000L, mellat.tx.amountRial); assertEquals("7890", mellat.tx.maskedTail)

        val bluOut = IranianBankSmsParser.parse("3000", "بلو\nبرداشت پول\nنمونه عزیز، 250,000 ریال از حساب شما پرید.\nموجودی: 900,000 ریال\n10:00\n1404.09.05", now) as SmsParseOutcome.Transaction
        assertEquals("blu", bluOut.tx.bankId); assertEquals(250_000L, bluOut.tx.amountRial); assertEquals(900_000L, bluOut.tx.resultingBalanceRial)

        val bluIn = IranianBankSmsParser.parse("3000", "بلو\nواریز پول\nنمونه عزیز، 250,000 ریال به حساب شما نشست.\nموجودی: 900,000 ریال", now) as SmsParseOutcome.Transaction
        assertEquals("blu", bluIn.tx.bankId); assertEquals(TxDirection.IN, bluIn.tx.direction)

        val melli = IranianBankSmsParser.parse("3000", "بانك ملي ايران\nبرداشت:-250,000\nحساب:91234\nمانده:900,000\n0905-10:00", now) as SmsParseOutcome.Transaction
        assertEquals("melli", melli.tx.bankId); assertEquals("1234", melli.tx.maskedTail)

        val tejarat = IranianBankSmsParser.parse("3000", "*بانک تجارت*\nحساب: 12345678901234\nبرداشت: 250,000 ریال\nاز طریق: پایانه فروش\nمانده: 900,000 ریال\n1404/09/05\n10:00", now) as SmsParseOutcome.Transaction
        assertEquals("tejarat", tejarat.tx.bankId); assertEquals("1234", tejarat.tx.maskedTail)
    }
}
