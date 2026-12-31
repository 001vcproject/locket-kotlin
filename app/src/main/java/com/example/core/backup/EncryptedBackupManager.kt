package com.example.core.backup

import androidx.room.withTransaction
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.data.*
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordSerializer
import com.example.modules.accounting.DefaultCategories
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import kotlinx.coroutines.yield
import org.json.JSONArray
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
    val vaultCount: Int,
    val senderCount: Int = 0,
    val bankAccountCount: Int = 0,
    val categoryCount: Int = 0,
    val debtPaymentCount: Int = 0,
    val suggestionRuleCount: Int = 0,
    val rejectedLinkCount: Int = 0,
    val otherAssetCount: Int = 0,
    val categoryRuleCount: Int = 0
)

data class BackupRestoreSummary(
    val restoredSenders: Int = 0,
    val restoredBankAccounts: Int = 0,
    val restoredCategories: Int = 0,
    val restoredTransactions: Int = 0,
    val restoredNotes: Int = 0,
    val restoredReminders: Int = 0,
    val restoredDebts: Int = 0,
    val restoredDebtPayments: Int = 0,
    val restoredVaultItems: Int = 0,
    val restoredSuggestionRules: Int = 0,
    val restoredRejectedLinks: Int = 0,
    val restoredOtherAssets: Int = 0,
    val restoredCategoryRules: Int = 0,
    /** Rows skipped because the local row is newer (H-06 merge). */
    val skippedNewerLocal: Int = 0
) {
    val total: Int
        get() = restoredSenders + restoredBankAccounts + restoredCategories +
            restoredTransactions + restoredNotes + restoredReminders +
            restoredDebts + restoredDebtPayments + restoredVaultItems +
            restoredSuggestionRules + restoredRejectedLinks + restoredOtherAssets +
            restoredCategoryRules
}

/** H-05: a stored payload could not be decrypted; export must fail loudly. */
class BackupDecryptException(message: String) : IllegalStateException(message)

data class DecryptedBackup(
    val preview: BackupPreview,
    val payloadJson: JSONObject
)

/** Read-only dry-run integrity verification report for a backup file. */
data class BackupVerifyReport(
    val valid: Boolean,
    val formatVersion: Int = 0,
    val createdAt: Long = 0L,
    val totalRecords: Int = 0,
    val issuesFa: List<String> = emptyList()
)

/**
 * Passphrase-protected encrypted backup export / preview / restore engine.
 *
 * Security guarantee:
 * - Strictly strips/forbids PIN, device key, master sync key, and raw SMS text.
 * - Uses a separate backup passphrase with PBKDF2-HMAC-SHA256 + AES-256-GCM.
 */
object EncryptedBackupManager {
    private const val BACKUP_FORMAT_VERSION = 2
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
        if (!CryptoEngine.isKdfParamsInBounds(kdfIterations)) {
            return AppResult.Err(AppError.Validation("پارامترهای رمزنگاری پشتیبان نامعتبر است."))
        }
        val sanitized = stripForbiddenKeys(JSONObject(contentJson.toString()))
        val envelope = JSONObject().apply {
            put("formatVersion", BACKUP_FORMAT_VERSION)
            put("createdAt", System.currentTimeMillis())
            put("accountDisplayName", accountDisplayName)
            put("counts", JSONObject().apply {
                put("senders", sanitized.optJSONArray("senders")?.length() ?: 0)
                put("bankAccounts", sanitized.optJSONArray("bankAccounts")?.length() ?: 0)
                put("categories", sanitized.optJSONArray("categories")?.length() ?: 0)
                put("transactions", sanitized.optJSONArray("transactions")?.length() ?: 0)
                put("notes", sanitized.optJSONArray("notes")?.length() ?: 0)
                put("reminders", sanitized.optJSONArray("reminders")?.length() ?: 0)
                put("debts", sanitized.optJSONArray("debts")?.length() ?: 0)
                put("debtPayments", sanitized.optJSONArray("debtPayments")?.length() ?: 0)
                put("vault", sanitized.optJSONArray("vault")?.length() ?: 0)
                put("suggestionRules", sanitized.optJSONArray("suggestionRules")?.length() ?: 0)
                put("rejectedLinks", sanitized.optJSONArray("rejectedLinks")?.length() ?: 0)
                put("otherAssets", sanitized.optJSONArray("otherAssets")?.length() ?: 0)
                put("categoryRules", sanitized.optJSONArray("categoryRules")?.length() ?: 0)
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
        if (!CryptoEngine.isKdfParamsInBounds(iterations, salt.size)) {
            // A crafted backup file must not downgrade the KDF or hang
            // the app deriving with an absurd iteration count.
            return AppResult.Err(AppError.BackupError("ساختار فایل پشتیبان آسیب دیده است."))
        }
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
                vaultCount = counts.optInt("vault", 0),
                senderCount = counts.optInt("senders", 0),
                bankAccountCount = counts.optInt("bankAccounts", 0),
                categoryCount = counts.optInt("categories", 0),
                debtPaymentCount = counts.optInt("debtPayments", 0),
                suggestionRuleCount = counts.optInt("suggestionRules", 0),
                rejectedLinkCount = counts.optInt("rejectedLinks", 0),
                otherAssetCount = counts.optInt("otherAssets", 0),
                categoryRuleCount = counts.optInt("categoryRules", 0)
            )
            val data = stripForbiddenKeys(envelope.optJSONObject("data") ?: JSONObject())
            AppResult.Ok(DecryptedBackup(preview, data))
        } finally {
            key.fill(0)
        }
    }

    /**
     * Read-only dry-run integrity check of an encrypted backup file.
     * Validates magic header, format version, KDF parameter bounds, AES-GCM
     * decryption, JSON structure, absence of forbidden secret keys, and
     * consistency between declared `counts` and actual record arrays.
     */
    fun verifyIntegrity(backupFileText: String, passphrase: String): BackupVerifyReport {
        val fileObj = runCatching { JSONObject(backupFileText) }.getOrNull()
            ?: return BackupVerifyReport(valid = false, issuesFa = listOf("ساختار JSON فایل پشتیبان نامعتبر است."))
        if (fileObj.optString("magic") != "LOCKET_ENCRYPTED_BACKUP") {
            return BackupVerifyReport(valid = false, issuesFa = listOf("شناسه فایل مربوط به پشتیبان لاکت نیست."))
        }
        val fileVersion = fileObj.optInt("version", 0)
        if (fileVersion !in 1..BACKUP_FORMAT_VERSION) {
            return BackupVerifyReport(
                valid = false,
                formatVersion = fileVersion,
                issuesFa = listOf("نسخه فایل پشتیبان پشتیبانی نمی‌شود.")
            )
        }
        val salt = runCatching { CryptoEngine.b64Decode(fileObj.getString("salt")) }.getOrNull()
            ?: return BackupVerifyReport(valid = false, formatVersion = fileVersion, issuesFa = listOf("نمک رمزنگاری (salt) آسیب دیده است."))
        val iterations = fileObj.optInt("iterations", -1)
        if (!CryptoEngine.isKdfParamsInBounds(iterations, salt.size)) {
            return BackupVerifyReport(valid = false, formatVersion = fileVersion, issuesFa = listOf("پارامترهای مشتق کلید خارج از بازه مجاز هستند."))
        }
        val iv = fileObj.optString("iv")
        val ct = fileObj.optString("ciphertext")
        if (iv.isBlank() || ct.isBlank()) {
            return BackupVerifyReport(valid = false, formatVersion = fileVersion, issuesFa = listOf("داده رمزنگاری‌شده فایل ناقص است."))
        }
        val key = CryptoEngine.deriveKey(passphrase, salt, iterations)
        return try {
            val plainText = CryptoEngine.decryptString(CipherPayload(ct, iv), key).getOrNull()
                ?: return BackupVerifyReport(valid = false, formatVersion = fileVersion, issuesFa = listOf("رمز عبور اشتباه است یا فایل دستکاری/آسیب دیده است."))
            val envelope = runCatching { JSONObject(plainText) }.getOrNull()
                ?: return BackupVerifyReport(valid = false, formatVersion = fileVersion, issuesFa = listOf("محتوای رمزگشایی‌شده JSON معتبر نیست."))
            val data = envelope.optJSONObject("data")
                ?: return BackupVerifyReport(valid = false, formatVersion = fileVersion, issuesFa = listOf("بخش داده‌ها در فایل پشتیبان وجود ندارد."))
            val counts = envelope.optJSONObject("counts") ?: JSONObject()
            val issues = mutableListOf<String>()
            val forbiddenFound = findForbiddenKeys(data)
            if (forbiddenFound.isNotEmpty()) {
                issues.add("کلید غیرمجاز در پشتیبان یافت شد: ${forbiddenFound.joinToString("، ")}")
            }
            val sections = listOf(
                "senders" to "فرستنده‌ها",
                "bankAccounts" to "حساب‌ها",
                "categories" to "دسته‌ها",
                "transactions" to "تراکنش‌ها",
                "notes" to "یادداشت‌ها",
                "reminders" to "یادآورها",
                "debts" to "بدهی/چک‌ها",
                "debtPayments" to "پرداخت‌ها",
                "vault" to "گاوصندوق",
                "suggestionRules" to "قوانین پیشنهاد",
                "rejectedLinks" to "پیوندهای ردشده",
                "otherAssets" to "سایر دارایی‌ها",
                "categoryRules" to "قوانین دسته‌بندی"
            )
            var total = 0
            for ((keyName, labelFa) in sections) {
                val arrLen = data.optJSONArray(keyName)?.length() ?: 0
                total += arrLen
                if (counts.has(keyName) && counts.optInt(keyName, -1) != arrLen) {
                    issues.add("تعداد اعلام‌شده بخش $labelFa با تعداد واقعی هم‌خوانی ندارد.")
                }
            }
            BackupVerifyReport(
                valid = issues.isEmpty(),
                formatVersion = envelope.optInt("formatVersion", fileVersion),
                createdAt = envelope.optLong("createdAt", 0L),
                totalRecords = total,
                issuesFa = issues
            )
        } finally {
            key.fill(0)
        }
    }

    private fun findForbiddenKeys(obj: JSONObject, out: MutableSet<String> = linkedSetOf()): Set<String> {
        val keys = obj.keys().asSequence().toList()
        for (k in keys) {
            if (k in FORBIDDEN_KEYS) out.add(k)
            val v = obj.opt(k)
            if (v is JSONObject) findForbiddenKeys(v, out)
            if (v is JSONArray) {
                for (i in 0 until v.length()) {
                    val item = v.opt(i)
                    if (item is JSONObject) findForbiddenKeys(item, out)
                }
            }
        }
        return out
    }

    /**
     * Builds a lossless backup payload for ALL 9 record types by reusing [SyncRecordSerializer].
     * Sensitive note/vault payloads are decrypted solely into the passphrase-encrypted backup
     * envelope so restore works across fresh accounts or devices with a different DEK.
     */
    suspend fun buildFullDatabasePayload(
        db: LocketDatabase,
        accountId: String,
        dek: ByteArray,
        categoryRulesJson: String = "[]"
    ): JSONObject {
        // Work on a private copy: the caller passes the live session DEK,
        // which lockNow() zeroes in place. Without the copy, locking
        // mid-export corrupted the in-flight backup (decrypt failures /
        // silently wrong ciphertext); the copy is zeroed when done.
        val dekCopy = dek.copyOf()
        return try {
            buildFullDatabasePayloadInternal(db, accountId, dekCopy, categoryRulesJson)
        } finally {
            dekCopy.fill(0)
        }
    }

    private suspend fun buildFullDatabasePayloadInternal(
        db: LocketDatabase,
        accountId: String,
        dek: ByteArray,
        categoryRulesJson: String = "[]"
    ): JSONObject {
        val senders = db.accountingDao().getSendersOnce(accountId)
        val bankAccounts = db.accountingDao().getBankAccountsOnce(accountId)
        val categories = db.accountingDao().getCategoriesOnce(accountId)
        val txs = db.accountingDao().getTransactionsIncludingDeleted(accountId).filter { !it.deleted }
        val notes = db.notebookDao().getNotesOnce(accountId)
        val reminders = db.notebookDao().getRemindersOnce(accountId)
        val debts = db.notebookDao().getDebtsOnce(accountId)
        // H-06: include undone payments, suggestion rules and rejected links.
        val payments = db.notebookDao().getPaymentsOnce(accountId)
        val vaultItems = db.vaultDao().getVaultItemsOnce(accountId)
        val suggestionRules = db.accountingDao().getSuggestionRules(accountId)
        val rejectedLinks = db.notebookDao().getRejectedLinks(accountId)
        val otherAssets = db.assetsDao().getOtherAssetsOnce(accountId)

        return JSONObject().apply {
            put("senders", JSONArray().apply {
                senders.forEach { put(JSONObject(SyncRecordSerializer.fromSender(it).jsonPayload)) }
            })
            put("bankAccounts", JSONArray().apply {
                bankAccounts.forEach { put(JSONObject(SyncRecordSerializer.fromBankAccount(it).jsonPayload)) }
            })
            put("categories", JSONArray().apply {
                categories.forEach { put(JSONObject(SyncRecordSerializer.fromCategory(it).jsonPayload)) }
            })
            put("transactions", JSONArray().apply {
                txs.forEachIndexed { idx, tx ->
                    if (idx > 0 && idx % 50 == 0) yield()
                    put(JSONObject(SyncRecordSerializer.fromTransaction(tx).jsonPayload))
                }
            })
            yield()
            put("notes", JSONArray().apply {
                notes.forEachIndexed { idx, n ->
                    if (idx > 0 && idx % 20 == 0) yield()
                    val obj = JSONObject(SyncRecordSerializer.fromNote(n).jsonPayload)
                    // Decrypt body/checklist JSON into backup envelope so cross-account restore works cleanly
                    // H-05: never export an empty fallback for a note that
                    // failed to decrypt — restore would overwrite good data.
                    val bodyPlain = CryptoEngine.decryptString(
                        CipherPayload(n.bodyEncrypted, n.bodyIv),
                        dek
                    ).getOrNull() ?: throw BackupDecryptException(
                        "یادداشت «${n.title}» قابل رمزگشایی نیست و پشتیبان ساخته نشد تا داده سالم با مقدار خالی جایگزین نشود."
                    )
                    obj.remove("bodyEncrypted")
                    obj.remove("bodyIv")
                    obj.put("bodyPlain", bodyPlain)
                    put(obj)
                }
            })
            yield()
            put("reminders", JSONArray().apply {
                reminders.forEach { put(JSONObject(SyncRecordSerializer.fromReminder(it).jsonPayload)) }
            })
            put("debts", JSONArray().apply {
                debts.forEach { put(JSONObject(SyncRecordSerializer.fromDebt(it).jsonPayload)) }
            })
            put("debtPayments", JSONArray().apply {
                payments.forEach { put(JSONObject(SyncRecordSerializer.fromDebtPayment(it).jsonPayload)) }
            })
            yield()
            put("vault", JSONArray().apply {
                vaultItems.forEachIndexed { idx, v ->
                    if (idx > 0 && idx % 20 == 0) yield()
                    val obj = JSONObject(SyncRecordSerializer.fromVaultItem(v).jsonPayload)
                    // H-05: fail loudly instead of exporting empty secrets/notes.
                    // An EMAIL inbox may legitimately have no password yet
                    // (blank ciphertext); that must not block the whole backup.
                    val secretPlain = if (v.secretEncrypted.isBlank() && v.secretIv.isBlank() &&
                        v.itemKind == "EMAIL"
                    ) {
                        ""
                    } else {
                        CryptoEngine.decryptString(CipherPayload(v.secretEncrypted, v.secretIv), dek)
                            .getOrNull() ?: throw BackupDecryptException(
                            "مورد گاوصندوق «${v.title}» قابل رمزگشایی نیست و پشتیبان ساخته نشد."
                        )
                    }
                    val totpMetaPlain = if (v.totpMetaEncrypted.isNotEmpty() && v.totpMetaIv.isNotEmpty()) {
                        CryptoEngine.decryptString(CipherPayload(v.totpMetaEncrypted, v.totpMetaIv), dek)
                            .getOrNull() ?: throw BackupDecryptException(
                            "تنظیمات TOTP مورد «${v.title}» قابل رمزگشایی نیست و پشتیبان ساخته نشد."
                        )
                    } else ""
                    val notesPlain = if (v.notesEncrypted.isNotEmpty() && v.notesIv.isNotEmpty()) {
                        CryptoEngine.decryptString(CipherPayload(v.notesEncrypted, v.notesIv), dek)
                            .getOrNull() ?: throw BackupDecryptException(
                            "یادداشت مورد گاوصندوق «${v.title}» قابل رمزگشایی نیست و پشتیبان ساخته نشد."
                        )
                    } else ""
                    obj.remove("secretEncrypted"); obj.remove("secretIv")
                    obj.remove("totpMetaEncrypted"); obj.remove("totpMetaIv")
                    obj.remove("notesEncrypted"); obj.remove("notesIv")
                    obj.put("secret", secretPlain)
                    obj.put("totpMetaPlain", totpMetaPlain)
                    obj.put("notesPlain", notesPlain)
                    put(obj)
                }
            })
            put("suggestionRules", JSONArray().apply {
                suggestionRules.forEach { r ->
                    put(JSONObject()
                        .put("id", r.id).put("matchKey", r.matchKey)
                        .put("categoryId", r.categoryId).put("hitCount", r.hitCount)
                        .put("updatedAt", r.updatedAt))
                }
            })
            put("rejectedLinks", JSONArray().apply {
                rejectedLinks.forEach { r ->
                    put(JSONObject()
                        .put("transactionId", r.transactionId).put("debtId", r.debtId)
                        .put("rejectedAt", r.rejectedAt))
                }
            })
            put("otherAssets", JSONArray().apply {
                otherAssets.forEach { put(JSONObject(SyncRecordSerializer.fromOtherAsset(it).jsonPayload)) }
            })
            val categoryRules = com.example.modules.accounting.CategoryRuleStore.parseAll(categoryRulesJson)
            put("categoryRules", JSONArray().apply {
                categoryRules.forEach { r ->
                    put(JSONObject(SyncRecordSerializer.fromCategoryRule(accountId, r).jsonPayload))
                }
            })
        }
    }

    /**
     * H-06 merge rule: an incoming row replaces the local one only when it
     * is strictly newer — higher version, or equal version with a later
     * updatedAt. Equal rows are skipped, making restore idempotent and
     * never overwriting newer local edits with an older backup.
     */
    fun shouldApplyRestored(
        existingVersion: Long?,
        existingUpdatedAt: Long?,
        incomingVersion: Long,
        incomingUpdatedAt: Long
    ): Boolean {
        if (existingVersion == null) return true
        if (incomingVersion != existingVersion) return incomingVersion > existingVersion
        return incomingUpdatedAt > (existingUpdatedAt ?: Long.MIN_VALUE)
    }

    private val defaultCategorySuffixes: Set<String> by lazy {
        DefaultCategories.createDefaults("", 0L).map { it.id.removePrefix("_") }.toSet()
    }

    /**
     * H-06: default-category IDs embed the owning account
     * (`<accountId>_exp_food`). Restoring into another account must remap
     * the prefix, or the restored defaults duplicate the new account's own
     * defaults under foreign IDs. Custom (UUID) IDs are kept as-is.
     */
    fun remapCategoryId(categoryId: String?, accountId: String): String? {
        if (categoryId.isNullOrBlank()) return categoryId
        val suffix = defaultCategorySuffixes.firstOrNull { suffix ->
            categoryId == suffix || categoryId.endsWith("_$suffix")
        } ?: return categoryId
        return "${accountId}_$suffix"
    }

    /**
     * Transactionally restores all record types into [db] for [accountId]
     * (H-06):
     * - merge by version/updatedAt — newer local rows are never overwritten;
     * - default-category ID prefixes are remapped to [accountId] (also in
     *   transaction and suggestion-rule references);
     * - suggestion rules and rejected links are included;
     * - every applied row is reported to [onRecordChanged] INSIDE the
     *   restore transaction so the caller enqueues it for sync
     *   atomically with the restore (Task B), and [afterRestore] runs
     *   after commit so the caller reschedules alarms from the
     *   restored reminders.
     * Backups in format v2 without the newer arrays still restore.
     */
    suspend fun restoreFullDatabasePayload(
        db: LocketDatabase,
        accountId: String,
        dek: ByteArray,
        data: JSONObject,
        onRecordChanged: (suspend (PlainSyncRecord) -> Unit)? = null,
        afterRestore: (suspend () -> Unit)? = null,
        existingCategoryRulesJson: String = "[]",
        onCategoryRulesMerged: ((List<com.example.modules.accounting.CategoryRule>) -> Unit)? = null
    ): BackupRestoreSummary {
        // Private DEK copy, zeroed afterwards — see buildFullDatabasePayload.
        // A lock mid-restore must not zero the key under the transaction
        // and re-encrypt restored secrets under a zeroed key.
        val dekCopy = dek.copyOf()
        return try {
            restoreFullDatabasePayloadInternal(
                db, accountId, dekCopy, data, onRecordChanged, afterRestore,
                existingCategoryRulesJson, onCategoryRulesMerged
            )
        } finally {
            dekCopy.fill(0)
        }
    }

    private suspend fun restoreFullDatabasePayloadInternal(
        db: LocketDatabase,
        accountId: String,
        dek: ByteArray,
        data: JSONObject,
        onRecordChanged: (suspend (PlainSyncRecord) -> Unit)? = null,
        afterRestore: (suspend () -> Unit)? = null,
        existingCategoryRulesJson: String = "[]",
        onCategoryRulesMerged: ((List<com.example.modules.accounting.CategoryRule>) -> Unit)? = null
    ): BackupRestoreSummary {
        var rSenders = 0
        var rAccounts = 0
        var rCategories = 0
        var rTxs = 0
        var rNotes = 0
        var rReminders = 0
        var rDebts = 0
        var rPayments = 0
        var rVault = 0
        var rRules = 0
        var rRejected = 0
        var rOtherAssets = 0
        var rCategoryRules = 0
        var skipped = 0
        var mergedCategoryRulesResult: List<com.example.modules.accounting.CategoryRule>? = null
        val now = System.currentTimeMillis()
        val appliedRecords = mutableListOf<PlainSyncRecord>()
        // H-07: remap foreign bank-account and transaction IDs onto canonical local IDs
        // when restoring into a non-empty database that already has the same card/tx.
        val bankAccountIdRemap = mutableMapOf<String, String>()
        val txIdRemap = mutableMapOf<String, String>()

        db.withTransaction {
            data.optJSONArray("senders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val entity = BankSenderEntity(
                        id = id,
                        accountId = accountId,
                        senderAddress = o.getString("senderAddress"),
                        bankId = o.getString("bankId"),
                        status = o.optString("status", "PENDING"),
                        autoApproved = o.optBoolean("autoApproved", false),
                        lastBalanceRial = o.optLongOrNull("lastBalanceRial"),
                        lastAmountRial = o.optLongOrNull("lastAmountRial"),
                        lastDirection = o.optStringOrNull("lastDirection"),
                        lastMessageAt = o.optLong("lastMessageAt", 0L),
                        messageCount = o.optInt("messageCount", 0),
                        maskedTail = o.optStringOrNull("maskedTail"),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false)
                    )
                    val existing = db.accountingDao().findSenderById(id)
                        ?: db.accountingDao().getSendersIncludingDeleted(accountId).firstOrNull {
                            it.bankId == entity.bankId &&
                                PersianFormat.canonicalSenderAddress(it.senderAddress) ==
                                PersianFormat.canonicalSenderAddress(entity.senderAddress)
                        }
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    db.accountingDao().upsertSender(entity)
                    appliedRecords.add(SyncRecordSerializer.fromSender(entity))
                    rSenders++
                }
            }

            data.optJSONArray("bankAccounts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val entity = BankAccountEntity(
                        id = id,
                        accountId = accountId,
                        bankId = o.getString("bankId"),
                        displayName = o.getString("displayName"),
                        maskedTail = o.optString("maskedTail", "0000"),
                        latestBalanceRial = o.optLong("latestBalanceRial", 0L),
                        latestBalanceAt = o.optLong("latestBalanceAt", 0L),
                        includeInTotal = o.optBoolean("includeInTotal", true),
                        hidden = o.optBoolean("hidden", false),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false),
                        cardNumber = o.optString("cardNumber", ""),
                        accountNumber = o.optString("accountNumber", ""),
                        iban = o.optString("iban", ""),
                        expiry = o.optString("expiry", ""),
                        cvv2 = o.optString("cvv2", "")
                    )
                    val existing = db.accountingDao().findBankAccountById(id)
                        ?: db.accountingDao().findBankAccountByKey(accountId, entity.bankId, entity.maskedTail)
                    val targetId = existing?.id ?: id
                    bankAccountIdRemap[id] = targetId
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    // Backups made before card details existed must not blank them out.
                    val toSave = entity.copy(
                        id = targetId,
                        cardNumber = entity.cardNumber.ifBlank { existing?.cardNumber.orEmpty() },
                        accountNumber = entity.accountNumber.ifBlank { existing?.accountNumber.orEmpty() },
                        iban = entity.iban.ifBlank { existing?.iban.orEmpty() },
                        expiry = entity.expiry.ifBlank { existing?.expiry.orEmpty() },
                        cvv2 = entity.cvv2.ifBlank { existing?.cvv2.orEmpty() }
                    )
                    db.accountingDao().upsertBankAccount(toSave)
                    appliedRecords.add(SyncRecordSerializer.fromBankAccount(toSave))
                    rAccounts++
                }
            }

            data.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val rawId = o.optString("id").ifBlank { continue }
                    val id = remapCategoryId(rawId, accountId) ?: rawId
                    val entity = CategoryEntity(
                        id = id,
                        accountId = accountId,
                        nameFa = o.getString("nameFa"),
                        kind = o.optString("kind", "EXPENSE"),
                        isDefault = o.optBoolean("isDefault", false),
                        hidden = o.optBoolean("hidden", false),
                        sortOrder = o.optInt("sortOrder", 0),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false)
                    )
                    val existing = db.accountingDao().findCategoryById(id)
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    db.accountingDao().upsertCategory(entity)
                    appliedRecords.add(SyncRecordSerializer.fromCategory(entity))
                    rCategories++
                }
            }

            data.optJSONArray("transactions")?.let { arr ->
                val remappedPairs = mutableListOf<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val bankId = o.optString("bankId", "unknown")
                    val maskedTail = o.optStringOrNull("maskedTail")
                    val rawBankAccountId = o.optString("bankAccountId").ifBlank { "restored_default" }
                    val bankAccountId = bankAccountIdRemap[rawBankAccountId]
                        ?: db.accountingDao().findBankAccountByKey(accountId, bankId, maskedTail ?: "0000")?.id
                        ?: rawBankAccountId
                    val fp = o.optString("fingerprint").ifBlank { "RESTORED_$id" }
                    val rawPairId = o.optStringOrNull("internalTransferPairId")
                    val entity = BankTransactionEntity(
                        id = id,
                        accountId = accountId,
                        bankAccountId = bankAccountId,
                        bankId = bankId,
                        fingerprint = fp,
                        direction = o.optString("direction", "OUT"),
                        amountRial = o.optLong("amountRial", 0L),
                        resultingBalanceRial = o.optLongOrNull("resultingBalanceRial"),
                        feeRial = o.optLong("feeRial", 0L),
                        maskedTail = maskedTail,
                        occurredAt = o.optLong("occurredAt", now),
                        arrivalAt = o.optLong("arrivalAt", o.optLong("occurredAt", now)),
                        txType = o.optString("txType", "OTHER"),
                        channel = o.optString("channel", ""),
                        merchantOrCounterparty = o.optString("merchantOrCounterparty", ""),
                        categoryId = remapCategoryId(o.optStringOrNull("categoryId"), accountId),
                        suggestedCategoryId = remapCategoryId(o.optStringOrNull("suggestedCategoryId"), accountId),
                        reason = o.optString("reason", ""),
                        isInternalTransfer = o.optBoolean("isInternalTransfer", false),
                        internalTransferPairId = rawPairId,
                        internalTransferExcluded = o.optBoolean("internalTransferExcluded", false),
                        isAdjustment = o.optBoolean("isAdjustment", false),
                        linkedDebtId = o.optStringOrNull("linkedDebtId"),
                        pendingApproval = o.optBoolean("pendingApproval", false),
                        senderAddress = o.optString("senderAddress", ""),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false)
                    )
                    val existing = db.accountingDao().findTransactionById(id)
                        ?: db.accountingDao().findTransactionByFingerprint(accountId, fp)
                    val targetId = existing?.id ?: id
                    txIdRemap[id] = targetId
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    val toSave = if (targetId != id) entity.copy(id = targetId) else entity
                    db.accountingDao().upsertTransaction(toSave)
                    if (rawPairId != null) {
                        remappedPairs.add(targetId to rawPairId)
                    }
                    appliedRecords.add(SyncRecordSerializer.fromTransaction(toSave))
                    rTxs++
                }
                for ((txId, rawPairId) in remappedPairs) {
                    val mappedPairId = txIdRemap[rawPairId] ?: continue
                    if (mappedPairId != rawPairId) {
                        db.accountingDao().findTransactionById(txId)?.let { tx ->
                            val fixed = tx.copy(internalTransferPairId = mappedPairId)
                            db.accountingDao().upsertTransaction(fixed)
                            val idx = appliedRecords.indexOfLast {
                                it.recordType == SyncRecordSerializer.TYPE_BANK_TRANSACTION && it.recordId == txId
                            }
                            if (idx >= 0) appliedRecords[idx] = SyncRecordSerializer.fromTransaction(fixed)
                        }
                    }
                }
            }

            data.optJSONArray("notes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val version = o.optLong("version", 1L)
                    val updatedAt = o.optLong("updatedAt", now)
                    val existing = db.notebookDao().findNoteById(id)
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, version, updatedAt)) {
                        skipped++; continue
                    }
                    val bodyPlain = when {
                        o.has("bodyPlain") -> o.optString("bodyPlain")
                        else -> o.optString("body")
                    }
                    val enc = CryptoEngine.encryptString(bodyPlain, dek)
                    val entity = NoteEntity(
                        id = id,
                        accountId = accountId,
                        title = o.optString("title"),
                        noteType = o.optString("noteType", o.optString("type", "NOTE")),
                        bodyEncrypted = enc.ciphertextBase64,
                        bodyIv = enc.ivBase64,
                        pinned = o.optBoolean("pinned", false),
                        archived = o.optBoolean("archived", false),
                        trashed = o.optBoolean("trashed", false),
                        trashedAt = o.optLongOrNull("trashedAt"),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = updatedAt,
                        version = version,
                        deleted = o.optBoolean("deleted", false)
                    )
                    db.notebookDao().upsertNote(entity)
                    appliedRecords.add(SyncRecordSerializer.fromNote(entity))
                    rNotes++
                }
            }

            data.optJSONArray("reminders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val entity = ReminderEntity(
                        id = id,
                        accountId = accountId,
                        title = o.optString("title"),
                        reminderType = o.optString("reminderType", o.optString("type", "APPOINTMENT")),
                        notes = o.optString("notes", ""),
                        amountRial = o.optLongOrNull("amountRial"),
                        birthYearJalali = if (o.has("birthYearJalali") && !o.isNull("birthYearJalali")) o.getInt("birthYearJalali") else null,
                        targetJalaliYear = o.optInt("targetJalaliYear", o.optInt("y", 1404)),
                        targetJalaliMonth = o.optInt("targetJalaliMonth", o.optInt("m", 1)),
                        targetJalaliDay = o.optInt("targetJalaliDay", o.optInt("d", 1)),
                        anchorDay = o.optInt("anchorDay", o.optInt("targetJalaliDay", o.optInt("d", 1))),
                        hourOfDay = o.optInt("hourOfDay", 9),
                        minuteOfHour = o.optInt("minuteOfHour", 0),
                        recurrence = o.optString("recurrence", "ONCE"),
                        customIntervalDays = o.optInt("customIntervalDays", 0),
                        advanceNoticeMinutes = o.optInt("advanceNoticeMinutes", 0),
                        nextTriggerAt = o.optLong("nextTriggerAt", now),
                        snoozedUntil = o.optLongOrNull("snoozedUntil"),
                        completed = o.optBoolean("completed", false),
                        linkedDebtId = o.optStringOrNull("linkedDebtId"),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false)
                    )
                    val existing = db.notebookDao().findReminderById(id)
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    db.notebookDao().upsertReminder(entity)
                    appliedRecords.add(SyncRecordSerializer.fromReminder(entity))
                    rReminders++
                }
            }

            data.optJSONArray("debts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val entity = DebtEntity(
                        id = id,
                        accountId = accountId,
                        itemKind = o.optString("itemKind", "DEBT"),
                        direction = o.optString("direction", "I_OWE"),
                        personName = o.optString("personName", o.optString("person")),
                        title = o.optString("title"),
                        totalAmountRial = o.optLong("totalAmountRial", o.optLong("totalRial", 0L)),
                        paidAmountRial = o.optLong("paidAmountRial", o.optLong("paidRial", 0L)),
                        dueJalaliYear = o.optInt("dueJalaliYear", 1404),
                        dueJalaliMonth = o.optInt("dueJalaliMonth", 1),
                        dueJalaliDay = o.optInt("dueJalaliDay", 1),
                        bankId = o.optStringOrNull("bankId"),
                        checkNumberTail = o.optStringOrNull("checkNumberTail"),
                        note = o.optString("note", ""),
                        status = o.optString("status", "OPEN"),
                        installmentScheduleJson = o.optString("installmentScheduleJson", "[]"),
                        linkedReminderId = o.optStringOrNull("linkedReminderId"),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false)
                    )
                    val existing = db.notebookDao().findDebtById(id)
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    db.notebookDao().upsertDebt(entity)
                    appliedRecords.add(SyncRecordSerializer.fromDebt(entity))
                    rDebts++
                }
            }

            data.optJSONArray("debtPayments")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val entity = DebtPaymentEntity(
                        id = id,
                        accountId = accountId,
                        debtId = o.getString("debtId"),
                        amountRial = o.optLong("amountRial", 0L),
                        sourceKind = o.optString("sourceKind", "CASH"),
                        linkedTransactionId = o.optStringOrNull("linkedTransactionId")?.let { txIdRemap[it] ?: it },
                        installmentIndex = if (o.has("installmentIndex") && !o.isNull("installmentIndex")) o.getInt("installmentIndex") else null,
                        paidAt = o.optLong("paidAt", now),
                        note = o.optString("note", ""),
                        undone = o.optBoolean("undone", false),
                        createdAt = o.optLong("createdAt", now)
                    )
                    val existing = db.notebookDao().findPaymentById(id)
                    // Payments have no version: only an undone flag can be newer.
                    if (existing != null && !(entity.undone && !existing.undone)) {
                        skipped++; continue
                    }
                    db.notebookDao().upsertPayment(entity)
                    appliedRecords.add(SyncRecordSerializer.fromDebtPayment(entity))
                    rPayments++
                }
            }

            data.optJSONArray("vault")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val version = o.optLong("version", 1L)
                    val updatedAt = o.optLong("updatedAt", now)
                    val existing = db.vaultDao().findById(id)
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, version, updatedAt)) {
                        skipped++; continue
                    }
                    val secretPlain = o.optString("secret")
                    val totpMetaPlain = o.optString("totpMetaPlain")
                    val notesPlain = o.optString("notesPlain")
                    val secEnc = CryptoEngine.encryptString(secretPlain, dek)
                    val metaEnc = if (totpMetaPlain.isNotEmpty()) CryptoEngine.encryptString(totpMetaPlain, dek) else null
                    val noteEnc = if (notesPlain.isNotEmpty()) CryptoEngine.encryptString(notesPlain, dek) else null
                    val entity = VaultItemEntity(
                        id = id,
                        accountId = accountId,
                        itemKind = o.optString("itemKind", o.optString("kind", "LOGIN")),
                        title = o.optString("title"),
                        usernameOrLabel = o.optString("usernameOrLabel", o.optString("username")),
                        websiteOrApp = o.optString("websiteOrApp", o.optString("website")),
                        secretEncrypted = secEnc.ciphertextBase64,
                        secretIv = secEnc.ivBase64,
                        totpMetaEncrypted = metaEnc?.ciphertextBase64.orEmpty(),
                        totpMetaIv = metaEnc?.ivBase64.orEmpty(),
                        notesEncrypted = noteEnc?.ciphertextBase64.orEmpty(),
                        notesIv = noteEnc?.ivBase64.orEmpty(),
                        favorite = o.optBoolean("favorite", false),
                        trashed = o.optBoolean("trashed", false),
                        trashedAt = o.optLongOrNull("trashedAt"),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = updatedAt,
                        version = version,
                        deleted = o.optBoolean("deleted", false),
                        // Legacy backups have no parentId field; restoring
                        // one over existing data must not wipe the current
                        // hierarchy placement.
                        parentId = if (o.has("parentId")) {
                            o.optString("parentId", "")
                        } else {
                            existing?.parentId ?: ""
                        }
                    )
                    db.vaultDao().upsertItem(entity)
                    appliedRecords.add(SyncRecordSerializer.fromVaultItem(entity))
                    rVault++
                }
            }

            data.optJSONArray("suggestionRules")?.let { arr ->
                val existingByMatchKey = db.accountingDao().getSuggestionRules(accountId)
                    .associateBy { it.matchKey }
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val matchKey = o.optString("matchKey").ifBlank { continue }
                    val entity = SuggestionRuleEntity(
                        id = id,
                        accountId = accountId,
                        matchKey = matchKey,
                        categoryId = remapCategoryId(o.optString("categoryId"), accountId).orEmpty(),
                        hitCount = o.optInt("hitCount", 1),
                        updatedAt = o.optLong("updatedAt", now)
                    )
                    val existing = db.accountingDao().findSuggestionRuleById(id)
                        ?: existingByMatchKey[matchKey]
                    if (existing != null && entity.updatedAt <= existing.updatedAt) {
                        skipped++; continue
                    }
                    // Keep the local row's ID when the matchKey already exists
                    // under a different ID (unique accountId+matchKey index).
                    db.accountingDao().upsertSuggestionRule(
                        if (existing != null && existing.id != id) entity.copy(id = existing.id) else entity
                    )
                    rRules++
                }
            }

            data.optJSONArray("rejectedLinks")?.let { arr ->
                val existingKeys = db.notebookDao().getRejectedLinks(accountId)
                    .map { "${it.transactionId}|${it.debtId}" }.toSet()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val rawTxId = o.optString("transactionId").ifBlank { continue }
                    val txId = txIdRemap[rawTxId] ?: rawTxId
                    val debtId = o.optString("debtId").ifBlank { continue }
                    if ("$txId|$debtId" in existingKeys) {
                        skipped++; continue
                    }
                    db.notebookDao().insertRejectedLink(
                        RejectedLinkEntity(accountId, txId, debtId, o.optLong("rejectedAt", now))
                    )
                    rRejected++
                }
            }

            data.optJSONArray("otherAssets")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val entity = OtherAssetEntity(
                        id = id,
                        accountId = accountId,
                        assetKey = o.optString("assetKey", "custom"),
                        customName = o.optString("customName", ""),
                        unitFa = o.optString("unitFa", "عدد"),
                        quantity = o.optDouble("quantity", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        manualUnitPriceRial = o.optLongOrNull("manualUnitPriceRial"),
                        note = o.optString("note", ""),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now),
                        version = o.optLong("version", 1L),
                        deleted = o.optBoolean("deleted", false)
                    )
                    val existing = db.assetsDao().findOtherAssetById(id)
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, entity.version, entity.updatedAt)) {
                        skipped++; continue
                    }
                    db.assetsDao().upsertOtherAsset(entity)
                    appliedRecords.add(SyncRecordSerializer.fromOtherAsset(entity))
                    rOtherAssets++
                }
            }

            // Restore user-saved merchant/keyword category rules (optional for old v2 backups).
            val mergedCategoryRules = com.example.modules.accounting.CategoryRuleStore
                .parseAll(existingCategoryRulesJson)
                .toMutableList()
            var categoryRulesChanged = false
            data.optJSONArray("categoryRules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val deleted = o.optBoolean("deleted", false)
                    val keyword = if (deleted) "" else o.optString("keyword").trim()
                    val catId = if (deleted) "" else remapCategoryId(o.optString("categoryId").trim(), accountId).orEmpty()
                    if (!deleted && (keyword.isEmpty() || catId.isEmpty())) continue
                    val incoming = com.example.modules.accounting.CategoryRule(
                        id = id,
                        keyword = keyword,
                        categoryId = catId,
                        enabled = if (deleted) false else o.optBoolean("enabled", true),
                        version = o.optLong("version", 1L).coerceAtLeast(1L),
                        updatedAt = o.optLong("updatedAt", now),
                        deleted = deleted
                    )
                    val existing = mergedCategoryRules.firstOrNull { it.id == id }
                    if (!shouldApplyRestored(existing?.version, existing?.updatedAt, incoming.version, incoming.updatedAt) &&
                        !(existing != null && existing.version == incoming.version && incoming.deleted && !existing.deleted)
                    ) {
                        skipped++; continue
                    }
                    if (existing != null && existing.version == incoming.version && existing.deleted && !incoming.deleted) {
                        skipped++; continue
                    }
                    val idx = mergedCategoryRules.indexOfFirst { it.id == id }
                    if (idx >= 0) mergedCategoryRules[idx] = incoming
                    else mergedCategoryRules.add(0, incoming)
                    categoryRulesChanged = true
                    appliedRecords.add(SyncRecordSerializer.fromCategoryRule(accountId, incoming))
                    rCategoryRules++
                }
            }

            // Task B (atomic data+outbox): enqueue every applied row
            // INSIDE the restore transaction, before commit. Previously
            // this flush ran after commit, so a crash or a missing DEK
            // between commit and enqueue left restored rows that would
            // never sync. Now restore + outbox commit or roll back
            // together; only alarm rescheduling (afterRestore) waits
            // until after commit.
            if (onRecordChanged != null) {
                for (record in appliedRecords) onRecordChanged.invoke(record)
            }
            if (categoryRulesChanged) {
                mergedCategoryRulesResult = mergedCategoryRules
            }
        }

        mergedCategoryRulesResult?.let { onCategoryRulesMerged?.invoke(it) }

        afterRestore?.invoke()

        return BackupRestoreSummary(
            restoredSenders = rSenders,
            restoredBankAccounts = rAccounts,
            restoredCategories = rCategories,
            restoredTransactions = rTxs,
            restoredNotes = rNotes,
            restoredReminders = rReminders,
            restoredDebts = rDebts,
            restoredDebtPayments = rPayments,
            restoredVaultItems = rVault,
            restoredSuggestionRules = rRules,
            restoredRejectedLinks = rRejected,
            restoredOtherAssets = rOtherAssets,
            restoredCategoryRules = rCategoryRules,
            skippedNewerLocal = skipped
        )
    }

    private fun stripForbiddenKeys(obj: JSONObject): JSONObject {
        FORBIDDEN_KEYS.forEach { obj.remove(it) }
        val keys = obj.keys().asSequence().toList()
        for (k in keys) {
            val v = obj.opt(k)
            if (v is JSONObject) stripForbiddenKeys(v)
            if (v is JSONArray) {
                for (i in 0 until v.length()) {
                    val item = v.opt(i)
                    if (item is JSONObject) stripForbiddenKeys(item)
                }
            }
        }
        return obj
    }

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key) else null

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null
}
