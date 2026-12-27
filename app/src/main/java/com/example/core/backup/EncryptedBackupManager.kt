package com.example.core.backup

import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.util.AppError
import com.example.core.util.AppResult
import org.json.JSONObject

/** Preview metadata shown to the user before confirming transactional restore. */
data class BackupPreview(
    val formatVersion: Int,
    val createdAt: Long,
    val accountDisplayName: String,
    val transactionCount: Int,
    val noteCount: Int,
    val reminderCount: Int,
    val debtCount: Int,
    val vaultCount: Int
)

data class DecryptedBackup(
    val preview: BackupPreview,
    val payloadJson: JSONObject
)

/**
 * Passphrase-protected encrypted backup export / preview / restore engine.
 *
 * Security guarantee:
 * - Strictly strips/forbids PIN, device key, master sync key, and raw SMS text.
 * - Uses a separate backup passphrase with PBKDF2-HMAC-SHA256 + AES-256-GCM.
 */
object EncryptedBackupManager {
    private const val BACKUP_FORMAT_VERSION = 1
    private val FORBIDDEN_KEYS = setOf(
        "pin", "pin_hash", "pinHash", "device_key", "deviceKey",
        "master_sync_key", "masterSyncKey", "raw_sms", "rawSms", "otp", "otp_code"
    )

    fun exportEncrypted(
        contentJson: JSONObject,
        passphrase: String,
        accountDisplayName: String,
        kdfIterations: Int = 80_000
    ): AppResult<String> {
        if (passphrase.length < 6) {
            return AppResult.Err(AppError.Validation("رمز فایل پشتیبان باید حداقل ۶ نویسه باشد."))
        }
        val sanitized = stripForbiddenKeys(JSONObject(contentJson.toString()))
        val envelope = JSONObject().apply {
            put("formatVersion", BACKUP_FORMAT_VERSION)
            put("createdAt", System.currentTimeMillis())
            put("accountDisplayName", accountDisplayName)
            put("counts", JSONObject().apply {
                put("transactions", sanitized.optJSONArray("transactions")?.length() ?: 0)
                put("notes", sanitized.optJSONArray("notes")?.length() ?: 0)
                put("reminders", sanitized.optJSONArray("reminders")?.length() ?: 0)
                put("debts", sanitized.optJSONArray("debts")?.length() ?: 0)
                put("vault", sanitized.optJSONArray("vault")?.length() ?: 0)
            })
            put("data", sanitized)
        }
        val salt = CryptoEngine.generateRandomBytes(16)
        val key = CryptoEngine.deriveKey(passphrase, salt, kdfIterations)
        return try {
            val cipherPayload = CryptoEngine.encryptString(envelope.toString(), key)
            val fileObj = JSONObject().apply {
                put("magic", "LOCKET_ENCRYPTED_BACKUP")
                put("version", BACKUP_FORMAT_VERSION)
                put("salt", CryptoEngine.b64Encode(salt))
                put("iterations", kdfIterations)
                put("iv", cipherPayload.ivBase64)
                put("ciphertext", cipherPayload.ciphertextBase64)
            }
            AppResult.Ok(fileObj.toString())
        } finally {
            key.fill(0)
        }
    }

    fun decryptAndPreview(backupFileText: String, passphrase: String): AppResult<DecryptedBackup> {
        val fileObj = runCatching { JSONObject(backupFileText) }.getOrNull()
            ?: return AppResult.Err(AppError.BackupError("فایل پشتیبان معتبر نیست."))
        if (fileObj.optString("magic") != "LOCKET_ENCRYPTED_BACKUP") {
            return AppResult.Err(AppError.BackupError("این فایل مربوط به پشتیبان رمزنگاری‌شده لاکت نیست."))
        }
        val salt = runCatching { CryptoEngine.b64Decode(fileObj.getString("salt")) }.getOrNull()
            ?: return AppResult.Err(AppError.BackupError("ساختار فایل پشتیبان آسیب دیده است."))
        val iterations = fileObj.optInt("iterations", 80_000)
        val iv = fileObj.optString("iv")
        val ct = fileObj.optString("ciphertext")
        val key = CryptoEngine.deriveKey(passphrase, salt, iterations)
        return try {
            val plainRes = CryptoEngine.decryptString(CipherPayload(ct, iv), key)
            val plainText = plainRes.getOrNull()
                ?: return AppResult.Err(AppError.BackupError("رمز فایل پشتیبان اشتباه است یا فایل خراب شده است."))
            val envelope = runCatching { JSONObject(plainText) }.getOrNull()
                ?: return AppResult.Err(AppError.BackupError("محتوای فایل پشتیبان قابل خواندن نیست."))
            val counts = envelope.optJSONObject("counts") ?: JSONObject()
            val preview = BackupPreview(
                formatVersion = envelope.optInt("formatVersion", 1),
                createdAt = envelope.optLong("createdAt", 0L),
                accountDisplayName = envelope.optString("accountDisplayName"),
                transactionCount = counts.optInt("transactions", 0),
                noteCount = counts.optInt("notes", 0),
                reminderCount = counts.optInt("reminders", 0),
                debtCount = counts.optInt("debts", 0),
                vaultCount = counts.optInt("vault", 0)
            )
            val data = stripForbiddenKeys(envelope.optJSONObject("data") ?: JSONObject())
            AppResult.Ok(DecryptedBackup(preview, data))
        } finally {
            key.fill(0)
        }
    }

    private fun stripForbiddenKeys(obj: JSONObject): JSONObject {
        FORBIDDEN_KEYS.forEach { obj.remove(it) }
        val keys = obj.keys().asSequence().toList()
        for (k in keys) {
            val v = obj.opt(k)
            if (v is JSONObject) stripForbiddenKeys(v)
            if (v is org.json.JSONArray) {
                for (i in 0 until v.length()) {
                    val item = v.opt(i)
                    if (item is JSONObject) stripForbiddenKeys(item)
                }
            }
        }
        return obj
    }
}
