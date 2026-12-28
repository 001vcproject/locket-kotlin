package com.example.modules.notebook

import com.example.core.data.ReminderEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate

/** One scheduled occurrence of a reminder: its Jalali target date and alarm trigger. */
data class ReminderOccurrence(
    val date: JalaliDate,
    val triggerAtMillis: Long
)

/**
 * Non-sensitive recurrence parameters. This is exactly what may be stored in
 * the locked-readable alarm index (no title, notes or amount) so recurring
 * reminders keep firing while the encrypted DB is locked (C-02).
 */
data class RecurrenceSpec(
    val recurrence: String,
    val customIntervalDays: Int = 0,
    val anchorDay: Int = 1,
    val hourOfDay: Int = 9,
    val minuteOfHour: Int = 0,
    val advanceNoticeMinutes: Int = 0
) {
    val isRecurring: Boolean get() = recurrence != "ONCE"

    fun triggerFor(date: JalaliDate): Long =
        JalaliCalendar.toEpochMillis(date, hourOfDay, minuteOfHour, 0) -
            advanceNoticeMinutes * 60_000L

    fun occurrence(date: JalaliDate): ReminderOccurrence =
        ReminderOccurrence(date, triggerFor(date))

    /** Next occurrence after [from], preserving [anchorDay] across short Jalali months. */
    fun nextOccurrence(from: ReminderOccurrence): ReminderOccurrence? {
        val anchor = anchorDay.takeIf { it in 1..31 } ?: from.date.day
        val nextDate = when (recurrence) {
            "DAILY" -> JalaliCalendar.addDays(from.date, 1)
            "WEEKLY" -> JalaliCalendar.addDays(from.date, 7)
            "MONTHLY_JALALI" ->
                JalaliCalendar.addMonthsWithAnchor(from.date.year, from.date.month, anchor, 1)
            "YEARLY_JALALI" -> JalaliCalendar.addYears(from.date, 1)
            "CUSTOM_DAYS" ->
                if (customIntervalDays > 0) JalaliCalendar.addDays(from.date, customIntervalDays)
                else return null
            else -> return null
        }
        return occurrence(nextDate)
    }
}

fun ReminderEntity.recurrenceSpec(): RecurrenceSpec = RecurrenceSpec(
    recurrence = recurrence,
    customIntervalDays = customIntervalDays,
    anchorDay = anchorDay,
    hourOfDay = hourOfDay,
    minuteOfHour = minuteOfHour,
    advanceNoticeMinutes = advanceNoticeMinutes
)

/**
 * C-02 + H-03 recurrence semantics, shared by the repository, the alarm
 * receiver (locked and unlocked) and reconcile-on-unlock:
 *
 * - The stored target date is the *current* occurrence. Firing an alarm does
 *   NOT advance it; it only schedules the next occurrence's alarm. The
 *   occurrence is advanced exactly once, by whichever happens first:
 *   the user tapping "done", or the next occurrence's alarm firing.
 * - Snooze is a separate one-off alarm for the current occurrence; it never
 *   moves the target date and never replaces the next-occurrence alarm.
 * - Catch-up: if several occurrences elapsed (device off / locked for
 *   days), the current occurrence becomes the latest due one and the next
 *   future occurrence is scheduled — missed cycles do not refire one by one.
 */
object ReminderRecurrence {

    /**
     * Trigger of the current occurrence. [ReminderEntity.nextTriggerAt] is
     * authoritative, except for legacy rows where snooze overwrote it with
     * the snooze time — those recompute from the target date.
     */
    fun occurrenceTriggerAt(reminder: ReminderEntity): Long {
        val snooze = reminder.snoozedUntil
        return if (snooze != null && reminder.nextTriggerAt == snooze) {
            reminder.recurrenceSpec().triggerFor(
                JalaliDate(reminder.targetJalaliYear, reminder.targetJalaliMonth, reminder.targetJalaliDay)
            )
        } else {
            reminder.nextTriggerAt
        }
    }

    fun currentOccurrence(reminder: ReminderEntity): ReminderOccurrence = ReminderOccurrence(
        JalaliDate(reminder.targetJalaliYear, reminder.targetJalaliMonth, reminder.targetJalaliDay),
        occurrenceTriggerAt(reminder)
    )

    fun nextOccurrence(reminder: ReminderEntity): ReminderOccurrence? =
        reminder.recurrenceSpec().nextOccurrence(currentOccurrence(reminder))

    /**
     * The occurrence whose alarm should be armed: the current one while it
     * is in the future, otherwise the next occurrence (the current one is
     * already due and stays visible until done/superseded). Null for a due
     * one-off reminder.
     */
    fun mainAlarmOccurrence(
        spec: RecurrenceSpec,
        current: ReminderOccurrence,
        nowMillis: Long
    ): ReminderOccurrence? =
        if (current.triggerAtMillis > nowMillis) current else spec.nextOccurrence(current)

    /**
     * Advances [current] while the following occurrence is also due, landing
     * on the latest due occurrence (or [current] itself if it is future).
     */
    fun latestDueOccurrence(
        spec: RecurrenceSpec,
        current: ReminderOccurrence,
        nowMillis: Long
    ): ReminderOccurrence {
        var occ = current
        var guard = 0
        while (guard++ < 10_000) {
            val next = spec.nextOccurrence(occ) ?: break
            if (next.triggerAtMillis > nowMillis) break
            occ = next
        }
        return occ
    }

    /** First occurrence strictly after [nowMillis] reachable from [current], if recurring. */
    fun firstFutureOccurrence(
        spec: RecurrenceSpec,
        current: ReminderOccurrence,
        nowMillis: Long
    ): ReminderOccurrence? {
        var occ = current
        var guard = 0
        while (occ.triggerAtMillis <= nowMillis && guard++ < 10_000) {
            occ = spec.nextOccurrence(occ) ?: return null
        }
        return occ.takeIf { it.triggerAtMillis > nowMillis }
    }

    /** Copy of [reminder] advanced to occurrence [to] (snooze cleared). */
    fun advancedTo(
        reminder: ReminderEntity,
        to: ReminderOccurrence,
        nowMillis: Long
    ): ReminderEntity = reminder.copy(
        targetJalaliYear = to.date.year,
        targetJalaliMonth = to.date.month,
        targetJalaliDay = to.date.day,
        nextTriggerAt = to.triggerAtMillis,
        snoozedUntil = null,
        completed = false,
        updatedAt = nowMillis,
        version = reminder.version + 1
    )
}
