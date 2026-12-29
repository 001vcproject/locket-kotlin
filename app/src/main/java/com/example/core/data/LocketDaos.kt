package com.example.core.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountingDao {
    @Query("SELECT * FROM bank_senders WHERE accountId = :accountId AND deleted = 0 ORDER BY lastMessageAt DESC")
    fun observeSenders(accountId: String): Flow<List<BankSenderEntity>>

    @Query("SELECT * FROM bank_senders WHERE accountId = :accountId AND deleted = 0")
    suspend fun getSendersOnce(accountId: String): List<BankSenderEntity>

    @Query("SELECT * FROM bank_senders WHERE accountId = :accountId AND senderAddress = :sender LIMIT 1")
    suspend fun findSender(accountId: String, sender: String): BankSenderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSender(sender: BankSenderEntity)

    @Query("SELECT * FROM bank_senders WHERE id = :id LIMIT 1")
    suspend fun findSenderById(id: String): BankSenderEntity?

    // Only accounts backed by at least one approved (non-pending) transaction
    // are ever shown. Accounts created while a sender is PENDING, and stale
    // accounts left behind by REJECTED senders, stay invisible (and out of
    // totals) until approval activates a transaction on them.
    @Query("""
        SELECT * FROM bank_accounts
        WHERE accountId = :accountId AND deleted = 0
          AND EXISTS (
              SELECT 1 FROM bank_transactions
              WHERE bank_transactions.accountId = bank_accounts.accountId
                AND bank_transactions.bankAccountId = bank_accounts.id
                AND bank_transactions.deleted = 0
                AND bank_transactions.pendingApproval = 0
          )
        ORDER BY hidden ASC, latestBalanceRial DESC
    """)
    fun observeBankAccounts(accountId: String): Flow<List<BankAccountEntity>>

    @Query("SELECT * FROM bank_accounts WHERE accountId = :accountId AND deleted = 0")
    suspend fun getBankAccountsOnce(accountId: String): List<BankAccountEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBankAccount(account: BankAccountEntity)

    @Query("SELECT * FROM bank_accounts WHERE id = :id LIMIT 1")
    suspend fun findBankAccountById(id: String): BankAccountEntity?

    /** M-03: lookup by the unique (accountId, bankId, maskedTail) key, tombstones included. */
    @Query("SELECT * FROM bank_accounts WHERE accountId = :accountId AND bankId = :bankId AND maskedTail = :maskedTail LIMIT 1")
    suspend fun findBankAccountByKey(accountId: String, bankId: String, maskedTail: String): BankAccountEntity?

    /** M-04: tombstone-inclusive lookups for sync conflict resolution. */
    @Query("SELECT * FROM bank_senders WHERE accountId = :accountId")
    suspend fun getSendersIncludingDeleted(accountId: String): List<BankSenderEntity>

    @Query("SELECT * FROM bank_accounts WHERE accountId = :accountId")
    suspend fun getBankAccountsIncludingDeleted(accountId: String): List<BankAccountEntity>

    @Query("SELECT * FROM tx_categories WHERE accountId = :accountId")
    suspend fun getCategoriesIncludingDeleted(accountId: String): List<CategoryEntity>

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND deleted = 0 AND pendingApproval = 0 ORDER BY occurredAt DESC")
    fun observeTransactions(accountId: String): Flow<List<BankTransactionEntity>>

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND deleted = 0 AND pendingApproval = 0 ORDER BY occurredAt DESC")
    suspend fun getTransactionsOnce(accountId: String): List<BankTransactionEntity>

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND bankAccountId = :bankAccountId AND deleted = 0 AND pendingApproval = 0 ORDER BY occurredAt DESC")
    suspend fun getAccountTransactionsOnce(accountId: String, bankAccountId: String): List<BankTransactionEntity>

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND senderAddress = :senderAddress AND pendingApproval = 1 AND deleted = 0")
    suspend fun getPendingTransactionsForSender(accountId: String, senderAddress: String): List<BankTransactionEntity>

    // Sender matching is canonical-address + bank in Kotlin (address
    // spellings vary, bulk numbers are shared), so callers load the
    // pending set and filter instead of matching the raw address in SQL.
    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND pendingApproval = 1 AND deleted = 0")
    suspend fun getPendingTransactions(accountId: String): List<BankTransactionEntity>

    @Query("UPDATE bank_transactions SET pendingApproval = 0, updatedAt = :updatedAt, version = version + 1 WHERE accountId = :accountId AND senderAddress = :senderAddress AND pendingApproval = 1 AND deleted = 0")
    suspend fun approvePendingTransactionsForSender(accountId: String, senderAddress: String, updatedAt: Long): Int

    @Query("DELETE FROM bank_transactions WHERE accountId = :accountId AND senderAddress = :senderAddress AND pendingApproval = 1")
    suspend fun discardPendingTransactionsForSender(accountId: String, senderAddress: String): Int

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND senderAddress = :senderAddress AND deleted = 0")
    suspend fun getTransactionsForSender(accountId: String, senderAddress: String): List<BankTransactionEntity>

    @Query("UPDATE bank_transactions SET pendingApproval = 1, updatedAt = :updatedAt, version = version + 1 WHERE accountId = :accountId AND senderAddress = :senderAddress AND deleted = 0 AND pendingApproval = 0")
    suspend fun hideTransactionsForSender(accountId: String, senderAddress: String, updatedAt: Long): Int

    @Query("SELECT * FROM bank_transactions WHERE id = :id LIMIT 1")
    suspend fun findTransactionById(id: String): BankTransactionEntity?

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId AND fingerprint = :fp LIMIT 1")
    suspend fun findTransactionByFingerprint(accountId: String, fp: String): BankTransactionEntity?

    @Query("SELECT * FROM bank_transactions WHERE accountId = :accountId")
    suspend fun getTransactionsIncludingDeleted(accountId: String): List<BankTransactionEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM bank_transactions WHERE accountId = :accountId AND fingerprint = :fp)")
    suspend fun hasFingerprint(accountId: String, fp: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransactionIgnore(tx: BankTransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransaction(tx: BankTransactionEntity)

    @Query("SELECT * FROM tx_categories WHERE accountId = :accountId AND deleted = 0 ORDER BY kind, sortOrder, nameFa")
    fun observeCategories(accountId: String): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM tx_categories WHERE accountId = :accountId AND deleted = 0")
    suspend fun getCategoriesOnce(accountId: String): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategories(items: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategory(item: CategoryEntity)

    @Query("SELECT * FROM tx_categories WHERE id = :id LIMIT 1")
    suspend fun findCategoryById(id: String): CategoryEntity?

    @Query("SELECT * FROM suggestion_rules WHERE accountId = :accountId")
    suspend fun getSuggestionRules(accountId: String): List<SuggestionRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSuggestionRule(rule: SuggestionRuleEntity)

    @Query("SELECT * FROM suggestion_rules WHERE id = :id LIMIT 1")
    suspend fun findSuggestionRuleById(id: String): SuggestionRuleEntity?

    @Query("SELECT * FROM sms_review_queue WHERE accountId = :accountId AND resolved = 0 ORDER BY receivedAt DESC")
    fun observeReviewQueue(accountId: String): Flow<List<ReviewQueueEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReviewItem(item: ReviewQueueEntity)

    @Query("DELETE FROM sms_review_queue WHERE accountId = :accountId AND senderAddress = :sender AND receivedAt = :receivedAt")
    suspend fun deleteReviewItemsFor(accountId: String, sender: String, receivedAt: Long)

    @Query("DELETE FROM sms_review_queue WHERE accountId = :accountId AND senderAddress = :senderAddress")
    suspend fun deleteReviewItemsForSender(accountId: String, senderAddress: String): Int

    @Query("SELECT * FROM sms_review_queue WHERE accountId = :accountId")
    suspend fun getReviewItemsOnce(accountId: String): List<ReviewQueueEntity>

    @Query("DELETE FROM sms_review_queue WHERE id = :id")
    suspend fun deleteReviewItemById(id: String)

    @Query("SELECT * FROM balance_discrepancies WHERE accountId = :accountId AND resolved = 0 ORDER BY detectedAt DESC")
    fun observeDiscrepancies(accountId: String): Flow<List<DiscrepancyEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDiscrepancyIgnore(item: DiscrepancyEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDiscrepancy(item: DiscrepancyEntity)

    @Query("SELECT * FROM otp_merchant_hints WHERE accountId = :accountId AND expiresAt > :now")
    suspend fun getActiveOtpHints(accountId: String, now: Long): List<OtpMerchantHintEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOtpHint(hint: OtpMerchantHintEntity)

    @Query("DELETE FROM otp_merchant_hints WHERE expiresAt <= :now")
    suspend fun purgeExpiredOtpHints(now: Long)

    @Query("DELETE FROM bank_transactions WHERE accountId = :accountId")
    suspend fun deleteTransactionsForAccount(accountId: String)

    @Query("UPDATE bank_transactions SET bankAccountId = :toId, bankId = :bankId WHERE accountId = :accountId AND bankAccountId = :fromId")
    suspend fun reassignTransactions(accountId: String, fromId: String, toId: String, bankId: String)

    @Query("UPDATE balance_discrepancies SET bankAccountId = :toId WHERE accountId = :accountId AND bankAccountId = :fromId")
    suspend fun reassignDiscrepancies(accountId: String, fromId: String, toId: String)

    @Query("DELETE FROM bank_accounts WHERE id = :id")
    suspend fun deleteBankAccountById(id: String)

    @Query("DELETE FROM bank_senders WHERE id = :id")
    suspend fun deleteSenderById(id: String)

    @Query("DELETE FROM bank_transactions WHERE id = :id")
    suspend fun deleteTransactionById(id: String)

    @Query("DELETE FROM bank_accounts WHERE accountId = :accountId")
    suspend fun deleteBankAccountsForAccount(accountId: String)

    @Query("DELETE FROM bank_senders WHERE accountId = :accountId")
    suspend fun deleteSendersForAccount(accountId: String)
}

@Dao
interface NotebookDao {
    @Query("SELECT * FROM notes WHERE accountId = :accountId AND deleted = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeNotes(accountId: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE accountId = :accountId AND deleted = 0")
    suspend fun getNotesOnce(accountId: String): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE accountId = :accountId")
    suspend fun getNotesIncludingDeleted(accountId: String): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1")
    suspend fun findNoteById(id: String): NoteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNote(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteNotePermanently(id: String)

    @Query("SELECT * FROM reminders WHERE accountId = :accountId AND deleted = 0 ORDER BY completed ASC, nextTriggerAt ASC")
    fun observeReminders(accountId: String): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE accountId = :accountId AND deleted = 0")
    suspend fun getRemindersOnce(accountId: String): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE accountId = :accountId")
    suspend fun getRemindersIncludingDeleted(accountId: String): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE completed = 0 AND deleted = 0")
    suspend fun getAllPendingRemindersAcrossAccounts(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE id = :id LIMIT 1")
    suspend fun findReminderById(id: String): ReminderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminder(reminder: ReminderEntity)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteReminderPermanently(id: String)

    @Query("SELECT * FROM debts WHERE accountId = :accountId AND deleted = 0 ORDER BY status ASC, dueJalaliYear ASC, dueJalaliMonth ASC, dueJalaliDay ASC")
    fun observeDebts(accountId: String): Flow<List<DebtEntity>>

    @Query("SELECT * FROM debts WHERE accountId = :accountId AND deleted = 0")
    suspend fun getDebtsOnce(accountId: String): List<DebtEntity>

    @Query("SELECT * FROM debts WHERE accountId = :accountId")
    suspend fun getDebtsIncludingDeleted(accountId: String): List<DebtEntity>

    @Query("SELECT * FROM debts WHERE id = :id LIMIT 1")
    suspend fun findDebtById(id: String): DebtEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDebt(debt: DebtEntity)

    @Query("SELECT * FROM debt_payments WHERE accountId = :accountId ORDER BY paidAt DESC")
    fun observeDebtPayments(accountId: String): Flow<List<DebtPaymentEntity>>

    @Query("SELECT * FROM debt_payments WHERE debtId = :debtId AND undone = 0")
    suspend fun getActivePaymentsForDebt(debtId: String): List<DebtPaymentEntity>

    /** H-06: backup includes undone payments so restore cannot resurrect them. */
    @Query("SELECT * FROM debt_payments WHERE debtId = :debtId")
    suspend fun getAllPaymentsForDebt(debtId: String): List<DebtPaymentEntity>

    @Query("SELECT * FROM debt_payments WHERE accountId = :accountId")
    suspend fun getPaymentsOnce(accountId: String): List<DebtPaymentEntity>

    @Query("SELECT * FROM debt_payments WHERE id = :id LIMIT 1")
    suspend fun findPaymentById(id: String): DebtPaymentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPayment(payment: DebtPaymentEntity)

    @Query("SELECT * FROM rejected_link_suggestions WHERE accountId = :accountId")
    suspend fun getRejectedLinks(accountId: String): List<RejectedLinkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRejectedLink(item: RejectedLinkEntity)
}

@Dao
interface VaultDao {
    @Query("SELECT * FROM vault_items WHERE accountId = :accountId AND deleted = 0 ORDER BY favorite DESC, updatedAt DESC")
    fun observeVaultItems(accountId: String): Flow<List<VaultItemEntity>>

    @Query("SELECT * FROM vault_items WHERE accountId = :accountId AND deleted = 0")
    suspend fun getVaultItemsOnce(accountId: String): List<VaultItemEntity>

    @Query("SELECT * FROM vault_items WHERE accountId = :accountId")
    suspend fun getVaultItemsIncludingDeleted(accountId: String): List<VaultItemEntity>

    @Query("SELECT * FROM vault_items WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): VaultItemEntity?

    @Query("SELECT * FROM vault_items WHERE accountId = :accountId AND parentId = :parentId AND deleted = 0")
    suspend fun getChildrenOnce(accountId: String, parentId: String): List<VaultItemEntity>

    @Query("SELECT * FROM vault_items WHERE accountId = :accountId AND parentId = :parentId")
    suspend fun getChildrenIncludingDeleted(accountId: String, parentId: String): List<VaultItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItem(item: VaultItemEntity)

    @Query("DELETE FROM vault_items WHERE id = :id")
    suspend fun deletePermanently(id: String)
}

@Dao
interface AlertsDao {
    @Query("SELECT * FROM app_alerts WHERE accountId = :accountId ORDER BY createdAt DESC")
    fun observeAlerts(accountId: String): Flow<List<AppAlertEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlertIgnore(alert: AppAlertEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlert(alert: AppAlertEntity)

    @Query("UPDATE app_alerts SET read = 1 WHERE accountId = :accountId")
    suspend fun markAllRead(accountId: String)

    @Query("UPDATE app_alerts SET read = 1 WHERE id = :id")
    suspend fun markRead(id: String)
}

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_outbox WHERE accountId = :accountId ORDER BY enqueuedAt ASC LIMIT :limit")
    suspend fun getOutboxBatch(accountId: String, limit: Int): List<SyncOutboxEntity>

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE accountId = :accountId")
    suspend fun countOutbox(accountId: String): Int

    @Query("SELECT COUNT(*) FROM sync_outbox")
    suspend fun countAllOutbox(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOutboxItem(item: SyncOutboxEntity)

    /**
     * Version-guarded outbox upsert (single atomic statement, no
     * check-then-write race): an older/equal-but-older-timestamp envelope
     * can never overwrite a newer queued one. Without this, a slow
     * re-enqueue of a stale snapshot (e.g. seed-all racing a fresh edit)
     * silently replaced the newer ciphertext in the outbox and the edit
     * never reached the server. INSERT..SELECT..WHERE NOT EXISTS is used
     * instead of ON CONFLICT DO UPDATE so it also works on the older
     * SQLite versions shipped with minSdk devices / Robolectric.
     */
    @Query(
        """INSERT OR REPLACE INTO sync_outbox
           (accountId, recordType, recordId, ciphertextBase64, ivBase64,
            version, updatedAt, deleted, originDeviceId, enqueuedAt)
           SELECT :accountId, :recordType, :recordId, :ciphertextBase64, :ivBase64,
                  :version, :updatedAt, :deleted, :originDeviceId, :enqueuedAt
           WHERE NOT EXISTS (
               SELECT 1 FROM sync_outbox
               WHERE accountId = :accountId AND recordType = :recordType
                 AND recordId = :recordId
                 AND (version > :version
                      OR (version = :version AND updatedAt > :updatedAt))
           )"""
    )
    suspend fun upsertOutboxItemIfNewer(
        accountId: String,
        recordType: String,
        recordId: String,
        ciphertextBase64: String,
        ivBase64: String,
        version: Long,
        updatedAt: Long,
        deleted: Boolean,
        originDeviceId: String,
        enqueuedAt: Long
    )

    @Query("DELETE FROM sync_outbox WHERE accountId = :accountId AND recordType = :recordType AND recordId = :recordId")
    suspend fun deleteOutboxItem(accountId: String, recordType: String, recordId: String)

    @Query("DELETE FROM sync_outbox WHERE accountId = :accountId AND recordType = :recordType AND recordId = :recordId AND version = :version")
    suspend fun deleteOutboxItemIfVersion(accountId: String, recordType: String, recordId: String, version: Long): Int

    @Query("SELECT * FROM sync_quarantine WHERE accountId = :accountId ORDER BY timestamp DESC")
    suspend fun getQuarantined(accountId: String): List<SyncQuarantineEntity>

    @Query("SELECT COUNT(*) FROM sync_quarantine WHERE accountId = :accountId")
    suspend fun countQuarantined(accountId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuarantine(item: SyncQuarantineEntity)

    @Query("DELETE FROM sync_quarantine WHERE accountId = :accountId AND recordType = :recordType AND recordId = :recordId")
    suspend fun deleteQuarantineItem(accountId: String, recordType: String, recordId: String)

    @Query("SELECT lastPulledAt FROM sync_meta WHERE accountId = :accountId LIMIT 1")
    suspend fun getLastPulledAt(accountId: String): Long?

    @Query("SELECT lastPulledSeq FROM sync_meta WHERE accountId = :accountId LIMIT 1")
    suspend fun getLastPulledSeq(accountId: String): Long?

    @Query("SELECT * FROM sync_meta WHERE accountId = :accountId LIMIT 1")
    suspend fun getMeta(accountId: String): SyncMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(meta: SyncMetaEntity)
}

@Dao
interface AssetsDao {
    @Query("SELECT * FROM other_assets WHERE accountId = :accountId AND deleted = 0 ORDER BY updatedAt DESC")
    fun observeOtherAssets(accountId: String): Flow<List<OtherAssetEntity>>

    @Query("SELECT * FROM other_assets WHERE accountId = :accountId AND deleted = 0")
    suspend fun getOtherAssetsOnce(accountId: String): List<OtherAssetEntity>

    @Query("SELECT * FROM other_assets WHERE accountId = :accountId")
    suspend fun getOtherAssetsIncludingDeleted(accountId: String): List<OtherAssetEntity>

    @Query("SELECT * FROM other_assets WHERE id = :id LIMIT 1")
    suspend fun findOtherAssetById(id: String): OtherAssetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOtherAsset(asset: OtherAssetEntity)

    @Query("SELECT * FROM market_rates")
    fun observeMarketRates(): Flow<List<MarketRateEntity>>

    @Query("SELECT * FROM market_rates")
    suspend fun getMarketRatesOnce(): List<MarketRateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMarketRates(rates: List<MarketRateEntity>)
}
