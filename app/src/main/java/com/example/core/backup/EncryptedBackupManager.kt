package com.example.core.backup

import androidx.room.withTransaction
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.data.*
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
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
    val debtPaymentCount: Int = 0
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
    val restoredVaultItems: Int = 0
) {
    val total: Int
        get() = restoredSenders + restoredBankAccounts + restoredCategories +
            restoredTransactions + restoredNotes + restoredReminders +
            restoredDebts + restoredDebtPayments + restoredVaultItems
}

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
                vaultCount = counts.optInt("vault", 0),
                senderCount = counts.optInt("senders", 0),
                bankAccountCount = counts.optInt("bankAccounts", 0),
                categoryCount = counts.optInt("categories", 0),
                debtPaymentCount = counts.optInt("debtPayments", 0)
            )
            val data = stripForbiddenKeys(envelope.optJSONObject("data") ?: JSONObject())
            AppResult.Ok(DecryptedBackup(preview, data))
        } finally {
            key.fill(0)
        }
    }

    /**
     * Builds a lossless backup payload for ALL 9 record types by reusing [SyncRecordSerializer].
     * Sensitive note/vault payloads are decrypted solely into the passphrase-encrypted backup
     * envelope so restore works across fresh accounts or devices with a different DEK.
     */
    suspend fun buildFullDatabasePayload(
        db: LocketDatabase,
        accountId: String,
        dek: ByteArray
    ): JSONObject {
        val senders = db.accountingDao().getSendersOnce(accountId)
        val bankAccounts = db.accountingDao().getBankAccountsOnce(accountId)
        val categories = db.accountingDao().getCategoriesOnce(accountId)
        val txs = db.accountingDao().getTransactionsOnce(accountId)
        val notes = db.notebookDao().getNotesOnce(accountId)
        val reminders = db.notebookDao().getRemindersOnce(accountId)
        val debts = db.notebookDao().getDebtsOnce(accountId)
        val payments = debts.flatMap { d -> db.notebookDao().getActivePaymentsForDebt(d.id) }
            .distinctBy { it.id }
        val vaultItems = db.vaultDao().getVaultItemsOnce(accountId)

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
                txs.forEach { put(JSONObject(SyncRecordSerializer.fromTransaction(it).jsonPayload)) }
            })
            put("notes", JSONArray().apply {
                notes.forEach { n ->
                    val obj = JSONObject(SyncRecordSerializer.fromNote(n).jsonPayload)
                    // Decrypt body/checklist JSON into backup envelope so cross-account restore works cleanly
                    val bodyPlain = CryptoEngine.decryptString(
                        CipherPayload(n.bodyEncrypted, n.bodyIv),
                        dek
                    ).getOrNull().orEmpty()
                    obj.remove("bodyEncrypted")
                    obj.remove("bodyIv")
                    obj.put("bodyPlain", bodyPlain)
                    put(obj)
                }
            })
            put("reminders", JSONArray().apply {
                reminders.forEach { put(JSONObject(SyncRecordSerializer.fromReminder(it).jsonPayload)) }
            })
            put("debts", JSONArray().apply {
                debts.forEach { put(JSONObject(SyncRecordSerializer.fromDebt(it).jsonPayload)) }
            })
            put("debtPayments", JSONArray().apply {
                payments.forEach { put(JSONObject(SyncRecordSerializer.fromDebtPayment(it).jsonPayload)) }
            })
            put("vault", JSONArray().apply {
                vaultItems.forEach { v ->
                    val obj = JSONObject(SyncRecordSerializer.fromVaultItem(v).jsonPayload)
                    val secretPlain = CryptoEngine.decryptString(CipherPayload(v.secretEncrypted, v.secretIv), dek)
                        .getOrNull().orEmpty()
                    val totpMetaPlain = if (v.totpMetaEncrypted.isNotEmpty() && v.totpMetaIv.isNotEmpty()) {
                        CryptoEngine.decryptString(CipherPayload(v.totpMetaEncrypted, v.totpMetaIv), dek)
                            .getOrNull().orEmpty()
                    } else ""
                    val notesPlain = if (v.notesEncrypted.isNotEmpty() && v.notesIv.isNotEmpty()) {
                        CryptoEngine.decryptString(CipherPayload(v.notesEncrypted, v.notesIv), dek)
                            .getOrNull().orEmpty()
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
        }
    }

    /**
     * Transactionally and idempotently restores ALL 9 record types into [db] for [accountId],
     * preserving original IDs, trash state, metadata, checklists, TOTP settings, and debt payments.
     */
    suspend fun restoreFullDatabasePayload(
        db: LocketDatabase,
        accountId: String,
        dek: ByteArray,
        data: JSONObject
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
        val now = System.currentTimeMillis()

        db.withTransaction {
            data.optJSONArray("senders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    db.accountingDao().upsertSender(
                        BankSenderEntity(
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
                    )
                    rSenders++
                }
            }

            data.optJSONArray("bankAccounts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    db.accountingDao().upsertBankAccount(
                        BankAccountEntity(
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
                            deleted = o.optBoolean("deleted", false)
                        )
                    )
                    rAccounts++
                }
            }

            data.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    db.accountingDao().upsertCategory(
                        CategoryEntity(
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
                    )
                    rCategories++
                }
            }

            data.optJSONArray("transactions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val bankAccountId = o.optString("bankAccountId").ifBlank { "restored_default" }
                    val fp = o.optString("fingerprint").ifBlank { "RESTORED_$id" }
                    db.accountingDao().upsertTransaction(
                        BankTransactionEntity(
                            id = id,
                            accountId = accountId,
                            bankAccountId = bankAccountId,
                            bankId = o.optString("bankId", "unknown"),
                            fingerprint = fp,
                            direction = o.optString("direction", "OUT"),
                            amountRial = o.optLong("amountRial", 0L),
                            resultingBalanceRial = o.optLongOrNull("resultingBalanceRial"),
                            feeRial = o.optLong("feeRial", 0L),
                            maskedTail = o.optStringOrNull("maskedTail"),
                            occurredAt = o.optLong("occurredAt", now),
                            arrivalAt = o.optLong("arrivalAt", o.optLong("occurredAt", now)),
                            txType = o.optString("txType", "OTHER"),
                            channel = o.optString("channel", ""),
                            merchantOrCounterparty = o.optString("merchantOrCounterparty", ""),
                            categoryId = o.optStringOrNull("categoryId"),
                            suggestedCategoryId = o.optStringOrNull("suggestedCategoryId"),
                            reason = o.optString("reason", ""),
                            isInternalTransfer = o.optBoolean("isInternalTransfer", false),
                            internalTransferPairId = o.optStringOrNull("internalTransferPairId"),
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
                    )
                    rTxs++
                }
            }

            data.optJSONArray("notes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val bodyPlain = when {
                        o.has("bodyPlain") -> o.optString("bodyPlain")
                        else -> o.optString("body")
                    }
                    val enc = CryptoEngine.encryptString(bodyPlain, dek)
                    db.notebookDao().upsertNote(
                        NoteEntity(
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
                            updatedAt = o.optLong("updatedAt", now),
                            version = o.optLong("version", 1L),
                            deleted = o.optBoolean("deleted", false)
                        )
                    )
                    rNotes++
                }
            }

            data.optJSONArray("reminders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    db.notebookDao().upsertReminder(
                        ReminderEntity(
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
                    )
                    rReminders++
                }
            }

            data.optJSONArray("debts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    db.notebookDao().upsertDebt(
                        DebtEntity(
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
                    )
                    rDebts++
                }
            }

            data.optJSONArray("debtPayments")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    db.notebookDao().upsertPayment(
                        DebtPaymentEntity(
                            id = id,
                            accountId = accountId,
                            debtId = o.getString("debtId"),
                            amountRial = o.optLong("amountRial", 0L),
                            sourceKind = o.optString("sourceKind", "CASH"),
                            linkedTransactionId = o.optStringOrNull("linkedTransactionId"),
                            installmentIndex = if (o.has("installmentIndex") && !o.isNull("installmentIndex")) o.getInt("installmentIndex") else null,
                            paidAt = o.optLong("paidAt", now),
                            note = o.optString("note", ""),
                            undone = o.optBoolean("undone", false),
                            createdAt = o.optLong("createdAt", now)
                        )
                    )
                    rPayments++
                }
            }

            data.optJSONArray("vault")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val secretPlain = o.optString("secret")
                    val totpMetaPlain = o.optString("totpMetaPlain")
                    val notesPlain = o.optString("notesPlain")
                    val secEnc = CryptoEngine.encryptString(secretPlain, dek)
                    val metaEnc = if (totpMetaPlain.isNotEmpty()) CryptoEngine.encryptString(totpMetaPlain, dek) else null
                    val noteEnc = if (notesPlain.isNotEmpty()) CryptoEngine.encryptString(notesPlain, dek) else null
                    db.vaultDao().upsertItem(
                        VaultItemEntity(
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
                            updatedAt = o.optLong("updatedAt", now),
                            version = o.optLong("version", 1L),
                            deleted = o.optBoolean("deleted", false)
                        )
                    )
                    rVault++
                }
            }
        }

        return BackupRestoreSummary(
            restoredSenders = rSenders,
            restoredBankAccounts = rAccounts,
            restoredCategories = rCategories,
            restoredTransactions = rTxs,
            restoredNotes = rNotes,
            restoredReminders = rReminders,
            restoredDebts = rDebts,
            restoredDebtPayments = rPayments,
            restoredVaultItems = rVault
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
