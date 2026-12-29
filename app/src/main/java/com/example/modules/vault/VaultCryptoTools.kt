package com.example.modules.vault

import android.net.Uri
import com.example.core.util.AppError
import com.example.core.util.AppResult
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class TotpAlgorithm(val hmacName: String) {
    SHA1("HmacSHA1"),
    SHA256("HmacSHA256"),
    SHA512("HmacSHA512");

    companion object {
        /**
         * Parses an algorithm name. Absent/blank means the otpauth default
         * (SHA1); a present-but-unknown value (e.g. MD5, SHA384) returns
         * null so callers REJECT it instead of silently generating SHA1
         * codes that will never match the issuer.
         */
        fun fromString(raw: String?): TotpAlgorithm? =
            when (raw?.trim()?.uppercase()?.replace("-", "")?.replace("_", "")) {
                null, "" -> SHA1
                "SHA1" -> SHA1
                "SHA256" -> SHA256
                "SHA512" -> SHA512
                else -> null
            }
    }
}

data class TotpConfig(
    val secretBase32: String,
    val issuer: String = "",
    val label: String = "",
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = 6,
    val periodSeconds: Int = 30
)

/**
 * RFC 6238 TOTP generator supporting SHA1 / SHA256 / SHA512 and 6 or 8 digits.
 * Never logs or leaks the secret key; rejects malformed inputs cleanly with Persian warnings.
 */
object TotpEngine {

    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /**
     * Minimum decoded secret size: 10 bytes (80 bits, a 16-char Base32
     * secret — the smallest issuers commonly provision). Shorter secrets
     * are brute-forceable and almost always a truncated paste.
     */
    const val MIN_SECRET_BYTES: Int = 10

    fun isSecretLongEnough(secretBase32: String): Boolean =
        (decodeBase32(secretBase32)?.size ?: 0) >= MIN_SECRET_BYTES

    fun decodeBase32(input: String): ByteArray? {
        val cleaned = input.uppercase().replace(Regex("[\\s\\-=]"), "")
        if (cleaned.isEmpty()) return null
        val out = ArrayList<Byte>()
        var buffer = 0
        var bitsLeft = 0
        for (c in cleaned) {
            val valIdx = BASE32_ALPHABET.indexOf(c)
            if (valIdx < 0) return null
            buffer = (buffer shl 5) or valIdx
            bitsLeft += 5
            if (bitsLeft >= 8) {
                out.add(((buffer shr (bitsLeft - 8)) and 0xFF).toByte())
                bitsLeft -= 8
            }
        }
        return if (out.isEmpty()) null else out.toByteArray()
    }

    /** Generates a live TOTP code (always Latin digits) for the given epoch seconds. */
    fun generateCode(
        config: TotpConfig,
        epochSeconds: Long = System.currentTimeMillis() / 1000L
    ): AppResult<String> {
        if (config.digits != 6 && config.digits != 8) {
            return AppResult.Err(AppError.Validation("تعداد ارقام کد یک‌بارمصرف باید ۶ یا ۸ باشد."))
        }
        if (config.periodSeconds <= 0) {
            return AppResult.Err(AppError.Validation("بازه زمانی کد یک‌بارمصرف نامعتبر است."))
        }
        val key = decodeBase32(config.secretBase32)
            ?: return AppResult.Err(AppError.Validation("کلید Base32 نامعتبر است."))
        if (key.size < MIN_SECRET_BYTES) {
            key.fill(0)
            return AppResult.Err(
                AppError.Validation("کلید مخفی TOTP بیش از حد کوتاه است (حداقل ۱۶ نویسه Base32).")
            )
        }
        return try {
            val counter = epochSeconds / config.periodSeconds.toLong()
            val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
            val mac = Mac.getInstance(config.algorithm.hmacName)
            mac.init(SecretKeySpec(key, config.algorithm.hmacName))
            val hash = mac.doFinal(counterBytes)
            val offset = hash.last().toInt() and 0x0F
            val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)
            val mod = if (config.digits == 8) 100_000_000 else 1_000_000
            val code = (binary % mod).toString().padStart(config.digits, '0')
            AppResult.Ok(code)
        } catch (e: Exception) {
            AppResult.Err(AppError.Validation("ساخت کد یک‌بارمصرف انجام نشد."))
        } finally {
            key.fill(0)
        }
    }

    fun secondsRemaining(periodSeconds: Int = 30, epochSeconds: Long = System.currentTimeMillis() / 1000L): Int {
        if (periodSeconds <= 0) return 0
        return periodSeconds - (epochSeconds % periodSeconds).toInt()
    }

    /** Parses an `otpauth://totp/...` URI safely without exposing secrets in errors. */
    fun parseOtpAuthUri(rawUri: String): AppResult<TotpConfig> {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("otpauth://totp/", ignoreCase = true)) {
            return AppResult.Err(AppError.Validation("لینک باید با otpauth://totp/ شروع شود."))
        }
        return try {
            val uri = Uri.parse(trimmed)
            val secret = uri.getQueryParameter("secret").orEmpty()
            if (decodeBase32(secret) == null) {
                return AppResult.Err(AppError.Validation("کلید مخفی داخل لینک نامعتبر است."))
            }
            if (!isSecretLongEnough(secret)) {
                return AppResult.Err(
                    AppError.Validation("کلید مخفی داخل لینک بیش از حد کوتاه است.")
                )
            }
            val rawLabel = uri.path?.removePrefix("/").orEmpty()
            val issuerParam = uri.getQueryParameter("issuer").orEmpty()
            val issuer = issuerParam.ifBlank { if (rawLabel.contains(":")) rawLabel.substringBefore(":") else "" }
            val label = if (rawLabel.contains(":")) rawLabel.substringAfter(":").trim() else rawLabel
            val algorithm = TotpAlgorithm.fromString(uri.getQueryParameter("algorithm"))
                ?: return AppResult.Err(
                    AppError.Validation("الگوریتم کد یک‌بارمصرف در لینک پشتیبانی نمی‌شود.")
                )
            val digits = uri.getQueryParameter("digits")?.toIntOrNull() ?: 6
            val period = uri.getQueryParameter("period")?.toIntOrNull() ?: 30
            if (digits != 6 && digits != 8) {
                return AppResult.Err(AppError.Validation("تعداد ارقام کد در لینک پشتیبانی نمی‌شود."))
            }
            if (period <= 0) {
                return AppResult.Err(AppError.Validation("بازه زمانی کد در لینک نامعتبر است."))
            }
            AppResult.Ok(
                TotpConfig(
                    secretBase32 = secret.uppercase(),
                    issuer = issuer.trim(),
                    label = label.trim(),
                    algorithm = algorithm,
                    digits = digits,
                    periodSeconds = period
                )
            )
        } catch (_: Exception) {
            AppResult.Err(AppError.Validation("قالب لینک TOTP معتبر نیست."))
        }
    }
}

/** CSPRNG password generator (8–32 chars) with Persian strength indicator. */
object PasswordGenerator {
    private val csprng = SecureRandom()
    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    private const val DIGITS = "0123456789"
    private const val SYMBOLS = "!@#$%^&*()-_=+[]{};:,.?"
    private const val AMBIGUOUS = "Il1O0|`'\"\\"

    data class PasswordStrength(val score: Int /* 0..4 */, val labelFa: String)

    fun generate(
        length: Int = 16,
        useUpper: Boolean = true,
        useLower: Boolean = true,
        useDigits: Boolean = true,
        useSymbols: Boolean = true,
        excludeAmbiguous: Boolean = true
    ): String {
        val safeLen = length.coerceIn(8, 32)
        fun cleaned(raw: String): String =
            if (excludeAmbiguous) raw.filterNot { it in AMBIGUOUS }.ifEmpty { raw } else raw
        // Every SELECTED class is guaranteed to appear at least once:
        // sampling the pooled alphabet alone could (and eventually did)
        // produce e.g. a 16-char password with no digit/symbol, which
        // sites requiring those classes then reject.
        val classes = buildList {
            if (useUpper) add(cleaned(UPPER))
            if (useLower) add(cleaned(LOWER))
            if (useDigits) add(cleaned(DIGITS))
            if (useSymbols) add(cleaned(SYMBOLS))
        }.ifEmpty { listOf(cleaned(LOWER), cleaned(DIGITS)) }
        val pool = classes.joinToString("")
        val chars = ArrayList<Char>(safeLen)
        // One guaranteed char per selected class (safeLen >= 8 > 4 classes).
        classes.forEach { cls -> chars.add(cls[csprng.nextInt(cls.length)]) }
        while (chars.size < safeLen) {
            chars.add(pool[csprng.nextInt(pool.length)])
        }
        // Fisher-Yates with the CSPRNG so guaranteed chars are not
        // predictably positioned at the front.
        for (i in chars.lastIndex downTo 1) {
            val j = csprng.nextInt(i + 1)
            val tmp = chars[i]; chars[i] = chars[j]; chars[j] = tmp
        }
        return chars.joinToString("")
    }

    fun evaluateStrength(password: String): PasswordStrength {
        if (password.isEmpty()) return PasswordStrength(0, "خالی")
        var classes = 0
        if (password.any { it.isLowerCase() }) classes++
        if (password.any { it.isUpperCase() }) classes++
        if (password.any { it.isDigit() }) classes++
        if (password.any { !it.isLetterOrDigit() }) classes++

        val score = when {
            password.length < 8 -> 1
            password.length >= 16 && classes >= 3 -> 4
            password.length >= 12 && classes >= 3 -> 4
            password.length >= 10 && classes >= 2 -> 3
            else -> 2
        }
        val label = when (score) {
            0 -> "خالی"
            1 -> "ضعیف"
            2 -> "متوسط"
            3 -> "قوی"
            else -> "بسیار قوی"
        }
        return PasswordStrength(score, label)
    }
}
