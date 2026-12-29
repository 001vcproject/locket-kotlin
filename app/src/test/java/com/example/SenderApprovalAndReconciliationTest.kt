package com.example

import com.example.core.data.BankSenderEntity
import com.example.core.data.BankTransactionEntity
import com.example.modules.accounting.ReconciliationEngine
import com.example.modules.accounting.SenderApprovalEngine
import com.example.modules.accounting.SenderDecision
import org.junit.Assert.*
import org.junit.Test

class SenderApprovalAndReconciliationTest {

    private fun sender(addr: String, bankId: String, status: String) = BankSenderEntity(
        id = addr, accountId = "acc1", senderAddress = addr, bankId = bankId,
        status = status, createdAt = 1L, updatedAt = 1L
    )

    private fun tx(
        id: String, acc: String, dir: String, amount: Long, bal: Long?, ts: Long
    ) = BankTransactionEntity(
        id = id, accountId = "acc1", bankAccountId = acc, bankId = "mellat",
        fingerprint = "fp_$id", direction = dir, amountRial = amount,
        resultingBalanceRial = bal, occurredAt = ts, arrivalAt = ts,
        txType = "TRANSFER", channel = "شتاب", createdAt = ts, updatedAt = ts
    )

    @Test
    fun `personal mobile number is never auto approved even for approved bank`() {
        val existing = listOf(sender("BANKMELLAT", "mellat", "APPROVED"))
        assertEquals(SenderDecision.PENDING, SenderApprovalEngine.evaluateNewSender("09120001122", "mellat", existing))
        assertEquals(SenderDecision.PENDING, SenderApprovalEngine.evaluateNewSender("+989120001122", "mellat", existing))
        assertEquals(SenderDecision.PENDING, SenderApprovalEngine.evaluateNewSender("00989120001122", "mellat", existing))
        assertEquals(SenderDecision.PENDING, SenderApprovalEngine.evaluateNewSender("۰۹۱۲۰۰۰۱۱۲۲", "mellat", existing))
    }

    @Test
    fun `blu mobile shaped sender needs explicit approval never auto`() {
        val approved = listOf(sender("blubank", "blu", "APPROVED"))
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender("+989999987641", "blu", approved)
        )
        val rejected = listOf(sender("+989999987641", "blu", "REJECTED"))
        assertEquals(
            SenderDecision.KEEP_REJECTED,
            SenderApprovalEngine.evaluateNewSender("+989999987641", "blu", rejected)
        )
    }

    @Test
    fun `exact same bank sender auto approves only with tail or bank name evidence`() {
        val approved = listOf(sender("MELLAT", "mellat", "APPROVED"))
        // Bare exact sender-name match is no longer enough.
        assertEquals(SenderDecision.PENDING, SenderApprovalEngine.evaluateNewSender("BANKMELLAT", "mellat", approved))
        // Bank name in the body corroborates.
        assertEquals(
            SenderDecision.AUTO_APPROVE,
            SenderApprovalEngine.evaluateNewSender(
                "BANKMELLAT", "mellat", approved,
                messageBody = "بانک ملت\nواریز ۱۰۰٬۰۰۰ ریال"
            )
        )
        // Known account tail corroborates even without the bank name.
        assertEquals(
            SenderDecision.AUTO_APPROVE,
            SenderApprovalEngine.evaluateNewSender(
                "BANKMELLAT", "mellat", approved,
                messageBody = "واریز ۱۰۰٬۰۰۰ ریال",
                maskedTail = "1234",
                knownTailsForBank = setOf("1234")
            )
        )
        // Unknown tail does not.
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender(
                "BANKMELLAT", "mellat", approved,
                messageBody = "واریز ۱۰۰٬۰۰۰ ریال",
                maskedTail = "9999",
                knownTailsForBank = setOf("1234")
            )
        )

        val rejected = listOf(sender("MELLAT", "mellat", "REJECTED"))
        assertEquals(
            SenderDecision.PENDING,
            SenderApprovalEngine.evaluateNewSender(
                "BANKMELLAT", "mellat", rejected,
                messageBody = "بانک ملت\nواریز"
            )
        )
    }

    @Test
    fun `reconciliation ignores small fee difference up to 50000 rial and flags larger`() {
        val smallGap = listOf(
            tx("1", "ba1", "IN", 1_000_000L, 1_000_000L, 1_000L),
            tx("2", "ba1", "OUT", 200_000L, 760_000L, 2_000L) // 40,000 Rial fee gap -> ignored
        )
        val (bal1, disc1) = ReconciliationEngine.reconcileAccount("ba1", smallGap, fullHistory = true)
        assertEquals(760_000L, bal1)
        assertTrue(disc1.isEmpty())

        val largeGap = listOf(
            tx("1", "ba1", "IN", 1_000_000L, 1_000_000L, 1_000L),
            tx("2", "ba1", "OUT", 200_000L, 600_000L, 2_000L) // 200,000 Rial gap -> flagged
        )
        val (bal2, disc2) = ReconciliationEngine.reconcileAccount("ba1", largeGap, fullHistory = true)
        assertEquals(600_000L, bal2)
        assertEquals(1, disc2.size)
        assertEquals(-200_000L, disc2.first().differenceRial)
    }

    @Test
    fun `detects internal transfers with fee tolerance and skips ambiguous pairs`() {
        val validPair = listOf(
            tx("out1", "ba1", "OUT", 500_000L, 500_000L, 10_000L),
            tx("in1", "ba2", "IN", 494_000L, 1_494_000L, 12_000L) // 6,000 Rial transfer fee
        )
        val matches = ReconciliationEngine.detectInternalTransfers(validPair)
        assertEquals(1, matches.size)
        assertEquals("out1", matches.first().outgoingTxId)
        assertEquals("in1", matches.first().incomingTxId)

        val ambiguous = listOf(
            tx("out1", "ba1", "OUT", 500_000L, 500_000L, 10_000L),
            tx("in1", "ba2", "IN", 500_000L, 1_000_000L, 11_000L),
            tx("in2", "ba3", "IN", 500_000L, 2_000_000L, 12_000L)
        )
        assertTrue(ReconciliationEngine.detectInternalTransfers(ambiguous).isEmpty())
    }

    @Test
    fun `reconciliation tolerance boundary is exact at 50000 rial`() {
        val exact50k = listOf(
            tx("1", "ba1", "IN", 1_000_000L, 1_000_000L, 1_000L),
            tx("2", "ba1", "OUT", 200_000L, 750_000L, 2_000L) // exact 50,000 Rial gap -> within tolerance
        )
        assertTrue(ReconciliationEngine.reconcileAccount("ba1", exact50k, fullHistory = true).second.isEmpty())

        val over50k = listOf(
            tx("1", "ba1", "IN", 1_000_000L, 1_000_000L, 1_000L),
            tx("2", "ba1", "OUT", 200_000L, 749_999L, 2_000L) // 50,001 Rial gap -> flagged
        )
        val disc = ReconciliationEngine.reconcileAccount("ba1", over50k, fullHistory = true).second
        assertEquals(1, disc.size)
        assertEquals(-50_001L, disc.first().differenceRial)
    }

    @Test
    fun `revoked sender stays rejected on subsequent message`() {
        val revoked = listOf(sender("982000123", "saman", "REJECTED"))
        assertEquals(SenderDecision.KEEP_REJECTED, SenderApprovalEngine.evaluateNewSender("982000123", "saman", revoked))
    }

    @Test
    fun `T10 internal transfer flags keep original direction so reconciliation stays exact`() {
        val outMarked = tx("out1", "ba1", "OUT", 500_000L, 500_000L, 2_000L).copy(
            isInternalTransfer = true, internalTransferPairId = "in1"
        )
        val prev = tx("p0", "ba1", "IN", 1_000_000L, 1_000_000L, 1_000L)
        val (_, discs) = ReconciliationEngine.reconcileAccount("ba1", listOf(prev, outMarked), fullHistory = true)
        assertTrue("Expected zero discrepancy when OUT direction is preserved on internal transfer", discs.isEmpty())

        val inMarked = tx("in1", "ba2", "IN", 500_000L, 1_500_000L, 2_500L).copy(
            isInternalTransfer = true, internalTransferPairId = "out1"
        )
        val prev2 = tx("p1", "ba2", "IN", 1_000_000L, 1_000_000L, 1_000L)
        val (_, discs2) = ReconciliationEngine.reconcileAccount("ba2", listOf(prev2, inMarked), fullHistory = true)
        assertTrue("Expected zero discrepancy when IN direction is preserved on internal transfer", discs2.isEmpty())
    }
}

