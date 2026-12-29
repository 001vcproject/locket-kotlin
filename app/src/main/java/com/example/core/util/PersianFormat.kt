package com.example.core.util

/**
 * Persian (fa-IR) text, digit, and normalization utilities aligned with
 * standard Persian orthography (https://github.com/ali2000hos/persian-writing).
 *
 * Rules:
 * - Card numbers, IBAN/card tails, TOTP codes, and secret tokens use Latin digits.
 * - All other user-facing numbers (amounts, counts, dates, times, ages) use Persian digits.
 * - Arabic letter variants (ي ك ة أ إ ؤ ئ ى) are normalized to standard Persian letters.
 */
object PersianFormat {
    private val PERSIAN_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
    private val ARABIC_DIGITS = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')

    const val ZWNJ = '\u200C'
    private val SPACE_RUN_REGEX = Regex("[\\t ]+")
    private val WHITESPACE_RUN_REGEX = Regex("\\s+")
    private val MI_PREFIX_REGEX = Regex("(?<=^|\\s)(ن?می) (?=[\u0600-\u06FF])")

    /** Converts any Latin or Arabic-Indic digits to Persian digits. */
    fun toPersianDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '0'..'9' -> sb.append(PERSIAN_DIGITS[ch - '0'])
                in '٠'..'٩' -> sb.append(PERSIAN_DIGITS[ch - '٠'])
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Converts any Persian or Arabic-Indic digits to Latin digits (0-9). */
    fun toLatinDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '۰'..'۹' -> sb.append(('0' + (ch - '۰')))
                in '٠'..'٩' -> sb.append(('0' + (ch - '٠')))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Formats a Long with thousands separator using Persian digits (e.g., ۱٬۲۳۴). */
    fun formatInteger(value: Long, groupSeparator: String = "٬"): String {
        val negative = value < 0
        val absStr = kotlin.math.abs(value).toString()
        val sb = StringBuilder()
        if (negative) sb.append('−')
        val len = absStr.length
        for (i in 0 until len) {
            sb.append(absStr[i])
            val remaining = len - 1 - i
            if (remaining > 0 && remaining % 3 == 0) {
                sb.append(groupSeparator)
            }
        }
        return toPersianDigits(sb.toString())
    }

    fun formatInt(value: Int, groupSeparator: String = "٬"): String =
        formatInteger(value.toLong(), groupSeparator)

    /** Formats a 2-digit clock number in Persian digits (e.g., ۰۹). */
    fun pad2(value: Int): String = toPersianDigits(value.toString().padStart(2, '0'))

    /** Formats card tail strictly in Latin digits (e.g., **** 1234). */
    fun formatMaskedCardTail(tail: String?): String {
        val digits = tail?.let { toLatinDigits(it).filter { c -> c.isDigit() } }.orEmpty()
        if (digits.isEmpty()) return "نامشخص"
        val last4 = if (digits.length >= 4) digits.takeLast(4) else digits
        return "•••• $last4"
    }

    /** Card/account tail for display: in the clear unless the user turned hiding on in settings. */
    fun formatCardTail(tail: String?, hide: Boolean): String {
        val masked = formatMaskedCardTail(tail)
        return if (hide) masked else masked.removePrefix("•••• ")
    }

    /** Formats secret codes / TOTP strictly in Latin digits grouped for readability. */
    fun formatSecretCodeLatin(code: String): String {
        val latin = toLatinDigits(code).filter { it.isDigit() }
        return when (latin.length) {
            6 -> "${latin.substring(0, 3)} ${latin.substring(3, 6)}"
            8 -> "${latin.substring(0, 4)} ${latin.substring(4, 8)}"
            else -> latin
        }
    }

    /**
     * Normalizes Arabic keyboard letters, diacritics, extra tatweels, and whitespace
     * to canonical Persian for reliable SMS parsing and search matching.
     */
    fun normalizePersian(raw: String): String {
        if (raw.isEmpty()) return raw
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\u064A', '\u0649', '\u06CC', '\u0620' -> sb.append('ی') // Yeh variants
                '\u0643', '\u06AA' -> sb.append('ک')                     // Kaf variants
                '\u0629', '\u06C0', '\u06BE' -> sb.append('ه')           // Teh marbuta / Heh goal
                '\u0623', '\u0625', '\u0622', '\u0671' -> sb.append('ا') // Alef variants
                '\u0624' -> sb.append('و')                               // Waw with hamza
                '\u0626' -> sb.append('ی')                               // Yeh with hamza
                '\u0640' -> Unit                                         // Tatweel / Kashida
                '\u064B', '\u064C', '\u064D', '\u064E',
                '\u064F', '\u0650', '\u0651', '\u0652',
                '\u0670' -> Unit                                         // Arabic diacritics
                '\u200E', '\u200F', '\u202A', '\u202B',
                '\u202C', '\u202D', '\u202E', '\uFEFF' -> Unit           // Bidi control marks
                else -> sb.append(ch)
            }
        }
        return sb.toString()
            .replace(SPACE_RUN_REGEX, " ")
            .trim()
    }

    /** Normalizes text for search comparisons (Persian letters + Latin digits + lowercase). */
    fun searchKey(raw: String): String =
        toLatinDigits(normalizePersian(raw)).replace(ZWNJ.toString(), " ").lowercase()
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()

    /** Ensures proper Persian half-space (ZWNJ) around common prefixes like می / نمی. */
    fun polishPersianText(input: String): String {
        return input
            .replace(MI_PREFIX_REGEX, "$1$ZWNJ")
            .replace(" ,", "،")
            .replace(",", "،")
            .trim()
    }

    /** Returns the first printable character of a name for avatar initials (never a placeholder). */
    fun initialOf(displayName: String): String {
        val trimmed = displayName.trim()
        return if (trimmed.isNotEmpty()) trimmed.substring(0, 1).uppercase() else ""
    }

    /**
     * Canonical form of an SMS sender address, used ONLY as a matching key
     * (the address as first seen is what gets stored and displayed).
     *
     * The same sender reaches the app in many spellings — `+989999987641`,
     * `00989999987641`, `09999987641`, `9999987641`, Persian digits, or
     * `Bank Mellat` / `bank-mellat` / `BANKMELLAT` — and every spelling must
     * hit the same approval/rejection record, otherwise a rejected sender
     * walks back in by changing format. Numeric senders collapse to their
     * national form (country/trunk prefix dropped); alphanumeric sender IDs
     * collapse to uppercase letters+digits with separators removed.
     */
    fun canonicalSenderAddress(raw: String): String {
        val alnum = toLatinDigits(normalizePersian(raw)).filter { it.isLetterOrDigit() }
        if (alnum.isEmpty()) return ""
        if (!alnum.all { it.isDigit() }) return alnum.uppercase()
        var digits = alnum
        digits = when {
            digits.startsWith("0098") -> digits.drop(4)
            digits.startsWith("098") && digits.length >= 9 -> digits.drop(3)
            // +98 bulk/mobile: 98200033 -> 200033, 98999987641 -> 9999987641.
            // Shorter strings starting 98 are left alone: a national bulk ID
            // like 983000 must not collapse onto the shared 3000.
            digits.startsWith("98") && digits.length >= 7 -> digits.drop(2)
            digits.startsWith("0") && digits.length == 11 && digits[1] == '9' -> digits.drop(1)
            else -> digits
        }
        return digits
    }

    /** Checks if a string looks like a valid Iranian mobile phone number (Persian or Latin digits). */
    fun isPersonalMobileNumber(sender: String): Boolean =
        Regex("^9\\d{9}$").matches(canonicalSenderAddress(sender))
}
