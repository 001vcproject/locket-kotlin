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
 * Notebook module actions (notes, reminders, debts/checks) extracted from
 * LocketViewModel (M17). Behavior unchanged, via [VmActionHost].
 */
class NotebookActions(private val host: VmActionHost) {

    fun computePerPersonPositions(debtList: List<DebtEntity>): List<PersonNetPosition> =
        host.container.notebookRepository?.computePerPersonPositions(debtList) ?: emptyList()

    fun decryptNoteSafe(note: NoteEntity): DecryptedNote {
        // H-05: no key/repository is a decrypt failure, not an empty note.
        val dek = host.activeDek()
            ?: return DecryptedNote(note, "", emptyList(), decryptFailed = true)
        val repo = host.container.notebookRepository
            ?: return DecryptedNote(note, "", emptyList(), decryptFailed = true)
        return repo.decryptNote(note, dek)
    }

    fun saveNote(
        existing: NoteEntity? = null,
        title: String,
        noteType: String,
        bodyText: String = "",
        checklistItems: List<ChecklistItem> = emptyList(),
        onSaved: (NoteEntity) -> Unit = {}
    ) {
        val accId = host.settings.value.activeAccountId ?: return
        val dek = host.activeDek() ?: return
        val repo = host.container.notebookRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            val saved = repo.saveNote(accId, dek, existing, title, noteType, bodyText, checklistItems)
            onSaved(saved)
        }
    }

    fun toggleNotePin(note: NoteEntity) { host.scope.launch(Dispatchers.IO) { host.container.notebookRepository?.togglePin(note) } }
    fun toggleNoteArchive(note: NoteEntity) { host.scope.launch(Dispatchers.IO) { host.container.notebookRepository?.toggleArchive(note) } }
    fun trashNote(note: NoteEntity) { host.scope.launch(Dispatchers.IO) { host.container.notebookRepository?.moveToTrash(note) } }
    fun restoreNote(note: NoteEntity) { host.scope.launch(Dispatchers.IO) { host.container.notebookRepository?.restoreFromTrash(note) } }
    fun deleteNoteForever(note: NoteEntity) { host.scope.launch(Dispatchers.IO) { host.container.notebookRepository?.deleteNoteForever(note) } }

    fun saveReminder(
        title: String,
        kind: ReminderKind,
        date: JalaliDate,
        hour: Int,
        minute: Int,
        recurrence: String,
        customDays: Int = 0,
        advanceMin: Int = 0,
        amountToman: Long? = null,
        birthYear: Int? = null,
        notes: String = "",
        existing: ReminderEntity? = null,
        onDone: (AppError?) -> Unit = {}
    ) {
        val accId = host.settings.value.activeAccountId ?: run {
            host.emitToast(host.string(R.string.toast_no_active_account))
            return
        }
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val res = repo.saveReminder(
                accountId = accId, title = title, kind = kind, date = date, hour = hour, minute = minute,
                recurrence = recurrence, customDays = customDays, advanceNoticeMinutes = advanceMin,
                amountRial = amountToman?.let { Money.tomanToRial(it) }, birthYearJalali = birthYear,
                notes = notes, existing = existing
            )
            when (res) {
                is AppResult.Ok -> {
                    // T12: NotebookRepository already schedules the OS alarm via ReminderScheduler.
                    host.emitToast(if (existing != null) host.string(R.string.toast_reminder_updated) else host.string(R.string.toast_reminder_saved))
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun snoozeReminder(r: ReminderEntity, minutes: Int) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.snoozeReminder(r, minutes)
            host.emitToast(host.string(R.string.toast_reminder_snoozed))
        }
    }

    fun completeReminder(r: ReminderEntity) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val updated = repo.completeOrAdvanceReminder(r)
            host.emitToast(if (updated.completed) host.string(R.string.toast_reminder_done) else host.string(R.string.toast_reminder_next_set))
        }
    }

    fun deleteReminder(id: String, onDeleted: (ReminderEntity?) -> Unit = {}) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val snapshot = repo.deleteReminder(id)
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDeleted(snapshot) }
        }
    }

    fun restoreReminder(snapshot: ReminderEntity) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.restoreReminder(snapshot)
            host.emitToast(host.string(R.string.toast_reminder_restored))
        }
    }

    fun saveDebt(
        itemKind: String,
        direction: String,
        personName: String,
        title: String,
        amountToman: Long,
        dueDate: JalaliDate,
        installmentCount: Int,
        bankId: String? = null,
        checkTail: String? = null,
        note: String = "",
        existing: DebtEntity? = null,
        onDone: (AppError?) -> Unit
    ) {
        val accId = host.settings.value.activeAccountId ?: run {
            host.emitToast(host.string(R.string.toast_no_active_account))
            return
        }
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val res = repo.saveDebtOrCheck(
                accId, itemKind, direction, personName, title, Money.tomanToRial(amountToman),
                dueDate, installmentCount, bankId, checkTail, note, existing
            )
            when (res) {
                is AppResult.Ok -> {
                    host.emitToast(if (existing != null) host.string(R.string.toast_changes_saved) else host.string(R.string.toast_item_created))
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun recordCashSettlement(debtId: String, amountToman: Long, note: String, onDone: (AppError?) -> Unit) {
        val accId = host.settings.value.activeAccountId ?: run {
            host.emitToast(host.string(R.string.toast_no_active_account))
            return
        }
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val res = repo.recordPayment(
                accountId = accId, debtId = debtId, amountRial = Money.tomanToRial(amountToman),
                sourceKind = "CASH", note = note
            )
            when (res) {
                is AppResult.Ok -> {
                    host.emitToast(host.string(R.string.toast_cash_settlement_recorded))
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun confirmLinkSuggestion(s: LinkSuggestion) {
        val accId = host.settings.value.activeAccountId ?: run {
            host.emitToast(host.string(R.string.toast_no_active_account))
            return
        }
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val res = repo.recordPayment(
                accountId = accId, debtId = s.debt.id, amountRial = s.transaction.amountRial
                    .coerceAtMost(s.debt.totalAmountRial - s.debt.paidAmountRial),
                sourceKind = "BANK_LINK", linkedTransactionId = s.transaction.id,
                paidAt = s.transaction.occurredAt, note = "اتصال تأییدشده به تراکنش بانکی"
            )
            when (res) {
                is AppResult.Ok -> host.emitToast(host.string(R.string.toast_tx_linked_to_debt))
                is AppResult.Err -> AppErrorHandler.show(res.error, host::emitToast)
            }
        }
    }

    fun rejectLinkSuggestion(s: LinkSuggestion) {
        val accId = host.settings.value.activeAccountId ?: return
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.rejectLinkSuggestion(accId, s.transaction.id, s.debt.id)
            host.removeLinkSuggestion(s.transaction.id, s.debt.id)
        }
    }

    fun undoDebtPayment(paymentId: String) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.undoPayment(paymentId)
            host.emitToast(host.string(R.string.toast_payment_undone))
        }
    }

    fun updateCheckStatus(debt: DebtEntity, status: String) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            val applied = repo.updateCheckStatus(debt, status)
            host.emitToast(
                if (applied) host.string(R.string.toast_check_status_updated)
                else host.string(R.string.toast_check_status_invalid)
            )
        }
    }

    fun deleteDebt(debt: DebtEntity) {
        val repo = host.requireNotebookRepo() ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.deleteDebtAndFreeLinks(debt)
            host.emitToast(host.string(R.string.toast_deleted_tx_freed))
        }
    }
}
