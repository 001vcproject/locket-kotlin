package com.example.core.crypto

import android.content.Context
import android.os.SystemClock
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import javax.crypto.Cipher

/**
 * Manages the device app-lock PIN (4 or 6 digits), monotonic clock-change-resistant
 * exponential backoff, auto-lock idle timeout, and genuine BiometricPrompt-wrapped DEK unlock.
 *
 * Strictly NEVER stores the plaintext PIN anywhere.
 */
class PinLockManager(
    context: Context,
    private val keystore: KeystoreProvider
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val hasPin: Boolean
        get() = prefs.getString(KEY_PIN_HASH, null) != null

    val pinLength: Int
        get() = prefs.getInt(KEY_PIN_LENGTH, 4)

    var autoLockMinutes: Int
        get() = prefs.getInt(KEY_AUTO_LOCK_MIN, 1)
        set(value) { prefs.edit().putInt(KEY_AUTO_LOCK_MIN, value).apply() }

    var fingerprintEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false)
        set(value) { prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, value).apply() }

    val failedAttempts: Int
        get() = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)

    /** Sets or updates the PIN (4 or 6 digits) with PBKDF2 + random salt. */
    fun setPin(pin: String): AppResult<Unit> {
        val normalized = PersianFormat.toLatinDigits(pin)
        if (!Regex("^(\\d{4}|\\d{6})$").matches(normalized)) {
            return AppResult.Err(AppError.Validation("پین باید دقیقاً ۴ یا ۶ رقم باشد."))
        }
        val salt = CryptoEngine.generateRandomBytes(16)
        val hash = CryptoEngine.hashSecret(normalized, salt)
        prefs.edit()
            .putString(KEY_PIN_SALT, CryptoEngine.b64Encode(salt))
            .putString(KEY_PIN_HASH, hash)
            .putInt(KEY_PIN_LENGTH, normalized.length)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_REMAINING_MS, 0L)
            .putLong(KEY_LOCKOUT_LAST_ELAPSED, 0L)
            .apply()
        return AppResult.Ok(Unit)
    }

    /**
     * Returns remaining lockout milliseconds in a way that CANNOT be bypassed
     * by rolling the phone wall clock backward or restarting the app.
     */
    fun remainingLockoutMs(): Long {
        val storedRemaining = prefs.getLong(KEY_LOCKOUT_REMAINING_MS, 0L)
        if (storedRemaining <= 0L) return 0L
        val lastElapsed = prefs.getLong(KEY_LOCKOUT_LAST_ELAPSED, 0L)
        val nowElapsed = SystemClock.elapsedRealtime()
        return if (nowElapsed >= lastElapsed && lastElapsed > 0L) {
            val passed = nowElapsed - lastElapsed
            val left = (storedRemaining - passed).coerceAtLeast(0L)
            prefs.edit()
                .putLong(KEY_LOCKOUT_REMAINING_MS, left)
                .putLong(KEY_LOCKOUT_LAST_ELAPSED, nowElapsed)
                .apply()
            left
        } else {
            // Device rebooted: elapsedRealtime reset, so preserve full remaining penalty!
            prefs.edit().putLong(KEY_LOCKOUT_LAST_ELAPSED, nowElapsed).apply()
            storedRemaining
        }
    }

    /** Verifies a PIN attempt and updates exponential delay on failure. */
    fun verifyPin(pin: String): AppResult<Boolean> {
        val waitMs = remainingLockoutMs()
        if (waitMs > 0L) {
            val secs = ((waitMs + 999L) / 1000L).toInt()
            return AppResult.Err(
                AppError.Validation("لطفاً ${PersianFormat.formatInt(secs)} ثانیه صبر کنید و دوباره امتحان کنید.")
            )
        }
        val saltB64 = prefs.getString(KEY_PIN_SALT, null) ?: return AppResult.Ok(false)
        val storedHash = prefs.getString(KEY_PIN_HASH, null) ?: return AppResult.Ok(false)
        val normalized = PersianFormat.toLatinDigits(pin)
        val salt = CryptoEngine.b64Decode(saltB64)
        val computed = CryptoEngine.hashSecret(normalized, salt)
        return if (CryptoEngine.constantTimeEquals(storedHash, computed)) {
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_REMAINING_MS, 0L)
                .putLong(KEY_LOCKOUT_LAST_ELAPSED, 0L)
                .apply()
            AppResult.Ok(true)
        } else {
            val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
            val penaltyMs = computeLockoutPenaltyMs(attempts)
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, attempts)
                .putLong(KEY_LOCKOUT_REMAINING_MS, penaltyMs)
                .putLong(KEY_LOCKOUT_LAST_ELAPSED, SystemClock.elapsedRealtime())
                .apply()
            AppResult.Ok(false)
        }
    }

    /** Records when the app entered background (monotonic clock). */
    fun markBackgrounded() {
        prefs.edit().putLong(KEY_BG_ELAPSED, SystemClock.elapsedRealtime()).apply()
    }

    /** Returns true if auto-lock timeout has elapsed since the app went to background. */
    fun shouldAutoLockOnForeground(): Boolean {
        if (!hasPin) return false
        val timeoutMin = autoLockMinutes
        if (timeoutMin <= 0) return true // immediate lock
        val bg = prefs.getLong(KEY_BG_ELAPSED, 0L)
        if (bg == 0L) return true
        val now = SystemClock.elapsedRealtime()
        if (now < bg) return true // reboot happened
        return (now - bg) >= timeoutMin * 60_000L
    }

    /** Stores the active account DEK encrypted under the Android Keystore device key (for PIN entry). */
    fun storeDeviceWrappedDek(accountId: String, dek: ByteArray) {
        val payload = keystore.encryptWithDeviceKey(dek)
        prefs.edit()
            .putString(KEY_DEK_CT + accountId, payload.ciphertextBase64)
            .putString(KEY_DEK_IV + accountId, payload.ivBase64)
            .apply()
    }

    /** Unwraps the active account DEK after PIN verification. */
    fun loadDeviceWrappedDek(accountId: String): AppResult<ByteArray> {
        val ct = prefs.getString(KEY_DEK_CT + accountId, null)
            ?: return AppResult.Err(AppError.EncryptionFailed)
        val iv = prefs.getString(KEY_DEK_IV + accountId, null)
            ?: return AppResult.Err(AppError.EncryptionFailed)
        return keystore.decryptWithDeviceKey(CipherPayload(ct, iv))
    }

    /** Clears the account DEK from this device on normal sign-out. */
    fun clearAccountDek(accountId: String) {
        prefs.edit()
            .remove(KEY_DEK_CT + accountId)
            .remove(KEY_DEK_IV + accountId)
            .remove(KEY_BIO_DEK_CT + accountId)
            .remove(KEY_BIO_DEK_IV + accountId)
            .apply()
    }

    /** Prepares an encrypting Cipher for BiometricPrompt.CryptoObject enrollment. */
    fun prepareBiometricEnrollCipher(): Cipher? = keystore.createBiometricEncryptCipher()

    /** Finishes enrolling biometric DEK unlock using the authenticated BiometricPrompt Cipher. */
    fun finishBiometricEnrollment(accountId: String, dek: ByteArray, authenticatedCipher: Cipher) {
        val ct = authenticatedCipher.doFinal(dek)
        prefs.edit()
            .putString(KEY_BIO_DEK_CT + accountId, CryptoEngine.b64Encode(ct))
            .putString(KEY_BIO_DEK_IV + accountId, CryptoEngine.b64Encode(authenticatedCipher.iv))
            .putBoolean(KEY_BIOMETRIC_ENABLED, true)
            .apply()
    }

    /** Prepares a decrypting Cipher for genuine BiometricPrompt.CryptoObject unlock. */
    fun prepareBiometricUnlockCipher(accountId: String): Cipher? {
        val iv = prefs.getString(KEY_BIO_DEK_IV + accountId, null) ?: return null
        return keystore.createBiometricDecryptCipher(iv)
    }

    /** Decrypts the stored DEK using the authenticated BiometricPrompt Cipher. */
    fun finishBiometricUnlock(accountId: String, authenticatedCipher: Cipher): AppResult<ByteArray> = try {
        val ctB64 = prefs.getString(KEY_BIO_DEK_CT + accountId, null)
            ?: return AppResult.Err(AppError.EncryptionFailed)
        AppResult.Ok(authenticatedCipher.doFinal(CryptoEngine.b64Decode(ctB64)))
    } catch (e: Exception) {
        AppResult.Err(AppError.EncryptionFailed)
    }

    companion object {
        private const val PREFS_NAME = "locket_lock_prefs"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_LENGTH = "pin_len"
        private const val KEY_AUTO_LOCK_MIN = "auto_lock_min"
        private const val KEY_BIOMETRIC_ENABLED = "bio_enabled"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_REMAINING_MS = "lockout_rem_ms"
        private const val KEY_LOCKOUT_LAST_ELAPSED = "lockout_last_elapsed"
        private const val KEY_BG_ELAPSED = "bg_elapsed"
        private const val KEY_DEK_CT = "dek_ct_"
        private const val KEY_DEK_IV = "dek_iv_"
        private const val KEY_BIO_DEK_CT = "bio_dek_ct_"
        private const val KEY_BIO_DEK_IV = "bio_dek_iv_"

        fun computeLockoutPenaltyMs(attempts: Int): Long = when {
            attempts < 3 -> 0L
            attempts == 3 -> 15_000L
            attempts == 4 -> 30_000L
            attempts == 5 -> 60_000L
            attempts == 6 -> 180_000L
            else -> 600_000L
        }
    }
}
