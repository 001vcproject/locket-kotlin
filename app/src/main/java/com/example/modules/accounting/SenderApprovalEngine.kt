package com.example.modules.accounting

import com.example.core.data.BankSenderEntity
import com.example.core.util.PersianFormat

enum class SenderDecision { APPROVE, AUTO_APPROVE, PENDING, KEEP_REJECTED }

/**
 * Enforces strict bank sender approval rules:
 * 1. Approval is keyed by (canonical sender address, bank) — never by
 *    address alone. Shared bulk numbers (e.g. 3000) carry several banks;
 *    approving one bank on that number must not approve the others, and
 *    rejecting one must not silently reject or resurrect another.
 * 2. Address spellings are canonicalized before matching (+98 / 0098 / 0 /
 *    Persian digits / spacing / case), so a rejected sender cannot walk
 *    back in by changing format.
 * 3. Personal mobile numbers (09..., +989..., 00989... in Persian/Latin)
 *    are NEVER auto-approved — including Blu's mobile-shaped sender, which
 *    always needs the user's explicit approval.
 * 4. Rejected (address, bank) pairs stay rejected and are never
 *    auto-approved again.
 * 5. Only an EXACT sender-name match to a confidently identified bank that
 *    already has an approved sender may auto-approve — and even then the
 *    message itself must corroborate the bank: either its masked account
 *    tail matches a tail already known for that bank, or the body carries
 *    the bank's name. Sender IDs alone are rentable/spoofable, so a bare
 *    exact-name match is no longer enough.
 * 6. Unknown or ambiguous senders always require explicit user approval.
 */
object SenderApprovalEngine {

    fun evaluateNewSender(
        senderAddress: String,
        detectedBankId: String?,
        existingSenders: List<BankSenderEntity>,
        messageBody: String? = null,
        maskedTail: String? = null,
        knownTailsForBank: Set<String> = emptySet()
    ): SenderDecision {
        val canonical = PersianFormat.canonicalSenderAddress(senderAddress)
        val sameAddress = existingSenders.filter {
            !it.deleted && PersianFormat.canonicalSenderAddress(it.senderAddress) == canonical
        }

        // The (address, bank) pair is the unit of approval. A record for a
        // different bank on the same shared bulk number says nothing about
        // this bank — neither approval nor rejection carries over.
        val exact = sameAddress.firstOrNull { it.bankId == detectedBankId }
        if (exact != null) {
            return when (exact.status) {
                "APPROVED" -> SenderDecision.APPROVE
                "REJECTED" -> SenderDecision.KEEP_REJECTED
                else -> SenderDecision.PENDING
            }
        }

        // Security rule: personal mobile numbers can NEVER be auto-approved
        // (spoofed deposit SMS risk). Blu's mobile-shaped sender included.
        if (PersianFormat.isPersonalMobileNumber(senderAddress)) {
            return SenderDecision.PENDING
        }

        // Unknown bank must always wait for user approval, even when this
        // address is approved for some other bank.
        if (detectedBankId == null || detectedBankId == IranianBanks.UNKNOWN.id) {
            return SenderDecision.PENDING
        }

        // Exact sender-name lookup must match the detected bank cleanly
        val exactBank = IranianBanks.findByExactSender(senderAddress)
        if (exactBank == null || exactBank.id != detectedBankId) {
            return SenderDecision.PENDING
        }

        // If the user explicitly rejected this bank before, keep it
        // pending/rejected — never auto-approve.
        val bankRejected = existingSenders.any {
            !it.deleted && it.bankId == detectedBankId && it.status == "REJECTED"
        }
        if (bankRejected) {
            return SenderDecision.PENDING
        }

        // Auto-approve only when this exact bank already has an approved sender
        val bankAlreadyApproved = existingSenders.any {
            !it.deleted && it.bankId == detectedBankId && it.status == "APPROVED"
        }
        if (!bankAlreadyApproved) return SenderDecision.PENDING

        // Corroboration from the message itself (tail or bank name).
        val tailDigits = maskedTail?.let { PersianFormat.toLatinDigits(it) }
            ?.filter { it.isDigit() }
            ?.takeIf { it.length >= 4 }
        val knownTailDigits = knownTailsForBank
            .map { PersianFormat.toLatinDigits(it).filter { c -> c.isDigit() } }
            .filter { it.length >= 4 }
            .toSet() + existingSenders
            .filter { !it.deleted && it.bankId == detectedBankId && it.status == "APPROVED" }
            .mapNotNull { it.maskedTail }
            .map { PersianFormat.toLatinDigits(it).filter { c -> c.isDigit() } }
            .filter { it.length >= 4 }
        val tailMatches = tailDigits != null && tailDigits in knownTailDigits
        val body = messageBody?.let { PersianFormat.normalizePersian(it) }.orEmpty()
        val bankNameInBody = body.isNotEmpty() && (
            body.contains(PersianFormat.normalizePersian(exactBank.nameFa)) ||
                exactBank.bodyKeywords.any { kw ->
                    // Only strong keywords count as "bank name" evidence;
                    // short generic words (e.g. a bare city/common noun)
                    // appear in unrelated messages.
                    kw.length >= 5 &&
                        body.contains(PersianFormat.normalizePersian(kw))
                }
            )
        return if (tailMatches || bankNameInBody) {
            SenderDecision.AUTO_APPROVE
        } else {
            SenderDecision.PENDING
        }
    }
}
