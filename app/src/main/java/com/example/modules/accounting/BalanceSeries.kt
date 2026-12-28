package com.example.modules.accounting

import com.example.core.data.BankAccountEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate

/**
 * H-12: per-day total-of-latest-balances series, shared by the Home chart
 * and the monthly report. Each point is the sum, at end of that Jalali day,
 * of every included account's latest bank-stated balance up to that day.
 * Mixing raw resulting balances of different accounts (the old Home chart)
 * produced a meaningless zig-zag. Hidden and excluded-from-total accounts
 * never contribute.
 */
object BalanceSeries {

    /** Points as (Jalali day, total balance Rial), oldest first. */
    fun perDayTotalLatestBalances(
        transactions: List<BankTransactionEntity>,
        accounts: List<BankAccountEntity>,
        fromMillis: Long? = null,
        toMillis: Long? = null
    ): List<Pair<JalaliDate, Long>> {
        val includedIds = accounts
            .filter { !it.deleted && !it.hidden && it.includeInTotal }
            .map { it.id }
            .toSet()
        if (includedIds.isEmpty()) return emptyList()
        val withBal = transactions
            .filter {
                !it.deleted && !it.pendingApproval &&
                    it.bankAccountId in includedIds && it.resultingBalanceRial != null
            }
            .sortedBy { it.occurredAt }
        val latestByAccount = mutableMapOf<String, Long>()
        val points = mutableListOf<Pair<JalaliDate, Long>>()
        var currentDay: JalaliDate? = null
        var currentDayInRange = false
        fun flushDay() {
            val day = currentDay ?: return
            if (currentDayInRange && latestByAccount.isNotEmpty()) {
                points.add(day to latestByAccount.values.sum())
            }
        }
        for (tx in withBal) {
            val day = JalaliCalendar.fromEpochMillis(tx.occurredAt)
            if (day != currentDay) {
                flushDay()
                currentDay = day
                val dayStart = JalaliCalendar.toEpochMillis(day, 0, 0, 0)
                currentDayInRange =
                    (fromMillis == null || dayStart >= fromMillis) &&
                        (toMillis == null || dayStart <= toMillis)
            }
            latestByAccount[tx.bankAccountId] = tx.resultingBalanceRial!!
        }
        flushDay()
        return points
    }
}
