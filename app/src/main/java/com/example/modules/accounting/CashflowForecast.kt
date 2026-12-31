package com.example.modules.accounting

import com.example.core.data.BankTransactionEntity
import com.example.core.data.DebtEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.PersianFormat
import kotlin.math.abs

/** Detected recurring monthly payment (rent, subscription, installment). */
data class RecurringBill(
    val merchantLabel: String,
    val averageAmountRial: Long,
    val expectedDayOfMonth: Int,
    val occurrenceCount: Int,
    val alreadyPaidThisMonth: Boolean
)

/** End-of-month projected balance alongside remaining recurring bills and due debts/checks. */
data class CashflowForecast(
    val jalaliYear: Int,
    val jalaliMonth: Int,
    val currentBalanceRial: Long,
    val remainingRecurringRial: Long,
    val dueDebtsAndChecksRial: Long,
    val projectedEndOfMonthRial: Long,
    val recurringBills: List<RecurringBill>,
    val dueDebtCount: Int
)

object CashflowForecastEngine {
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val LOOKBACK_MS = 130L * DAY_MS
    private const val MIN_INTERVAL_DAYS = 25L
    private const val MAX_INTERVAL_DAYS = 35L
    private const val AMOUNT_TOLERANCE = 0.15

    fun detectRecurringBills(
        transactions: List<BankTransactionEntity>,
        targetYear: Int,
        targetMonth: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): List<RecurringBill> {
        val (monthStart, monthEnd) = JalaliCalendar.monthBoundsMillis(targetYear, targetMonth)
        val cutoff = nowMillis - LOOKBACK_MS
        val candidates = transactions.filter { tx ->
            !tx.deleted &&
                !tx.pendingApproval &&
                !tx.isInternalTransfer &&
                !tx.isAdjustment &&
                tx.direction == "OUT" &&
                tx.amountRial > 0L &&
                tx.occurredAt >= cutoff &&
                tx.occurredAt <= monthEnd &&
                tx.merchantOrCounterparty.isNotBlank()
        }

        val grouped = candidates.groupBy { PersianFormat.searchKey(it.merchantOrCounterparty) }
            .filterKeys { it.isNotEmpty() }

        return grouped.values.mapNotNull { txs ->
            if (txs.size < 2) return@mapNotNull null
            val sorted = txs.sortedBy { it.occurredAt }
            // Check median/average amount consistency within ±15%.
            val avg = sorted.map { it.amountRial }.average().toLong()
            if (avg <= 0L) return@mapNotNull null
            val consistent = sorted.filter {
                abs(it.amountRial - avg).toDouble() / avg.toDouble() <= AMOUNT_TOLERANCE
            }
            if (consistent.size < 2) return@mapNotNull null

            // Require at least one consecutive pair roughly monthly (25..35 days apart).
            var hasMonthlyGap = false
            for (i in 1 until consistent.size) {
                val gapDays = (consistent[i].occurredAt - consistent[i - 1].occurredAt) / DAY_MS
                if (gapDays in MIN_INTERVAL_DAYS..MAX_INTERVAL_DAYS) {
                    hasMonthlyGap = true
                    break
                }
            }
            if (!hasMonthlyGap) return@mapNotNull null

            val daysOfMonth = consistent.map { JalaliCalendar.fromEpochMillis(it.occurredAt).day }
            val expectedDay = daysOfMonth.sorted()[daysOfMonth.size / 2]
            val paidThisMonth = consistent.any { it.occurredAt in monthStart..monthEnd }
            val label = consistent.last().merchantOrCounterparty.trim()

            RecurringBill(
                merchantLabel = label,
                averageAmountRial = consistent.map { it.amountRial }.average().toLong(),
                expectedDayOfMonth = expectedDay,
                occurrenceCount = consistent.size,
                alreadyPaidThisMonth = paidThisMonth
            )
        }.sortedWith(compareBy<RecurringBill> { it.alreadyPaidThisMonth }.thenBy { it.expectedDayOfMonth })
    }

    fun computeForecast(
        currentBalanceRial: Long,
        transactions: List<BankTransactionEntity>,
        debts: List<DebtEntity>,
        targetYear: Int,
        targetMonth: Int,
        today: JalaliDate = JalaliCalendar.today(),
        nowMillis: Long = System.currentTimeMillis()
    ): CashflowForecast {
        val bills = detectRecurringBills(transactions, targetYear, targetMonth, nowMillis)
        val remainingBillsRial = bills
            .filter { !it.alreadyPaidThisMonth }
            .sumOf { it.averageAmountRial }

        val dueDebts = debts.filter { d ->
            !d.deleted &&
                d.status == "OPEN" &&
                d.direction == "I_OWE" &&
                d.dueJalaliYear == targetYear &&
                d.dueJalaliMonth == targetMonth &&
                d.dueJalaliDay >= today.day &&
                d.totalAmountRial > d.paidAmountRial
        }
        val dueDebtsRial = dueDebts.sumOf { (it.totalAmountRial - it.paidAmountRial).coerceAtLeast(0L) }
        val projected = currentBalanceRial - remainingBillsRial - dueDebtsRial

        return CashflowForecast(
            jalaliYear = targetYear,
            jalaliMonth = targetMonth,
            currentBalanceRial = currentBalanceRial,
            remainingRecurringRial = remainingBillsRial,
            dueDebtsAndChecksRial = dueDebtsRial,
            projectedEndOfMonthRial = projected,
            recurringBills = bills,
            dueDebtCount = dueDebts.size
        )
    }
}
