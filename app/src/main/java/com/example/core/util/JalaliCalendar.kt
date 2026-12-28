package com.example.core.util

import java.util.Calendar
import java.util.TimeZone

/**
 * Exact Jalali (Solar Hijri) date representation and conversion utilities.
 * Uses the standard Asia/Tehran timezone and places weeks strictly Saturday (0) through Friday (6).
 */
data class JalaliDate(
    val year: Int,
    val month: Int, // 1..12
    val day: Int    // 1..31
) : Comparable<JalaliDate> {

    init {
        require(month in 1..12) { "ماه جلالی نامعتبر است: $month" }
        val maxDay = JalaliCalendar.monthLength(year, month)
        require(day in 1..maxDay) { "روز جلالی نامعتبر است: $year/$month/$day" }
    }

    override fun compareTo(other: JalaliDate): Int {
        if (year != other.year) return year.compareTo(other.year)
        if (month != other.month) return month.compareTo(other.month)
        return day.compareTo(other.day)
    }

    fun monthKey(): String = "$year-${month.toString().padStart(2, '0')}"

    fun dayKey(): String = "$year-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

    fun formatShort(): String =
        PersianFormat.toPersianDigits("$year/${month.toString().padStart(2, '0')}/${day.toString().padStart(2, '0')}")

    fun formatLong(): String =
        "${PersianFormat.toPersianDigits(day.toString())} ${JalaliCalendar.monthName(month)} ${PersianFormat.toPersianDigits(year.toString())}"

    fun formatDayMonth(): String =
        "${PersianFormat.toPersianDigits(day.toString())} ${JalaliCalendar.monthName(month)}"
}

object JalaliCalendar {
    val TEHRAN_TZ: TimeZone = TimeZone.getTimeZone("Asia/Tehran")

    val MONTH_NAMES = arrayOf(
        "فروردین", "اردیبهشت", "خرداد",
        "تیر", "مرداد", "شهریور",
        "مهر", "آبان", "آذر",
        "دی", "بهمن", "اسفند"
    )

    /** Saturday = 0 .. Friday = 6 */
    val WEEKDAY_NAMES_FULL = arrayOf(
        "شنبه", "یکشنبه", "دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه"
    )

    val WEEKDAY_NAMES_SHORT = arrayOf(
        "ش", "ی", "د", "س", "چ", "پ", "ج"
    )

    private val LEAP_BREAKS = intArrayOf(
        -61, 9, 38, 199, 426, 686, 756, 818, 1111, 1181,
        1210, 1635, 2060, 2097, 2192, 2262, 2324, 2394, 2456, 3178
    )

    fun monthName(month: Int): String = MONTH_NAMES[(month - 1).coerceIn(0, 11)]

    /**
     * Exact Iranian Solar Hijri leap year check (Jalali algorithm by Kazimierz Borkowski).
     * Example leap years: 1399, 1403, 1408. Non-leap: 1402, 1404, 1405.
     */
    fun isLeapYear(jy: Int): Boolean {
        val gy = jy + 621
        var leapJ = -14
        var jp = LEAP_BREAKS[0]
        var jump = 0
        for (i in 1 until LEAP_BREAKS.size) {
            val jm = LEAP_BREAKS[i]
            jump = jm - jp
            if (jy < jm) break
            leapJ += (jump / 33) * 8 + ((jump % 33) / 4)
            jp = jm
        }
        var n = jy - jp
        if (jump - n < 6) {
            n = n - jump + ((jump + 4) / 33) * 33
        }
        var leap = (((n + 1) % 33) - 1) % 4
        if (leap == -1) leap = 4
        return leap == 0
    }

    fun monthLength(year: Int, month: Int): Int = when (month) {
        in 1..6 -> 31
        in 7..11 -> 30
        12 -> if (isLeapYear(year)) 30 else 29
        else -> throw IllegalArgumentException("Invalid Jalali month: $month")
    }

    /** Converts Gregorian (gy, gm 1..12, gd 1..31) to JalaliDate. */
    fun gregorianToJalali(gy: Int, gm: Int, gd: Int): JalaliDate {
        val gDaysInMonth = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        var gy2 = gy - 1600
        val gm2 = gm - 1
        val gd2 = gd - 1

        var gDayNo = 365 * gy2 + (gy2 + 3) / 4 - (gy2 + 99) / 100 + (gy2 + 399) / 400
        for (i in 0 until gm2) gDayNo += gDaysInMonth[i]
        if (gm2 > 1 && ((gy % 4 == 0 && gy % 100 != 0) || (gy % 400 == 0))) gDayNo++
        gDayNo += gd2

        var jDayNo = gDayNo - 79
        val jNp = jDayNo / 12053
        jDayNo %= 12053

        var jy = 979 + 33 * jNp + 4 * (jDayNo / 1461)
        jDayNo %= 1461

        if (jDayNo >= 366) {
            jy += (jDayNo - 1) / 365
            jDayNo = (jDayNo - 1) % 365
        }

        val jDaysInMonth = intArrayOf(31, 31, 31, 31, 31, 31, 30, 30, 30, 30, 30, 29)
        var i = 0
        while (i < 11 && jDayNo >= jDaysInMonth[i]) {
            jDayNo -= jDaysInMonth[i]
            i++
        }
        val jm = i + 1
        val jd = jDayNo + 1
        return JalaliDate(jy, jm, jd)
    }

    /** Converts JalaliDate to Gregorian Triple(year, month 1..12, day 1..31). */
    fun jalaliToGregorian(jy: Int, jm: Int, jd: Int): Triple<Int, Int, Int> {
        val jDaysInMonth = intArrayOf(31, 31, 31, 31, 31, 31, 30, 30, 30, 30, 30, 29)
        val gDaysInMonth = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)

        val jy2 = jy - 979
        val jm2 = jm - 1
        val jd2 = jd - 1

        var jDayNo = 365 * jy2 + (jy2 / 33) * 8 + (jy2 % 33 + 3) / 4
        for (i in 0 until jm2) jDayNo += jDaysInMonth[i]
        jDayNo += jd2

        var gDayNo = jDayNo + 79
        var gy = 1600 + 400 * (gDayNo / 146097)
        gDayNo %= 146097

        var leap = true
        if (gDayNo >= 36525) {
            gDayNo--
            gy += 100 * (gDayNo / 36524)
            gDayNo %= 36524
            if (gDayNo >= 365) gDayNo++ else leap = false
        }

        gy += 4 * (gDayNo / 1461)
        gDayNo %= 1461

        if (gDayNo >= 366) {
            leap = false
            gDayNo--
            gy += gDayNo / 365
            gDayNo %= 365
        }

        var i = 0
        while (i < 12) {
            val dim = gDaysInMonth[i] + if (i == 1 && leap) 1 else 0
            if (gDayNo < dim) break
            gDayNo -= dim
            i++
        }
        return Triple(gy, i + 1, gDayNo + 1)
    }

    fun fromEpochMillis(epochMillis: Long): JalaliDate {
        val cal = Calendar.getInstance(TEHRAN_TZ).apply { timeInMillis = epochMillis }
        return gregorianToJalali(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun toEpochMillis(date: JalaliDate, hour: Int = 9, minute: Int = 0, second: Int = 0): Long {
        val (gy, gm, gd) = jalaliToGregorian(date.year, date.month, date.day)
        val cal = Calendar.getInstance(TEHRAN_TZ).apply {
            clear()
            set(gy, gm - 1, gd, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun today(): JalaliDate = fromEpochMillis(System.currentTimeMillis())

    /**
     * Returns weekday index where Saturday = 0, Sunday = 1, ..., Friday = 6.
     * Matches Persian calendar grids accurately.
     */
    fun weekdayIndexSaturdayFirst(date: JalaliDate): Int {
        val (gy, gm, gd) = jalaliToGregorian(date.year, date.month, date.day)
        val cal = Calendar.getInstance(TEHRAN_TZ).apply {
            clear()
            set(gy, gm - 1, gd, 12, 0, 0)
        }
        // Calendar.SATURDAY = 7 -> 0, SUNDAY = 1 -> 1, MONDAY = 2 -> 2, ..., FRIDAY = 6 -> 6
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SATURDAY -> 0
            Calendar.SUNDAY -> 1
            Calendar.MONDAY -> 2
            Calendar.TUESDAY -> 3
            Calendar.WEDNESDAY -> 4
            Calendar.THURSDAY -> 5
            Calendar.FRIDAY -> 6
            else -> 0
        }
    }

    fun weekdayName(date: JalaliDate): String =
        WEEKDAY_NAMES_FULL[weekdayIndexSaturdayFirst(date)]

    /**
     * Builds a 6-row (or 5-row) calendar grid for a Jalali month.
     * Null entries represent empty leading/trailing cells before day 1 or after the last day.
     */
    fun buildMonthGrid(year: Int, month: Int): List<JalaliDate?> {
        val firstDay = JalaliDate(year, month, 1)
        val leadingEmpty = weekdayIndexSaturdayFirst(firstDay)
        val daysInMonth = monthLength(year, month)
        val cells = ArrayList<JalaliDate?>(leadingEmpty + daysInMonth + 7)
        repeat(leadingEmpty) { cells.add(null) }
        for (d in 1..daysInMonth) cells.add(JalaliDate(year, month, d))
        while (cells.size % 7 != 0) cells.add(null)
        return cells
    }

    /** Adds months with proper short-month and leap-year clamping (e.g. 31 Farvardin + 6 -> 30 Mehr). */
    fun addMonths(date: JalaliDate, months: Int): JalaliDate =
        addMonthsWithAnchor(date.year, date.month, date.day, months)

    /** Adds months preserving the original [anchorDay] so 31 -> 30 -> 31 never permanently drifts. */
    fun addMonthsWithAnchor(year: Int, month: Int, anchorDay: Int, months: Int): JalaliDate {
        val total = (year * 12 + (month - 1)) + months
        val newYear = Math.floorDiv(total, 12)
        val newMonth = Math.floorMod(total, 12) + 1
        val clampedDay = anchorDay.coerceIn(1, monthLength(newYear, newMonth))
        return JalaliDate(newYear, newMonth, clampedDay)
    }

    /** Adds years with leap-year clamping (e.g. 30 Esfand leap year + 1 -> 29 Esfand). */
    fun addYears(date: JalaliDate, years: Int): JalaliDate {
        val newYear = date.year + years
        val clampedDay = date.day.coerceAtMost(monthLength(newYear, date.month))
        return JalaliDate(newYear, date.month, clampedDay)
    }

    fun addDays(date: JalaliDate, days: Int): JalaliDate {
        val millis = toEpochMillis(date, 12, 0, 0) + days.toLong() * 86_400_000L
        return fromEpochMillis(millis)
    }

    fun daysBetween(from: JalaliDate, to: JalaliDate): Long {
        val a = toEpochMillis(from, 12, 0, 0)
        val b = toEpochMillis(to, 12, 0, 0)
        return (b - a) / 86_400_000L
    }

    /** Formats time HH:mm in Asia/Tehran using Persian digits. */
    fun formatTime(epochMillis: Long): String {
        val cal = Calendar.getInstance(TEHRAN_TZ).apply { timeInMillis = epochMillis }
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        return "${PersianFormat.pad2(h)}:${PersianFormat.pad2(m)}"
    }

    fun formatDateTime(epochMillis: Long): String =
        "${fromEpochMillis(epochMillis).formatLong()}، ساعت ${formatTime(epochMillis)}"

    /** Returns Persian relative wording ("امروز"، "فردا"، "دیروز") for the current Tehran date. */
    fun relativeDayLabel(targetMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val diff = daysBetween(fromEpochMillis(nowMillis), fromEpochMillis(targetMillis))
        return when (diff) {
            0L -> "امروز"
            1L -> "فردا"
            2L -> "پس‌فردا"
            -1L -> "دیروز"
            else -> fromEpochMillis(targetMillis).formatDayMonth()
        }
    }

    /** Returns start (00:00:00) and end (23:59:59.999) epoch millis for a Jalali month in Tehran time. */
    fun monthBoundsMillis(year: Int, month: Int): Pair<Long, Long> {
        val start = toEpochMillis(JalaliDate(year, month, 1), 0, 0, 0)
        val endDate = JalaliDate(year, month, monthLength(year, month))
        val end = toEpochMillis(endDate, 23, 59, 59) + 999L
        return start to end
    }

    /** Formats turning age for birthday reminders (Persian digits). */
    fun turningAge(birthYear: Int, targetYear: Int): Int? =
        if (birthYear in 1250..targetYear) targetYear - birthYear else null
}
