package com.example.core.util

/**
 * Typed error hierarchy with honest, simple Persian user-facing messages.
 * NEVER include passwords, PINs, OTPs, keys, or raw secrets in [detail] or [userMessageFa].
 */
sealed class AppError(val userMessageFa: String, val retryable: Boolean = false) {
    data object WrongCredentials :
        AppError("ایمیل یا رمز عبور اشتباه است.", retryable = false)

    data object AccountNotFound :
        AppError("حسابی با این ایمیل پیدا نشد.", retryable = false)

    data object EmailAlreadyExists :
        AppError("این ایمیل قبلاً ثبت شده است.", retryable = false)

    data object InviteRequired :
        AppError("ثبت‌نام کاربران بعدی فقط با کد دعوت معتبر مدیر اصلی امکان‌پذیر است.", retryable = false)

    data object InviteInvalidOrExpired :
        AppError("کد دعوت نامعتبر است، قبلاً استفاده شده یا منقضی شده است.", retryable = false)

    data object AdminOnly :
        AppError("این عملیات فقط برای مدیر اصلی مجاز است.", retryable = false)

    data object RateLimited :
        AppError("تعداد تلاش‌ها زیاد بوده است. لطفاً کمی بعد دوباره امتحان کنید.", retryable = true)

    data object ServerUnavailable :
        AppError("سرور همگام‌سازی فعلاً در دسترس نیست. داده‌های شما در گوشی امن است.", retryable = true)

    data object NetworkOffline :
        AppError("اتصال اینترنت برقرار نیست. اپلیکیشن در حالت آفلاین کار می‌کند.", retryable = true)

    data object Unauthorized :
        AppError("دسترسی مجاز نیست. لطفاً دوباره وارد حساب خود شوید.", retryable = false)

    data object DeviceRevoked :
        AppError("دسترسی این دستگاه توسط شما لغو شده است. برای ادامه دوباره وارد شوید.", retryable = false)

    data object ServerNotConfigured :
        AppError("همگام‌سازی ابری هنوز متصل نشده است. لاکت در حالت محلی کار می‌کند.", retryable = false)

    data object WrongRecoveryKey :
        AppError("کلید بازیابی واردشده نادرست است.", retryable = false)

    data object WrongCurrentPassword :
        AppError("رمز عبور فعلی اشتباه است.", retryable = false)

    /** H-08: biometric enrollment changed; the wrapped blob is gone and the user must re-enroll. */
    data object BiometricInvalidated :
        AppError("اثر انگشت دستگاه تغییر کرده است؛ قفل اثر انگشت غیرفعال شد. با پین وارد شوید و دوباره آن را فعال کنید.", retryable = false)

    data object EncryptionFailed :
        AppError("خطا در رمزنگاری یا رمزگشایی داده‌ها رخ داد.", retryable = false)

    data class CorruptRecord(val recordType: String) :
        AppError("یک رکورد خراب در بخش «$recordType» قرنطینه شد و جلوی همگام‌سازی بقیه را نمی‌گیرد.", retryable = false)

    data class Validation(val messageFa: String) :
        AppError(messageFa, retryable = false)

    data class Storage(val messageFa: String = "خطا در خواندن یا نوشتن اطلاعات محلی رخ داد.") :
        AppError(messageFa, retryable = true)

    data class BackupError(val messageFa: String) :
        AppError(messageFa, retryable = false)
}

sealed interface AppResult<out T> {
    data class Ok<T>(val value: T) : AppResult<T>
    data class Err(val error: AppError) : AppResult<Nothing>

    val isOk: Boolean get() = this is Ok
    fun getOrNull(): T? = (this as? Ok)?.value
    fun errorOrNull(): AppError? = (this as? Err)?.error

    fun <R> map(transform: (T) -> R): AppResult<R> = when (this) {
        is Ok -> Ok(transform(value))
        is Err -> this
    }
}

/**
 * Structured logger that strictly redacts any potentially sensitive key/value patterns
 * so secrets, passwords, OTPs, PINs, or full card numbers never appear in logs.
 */
object SafeLogger {
    private val REDACT_REGEX = Regex(
        "(?i)(password|passwd|secret|token|otp|pin|recovery|key|ciphertext|sms|card)\\s*[:=]\\s*\\S+"
    )
    private val LONG_DIGIT_REGEX = Regex("\\b\\d{12,19}\\b")

    private fun sanitize(message: String): String =
        message
            .replace(REDACT_REGEX) { "${it.groupValues[1]}=[REDACTED]" }
            .replace(LONG_DIGIT_REGEX, "[REDACTED_NUMBER]")

    fun i(tag: String, message: String) {
        // Safe structured log sink — never logs secrets
        runCatching { android.util.Log.i("Locket/$tag", sanitize(message)) }
    }

    fun w(tag: String, message: String) {
        runCatching { android.util.Log.w("Locket/$tag", sanitize(message)) }
    }

    fun e(tag: String, message: String, errorType: String? = null) {
        val suffix = errorType?.let { " ($it)" }.orEmpty()
        runCatching { android.util.Log.e("Locket/$tag", sanitize(message) + suffix) }
    }
}
