package com.example

import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import org.junit.Assert.*
import org.junit.Test

class MoneyAndJalaliTest {

    @Test
    fun `rial to toman drops final digit without decimals`() {
        assertEquals(123L, Money.rialToToman(1_234L))
        assertEquals(0L, Money.rialToToman(9L))
        assertEquals(100_000L, Money.rialToToman(1_000_000L))
        assertEquals("۱۲۳ تومان", Money.formatTomanFromRial(1_234L))
    }

    @Test
    fun `totals sum exact rial before single conversion to toman`() {
        val rials = listOf(19L, 19L, 19L) // shown Tomans are 1+1+1=3, exact sum is 57 Rial -> 5 Toman
        assertEquals(5L, Money.sumRialToToman(rials))
    }

    @Test
    fun `privacy masking hides amounts with dots`() {
        val masked = Money.formatTomanFromRial(987_654_321L, hideAmounts = true)
        assertTrue(masked.contains("••••"))
        assertFalse(masked.contains("۹"))
        assertFalse(masked.contains("9"))
    }

    @Test
    fun `jalali leap years and month lengths are exact`() {
        assertTrue(JalaliCalendar.isLeapYear(1399))
        assertTrue(JalaliCalendar.isLeapYear(1403))
        assertFalse(JalaliCalendar.isLeapYear(1404))
        assertEquals(30, JalaliCalendar.monthLength(1403, 12))
        assertEquals(29, JalaliCalendar.monthLength(1404, 12))
        assertEquals(31, JalaliCalendar.monthLength(1404, 1))
        assertEquals(30, JalaliCalendar.monthLength(1404, 7))
    }

    @Test
    fun `jalali gregorian roundtrip and saturday first weekday alignment`() {
        // 2025-03-21 is 1404/01/01 (Friday = weekday index 6)
        val nowruz1404 = JalaliCalendar.gregorianToJalali(2025, 3, 21)
        assertEquals(JalaliDate(1404, 1, 1), nowruz1404)
        assertEquals(6, JalaliCalendar.weekdayIndexSaturdayFirst(nowruz1404))

        val grid = JalaliCalendar.buildMonthGrid(1404, 1)
        // First 6 cells must be null (Sat..Thu empty), index 6 is 1 Farvardin (Friday)
        for (i in 0..5) assertNull(grid[i])
        assertEquals(JalaliDate(1404, 1, 1), grid[6])
        assertEquals(0, grid.size % 7)

        val (gy, gm, gd) = JalaliCalendar.jalaliToGregorian(1404, 1, 1)
        assertEquals(Triple(2025, 3, 21), Triple(gy, gm, gd))
    }

    @Test
    fun `jalali addYears clamps leap day 30 esfand safely`() {
        val leapEnd = JalaliDate(1403, 12, 30)
        val next = JalaliCalendar.addYears(leapEnd, 1)
        assertEquals(JalaliDate(1404, 12, 29), next)
    }

    @Test
    fun `persian normalization and mobile detection`() {
        assertEquals("موجودی کارت", PersianFormat.normalizePersian("موجودي كارت"))
        assertEquals("1234", PersianFormat.toLatinDigits("۱۲٣٤"))
        assertTrue(PersianFormat.isPersonalMobileNumber("09120001122"))
        assertTrue(PersianFormat.isPersonalMobileNumber("+989120001122"))
        assertTrue(PersianFormat.isPersonalMobileNumber("00989120001122"))
        assertTrue(PersianFormat.isPersonalMobileNumber("۰۹۱۲۰۰۰۱۱۲۲"))
        assertFalse(PersianFormat.isPersonalMobileNumber("BANKMELLAT"))
        assertFalse(PersianFormat.isPersonalMobileNumber("98200033"))
    }

    @Test
    fun `jalali addMonths clamps day 31 into 30-day and esfand months`() {
        assertEquals(JalaliDate(1404, 7, 30), JalaliCalendar.addMonths(JalaliDate(1404, 6, 31), 1))
        assertEquals(JalaliDate(1404, 12, 29), JalaliCalendar.addMonths(JalaliDate(1404, 11, 30), 1))
        assertEquals(JalaliDate(1403, 12, 30), JalaliCalendar.addMonths(JalaliDate(1403, 11, 30), 1))
    }

    @Test
    fun `jalali month bounds enclose start and end timestamps cleanly`() {
        val (start, end) = JalaliCalendar.monthBoundsMillis(1404, 1)
        assertTrue(end > start)
        assertEquals(JalaliDate(1404, 1, 1), JalaliCalendar.fromEpochMillis(start))
        assertEquals(JalaliDate(1404, 1, 31), JalaliCalendar.fromEpochMillis(end))
    }
}

