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
        // Apply parent records before dependents so bank accounts exist before
        // their transactions are mapped onto canonical IDs inside the same batch.
        val ordered = records.sortedBy { typeApplyOrder(it.recordType) }
        var applied = 0
        for (record in ordered) {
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
                val senderAddress = o.getString("senderAddress")
                val incomingCreatedAt = o.optLong("createdAt", record.updatedAt)
                val existing = db.accountingDao().findSenderById(record.recordId)
                    ?: db.accountingDao().findSender(accId, senderAddress)
                if (existing == null) {
                    db.accountingDao().upsertSender(
                        BankSenderEntity(
                            id = record.recordId,
                            accountId = accId,
                            senderAddress = senderAddress,
                            bankId = o.getString("bankId"),
                            status = o.getString("status"),
                            autoApproved = o.optBoolean("autoApproved", false),
                            lastBalanceRial = o.optLongOrNull("lastBalanceRial"),
                            lastAmountRial = o.optLongOrNull("lastAmountRial"),
                            lastDirection = o.optStringOrNull("lastDirection"),
                            lastMessageAt = o.optLong("lastMessageAt", 0L),
                            messageCount = o.optInt("messageCount", 0),
                            maskedTail = o.optStringOrNull("maskedTail"),
                            createdAt = incomingCreatedAt,
                            updatedAt = record.updatedAt,
                            version = record.version,
                            deleted = record.deleted
                        )
                    )
                    return true
                }
                val acceptIncoming = shouldAccept(existing.version, existing.deleted, existing.updatedAt, record)
                val incomingLastMsg = o.optLong("lastMessageAt", 0L)
                val incomingMsgCount = o.optInt("messageCount", 0)
                val hasNewerTelemetry = incomingLastMsg > existing.lastMessageAt ||
                    incomingMsgCount > existing.messageCount
                if (!acceptIncoming && !hasNewerTelemetry && existing.id == record.recordId) return false

                val keeperId = pickCanonicalId(existing.id, existing.createdAt, record.recordId, incomingCreatedAt)
                val keeperCreatedAt = minOf(existing.createdAt, incomingCreatedAt)
                val winnerIsIncoming = acceptIncoming
                val useIncomingTelemetry = incomingLastMsg >= existing.lastMessageAt
                val merged = BankSenderEntity(
                    id = keeperId,
                    accountId = accId,
                    senderAddress = senderAddress,
                    bankId = if (winnerIsIncoming) o.getString("bankId") else existing.bankId,
                    status = if (winnerIsIncoming) o.getString("status") else existing.status,
                    autoApproved = if (winnerIsIncoming) o.optBoolean("autoApproved", false) else existing.autoApproved,
                    lastBalanceRial = if (useIncomingTelemetry) o.optLongOrNull("lastBalanceRial") ?: existing.lastBalanceRial else existing.lastBalanceRial ?: o.optLongOrNull("lastBalanceRial"),
                    lastAmountRial = if (useIncomingTelemetry) o.optLongOrNull("lastAmountRial") ?: existing.lastAmountRial else existing.lastAmountRial ?: o.optLongOrNull("lastAmountRial"),
                    lastDirection = if (useIncomingTelemetry) o.optStringOrNull("lastDirection") ?: existing.lastDirection else existing.lastDirection ?: o.optStringOrNull("lastDirection"),
                    lastMessageAt = maxOf(existing.lastMessageAt, incomingLastMsg),
                    messageCount = maxOf(existing.messageCount, incomingMsgCount),
                    maskedTail = (if (winnerIsIncoming) o.optStringOrNull("maskedTail") else existing.maskedTail)
                        ?: existing.maskedTail ?: o.optStringOrNull("maskedTail"),
                    createdAt = keeperCreatedAt,
                    updatedAt = maxOf(existing.updatedAt, record.updatedAt),
                    version = maxOf(existing.version, record.version),
                    deleted = if (winnerIsIncoming) record.deleted else existing.deleted
                )
                if (existing.id != keeperId) {
                    db.accountingDao().deleteSenderById(existing.id)
                }
                db.accountingDao().upsertSender(merged)
                true
            }
            SyncRecordSerializer.TYPE_BANK_ACCOUNT -> {
                val bankId = o.getString("bankId")
                val maskedTail = o.optString("maskedTail", "0000")
                val incomingCreatedAt = o.optLong("createdAt", record.updatedAt)
                val incomingBalanceRial = o.optLong("latestBalanceRial", 0L)
                val incomingBalanceAt = o.optLong("latestBalanceAt", 0L)

                val existing = db.accountingDao().findBankAccountById(record.recordId)
                    ?: db.accountingDao().findBankAccountByKey(accId, bankId, maskedTail)

                if (existing == null) {
                    db.accountingDao().upsertBankAccount(
                        BankAccountEntity(
                            id = record.recordId,
                            accountId = accId,
                            bankId = bankId,
                            displayName = o.getString("displayName"),
                            maskedTail = maskedTail,
                            latestBalanceRial = incomingBalanceRial,
                            latestBalanceAt = incomingBalanceAt,
                            includeInTotal = o.optBoolean("includeInTotal", true),
                            hidden = o.optBoolean("hidden", false),
                            createdAt = incomingCreatedAt,
                            updatedAt = record.updatedAt,
                            version = record.version,
                            deleted = record.deleted
                        )
                    )
                    return true
                }

                // Exact re-delivery under the same ID with no newer balance is a strict no-op.
                val acceptIncoming = shouldAccept(existing.version, existing.deleted, existing.updatedAt, record)
                val hasNewerBalance = !existing.deleted && !record.deleted && incomingBalanceAt > existing.latestBalanceAt
                val needsCanonicalSwap = existing.id != record.recordId &&
                    pickCanonicalId(existing.id, existing.createdAt, record.recordId, incomingCreatedAt) != existing.id
                if (!acceptIncoming && !hasNewerBalance && !needsCanonicalSwap) return false

                // Deterministic canonical ID so both phones converge to the exact same row ID
                // while preserving the union of transactions and never orphaning history.
                val keeperId = pickCanonicalId(existing.id, existing.createdAt, record.recordId, incomingCreatedAt)
                val losingId = if (keeperId == existing.id) record.recordId else existing.id
                val useIncomingBalance = incomingBalanceAt > existing.latestBalanceAt ||
                    (incomingBalanceAt == existing.latestBalanceAt && acceptIncoming)
                val merged = BankAccountEntity(
                    id = keeperId,
                    accountId = accId,
                    bankId = bankId,
                    displayName = if (acceptIncoming) o.getString("displayName") else existing.displayName,
                    maskedTail = maskedTail,
                    latestBalanceRial = if (useIncomingBalance) incomingBalanceRial else existing.latestBalanceRial,
                    latestBalanceAt = maxOf(existing.latestBalanceAt, incomingBalanceAt),
                    includeInTotal = if (acceptIncoming) o.optBoolean("includeInTotal", true) else existing.includeInTotal,
                    hidden = if (acceptIncoming) o.optBoolean("hidden", false) else existing.hidden,
                    createdAt = minOf(existing.createdAt, incomingCreatedAt),
                    updatedAt = maxOf(existing.updatedAt, record.updatedAt),
                    version = maxOf(existing.version, record.version),
                    deleted = if (acceptIncoming) record.deleted else existing.deleted
                )
                // Re-point any transactions/discrepancies referencing the losing ID BEFORE deleting it.
                if (losingId != keeperId) {
                    db.accountingDao().reassignTransactions(accId, losingId, keeperId, bankId)
                    db.accountingDao().reassignDiscrepancies(accId, losingId, keeperId)
                }
                if (existing.id != keeperId) {
                    db.accountingDao().deleteBankAccountById(existing.id)
                }
                db.accountingDao().upsertBankAccount(merged)
                true
            }
            SyncRecordSerializer.TYPE_BANK_TRANSACTION -> {
                val fingerprint = o.getString("fingerprint")
                val bankId = o.getString("bankId")
                val maskedTail = o.optStringOrNull("maskedTail")
                val incomingCreatedAt = o.optLong("createdAt", record.updatedAt)
                val incomingBankAccountId = o.getString("bankAccountId")

                // Map onto the canonical local bank account matching (accountId, bankId, maskedTail)
                // so transactions from a second phone attach cleanly even if local UUIDs differed.
                val canonicalBankAccountId = db.accountingDao()
                    .findBankAccountByKey(accId, bankId, maskedTail ?: "0000")?.id
                    ?: incomingBankAccountId

                val existing = db.accountingDao().findTransactionById(record.recordId)
                    ?: db.accountingDao().findTransactionByFingerprint(accId, fingerprint)

                if (existing != null) {
                    val acceptIncoming = shouldAccept(existing.version, existing.deleted, existing.updatedAt, record)
                    val needsAccountRemap = existing.bankAccountId != canonicalBankAccountId &&
                        db.accountingDao().findBankAccountById(canonicalBankAccountId) != null
                    if (!acceptIncoming && !needsAccountRemap) return false

                    val keeperId = pickCanonicalId(existing.id, existing.createdAt, record.recordId, incomingCreatedAt)
                    val merged = if (acceptIncoming) {
                        BankTransactionEntity(
                            id = keeperId,
                            accountId = accId,
                            bankAccountId = canonicalBankAccountId,
                            bankId = bankId,
                            fingerprint = fingerprint,
                            direction = o.getString("direction"),
                            amountRial = o.getLong("amountRial"),
                            resultingBalanceRial = o.optLongOrNull("resultingBalanceRial"),
                            feeRial = o.optLong("feeRial", 0L),
                            maskedTail = maskedTail,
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
                            createdAt = minOf(existing.createdAt, incomingCreatedAt),
                            updatedAt = maxOf(existing.updatedAt, record.updatedAt),
                            version = maxOf(existing.version, record.version),
                            deleted = record.deleted
                        )
                    } else {
                        existing.copy(bankAccountId = canonicalBankAccountId)
                    }
                    if (existing.id != keeperId) {
                        db.accountingDao().deleteTransactionById(existing.id)
                    }
                    db.accountingDao().upsertTransaction(merged)
                    return true
                }

                db.accountingDao().upsertTransaction(
                    BankTransactionEntity(
                        id = record.recordId,
                        accountId = accId,
                        bankAccountId = canonicalBankAccountId,
                        bankId = bankId,
                        fingerprint = fingerprint,
                        direction = o.getString("direction"),
                        amountRial = o.getLong("amountRial"),
                        resultingBalanceRial = o.optLongOrNull("resultingBalanceRial"),
                        feeRial = o.optLong("feeRial", 0L),
                        maskedTail = maskedTail,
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
                        createdAt = incomingCreatedAt,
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
            SyncRecordSerializer.TYPE_OTHER_ASSET -> {
                val existing = db.assetsDao().findOtherAssetById(record.recordId)
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) return false
                db.assetsDao().upsertOtherAsset(
                    OtherAssetEntity(
                        id = record.recordId,
                        accountId = accId,
                        assetKey = o.getString("assetKey"),
                        customName = o.optString("customName", ""),
                        unitFa = o.optString("unitFa", "عدد"),
                        quantity = o.optDouble("quantity", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        manualUnitPriceRial = o.optLongOrNull("manualUnitPriceRial"),
                        note = o.optString("note", ""),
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
        internal fun pickCanonicalId(
            existingId: String,
            existingCreatedAt: Long,
            incomingId: String,
            incomingCreatedAt: Long
        ): String = when {
            existingId == incomingId -> existingId
            existingCreatedAt < incomingCreatedAt -> existingId
            incomingCreatedAt < existingCreatedAt -> incomingId
            existingId <= incomingId -> existingId
            else -> incomingId
        }

        private fun typeApplyOrder(recordType: String): Int = when (recordType) {
            SyncRecordSerializer.TYPE_BANK_SENDER -> 0
            SyncRecordSerializer.TYPE_CATEGORY -> 1
            SyncRecordSerializer.TYPE_BANK_ACCOUNT -> 2
            SyncRecordSerializer.TYPE_BANK_TRANSACTION -> 3
            SyncRecordSerializer.TYPE_OTHER_ASSET -> 4
            SyncRecordSerializer.TYPE_DEBT -> 5
            SyncRecordSerializer.TYPE_DEBT_PAYMENT -> 6
            SyncRecordSerializer.TYPE_REMINDER -> 7
            SyncRecordSerializer.TYPE_NOTE -> 8
            SyncRecordSerializer.TYPE_VAULT_ITEM -> 9
            else -> 99
        }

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
