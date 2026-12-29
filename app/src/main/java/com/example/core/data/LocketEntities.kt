package com.example.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Approved/Pending/Rejected SMS sender belonging to one account.
 * Unique per (account, address, bank): shared bulk numbers carry several
 * banks, and each bank on the number is approved/rejected separately.
 */
@Entity(
    tableName = "bank_senders",
    indices = [Index(value = ["accountId", "senderAddress", "bankId"], unique = true)]
)
data class BankSenderEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val senderAddress: String,
    val bankId: String,
    val status: String, // PENDING, APPROVED, REJECTED
    val autoApproved: Boolean = false,
    val lastBalanceRial: Long? = null,
    val lastAmountRial: Long? = null,
    val lastDirection: String? = null, // IN, OUT
    val lastMessageAt: Long = 0L,
    val messageCount: Int = 0,
    val maskedTail: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Tracked bank account routed by bankId + maskedTail (never full account numbers). */
@Entity(
    tableName = "bank_accounts",
    indices = [
        Index(value = ["accountId"]),
        // M-03: one tracked account per (account, bank, masked tail) —
        // concurrent imports can no longer create duplicates.
        Index(value = ["accountId", "bankId", "maskedTail"], unique = true)
    ]
)
data class BankAccountEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val bankId: String,
    val displayName: String,
    val maskedTail: String, // last 4 digits only (Latin digits)
    val latestBalanceRial: Long = 0L,
    val latestBalanceAt: Long = 0L,
    val includeInTotal: Boolean = true,
    val hidden: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false,
    // Optional card details typed by the user; bare Latin characters, "" when unset.
    val cardNumber: String = "",
    val accountNumber: String = "",
    val iban: String = "", // 24 digits, without "IR"
    val expiry: String = "", // YYMM
    val cvv2: String = ""
)

/** Bank SMS transaction (exact Rial internally, stable unique fingerprint, NO raw SMS, NO OTP). */
@Entity(
    tableName = "bank_transactions",
    indices = [
        Index(value = ["accountId", "fingerprint"], unique = true),
        Index(value = ["accountId", "bankAccountId", "occurredAt"])
    ]
)
data class BankTransactionEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val bankAccountId: String,
    val bankId: String,
    val fingerprint: String,
    val direction: String, // IN, OUT, NEUTRAL
    val amountRial: Long,
    val resultingBalanceRial: Long? = null,
    val feeRial: Long = 0L,
    val maskedTail: String? = null,
    val occurredAt: Long, // In-text Jalali timestamp when parsed, else arrival timestamp
    val arrivalAt: Long,
    val txType: String, // POS, INTERNET, SHETAB, TRANSFER, SALARY, FEE, ADJUSTMENT, INTERNAL_TRANSFER, OTHER
    val channel: String,
    val merchantOrCounterparty: String = "",
    val categoryId: String? = null,
    val suggestedCategoryId: String? = null,
    val reason: String = "",
    val isInternalTransfer: Boolean = false,
    val internalTransferPairId: String? = null,
    val internalTransferExcluded: Boolean = false,
    val isAdjustment: Boolean = false,
    val linkedDebtId: String? = null,
    val pendingApproval: Boolean = false,
    val senderAddress: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Categories (income, expense, neutral). User can add/rename/hide without losing history. */
@Entity(
    tableName = "tx_categories",
    indices = [Index(value = ["accountId"])]
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val nameFa: String,
    val kind: String, // INCOME, EXPENSE, NEUTRAL
    val isDefault: Boolean = false,
    val hidden: Boolean = false,
    val sortOrder: Int = 0,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Learned smart-suggestion rule overriding built-in seed rules. */
@Entity(
    tableName = "suggestion_rules",
    indices = [Index(value = ["accountId", "matchKey"], unique = true)]
)
data class SuggestionRuleEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val matchKey: String,
    val categoryId: String,
    val hitCount: Int = 1,
    val updatedAt: Long
)

/** Unresolved bank-like SMS waiting in the review queue (never guessed into ledger). */
@Entity(
    tableName = "sms_review_queue",
    indices = [Index(value = ["accountId"])]
)
data class ReviewQueueEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val senderAddress: String,
    val bankIdHint: String?,
    val extractedAmountRial: Long?,
    val extractedBalanceRial: Long?,
    val extractedTail: String?,
    val reasonFa: String,
    val receivedAt: Long,
    val resolved: Boolean = false
)

/** Discrepancy (> 50,000 Rial / 5,000 Toman) awaiting user review & optional adjustment. */
@Entity(
    tableName = "balance_discrepancies",
    indices = [Index(value = ["accountId"])]
)
data class DiscrepancyEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val bankAccountId: String,
    val expectedBalanceRial: Long,
    val bankStatedBalanceRial: Long,
    val differenceRial: Long, // bankStated - expected
    val detectedAt: Long,
    val resolved: Boolean = false,
    val adjustmentTxId: String? = null
)

/** Ephemeral merchant hint extracted from OTP SMS (STRICTLY NO OTP CODE FIELD, expires in 7 days). */
@Entity(
    tableName = "otp_merchant_hints",
    indices = [Index(value = ["accountId"])]
)
data class OtpMerchantHintEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val merchantName: String,
    val amountRial: Long?,
    val createdAt: Long,
    val expiresAt: Long
)

/** Notebook: Notes and Checklists only (body/items ciphertext protected by account DEK). */
@Entity(
    tableName = "notes",
    indices = [Index(value = ["accountId"])]
)
data class NoteEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val title: String,
    val noteType: String, // NOTE, CHECKLIST
    val bodyEncrypted: String, // JSON text or checklist JSON encrypted via DEK
    val bodyIv: String,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val trashed: Boolean = false,
    val trashedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Broad life reminders (12 types incl. birthday turning age, Jalali recurrence, medication). */
@Entity(
    tableName = "reminders",
    indices = [Index(value = ["accountId", "nextTriggerAt"])]
)
data class ReminderEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val title: String,
    val reminderType: String, // BIRTHDAY, APPOINTMENT, ANNIVERSARY, MEMORIAL, BILL_RENT, EXPIRY, SUBSCRIPTION, MEDICATION, VEHICLE, TRAVEL, FOLLOW_UP, CUSTOM
    val notes: String = "",
    val amountRial: Long? = null,
    val birthYearJalali: Int? = null,
    val targetJalaliYear: Int,
    val targetJalaliMonth: Int,
    val targetJalaliDay: Int,
    val anchorDay: Int = targetJalaliDay,
    val hourOfDay: Int = 9,
    val minuteOfHour: Int = 0,
    val recurrence: String = "ONCE", // ONCE, DAILY, WEEKLY, MONTHLY_JALALI, YEARLY_JALALI, CUSTOM_DAYS
    val customIntervalDays: Int = 0,
    val advanceNoticeMinutes: Int = 0,
    val nextTriggerAt: Long,
    val snoozedUntil: Long? = null,
    val completed: Boolean = false,
    val linkedDebtId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Debts, Installments, and Checks with exact remaining calculation and Accounting link support. */
@Entity(
    tableName = "debts",
    indices = [Index(value = ["accountId", "personName"])]
)
data class DebtEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val itemKind: String, // DEBT, INSTALLMENT_PLAN, CHECK
    val direction: String, // I_OWE, OWED_TO_ME, CHECK_ISSUED, CHECK_RECEIVED
    val personName: String,
    val title: String,
    val totalAmountRial: Long,
    val paidAmountRial: Long = 0L,
    val dueJalaliYear: Int,
    val dueJalaliMonth: Int,
    val dueJalaliDay: Int,
    val bankId: String? = null,
    val checkNumberTail: String? = null,
    val note: String = "",
    val status: String = "OPEN", // OPEN, SETTLED, OVERDUE, PENDING, CLEARED, BOUNCED, RETURNED
    val installmentScheduleJson: String = "[]", // JSON list of JalaliInstallment
    val linkedReminderId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Payments recorded against a Debt/Installment/Check (linked bank tx OR cash settlement). */
@Entity(
    tableName = "debt_payments",
    indices = [Index(value = ["accountId", "debtId"])]
)
data class DebtPaymentEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val debtId: String,
    val amountRial: Long,
    val sourceKind: String, // BANK_LINK, CASH
    val linkedTransactionId: String? = null,
    val installmentIndex: Int? = null,
    val paidAt: Long,
    val note: String = "",
    val undone: Boolean = false,
    val createdAt: Long
)

/** Rejected link suggestions between a bank transaction and a debt (never proposed again). */
@Entity(
    tableName = "rejected_link_suggestions",
    primaryKeys = ["accountId", "transactionId", "debtId"]
)
data class RejectedLinkEntity(
    val accountId: String,
    val transactionId: String,
    val debtId: String,
    val rejectedAt: Long
)

/**
 * Vault items: Email inboxes (EMAIL), linked sites (LOGIN), TOTP authenticators (TOTP),
 * and tokens / extra secret fields (TOKEN).
 *
 * Hierarchy (via [parentId], keeping sync record_type = "vault_item" for full
 * backward compatibility with the live Supabase schema):
 * - Top-level EMAIL inbox: `parentId = ""`
 * - Email extra field / token / TOTP: `parentId = email.id`
 * - Linked site (LOGIN) under an email: `parentId = email.id`
 * - Site extra field / token / TOTP: `parentId = site.id`
 * - Legacy or detached unmapped items: `parentId = ""` (or points to deleted/missing parent)
 *
 * Secrets are strictly encrypted with the account DEK (AES-256-GCM).
 */
@Entity(
    tableName = "vault_items",
    indices = [
        Index(value = ["accountId"]),
        Index(value = ["accountId", "parentId"])
    ]
)
data class VaultItemEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val itemKind: String, // EMAIL, LOGIN, TOTP, TOKEN
    val title: String, // searchable
    val usernameOrLabel: String = "", // searchable (canonical email for EMAIL, username/label otherwise)
    val websiteOrApp: String = "", // searchable (provider domain for EMAIL, site URL otherwise)
    val secretEncrypted: String, // AES-256-GCM ciphertext (password / TOTP secret / API token)
    val secretIv: String,
    val totpMetaEncrypted: String = "", // Encrypted JSON: algorithm, digits, period, issuer
    val totpMetaIv: String = "",
    val notesEncrypted: String = "",
    val notesIv: String = "",
    val favorite: Boolean = false,
    val trashed: Boolean = false,
    val trashedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false,
    val parentId: String = ""
)

/** App Notification Center entries (discrepancies, unknown senders, due reminders, alerts). */
@Entity(
    tableName = "app_alerts",
    indices = [Index(value = ["accountId", "createdAt"])]
)
data class AppAlertEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val alertKind: String, // DISCREPANCY, PENDING_SENDER, REMINDER_DUE, DEBT_DUE, REVIEW_SMS, SYNC_INFO
    val title: String,
    val message: String,
    val targetRoute: String,
    val targetId: String? = null,
    val read: Boolean = false,
    val createdAt: Long
)

/** Persistent encrypted sync outbox surviving full process restart (ciphertext only). */
@Entity(
    tableName = "sync_outbox",
    primaryKeys = ["accountId", "recordType", "recordId"],
    indices = [Index(value = ["accountId", "enqueuedAt"])]
)
data class SyncOutboxEntity(
    val accountId: String,
    val recordType: String,
    val recordId: String,
    val ciphertextBase64: String,
    val ivBase64: String,
    val version: Long,
    val updatedAt: Long,
    val deleted: Boolean,
    val originDeviceId: String,
    val enqueuedAt: Long
)

/** Persisted record of corrupt/unreadable sync items isolated so sync never stalls. */
@Entity(
    tableName = "sync_quarantine",
    primaryKeys = ["accountId", "recordType", "recordId"]
)
data class SyncQuarantineEntity(
    val accountId: String,
    val recordType: String,
    val recordId: String,
    val reasonFa: String,
    val timestamp: Long
)

/** Per-account pull watermark persisted inside the encrypted database. */
@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val accountId: String,
    val lastPulledAt: Long,
    val lastPulledSeq: Long = 0L,
    /**
     * M-04: comma-separated server_seq values already delivered inside the
     * overlap pull window, so re-reading the window only surfaces records
     * that were missing (commit-order gaps), not duplicates.
     */
    val recentPulledSeqs: String = ""
)

/** Non-bank asset holding (gold, foreign currency, coins, etc.). Valued automatically via cached TGJU rates. */
@Entity(
    tableName = "other_assets",
    indices = [Index(value = ["accountId"])]
)
data class OtherAssetEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val assetKey: String, // TGJU key (e.g. geram18, sekee, price_dollar_rl) or "custom"
    val customName: String = "",
    val unitFa: String,
    val quantity: Double,
    val manualUnitPriceRial: Long? = null, // Optional user-entered price for custom assets without TGJU feed
    val note: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val version: Long = 1L,
    val deleted: Boolean = false
)

/** Cached live market rate from TGJU (exact Rial internally; never invents prices). */
@Entity(tableName = "market_rates")
data class MarketRateEntity(
    @PrimaryKey val assetKey: String,
    val priceRial: Long,
    val changePercent: Double? = null,
    val changeDirection: String = "FLAT", // UP, DOWN, FLAT
    val sourceTimeText: String = "",
    val fetchedAt: Long
)
