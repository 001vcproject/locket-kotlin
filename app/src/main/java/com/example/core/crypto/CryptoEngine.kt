package com.example.core.crypto

import android.os.Build
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.SafeLogger
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Encrypted blob holding base64 ciphertext and 12-byte GCM IV. */
data class CipherPayload(
    val ciphertextBase64: String,
    val ivBase64: String
)

/** Wrapper storing an encrypted Data Encryption Key (DEK) alongside KDF parameters. */
data class WrappedKey(
    val wrappedBase64: String,
    val ivBase64: String,
    val saltBase64: String,
    val iterations: Int
)

/**
 * Pure JVM-compatible cryptographic engine (AES-256-GCM + PBKDF2-HMAC-SHA256 + CSPRNG).
 * Fully supports non-Latin / Persian passwords via explicit UTF-8 encoding.
 */
object CryptoEngine {
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private const val KEY_BYTES = 32
    const val DEFAULT_KDF_ITERATIONS = 120_000

    /**
     * Hard bounds for every PBKDF2 parameter set, including values read
     * back from the server, a backup file, or local prefs. Without them a
     * tampered/hostile iteration count is either a downgrade (tiny count)
     * or a CPU DoS on unlock/sign-in (huge count), and a giant salt is a
     * memory sink. No legitimate writer exceeds [DEFAULT_KDF_ITERATIONS]
     * by much; the floor stays at 1_000 only so legacy/test wraps at that
     * level still unwrap — production writers use >= 60_000.
     */
    const val MIN_KDF_ITERATIONS = 1_000
    const val MAX_KDF_ITERATIONS = 2_000_000
    const val MIN_KDF_SALT_BYTES = 8
    const val MAX_KDF_SALT_BYTES = 64
    const val MAX_KDF_SECRET_CHARS = 4_096

    fun isKdfParamsInBounds(iterations: Int, saltBytes: Int? = null): Boolean =
        iterations in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS &&
            (saltBytes == null || saltBytes in MIN_KDF_SALT_BYTES..MAX_KDF_SALT_BYTES)
    private val secureRandom = SecureRandom()

    private val RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun b64Encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    fun b64Decode(str: String): ByteArray = Base64.decode(str, Base64.NO_WRAP)

    fun generateRandomBytes(length: Int): ByteArray = ByteArray(length).also { secureRandom.nextBytes(it) }

    fun generateDek(): ByteArray = generateRandomBytes(KEY_BYTES)

    /** Generates a human-friendly one-time recovery key (8 groups of 4 unambiguous chars). */
    fun generateRecoveryKey(): String {
        val groups = (0 until 8).map {
            buildString(4) {
                repeat(4) {
                    append(RECOVERY_ALPHABET[secureRandom.nextInt(RECOVERY_ALPHABET.length)])
                }
            }
        }
        return groups.joinToString("-")
    }

    fun normalizeRecoveryKey(input: String): String =
        input.uppercase().replace(Regex("[^A-Z0-9]"), "")

    /** Derives a 256-bit key using PBKDF2-HMAC-SHA256 over UTF-8 bytes (supports Persian passwords). */
    fun deriveKey(secret: String, salt: ByteArray, iterations: Int = DEFAULT_KDF_ITERATIONS): ByteArray {
        require(isKdfParamsInBounds(iterations, salt.size)) {
            "KDF parameters out of bounds"
        }
        require(secret.length <= MAX_KDF_SECRET_CHARS) { "KDF secret too long" }
        // PBKDF2WithHmacSHA256 takes CharArray; normalize non-ASCII consistently via UTF-8 hex-free bytes
        val utf8Bytes = secret.toByteArray(StandardCharsets.UTF_8)
        val charEncoded = CharArray(utf8Bytes.size) { (utf8Bytes[it].toInt() and 0xFF).toChar() }
        val spec = PBEKeySpec(charEncoded, salt, iterations, KEY_BYTES * 8)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            charEncoded.fill('\u0000')
            utf8Bytes.fill(0)
        }
    }

    /** Hashes an arbitrary secret (e.g., PIN) with random salt for storage verification only. */
    fun hashSecret(secret: String, salt: ByteArray, iterations: Int = 60_000): String =
        b64Encode(deriveKey(secret, salt, iterations))

    /**
     * C-04: Derives a domain-separated verifier from a recovery key so the server
     * can authenticate a password reset without ever receiving the raw recovery
     * key or being able to unwrap the DEK.
     */
    fun deriveRecoveryVerifier(
        recoveryKey: String,
        salt: ByteArray,
        iterations: Int = DEFAULT_KDF_ITERATIONS
    ): String {
        val normalized = normalizeRecoveryKey(recoveryKey)
        return b64Encode(deriveKey("locket-recovery-verifier-v1|$normalized", salt, iterations))
    }

    /**
     * H-11: Derives a domain-separated authentication secret sent to GoTrue
     * instead of the user's raw password. Deterministic per (email, password)
     * so any device can sign in, while strictly independent from the DEK
     * wrapping secret.
     */
    fun deriveAuthSecret(
        password: String,
        email: String,
        iterations: Int = DEFAULT_KDF_ITERATIONS
    ): String {
        val salt = MessageDigest.getInstance("SHA-256")
            .digest("locket-auth-salt-v1|${email.trim().lowercase()}".toByteArray(StandardCharsets.UTF_8))
        val derived = deriveKey("locket-auth-secret-v1|$password", salt, iterations)
        return try {
            b64Encode(derived)
        } finally {
            derived.fill(0)
        }
    }

    /**
     * H-11: Domain-separated secret passed into [wrapDekWithSecret] /
     * [unwrapDekWithSecret] so the key that wraps the DEK is cryptographically
     * distinct from the auth secret sent to the server.
     */
    fun deriveDekWrappingSecret(password: String): String =
        "locket-dek-wrap-v1|$password"

    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(StandardCharsets.UTF_8)
        val bb = b.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(ab, bb)
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) append("%02x".format(b))
        }
    }

    /**
     * AES-256-GCM encryption. When [aad] is non-null it is bound into the
     * GCM tag as additional authenticated data: decryption then fails
     * unless the exact same AAD bytes are presented, so the ciphertext
     * cannot be transplanted onto different metadata. Null [aad] keeps
     * the legacy unbound format readable/writable for non-sync callers.
     */
    fun encryptAesGcm(
        plaintext: ByteArray,
        keyBytes: ByteArray,
        aad: ByteArray? = null
    ): CipherPayload {
        val iv = generateRandomBytes(GCM_IV_BYTES)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(plaintext)
        return CipherPayload(b64Encode(encrypted), b64Encode(iv))
    }

    fun decryptAesGcm(
        payload: CipherPayload,
        keyBytes: ByteArray,
        logFailure: Boolean = true,
        aad: ByteArray? = null
    ): AppResult<ByteArray> = try {
        val cipher = Cipher.getInstance(AES_GCM)
        val iv = b64Decode(payload.ivBase64)
        val ct = b64Decode(payload.ciphertextBase64)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        AppResult.Ok(cipher.doFinal(ct))
    } catch (e: Exception) {
        if (logFailure) {
            SafeLogger.e("Crypto", "AES-GCM decryption failed", e.javaClass.simpleName)
        }
        AppResult.Err(AppError.EncryptionFailed)
    }

    fun encryptString(
        plaintext: String,
        keyBytes: ByteArray,
        aad: ByteArray? = null
    ): CipherPayload =
        encryptAesGcm(plaintext.toByteArray(StandardCharsets.UTF_8), keyBytes, aad = aad)

    fun decryptString(
        payload: CipherPayload,
        keyBytes: ByteArray,
        logFailure: Boolean = true,
        aad: ByteArray? = null
    ): AppResult<String> =
        decryptAesGcm(payload, keyBytes, logFailure = logFailure, aad = aad)
            .map { String(it, StandardCharsets.UTF_8) }

    fun wrapDekWithSecret(
        dek: ByteArray,
        secret: String,
        iterations: Int = DEFAULT_KDF_ITERATIONS
    ): WrappedKey {
        val salt = generateRandomBytes(16)
        val kek = deriveKey(secret, salt, iterations)
        return try {
            val payload = encryptAesGcm(dek, kek)
            WrappedKey(
                wrappedBase64 = payload.ciphertextBase64,
                ivBase64 = payload.ivBase64,
                saltBase64 = b64Encode(salt),
                iterations = iterations
            )
        } finally {
            kek.fill(0)
        }
    }

    fun unwrapDekWithSecret(
        wrapped: WrappedKey,
        secret: String,
        logFailure: Boolean = true
    ): AppResult<ByteArray> {
        val salt = runCatching { b64Decode(wrapped.saltBase64) }.getOrNull()
            ?: return AppResult.Err(AppError.EncryptionFailed)
        if (!isKdfParamsInBounds(wrapped.iterations, salt.size) ||
            secret.length > MAX_KDF_SECRET_CHARS
        ) {
            return AppResult.Err(AppError.EncryptionFailed)
        }
        val kek = deriveKey(secret, salt, wrapped.iterations)
        return try {
            decryptAesGcm(
                CipherPayload(wrapped.wrappedBase64, wrapped.ivBase64),
                kek,
                logFailure = logFailure
            )
        } finally {
            kek.fill(0)
        }
    }
}

/** Abstraction over Android Keystore so crypto services stay testable on the JVM. */
interface KeystoreProvider {
    fun encryptWithDeviceKey(plaintext: ByteArray): CipherPayload
    fun decryptWithDeviceKey(payload: CipherPayload): AppResult<ByteArray>

    /**
     * H-08: implementations must let [KeyPermanentlyInvalidatedException]
     * propagate (not swallow it into null) so the caller can delete the
     * invalidated alias and wrapped blob instead of reusing them forever.
     */
    fun createBiometricEncryptCipher(): Cipher?
    fun createBiometricDecryptCipher(ivBase64: String): Cipher?

    /** H-08: deletes only the biometric alias (never the device key). */
    fun deleteBiometricKey() {}
    fun clearDeviceKey()
}

/** Production Android Keystore provider (hardware-backed when available). */
class AndroidKeystoreProvider : KeystoreProvider {
    private val keyStore: KeyStore by lazy {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }

    private fun getOrCreateDeviceKey(): SecretKey {
        val existing = keyStore.getKey(DEVICE_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        return generateAesGcmKey(DEVICE_KEY_ALIAS, requireUserAuth = false)
    }

    private fun getOrCreateBiometricKey(): SecretKey {
        val existing = keyStore.getKey(BIOMETRIC_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        return generateAesGcmKey(BIOMETRIC_KEY_ALIAS, requireUserAuth = true)
    }

    private fun generateAesGcmKey(alias: String, requireUserAuth: Boolean): SecretKey {
        val tryStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        if (tryStrongBox) {
            runCatching {
                return buildAndGenerateKey(alias, requireUserAuth, strongBox = true)
            }
        }
        return buildAndGenerateKey(alias, requireUserAuth, strongBox = false)
    }

    private fun buildAndGenerateKey(alias: String, requireUserAuth: Boolean, strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (requireUserAuth) {
            builder.setUserAuthenticationRequired(true)
            builder.setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
        }
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    override fun encryptWithDeviceKey(plaintext: ByteArray): CipherPayload {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateDeviceKey())
        val ct = cipher.doFinal(plaintext)
        return CipherPayload(CryptoEngine.b64Encode(ct), CryptoEngine.b64Encode(cipher.iv))
    }

    override fun decryptWithDeviceKey(payload: CipherPayload): AppResult<ByteArray> = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = CryptoEngine.b64Decode(payload.ivBase64)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateDeviceKey(), GCMParameterSpec(128, iv))
        AppResult.Ok(cipher.doFinal(CryptoEngine.b64Decode(payload.ciphertextBase64)))
    } catch (e: Exception) {
        SafeLogger.e("Keystore", "Device key decryption failed", e.javaClass.simpleName)
        AppResult.Err(AppError.EncryptionFailed)
    }

    override fun createBiometricEncryptCipher(): Cipher? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateBiometricKey())
        cipher
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw e // H-08: caller deletes alias + blob and disables the setting
    } catch (_: Exception) {
        null
    }

    override fun createBiometricDecryptCipher(ivBase64: String): Cipher? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateBiometricKey(),
            GCMParameterSpec(128, CryptoEngine.b64Decode(ivBase64))
        )
        cipher
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw e // H-08: caller deletes alias + blob and disables the setting
    } catch (_: Exception) {
        null
    }

    override fun deleteBiometricKey() {
        runCatching { keyStore.deleteEntry(BIOMETRIC_KEY_ALIAS) }
    }

    override fun clearDeviceKey() {
        runCatching { keyStore.deleteEntry(DEVICE_KEY_ALIAS) }
        runCatching { keyStore.deleteEntry(BIOMETRIC_KEY_ALIAS) }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEVICE_KEY_ALIAS = "locket_device_key_v1"
        private const val BIOMETRIC_KEY_ALIAS = "locket_biometric_dek_v1"
    }
}

/** Pure JVM in-memory provider used solely in automated tests (never in production). */
class InMemoryKeystoreProvider : KeystoreProvider {
    private var keyBytes = CryptoEngine.generateDek()

    override fun encryptWithDeviceKey(plaintext: ByteArray): CipherPayload =
        CryptoEngine.encryptAesGcm(plaintext, keyBytes)

    override fun decryptWithDeviceKey(payload: CipherPayload): AppResult<ByteArray> =
        CryptoEngine.decryptAesGcm(payload, keyBytes)

    override fun createBiometricEncryptCipher(): Cipher? = null
    override fun createBiometricDecryptCipher(ivBase64: String): Cipher? = null
    override fun clearDeviceKey() {
        keyBytes.fill(0)
        keyBytes = CryptoEngine.generateDek()
    }
}
