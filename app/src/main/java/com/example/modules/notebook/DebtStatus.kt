package com.example.modules.notebook

import com.example.core.data.DebtEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate

/**
 * M-05: the status a debt/installment/check should be *shown* with.
 *
 * OVERDUE was defined in the schema and rendered in the UI but nothing ever
 * set it, so past-due items kept showing as OPEN/PENDING forever. The
 * effective status is now derived from the Jalali due date at read time —
 * no background job and no stored value that can go stale:
 * - terminal states (SETTLED, CLEARED, RETURNED, BOUNCED) are kept as stored;
 * - a fully paid item is SETTLED (or CLEARED for checks);
 * - an open/pending item whose due date is before today is OVERDUE.
 */
fun effectiveDebtStatus(
    debt: DebtEntity,
    today: JalaliDate = JalaliCalendar.today()
): String {
    if (debt.status in TERMINAL_DEBT_STATUSES) return debt.status
    if (debt.paidAmountRial >= debt.totalAmountRial) {
        return if (debt.itemKind == "CHECK") "CLEARED" else "SETTLED"
    }
    val due = JalaliDate(debt.dueJalaliYear, debt.dueJalaliMonth, debt.dueJalaliDay)
    val dueMillis = JalaliCalendar.toEpochMillis(due, 0, 0, 0)
    val todayMillis = JalaliCalendar.toEpochMillis(today, 0, 0, 0)
    return if (dueMillis < todayMillis) "OVERDUE" else debt.status
}

val TERMINAL_DEBT_STATUSES: Set<String> = setOf("SETTLED", "CLEARED", "RETURNED", "BOUNCED")

/** True while the item still represents money to collect or pay. */
fun isDebtOpen(debt: DebtEntity, today: JalaliDate = JalaliCalendar.today()): Boolean =
    !debt.deleted &&
        effectiveDebtStatus(debt, today) in setOf("OPEN", "PENDING", "OVERDUE", "BOUNCED") &&
        (debt.totalAmountRial - debt.paidAmountRial) > 0L

/**
 * M-05: legal check-status transitions. A check can be cleared, returned
 * (عودت) or bounce; a bounced check can be re-presented (back to PENDING —
 * "revert bounced"), then cleared or returned. Anything else is rejected
 * instead of silently writing an arbitrary status string.
 */
val CHECK_STATUS_TRANSITIONS: Map<String, Set<String>> = mapOf(
    "PENDING" to setOf("CLEARED", "BOUNCED", "RETURNED"),
    "OVERDUE" to setOf("CLEARED", "BOUNCED", "RETURNED"),
    "BOUNCED" to setOf("PENDING", "CLEARED", "RETURNED"),
    "CLEARED" to emptySet(),
    "RETURNED" to setOf("PENDING")
)

fun isLegalCheckTransition(fromStatus: String, toStatus: String): Boolean =
    CHECK_STATUS_TRANSITIONS[fromStatus]?.contains(toStatus) == true
