package com.example.ui.viewmodel

import com.example.R
import com.example.core.account.*
import com.example.core.data.*
import com.example.core.notifications.LocketNotifications
import com.example.core.util.*
import com.example.modules.accounting.*
import com.example.modules.notebook.*
import com.example.modules.vault.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Accounting module actions extracted from LocketViewModel (M17). Behavior unchanged:
 * same repository calls, toasts and callbacks, via [VmActionHost].
 */
class AccountingActions(private val host: VmActionHost) {

    fun computeMonthlyReport(
        year: Int,
        month: Int,
        txs: List<BankTransactionEntity>,
        cats: List<CategoryEntity>
    ): MonthlyReport = host.container.accountingRepository?.computeMonthlyReport(year, month, txs, cats)
        ?: MonthlyReport(year, month, 0L, 0L, 0L, 0L, 0L, 0L, 0L, emptyList(), emptyList(), emptyList())

    fun importSmsTextBlock(sender: String, rawText: String, onDone: (ImportProgress) -> Unit = {}) {
        val accId = host.settings.value.activeAccountId ?: return
        val repo = host.container.accountingRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            val result = repo.ingestRawTextBlock(
                accountId = accId,
                defaultSender = sender,
                rawBlock = rawText,
                onTxRecorded = { tx ->
                    if (host.settings.value.silentTransactionNotifications) {
                        LocketNotifications.showSilentTransactionNotification(host.application(), tx.id)
                    }
                }
            )
            onDone(result)
        }
    }

    fun importLastThreeMonthsSms(onDone: (ImportProgress) -> Unit = {}) {
        val accId = host.settings.value.activeAccountId ?: return
        val repo = host.container.accountingRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            val since = System.currentTimeMillis() - DirectAndroidSmsSource.THREE_MONTHS_MS
            val messages = repo.smsSource.readMessagesInWindow(since)
            if (messages.isEmpty()) {
                val empty = ImportProgress(active = false, processed = 0, total = 0, finished = true)
                host.setImportProgress(empty)
                host.emitToast(host.string(R.string.toast_no_sms_found))
                onDone(empty)
                return@launch
            }
            val result = repo.importMessages(
                accountId = accId,
                messages = messages,
                windowSinceMillis = since,
                detectInternalTransfers = host.settings.value.detectInternalTransfers,
                autoSuggest = host.settings.value.autoCategorySuggestions,
                onTxRecorded = { tx ->
                    if (host.settings.value.silentTransactionNotifications) {
                        LocketNotifications.showSilentTransactionNotification(host.application(), tx.id)
                    }
                }
            )
            onDone(result)
        }
    }

    fun cancelSmsImport() {
        host.container.accountingRepository?.cancelImport()
    }

    fun approveSender(sender: BankSenderEntity) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val activated = repo.approveSender(sender)
            if (activated > 0) {
                host.emitToast("فرستنده «${sender.senderAddress}» تأیید شد (${PersianFormat.formatInt(activated)} تراکنش فعال شد).")
            } else {
                host.emitToast("فرستنده «${sender.senderAddress}» تأیید شد.")
            }
        }
    }

    fun resolveReviewItem(
        item: ReviewQueueEntity,
        approveAsTransaction: Boolean,
        direction: String = "OUT",
        amountToman: Long? = null,
        merchant: String = ""
    ) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val rial = amountToman?.takeIf { it > 0L }?.let { Money.tomanToRial(it) }
            repo.resolveReviewItem(
                item = item,
                approveAsTransaction = approveAsTransaction,
                direction = direction,
                amountRial = rial,
                merchant = merchant
            )
            host.emitToast(if (approveAsTransaction) host.string(R.string.toast_tx_approved) else host.string(R.string.toast_review_ignored))
        }
    }

    fun rejectSender(sender: BankSenderEntity) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.rejectSender(sender)
            host.emitToast(host.string(R.string.toast_sender_rejected))
        }
    }

    fun revokeSender(sender: BankSenderEntity) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.revokeSender(sender)
            host.emitToast(host.string(R.string.toast_sender_revoked))
        }
    }

    fun updateBankAccount(acc: BankAccountEntity) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.updateBankAccount(acc)
            host.emitToast(host.string(R.string.toast_account_saved))
        }
    }

    fun updateTransaction(tx: BankTransactionEntity, categoryId: String?, reason: String) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.updateTransactionDetails(tx, categoryId, reason)
            host.emitToast(host.string(R.string.toast_tx_details_saved))
        }
    }

    fun acceptSuggestion(tx: BankTransactionEntity) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.acceptSuggestedCategory(tx)
            host.emitToast(host.string(R.string.toast_category_suggestion_approved))
        }
    }

    fun unmarkInternalTransfer(txId: String) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.unmarkInternalTransfer(txId)
            host.emitToast(host.string(R.string.toast_internal_transfer_unmarked))
        }
    }

    fun confirmAdjustment(disc: DiscrepancyEntity) {
        val repo = host.requireAccountingRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.confirmDiscrepancyAdjustment(disc)
            host.emitToast(host.string(R.string.toast_adjustment_confirmed))
        }
    }

    fun addCategory(nameFa: String, kind: String) {
        val accId = host.settings.value.activeAccountId ?: return
        val repo = host.container.accountingRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val r = repo.addCategory(accId, nameFa, kind)) {
                is AppResult.Ok -> host.emitToast(host.string(R.string.toast_category_added))
                is AppResult.Err -> AppErrorHandler.show(r.error, host::emitToast)
            }
        }
    }

    fun renameCategory(cat: CategoryEntity, newName: String) {
        val repo = host.container.accountingRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.renameCategory(cat, newName)
            host.emitToast(host.string(R.string.toast_category_renamed))
        }
    }

    fun toggleCategoryHidden(cat: CategoryEntity) {
        val repo = host.container.accountingRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.toggleCategoryHidden(cat)
            host.emitToast(if (cat.hidden) host.string(R.string.toast_category_shown) else host.string(R.string.toast_category_hidden))
        }
    }
}
