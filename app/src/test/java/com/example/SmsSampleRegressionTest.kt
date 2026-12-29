package com.example

import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.PersianFormat
import com.example.modules.accounting.IranianBankSmsParser
import com.example.modules.accounting.SmsParseOutcome
import com.example.modules.accounting.TxDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real-world SMS layouts with made-up account numbers, names and codes. */
class SmsSampleRegressionTest {
    /** Delivered days after the stamped date, so the date has to come from the text. */
    private val arrival = JalaliCalendar.toEpochMillis(JalaliDate(1405, 10, 5), 12, 0, 0)

    private fun check(sender: String, body: String, direction: TxDirection, amount: Long, balance: Long, stamp: String) {
        val outcome = IranianBankSmsParser.parse(sender, body, arrival)
        assertTrue("not a transaction: $body", outcome is SmsParseOutcome.Transaction)
        val tx = (outcome as SmsParseOutcome.Transaction).tx
        assertEquals(direction, tx.direction)
        assertEquals(amount, tx.amountRial)
        assertEquals(balance, tx.resultingBalanceRial)
        val date = JalaliCalendar.fromEpochMillis(tx.occurredAtMillis)
        val time = PersianFormat.toLatinDigits(JalaliCalendar.formatTime(tx.occurredAtMillis))
        assertEquals(stamp, "${date.year}/${date.month}/${date.day} $time")
    }

    @Test
    fun `melli trailing plus and glued month-day stamp`() = check(
        "700717", "بانك ملي ايران\nسود سهام عدالت:14,015,371+\nحساب:11111\nمانده:15,814,873\n0927-01:35",
        TxDirection.IN, 14_015_371L, 15_814_873L, "1405/9/27 01:35"
    )

    @Test
    fun `melli trailing minus`() = check(
        "700717", "بانك ملي ايران\nانتقال:10,011,000-\nحساب:11111\nمانده:123,873\n0927-23:47",
        TxDirection.OUT, 10_011_000L, 123_873L, "1405/9/27 23:47"
    )

    @Test
    fun `refah one digit year`() = check(
        "REFAH", "بانک رفاه\nحساب 123456789\nواریز6,741,537+\nواریز متمرکز حقوق آبان ماه 1405\nمانده10,341,754\n5/09/01-20:07",
        TxDirection.IN, 6_741_537L, 10_341_754L, "1405/9/1 20:07"
    )

    @Test
    fun `refah month-day is not read as year-month-day`() = check(
        "REFAH", "بانک رفاه\nحساب123456789\nخرید1,530,000-\nمانده14,480,217\n08/06-21:45",
        TxDirection.OUT, 1_530_000L, 14_480_217L, "1405/8/6 21:45"
    )

    @Test
    fun `sepah month-day stamp`() = check(
        "SEPAH", "بانک سپه\nخرید پایانه فروش: 30,000,000\nحساب :1000000001111\nمانده:1,504,487,975\n8/26-18:46",
        TxDirection.OUT, 30_000_000L, 1_504_487_975L, "1405/8/26 18:46"
    )

    @Test
    fun `mellat compact layout`() = check(
        "Bank Mellat", "حساب1000001111\nبرداشت500,000,000\nمانده8,999,747,293\n05/09/29-21:42",
        TxDirection.OUT, 500_000_000L, 8_999_747_293L, "1405/9/29 21:42"
    )

    @Test
    fun `blu sentence layout`() = check(
        "blubank", "بلو\nواریز پول\nکاربر عزیز، 10,000,000 ریال به حساب شما نشست.\nموجودی: 21,134,091 ریال\n۲۲:۴۱\n۱۴۰۵.۰۹.۳۰",
        TxDirection.IN, 10_000_000L, 21_134_091L, "1405/9/30 22:41"
    )

    @Test
    fun `blu from its mobile shaped sender is detected`() {
        // Blu's real sender looks like a personal mobile; it must still parse.
        check(
            "+989999987641", "بلو\nبرداشت پول\nکاربر عزیز، 250,000 ریال از حساب شما پرید.\nموجودی: 900,000 ریال\n10:00\n1405.09.05",
            TxDirection.OUT, 250_000L, 900_000L, "1405/9/5 10:00"
        )
        val outcome = IranianBankSmsParser.parse(
            "09999987641", "بلو\nواریز پول\nکاربر عزیز، 250,000 ریال به حساب شما نشست.\nموجودی: 900,000 ریال", arrival
        )
        assertEquals("blu", (outcome as SmsParseOutcome.Transaction).tx.bankId)
    }

    @Test
    fun `personal number with blu wording is still ignored`() {
        val outcome = IranianBankSmsParser.parse(
            "09120001122", "بلو\nواریز پول\nکاربر عزیز، 250,000 ریال به حساب شما نشست.\nموجودی: 900,000 ریال", arrival
        )
        assertEquals(SmsParseOutcome.Ignored, outcome)
    }

    @Test
    fun `blu sender promo with link is ignored`() {
        val outcome = IranianBankSmsParser.parse(
            "+989999987641", "بلو\nموجودی شما دو برابر می‌شود، روی لینک بزنید https://example.com/x", arrival
        )
        assertEquals(SmsParseOutcome.Ignored, outcome)
    }

    @Test
    fun `tejarat labelled layout`() = check(
        "TejaratBank", "*بانک تجارت*\nحساب: 0000000001111\nبرداشت: 1,411,000 ریال\nاز طریق: شتاب\nمانده: 114,039 ریال\n1405/09/26\n18:23",
        TxDirection.OUT, 1_411_000L, 114_039L, "1405/9/26 18:23"
    )

    @Test
    fun `login notices are ignored`() {
        listOf(
            "blubank" to "بلو\nکاربر عزیز خوش آمدید.\n17:03:01\n1405.10.01",
            "Bank Mellat" to "دیما\nکاربر عزیز خوش آمدید.\n1405/09/30 - 21:38",
            "TejaratBank" to "مشتری گرامی شما در۱۴۰۵/۰۹/۲۶\nساعت۱۸:۲۳وارد همراه بانک تجارت شده اید."
        ).forEach { (sender, body) ->
            assertEquals(SmsParseOutcome.Ignored, IranianBankSmsParser.parse(sender, body, arrival))
        }
    }

    @Test
    fun `blu purchase otp yields only merchant and amount`() {
        val outcome = IranianBankSmsParser.parse(
            "blubank", "بلو\nبفرمایید رمز پویا\nخرید\nاسنپ پي\nمبلغ: 9,050,000 ریال\nرمز: 123456\n16:56", arrival
        )
        val hint = (outcome as SmsParseOutcome.MerchantHintOnly).hint
        assertEquals("اسنپ پی", hint.merchantName)
        assertEquals(9_050_000L, hint.amountRial)
    }
}
