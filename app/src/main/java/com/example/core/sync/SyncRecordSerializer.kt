package com.example.core.sync

import com.example.core.data.*
import org.json.JSONObject

/**
 * Deterministic full-record serializer for every syncable entity in Accounting, Notebook, and Vault.
 *
 * Security note:
 * - Produces structured JSON payloads solely to be encrypted via AES-256-GCM by [SyncEngine]
 *   BEFORE entering the persistent outbox or reaching any remote store.
 * - NEVER emits raw bank SMS text, OTP codes, PINs, or master keys.
 */
object SyncRecordSerializer {
    const val TYPE_BANK_SENDER = "bank_sender"
    const val TYPE_BANK_ACCOUNT = "bank_account"
    const val TYPE_BANK_TRANSACTION = "bank_transaction"
    const val TYPE_CATEGORY = "tx_category"
    const val TYPE_NOTE = "note"
    const val TYPE_REMINDER = "reminder"
    const val TYPE_DEBT = "debt"
    const val TYPE_DEBT_PAYMENT = "debt_payment"
    const val TYPE_VAULT_ITEM = "vault_item"
    const val TYPE_OTHER_ASSET = "other_asset"
    const val TYPE_SETTINGS = "settings"
    const val TYPE_CATEGORY_RULE = "category_rule"
    const val SETTINGS_RECORD_ID = "user_preferences"

    /** Canonical list of every client sync record type (must match Supabase check constraint). */
    val ALL_RECORD_TYPES: List<String> = listOf(
        TYPE_BANK_SENDER,
        TYPE_BANK_ACCOUNT,
        TYPE_BANK_TRANSACTION,
        TYPE_CATEGORY,
        TYPE_NOTE,
        TYPE_REMINDER,
        TYPE_DEBT,
        TYPE_DEBT_PAYMENT,
        TYPE_VAULT_ITEM,
        TYPE_OTHER_ASSET,
        TYPE_SETTINGS,
        TYPE_CATEGORY_RULE
    )

    fun fromSender(e: BankSenderEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_BANK_SENDER,
        recordId = e.id,
        version = e.version,
        updatedAt = e.updatedAt,
        deleted = e.deleted,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("senderAddress", e.senderAddress)
            put("bankId", e.bankId)
            put("status", e.status)
            put("autoApproved", e.autoApproved)
            e.lastBalanceRial?.let { put("lastBalanceRial", it) }
            e.lastAmountRial?.let { put("lastAmountRial", it) }
            e.lastDirection?.let { put("lastDirection", it) }
            put("lastMessageAt", e.lastMessageAt)
            put("messageCount", e.messageCount)
            e.maskedTail?.let { put("maskedTail", it) }
            put("createdAt", e.createdAt)
            put("updatedAt", e.updatedAt)
            put("version", e.version)
            put("deleted", e.deleted)
        }.toString()
    )

    fun fromBankAccount(e: BankAccountEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_BANK_ACCOUNT,
        recordId = e.id,
        version = e.version,
        updatedAt = e.updatedAt,
        deleted = e.deleted,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("bankId", e.bankId)
            put("displayName", e.displayName)
            put("maskedTail", e.maskedTail)
            put("cardNumber", if (e.deleted) "" else e.cardNumber)
            put("accountNumber", if (e.deleted) "" else e.accountNumber)
            put("iban", if (e.deleted) "" else e.iban)
            put("expiry", if (e.deleted) "" else e.expiry)
            put("cvv2", if (e.deleted) "" else e.cvv2)
            put("latestBalanceRial", e.latestBalanceRial)
            put("latestBalanceAt", e.latestBalanceAt)
            put("includeInTotal", e.includeInTotal)
            put("hidden", e.hidden)
            put("createdAt", e.createdAt)
            put("updatedAt", e.updatedAt)
            put("version", e.version)
            put("deleted", e.deleted)
        }.toString()
    )

    fun fromTransaction(e: BankTransactionEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_BANK_TRANSACTION,
        recordId = e.id,
        version = e.version,
        updatedAt = e.updatedAt,
        deleted = e.deleted,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("bankAccountId", e.bankAccountId)
            put("bankId", e.bankId)
            put("fingerprint", e.fingerprint)
            put("direction", e.direction)
            put("amountRial", e.amountRial)
            e.resultingBalanceRial?.let { put("resultingBalanceRial", it) }
            put("feeRial", e.feeRial)
            e.maskedTail?.let { put("maskedTail", it) }
            put("occurredAt", e.occurredAt)
            put("arrivalAt", e.arrivalAt)
            put("txType", e.txType)
            put("channel", e.channel)
            put("merchantOrCounterparty", e.merchantOrCounterparty)
            e.categoryId?.let { put("categoryId", it) }
            e.suggestedCategoryId?.let { put("suggestedCategoryId", it) }
            put("reason", e.reason)
            put("isInternalTransfer", e.isInternalTransfer)
            e.internalTransferPairId?.let { put("internalTransferPairId", it) }
            put("internalTransferExcluded", e.internalTransferExcluded)
            put("isAdjustment", e.isAdjustment)
            e.linkedDebtId?.let { put("linkedDebtId", it) }
            put("pendingApproval", e.pendingApproval)
            put("senderAddress", e.senderAddress)
            put("createdAt", e.createdAt)
            put("updatedAt", e.updatedAt)
            put("version", e.version)
            put("deleted", e.deleted)
        }.toString()
    )

    fun fromCategory(e: CategoryEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_CATEGORY,
        recordId = e.id,
        version = e.version,
        updatedAt = e.updatedAt,
        deleted = e.deleted,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("nameFa", e.nameFa)
            put("kind", e.kind)
            put("isDefault", e.isDefault)
            put("hidden", e.hidden)
            put("sortOrder", e.sortOrder)
            put("updatedAt", e.updatedAt)
            put("version", e.version)
            put("deleted", e.deleted)
        }.toString()
    )

    fun fromNote(e: NoteEntity, deletedOverride: Boolean = e.deleted, updatedAtOverride: Long = e.updatedAt): PlainSyncRecord =
        PlainSyncRecord(
            accountId = e.accountId,
            recordType = TYPE_NOTE,
            recordId = e.id,
            version = if (deletedOverride && !e.deleted) e.version + 1 else e.version,
            updatedAt = updatedAtOverride,
            deleted = deletedOverride,
            jsonPayload = JSONObject().apply {
                put("id", e.id)
                put("title", e.title)
                put("noteType", e.noteType)
                put("bodyEncrypted", e.bodyEncrypted)
                put("bodyIv", e.bodyIv)
                put("pinned", e.pinned)
                put("archived", e.archived)
                put("trashed", e.trashed)
                e.trashedAt?.let { put("trashedAt", it) }
                put("createdAt", e.createdAt)
                put("updatedAt", updatedAtOverride)
                put("version", if (deletedOverride && !e.deleted) e.version + 1 else e.version)
                put("deleted", deletedOverride)
            }.toString()
        )

    fun fromReminder(e: ReminderEntity, deletedOverride: Boolean = e.deleted, updatedAtOverride: Long = e.updatedAt): PlainSyncRecord =
        PlainSyncRecord(
            accountId = e.accountId,
            recordType = TYPE_REMINDER,
            recordId = e.id,
            version = if (deletedOverride && !e.deleted) e.version + 1 else e.version,
            updatedAt = updatedAtOverride,
            deleted = deletedOverride,
            jsonPayload = JSONObject().apply {
                put("id", e.id)
                put("title", e.title)
                put("reminderType", e.reminderType)
                put("notes", e.notes)
                e.amountRial?.let { put("amountRial", it) }
                e.birthYearJalali?.let { put("birthYearJalali", it) }
                put("targetJalaliYear", e.targetJalaliYear)
                put("targetJalaliMonth", e.targetJalaliMonth)
                put("targetJalaliDay", e.targetJalaliDay)
                put("anchorDay", e.anchorDay)
                put("hourOfDay", e.hourOfDay)
                put("minuteOfHour", e.minuteOfHour)
                put("recurrence", e.recurrence)
                put("customIntervalDays", e.customIntervalDays)
                put("advanceNoticeMinutes", e.advanceNoticeMinutes)
                put("nextTriggerAt", e.nextTriggerAt)
                e.snoozedUntil?.let { put("snoozedUntil", it) }
                put("completed", e.completed)
                e.linkedDebtId?.let { put("linkedDebtId", it) }
                put("createdAt", e.createdAt)
                put("updatedAt", updatedAtOverride)
                put("version", if (deletedOverride && !e.deleted) e.version + 1 else e.version)
                put("deleted", deletedOverride)
            }.toString()
        )

    fun fromDebt(e: DebtEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_DEBT,
        recordId = e.id,
        version = e.version,
        updatedAt = e.updatedAt,
        deleted = e.deleted,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("itemKind", e.itemKind)
            put("direction", e.direction)
            put("personName", e.personName)
            put("title", e.title)
            put("totalAmountRial", e.totalAmountRial)
            put("paidAmountRial", e.paidAmountRial)
            put("dueJalaliYear", e.dueJalaliYear)
            put("dueJalaliMonth", e.dueJalaliMonth)
            put("dueJalaliDay", e.dueJalaliDay)
            e.bankId?.let { put("bankId", it) }
            e.checkNumberTail?.let { put("checkNumberTail", it) }
            put("note", e.note)
            put("status", e.status)
            put("installmentScheduleJson", e.installmentScheduleJson)
            e.linkedReminderId?.let { put("linkedReminderId", it) }
            put("createdAt", e.createdAt)
            put("updatedAt", e.updatedAt)
            put("version", e.version)
            put("deleted", e.deleted)
        }.toString()
    )

    fun fromDebtPayment(e: DebtPaymentEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_DEBT_PAYMENT,
        recordId = e.id,
        version = if (e.undone) 2L else 1L,
        updatedAt = e.paidAt,
        deleted = e.undone,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("debtId", e.debtId)
            put("amountRial", e.amountRial)
            put("sourceKind", e.sourceKind)
            e.linkedTransactionId?.let { put("linkedTransactionId", it) }
            e.installmentIndex?.let { put("installmentIndex", it) }
            put("paidAt", e.paidAt)
            put("note", e.note)
            put("undone", e.undone)
            put("createdAt", e.createdAt)
        }.toString()
    )

    fun fromVaultItem(e: VaultItemEntity, deletedOverride: Boolean = e.deleted, updatedAtOverride: Long = e.updatedAt): PlainSyncRecord =
        PlainSyncRecord(
            accountId = e.accountId,
            recordType = TYPE_VAULT_ITEM,
            recordId = e.id,
            version = if (deletedOverride && !e.deleted) e.version + 1 else e.version,
            updatedAt = updatedAtOverride,
            deleted = deletedOverride,
            jsonPayload = JSONObject().apply {
                put("id", e.id)
                put("itemKind", e.itemKind)
                put("title", e.title)
                put("usernameOrLabel", e.usernameOrLabel)
                put("websiteOrApp", e.websiteOrApp)
                put("secretEncrypted", e.secretEncrypted)
                put("secretIv", e.secretIv)
                put("totpMetaEncrypted", e.totpMetaEncrypted)
                put("totpMetaIv", e.totpMetaIv)
                put("notesEncrypted", e.notesEncrypted)
                put("notesIv", e.notesIv)
                put("favorite", e.favorite)
                put("trashed", e.trashed)
                e.trashedAt?.let { put("trashedAt", it) }
                put("parentId", e.parentId)
                put("createdAt", e.createdAt)
                put("updatedAt", updatedAtOverride)
                put("version", if (deletedOverride && !e.deleted) e.version + 1 else e.version)
                put("deleted", deletedOverride)
            }.toString()
        )

    fun fromOtherAsset(e: OtherAssetEntity): PlainSyncRecord = PlainSyncRecord(
        accountId = e.accountId,
        recordType = TYPE_OTHER_ASSET,
        recordId = e.id,
        version = e.version,
        updatedAt = e.updatedAt,
        deleted = e.deleted,
        jsonPayload = JSONObject().apply {
            put("id", e.id)
            put("assetKey", e.assetKey)
            put("customName", e.customName)
            put("unitFa", e.unitFa)
            put("quantity", e.quantity)
            e.manualUnitPriceRial?.let { put("manualUnitPriceRial", it) }
            put("note", e.note)
            put("createdAt", e.createdAt)
            put("updatedAt", e.updatedAt)
            put("version", e.version)
            put("deleted", e.deleted)
        }.toString()
    )

    fun fromSettings(accountId: String, settings: LocketSettings): PlainSyncRecord = PlainSyncRecord(
        accountId = accountId,
        recordType = TYPE_SETTINGS,
        recordId = SETTINGS_RECORD_ID,
        version = settings.settingsSyncVersion.coerceAtLeast(1L),
        updatedAt = settings.settingsSyncUpdatedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
        deleted = false,
        jsonPayload = JSONObject(settings.toSyncableMap()).apply {
            put("version", settings.settingsSyncVersion.coerceAtLeast(1L))
            put("updatedAt", settings.settingsSyncUpdatedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
        }.toString()
    )

    fun fromCategoryRule(
        accountId: String,
        rule: com.example.modules.accounting.CategoryRule
    ): PlainSyncRecord {
        val ts = rule.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
        val ver = rule.version.coerceAtLeast(1L)
        return PlainSyncRecord(
            accountId = accountId,
            recordType = TYPE_CATEGORY_RULE,
            recordId = rule.id,
            version = ver,
            updatedAt = ts,
            deleted = rule.deleted,
            jsonPayload = JSONObject().apply {
                put("id", rule.id)
                put("keyword", if (rule.deleted) "" else rule.keyword.trim())
                put("categoryId", if (rule.deleted) "" else rule.categoryId.trim())
                put("enabled", if (rule.deleted) false else rule.enabled)
                put("version", ver)
                put("updatedAt", ts)
                put("deleted", rule.deleted)
            }.toString()
        )
    }
}
