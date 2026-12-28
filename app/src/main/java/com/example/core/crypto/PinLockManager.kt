package com.example.core.crypto

import android.content.Context
import android.os.SystemClock
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import org.json.JSONObject
import javax.crypto.Cipher

/** Unlocked pair of 32-byte keys required to open SQLCipher DB and decrypt account records. */
data class UnlockedKeyMaterial(
    val accountDek: ByteArray,
    val databaseKey: ByteArray
) {
    fun zeroize() {
        accountDek.fill(0)
        databaseKey.fill(0)
    }
}

/**
 * Manages the device app-lock PIN (4 or 6 digits), monotonic clock-change-resistant
 * exponential backoff, auto-lock idle timeout, and cryptographic wrapping of BOTH:
 * - the 32-byte SQLCipher database master key (`databaseKey`), and
 * - the 32-byte per-account Data Encryption Key (`accountDek`).
 *
 * Security invariants:
 * - Both keys are wrapped with a PBKDF2-HMAC-SHA256 KEK derived directly from the user's PIN.
 *   Without the PIN (or biometric Strong CryptoObject), the database passphrase cannot be recovered.
 * - BiometricPrompt `CryptoObject` wraps the same JSON key bundle under a Strong hardware-backed
 *   Android Keystore key invalidated on new biometric enrollment.
 * - Strictly NEVER stores the plaintext PIN, plaintext DEK, or plaintext DB key anywhere.
 */
class PinLockManager(
    context: Context,
    private val keystore: KeystoreProvider,
    private val pinKdfIterations: Int = DEFAULT_PIN_KDF_ITERATIONS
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

    /** Returns true if cryptographic PIN-wrapped key material exists for [accountId]. */
    fun hasPinWrappedKeys(accountId: String): Boolean =
        prefs.getString(KEY_BUNDLE_CT + accountId, null) != null &&
            prefs.getString(KEY_BUNDLE_SALT + accountId, null) != null

    /** Generates a fresh 32-byte random key for encrypting the SQLCipher database file. */
    fun generateDatabaseKey(): ByteArray = CryptoEngine.generateDek()

    /** Sets or updates the PIN (4 or 6 digits) verification hash with PBKDF2 + random salt. */
    fun setPin(pin: String): AppResult<Unit> {
        val normalized = PersianFormat.toLatinDigits(pin)
        if (!Regex("^(\\d{4}|\\d{6})$").matches(normalized)) {
            return AppResult.Err(AppError.Validation("پین باید دقیقاً ۴ یا ۶ رقم باشد."))
        }
        val salt = CryptoEngine.generateRandomBytes(16)
        val hash = CryptoEngine.hashSecret(normalized, salt, pinKdfIterations)
        prefs.edit()
            .putString(KEY_PIN_SALT, CryptoEngine.b64Encode(salt))
            .putString(KEY_PIN_HASH, hash)
            .putInt(KEY_PIN_ITER, pinKdfIterations)
            .putInt(KEY_PIN_LENGTH, normalized.length)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_REMAINING_MS, 0L)
            .putLong(KEY_LOCKOUT_LAST_ELAPSED, 0L)
            .apply()
        return AppResult.Ok(Unit)
    }

    /**
     * Cryptographically wraps both [accountDek] and [databaseKey] using a PBKDF2-derived key
     * from [pin]. After this call, neither key can be recovered without the PIN (or biometric).
     */
    fun storePinWrappedKeys(
        accountId: String,
        pin: String,
        accountDek: ByteArray,
        databaseKey: ByteArray
    ): AppResult<Unit> {
        val normalized = PersianFormat.toLatinDigits(pin)
        if (!Regex("^(\\d{4}|\\d{6})$").matches(normalized)) {
            return AppResult.Err(AppError.Validation("پین باید دقیقاً ۴ یا ۶ رقم باشد."))
        }
        val bundleBytes = encodeBundle(accountDek, databaseKey)
        val wrapped = CryptoEngine.wrapDekWithSecret(bundleBytes, normalized, pinKdfIterations)
        bundleBytes.fill(0)
        prefs.edit()
            .putString(KEY_BUNDLE_CT + accountId, wrapped.wrappedBase64)
            .putString(KEY_BUNDLE_IV + accountId, wrapped.ivBase64)
            .putString(KEY_BUNDLE_SALT + accountId, wrapped.saltBase64)
            .putInt(KEY_BUNDLE_ITER + accountId, wrapped.iterations)
            // Remove any legacy bare-device-key wrapped DEK so unlock always requires PIN/biometric
            .remove(KEY_DEK_CT + accountId)
            .remove(KEY_DEK_IV + accountId)
            .apply()
        return AppResult.Ok(Unit)
    }

    /**
     * Verifies [pin] (enforcing monotonic lockout backoff) AND cryptographically unwraps
     * the account DEK and SQLCipher database master key using the PIN.
     */
    fun unlockKeysWithPin(accountId: String, pin: String): AppResult<UnlockedKeyMaterial> {
        val verifyRes = verifyPin(pin)
        when (verifyRes) {
            is AppResult.Err -> return verifyRes
            is AppResult.Ok -> if (!verifyRes.value) return AppResult.Err(AppError.WrongCredentials)
        }
        val normalized = PersianFormat.toLatinDigits(pin)
        val ct = prefs.getString(KEY_BUNDLE_CT + accountId, null)
        val iv = prefs.getString(KEY_BUNDLE_IV + accountId, null)
        val salt = prefs.getString(KEY_BUNDLE_SALT + accountId, null)
        val iter = prefs.getInt(KEY_BUNDLE_ITER + accountId, pinKdfIterations)
        if (ct == null || iv == null || salt == null) {
            return AppResult.Err(AppError.EncryptionFailed)
        }
        val unwrapped = CryptoEngine.unwrapDekWithSecret(WrappedKey(ct, iv, salt, iter), normalized)
        return when (unwrapped) {
            is AppResult.Ok -> {
                val decoded = decodeBundle(unwrapped.value)
                unwrapped.value.fill(0)
                if (decoded != null) AppResult.Ok(decoded) else AppResult.Err(AppError.EncryptionFailed)
            }
            is AppResult.Err -> AppResult.Err(AppError.EncryptionFailed)
        }
    }

    /** Re-wraps both keys when the user changes their PIN (without touching the database file). */
    fun rotatePinWrapping(accountId: String, oldPin: String, newPin: String): AppResult<Unit> {
        val current = unlockKeysWithPin(accountId, oldPin)
        val keys = current.getOrNull() ?: return AppResult.Err(current.errorOrNull() ?: AppError.EncryptionFailed)
        return try {
            val pinRes = setPin(newPin)
            if (pinRes is AppResult.Err) return pinRes
            storePinWrappedKeys(accountId, newPin, keys.accountDek, keys.databaseKey)
        } finally {
            keys.zeroize()
        }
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
        val iter = prefs.getInt(KEY_PIN_ITER, pinKdfIterations)
        val normalized = PersianFormat.toLatinDigits(pin)
        val salt = CryptoEngine.b64Decode(saltB64)
        val computed = CryptoEngine.hashSecret(normalized, salt, iter)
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

    /** Clears all wrapped keys for [accountId] from this device on sign-out. */
    fun clearAccountKeys(accountId: String) {
        prefs.edit()
            .remove(KEY_DEK_CT + accountId)
            .remove(KEY_DEK_IV + accountId)
            .remove(KEY_BUNDLE_CT + accountId)
            .remove(KEY_BUNDLE_IV + accountId)
            .remove(KEY_BUNDLE_SALT + accountId)
            .remove(KEY_BUNDLE_ITER + accountId)
            .remove(KEY_BIO_DEK_CT + accountId)
            .remove(KEY_BIO_DEK_IV + accountId)
            .apply()
    }

    /** Prepares an encrypting Cipher for BiometricPrompt.CryptoObject enrollment. */
    fun prepareBiometricEnrollCipher(): Cipher? = keystore.createBiometricEncryptCipher()

    /** Finishes enrolling biometric unlock for BOTH account DEK and SQLCipher DB key. */
    fun finishBiometricEnrollment(
        accountId: String,
        accountDek: ByteArray,
        databaseKey: ByteArray,
        authenticatedCipher: Cipher
    ) {
        val bundleBytes = encodeBundle(accountDek, databaseKey)
        val ct = authenticatedCipher.doFinal(bundleBytes)
        bundleBytes.fill(0)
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

    /** Decrypts both account DEK and SQLCipher DB key using the authenticated BiometricPrompt Cipher. */
    fun finishBiometricUnlock(accountId: String, authenticatedCipher: Cipher): AppResult<UnlockedKeyMaterial> = try {
        val ctB64 = prefs.getString(KEY_BIO_DEK_CT + accountId, null)
            ?: return AppResult.Err(AppError.EncryptionFailed)
        val raw = authenticatedCipher.doFinal(CryptoEngine.b64Decode(ctB64))
        val decoded = decodeBundle(raw)
        raw.fill(0)
        if (decoded != null) AppResult.Ok(decoded) else AppResult.Err(AppError.EncryptionFailed)
    } catch (e: Exception) {
        AppResult.Err(AppError.EncryptionFailed)
    }

    private fun encodeBundle(accountDek: ByteArray, databaseKey: ByteArray): ByteArray =
        JSONObject()
            .put("dek", CryptoEngine.b64Encode(accountDek))
            .put("dbk", CryptoEngine.b64Encode(databaseKey))
            .toString()
            .toByteArray(Charsets.UTF_8)

    private fun decodeBundle(bytes: ByteArray): UnlockedKeyMaterial? = runCatching {
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        val dek = CryptoEngine.b64Decode(obj.getString("dek"))
        val dbk = CryptoEngine.b64Decode(obj.getString("dbk"))
        if (dek.size == 32 && dbk.size == 32) UnlockedKeyMaterial(dek, dbk) else null
    }.getOrNull()

    companion object {
        const val DEFAULT_PIN_KDF_ITERATIONS = 60_000
        private const val PREFS_NAME = "locket_lock_prefs"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_ITER = "pin_iter"
        private const val KEY_PIN_LENGTH = "pin_len"
        private const val KEY_AUTO_LOCK_MIN = "auto_lock_min"
        private const val KEY_BIOMETRIC_ENABLED = "bio_enabled"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_REMAINING_MS = "lockout_rem_ms"
        private const val KEY_LOCKOUT_LAST_ELAPSED = "lockout_last_elapsed"
        private const val KEY_BG_ELAPSED = "bg_elapsed"
        private const val KEY_DEK_CT = "dek_ct_"
        private const val KEY_DEK_IV = "dek_iv_"
        private const val KEY_BUNDLE_CT = "bundle_ct_"
        private const val KEY_BUNDLE_IV = "bundle_iv_"
        private const val KEY_BUNDLE_SALT = "bundle_salt_"
        private const val KEY_BUNDLE_ITER = "bundle_iter_"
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
