package com.example.core.sync

import androidx.room.withTransaction
import com.example.core.data.*
import com.example.core.util.PersianFormat
import com.example.core.util.SafeLogger
import com.example.modules.notebook.ReminderScheduler
import org.json.JSONObject

/**
 * Applies decrypted remote [PlainSyncRecord] items back into the encrypted local Room database
 * using deterministic conflict rules:
 * 1. Higher version always wins.
 * 2. On equal version, tombstone (deleted = true) wins so deleted records never resurrect.
 * 3. On equal version and deletion state, newer updatedAt wins; ties break deterministically by originDeviceId.
 */
class SyncRecordApplier(
    private val db: LocketDatabase,
    private val reminderScheduler: ReminderScheduler? = null,
    private val settingsStore: AppSettingsStore? = null
) {

    /** Outcome of atomically applying a pulled page and committing the sync cursor (C-03). */
    data class PageApplyResult(
        val appliedCount: Int,
        val succeededSeqs: Set<Long>,
        val failedRecords: List<QuarantinedRecord>,
        val fatalError: Throwable? = null
    )

    suspend fun applyPulledRecords(records: List<PlainSyncRecord>): Int {
        // Apply parent records before dependents so bank accounts exist before
        // their transactions are mapped onto canonical IDs inside the same batch.
        val ordered = records.sortedBy { typeApplyOrder(it.recordType) }
        var applied = 0
        val appliedReminders = mutableListOf<ReminderEntity>()
        for (record in ordered) {
            var reminderToNotify: ReminderEntity? = null
            val ok = runCatching {
                db.withTransaction { applySingle(record) { reminderToNotify = it } }
            }
                .onFailure {
                    SafeLogger.w("SyncApply", "Skipped malformed pulled record type=${record.recordType}")
                }
                .getOrDefault(false)
            if (ok) {
                applied++
                reminderToNotify?.let { appliedReminders.add(it) }
            }
        }
        dispatchReminderSchedules(appliedReminders)
        return applied
    }

    /**
     * C-03: Applies an entire pulled page and persists the updated `sync_meta`
     * cursor inside a SINGLE SQLite transaction. If the process dies or the
     * transaction fails mid-pull, neither partial records nor the cursor advance
     * are committed, so no record can ever be lost silently.
     *
     * Records whose payload fails to apply are excluded from [succeededSeqs],
     * quarantined visibly, and never advance the committed cursor past their seq.
     */
    suspend fun applyPageAndCommitCursor(
        accountId: String,
        items: List<Pair<Long, PlainSyncRecord>>,
        previousSeqCursor: Long,
        previousWatermark: Long,
        previousSeenSeqs: Set<Long>,
        minDecryptFailedSeq: Long?,
        nowMillis: Long = System.currentTimeMillis()
    ): PageApplyResult {
        val ordered = items.sortedBy { typeApplyOrder(it.second.recordType) }
        val succeededSeqs = mutableSetOf<Long>()
        val failedRecords = mutableListOf<QuarantinedRecord>()
        var minFailedSeq: Long? = minDecryptFailedSeq
        var appliedCount = 0
        var maxWatermark = previousWatermark
        var maxAppliedSeq = previousSeqCursor

        val appliedReminders = mutableListOf<ReminderEntity>()

        return try {
            db.withTransaction {
                for ((seq, record) in ordered) {
                    var reminderToNotify: ReminderEntity? = null
                    val ok = try {
                        applySingle(record) { reminderToNotify = it }
                        true
                    } catch (t: Throwable) {
                        SafeLogger.w("SyncApply", "Failed pulled record type=${record.recordType}")
                        failedRecords.add(
                            QuarantinedRecord(
                                recordType = record.recordType,
                                recordId = record.recordId,
                                reasonFa = "اعمال رکورد دریافت‌شده ناموفق بود و برای تلاش مجدد نگه داشته شد.",
                                timestamp = nowMillis
                            )
                        )
                        if (seq > 0L) {
                            minFailedSeq = minFailedSeq?.let { minOf(it, seq) } ?: seq
                        }
                        false
                    }
                    if (ok) {
                        appliedCount++
                        reminderToNotify?.let { appliedReminders.add(it) }
                        if (seq > 0L) {
                            succeededSeqs.add(seq)
                            if (seq > maxAppliedSeq) maxAppliedSeq = seq
                        }
                        if (record.updatedAt > maxWatermark) maxWatermark = record.updatedAt
                    }
                }
                val committedSeq = minFailedSeq?.let { minOf(maxAppliedSeq, (it - 1L).coerceAtLeast(previousSeqCursor)) }
                    ?: maxAppliedSeq
                val windowStart = SyncEngine.pullStartSeq(committedSeq)
                val nextSeen = (previousSeenSeqs + succeededSeqs).filter { it > windowStart }.toSet()
                db.syncDao().upsertMeta(
                    SyncMetaEntity(
                        accountId = accountId,
                        lastPulledAt = maxWatermark,
                        lastPulledSeq = committedSeq,
                        recentPulledSeqs = nextSeen.sorted().joinToString(",")
                    )
                )
            }
            // H-09: schedule or cancel OS alarms strictly AFTER the transaction commits.
            dispatchReminderSchedules(appliedReminders)
            PageApplyResult(appliedCount, succeededSeqs, failedRecords)
        } catch (t: Throwable) {
            SafeLogger.w("SyncApply", "Atomic page transaction aborted: ${t.javaClass.simpleName}")
            PageApplyResult(0, emptySet(), failedRecords, fatalError = t)
        }
    }

    private fun mergeDetail(incoming: String, local: String, preferIncoming: Boolean): String =
        if (preferIncoming) incoming.ifBlank { local } else local.ifBlank { incoming }

    private fun dispatchReminderSchedules(reminders: List<ReminderEntity>) {
        val scheduler = reminderScheduler ?: return
        for (reminder in reminders) {
            runCatching {
                if (reminder.deleted || reminder.completed) {
                    scheduler.cancel(reminder.id)
                } else {
                    scheduler.schedule(reminder)
                }
            }.onFailure {
                SafeLogger.w("SyncApply", "Failed to update alarm for reminder=${reminder.id}")
            }
        }
    }

    private suspend fun applySingle(
        record: PlainSyncRecord,
        onReminderApplied: ((ReminderEntity) -> Unit)? = null
    ): Boolean {
        val o = JSONObject(record.jsonPayload)
        val accId = record.accountId
        return when (record.recordType) {
            SyncRecordSerializer.TYPE_BANK_SENDER -> {
                val senderAddress = o.getString("senderAddress")
                val incomingCreatedAt = o.optLong("createdAt", record.updatedAt)
                // Fallback identity is (canonical address, bank): a shared
                // bulk number holds one sender record per bank, and address
                // spellings vary between devices.
                val existing = db.accountingDao().findSenderById(record.recordId)
                    ?: if (!record.deleted) {
                        db.accountingDao().getSendersIncludingDeleted(accId).firstOrNull {
                            !it.deleted &&
                                it.bankId == o.getString("bankId") &&
                                PersianFormat.canonicalSenderAddress(it.senderAddress) ==
                                PersianFormat.canonicalSenderAddress(senderAddress)
                        }
                    } else null
                if (existing == null) {
                    // Prevent INSERT OR REPLACE on unique (accountId, senderAddress, bankId)
                    // from silently deleting a live canonical sender under a different recordId.
                    if (record.deleted) {
                        val hasLiveSameKey = db.accountingDao().getSendersIncludingDeleted(accId).any {
                            !it.deleted &&
                                it.bankId == o.getString("bankId") &&
                                (it.senderAddress == senderAddress ||
                                    PersianFormat.canonicalSenderAddress(it.senderAddress) ==
                                    PersianFormat.canonicalSenderAddress(senderAddress))
                        }
                        if (hasLiveSameKey) return false
                    }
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

                // Never let a tombstone for a different duplicate recordId match and
                // delete this device's live canonical account via (bankId, maskedTail).
                val existing = db.accountingDao().findBankAccountById(record.recordId)
                    ?: if (!record.deleted) {
                        db.accountingDao().findBankAccountByKey(accId, bankId, maskedTail)
                            ?.takeIf { !it.deleted }
                    } else null

                if (existing == null) {
                    // Prevent INSERT OR REPLACE on unique (accountId, bankId, maskedTail)
                    // from silently deleting a live canonical account under a different recordId.
                    if (record.deleted) {
                        val liveSameKey = db.accountingDao().findBankAccountByKey(accId, bankId, maskedTail)
                            ?.takeIf { !it.deleted }
                        if (liveSameKey != null) return false
                    }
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
                            deleted = record.deleted,
                            cardNumber = o.optString("cardNumber", ""),
                            accountNumber = o.optString("accountNumber", ""),
                            iban = o.optString("iban", ""),
                            expiry = o.optString("expiry", ""),
                            cvv2 = o.optString("cvv2", "")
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
                    deleted = if (acceptIncoming) record.deleted else existing.deleted,
                    // A blank value never erases details: balance updates on a device that
                    // does not have them yet would otherwise wipe them.
                    cardNumber = mergeDetail(o.optString("cardNumber", ""), existing.cardNumber, acceptIncoming),
                    accountNumber = mergeDetail(o.optString("accountNumber", ""), existing.accountNumber, acceptIncoming),
                    iban = mergeDetail(o.optString("iban", ""), existing.iban, acceptIncoming),
                    expiry = mergeDetail(o.optString("expiry", ""), existing.expiry, acceptIncoming),
                    cvv2 = mergeDetail(o.optString("cvv2", ""), existing.cvv2, acceptIncoming)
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
                val entity = ReminderEntity(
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
                db.notebookDao().upsertReminder(entity)
                onReminderApplied?.invoke(entity)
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
                // H-06: recompute paid total & status from active payment rows so
                // concurrent payments from two phones never overwrite each other.
                reconcileDebtFromPayments(record.recordId)
                true
            }
            SyncRecordSerializer.TYPE_DEBT_PAYMENT -> {
                val existing = db.notebookDao().findPaymentById(record.recordId)
                val existingVersion = existing?.let { if (it.undone) 2L else 1L }
                if (!shouldAccept(existingVersion, existing?.undone, existing?.paidAt, record)) return false
                val debtId = o.getString("debtId")
                db.notebookDao().upsertPayment(
                    DebtPaymentEntity(
                        id = record.recordId,
                        accountId = accId,
                        debtId = debtId,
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
                // H-06: keep parent debt's paid sum & status consistent with union of payments.
                reconcileDebtFromPayments(debtId)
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
                        deleted = record.deleted,
                        // A payload from a pre-hierarchy app version has no
                        // parentId field at all; defaulting to "" would wipe
                        // the hierarchy placement on this device. Only an
                        // explicitly present parentId may move the item.
                        parentId = if (o.has("parentId")) {
                            o.optString("parentId", "")
                        } else {
                            existing?.parentId ?: ""
                        }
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
            SyncRecordSerializer.TYPE_SETTINGS -> {
                val store = settingsStore ?: return true
                val cur = store.settings.value
                if (!shouldAccept(cur.settingsSyncVersion, false, cur.settingsSyncUpdatedAt, record)) {
                    return false
                }
                if (record.deleted) return false
                store.update { s ->
                    s.copy(
                        hideAmounts = o.optBoolean("hideAmounts", s.hideAmounts),
                        autoCategorySuggestions = o.optBoolean("autoCategorySuggestions", s.autoCategorySuggestions),
                        detectInternalTransfers = o.optBoolean("detectInternalTransfers", s.detectInternalTransfers),
                        silentTransactionNotifications = o.optBoolean("silentTransactionNotifications", s.silentTransactionNotifications),
                        quietHoursEnabled = o.optBoolean("quietHoursEnabled", s.quietHoursEnabled),
                        quietHoursStartHour = o.optInt("quietHoursStartHour", s.quietHoursStartHour).coerceIn(0, 23),
                        quietHoursEndHour = o.optInt("quietHoursEndHour", s.quietHoursEndHour).coerceIn(0, 23),
                        themeMode = AppThemeMode.fromId(o.optString("themeMode", s.themeMode.id)) ?: s.themeMode,
                        settingsSyncVersion = maxOf(s.settingsSyncVersion, record.version),
                        settingsSyncUpdatedAt = maxOf(s.settingsSyncUpdatedAt, record.updatedAt)
                    )
                }
                true
            }
            SyncRecordSerializer.TYPE_CATEGORY_RULE -> {
                val store = settingsStore ?: return true
                val cur = store.settings.value
                val allRules = com.example.modules.accounting.CategoryRuleStore.parseAll(cur.categoryRulesJson)
                val existing = allRules.firstOrNull { it.id == record.recordId }
                if (!shouldAccept(existing?.version, existing?.deleted, existing?.updatedAt, record)) {
                    return false
                }
                val incoming = com.example.modules.accounting.CategoryRule(
                    id = record.recordId,
                    keyword = if (record.deleted) "" else o.optString("keyword").trim(),
                    categoryId = if (record.deleted) "" else o.optString("categoryId").trim(),
                    enabled = if (record.deleted) false else o.optBoolean("enabled", true),
                    version = record.version,
                    updatedAt = record.updatedAt,
                    deleted = record.deleted
                )
                if (!incoming.deleted && (incoming.keyword.isEmpty() || incoming.categoryId.isEmpty())) {
                    return false
                }
                val merged = com.example.modules.accounting.CategoryRuleStore.mergeRule(allRules, incoming)
                store.update { s ->
                    s.copy(categoryRulesJson = com.example.modules.accounting.CategoryRuleStore.encode(merged))
                }
                true
            }
            // Unknown type must NOT return false-as-applied: the page
            // applier counts a non-throwing record as succeeded and would
            // advance the cursor past it, silently dropping data written
            // by a newer app version. Throwing routes it to quarantine
            // with the cursor clamped before its seq.
            else -> throw IllegalArgumentException(
                "Unknown sync record type: ${record.recordType}"
            )
        }
    }

    /**
     * H-06: Recomputes [DebtEntity.paidAmountRial] and status from all active
     * (non-undone) [DebtPaymentEntity] rows so concurrent payments arriving
     * from multiple devices converge to their union instead of last-write-wins.
     */
    private suspend fun reconcileDebtFromPayments(debtId: String) {
        val debt = db.notebookDao().findDebtById(debtId) ?: return
        val allPayments = db.notebookDao().getAllPaymentsForDebt(debtId)
        if (allPayments.isEmpty()) return
        val activePaid = allPayments.filter { !it.undone }.sumOf { it.amountRial }
        val newStatus = when {
            debt.itemKind == "CHECK" && debt.status in setOf("RETURNED", "BOUNCED") -> debt.status
            activePaid >= debt.totalAmountRial -> if (debt.itemKind == "CHECK") "CLEARED" else "SETTLED"
            debt.status in setOf("SETTLED", "CLEARED") -> if (debt.itemKind == "CHECK") "PENDING" else "OPEN"
            else -> debt.status
        }
        if (debt.paidAmountRial != activePaid || debt.status != newStatus) {
            db.notebookDao().upsertDebt(
                debt.copy(paidAmountRial = activePaid, status = newStatus)
            )
        }
    }

    /**
     * C-02: Builds bumped re-enqueue records for rows whose push was rejected
     * as [com.example.core.account.PushRowResult.Superseded]. After the pull
     * phase applies/merges the remote record, re-enqueueing local state with
     * `version = max(local, remote) + 1` converges both devices cleanly.
     */
    suspend fun buildSupersededRequeueRecords(
        accountId: String,
        superseded: List<com.example.core.account.EncryptedEnvelope>,
        remoteRecords: List<PlainSyncRecord>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<PlainSyncRecord> = db.withTransaction {
        val remoteByKey = remoteRecords.associateBy { "${it.recordType}|${it.recordId}" }
        val out = mutableListOf<PlainSyncRecord>()
        for (env in superseded) {
            val remoteVersion = remoteByKey["${env.recordType}|${env.recordId}"]?.version ?: env.version
            val nextVersion = maxOf(env.version, remoteVersion) + 1L
            val rec: PlainSyncRecord? = when (env.recordType) {
                SyncRecordSerializer.TYPE_NOTE ->
                    db.notebookDao().findNoteById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.notebookDao().upsertNote(bumped)
                        SyncRecordSerializer.fromNote(bumped)
                    }
                SyncRecordSerializer.TYPE_REMINDER ->
                    db.notebookDao().findReminderById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.notebookDao().upsertReminder(bumped)
                        SyncRecordSerializer.fromReminder(bumped)
                    }
                SyncRecordSerializer.TYPE_DEBT ->
                    db.notebookDao().findDebtById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.notebookDao().upsertDebt(bumped)
                        SyncRecordSerializer.fromDebt(bumped)
                    }
                SyncRecordSerializer.TYPE_VAULT_ITEM ->
                    db.vaultDao().findById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.vaultDao().upsertItem(bumped)
                        SyncRecordSerializer.fromVaultItem(bumped)
                    }
                SyncRecordSerializer.TYPE_OTHER_ASSET ->
                    db.assetsDao().findOtherAssetById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.assetsDao().upsertOtherAsset(bumped)
                        SyncRecordSerializer.fromOtherAsset(bumped)
                    }
                SyncRecordSerializer.TYPE_BANK_ACCOUNT ->
                    db.accountingDao().findBankAccountById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.accountingDao().upsertBankAccount(bumped)
                        SyncRecordSerializer.fromBankAccount(bumped)
                    }
                SyncRecordSerializer.TYPE_BANK_SENDER ->
                    db.accountingDao().findSenderById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.accountingDao().upsertSender(bumped)
                        SyncRecordSerializer.fromSender(bumped)
                    }
                SyncRecordSerializer.TYPE_BANK_TRANSACTION ->
                    db.accountingDao().findTransactionById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.accountingDao().upsertTransaction(bumped)
                        SyncRecordSerializer.fromTransaction(bumped)
                    }
                SyncRecordSerializer.TYPE_CATEGORY ->
                    db.accountingDao().findCategoryById(env.recordId)?.let {
                        val bumped = it.copy(version = nextVersion, updatedAt = maxOf(it.updatedAt, nowMillis))
                        db.accountingDao().upsertCategory(bumped)
                        SyncRecordSerializer.fromCategory(bumped)
                    }
                SyncRecordSerializer.TYPE_SETTINGS ->
                    settingsStore?.let { store ->
                        var updated: LocketSettings? = null
                        store.update { cur ->
                            cur.copy(
                                settingsSyncVersion = nextVersion,
                                settingsSyncUpdatedAt = maxOf(cur.settingsSyncUpdatedAt, nowMillis)
                            ).also { updated = it }
                        }
                        updated?.let { SyncRecordSerializer.fromSettings(accountId, it) }
                    }
                SyncRecordSerializer.TYPE_CATEGORY_RULE ->
                    settingsStore?.let { store ->
                        var bumpedRule: com.example.modules.accounting.CategoryRule? = null
                        store.update { cur ->
                            val allRules = com.example.modules.accounting.CategoryRuleStore.parseAll(cur.categoryRulesJson)
                            val target = allRules.firstOrNull { it.id == env.recordId } ?: return@update cur
                            val bumped = target.copy(
                                version = nextVersion,
                                updatedAt = maxOf(target.updatedAt, nowMillis)
                            )
                            bumpedRule = bumped
                            val nextList = allRules.map { if (it.id == target.id) bumped else it }
                            cur.copy(categoryRulesJson = com.example.modules.accounting.CategoryRuleStore.encode(nextList))
                        }
                        bumpedRule?.let { SyncRecordSerializer.fromCategoryRule(accountId, it) }
                    }
                else -> null
            }
            if (rec != null && rec.accountId == accountId) out.add(rec)
        }
        out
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
            SyncRecordSerializer.TYPE_SETTINGS -> 10
            SyncRecordSerializer.TYPE_CATEGORY_RULE -> 11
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
