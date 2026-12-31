package com.example.modules.accounting

import com.example.core.data.*
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppResult
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlin.math.abs

/** Raw SMS input passed into the accounting ingestion pipeline. */
data class RawSmsInput(
    val sender: String,
    val body: String,
    val receivedAtMillis: Long
)

/**
 * Clean abstraction for SMS ingestion.
 * Active compliant implementation uses zero-permission user Share/Paste/File import.
 * Direct SMS BroadcastReceiver/ContentResolver can be plugged in behind this same
 * interface only if the user explicitly opts out of Creator Program compliance.
 */
interface SmsSource {
    val isDirectSmsEnabled: Boolean
    val descriptionFa: String
    suspend fun readMessagesInWindow(sinceMillis: Long): List<RawSmsInput>
}

class CompliantUserProvidedSmsSource : SmsSource {
    override val isDirectSmsEnabled: Boolean = false
    override val descriptionFa: String =
        "در نسخه سازگار با برنامه سازندگان گوگل پلی، دسترسی مستقیم پیامک فعال نیست. می‌توانید پیامک‌های بانکی را از طریق دکمه «اشتراک‌گذاری»، چسباندن متن یا وارد کردن فایل متنی به لاکت بدهید."

    override suspend fun readMessagesInWindow(sinceMillis: Long): List<RawSmsInput> = emptyList()
}

data class ImportProgress(
    val active: Boolean = false,
    val processed: Int = 0,
    val total: Int = 0,
    val foundBankIds: Set<String> = emptySet(),
    val addedTransactions: Int = 0,
    val queuedForReview: Int = 0,
    val skippedDuplicates: Int = 0,
    val cancelled: Boolean = false,
    val finished: Boolean = false
) {
    val percent: Int get() = if (total <= 0) 0 else ((processed * 100) / total).coerceIn(0, 100)
}

data class MonthlyReport(
    val jalaliYear: Int,
    val jalaliMonth: Int,
    val incomeRial: Long,
    val expenseRial: Long,
    val netRial: Long,
    val prevMonthNetRial: Long,
    val feeRial: Long,
    val internalTransferRial: Long,
    val adjustmentRial: Long,
    val categoryBreakdown: List<Pair<String, Long>>, // categoryNameFa -> totalRial
    val dailyBreakdown: List<Pair<Int, Pair<Long, Long>>>, // day -> (inRial, outRial)
    val topMerchants: List<Pair<String, Long>>
)

class AccountingRepository(
    private val accountingDao: AccountingDao,
    private val alertsDao: AlertsDao,
    val smsSource: SmsSource = CompliantUserProvidedSmsSource(),
    private val onRecordChanged: (suspend (PlainSyncRecord) -> Unit)? = null,
    /**
     * M-03: the database handle used to run [importMessages] in one Room
     * transaction. Production (AppContainer) always passes it; unit tests
     * that construct the repository from DAOs alone still get the Mutex
     * serialization, and the Phase 3 tests pass the database explicitly.
     *
     * Task B: the same handle wraps EVERY mutation (data write + sync
     * hook) in one transaction via [runAtomicMutation].
     */
    private val database: LocketDatabase? = null,
    /** Fired once after the outermost mutation transaction commits. */
    private val onTransactionCommitted: (suspend () -> Unit)? = null,
    /** Zero-AI user-defined keyword-to-category rules evaluated before default heuristics. */
    private val userCategoryRulesProvider: () -> List<CategoryRule> = { emptyList() }
) {
    private suspend fun <T> atomic(block: suspend () -> T): T =
        runAtomicMutation(database, onTransactionCommitted, block)
    // M-03: imports (direct SMS, share/paste, file, inbox scan) must never
    // interleave: concurrent batches read the same sender/account caches
    // and could create duplicate bank accounts or lose sender updates.
    private val importMutex = Mutex()

    /**
     * M-03/Task B: while an import transaction is open, sync records are
     * collected in [deferred] and flushed inside the same transaction
     * before commit, so data and outbox commit or roll back together.
     * The collector is passed explicitly (never a shared field), so
     * unrelated concurrent writes keep emitting immediately (inside
     * their own atomic mutation transaction).
     */
    private suspend fun emitSyncRecord(
        record: PlainSyncRecord,
        deferred: MutableList<PlainSyncRecord>? = null
    ) {
        if (deferred != null) deferred.add(record) else onRecordChanged?.invoke(record)
    }
    private val _importProgress = MutableStateFlow(ImportProgress())
    val importProgress: StateFlow<ImportProgress> = _importProgress.asStateFlow()

    @Volatile private var cancelRequested = false

    fun cancelImport() { cancelRequested = true }

    fun observeSenders(accountId: String): Flow<List<BankSenderEntity>> = accountingDao.observeSenders(accountId)
    fun observeBankAccounts(accountId: String): Flow<List<BankAccountEntity>> = accountingDao.observeBankAccounts(accountId)
    fun observeTransactions(accountId: String): Flow<List<BankTransactionEntity>> = accountingDao.observeTransactions(accountId)
    fun observeCategories(accountId: String): Flow<List<CategoryEntity>> = accountingDao.observeCategories(accountId)
    fun observeReviewQueue(accountId: String): Flow<List<ReviewQueueEntity>> = accountingDao.observeReviewQueue(accountId)
    fun observeDiscrepancies(accountId: String): Flow<List<DiscrepancyEntity>> = accountingDao.observeDiscrepancies(accountId)

    suspend fun ensureDefaultCategories(
        accountId: String,
        deferred: MutableList<PlainSyncRecord>? = null
    ) = atomic {
        if (accountingDao.getCategoriesOnce(accountId).isEmpty()) {
            val defaults = DefaultCategories.createDefaults(accountId, System.currentTimeMillis())
            accountingDao.upsertCategories(defaults)
            defaults.forEach { emitSyncRecord(SyncRecordSerializer.fromCategory(it), deferred) }
        }
    }

    /** Parses a batch of pasted/shared/file-imported SMS text blocks separated by blank lines or `---`. */
    suspend fun ingestRawTextBlock(
        accountId: String,
        defaultSender: String,
        rawBlock: String,
        onTxRecorded: ((BankTransactionEntity) -> Unit)? = null
    ): ImportProgress {
        val parts = rawBlock.split(Regex("(?m)^---+$|\\n{2,}")).map { it.trim() }.filter { it.isNotEmpty() }
        val inputs = parts.map { part ->
            val lines = part.lines()
            if (lines.size >= 2 && (lines.first().startsWith("فرستنده:") || lines.first().startsWith("From:"))) {
                val sender = lines.first().substringAfter(":").trim()
                val body = lines.drop(1).joinToString("\n").trim()
                RawSmsInput(sender.ifBlank { defaultSender }, body, System.currentTimeMillis())
            } else {
                RawSmsInput(defaultSender.ifBlank { "BANK" }, part, System.currentTimeMillis())
            }
        }
        return importMessages(
            accountId = accountId,
            messages = inputs,
            windowSinceMillis = 0L,
            detectInternalTransfers = true,
            autoSuggest = true,
            onTxRecorded = onTxRecorded
        )
    }

    /**
     * Exact idempotent SMS import with progress, cancellation, deduplication,
     * sender approval evaluation, reconciliation, and internal-transfer detection.
     */
    suspend fun importMessages(
        accountId: String,
        messages: List<RawSmsInput>,
        windowSinceMillis: Long,
        detectInternalTransfers: Boolean,
        autoSuggest: Boolean,
        fullHistory: Boolean = false,
        onTxRecorded: ((BankTransactionEntity) -> Unit)? = null
    ): ImportProgress = importMutex.withLock {
        // M-03: one serialized, atomic batch. A failure mid-batch rolls the
        // whole import back instead of leaving half-imported senders,
        // accounts and transactions behind. Explicit user cancellation
        // still returns normally and commits what was processed, exactly
        // as before.
        //
        // Task B: the collected sync records are flushed INSIDE the same
        // transaction, before commit. Previously they were enqueued after
        // commit, so a crash or a missing DEK between commit and enqueue
        // left imported rows that would never sync. Now data + outbox
        // commit or roll back together; only the user notifications
        // (onTxRecorded) wait until after commit.
        val deferredRecords = mutableListOf<PlainSyncRecord>()
        val deferredTxs = mutableListOf<BankTransactionEntity>()
        val result = atomic {
            val progress = importMessagesLocked(
                accountId, messages, windowSinceMillis,
                detectInternalTransfers, autoSuggest, fullHistory,
                deferredRecords, deferredTxs
            )
            deferredRecords.forEach { onRecordChanged?.invoke(it) }
            progress
        }
        deferredTxs.forEach { onTxRecorded?.invoke(it) }
        result
    }

    private suspend fun importMessagesLocked(
        accountId: String,
        messages: List<RawSmsInput>,
        windowSinceMillis: Long,
        detectInternalTransfers: Boolean,
        autoSuggest: Boolean,
        fullHistory: Boolean,
        deferredRecords: MutableList<PlainSyncRecord>,
        deferredTxs: MutableList<BankTransactionEntity>
    ): ImportProgress {
        ensureDefaultCategories(accountId, deferredRecords)
        cancelRequested = false
        val filtered = messages.filter { it.receivedAtMillis >= windowSinceMillis }
        val foundBanks = linkedSetOf<String>()
        var added = 0
        var reviewed = 0
        var dupes = 0
        val now = System.currentTimeMillis()
        accountingDao.purgeExpiredOtpHints(now)

        _importProgress.value = ImportProgress(active = true, processed = 0, total = filtered.size)

        val touchedAccountIds = linkedSetOf<String>()
        val learnedRules = accountingDao.getSuggestionRules(accountId)
        val userCategoryRules = userCategoryRulesProvider()
        val validCategoryIds = accountingDao.getCategoriesOnce(accountId)
            .filter { !it.deleted }
            .map { it.id }
            .toSet()
        // T19: Cache senders, bank accounts, and active OTP hints once instead of querying SQLite per SMS.
        val cachedSenders = accountingDao.getSendersOnce(accountId).toMutableList()
        // Approval is keyed by (canonical address, bank): a shared bulk
        // number holds one record per bank, and address spellings
        // (+98/0098/0/Persian digits/case) all hit the same record.
        fun senderKey(address: String, bankId: String) =
            "${PersianFormat.canonicalSenderAddress(address)}|$bankId"
        val cachedSendersByKey = cachedSenders.associateByTo(linkedMapOf()) {
            senderKey(it.senderAddress, it.bankId)
        }
        fun sendersAtAddress(address: String) = cachedSenders.filter {
            PersianFormat.canonicalSenderAddress(it.senderAddress) ==
                PersianFormat.canonicalSenderAddress(address)
        }
        mergeStaleDuplicateAccounts(accountId, now, deferredRecords)
        hideAccountsWithoutApprovedTransactions(accountId, now, deferredRecords)
        val approvedBankAccountIds = accountingDao.getTransactionsOnce(accountId)
            .map { it.bankAccountId }.toMutableSet()
        val cachedBankAccountsByKey = accountingDao.getBankAccountsOnce(accountId)
            .associateByTo(linkedMapOf()) { "${it.bankId}|${it.maskedTail}" }
        var cachedOtpHints = accountingDao.getActiveOtpHints(accountId, now).toMutableList()

        try {
            filtered.forEachIndexed { index, sms ->
                if (index > 0 && index % 20 == 0) kotlinx.coroutines.yield()
                if (cancelRequested) {
                    val cancelledState = ImportProgress(
                        active = false, processed = index, total = filtered.size,
                        foundBankIds = foundBanks, addedTransactions = added,
                        queuedForReview = reviewed, skippedDuplicates = dupes,
                        cancelled = true, finished = false
                    )
                    _importProgress.value = cancelledState
                    return cancelledState
                }

                when (val outcome = IranianBankSmsParser.parse(sms.sender, sms.body, sms.receivedAtMillis)) {
                    // Drops review rows that an older parser version queued for this same SMS.
                    is SmsParseOutcome.Ignored ->
                        deleteReviewItemsCanonical(accountId, sms.sender, sms.receivedAtMillis)
                    is SmsParseOutcome.MerchantHintOnly -> {
                        val hintEntity = OtpMerchantHintEntity(
                            id = UUID.randomUUID().toString(),
                            accountId = accountId,
                            merchantName = outcome.hint.merchantName,
                            amountRial = outcome.hint.amountRial,
                            createdAt = outcome.hint.createdAtMillis,
                            expiresAt = outcome.hint.createdAtMillis + SEVEN_DAYS_MS
                        )
                        accountingDao.upsertOtpHint(hintEntity)
                        if (hintEntity.expiresAt > now) {
                            cachedOtpHints.add(hintEntity)
                        }
                    }
                    is SmsParseOutcome.NeedsReview -> {
                        val c = outcome.candidate
                        // Rejection is per (address, bank): only a rejection
                        // for this bank (or, with no bank hint, rejection of
                        // every bank known at this address) suppresses review.
                        val atAddress = sendersAtAddress(sms.sender)
                        val rejectedForBank = atAddress.any {
                            it.status == "REJECTED" &&
                                (c.bankIdHint == null || it.bankId == c.bankIdHint)
                        } && (c.bankIdHint != null || atAddress.all { it.status == "REJECTED" })
                        if (!rejectedForBank) {
                            c.bankIdHint?.let { foundBanks.add(it) }
                            accountingDao.upsertReviewItem(
                                ReviewQueueEntity(
                                    id = UUID.nameUUIDFromBytes(
                                        "review|$accountId|${c.senderAddress}|${c.receivedAtMillis}|${c.extractedAmountRial}|${c.extractedBalanceRial}|${c.extractedTail}"
                                            .toByteArray(Charsets.UTF_8)
                                    ).toString(),
                                    accountId = accountId,
                                    senderAddress = c.senderAddress,
                                    bankIdHint = c.bankIdHint,
                                    extractedAmountRial = c.extractedAmountRial,
                                    extractedBalanceRial = c.extractedBalanceRial,
                                    extractedTail = c.extractedTail,
                                    reasonFa = c.reasonFa,
                                    receivedAt = c.receivedAtMillis
                                )
                            )
                            reviewed++
                        }
                    }
                    is SmsParseOutcome.Transaction -> {
                        val rawParsed = outcome.tx
                        // Unknown-bank message from a known address inherits
                        // the bank only when exactly one bank is known at
                        // that address; a shared bulk number with several
                        // banks stays unknown and waits for approval.
                        val knownBanksAtAddress = sendersAtAddress(sms.sender)
                            .map { it.bankId }
                            .filter { it != IranianBanks.UNKNOWN.id }
                            .distinct()
                        val parsed = if (rawParsed.bankId == IranianBanks.UNKNOWN.id &&
                            knownBanksAtAddress.size == 1
                        ) rawParsed.copy(bankId = knownBanksAtAddress.single()) else rawParsed
                        foundBanks.add(parsed.bankId)
                        deleteReviewItemsCanonical(accountId, sms.sender, sms.receivedAtMillis)
                        val decision = SenderApprovalEngine.evaluateNewSender(
                            sms.sender, parsed.bankId, cachedSenders,
                            messageBody = sms.body,
                            maskedTail = parsed.maskedTail,
                            knownTailsForBank = cachedBankAccountsByKey.values
                                .filter { it.bankId == parsed.bankId }
                                .map { it.maskedTail }
                                .toSet()
                        )

                        // Upsert sender summary (without storing raw SMS!)
                        val existingSender = cachedSendersByKey[senderKey(sms.sender, parsed.bankId)]
                        val status = when (decision) {
                            SenderDecision.APPROVE, SenderDecision.AUTO_APPROVE -> "APPROVED"
                            SenderDecision.KEEP_REJECTED -> "REJECTED"
                            SenderDecision.PENDING -> existingSender?.status ?: "PENDING"
                        }
                        // M-01: copy() the existing row and increment its
                        // version. Rebuilding the entity reset version to 1,
                        // so sync conflict resolution treated every sender
                        // update as the oldest possible revision.
                        val senderEntity = (existingSender ?: BankSenderEntity(
                            id = UUID.randomUUID().toString(),
                            accountId = accountId,
                            senderAddress = sms.sender,
                            bankId = parsed.bankId,
                            status = status,
                            createdAt = now,
                            updatedAt = now,
                            version = 0L
                        )).copy(
                            bankId = existingSender?.bankId ?: parsed.bankId,
                            status = status,
                            autoApproved = existingSender?.autoApproved
                                ?: (decision == SenderDecision.AUTO_APPROVE),
                            lastBalanceRial = parsed.resultingBalanceRial
                                ?: existingSender?.lastBalanceRial,
                            lastAmountRial = parsed.amountRial,
                            lastDirection = parsed.direction.name,
                            lastMessageAt = maxOf(
                                parsed.occurredAtMillis,
                                existingSender?.lastMessageAt ?: 0L
                            ),
                            messageCount = (existingSender?.messageCount ?: 0) + 1,
                            maskedTail = parsed.maskedTail ?: existingSender?.maskedTail,
                            updatedAt = now,
                            version = (existingSender?.version ?: 0L) + 1L
                        )
                        accountingDao.upsertSender(senderEntity)
                        cachedSendersByKey[senderKey(senderEntity.senderAddress, senderEntity.bankId)] =
                            senderEntity
                        val existingIdx = cachedSenders.indexOfFirst { it.id == senderEntity.id }
                        if (existingIdx >= 0) cachedSenders[existingIdx] = senderEntity else cachedSenders.add(senderEntity)
                        emitSyncRecord(SyncRecordSerializer.fromSender(senderEntity), deferredRecords)

                        if (status == "PENDING" && existingSender == null) {
                            val bankName = IranianBanks.byId(parsed.bankId).nameFa
                            alertsDao.upsertAlert(
                                AppAlertEntity(
                                    id = UUID.randomUUID().toString(),
                                    accountId = accountId,
                                    alertKind = "PENDING_SENDER",
                                    title = "فرستنده بانکی جدید برای تأیید",
                                    message = "$bankName (${sms.sender}) شناسایی شد و منتظر تأیید شماست.",
                                    targetRoute = "accounting_senders",
                                    targetId = senderEntity.id,
                                    createdAt = now
                                )
                            )
                        }

                        // T08: APPROVED senders record live ledger transactions; PENDING senders store
                        // parsed-only hidden rows (pendingApproval=true) so approving activates full history!
                        if (status == "APPROVED" || status == "PENDING") {
                            val isPending = status == "PENDING"
                            val stored = accountingDao.findTransactionByFingerprint(accountId, parsed.fingerprint)
                            if (stored != null) {
                                dupes++
                                // Self-repair: re-reading an SMS fixes a date an older parser got wrong.
                                if (!stored.deleted && abs(stored.occurredAt - parsed.occurredAtMillis) >= ONE_DAY_MS) {
                                    val fixed = stored.copy(
                                        occurredAt = parsed.occurredAtMillis,
                                        updatedAt = now,
                                        version = stored.version + 1
                                    )
                                    accountingDao.upsertTransaction(fixed)
                                    if (!fixed.pendingApproval) {
                                        touchedAccountIds.add(fixed.bankAccountId)
                                        emitSyncRecord(SyncRecordSerializer.fromTransaction(fixed), deferredRecords)
                                    }
                                }
                            } else {
                                val bankAccount = findOrCreateBankAccountCached(
                                    accountId = accountId,
                                    bankId = parsed.bankId,
                                    maskedTail = parsed.maskedTail,
                                    now = now,
                                    cache = cachedBankAccountsByKey,
                                    deferred = deferredRecords,
                                    visible = !isPending
                                )
                                if (!isPending) {
                                    touchedAccountIds.add(bankAccount.id)
                                    // First approved tx on an account hidden while
                                    // pending/rejected makes it a real account again
                                    // (a user-hidden account with approved history
                                    // is in approvedBankAccountIds and stays hidden).
                                    if (bankAccount.id !in approvedBankAccountIds &&
                                        (bankAccount.hidden || !bankAccount.includeInTotal)
                                    ) {
                                        val shown = bankAccount.copy(
                                            hidden = false, includeInTotal = true,
                                            updatedAt = now, version = bankAccount.version + 1
                                        )
                                        accountingDao.upsertBankAccount(shown)
                                        cachedBankAccountsByKey["${shown.bankId}|${shown.maskedTail}"] = shown
                                        emitSyncRecord(SyncRecordSerializer.fromBankAccount(shown), deferredRecords)
                                    }
                                    approvedBankAccountIds.add(bankAccount.id)
                                }

                                // Optional non-ambiguous OTP merchant enrichment (no OTP stored!)
                                // Only a purchase, and only an OTP that arrived around the same time.
                                val hintMerchant = cachedOtpHints
                                    .filter { h ->
                                        parsed.direction == TxDirection.OUT &&
                                            (h.amountRial == null || h.amountRial == parsed.amountRial) &&
                                            abs(parsed.arrivalAtMillis - h.createdAt) <= OTP_MATCH_WINDOW_MS
                                    }
                                    .map { it.merchantName }
                                    .distinct()
                                    .singleOrNull()
                                val merchantFinal = parsed.merchantOrCounterparty.ifBlank { hintMerchant.orEmpty() }

                                val suggested = if (autoSuggest) {
                                    CategoryRuleStore.matchCategoryId(
                                        rules = userCategoryRules,
                                        merchant = merchantFinal,
                                        reason = "",
                                        channel = parsed.channel,
                                        txType = parsed.txType,
                                        validCategoryIds = validCategoryIds
                                    ) ?: DefaultCategories.suggestCategoryId(
                                        accountId = accountId,
                                        txType = parsed.txType,
                                        channel = parsed.channel,
                                        merchant = merchantFinal,
                                        direction = parsed.direction.name,
                                        learnedRules = learnedRules
                                    )
                                } else null

                                val entity = BankTransactionEntity(
                                    id = UUID.randomUUID().toString(),
                                    accountId = accountId,
                                    bankAccountId = bankAccount.id,
                                    bankId = parsed.bankId,
                                    fingerprint = parsed.fingerprint,
                                    direction = parsed.direction.name,
                                    amountRial = parsed.amountRial,
                                    resultingBalanceRial = parsed.resultingBalanceRial,
                                    feeRial = parsed.feeRial,
                                    maskedTail = parsed.maskedTail,
                                    occurredAt = parsed.occurredAtMillis,
                                    arrivalAt = parsed.arrivalAtMillis,
                                    txType = parsed.txType,
                                    channel = parsed.channel,
                                    merchantOrCounterparty = merchantFinal,
                                    suggestedCategoryId = suggested,
                                    pendingApproval = isPending,
                                    senderAddress = sms.sender,
                                    createdAt = now,
                                    updatedAt = now
                                )
                                val inserted = accountingDao.insertTransactionIgnore(entity)
                                if (inserted != -1L) {
                                    if (!isPending) {
                                        added++
                                        emitSyncRecord(
                                            SyncRecordSerializer.fromTransaction(entity),
                                            deferredRecords
                                        )
                                        // M-03: notify only after the batch commits.
                                        deferredTxs.add(entity)
                                    }
                                } else {
                                    dupes++
                                }
                            }
                        }
                    }
                }

                _importProgress.value = ImportProgress(
                    active = true, processed = index + 1, total = filtered.size,
                    foundBankIds = foundBanks, addedTransactions = added,
                    queuedForReview = reviewed, skippedDuplicates = dupes
                )
            }

            // Reconcile every touched account & always keep latest bank-stated balance
            for (baId in touchedAccountIds) {
                reconcileBankAccount(accountId, baId, fullHistory, deferredRecords)
            }

            if (detectInternalTransfers) {
                runInternalTransferDetection(accountId, deferredRecords)
            }

            val done = ImportProgress(
                active = false, processed = filtered.size, total = filtered.size,
                foundBankIds = foundBanks, addedTransactions = added,
                queuedForReview = reviewed, skippedDuplicates = dupes,
                finished = true
            )
            _importProgress.value = done
            return done
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    suspend fun reconcileBankAccount(
        accountId: String,
        bankAccountId: String,
        fullHistory: Boolean = false,
        deferred: MutableList<PlainSyncRecord>? = null
    ) = atomic {
        val txs = accountingDao.getAccountTransactionsOnce(accountId, bankAccountId)
        val (latestBalance, discrepancies) = ReconciliationEngine.reconcileAccount(bankAccountId, txs, fullHistory)
        val bankAcc = accountingDao.getBankAccountsOnce(accountId).firstOrNull { it.id == bankAccountId }
        if (bankAcc != null && latestBalance != null) {
            val latestTs = txs.maxOfOrNull { it.occurredAt } ?: bankAcc.latestBalanceAt
            val updatedAcc = bankAcc.copy(
                latestBalanceRial = latestBalance,
                latestBalanceAt = latestTs,
                updatedAt = System.currentTimeMillis(),
                version = bankAcc.version + 1
            )
            accountingDao.upsertBankAccount(updatedAcc)
            emitSyncRecord(SyncRecordSerializer.fromBankAccount(updatedAcc), deferred)
        }
        val now = System.currentTimeMillis()
        for (d in discrepancies) {
            // T09: Deterministic discrepancy ID prevents duplicate discrepancy rows & duplicate alerts
            val discId = "disc_" + com.example.core.crypto.CryptoEngine.sha256Hex(
                "$accountId|$bankAccountId|${d.detectedAtMillis}|${d.bankStatedBalanceRial}"
            ).take(24)
            val inserted = accountingDao.insertDiscrepancyIgnore(
                DiscrepancyEntity(
                    id = discId,
                    accountId = accountId,
                    bankAccountId = bankAccountId,
                    expectedBalanceRial = d.expectedBalanceRial,
                    bankStatedBalanceRial = d.bankStatedBalanceRial,
                    differenceRial = d.differenceRial,
                    detectedAt = d.detectedAtMillis
                )
            )
            if (inserted != -1L) {
                alertsDao.insertAlertIgnore(
                    AppAlertEntity(
                        id = "alert_$discId",
                        accountId = accountId,
                        alertKind = "DISCREPANCY",
                        title = "اختلاف موجودی نیاز به بررسی دارد",
                        message = "اختلاف تراز بیش از ۵٬۰۰۰ تومان شناسایی شد.",
                        targetRoute = "accounting_discrepancies",
                        targetId = discId,
                        createdAt = now
                    )
                )
            }
        }
    }

    suspend fun runInternalTransferDetection(
        accountId: String,
        deferred: MutableList<PlainSyncRecord>? = null
    ) = atomic {
        val allTxs = accountingDao.getTransactionsOnce(accountId)
        val matches = ReconciliationEngine.detectInternalTransfers(allTxs)
        val txMap = allTxs.associateBy { it.id }
        val now = System.currentTimeMillis()
        for (m in matches) {
            val outTx = txMap[m.outgoingTxId] ?: continue
            val inTx = txMap[m.incomingTxId] ?: continue
            // Never mutate direction ("IN"/"OUT") so balance-chain reconciliation deltas stay exact.
            val outUpdated = outTx.copy(
                isInternalTransfer = true,
                internalTransferPairId = inTx.id,
                categoryId = "${accountId}_${DefaultCategories.CAT_INTERNAL_TRANSFER}",
                updatedAt = now,
                version = outTx.version + 1
            )
            val inUpdated = inTx.copy(
                isInternalTransfer = true,
                internalTransferPairId = outTx.id,
                categoryId = "${accountId}_${DefaultCategories.CAT_INTERNAL_TRANSFER}",
                updatedAt = now,
                version = inTx.version + 1
            )
            accountingDao.upsertTransaction(outUpdated)
            accountingDao.upsertTransaction(inUpdated)
            emitSyncRecord(SyncRecordSerializer.fromTransaction(outUpdated), deferred)
            emitSyncRecord(SyncRecordSerializer.fromTransaction(inUpdated), deferred)
        }
    }

    /** Marks a paired internal transfer as NOT an internal transfer (user override). */
    suspend fun unmarkInternalTransfer(txId: String) = atomic {
        val tx = accountingDao.findTransactionById(txId) ?: return@atomic
        val now = System.currentTimeMillis()
        val pair = tx.internalTransferPairId?.let { accountingDao.findTransactionById(it) }
        val updatedTx = tx.copy(
            isInternalTransfer = false,
            internalTransferPairId = null,
            internalTransferExcluded = true,
            categoryId = null,
            updatedAt = now,
            version = tx.version + 1
        )
        accountingDao.upsertTransaction(updatedTx)
        emitSyncRecord(SyncRecordSerializer.fromTransaction(updatedTx))
        if (pair != null) {
            val updatedPair = pair.copy(
                isInternalTransfer = false,
                internalTransferPairId = null,
                internalTransferExcluded = true,
                categoryId = null,
                updatedAt = now,
                version = pair.version + 1
            )
            accountingDao.upsertTransaction(updatedPair)
            emitSyncRecord(SyncRecordSerializer.fromTransaction(updatedPair))
        }
    }

    /** Creates a neutral balance-adjustment entry ONLY after explicit user confirmation (never typed). */
    suspend fun confirmDiscrepancyAdjustment(discrepancy: DiscrepancyEntity) = atomic {
        val bankAcc = accountingDao.getBankAccountsOnce(discrepancy.accountId)
            .firstOrNull { it.id == discrepancy.bankAccountId } ?: return@atomic
        val now = System.currentTimeMillis()
        val adjId = UUID.randomUUID().toString()
        val adjTx = BankTransactionEntity(
            id = adjId,
            accountId = discrepancy.accountId,
            bankAccountId = bankAcc.id,
            bankId = bankAcc.bankId,
            fingerprint = "ADJ_${discrepancy.id}",
            direction = "NEUTRAL",
            amountRial = discrepancy.differenceRial,
            resultingBalanceRial = discrepancy.bankStatedBalanceRial,
            // M-02: stamp the adjustment at the moment the discrepancy was
            // detected (the bank-stated balance it carries belongs to that
            // point in the chain). Stamping it now() made the old balance
            // look like the newest one and corrupted the latest balance.
            occurredAt = discrepancy.detectedAt,
            arrivalAt = now,
            txType = "ADJUSTMENT",
            channel = "تعدیل تراز",
            merchantOrCounterparty = "تعدیل اختلاف موجودی",
            categoryId = "${discrepancy.accountId}_${DefaultCategories.CAT_OPENING_BALANCE}",
            reason = "ثبت‌شده با تأیید کاربر پس از بررسی اختلاف موجودی",
            isAdjustment = true,
            createdAt = now,
            updatedAt = now
        )
        accountingDao.upsertTransaction(adjTx)
        emitSyncRecord(SyncRecordSerializer.fromTransaction(adjTx))
        accountingDao.upsertDiscrepancy(discrepancy.copy(resolved = true, adjustmentTxId = adjId))
    }

    /**
     * Deletes queued review rows for one SMS, matching the sender address
     * canonically so a format variant of the same address still cleans up.
     */
    private suspend fun deleteReviewItemsCanonical(
        accountId: String,
        senderAddress: String,
        receivedAtMillis: Long
    ) {
        val canonical = PersianFormat.canonicalSenderAddress(senderAddress)
        accountingDao.getReviewItemsOnce(accountId)
            .filter {
                it.receivedAt == receivedAtMillis &&
                    PersianFormat.canonicalSenderAddress(it.senderAddress) == canonical
            }
            .forEach { accountingDao.deleteReviewItemById(it.id) }
    }

    /** True when a stored row belongs to this (canonical address, bank) sender. */
    private fun BankTransactionEntity.matchesSender(sender: BankSenderEntity): Boolean =
        bankId == sender.bankId &&
            PersianFormat.canonicalSenderAddress(senderAddress) ==
            PersianFormat.canonicalSenderAddress(sender.senderAddress)

    suspend fun approveSender(sender: BankSenderEntity): Int = atomic {
        val now = System.currentTimeMillis()
        val updated = sender.copy(status = "APPROVED", autoApproved = false, updatedAt = now, version = sender.version + 1)
        accountingDao.upsertSender(updated)
        emitSyncRecord(SyncRecordSerializer.fromSender(updated))

        // T08: Activate parsed transactions that arrived while this
        // (address, bank) sender was PENDING. Other banks sharing the same
        // bulk number stay pending — approval never crosses banks.
        val pendingTxs = accountingDao.getPendingTransactions(sender.accountId)
            .filter { it.matchesSender(sender) }
        if (pendingTxs.isNotEmpty()) {
            val touched = linkedSetOf<String>()
            for (tx in pendingTxs) {
                touched.add(tx.bankAccountId)
                val approvedTx = tx.copy(
                    pendingApproval = false, updatedAt = now, version = tx.version + 1
                )
                accountingDao.upsertTransaction(approvedTx)
                emitSyncRecord(SyncRecordSerializer.fromTransaction(approvedTx))
            }
            for (baId in touched) {
                // Account may have been created hidden while the sender was
                // pending/rejected; approval makes it a real account.
                accountingDao.findBankAccountById(baId)?.let { ba ->
                    if (ba.hidden || !ba.includeInTotal) {
                        val shown = ba.copy(
                            hidden = false, includeInTotal = true,
                            updatedAt = now, version = ba.version + 1
                        )
                        accountingDao.upsertBankAccount(shown)
                        emitSyncRecord(SyncRecordSerializer.fromBankAccount(shown))
                    }
                }
                reconcileBankAccount(sender.accountId, baId, fullHistory = false)
            }
            runInternalTransferDetection(sender.accountId)
        }
        pendingTxs.size
    }

    suspend fun rejectSender(sender: BankSenderEntity) = rejectOrRevokeSender(sender)

    suspend fun revokeSender(sender: BankSenderEntity) = rejectOrRevokeSender(sender)

    /**
     * A rejected sender must never surface an account or transactions.
     * Pending rows are discarded (a later re-approval + re-import recreates
     * them); already-approved rows are hidden back to pendingApproval so
     * re-approving restores them without data loss. Accounts left with no
     * approved transaction disappear via observeBankAccounts.
     */
    private suspend fun rejectOrRevokeSender(sender: BankSenderEntity) = atomic {
        val now = System.currentTimeMillis()
        val updated = sender.copy(status = "REJECTED", autoApproved = false, updatedAt = now, version = sender.version + 1)
        accountingDao.upsertSender(updated)
        emitSyncRecord(SyncRecordSerializer.fromSender(updated))
        // Only this bank's rows on the (possibly shared) number are touched.
        val senderTxs = accountingDao.getTransactionsIncludingDeleted(sender.accountId)
            .filter { !it.deleted && it.matchesSender(sender) }
        val visibleTxs = senderTxs.filter { !it.pendingApproval }
        // Discard never-approved rows and queued review items for this rejected sender (H-05).
        senderTxs.filter { it.pendingApproval }
            .forEach { accountingDao.deleteTransactionById(it.id) }
        val canonical = PersianFormat.canonicalSenderAddress(sender.senderAddress)
        accountingDao.getReviewItemsOnce(sender.accountId)
            .filter {
                it.bankIdHint == sender.bankId &&
                    PersianFormat.canonicalSenderAddress(it.senderAddress) == canonical
            }
            .forEach { accountingDao.deleteReviewItemById(it.id) }
        if (visibleTxs.isNotEmpty()) {
            visibleTxs.forEach { tx ->
                val hiddenTx = tx.copy(
                    pendingApproval = true, updatedAt = now, version = tx.version + 1
                )
                accountingDao.upsertTransaction(hiddenTx)
                emitSyncRecord(SyncRecordSerializer.fromTransaction(hiddenTx))
            }
            // Recompute balances of accounts that still have approved rows.
            visibleTxs.map { it.bankAccountId }.distinct().forEach { baId ->
                reconcileBankAccount(sender.accountId, baId, fullHistory = false)
            }
        }
    }

    /** Resolves a review queue item by either inserting a manually confirmed transaction or ignoring it (U03). */
    suspend fun resolveReviewItem(
        item: ReviewQueueEntity,
        approveAsTransaction: Boolean,
        direction: String = "OUT",
        amountRial: Long? = null,
        merchant: String = ""
    ) = atomic {
        val now = System.currentTimeMillis()
        val bankIdForCheck = item.bankIdHint ?: IranianBanks.UNKNOWN.id
        val canonical = PersianFormat.canonicalSenderAddress(item.senderAddress)
        val isRejected = accountingDao.getSendersOnce(item.accountId).any {
            it.status == "REJECTED" && it.bankId == bankIdForCheck &&
                PersianFormat.canonicalSenderAddress(it.senderAddress) == canonical
        }
        if (approveAsTransaction && !isRejected && amountRial != null && amountRial > 0L) {
            val bankId = item.bankIdHint ?: IranianBanks.UNKNOWN.id
            val bankAccount = findOrCreateBankAccount(item.accountId, bankId, item.extractedTail, now)
            val tx = BankTransactionEntity(
                id = UUID.randomUUID().toString(),
                accountId = item.accountId,
                bankAccountId = bankAccount.id,
                bankId = bankId,
                fingerprint = "REV_${item.id}",
                direction = direction,
                amountRial = amountRial,
                resultingBalanceRial = item.extractedBalanceRial,
                maskedTail = item.extractedTail,
                occurredAt = item.receivedAt,
                arrivalAt = item.receivedAt,
                txType = "MANUAL_REVIEW",
                channel = "بررسی دستی",
                merchantOrCounterparty = merchant.trim(),
                pendingApproval = false,
                senderAddress = item.senderAddress,
                createdAt = now,
                updatedAt = now
            )
            accountingDao.insertTransactionIgnore(tx)
            emitSyncRecord(SyncRecordSerializer.fromTransaction(tx))
            reconcileBankAccount(item.accountId, bankAccount.id, fullHistory = false)
        }
        accountingDao.upsertReviewItem(item.copy(resolved = true))
    }

    suspend fun updateBankAccount(account: BankAccountEntity) = atomic {
        val updated = account.copy(updatedAt = System.currentTimeMillis(), version = account.version + 1)
        accountingDao.upsertBankAccount(updated)
        emitSyncRecord(SyncRecordSerializer.fromBankAccount(updated))
    }

    suspend fun updateTransactionDetails(
        tx: BankTransactionEntity,
        categoryId: String?,
        reason: String,
        learnRule: Boolean = true
    ) = atomic {
        val now = System.currentTimeMillis()
        val updated = tx.copy(
            categoryId = categoryId,
            reason = reason.trim(),
            updatedAt = now,
            version = tx.version + 1
        )
        accountingDao.upsertTransaction(updated)
        emitSyncRecord(SyncRecordSerializer.fromTransaction(updated))
        if (learnRule && categoryId != null && tx.merchantOrCounterparty.isNotBlank()) {
            val key = PersianFormat.searchKey(tx.merchantOrCounterparty)
            val existing = accountingDao.getSuggestionRules(tx.accountId).firstOrNull { it.matchKey == key }
            accountingDao.upsertSuggestionRule(
                SuggestionRuleEntity(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    accountId = tx.accountId,
                    matchKey = key,
                    categoryId = categoryId,
                    hitCount = (existing?.hitCount ?: 0) + 1,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun acceptSuggestedCategory(tx: BankTransactionEntity) {
        val suggested = tx.suggestedCategoryId ?: return
        updateTransactionDetails(tx, suggested, tx.reason, learnRule = true)
    }

    suspend fun addCategory(accountId: String, nameFa: String, kind: String): AppResult<CategoryEntity> {
        val clean = nameFa.trim()
        if (clean.isEmpty()) return AppResult.Err(com.example.core.util.AppError.Validation("نام دسته‌بندی نمی‌تواند خالی باشد."))
        val entity = CategoryEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            nameFa = clean,
            kind = kind,
            isDefault = false,
            updatedAt = System.currentTimeMillis()
        )
        return atomic {
            accountingDao.upsertCategory(entity)
            emitSyncRecord(SyncRecordSerializer.fromCategory(entity))
            AppResult.Ok(entity)
        }
    }

    suspend fun renameCategory(cat: CategoryEntity, newName: String) = atomic {
        if (newName.trim().isNotEmpty()) {
            val updated = cat.copy(nameFa = newName.trim(), updatedAt = System.currentTimeMillis(), version = cat.version + 1)
            accountingDao.upsertCategory(updated)
            emitSyncRecord(SyncRecordSerializer.fromCategory(updated))
        }
    }

    suspend fun toggleCategoryHidden(cat: CategoryEntity) = atomic {
        val updated = cat.copy(hidden = !cat.hidden, updatedAt = System.currentTimeMillis(), version = cat.version + 1)
        accountingDao.upsertCategory(updated)
        emitSyncRecord(SyncRecordSerializer.fromCategory(updated))
    }

    /** Computes an exact Jalali monthly report using exact Rial sums (converted to Toman ONLY at display). */
    fun computeMonthlyReport(
        year: Int,
        month: Int,
        transactions: List<BankTransactionEntity>,
        categories: List<CategoryEntity>
    ): MonthlyReport {
        val (start, end) = JalaliCalendar.monthBoundsMillis(year, month)
        val prev = JalaliCalendar.addMonths(com.example.core.util.JalaliDate(year, month, 1), -1)
        val (pStart, pEnd) = JalaliCalendar.monthBoundsMillis(prev.year, prev.month)

        val monthTxs = transactions.filter { !it.deleted && it.occurredAt in start..end }
        val prevTxs = transactions.filter { !it.deleted && it.occurredAt in pStart..pEnd }

        val incomeRial = monthTxs.filter { it.direction == "IN" && !it.isInternalTransfer && !it.isAdjustment }.sumOf { it.amountRial }
        val expenseRial = monthTxs.filter { it.direction == "OUT" && !it.isInternalTransfer && !it.isAdjustment }.sumOf { it.amountRial }
        val feeRial = monthTxs.filter { !it.isInternalTransfer && !it.isAdjustment }.sumOf {
            if (it.txType == "FEE") it.amountRial else it.feeRial
        }
        val internalRial = monthTxs.filter { it.isInternalTransfer && it.amountRial > 0 }.sumOf { it.amountRial } / 2L
        val adjustmentRial = monthTxs.filter { it.isAdjustment }.sumOf { it.amountRial }

        val prevIn = prevTxs.filter { it.direction == "IN" && !it.isInternalTransfer && !it.isAdjustment }.sumOf { it.amountRial }
        val prevOut = prevTxs.filter { it.direction == "OUT" && !it.isInternalTransfer && !it.isAdjustment }.sumOf { it.amountRial }

        val catMap = categories.associateBy { it.id }
        val byCategory = monthTxs
            .filter { it.direction == "OUT" && !it.isInternalTransfer && !it.isAdjustment }
            .groupBy { catMap[it.categoryId]?.nameFa ?: "دسته‌بندی نشده" }
            .mapValues { (_, list) -> list.sumOf { it.amountRial } }
            .toList()
            .sortedByDescending { it.second }

        val byDay = monthTxs
            .filter { !it.isInternalTransfer && !it.isAdjustment }
            .groupBy { JalaliCalendar.fromEpochMillis(it.occurredAt).day }
            .mapValues { (_, list) ->
                val dayIn = list.filter { it.direction == "IN" }.sumOf { it.amountRial }
                val dayOut = list.filter { it.direction == "OUT" }.sumOf { it.amountRial }
                dayIn to dayOut
            }
            .toList()
            .sortedBy { it.first }

        val topMerchants = monthTxs
            .filter { it.direction == "OUT" && it.merchantOrCounterparty.isNotBlank() && !it.isInternalTransfer }
            .groupBy { it.merchantOrCounterparty }
            .mapValues { (_, list) -> list.sumOf { it.amountRial } }
            .toList()
            .sortedByDescending { it.second }
            .take(5)

        return MonthlyReport(
            jalaliYear = year,
            jalaliMonth = month,
            incomeRial = incomeRial,
            expenseRial = expenseRial,
            netRial = incomeRial - expenseRial,
            prevMonthNetRial = prevIn - prevOut,
            feeRial = feeRial,
            internalTransferRial = internalRial,
            adjustmentRial = adjustmentRial,
            categoryBreakdown = byCategory,
            dailyBreakdown = byDay,
            topMerchants = topMerchants
        )
    }

    /** Merge pre-fix duplicate accounts: unknown-bank rows into the sole
     *  known account with same tail; 0000 rows into sole same-bank account. */
    private suspend fun mergeStaleDuplicateAccounts(
        accountId: String,
        now: Long,
        deferred: MutableList<PlainSyncRecord>? = null
    ) {
        val accounts = accountingDao.getBankAccountsOnce(accountId)
        for (acc in accounts) {
            val target = when {
                acc.bankId == IranianBanks.UNKNOWN.id && acc.maskedTail != "0000" ->
                    accounts.filter { it.id != acc.id && it.bankId != IranianBanks.UNKNOWN.id && it.maskedTail == acc.maskedTail }.singleOrNull()
                acc.maskedTail == "0000" && acc.bankId != IranianBanks.UNKNOWN.id ->
                    accounts.filter { it.id != acc.id && it.bankId == acc.bankId && it.maskedTail != "0000" }.singleOrNull()
                else -> null
            } ?: continue
            accountingDao.reassignTransactions(accountId, acc.id, target.id, target.bankId)
            // Carry typed card details over before the duplicate disappears.
            val current = accountingDao.findBankAccountById(target.id) ?: target
            val carried = current.copy(
                cardNumber = current.cardNumber.ifBlank { acc.cardNumber },
                accountNumber = current.accountNumber.ifBlank { acc.accountNumber },
                iban = current.iban.ifBlank { acc.iban },
                expiry = current.expiry.ifBlank { acc.expiry },
                cvv2 = current.cvv2.ifBlank { acc.cvv2 }
            )
            if (carried != current) {
                val saved = carried.copy(updatedAt = now, version = current.version + 1)
                accountingDao.upsertBankAccount(saved)
                emitSyncRecord(SyncRecordSerializer.fromBankAccount(saved), deferred)
            }
            val deletedAcc = acc.copy(deleted = true, hidden = true, updatedAt = now, version = acc.version + 1)
            accountingDao.upsertBankAccount(deletedAcc)
            emitSyncRecord(SyncRecordSerializer.fromBankAccount(deletedAcc), deferred)
            accountingDao.getAccountTransactionsOnce(accountId, target.id)
                .filter { it.updatedAt <= now }
                .forEach { tx ->
                    emitSyncRecord(SyncRecordSerializer.fromTransaction(tx), deferred)
                }
        }
    }

    /**
     * Cleanup for accounts created before this rule (or by pending/rejected
     * senders): with no approved transaction they are hidden and excluded
     * from totals. Rows are kept so approval can restore them.
     */
    private suspend fun hideAccountsWithoutApprovedTransactions(
        accountId: String,
        now: Long,
        deferred: MutableList<PlainSyncRecord>? = null
    ) {
        val approvedAccountIds = accountingDao.getTransactionsOnce(accountId)
            .map { it.bankAccountId }.toSet()
        for (acc in accountingDao.getBankAccountsOnce(accountId)) {
            if (acc.id !in approvedAccountIds && (!acc.hidden || acc.includeInTotal)) {
                val hiddenAcc = acc.copy(
                    hidden = true, includeInTotal = false,
                    updatedAt = now, version = acc.version + 1
                )
                accountingDao.upsertBankAccount(hiddenAcc)
                emitSyncRecord(SyncRecordSerializer.fromBankAccount(hiddenAcc), deferred)
            }
        }
    }

    private suspend fun findOrCreateBankAccountCached(
        accountId: String,
        bankId: String,
        maskedTail: String?,
        now: Long,
        cache: MutableMap<String, BankAccountEntity>,
        deferred: MutableList<PlainSyncRecord>? = null,
        visible: Boolean = true
    ): BankAccountEntity {
        val tail = maskedTail?.takeLast(4).orEmpty().ifBlank { "0000" }
        val key = "$bankId|$tail"
        cache[key]?.let { return it }
        // Dedupe: no-tail messages (e.g. Blu) join the sole known account of
        // the same bank instead of creating a separate 0000 account; an
        // unknown-bank tail joins the sole known account with that tail.
        if (tail == "0000") {
            cache.values.filter { it.bankId == bankId && it.maskedTail != "0000" }
                .singleOrNull()?.let { cache[key] = it; return it }
        }
        if (bankId == IranianBanks.UNKNOWN.id && tail != "0000") {
            cache.values.filter { it.bankId != IranianBanks.UNKNOWN.id && it.maskedTail == tail }
                .singleOrNull()?.let { cache[key] = it; return it }
        }
        // M-03: the unique (accountId, bankId, maskedTail) index is the
        // last line of defence; look the row up before inserting so a
        // cache miss can never create a duplicate account.
        accountingDao.findBankAccountByKey(accountId, bankId, tail)?.let {
            cache[key] = it
            return it
        }
        val bank = IranianBanks.byId(bankId)
        val created = BankAccountEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            bankId = bankId,
            displayName = if (tail == "0000") bank.nameFa else "${bank.shortNameFa} (${tail})",
            maskedTail = tail,
            includeInTotal = visible,
            hidden = !visible,
            createdAt = now,
            updatedAt = now
        )
        accountingDao.upsertBankAccount(created)
        cache[key] = created
        // Pending/rejected senders never publish an account; approval emits it.
        if (visible) emitSyncRecord(SyncRecordSerializer.fromBankAccount(created), deferred)
        return created
    }

    private suspend fun findOrCreateBankAccount(
        accountId: String,
        bankId: String,
        maskedTail: String?,
        now: Long
    ): BankAccountEntity {
        val tail = maskedTail?.takeLast(4).orEmpty().ifBlank { "0000" }
        val existing = accountingDao.getBankAccountsOnce(accountId)
            .firstOrNull { it.bankId == bankId && it.maskedTail == tail }
        if (existing != null) return existing
        val bank = IranianBanks.byId(bankId)
        val created = BankAccountEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            bankId = bankId,
            displayName = if (tail == "0000") bank.nameFa else "${bank.shortNameFa} (${tail})",
            maskedTail = tail,
            includeInTotal = true,
            createdAt = now,
            updatedAt = now
        )
        accountingDao.upsertBankAccount(created)
        emitSyncRecord(SyncRecordSerializer.fromBankAccount(created))
        return created
    }

    companion object {
        private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
        private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        private const val OTP_MATCH_WINDOW_MS = 15L * 60L * 1000L
        fun totalBalanceRial(accounts: List<BankAccountEntity>): Long =
            accounts.filter { !it.deleted && !it.hidden && it.includeInTotal }
                .fold(0L) { acc, a -> acc + a.latestBalanceRial }
    }
}
