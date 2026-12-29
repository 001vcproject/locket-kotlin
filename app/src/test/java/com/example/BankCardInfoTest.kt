package com.example

import com.example.core.util.PersianFormat
import com.example.modules.accounting.BankCardInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Made-up numbers only. */
class BankCardInfoTest {
    @Test
    fun `input is normalised to bare latin digits`() {
        assertEquals("6037000011112222", BankCardInfo.digits("۶۰۳۷-۰۰۰۰ ۱۱۱۱ ۲۲۲۲", 16))
        assertEquals("062960000000100324200001", BankCardInfo.ibanDigits("IR06 2960 0000 0010 0324 2000 01"))
    }

    @Test
    fun `values are grouped for reading`() {
        assertEquals("6037 0000 1111 2222", BankCardInfo.groupCard("6037000011112222"))
        assertEquals("IR06 2960 0000 0010 0324 2000 01", BankCardInfo.groupIban("062960000000100324200001"))
        assertEquals("08/07", BankCardInfo.formatExpiry("0807"))
    }

    @Test
    fun `validation accepts empty and catches typos`() {
        assertNull(BankCardInfo.cardError(""))
        assertNotNull(BankCardInfo.cardError("6037"))
        assertNotNull(BankCardInfo.cardError("6037000011112222"))
        assertNull(BankCardInfo.cardError("6037990000001238"))
        assertNotNull(BankCardInfo.expiryError("ab12"))
        assertNull(BankCardInfo.ibanError("062960000000100324200001"))
        assertNotNull(BankCardInfo.ibanError("062960000000100324200002"))
        assertNotNull(BankCardInfo.expiryError("0813"))
        assertNull(BankCardInfo.cvvError("123"))
    }

    @Test
    fun `tail is only masked when hiding is on`() {
        assertEquals("2223", PersianFormat.formatCardTail("2223", hide = false))
        assertEquals("•••• 2223", PersianFormat.formatCardTail("2223", hide = true))
    }
}
