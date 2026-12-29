package com.example.modules.accounting

import com.example.core.data.BankTransactionEntity
import kotlin.math.abs

/** Detected discrepancy (> 50,000 Rial / 5,000 Toman) between chain balance and bank-stated balance. */
data class DetectedDiscrepancy(
    val bankAccountId: String,
    val expectedBalanceRial: Long,
    val bankStatedBalanceRial: Long,
    val differenceRial: Long, // bankStated - expected
    val detectedAtMillis: Long
)

/** Suggested internal transfer pair between two tracked accounts owned by the same user. */
data class InternalTransferMatch(
    val outgoingTxId: String,
    val incomingTxId: String,
    val feeToleranceRial: Long
)

/**
 * Reconciliation & internal-transfer engine.
 *
 * Rules:
 * - Always examines at least the last 5 bank SMS of an account (expanding back to last certain balance).
 * - Order authority: balance chain -> in-text timestamp -> arrival time.
 * - Differences up to 50,000 Rial (5,000 Toman) caused by fees are ignored silently.
 * - Larger differences are surfaced for explicit user confirmation — never silently altered.
 * - Account balance displayed is ALWAYS the latest bank-stated balance.
 */
object ReconciliationEngine {
    const val FEE_TOLERANCE_RIAL = 50_000L // 5,000 Toman
    const val INTERNAL_TRANSFER_TIME_WINDOW_MS = 15 * 60_000L // 15 minutes
    const val INTERNAL_TRANSFER_FEE_TOLERANCE_RIAL = 150_000L // 15,000 Toman card-to-card/Paya fee max

    /**
     * Signed balance change a transaction should cause, fee included.
     * The parser stores the primary amount and the fee separately: a
     * withdrawal moves the balance by amount + fee, a deposit by
     * amount - fee. A fee-only transaction (txType FEE, amount == fee)
     * moves it by the amount alone — counting the fee again would double
     * it. Adjustments carry their signed difference in amountRial.
     */
    internal fun balanceDeltaRial(tx: BankTransactionEntity): Long = when (tx.direction) {
        "IN" -> tx.amountRial - tx.feeRial
        "OUT" -> if (tx.txType == "FEE") -tx.amountRial else -(tx.amountRial + tx.feeRial)
        "NEUTRAL" -> if (tx.isAdjustment) tx.amountRial else 0L
        else -> 0L
    }

    /** Orders transactions using balance-chain continuity first, then occurredAt, then arrivalAt. */
    fun orderTransactions(txs: List<BankTransactionEntity>): List<BankTransactionEntity> {
        if (txs.size <= 1) return txs
        val sortedByTime = txs.sortedWith(
            compareBy<BankTransactionEntity> { it.occurredAt }
                .thenBy { it.arrivalAt }
                .thenBy { it.id }
        ).toMutableList()

        // Local chain swap: if two nearby entries have inverted balance chain, reorder them cleanly
        var changed = true
        var passes = 0
        while (changed && passes < 4) {
            changed = false
            passes++
            for (i in 0 until sortedByTime.size - 1) {
                val a = sortedByTime[i]
                val b = sortedByTime[i + 1]
                val ba = a.resultingBalanceRial ?: continue
                val bb = b.resultingBalanceRial ?: continue
                val deltaA = balanceDeltaRial(a)
                val deltaB = balanceDeltaRial(b)
                val forwardMatches = abs((ba + deltaB) - bb) <= FEE_TOLERANCE_RIAL
                val swappedMatches = abs((bb + deltaA) - ba) <= FEE_TOLERANCE_RIAL
                if (!forwardMatches && swappedMatches) {
                    sortedByTime[i] = b
                    sortedByTime[i + 1] = a
                    changed = true
                }
            }
        }
        return sortedByTime
    }

    /**
     * Reconciles the account's latest window (at least 5 messages, expanding to last certain balance).
     * Returns the latest bank-stated balance and any discrepancy > 50,000 Rial.
     */
    fun reconcileAccount(
        bankAccountId: String,
        allAccountTxs: List<BankTransactionEntity>,
        fullHistory: Boolean = false
    ): Pair<Long?, List<DetectedDiscrepancy>> {
        val active = allAccountTxs.filter { !it.deleted }
        if (active.isEmpty()) return null to emptyList()

        val ordered = orderTransactions(active)
        val latestBankBalance = ordered.lastOrNull { it.resultingBalanceRial != null }?.resultingBalanceRial

        val startIdx = if (fullHistory || ordered.size <= 5) {
            0
        } else {
            // Expand from (size - 5) backwards until a certain bank-stated balance is found
            var idx = ordered.size - 5
            while (idx > 0 && ordered[idx].resultingBalanceRial == null) {
                idx--
            }
            idx
        }

        val discrepancies = mutableListOf<DetectedDiscrepancy>()
        var runningBalance: Long? = null

        for (i in startIdx until ordered.size) {
            val tx = ordered[i]
            val delta = balanceDeltaRial(tx)
            val expected = runningBalance?.let { it + delta }
            val stated = tx.resultingBalanceRial
            if (expected != null && stated != null && !tx.isAdjustment) {
                val diff = stated - expected
                if (abs(diff) > FEE_TOLERANCE_RIAL) {
                    discrepancies.add(
                        DetectedDiscrepancy(
                            bankAccountId = bankAccountId,
                            expectedBalanceRial = expected,
                            bankStatedBalanceRial = stated,
                            differenceRial = diff,
                            detectedAtMillis = tx.occurredAt
                        )
                    )
                }
            }
            runningBalance = stated ?: expected
        }
        return latestBankBalance to discrepancies
    }

    /**
     * Detects unambiguous internal transfers between two DIFFERENT tracked accounts of the same user.
     * Tolerates small fee differences; skips ambiguous pairs and user-excluded pairs.
     */
    fun detectInternalTransfers(transactions: List<BankTransactionEntity>): List<InternalTransferMatch> {
        val candidates = transactions.filter {
            !it.deleted && !it.isInternalTransfer && !it.internalTransferExcluded && !it.isAdjustment
        }
        val outs = candidates.filter { it.direction == "OUT" }
        val ins = candidates.filter { it.direction == "IN" }
        val matchedOut = mutableSetOf<String>()
        val matchedIn = mutableSetOf<String>()
        val results = mutableListOf<InternalTransferMatch>()

        for (outTx in outs) {
            if (outTx.id in matchedOut) continue
            val possibleIns = ins.filter { inTx ->
                inTx.id !in matchedIn &&
                    inTx.bankAccountId != outTx.bankAccountId &&
                    abs(inTx.occurredAt - outTx.occurredAt) <= INTERNAL_TRANSFER_TIME_WINDOW_MS &&
                    outTx.amountRial >= inTx.amountRial &&
                    (outTx.amountRial - inTx.amountRial) <= INTERNAL_TRANSFER_FEE_TOLERANCE_RIAL
            }
            // Strict rule: never guess when multiple matches are ambiguous!
            if (possibleIns.size == 1) {
                val inTx = possibleIns.first()
                matchedOut.add(outTx.id)
                matchedIn.add(inTx.id)
                results.add(
                    InternalTransferMatch(
                        outgoingTxId = outTx.id,
                        incomingTxId = inTx.id,
                        feeToleranceRial = outTx.amountRial - inTx.amountRial
                    )
                )
            }
        }
        return results
    }
}
