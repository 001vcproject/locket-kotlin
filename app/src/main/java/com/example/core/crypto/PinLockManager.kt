package com.example.core.crypto

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyPermanentlyInvalidatedException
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
    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** L-04: Settings.Global.BOOT_COUNT (API 24+) identifies the current boot. */
    private fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    val hasPin: Boolean
        get() = prefs.getString(KEY_PIN_HASH, null) != null ||
            prefs.all.keys.any { it.startsWith(KEY_BUNDLE_KS_CT) || it.startsWith(KEY_BUNDLE_CT) }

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
        (prefs.getString(KEY_BUNDLE_KS_CT + accountId, null) != null &&
            prefs.getString(KEY_BUNDLE_KS_IV + accountId, null) != null) ||
            (prefs.getString(KEY_BUNDLE_CT + accountId, null) != null &&
                prefs.getString(KEY_BUNDLE_SALT + accountId, null) != null)

    /** Generates a fresh 32-byte random key for encrypting the SQLCipher database file. */
    fun generateDatabaseKey(): ByteArray = CryptoEngine.generateDek()

    /** Stores [databaseKey] encrypted by [accountDek] so re-signing into this account opens the same DB. */
    fun storeDekWrappedDatabaseKey(accountId: String, accountDek: ByteArray, databaseKey: ByteArray) {
        val payload = CryptoEngine.encryptAesGcm(databaseKey, accountDek)
        prefs.edit()
            .putString(KEY_DEK_DBK_CT + accountId, payload.ciphertextBase64)
            .putString(KEY_DEK_DBK_IV + accountId, payload.ivBase64)
            .commit()
    }

    /** Returns true if a DEK-wrapped database key exists for [accountId]. */
    fun hasDekWrappedDatabaseKey(accountId: String): Boolean =
        prefs.getString(KEY_DEK_DBK_CT + accountId, null) != null &&
            prefs.getString(KEY_DEK_DBK_IV + accountId, null) != null

    /** Unwraps the persisted database key for [accountId] using the authenticated [accountDek]. */
    fun unwrapDatabaseKeyWithDek(accountId: String, accountDek: ByteArray): ByteArray? {
        val ct = prefs.getString(KEY_DEK_DBK_CT + accountId, null) ?: return null
        val iv = prefs.getString(KEY_DEK_DBK_IV + accountId, null) ?: return null
        val res = CryptoEngine.decryptAesGcm(CipherPayload(ct, iv), accountDek)
        return res.getOrNull()?.takeIf { it.size == 32 }
    }

    /** Deletes the DEK-wrapped database key (use ONLY when permanently wiping an account's local DB). */
    fun deleteDekWrappedDatabaseKey(accountId: String) {
        prefs.edit()
            .remove(KEY_DEK_DBK_CT + accountId)
            .remove(KEY_DEK_DBK_IV + accountId)
            .commit()
    }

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
            .remove(KEY_LOCKOUT_BOOT_COUNT)
            .commit()
        return AppResult.Ok(Unit)
    }

    /**
     * Cryptographically wraps both [accountDek] and [databaseKey] using a PBKDF2-derived key
     * from [pin], then applies an outer Android Keystore (StrongBox/TEE) AES-256-GCM layer (T06).
     * Removes any separate offline-crackable KEY_PIN_HASH so verification relies strictly on GCM tag.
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

        val innerJson = JSONObject()
            .put("ct", wrapped.wrappedBase64)
            .put("iv", wrapped.ivBase64)
            .put("salt", wrapped.saltBase64)
            .put("iter", wrapped.iterations)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val outer = keystore.encryptWithDeviceKey(innerJson)
        innerJson.fill(0)

        prefs.edit()
            .putString(KEY_BUNDLE_KS_CT + accountId, outer.ciphertextBase64)
            .putString(KEY_BUNDLE_KS_IV + accountId, outer.ivBase64)
            .putInt(KEY_PIN_LENGTH, normalized.length)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_REMAINING_MS, 0L)
            .putLong(KEY_LOCKOUT_LAST_ELAPSED, 0L)
            .remove(KEY_LOCKOUT_BOOT_COUNT)
            // T06: Remove raw inner fields & separate offline-guessable PIN hash
            .remove(KEY_BUNDLE_CT + accountId)
            .remove(KEY_BUNDLE_IV + accountId)
            .remove(KEY_BUNDLE_SALT + accountId)
            .remove(KEY_BUNDLE_ITER + accountId)
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_ITER)
            .remove(KEY_DEK_CT + accountId)
            .remove(KEY_DEK_IV + accountId)
            .commit()
        return AppResult.Ok(Unit)
    }

    /**
     * Unwraps the outer Keystore envelope (or migrates legacy inner-only bundles) and verifies [pin]
     * strictly via the AES-256-GCM authentication tag while enforcing monotonic lockout backoff (T06).
     */
    fun unlockKeysWithPin(accountId: String, pin: String): AppResult<UnlockedKeyMaterial> {
        val waitMs = remainingLockoutMs()
        if (waitMs > 0L) {
            val secs = ((waitMs + 999L) / 1000L).toInt()
            return AppResult.Err(
                AppError.Validation("لطفاً ${PersianFormat.formatInt(secs)} ثانیه صبر کنید و دوباره امتحان کنید.")
            )
        }
        val normalized = PersianFormat.toLatinDigits(pin)
        val innerWrapped: WrappedKey = readWrappedBundle(accountId)
            ?: return AppResult.Err(AppError.EncryptionFailed)
        val unwrapped = CryptoEngine.unwrapDekWithSecret(innerWrapped, normalized, logFailure = false)
        return when (unwrapped) {
            is AppResult.Ok -> {
                val decoded = decodeBundle(unwrapped.value)
                unwrapped.value.fill(0)
                if (decoded != null) {
                    resetLockout()
                    // Seamlessly upgrade legacy un-outer-wrapped bundles to Keystore outer wrap
                    if (prefs.getString(KEY_BUNDLE_KS_CT + accountId, null) == null) {
                        storePinWrappedKeys(accountId, normalized, decoded.accountDek, decoded.databaseKey)
                    }
                    AppResult.Ok(decoded)
                } else {
                    recordFailedAttempt()
                    AppResult.Err(AppError.WrongCredentials)
                }
            }
            is AppResult.Err -> {
                recordFailedAttempt()
                AppResult.Err(AppError.WrongCredentials)
            }
        }
    }

    private fun readWrappedBundle(accountId: String): WrappedKey? {
        val ksCt = prefs.getString(KEY_BUNDLE_KS_CT + accountId, null)
        val ksIv = prefs.getString(KEY_BUNDLE_KS_IV + accountId, null)
        if (ksCt != null && ksIv != null) {
            val innerBytes = keystore.decryptWithDeviceKey(CipherPayload(ksCt, ksIv)).getOrNull() ?: return null
            val obj = runCatching { JSONObject(String(innerBytes, Charsets.UTF_8)) }.getOrNull()
            innerBytes.fill(0)
            obj ?: return null
            return WrappedKey(
                wrappedBase64 = obj.optString("ct"),
                ivBase64 = obj.optString("iv"),
                saltBase64 = obj.optString("salt"),
                iterations = obj.optInt("iter", pinKdfIterations)
            )
        }
        val ct = prefs.getString(KEY_BUNDLE_CT + accountId, null) ?: return null
        val iv = prefs.getString(KEY_BUNDLE_IV + accountId, null) ?: return null
        val salt = prefs.getString(KEY_BUNDLE_SALT + accountId, null) ?: return null
        val iter = prefs.getInt(KEY_BUNDLE_ITER + accountId, pinKdfIterations)
        return WrappedKey(ct, iv, salt, iter)
    }

    /** Verifies PIN strictly via GCM tag on wrapped bundles (falls back to legacy hash if called before bundle exists). */
    fun verifyPinForAccount(accountId: String, pin: String): AppResult<Boolean> =
        if (hasPinWrappedKeys(accountId)) {
            when (val res = unlockKeysWithPin(accountId, pin)) {
                is AppResult.Ok -> { res.value.zeroize(); AppResult.Ok(true) }
                is AppResult.Err -> {
                    if (res.error is AppError.WrongCredentials) AppResult.Ok(false) else res
                }
            }
        } else {
            verifyPin(pin)
        }

    private fun resetLockout() {
        // L-04: commit() — lockout counters must survive an immediate kill.
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_REMAINING_MS, 0L)
            .putLong(KEY_LOCKOUT_LAST_ELAPSED, 0L)
            .remove(KEY_LOCKOUT_BOOT_COUNT)
            .commit()
    }

    private fun recordFailedAttempt() {
        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val penaltyMs = computeLockoutPenaltyMs(attempts)
        // L-04: commit() + boot count, so killing the process or rebooting
        // can never erase the failed-attempt counter or its penalty.
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, attempts)
            .putLong(KEY_LOCKOUT_REMAINING_MS, penaltyMs)
            .putLong(KEY_LOCKOUT_LAST_ELAPSED, SystemClock.elapsedRealtime())
            .putInt(KEY_LOCKOUT_BOOT_COUNT, currentBootCount())
            .commit()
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
        val storedBoot = prefs.getInt(KEY_LOCKOUT_BOOT_COUNT, -1)
        val boot = currentBootCount()
        val left = lockoutRemainingAfter(
            storedRemainingMs = storedRemaining,
            lastElapsedMs = lastElapsed,
            nowElapsedMs = nowElapsed,
            storedBootCount = storedBoot,
            currentBootCount = boot
        )
        val rebooted = storedBoot >= 0 && boot >= 0 && storedBoot != boot
        if (rebooted || left <= 0L) {
            // L-04: commit() the reboot re-anchor / expiry so a kill right
            // after reboot cannot rewind the penalty checkpoint.
            prefs.edit()
                .putLong(KEY_LOCKOUT_REMAINING_MS, left)
                .putLong(KEY_LOCKOUT_LAST_ELAPSED, nowElapsed)
                .putInt(KEY_LOCKOUT_BOOT_COUNT, boot)
                .commit()
        } else {
            // Per-second countdown checkpoint: apply() is safe here because
            // losing it can only lengthen (never shorten) the lockout.
            prefs.edit()
                .putLong(KEY_LOCKOUT_REMAINING_MS, left)
                .putLong(KEY_LOCKOUT_LAST_ELAPSED, nowElapsed)
                .putInt(KEY_LOCKOUT_BOOT_COUNT, boot)
                .apply()
        }
        return left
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
                .remove(KEY_LOCKOUT_BOOT_COUNT)
                .commit()
            AppResult.Ok(true)
        } else {
            val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
            val penaltyMs = computeLockoutPenaltyMs(attempts)
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, attempts)
                .putLong(KEY_LOCKOUT_REMAINING_MS, penaltyMs)
                .putLong(KEY_LOCKOUT_LAST_ELAPSED, SystemClock.elapsedRealtime())
                .putInt(KEY_LOCKOUT_BOOT_COUNT, currentBootCount())
                .commit()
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

    /** Clears PIN/biometric wrapped keys for [accountId] on sign-out (preserves DEK-wrapped DB key and recovery bundle for re-login/recovery). */
    fun clearAccountKeys(accountId: String) {
        prefs.edit()
            .remove(KEY_DEK_CT + accountId)
            .remove(KEY_DEK_IV + accountId)
            .remove(KEY_BUNDLE_CT + accountId)
            .remove(KEY_BUNDLE_IV + accountId)
            .remove(KEY_BUNDLE_SALT + accountId)
            .remove(KEY_BUNDLE_ITER + accountId)
            .remove(KEY_BUNDLE_KS_CT + accountId)
            .remove(KEY_BUNDLE_KS_IV + accountId)
            .remove(KEY_BIO_DEK_CT + accountId)
            .remove(KEY_BIO_DEK_IV + accountId)
            .commit()
    }

    /** Wraps BOTH [accountDek] and [databaseKey] using the user's one-time recovery key (U01). */
    fun storeRecoveryWrappedKeys(
        accountId: String,
        recoveryKey: String,
        accountDek: ByteArray,
        databaseKey: ByteArray
    ) {
        val normalized = normalizeRecoveryKey(recoveryKey)
        if (normalized.isEmpty()) return
        val bundleBytes = encodeBundle(accountDek, databaseKey)
        val wrapped = CryptoEngine.wrapDekWithSecret(bundleBytes, normalized, pinKdfIterations)
        bundleBytes.fill(0)
        prefs.edit()
            .putString(KEY_REC_BUNDLE_CT + accountId, wrapped.wrappedBase64)
            .putString(KEY_REC_BUNDLE_IV + accountId, wrapped.ivBase64)
            .putString(KEY_REC_BUNDLE_SALT + accountId, wrapped.saltBase64)
            .putInt(KEY_REC_BUNDLE_ITER + accountId, wrapped.iterations)
            .commit()
    }

    /** Returns true if a recovery-key-wrapped DB/DEK bundle exists for [accountId]. */
    fun hasRecoveryWrappedKeys(accountId: String): Boolean =
        prefs.getString(KEY_REC_BUNDLE_CT + accountId, null) != null &&
            prefs.getString(KEY_REC_BUNDLE_SALT + accountId, null) != null

    /** Unwraps [accountDek] and [databaseKey] using the user's recovery key (U01). */
    fun unlockKeysWithRecoveryKey(accountId: String, recoveryKey: String): AppResult<UnlockedKeyMaterial> {
        val normalized = normalizeRecoveryKey(recoveryKey)
        if (normalized.length < 12) {
            return AppResult.Err(AppError.Validation("کلید بازیابی واردشده معتبر نیست."))
        }
        val ct = prefs.getString(KEY_REC_BUNDLE_CT + accountId, null)
        val iv = prefs.getString(KEY_REC_BUNDLE_IV + accountId, null)
        val salt = prefs.getString(KEY_REC_BUNDLE_SALT + accountId, null)
        val iter = prefs.getInt(KEY_REC_BUNDLE_ITER + accountId, pinKdfIterations)
        if (ct == null || iv == null || salt == null) {
            return AppResult.Err(AppError.Validation("کلید بازیابی برای این حساب ذخیره نشده است؛ می‌توانید از پشتیبان رمزنگاری‌شده استفاده کنید."))
        }
        val unwrapped = CryptoEngine.unwrapDekWithSecret(WrappedKey(ct, iv, salt, iter), normalized, logFailure = false)
        return when (unwrapped) {
            is AppResult.Ok -> {
                val decoded = decodeBundle(unwrapped.value)
                unwrapped.value.fill(0)
                if (decoded != null) AppResult.Ok(decoded) else AppResult.Err(AppError.WrongCredentials)
            }
            is AppResult.Err -> AppResult.Err(AppError.WrongCredentials)
        }
    }

    /** Permanently deletes ALL wrapped keys and PIN verification data for [accountId] (used only on explicit two-step wipe). */
    fun wipeAccountCompletely(accountId: String) {
        prefs.edit()
            .remove(KEY_DEK_CT + accountId)
            .remove(KEY_DEK_IV + accountId)
            .remove(KEY_BUNDLE_CT + accountId)
            .remove(KEY_BUNDLE_IV + accountId)
            .remove(KEY_BUNDLE_SALT + accountId)
            .remove(KEY_BUNDLE_ITER + accountId)
            .remove(KEY_BUNDLE_KS_CT + accountId)
            .remove(KEY_BUNDLE_KS_IV + accountId)
            .remove(KEY_BIO_DEK_CT + accountId)
            .remove(KEY_BIO_DEK_IV + accountId)
            .remove(KEY_DEK_DBK_CT + accountId)
            .remove(KEY_DEK_DBK_IV + accountId)
            .remove(KEY_REC_BUNDLE_CT + accountId)
            .remove(KEY_REC_BUNDLE_IV + accountId)
            .remove(KEY_REC_BUNDLE_SALT + accountId)
            .remove(KEY_REC_BUNDLE_ITER + accountId)
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_ITER)
            .remove(KEY_PIN_LENGTH)
            .remove(KEY_FAILED_ATTEMPTS)
            .remove(KEY_LOCKOUT_REMAINING_MS)
            .remove(KEY_LOCKOUT_LAST_ELAPSED)
            .remove(KEY_LOCKOUT_BOOT_COUNT)
            .remove(KEY_BIOMETRIC_ENABLED)
            .commit()
    }

    private fun normalizeRecoveryKey(raw: String): String =
        PersianFormat.toLatinDigits(raw).trim().uppercase().replace(Regex("[\\s-]"), "")

    /**
     * H-08: set when a biometric key was found permanently invalidated and
     * cleaned up, so the UI can disable the setting and tell the user to
     * re-enroll. Consumed via [consumeBiometricInvalidationNotice].
     */
    @Volatile
    var biometricInvalidationPending: Boolean = false
        private set

    fun consumeBiometricInvalidationNotice(): Boolean {
        val pending = biometricInvalidationPending
        biometricInvalidationPending = false
        return pending
    }

    /**
     * H-08: the biometric key was invalidated by a new enrollment. Delete
     * the alias and the wrapped blob and disable the setting, instead of
     * reusing the dead alias forever.
     */
    fun handleBiometricInvalidation(accountId: String?) {
        keystore.deleteBiometricKey()
        val editor = prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, false)
        if (!accountId.isNullOrEmpty()) {
            editor.remove(KEY_BIO_DEK_CT + accountId).remove(KEY_BIO_DEK_IV + accountId)
        } else {
            // Unknown account: drop every biometric blob; none can ever unwrap again.
            prefs.all.keys
                .filter { it.startsWith(KEY_BIO_DEK_CT) || it.startsWith(KEY_BIO_DEK_IV) }
                .forEach { editor.remove(it) }
        }
        editor.commit()
        biometricInvalidationPending = true
    }

    /** Removes the biometric blob + alias and disables the setting (explicit disable). */
    fun clearBiometricEnrollment(accountId: String?) {
        keystore.deleteBiometricKey()
        val editor = prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, false)
        if (!accountId.isNullOrEmpty()) {
            editor.remove(KEY_BIO_DEK_CT + accountId).remove(KEY_BIO_DEK_IV + accountId)
        }
        editor.commit()
    }

    /** True if a biometric wrapped blob exists for [accountId] (tests/diagnostics). */
    fun hasBiometricBlob(accountId: String): Boolean =
        prefs.getString(KEY_BIO_DEK_CT + accountId, null) != null

    /** Prepares an encrypting Cipher for BiometricPrompt.CryptoObject enrollment. */
    fun prepareBiometricEnrollCipher(accountId: String? = null): Cipher? = try {
        keystore.createBiometricEncryptCipher()
    } catch (_: KeyPermanentlyInvalidatedException) {
        handleBiometricInvalidation(accountId)
        null
    }

    /** Finishes enrolling biometric unlock for BOTH account DEK and SQLCipher DB key. */
    fun finishBiometricEnrollment(
        accountId: String,
        accountDek: ByteArray,
        databaseKey: ByteArray,
        authenticatedCipher: Cipher
    ): AppResult<Unit> {
        val bundleBytes = encodeBundle(accountDek, databaseKey)
        return try {
            val ct = authenticatedCipher.doFinal(bundleBytes)
            prefs.edit()
                .putString(KEY_BIO_DEK_CT + accountId, CryptoEngine.b64Encode(ct))
                .putString(KEY_BIO_DEK_IV + accountId, CryptoEngine.b64Encode(authenticatedCipher.iv))
                .putBoolean(KEY_BIOMETRIC_ENABLED, true)
                .apply()
            AppResult.Ok(Unit)
        } catch (_: KeyPermanentlyInvalidatedException) {
            handleBiometricInvalidation(accountId)
            AppResult.Err(AppError.BiometricInvalidated)
        } catch (_: Exception) {
            AppResult.Err(AppError.EncryptionFailed)
        } finally {
            bundleBytes.fill(0)
        }
    }

    /** Prepares a decrypting Cipher for genuine BiometricPrompt.CryptoObject unlock. */
    fun prepareBiometricUnlockCipher(accountId: String): Cipher? {
        val iv = prefs.getString(KEY_BIO_DEK_IV + accountId, null) ?: return null
        return try {
            keystore.createBiometricDecryptCipher(iv)
        } catch (_: KeyPermanentlyInvalidatedException) {
            handleBiometricInvalidation(accountId)
            null
        }
    }

    /** Decrypts both account DEK and SQLCipher DB key using the authenticated BiometricPrompt Cipher. */
    fun finishBiometricUnlock(accountId: String, authenticatedCipher: Cipher): AppResult<UnlockedKeyMaterial> = try {
        val ctB64 = prefs.getString(KEY_BIO_DEK_CT + accountId, null)
            ?: return AppResult.Err(AppError.EncryptionFailed)
        val raw = authenticatedCipher.doFinal(CryptoEngine.b64Decode(ctB64))
        val decoded = decodeBundle(raw)
        raw.fill(0)
        if (decoded != null) AppResult.Ok(decoded) else AppResult.Err(AppError.EncryptionFailed)
    } catch (_: KeyPermanentlyInvalidatedException) {
        handleBiometricInvalidation(accountId)
        AppResult.Err(AppError.BiometricInvalidated)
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
        private const val KEY_LOCKOUT_BOOT_COUNT = "lockout_boot_count"
        private const val KEY_BG_ELAPSED = "bg_elapsed"
        private const val KEY_DEK_CT = "dek_ct_"
        private const val KEY_DEK_IV = "dek_iv_"
        private const val KEY_BUNDLE_CT = "bundle_ct_"
        private const val KEY_BUNDLE_IV = "bundle_iv_"
        private const val KEY_BUNDLE_SALT = "bundle_salt_"
        private const val KEY_BUNDLE_ITER = "bundle_iter_"
        private const val KEY_BUNDLE_KS_CT = "bundle_ks_ct_"
        private const val KEY_BUNDLE_KS_IV = "bundle_ks_iv_"
        private const val KEY_BIO_DEK_CT = "bio_dek_ct_"
        private const val KEY_BIO_DEK_IV = "bio_dek_iv_"
        private const val KEY_DEK_DBK_CT = "dek_dbk_ct_"
        private const val KEY_DEK_DBK_IV = "dek_dbk_iv_"
        private const val KEY_REC_BUNDLE_CT = "rec_bundle_ct_"
        private const val KEY_REC_BUNDLE_IV = "rec_bundle_iv_"
        private const val KEY_REC_BUNDLE_SALT = "rec_bundle_salt_"
        private const val KEY_REC_BUNDLE_ITER = "rec_bundle_iter_"

        /**
         * L-04 pure lockout arithmetic. A changed boot count means the
         * device rebooted: elapsedRealtime restarted, so the full stored
         * penalty is preserved (rebooting never shortens a lockout). Within
         * the same boot, only monotonic elapsed time counts down. Legacy
         * records without a boot count fall back to the elapsed heuristic.
         */
        fun lockoutRemainingAfter(
            storedRemainingMs: Long,
            lastElapsedMs: Long,
            nowElapsedMs: Long,
            storedBootCount: Int,
            currentBootCount: Int
        ): Long {
            if (storedRemainingMs <= 0L) return 0L
            if (storedBootCount >= 0 && currentBootCount >= 0 &&
                storedBootCount != currentBootCount
            ) return storedRemainingMs
            if (lastElapsedMs <= 0L || nowElapsedMs < lastElapsedMs) {
                return storedRemainingMs
            }
            return (storedRemainingMs - (nowElapsedMs - lastElapsedMs))
                .coerceAtLeast(0L)
        }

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
