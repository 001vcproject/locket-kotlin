package com.example.modules.accounting

import com.example.core.data.BankSenderEntity
import com.example.core.util.PersianFormat

enum class SenderDecision { APPROVE, AUTO_APPROVE, PENDING, KEEP_REJECTED }

/**
 * Enforces strict bank sender approval rules:
 * 1. Personal mobile numbers (09..., +989..., 00989... in Persian/Latin) are NEVER auto-approved.
 * 2. Rejected senders/banks stay rejected and are never auto-approved again.
 * 3. Only an EXACT sender-name match to a confidently identified bank that already has an
 *    approved sender may auto-approve.
 * 4. Unknown or ambiguous senders always require explicit user approval.
 */
object SenderApprovalEngine {

    fun evaluateNewSender(
        senderAddress: String,
        detectedBankId: String?,
        existingSenders: List<BankSenderEntity>
    ): SenderDecision {
        val cleanSender = senderAddress.trim()
        val existingExact = existingSenders.firstOrNull {
            it.senderAddress.equals(cleanSender, ignoreCase = true)
        }
        if (existingExact != null) {
            return when (existingExact.status) {
                "APPROVED" -> SenderDecision.APPROVE
                "REJECTED" -> SenderDecision.KEEP_REJECTED
                else -> SenderDecision.PENDING
            }
        }

        // Security rule: personal mobile numbers can NEVER be auto-approved (spoofed deposit SMS risk)
        if (PersianFormat.isPersonalMobileNumber(cleanSender)) {
            return SenderDecision.PENDING
        }

        // Unknown bank must always wait for user approval
        if (detectedBankId == null || detectedBankId == IranianBanks.UNKNOWN.id) {
            return SenderDecision.PENDING
        }

        // Exact sender-name lookup must match the detected bank cleanly
        val exactBank = IranianBanks.findByExactSender(cleanSender)
        if (exactBank == null || exactBank.id != detectedBankId) {
            return SenderDecision.PENDING
        }

        // If the user explicitly rejected this bank before, keep it pending/rejected — never auto-approve
        val bankRejected = existingSenders.any {
            it.bankId == detectedBankId && it.status == "REJECTED"
        }
        if (bankRejected) {
            return SenderDecision.PENDING
        }

        // Auto-approve only when this exact bank already has an approved sender
        val bankAlreadyApproved = existingSenders.any {
            it.bankId == detectedBankId && it.status == "APPROVED"
        }
        return if (bankAlreadyApproved) SenderDecision.AUTO_APPROVE else SenderDecision.PENDING
    }
}
