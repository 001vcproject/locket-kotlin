package com.example.core.sync

import androidx.room.withTransaction
import com.example.core.data.*
import com.example.core.util.SafeLogger
import org.json.JSONObject

/**
 * Applies decrypted remote [PlainSyncRecord] items back into the encrypted local Room database
 * using deterministic conflict rules:
 * 1. Higher version always wins.
 * 2. On equal version, tombstone (deleted = true) wins so deleted records never resurrect.
 * 3. On equal version and deletion state, newer updatedAt wins; ties break deterministically by originDeviceId.
 */
class SyncRecordApplier(private val db: LocketDatabase) {

    suspend fun applyPulledRecords(records: List<PlainSyncRecord>): Int {
        var applied = 0
        for (record in records) {
            val ok = runCatching {
                db.withTransaction { applySingle(record) }
            }
                .onFailure {
                    SafeLogger.w("SyncApply", "Skipped malformed pulled record type=${record.recordType}")
                }
                .getOrDefault(false)
            if (ok) applied++
        }
        return applied
    }

    private suspend fun applySingle(record: PlainSyncRecord): Boolean {
        val o = JSONObject(record.jsonPayload)
        val accId = record.accountId
        return when (record.recordType) {
            SyncRecordSerializer.TYPE_BANK_SENDER -> {
                val existing = db.accountingDao().findSenderById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.accountingDao().upsertSender(
                    BankSenderEntity(
                        id = record.recordId,
                        accountId = accId,
                        senderAddress = o.getString("senderAddress"),
                        bankId = o.getString("bankId"),
                        status = o.getString("status"),
                        autoApproved = o.optBoolean("autoApproved", false),
                        lastBalanceRial = o.optLongOrNull("lastBalanceRial"),
                        lastAmountRial = o.optLongOrNull("lastAmountRial"),
                        lastDirection = o.optStringOrNull("lastDirection"),
                        lastMessageAt = o.optLong("lastMessageAt", 0L),
                        messageCount = o.optInt("messageCount", 0),
                        maskedTail = o.optStringOrNull("maskedTail"),
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_BANK_ACCOUNT -> {
                val existing = db.accountingDao().findBankAccountById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.accountingDao().upsertBankAccount(
                    BankAccountEntity(
                        id = record.recordId,
                        accountId = accId,
                        bankId = o.getString("bankId"),
                        displayName = o.getString("displayName"),
                        maskedTail = o.optString("maskedTail", "0000"),
                        latestBalanceRial = o.optLong("latestBalanceRial", 0L),
                        latestBalanceAt = o.optLong("latestBalanceAt", 0L),
                        includeInTotal = o.optBoolean("includeInTotal", true),
                        hidden = o.optBoolean("hidden", false),
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_BANK_TRANSACTION -> {
                val existing = db.accountingDao().findTransactionById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.accountingDao().upsertTransaction(
                    BankTransactionEntity(
                        id = record.recordId,
                        accountId = accId,
                        bankAccountId = o.getString("bankAccountId"),
                        bankId = o.getString("bankId"),
                        fingerprint = o.getString("fingerprint"),
                        direction = o.getString("direction"),
                        amountRial = o.getLong("amountRial"),
                        resultingBalanceRial = o.optLongOrNull("resultingBalanceRial"),
                        feeRial = o.optLong("feeRial", 0L),
                        maskedTail = o.optStringOrNull("maskedTail"),
                        occurredAt = o.optLong("occurredAt", record.updatedAt),
                        arrivalAt = o.optLong("arrivalAt", record.updatedAt),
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
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_CATEGORY -> {
                val existing = db.accountingDao().findCategoryById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.accountingDao().upsertCategory(
                    CategoryEntity(
                        id = record.recordId,
                        accountId = accId,
                        nameFa = o.getString("nameFa"),
                        kind = o.getString("kind"),
                        isDefault = o.optBoolean("isDefault", false),
                        hidden = o.optBoolean("hidden", false),
                        sortOrder = o.optInt("sortOrder", 0),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_NOTE -> {
                val existing = db.notebookDao().findNoteById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.notebookDao().upsertNote(
                    NoteEntity(
                        id = record.recordId,
                        accountId = accId,
                        title = o.getString("title"),
                        noteType = o.optString("noteType", "NOTE"),
                        bodyEncrypted = o.getString("bodyEncrypted"),
                        bodyIv = o.getString("bodyIv"),
                        pinned = o.optBoolean("pinned", false),
                        archived = o.optBoolean("archived", false),
                        trashed = o.optBoolean("trashed", false),
                        trashedAt = o.optLongOrNull("trashedAt"),
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_REMINDER -> {
                val existing = db.notebookDao().findReminderById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.notebookDao().upsertReminder(
                    ReminderEntity(
                        id = record.recordId,
                        accountId = accId,
                        title = o.getString("title"),
                        reminderType = o.optString("reminderType", "APPOINTMENT"),
                        notes = o.optString("notes", ""),
                        amountRial = o.optLongOrNull("amountRial"),
                        birthYearJalali = if (o.has("birthYearJalali") && !o.isNull("birthYearJalali")) o.getInt("birthYearJalali") else null,
                        targetJalaliYear = o.getInt("targetJalaliYear"),
                        targetJalaliMonth = o.getInt("targetJalaliMonth"),
                        targetJalaliDay = o.getInt("targetJalaliDay"),
                        anchorDay = o.optInt("anchorDay", o.getInt("targetJalaliDay")).let { if (it in 1..31) it else o.getInt("targetJalaliDay") },
                        hourOfDay = o.optInt("hourOfDay", 9),
                        minuteOfHour = o.optInt("minuteOfHour", 0),
                        recurrence = o.optString("recurrence", "ONCE"),
                        customIntervalDays = o.optInt("customIntervalDays", 0),
                        advanceNoticeMinutes = o.optInt("advanceNoticeMinutes", 0),
                        nextTriggerAt = o.optLong("nextTriggerAt", record.updatedAt),
                        snoozedUntil = o.optLongOrNull("snoozedUntil"),
                        completed = o.optBoolean("completed", false),
                        linkedDebtId = o.optStringOrNull("linkedDebtId"),
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_DEBT -> {
                val existing = db.notebookDao().findDebtById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.notebookDao().upsertDebt(
                    DebtEntity(
                        id = record.recordId,
                        accountId = accId,
                        itemKind = o.optString("itemKind", "DEBT"),
                        direction = o.optString("direction", "I_OWE"),
                        personName = o.getString("personName"),
                        title = o.getString("title"),
                        totalAmountRial = o.getLong("totalAmountRial"),
                        paidAmountRial = o.optLong("paidAmountRial", 0L),
                        dueJalaliYear = o.getInt("dueJalaliYear"),
                        dueJalaliMonth = o.getInt("dueJalaliMonth"),
                        dueJalaliDay = o.getInt("dueJalaliDay"),
                        bankId = o.optStringOrNull("bankId"),
                        checkNumberTail = o.optStringOrNull("checkNumberTail"),
                        note = o.optString("note", ""),
                        status = o.optString("status", "OPEN"),
                        installmentScheduleJson = o.optString("installmentScheduleJson", "[]"),
                        linkedReminderId = o.optStringOrNull("linkedReminderId"),
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_DEBT_PAYMENT -> {
                val existing = db.notebookDao().findPaymentById(record.recordId)
                val existingVersion = existing?.let { if (it.undone) 2L else 1L }
                if (!shouldAccept(existingVersion, existing?.undone, existing?.paidAt, record)) return false
                db.notebookDao().upsertPayment(
                    DebtPaymentEntity(
                        id = record.recordId,
                        accountId = accId,
                        debtId = o.getString("debtId"),
                        amountRial = o.getLong("amountRial"),
                        sourceKind = o.optString("sourceKind", "CASH"),
                        linkedTransactionId = o.optStringOrNull("linkedTransactionId"),
                        installmentIndex = if (o.has("installmentIndex") && !o.isNull("installmentIndex")) o.getInt("installmentIndex") else null,
                        paidAt = o.optLong("paidAt", record.updatedAt),
                        note = o.optString("note", ""),
                        undone = o.optBoolean("undone", record.deleted),
                        createdAt = o.optLong("createdAt", record.updatedAt)
                    )
                )
                true
            }
            SyncRecordSerializer.TYPE_VAULT_ITEM -> {
                val existing = db.vaultDao().findById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.vaultDao().upsertItem(
                    VaultItemEntity(
                        id = record.recordId,
                        accountId = accId,
                        itemKind = o.optString("itemKind", "LOGIN"),
                        title = o.getString("title"),
                        usernameOrLabel = o.optString("usernameOrLabel", ""),
                        websiteOrApp = o.optString("websiteOrApp", ""),
                        secretEncrypted = o.getString("secretEncrypted"),
                        secretIv = o.getString("secretIv"),
                        totpMetaEncrypted = o.optString("totpMetaEncrypted", ""),
                        totpMetaIv = o.optString("totpMetaIv", ""),
                        notesEncrypted = o.optString("notesEncrypted", ""),
                        notesIv = o.optString("notesIv", ""),
                        favorite = o.optBoolean("favorite", false),
                        trashed = o.optBoolean("trashed", false),
                        trashedAt = o.optLongOrNull("trashedAt"),
                        createdAt = o.optLong("createdAt", record.updatedAt),
                        updatedAt = record.updatedAt,
                        version = record.version,
                        deleted = record.deleted
                    )
                )
                true
            }
            else -> false
        }
    }

    companion object {
        fun shouldAccept(
            existingVersion: Long?,
            existingDeleted: Boolean?,
            existingUpdatedAt: Long?,
            incoming: PlainSyncRecord,
            existingOriginDeviceId: String = ""
        ): Boolean {
            if (existingVersion == null) return true
            if (incoming.version > existingVersion) return true
            if (incoming.version < existingVersion) return false
            // Equal version: tombstone (deleted) always wins and never resurrects
            if (incoming.deleted && existingDeleted == false) return true
            if (!incoming.deleted && existingDeleted == true) return false
            val existingTs = existingUpdatedAt ?: 0L
            if (incoming.updatedAt != existingTs) return incoming.updatedAt > existingTs
            // M-04: identical version, tombstone state and timestamp with an
            // unknown local origin is the same record re-delivered by the
            // overlap pull window — applying it again could overwrite a
            // same-version local edit, so it is a no-op. When the caller
            // does know the local origin, keep the deterministic tie-break.
            if (existingOriginDeviceId.isEmpty()) return false
            return incoming.originDeviceId > existingOriginDeviceId
        }

        private fun JSONObject.optLongOrNull(key: String): Long? =
            if (has(key) && !isNull(key)) optLong(key) else null

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null
    }
}
