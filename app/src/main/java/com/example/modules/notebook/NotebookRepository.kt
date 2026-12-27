package com.example.modules.notebook

import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.data.*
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
    val checklistItems: List<ChecklistItem>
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

class NotebookRepository(
    private val notebookDao: NotebookDao,
    private val accountingDao: AccountingDao,
    private val alertsDao: AlertsDao
) {
    private val paymentMutex = Mutex()

    fun observeNotes(accountId: String): Flow<List<NoteEntity>> = notebookDao.observeNotes(accountId)
    fun observeReminders(accountId: String): Flow<List<ReminderEntity>> = notebookDao.observeReminders(accountId)
    fun observeDebts(accountId: String): Flow<List<DebtEntity>> = notebookDao.observeDebts(accountId)
    fun observeDebtPayments(accountId: String): Flow<List<DebtPaymentEntity>> = notebookDao.observeDebtPayments(accountId)

    fun decryptNote(entity: NoteEntity, dek: ByteArray): DecryptedNote {
        val plain = CryptoEngine.decryptString(CipherPayload(entity.bodyEncrypted, entity.bodyIv), dek)
            .getOrNull().orEmpty()
        return if (entity.noteType == "CHECKLIST") {
            val items = parseChecklistJson(plain)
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
        notebookDao.upsertNote(entity)
        return entity
    }

    suspend fun togglePin(note: NoteEntity) =
        notebookDao.upsertNote(note.copy(pinned = !note.pinned, updatedAt = System.currentTimeMillis(), version = note.version + 1))

    suspend fun toggleArchive(note: NoteEntity) =
        notebookDao.upsertNote(note.copy(archived = !note.archived, trashed = false, updatedAt = System.currentTimeMillis(), version = note.version + 1))

    suspend fun moveToTrash(note: NoteEntity) =
        notebookDao.upsertNote(note.copy(trashed = true, trashedAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(), version = note.version + 1))

    suspend fun restoreFromTrash(note: NoteEntity) =
        notebookDao.upsertNote(note.copy(trashed = false, trashedAt = null, updatedAt = System.currentTimeMillis(), version = note.version + 1))

    suspend fun deleteNoteForever(note: NoteEntity) =
        notebookDao.deleteNotePermanently(note.id)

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
        notebookDao.upsertReminder(entity)
        return AppResult.Ok(entity)
    }

    suspend fun snoozeReminder(reminder: ReminderEntity, minutes: Int): ReminderEntity {
        val until = System.currentTimeMillis() + minutes * 60_000L
        val updated = reminder.copy(snoozedUntil = until, nextTriggerAt = until, updatedAt = System.currentTimeMillis())
        notebookDao.upsertReminder(updated)
        return updated
    }

    suspend fun completeOrAdvanceReminder(reminder: ReminderEntity): ReminderEntity {
        val baseDate = JalaliDate(reminder.targetJalaliYear, reminder.targetJalaliMonth, reminder.targetJalaliDay)
        val nextDate: JalaliDate? = when (reminder.recurrence) {
            "DAILY" -> JalaliCalendar.addDays(baseDate, 1)
            "WEEKLY" -> JalaliCalendar.addDays(baseDate, 7)
            "MONTHLY_JALALI" -> JalaliCalendar.addMonths(baseDate, 1)
            "YEARLY_JALALI" -> JalaliCalendar.addYears(baseDate, 1)
            "CUSTOM_DAYS" -> if (reminder.customIntervalDays > 0) JalaliCalendar.addDays(baseDate, reminder.customIntervalDays) else null
            else -> null
        }
        val updated = if (nextDate != null) {
            val trigger = JalaliCalendar.toEpochMillis(nextDate, reminder.hourOfDay, reminder.minuteOfHour, 0) -
                reminder.advanceNoticeMinutes * 60_000L
            reminder.copy(
                targetJalaliYear = nextDate.year,
                targetJalaliMonth = nextDate.month,
                targetJalaliDay = nextDate.day,
                nextTriggerAt = trigger,
                snoozedUntil = null,
                completed = false,
                updatedAt = System.currentTimeMillis(),
                version = reminder.version + 1
            )
        } else {
            reminder.copy(completed = true, snoozedUntil = null, updatedAt = System.currentTimeMillis(), version = reminder.version + 1)
        }
        notebookDao.upsertReminder(updated)
        return updated
    }

    suspend fun deleteReminder(id: String) = notebookDao.deleteReminderPermanently(id)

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
        note: String = ""
    ): AppResult<DebtEntity> {
        if (personName.trim().isEmpty()) return AppResult.Err(AppError.Validation("نام شخص را وارد کنید."))
        if (totalAmountRial <= 0L) return AppResult.Err(AppError.Validation("مبلغ باید بزرگ‌تر از صفر باشد."))
        val now = System.currentTimeMillis()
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

        // Automatically create a linked reminder for the due date
        val dueMillis = JalaliCalendar.toEpochMillis(dueDate, 9, 0, 0)
        notebookDao.upsertReminder(
            ReminderEntity(
                id = reminderId,
                accountId = accountId,
                title = "سررسید: ${debt.title} (${debt.personName})",
                reminderType = ReminderKind.BILL_RENT.id,
                amountRial = totalAmountRial,
                targetJalaliYear = dueDate.year,
                targetJalaliMonth = dueDate.month,
                targetJalaliDay = dueDate.day,
                hourOfDay = 9,
                minuteOfHour = 0,
                nextTriggerAt = dueMillis,
                linkedDebtId = debtId,
                createdAt = now,
                updatedAt = now
            )
        )
        return AppResult.Ok(debt)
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
    ): AppResult<DebtPaymentEntity> = paymentMutex.withLock {
        val debt = notebookDao.findDebtById(debtId)
            ?: return@withLock AppResult.Err(AppError.Validation("مورد موردنظر یافت نشد."))
        if (amountRial <= 0L) {
            return@withLock AppResult.Err(AppError.Validation("مبلغ پرداخت باید بزرگ‌تر از صفر باشد."))
        }
        val activePayments = notebookDao.getActivePaymentsForDebt(debtId)
        val alreadyPaid = activePayments.sumOf { it.amountRial }
        val remaining = (debt.totalAmountRial - alreadyPaid).coerceAtLeast(0L)
        if (amountRial > remaining) {
            return@withLock AppResult.Err(AppError.Validation("مبلغ واردشده از مانده بدهی بیشتر است."))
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

        val newPaid = alreadyPaid + amountRial
        val updatedSchedule = applyPaymentToSchedule(parseInstallments(debt.installmentScheduleJson), amountRial, installmentIndex)
        val newStatus = if (newPaid >= debt.totalAmountRial) {
            if (debt.itemKind == "CHECK") "CLEARED" else "SETTLED"
        } else debt.status

        notebookDao.upsertDebt(
            debt.copy(
                paidAmountRial = newPaid,
                status = newStatus,
                installmentScheduleJson = serializeInstallments(updatedSchedule),
                updatedAt = now,
                version = debt.version + 1
            )
        )

        // If linked to an Accounting transaction, mark the transaction's link and category/reason
        if (sourceKind == "BANK_LINK" && linkedTransactionId != null) {
            val tx = accountingDao.findTransactionById(linkedTransactionId)
            if (tx != null) {
                val catSuffix = when (debt.itemKind) {
                    "INSTALLMENT_PLAN" -> "exp_installment"
                    "CHECK" -> "exp_check"
                    else -> if (debt.direction == "I_OWE") "exp_debt" else "inc_person"
                }
                accountingDao.upsertTransaction(
                    tx.copy(
                        linkedDebtId = debtId,
                        categoryId = "${accountId}_$catSuffix",
                        reason = tx.reason.ifBlank { "مرتبط با ${debt.title} (${debt.personName})" },
                        updatedAt = now,
                        version = tx.version + 1
                    )
                )
            }
        }
        AppResult.Ok(payment)
    }

    /** Undoes a payment and restores both the debt remaining balance and any linked bank transaction. */
    suspend fun undoPayment(paymentId: String): AppResult<Unit> = paymentMutex.withLock {
        val payment = notebookDao.findPaymentById(paymentId) ?: return@withLock AppResult.Ok(Unit)
        if (payment.undone) return@withLock AppResult.Ok(Unit)
        val now = System.currentTimeMillis()
        notebookDao.upsertPayment(payment.copy(undone = true))

        val debt = notebookDao.findDebtById(payment.debtId)
        if (debt != null) {
            val activePaid = notebookDao.getActivePaymentsForDebt(debt.id).sumOf { it.amountRial }
            val revertedStatus = if (debt.itemKind == "CHECK") "PENDING" else "OPEN"
            notebookDao.upsertDebt(
                debt.copy(
                    paidAmountRial = activePaid,
                    status = if (activePaid >= debt.totalAmountRial) debt.status else revertedStatus,
                    updatedAt = now,
                    version = debt.version + 1
                )
            )
        }
        payment.linkedTransactionId?.let { txId ->
            accountingDao.findTransactionById(txId)?.let { tx ->
                accountingDao.upsertTransaction(tx.copy(linkedDebtId = null, updatedAt = now, version = tx.version + 1))
            }
        }
        AppResult.Ok(Unit)
    }

    /** Deleting a linked debt cleanly frees every linked bank transaction so it can be linked again. */
    suspend fun deleteDebtAndFreeLinks(debt: DebtEntity) = paymentMutex.withLock {
        val now = System.currentTimeMillis()
        val payments = notebookDao.getActivePaymentsForDebt(debt.id)
        for (p in payments) {
            p.linkedTransactionId?.let { txId ->
                accountingDao.findTransactionById(txId)?.let { tx ->
                    accountingDao.upsertTransaction(tx.copy(linkedDebtId = null, updatedAt = now, version = tx.version + 1))
                }
            }
            notebookDao.upsertPayment(p.copy(undone = true))
        }
        notebookDao.upsertDebt(debt.copy(deleted = true, updatedAt = now, version = debt.version + 1))
        debt.linkedReminderId?.let { notebookDao.deleteReminderPermanently(it) }
    }

    suspend fun updateCheckStatus(debt: DebtEntity, newStatus: String) {
        notebookDao.upsertDebt(debt.copy(status = newStatus, updatedAt = System.currentTimeMillis(), version = debt.version + 1))
    }

    suspend fun rejectLinkSuggestion(accountId: String, transactionId: String, debtId: String) {
        notebookDao.insertRejectedLink(RejectedLinkEntity(accountId, transactionId, debtId, System.currentTimeMillis()))
    }

    /** Suggests Accounting <-> Debt links near due date and amount (requires explicit user confirmation!). */
    suspend fun computeLinkSuggestions(
        accountId: String,
        transactions: List<BankTransactionEntity>,
        debts: List<DebtEntity>
    ): List<LinkSuggestion> {
        val rejected = notebookDao.getRejectedLinks(accountId)
            .map { "${it.transactionId}|${it.debtId}" }.toSet()
        val openDebts = debts.filter { !it.deleted && it.status in listOf("OPEN", "PENDING", "OVERDUE") && (it.totalAmountRial - it.paidAmountRial) > 0 }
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
        val open = debts.filter { !it.deleted && it.status !in listOf("SETTLED", "CLEARED") }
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
        fun buildExactInstallmentSchedule(
            totalRial: Long,
            count: Int,
            firstDueDate: JalaliDate
        ): List<JalaliInstallment> {
            if (count <= 0 || totalRial <= 0L) return emptyList()
            val base = totalRial / count
            val remainder = totalRial - (base * count)
            return (0 until count).map { i ->
                val due = JalaliCalendar.addMonths(firstDueDate, i)
                val amt = if (i == count - 1) base + remainder else base
                JalaliInstallment(index = i, year = due.year, month = due.month, day = due.day, amountRial = amt)
            }
        }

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
                    paidRial = o.optLong("paidRial", 0L)
                )
            }
        }.getOrDefault(emptyList())

        fun serializeInstallments(items: List<JalaliInstallment>): String = JSONArray().apply {
            items.forEach {
                put(JSONObject()
                    .put("index", it.index).put("year", it.year).put("month", it.month)
                    .put("day", it.day).put("amountRial", it.amountRial).put("paidRial", it.paidRial))
            }
        }.toString()
    }
}
