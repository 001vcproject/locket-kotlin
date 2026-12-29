package com.example.modules.notebook

import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.data.*
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.PersianFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs

data class ChecklistItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val checked: Boolean = false
)

data class DecryptedNote(
    val entity: NoteEntity,
    val bodyText: String,
    val checklistItems: List<ChecklistItem>,
    /**
     * H-05: true when the stored body could not be decrypted/parsed.
     * bodyText/checklistItems are then meaningless placeholders and the
     * editor must disable saving so the good ciphertext is never
     * overwritten with an empty fallback.
     */
    val decryptFailed: Boolean = false
) {
    val checklistDoneCount: Int get() = checklistItems.count { it.checked }
    val checklistTotalCount: Int get() = checklistItems.size
    val checklistProgress: Float
        get() = if (checklistItems.isEmpty()) 0f else checklistDoneCount.toFloat() / checklistItems.size
}

data class JalaliInstallment(
    val index: Int,
    val year: Int,
    val month: Int,
    val day: Int,
    val amountRial: Long,
    val paidRial: Long = 0L
) {
    val remainingRial: Long get() = (amountRial - paidRial).coerceAtLeast(0L)
    val isPaid: Boolean get() = remainingRial == 0L
    val date: JalaliDate get() = JalaliDate(year, month, day)
}

data class LinkSuggestion(
    val transaction: BankTransactionEntity,
    val debt: DebtEntity,
    val diffRial: Long
)

data class PersonNetPosition(
    val personName: String,
    val owedToMeRial: Long,
    val iOweRial: Long
) {
    val netRial: Long get() = owedToMeRial - iOweRial // positive = they owe me
}

enum class ReminderKind(val id: String, val labelFa: String, val exemptFromQuietHours: Boolean = false) {
    BIRTHDAY("BIRTHDAY", "تولد"),
    APPOINTMENT("APPOINTMENT", "قرار و جلسه"),
    ANNIVERSARY("ANNIVERSARY", "سالگرد ازدواج"),
    MEMORIAL("MEMORIAL", "سالگرد و یادبود"),
    BILL_RENT("BILL_RENT", "قبض و اجاره"),
    EXPIRY("EXPIRY", "انقضای مدرک، بیمه یا گارانتی"),
    SUBSCRIPTION("SUBSCRIPTION", "تمدید اشتراک"),
    MEDICATION("MEDICATION", "دارو", exemptFromQuietHours = true),
    VEHICLE("VEHICLE", "سرویس خودرو"),
    TRAVEL("TRAVEL", "سفر"),
    FOLLOW_UP("FOLLOW_UP", "پیگیری"),
    CUSTOM("CUSTOM", "سفارشی");

    companion object {
        fun fromId(id: String): ReminderKind = entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}

/** Single port for scheduling/cancelling OS reminder alarms (mockable in tests, AlarmManager in production). */
interface ReminderScheduler {
    fun schedule(reminder: ReminderEntity)
    fun cancel(reminderId: String)
}

object NoOpReminderScheduler : ReminderScheduler {
    override fun schedule(reminder: ReminderEntity) = Unit
    override fun cancel(reminderId: String) = Unit
}

class NotebookRepository(
    private val notebookDao: NotebookDao,
    private val accountingDao: AccountingDao,
    private val alertsDao: AlertsDao,
    private val onRecordChanged: (suspend (PlainSyncRecord) -> Unit)? = null,
    private val reminderScheduler: ReminderScheduler = NoOpReminderScheduler,
    /**
     * Task B: wraps every mutation (data write + sync hook) in one Room
     * transaction. Production (AppContainer) always passes the open
     * encrypted database; null is only a DAO-only unit-test seam.
     */
    private val database: LocketDatabase? = null,
    /** Fired once after the outermost mutation transaction commits. */
    private val onTransactionCommitted: (suspend () -> Unit)? = null
) {
    private val paymentMutex = Mutex()

    private suspend fun <T> atomic(block: suspend () -> T): T =
        runAtomicMutation(database, onTransactionCommitted, block)

    /**
     * Atomic mutation whose reminder-alarm actions run only AFTER the
     * transaction commits (Task B): an alarm must never be armed or
     * cancelled for a write that later rolls back. Scheduler failures
     * do not fail the committed write; unlock reconcile re-arms alarms.
     */
    private suspend fun <T> mutation(
        block: suspend (afterCommit: MutableList<() -> Unit>) -> T
    ): T {
        val afterCommit = mutableListOf<() -> Unit>()
        val result = atomic { block(afterCommit) }
        afterCommit.forEach { action ->
            runCatching { action() }
                .onFailure {
                    com.example.core.util.SafeLogger.w(
                        "Notebook", "Reminder alarm update failed after commit"
                    )
                }
        }
        return result
    }

    fun observeNotes(accountId: String): Flow<List<NoteEntity>> = notebookDao.observeNotes(accountId)
    fun observeReminders(accountId: String): Flow<List<ReminderEntity>> = notebookDao.observeReminders(accountId)
    fun observeDebts(accountId: String): Flow<List<DebtEntity>> = notebookDao.observeDebts(accountId)
    fun observeDebtPayments(accountId: String): Flow<List<DebtPaymentEntity>> = notebookDao.observeDebtPayments(accountId)

    fun decryptNote(entity: NoteEntity, dek: ByteArray): DecryptedNote {
        val plain = CryptoEngine.decryptString(CipherPayload(entity.bodyEncrypted, entity.bodyIv), dek)
            .getOrNull()
            ?: return DecryptedNote(entity, "", emptyList(), decryptFailed = true)
        return if (entity.noteType == "CHECKLIST") {
            // A decrypted-but-unparseable checklist is also a failure:
            // saving the empty fallback would destroy the stored items.
            val items = parseChecklistJsonStrict(plain)
                ?: return DecryptedNote(entity, "", emptyList(), decryptFailed = true)
            DecryptedNote(entity, "", items)
        } else {
            DecryptedNote(entity, plain, emptyList())
        }
    }

    suspend fun saveNote(
        accountId: String,
        dek: ByteArray,
        existing: NoteEntity? = null,
        title: String,
        noteType: String,
        bodyText: String = "",
        checklistItems: List<ChecklistItem> = emptyList()
    ): NoteEntity {
        val now = System.currentTimeMillis()
        val payload = if (noteType == "CHECKLIST") serializeChecklistJson(checklistItems) else bodyText
        val enc = CryptoEngine.encryptString(payload, dek)
        val entity = NoteEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            accountId = accountId,
            title = title.trim().ifBlank { if (noteType == "CHECKLIST") "چک‌لیست بدون عنوان" else "یادداشت بدون عنوان" },
            noteType = noteType,
            bodyEncrypted = enc.ciphertextBase64,
            bodyIv = enc.ivBase64,
            pinned = existing?.pinned ?: false,
            archived = existing?.archived ?: false,
            trashed = existing?.trashed ?: false,
            trashedAt = existing?.trashedAt,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            version = (existing?.version ?: 0L) + 1L
        )
        return atomic {
            notebookDao.upsertNote(entity)
            onRecordChanged?.invoke(SyncRecordSerializer.fromNote(entity))
            entity
        }
    }

    suspend fun togglePin(note: NoteEntity) = atomic {
        val updated = note.copy(pinned = !note.pinned, updatedAt = System.currentTimeMillis(), version = note.version + 1)
        notebookDao.upsertNote(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromNote(updated))
    }

    suspend fun toggleArchive(note: NoteEntity) = atomic {
        val updated = note.copy(archived = !note.archived, trashed = false, updatedAt = System.currentTimeMillis(), version = note.version + 1)
        notebookDao.upsertNote(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromNote(updated))
    }

    suspend fun moveToTrash(note: NoteEntity) = atomic {
        val updated = note.copy(trashed = true, trashedAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(), version = note.version + 1)
        notebookDao.upsertNote(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromNote(updated))
    }

    suspend fun restoreFromTrash(note: NoteEntity) = atomic {
        val updated = note.copy(trashed = false, trashedAt = null, updatedAt = System.currentTimeMillis(), version = note.version + 1)
        notebookDao.upsertNote(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromNote(updated))
    }

    suspend fun deleteNoteForever(note: NoteEntity) = atomic {
        // M-04: keep a local tombstone. Hard-deleting the row made an older
        // remote copy look brand-new to the sync applier and resurrected it.
        val now = System.currentTimeMillis()
        val tombstone = note.copy(
            deleted = true, trashed = true, trashedAt = now,
            // Wipe the ciphertext: a tombstone must not keep (or re-sync)
            // the deleted body.
            bodyEncrypted = "", bodyIv = "",
            updatedAt = now, version = note.version + 1
        )
        notebookDao.upsertNote(tombstone)
        onRecordChanged?.invoke(SyncRecordSerializer.fromNote(tombstone))
    }

    suspend fun saveReminder(
        accountId: String,
        title: String,
        kind: ReminderKind,
        date: JalaliDate,
        hour: Int,
        minute: Int,
        recurrence: String,
        customDays: Int = 0,
        advanceNoticeMinutes: Int = 0,
        amountRial: Long? = null,
        birthYearJalali: Int? = null,
        notes: String = "",
        existing: ReminderEntity? = null
    ): AppResult<ReminderEntity> {
        if (title.trim().isEmpty()) {
            return AppResult.Err(AppError.Validation("عنوان یادآور را وارد کنید."))
        }
        val now = System.currentTimeMillis()
        val triggerBase = JalaliCalendar.toEpochMillis(date, hour, minute, 0)
        val triggerAt = triggerBase - advanceNoticeMinutes * 60_000L
        val entity = ReminderEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            accountId = accountId,
            title = title.trim(),
            reminderType = kind.id,
            notes = notes.trim(),
            amountRial = amountRial,
            birthYearJalali = birthYearJalali,
            targetJalaliYear = date.year,
            targetJalaliMonth = date.month,
            targetJalaliDay = date.day,
            anchorDay = existing?.anchorDay?.takeIf { it in 1..31 } ?: date.day,
            hourOfDay = hour,
            minuteOfHour = minute,
            recurrence = recurrence,
            customIntervalDays = customDays,
            advanceNoticeMinutes = advanceNoticeMinutes,
            nextTriggerAt = triggerAt,
            completed = existing?.completed ?: false,
            linkedDebtId = existing?.linkedDebtId,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            version = (existing?.version ?: 0L) + 1L
        )
        return mutation { afterCommit ->
            notebookDao.upsertReminder(entity)
            onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(entity))
            afterCommit.add { reminderScheduler.schedule(entity) }
            AppResult.Ok(entity)
        }
    }

    /**
     * H-03: snooze is a separate one-off alert for the current occurrence.
     * It must not move the target date or overwrite the occurrence trigger
     * (the old code set nextTriggerAt = snooze time, so the following fire
     * advanced the recurrence a second time and skipped an occurrence).
     */
    suspend fun snoozeReminder(reminder: ReminderEntity, minutes: Int): ReminderEntity =
        mutation { afterCommit ->
        val current = notebookDao.findReminderById(reminder.id) ?: reminder
        if (current.completed || current.deleted) return@mutation current
        val now = System.currentTimeMillis()
        val updated = current.copy(
            snoozedUntil = now + minutes * 60_000L,
            nextTriggerAt = ReminderRecurrence.occurrenceTriggerAt(current),
            updatedAt = now,
            version = current.version + 1
        )
        notebookDao.upsertReminder(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(updated))
        afterCommit.add { reminderScheduler.schedule(updated) }
        updated
    }

    /**
     * H-03: "done" advances the current occurrence exactly once. Re-reads
     * the stored row first: if the caller's snapshot is for an occurrence
     * that was already advanced (alarm fire of the next cycle, double tap,
     * stale UI), this is a no-op instead of skipping another occurrence.
     */
    suspend fun completeOrAdvanceReminder(reminder: ReminderEntity): ReminderEntity =
        mutation { afterCommit ->
        val current = notebookDao.findReminderById(reminder.id) ?: reminder
        if (current.completed || current.deleted) return@mutation current
        if (ReminderRecurrence.occurrenceTriggerAt(reminder) <
            ReminderRecurrence.occurrenceTriggerAt(current)
        ) {
            return@mutation current
        }
        val now = System.currentTimeMillis()
        val spec = current.recurrenceSpec()
        val next = spec.nextOccurrence(ReminderRecurrence.currentOccurrence(current))
        val updated = if (next != null) {
            // Advance at least one occurrence; if "done" comes several
            // cycles late, land on the first future occurrence (catch-up).
            val target = ReminderRecurrence.firstFutureOccurrence(spec, next, now) ?: next
            ReminderRecurrence.advancedTo(current, target, now)
        } else {
            current.copy(completed = true, snoozedUntil = null, updatedAt = now, version = current.version + 1)
        }
        notebookDao.upsertReminder(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(updated))
        afterCommit.add {
            if (updated.completed) reminderScheduler.cancel(updated.id)
            else reminderScheduler.schedule(updated)
        }
        updated
    }

    suspend fun deleteReminder(id: String): ReminderEntity? = mutation { afterCommit ->
        val existing = notebookDao.findReminderById(id)
        afterCommit.add { reminderScheduler.cancel(id) }
        if (existing != null) {
            // M-04: tombstone, not a hard delete (see deleteNoteForever).
            val now = System.currentTimeMillis()
            val tombstone = existing.copy(
                deleted = true, completed = true, snoozedUntil = null,
                updatedAt = now, version = existing.version + 1
            )
            notebookDao.upsertReminder(tombstone)
            onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(tombstone))
        }
        existing
    }

    suspend fun restoreReminder(snapshot: ReminderEntity) = mutation { afterCommit ->
        // M-04: the stored tombstone is one version ahead of the snapshot;
        // the restore must outrank it or other devices reject the undo.
        val storedVersion = notebookDao.findReminderById(snapshot.id)?.version ?: snapshot.version
        val restored = snapshot.copy(
            deleted = false,
            updatedAt = System.currentTimeMillis(),
            version = maxOf(snapshot.version, storedVersion) + 1L
        )
        notebookDao.upsertReminder(restored)
        onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(restored))
        if (!restored.completed) afterCommit.add { reminderScheduler.schedule(restored) }
    }

    /**
     * Generates an exact Jalali installment schedule whose amounts SUM EXACTLY to [totalRial].
     * Any integer remainder Rial is folded into the last installment so there is zero drift.
     */
    fun generateExactInstallmentSchedule(
        totalRial: Long,
        count: Int,
        firstDueDate: JalaliDate
    ): List<JalaliInstallment> = buildExactInstallmentSchedule(totalRial, count, firstDueDate)

    suspend fun saveDebtOrCheck(
        accountId: String,
        itemKind: String, // DEBT, INSTALLMENT_PLAN, CHECK
        direction: String,
        personName: String,
        title: String,
        totalAmountRial: Long,
        dueDate: JalaliDate,
        installmentCount: Int = 1,
        bankId: String? = null,
        checkNumberTail: String? = null,
        note: String = "",
        existing: DebtEntity? = null
    ): AppResult<DebtEntity> = mutation { afterCommit ->
        if (personName.trim().isEmpty()) return@mutation AppResult.Err(AppError.Validation("نام شخص را وارد کنید."))
        if (totalAmountRial <= 0L) return@mutation AppResult.Err(AppError.Validation("مبلغ باید بزرگ‌تر از صفر باشد."))
        // L-04: cap installment count (360 monthly = 30 years) so a typo
        // cannot create an unbounded schedule/reminder fan-out.
        if (itemKind == "INSTALLMENT_PLAN" &&
            installmentCount !in 1..MAX_INSTALLMENT_COUNT
        ) {
            return@mutation AppResult.Err(
                AppError.Validation(
                    "تعداد اقساط باید بین ۱ تا ${PersianFormat.formatInt(MAX_INSTALLMENT_COUNT)} باشد."
                )
            )
        }
        val now = System.currentTimeMillis()
        if (existing != null) {
            if (totalAmountRial < existing.paidAmountRial) {
                return@mutation AppResult.Err(AppError.Validation("مبلغ کل نمی‌تواند کمتر از مبلغ پرداخت‌شده فعلی باشد."))
            }
            // H-04: editing rebuilds linked reminders via syncLinkedReminders
            // below. The installment schedule itself is preserved once payments
            // exist (existing contract: paid installments must not be reshaped);
            // with no payments, amount/date/count edits rebuild it.
            val keepSchedule = existing.paidAmountRial > 0L && existing.itemKind == itemKind
            val updatedScheduleJson = when {
                keepSchedule -> existing.installmentScheduleJson
                itemKind == "INSTALLMENT_PLAN" && installmentCount > 1 ->
                    serializeInstallments(generateExactInstallmentSchedule(totalAmountRial, installmentCount, dueDate))
                else -> "[]"
            }
            val newStatus = when {
                existing.paidAmountRial >= totalAmountRial -> if (itemKind == "CHECK") "CLEARED" else "SETTLED"
                existing.status in listOf("SETTLED", "CLEARED") -> if (itemKind == "CHECK") "PENDING" else "OPEN"
                else -> existing.status
            }
            val updatedDebt = existing.copy(
                itemKind = itemKind,
                direction = direction,
                personName = personName.trim(),
                title = title.trim().ifBlank { personName.trim() },
                totalAmountRial = totalAmountRial,
                dueJalaliYear = dueDate.year,
                dueJalaliMonth = dueDate.month,
                dueJalaliDay = dueDate.day,
                bankId = bankId ?: existing.bankId,
                checkNumberTail = checkNumberTail?.let { PersianFormat.toLatinDigits(it).filter(Char::isDigit).takeLast(4) },
                note = note.trim(),
                status = newStatus,
                installmentScheduleJson = updatedScheduleJson,
                updatedAt = now,
                version = existing.version + 1L
            )
            notebookDao.upsertDebt(updatedDebt)
            onRecordChanged?.invoke(SyncRecordSerializer.fromDebt(updatedDebt))
            syncLinkedRemindersLocked(updatedDebt, afterCommit)
            return@mutation AppResult.Ok(updatedDebt)
        }

        val debtId = UUID.randomUUID().toString()
        val reminderId = UUID.randomUUID().toString()
        val schedule = if (itemKind == "INSTALLMENT_PLAN" && installmentCount > 1) {
            generateExactInstallmentSchedule(totalAmountRial, installmentCount, dueDate)
        } else emptyList()

        val initialStatus = if (itemKind == "CHECK") "PENDING" else "OPEN"
        val debt = DebtEntity(
            id = debtId,
            accountId = accountId,
            itemKind = itemKind,
            direction = direction,
            personName = personName.trim(),
            title = title.trim().ifBlank { personName.trim() },
            totalAmountRial = totalAmountRial,
            paidAmountRial = 0L,
            dueJalaliYear = dueDate.year,
            dueJalaliMonth = dueDate.month,
            dueJalaliDay = dueDate.day,
            bankId = bankId,
            checkNumberTail = checkNumberTail?.let { PersianFormat.toLatinDigits(it).filter(Char::isDigit).takeLast(4) },
            note = note.trim(),
            status = initialStatus,
            installmentScheduleJson = serializeInstallments(schedule),
            linkedReminderId = reminderId,
            createdAt = now,
            updatedAt = now
        )
        notebookDao.upsertDebt(debt)
        onRecordChanged?.invoke(SyncRecordSerializer.fromDebt(debt))

        // T12: Automatically create & schedule linked reminders (one per installment for INSTALLMENT_PLAN)
        if (schedule.isNotEmpty()) {
            schedule.forEachIndexed { idx, inst ->
                val instRemId = if (idx == 0) reminderId else "${debtId}_inst_${idx + 1}"
                val dueMillis = JalaliCalendar.toEpochMillis(inst.date, 9, 0, 0)
                val remEntity = ReminderEntity(
                    id = instRemId,
                    accountId = accountId,
                    title = "قسط ${PersianFormat.formatInt(idx + 1)} از ${PersianFormat.formatInt(schedule.size)}: ${debt.title} (${debt.personName})",
                    reminderType = ReminderKind.BILL_RENT.id,
                    amountRial = inst.amountRial,
                    targetJalaliYear = inst.year,
                    targetJalaliMonth = inst.month,
                    targetJalaliDay = inst.day,
                    anchorDay = dueDate.day,
                    hourOfDay = 9,
                    minuteOfHour = 0,
                    nextTriggerAt = dueMillis,
                    linkedDebtId = debtId,
                    createdAt = now,
                    updatedAt = now
                )
                notebookDao.upsertReminder(remEntity)
                onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(remEntity))
                afterCommit.add { reminderScheduler.schedule(remEntity) }
            }
        } else {
            val dueMillis = JalaliCalendar.toEpochMillis(dueDate, 9, 0, 0)
            val remEntity = ReminderEntity(
                id = reminderId,
                accountId = accountId,
                title = "سررسید: ${debt.title} (${debt.personName})",
                reminderType = ReminderKind.BILL_RENT.id,
                amountRial = totalAmountRial,
                targetJalaliYear = dueDate.year,
                targetJalaliMonth = dueDate.month,
                targetJalaliDay = dueDate.day,
                anchorDay = dueDate.day,
                hourOfDay = 9,
                minuteOfHour = 0,
                nextTriggerAt = dueMillis,
                linkedDebtId = debtId,
                createdAt = now,
                updatedAt = now
            )
            notebookDao.upsertReminder(remEntity)
            onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(remEntity))
            afterCommit.add { reminderScheduler.schedule(remEntity) }
        }
        AppResult.Ok(debt)
    }

    /**
     * Thread-safe payment recording (Mutex prevents simultaneous payments from overpaying).
     * Supports partial payments, CASH settlement (without touching bank balances), and BANK_LINK.
     */
    suspend fun recordPayment(
        accountId: String,
        debtId: String,
        amountRial: Long,
        sourceKind: String, // CASH or BANK_LINK
        linkedTransactionId: String? = null,
        installmentIndex: Int? = null,
        paidAt: Long = System.currentTimeMillis(),
        note: String = ""
    ): AppResult<DebtPaymentEntity> = paymentMutex.withLock { mutation { afterCommit ->
        val debt = notebookDao.findDebtById(debtId)
            ?: return@mutation AppResult.Err(AppError.Validation("مورد موردنظر یافت نشد."))
        if (amountRial <= 0L) {
            return@mutation AppResult.Err(AppError.Validation("مبلغ پرداخت باید بزرگ‌تر از صفر باشد."))
        }
        val activePayments = notebookDao.getActivePaymentsForDebt(debtId)
        val alreadyPaid = activePayments.sumOf { it.amountRial }
        val remaining = (debt.totalAmountRial - alreadyPaid).coerceAtLeast(0L)
        if (amountRial > remaining) {
            return@mutation AppResult.Err(AppError.Validation("مبلغ واردشده از مانده بدهی بیشتر است."))
        }

        val now = System.currentTimeMillis()
        val payment = DebtPaymentEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            debtId = debtId,
            amountRial = amountRial,
            sourceKind = sourceKind,
            linkedTransactionId = linkedTransactionId,
            installmentIndex = installmentIndex,
            paidAt = paidAt,
            note = note.trim(),
            undone = false,
            createdAt = now
        )
        notebookDao.upsertPayment(payment)
        onRecordChanged?.invoke(SyncRecordSerializer.fromDebtPayment(payment))

        val newPaid = alreadyPaid + amountRial
        // T18: Paid state on installments is ALWAYS derived dynamically from active DebtPaymentEntity rows
        // rather than persisted inside installmentScheduleJson, so undoPayment() stays 100% consistent!
        val newStatus = if (newPaid >= debt.totalAmountRial) {
            if (debt.itemKind == "CHECK") "CLEARED" else "SETTLED"
        } else debt.status

        val updatedDebt = debt.copy(
            paidAmountRial = newPaid,
            status = newStatus,
            updatedAt = now,
            version = debt.version + 1
        )
        notebookDao.upsertDebt(updatedDebt)
        onRecordChanged?.invoke(SyncRecordSerializer.fromDebt(updatedDebt))

        // If linked to an Accounting transaction, mark the transaction's link and category/reason
        if (sourceKind == "BANK_LINK" && linkedTransactionId != null) {
            val tx = accountingDao.findTransactionById(linkedTransactionId)
            if (tx != null) {
                val catSuffix = when (debt.itemKind) {
                    "INSTALLMENT_PLAN" -> "exp_installment"
                    "CHECK" -> "exp_check"
                    else -> if (debt.direction == "I_OWE") "exp_debt" else "inc_person"
                }
                val updatedTx = tx.copy(
                    linkedDebtId = debtId,
                    categoryId = "${accountId}_$catSuffix",
                    reason = tx.reason.ifBlank { "مرتبط با ${debt.title} (${debt.personName})" },
                    updatedAt = now,
                    version = tx.version + 1
                )
                accountingDao.upsertTransaction(updatedTx)
                onRecordChanged?.invoke(SyncRecordSerializer.fromTransaction(updatedTx))
            }
        }
        // H-04: completing (or partially paying) completes/rebuilds linked reminders.
        syncLinkedRemindersLocked(updatedDebt, afterCommit)
        AppResult.Ok(payment)
    } }

    /** Undoes a payment and restores both the debt remaining balance and any linked bank transaction. */
    suspend fun undoPayment(paymentId: String): AppResult<Unit> = paymentMutex.withLock { mutation { afterCommit ->
        val payment = notebookDao.findPaymentById(paymentId) ?: return@mutation AppResult.Ok(Unit)
        if (payment.undone) return@mutation AppResult.Ok(Unit)
        val now = System.currentTimeMillis()
        val undonePayment = payment.copy(undone = true)
        notebookDao.upsertPayment(undonePayment)
        onRecordChanged?.invoke(SyncRecordSerializer.fromDebtPayment(undonePayment))

        val debt = notebookDao.findDebtById(payment.debtId)
        if (debt != null) {
            val activePaid = notebookDao.getActivePaymentsForDebt(debt.id).sumOf { it.amountRial }
            val revertedStatus = if (debt.itemKind == "CHECK") "PENDING" else "OPEN"
            val updatedDebt = debt.copy(
                paidAmountRial = activePaid,
                status = if (activePaid >= debt.totalAmountRial) debt.status else revertedStatus,
                updatedAt = now,
                version = debt.version + 1
            )
            notebookDao.upsertDebt(updatedDebt)
            onRecordChanged?.invoke(SyncRecordSerializer.fromDebt(updatedDebt))
            // H-04: undo reopens reminders that payment had completed.
            syncLinkedRemindersLocked(updatedDebt, afterCommit)
        }
        payment.linkedTransactionId?.let { txId ->
            accountingDao.findTransactionById(txId)?.let { tx ->
                val updatedTx = tx.copy(linkedDebtId = null, updatedAt = now, version = tx.version + 1)
                accountingDao.upsertTransaction(updatedTx)
                onRecordChanged?.invoke(SyncRecordSerializer.fromTransaction(updatedTx))
            }
        }
        AppResult.Ok(Unit)
    } }

    /** Deleting a linked debt cleanly frees every linked bank transaction so it can be linked again. */
    suspend fun deleteDebtAndFreeLinks(debt: DebtEntity) = paymentMutex.withLock { mutation { afterCommit ->
        val now = System.currentTimeMillis()
        val payments = notebookDao.getActivePaymentsForDebt(debt.id)
        for (p in payments) {
            p.linkedTransactionId?.let { txId ->
                accountingDao.findTransactionById(txId)?.let { tx ->
                    val updatedTx = tx.copy(linkedDebtId = null, updatedAt = now, version = tx.version + 1)
                    accountingDao.upsertTransaction(updatedTx)
                    onRecordChanged?.invoke(SyncRecordSerializer.fromTransaction(updatedTx))
                }
            }
            val undonePayment = p.copy(undone = true)
            notebookDao.upsertPayment(undonePayment)
            onRecordChanged?.invoke(SyncRecordSerializer.fromDebtPayment(undonePayment))
        }
        val deletedDebt = debt.copy(deleted = true, updatedAt = now, version = debt.version + 1)
        notebookDao.upsertDebt(deletedDebt)
        onRecordChanged?.invoke(SyncRecordSerializer.fromDebt(deletedDebt))
        // T12: Cancel & remove every reminder linked to this debt (single or per-installment)
        val linkedReminders = notebookDao.getRemindersOnce(debt.accountId).filter {
            it.linkedDebtId == debt.id || it.id == debt.linkedReminderId
        }
        linkedReminders.forEach { rem ->
            // M-04: tombstone so a stale remote reminder cannot resurrect.
            val tombstone = rem.copy(
                deleted = true, completed = true, snoozedUntil = null,
                updatedAt = now, version = rem.version + 1
            )
            notebookDao.upsertReminder(tombstone)
            afterCommit.add { reminderScheduler.cancel(rem.id) }
            onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(tombstone))
        }
    } }

    /**
     * M-05: check actions — cleared (وصول), returned (عودت), bounced
     * (برگشت) and revert-bounced (back to PENDING for re-presentation).
     * Illegal transitions are rejected and reported, never written.
     * Returns true when the transition was applied.
     */
    suspend fun updateCheckStatus(debt: DebtEntity, newStatus: String): Boolean =
        mutation { afterCommit ->
        val current = notebookDao.findDebtById(debt.id) ?: debt
        if (current.itemKind != "CHECK") return@mutation false
        val from = effectiveDebtStatus(current)
        if (!isLegalCheckTransition(from, newStatus)) return@mutation false
        val updated = current.copy(
            status = newStatus,
            // A cleared check is fully collected; reverting a bounce makes
            // it collectable again without touching recorded payments.
            paidAmountRial = if (newStatus == "CLEARED") {
                current.totalAmountRial
            } else {
                current.paidAmountRial
            },
            updatedAt = System.currentTimeMillis(),
            version = current.version + 1
        )
        notebookDao.upsertDebt(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromDebt(updated))
        syncLinkedRemindersLocked(updated, afterCommit)
        true
    }

    /**
     * H-04: rebuilds every reminder linked to [debt] from its current
     * state — called after pay, undo and edit. Settled/cleared debts (or a
     * fully paid installment) complete their reminders and cancel alarms;
     * reopened debts get their reminders back with fresh title, amount,
     * due date and alarm. Reminders left over from a previous shape of the
     * debt (e.g. installment plan edited into a plain debt) are removed.
     */
    suspend fun syncLinkedReminders(debt: DebtEntity) =
        mutation { afterCommit -> syncLinkedRemindersLocked(debt, afterCommit) }

    /** Caller must already hold the mutation transaction (see [mutation]). */
    private suspend fun syncLinkedRemindersLocked(
        debt: DebtEntity,
        afterCommit: MutableList<() -> Unit>
    ) {
        val now = System.currentTimeMillis()
        val existing = notebookDao.getRemindersOnce(debt.accountId).filter {
            it.linkedDebtId == debt.id || it.id == debt.linkedReminderId
        }
        // M-04: version continuity must include tombstones, otherwise a
        // rebuilt reminder restarts at version 1 and loses sync conflicts.
        val existingById = existing.associateBy { it.id }.toMutableMap()
        for (candidateId in listOfNotNull(debt.linkedReminderId, "${debt.id}_due")) {
            if (candidateId !in existingById) {
                notebookDao.findReminderById(candidateId)?.let {
                    existingById[candidateId] = it
                }
            }
        }
        val settled = debt.deleted || debt.status in listOf("SETTLED", "CLEARED", "RETURNED") ||
            debt.paidAmountRial >= debt.totalAmountRial
        val schedule = parseInstallments(debt.installmentScheduleJson)
        val desired = mutableListOf<ReminderEntity>()
        if (debt.itemKind == "INSTALLMENT_PLAN" && schedule.size > 1) {
            val withPaid = deriveInstallmentsWithPaidState(
                schedule, notebookDao.getActivePaymentsForDebt(debt.id)
            )
            withPaid.forEachIndexed { idx, inst ->
                val remId = if (idx == 0) {
                    debt.linkedReminderId ?: "${debt.id}_inst_1"
                } else {
                    "${debt.id}_inst_${idx + 1}"
                }
                val prev = existingById[remId]
                desired.add(
                    ReminderEntity(
                        id = remId,
                        accountId = debt.accountId,
                        title = "قسط ${PersianFormat.formatInt(idx + 1)} از ${PersianFormat.formatInt(schedule.size)}: ${debt.title} (${debt.personName})",
                        reminderType = ReminderKind.BILL_RENT.id,
                        amountRial = inst.remainingRial,
                        targetJalaliYear = inst.year,
                        targetJalaliMonth = inst.month,
                        targetJalaliDay = inst.day,
                        anchorDay = debt.dueJalaliDay,
                        hourOfDay = 9,
                        minuteOfHour = 0,
                        nextTriggerAt = JalaliCalendar.toEpochMillis(inst.date, 9, 0, 0),
                        snoozedUntil = if (settled || inst.isPaid) null else prev?.snoozedUntil,
                        completed = settled || inst.isPaid,
                        linkedDebtId = debt.id,
                        createdAt = prev?.createdAt ?: now,
                        updatedAt = now,
                        version = (prev?.version ?: 0L) + 1L
                    )
                )
            }
        } else {
            val remId = debt.linkedReminderId ?: existing.firstOrNull()?.id ?: "${debt.id}_due"
            val prev = existingById[remId]
            desired.add(
                ReminderEntity(
                    id = remId,
                    accountId = debt.accountId,
                    title = "سررسید: ${debt.title} (${debt.personName})",
                    reminderType = ReminderKind.BILL_RENT.id,
                    amountRial = (debt.totalAmountRial - debt.paidAmountRial).coerceAtLeast(0L),
                    targetJalaliYear = debt.dueJalaliYear,
                    targetJalaliMonth = debt.dueJalaliMonth,
                    targetJalaliDay = debt.dueJalaliDay,
                    anchorDay = debt.dueJalaliDay,
                    hourOfDay = 9,
                    minuteOfHour = 0,
                    nextTriggerAt = JalaliCalendar.toEpochMillis(
                        JalaliDate(debt.dueJalaliYear, debt.dueJalaliMonth, debt.dueJalaliDay), 9, 0, 0
                    ),
                    snoozedUntil = if (settled) null else prev?.snoozedUntil,
                    completed = settled,
                    linkedDebtId = debt.id,
                    createdAt = prev?.createdAt ?: now,
                    updatedAt = now,
                    version = (prev?.version ?: 0L) + 1L
                )
            )
        }
        val desiredIds = desired.map { it.id }.toSet()
        for (stale in existing.filter { it.id !in desiredIds }) {
            // M-04: tombstone so a stale remote reminder cannot resurrect.
            val tombstone = stale.copy(
                deleted = true, completed = true, snoozedUntil = null,
                updatedAt = now, version = stale.version + 1
            )
            notebookDao.upsertReminder(tombstone)
            afterCommit.add { reminderScheduler.cancel(stale.id) }
            onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(tombstone))
        }
        for (rem in desired) {
            notebookDao.upsertReminder(rem)
            onRecordChanged?.invoke(SyncRecordSerializer.fromReminder(rem))
            afterCommit.add {
                if (rem.completed) reminderScheduler.cancel(rem.id)
                else reminderScheduler.schedule(rem)
            }
        }
    }

    suspend fun rejectLinkSuggestion(accountId: String, transactionId: String, debtId: String) =
        atomic {
            notebookDao.insertRejectedLink(
                RejectedLinkEntity(accountId, transactionId, debtId, System.currentTimeMillis())
            )
        }

    /** Suggests Accounting <-> Debt links near due date and amount (requires explicit user confirmation!). */
    suspend fun computeLinkSuggestions(
        accountId: String,
        transactions: List<BankTransactionEntity>,
        debts: List<DebtEntity>
    ): List<LinkSuggestion> {
        val rejected = notebookDao.getRejectedLinks(accountId)
            .map { "${it.transactionId}|${it.debtId}" }.toSet()
        // M-05: OVERDUE is derived from the due date, never stored.
        val openDebts = debts.filter { isDebtOpen(it) }
        val unlinkedTxs = transactions.filter { !it.deleted && !it.isInternalTransfer && !it.isAdjustment && it.linkedDebtId == null }

        val suggestions = mutableListOf<LinkSuggestion>()
        for (debt in openDebts) {
            val remaining = debt.totalAmountRial - debt.paidAmountRial
            val dueMillis = JalaliCalendar.toEpochMillis(JalaliDate(debt.dueJalaliYear, debt.dueJalaliMonth, debt.dueJalaliDay), 12, 0, 0)
            val expectedDir = if (debt.direction in listOf("I_OWE", "CHECK_ISSUED")) "OUT" else "IN"
            for (tx in unlinkedTxs) {
                if ("${tx.id}|${debt.id}" in rejected) continue
                if (tx.direction != expectedDir) continue
                val diff = abs(tx.amountRial - remaining)
                val dayDiff = abs(tx.occurredAt - dueMillis) / 86_400_000L
                val amountClose = diff <= maxOf(50_000L, remaining / 10L)
                if (amountClose && dayDiff <= 14L) {
                    suggestions.add(LinkSuggestion(tx, debt, diff))
                }
            }
        }
        return suggestions.sortedBy { it.diffRial }
    }

    fun computePerPersonPositions(debts: List<DebtEntity>): List<PersonNetPosition> {
        // M-05: returned/cleared/settled items no longer count as owed.
        val open = debts.filter { isDebtOpen(it) }
        return open.groupBy { it.personName.trim() }
            .map { (name, items) ->
                val owedToMe = items.filter { it.direction in listOf("OWED_TO_ME", "CHECK_RECEIVED") }
                    .sumOf { (it.totalAmountRial - it.paidAmountRial).coerceAtLeast(0L) }
                val iOwe = items.filter { it.direction in listOf("I_OWE", "CHECK_ISSUED") }
                    .sumOf { (it.totalAmountRial - it.paidAmountRial).coerceAtLeast(0L) }
                PersonNetPosition(name, owedToMe, iOwe)
            }
            .sortedByDescending { abs(it.netRial) }
    }

    private fun applyPaymentToSchedule(
        list: List<JalaliInstallment>,
        amountRial: Long,
        specificIdx: Int?
    ): List<JalaliInstallment> {
        if (list.isEmpty()) return list
        var left = amountRial
        return list.map { inst ->
            if (left <= 0L) inst
            else if (specificIdx != null && inst.index != specificIdx) inst
            else {
                val apply = minOf(left, inst.remainingRial)
                left -= apply
                inst.copy(paidRial = inst.paidRial + apply)
            }
        }
    }

    companion object {
        /** L-04: maximum monthly installments (30 years). */
        const val MAX_INSTALLMENT_COUNT = 360

        /** Computes the next Jalali occurrence preserving [ReminderEntity.anchorDay] across short months (T21). */
        fun computeNextOccurrenceDate(reminder: ReminderEntity): JalaliDate? =
            ReminderRecurrence.nextOccurrence(reminder)?.date

        /**
         * Derives each installment's paid/remaining state dynamically from active non-undone payments (T18).
         * Applies explicitly indexed payments first, then allocates unindexed payments in schedule order.
         */
        fun deriveInstallmentsWithPaidState(
            schedule: List<JalaliInstallment>,
            activePayments: List<DebtPaymentEntity>
        ): List<JalaliInstallment> {
            if (schedule.isEmpty()) return emptyList()
            val validPayments = activePayments.filter { !it.undone && it.amountRial > 0L }
            val result = schedule.map { it.copy(paidRial = 0L) }.toMutableList()
            // 1. Explicitly targeted installment payments
            for (p in validPayments.filter { it.installmentIndex != null }) {
                val targetPos = result.indexOfFirst { it.index == p.installmentIndex }
                if (targetPos >= 0) {
                    val cur = result[targetPos]
                    val applied = minOf(p.amountRial, cur.remainingRial)
                    result[targetPos] = cur.copy(paidRial = cur.paidRial + applied)
                }
            }
            // 2. Unindexed payments allocated FIFO
            var pool = validPayments.filter { it.installmentIndex == null }.sumOf { it.amountRial }
            for (i in result.indices) {
                if (pool <= 0L) break
                val cur = result[i]
                val applied = minOf(pool, cur.remainingRial)
                result[i] = cur.copy(paidRial = cur.paidRial + applied)
                pool -= applied
            }
            return result
        }

        fun buildExactInstallmentSchedule(
            totalRial: Long,
            count: Int,
            firstDueDate: JalaliDate
        ): List<JalaliInstallment> {
            if (count <= 0 || totalRial <= 0L) return emptyList()
            // L-04: hard cap for every caller, not just the save path.
            val count = count.coerceAtMost(MAX_INSTALLMENT_COUNT)
            val base = totalRial / count
            val remainder = totalRial - (base * count)
            return (0 until count).map { i ->
                val due = JalaliCalendar.addMonthsWithAnchor(firstDueDate.year, firstDueDate.month, firstDueDate.day, i)
                val amt = if (i == count - 1) base + remainder else base
                JalaliInstallment(index = i, year = due.year, month = due.month, day = due.day, amountRial = amt, paidRial = 0L)
            }
        }

        /** Null when [json] is not a valid checklist array (H-05 failure detection). */
        fun parseChecklistJsonStrict(json: String): List<ChecklistItem>? = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ChecklistItem(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    text = o.optString("text"),
                    checked = o.optBoolean("checked", false)
                )
            }
        }.getOrNull()

        fun parseChecklistJson(json: String): List<ChecklistItem> = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ChecklistItem(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    text = o.optString("text"),
                    checked = o.optBoolean("checked", false)
                )
            }
        }.getOrDefault(emptyList())

        fun serializeChecklistJson(items: List<ChecklistItem>): String = JSONArray().apply {
            items.forEach {
                put(JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked))
            }
        }.toString()

        fun parseInstallments(json: String): List<JalaliInstallment> = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                JalaliInstallment(
                    index = o.getInt("index"),
                    year = o.getInt("year"),
                    month = o.getInt("month"),
                    day = o.getInt("day"),
                    amountRial = o.getLong("amountRial"),
                    paidRial = 0L
                )
            }
        }.getOrDefault(emptyList())

        /** Persists only static schedule metadata (no mutable paidRial — derived from active payments). */
        fun serializeInstallments(items: List<JalaliInstallment>): String = JSONArray().apply {
            items.forEach {
                put(JSONObject()
                    .put("index", it.index).put("year", it.year).put("month", it.month)
                    .put("day", it.day).put("amountRial", it.amountRial))
            }
        }.toString()
    }
}
