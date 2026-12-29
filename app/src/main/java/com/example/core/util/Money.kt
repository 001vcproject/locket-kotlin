package com.example.core.util

/**
 * Money representation and Toman display rules for Locket.
 *
 * Rules:
 * - Store EXACT values internally in Rial (Long, integer, zero decimals).
 * - Display Toman by dropping the final Rial digit (1,234 Rial -> 123 Toman; truncation toward zero).
 * - Compute totals in exact Rial first, then convert to Toman ONCE so totals remain accurate.
 * - Privacy toggle hides ALL amounts as fixed dots (never blurred readable figures).
 */
object Money {
    const val HIDDEN_MASK = "••••••"
    const val ROUNDING_EXPLANATION_FA =
        "مبالغ بانکی به‌صورت دقیق بر حسب ریال ذخیره می‌شوند و هنگام نمایش، رقم آخر ریال حذف شده و به تومان صحیح نمایش داده می‌شود (مثلاً ۱٬۲۳۴ ریال برابر ۱۲۳ تومان). جمع‌ها ابتدا با ریال دقیق محاسبه و سپس فقط یک‌بار به تومان تبدیل می‌شوند؛ بنابراین ممکن است جمع کل با جمع اعداد تومانیِ نمایش‌داده‌شده چند تومان تفاوت جزئی داشته باشد."

    /** Converts exact Rial to integer Toman by dropping the final Rial digit. */
    fun rialToToman(rial: Long): Long = rial / 10L

    /** Converts user-entered Toman (used only in Notebook debts/checks/settlements) to exact Rial. */
    fun tomanToRial(toman: Long): Long =
        runCatching { Math.multiplyExact(toman, 10L) }
            .getOrElse { if (toman < 0) Long.MIN_VALUE else Long.MAX_VALUE }

    /** Sums exact Rial values first, then converts to Toman once. */
    fun sumRialToToman(rials: Iterable<Long>): Long = rialToToman(rials.fold(0L) { acc, v -> acc + v })

    /** Formats exact Rial as integer Toman in Persian digits, respecting privacy masking. */
    fun formatTomanFromRial(
        rial: Long,
        hideAmounts: Boolean = false,
        showUnit: Boolean = true,
        showSign: Boolean = false
    ): String {
        if (hideAmounts) return if (showUnit) "$HIDDEN_MASK تومان" else HIDDEN_MASK
        val toman = rialToToman(rial)
        val sign = when {
            showSign && toman > 0 -> "+"
            else -> ""
        }
        val num = PersianFormat.formatInteger(toman)
        return if (showUnit) "$sign$num تومان" else "$sign$num"
    }

    /** Formats exact Rial with unit when explicitly inspecting raw bank values (e.g. discrepancy detail). */
    fun formatExactRial(rial: Long, hideAmounts: Boolean = false): String {
        if (hideAmounts) return "$HIDDEN_MASK ریال"
        return "${PersianFormat.formatInteger(rial)} ریال"
    }

    /** Parses a Toman text input strictly into exact Long Toman without modifying invalid input. */
    fun parseTomanInput(raw: String): Long? {
        val cleaned = PersianFormat.toLatinDigits(raw)
            .replace(",", "")
            .replace("٬", "")
            .replace("_", "")
            .replace(" ", "")
            .trim()
        if (cleaned.isEmpty()) return null
        if (!Regex("^\\d+$").matches(cleaned)) return null
        return cleaned.toLongOrNull()
    }
}
