package com.example.modules.accounting

import com.example.core.util.PersianFormat

/** Formatting and validation for the card details a user types in. Values are stored as bare Latin characters. */
object BankCardInfo {
    fun digits(raw: String, max: Int): String =
        PersianFormat.toLatinDigits(raw).filter { it in '0'..'9' }.take(max)

    /** 24 digits without the country code; a pasted "IR.." prefix, spaces and dashes are dropped. */
    fun ibanDigits(raw: String): String = digits(raw, 24)

    fun accountNumber(raw: String): String =
        PersianFormat.toLatinDigits(raw).filter { it in '0'..'9' || it == '.' || it == '-' || it == '/' }.take(30)

    fun groupCard(number: String): String = number.chunked(4).joinToString(" ")

    fun fullIban(ibanDigits: String): String = if (ibanDigits.isEmpty()) "" else "IR$ibanDigits"

    fun groupIban(ibanDigits: String): String = fullIban(ibanDigits).chunked(4).joinToString(" ")

    /** Stored as YYMM, shown as YY/MM. */
    fun formatExpiry(value: String): String =
        if (value.length == 4) "${value.take(2)}/${value.drop(2)}" else value

    /** Each error is null for an empty field, so every field stays optional. */
    fun cardError(v: String): String? = when {
        v.isEmpty() -> null
        v.length != 16 -> "شماره کارت ۱۶ رقم است"
        !isValidLuhn(v) -> "شماره کارت درست نیست؛ رقم‌ها را دوباره بررسی کنید"
        else -> null
    }

    private fun isValidLuhn(v: String): Boolean {
        var sum = 0
        v.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }

    fun ibanError(v: String): String? = when {
        v.isEmpty() -> null
        v.length != 24 -> "شبا بعد از IR باید ۲۴ رقم باشد"
        !isValidIban(v) -> "شماره شبا درست نیست؛ رقم‌ها را دوباره بررسی کنید"
        else -> null
    }

    fun expiryError(v: String): String? =
        if (v.isEmpty() || (v.length == 4 && v.all { it in '0'..'9' } && v.drop(2).toInt() in 1..12)) null else "تاریخ را به شکل سال و ماه بنویسید؛ مثلاً 0807"

    fun cvvError(v: String): String? = if (v.isEmpty() || v.length in 3..4) null else "CVV2 سه یا چهار رقم است"

    /** ISO 13616 mod-97 check for an Iranian IBAN ("IR" = 1827). */
    private fun isValidIban(v: String): Boolean {
        val rearranged = v.drop(2) + "1827" + v.take(2)
        return rearranged.fold(0) { rem, c -> (rem * 10 + (c - '0')) % 97 } == 1
    }
}
