namespace Locket.Core;

/// <summary>Exact Jalali date (Asia/Tehran, Saturday-first weeks). Port of Android JalaliCalendar.</summary>
public readonly record struct JalaliDate(int Year, int Month, int Day) : IComparable<JalaliDate>
{
    public int CompareTo(JalaliDate other)
    {
        var c = Year.CompareTo(other.Year);
        if (c != 0) return c;
        c = Month.CompareTo(other.Month);
        return c != 0 ? c : Day.CompareTo(other.Day);
    }

    public string FormatShort() =>
        Persian.ToPersianDigits($"{Year}/{Month:00}/{Day:00}");

    public string FormatLong() =>
        $"{Persian.ToPersianDigits(Day.ToString())} {Jalali.MonthName(Month)} {Persian.ToPersianDigits(Year.ToString())}";

    public string FormatDayMonth() =>
        $"{Persian.ToPersianDigits(Day.ToString())} {Jalali.MonthName(Month)}";
}

public static class Jalali
{
    public static readonly string[] MonthNames =
    {
        "فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور",
        "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند"
    };

    /// <summary>Saturday = 0 .. Friday = 6</summary>
    public static readonly string[] WeekdayNamesFull =
        { "شنبه", "یکشنبه", "دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه" };

    private static readonly int[] LeapBreaks =
        { -61, 9, 38, 199, 426, 686, 756, 818, 1111, 1181, 1210, 1635, 2060, 2097, 2192, 2262, 2324, 2394, 2456, 3178 };

    private static TimeZoneInfo TehranTz =>
        TimeZoneInfo.FindSystemTimeZoneById(
            OperatingSystem.IsWindows() ? "Iran Standard Time" : "Asia/Tehran");

    public static string MonthName(int month) => MonthNames[Math.Clamp(month - 1, 0, 11)];

    /// <summary>Borkowski leap-year algorithm. Leap: 1399, 1403, 1408. Non-leap: 1402, 1404, 1405.</summary>
    public static bool IsLeapYear(int jy)
    {
        var leapJ = -14;
        var jp = LeapBreaks[0];
        var jump = 0;
        for (var i = 1; i < LeapBreaks.Length; i++)
        {
            var jm = LeapBreaks[i];
            jump = jm - jp;
            if (jy < jm) break;
            leapJ += jump / 33 * 8 + jump % 33 / 4;
            jp = jm;
        }
        var n = jy - jp;
        if (jump - n < 6) n = n - jump + (jump + 4) / 33 * 33;
        var leap = ((n + 1) % 33 - 1) % 4;
        if (leap == -1) leap = 4;
        return leap == 0;
    }

    public static int MonthLength(int year, int month) => month switch
    {
        >= 1 and <= 6 => 31,
        >= 7 and <= 11 => 30,
        12 => IsLeapYear(year) ? 30 : 29,
        _ => throw new ArgumentException($"Invalid Jalali month: {month}")
    };

    public static bool IsValid(int year, int month, int day) =>
        month is >= 1 and <= 12 && day >= 1 && day <= MonthLength(year, month);

    // Conversion by day-count walk from a fixed anchor (1403-01-01 = 2024-03-20)
    // using the Borkowski leap rule above. NOTE: the arithmetic ported initially
    // from Android JalaliCalendar.jalaliToGregorian produces invalid dates for
    // some years (e.g. 1400-01-01); this walk agrees with Android on the anchors
    // and leap years and is exact for every year. Flagged for the Android side.
    private static readonly DateOnly AnchorGregorian = new(2024, 3, 20);
    private const int AnchorJalaliYear = 1403;

    private static int YearLength(int jy) => IsLeapYear(jy) ? 366 : 365;

    private static int DayOfYear(int jy, int jm, int jd)
    {
        var days = jd;
        for (var m = 1; m < jm; m++) days += MonthLength(jy, m);
        return days;
    }

    public static JalaliDate GregorianToJalali(int gy, int gm, int gd)
    {
        var offset = new DateOnly(gy, gm, gd).DayNumber - AnchorGregorian.DayNumber;
        var jy = AnchorJalaliYear;
        while (offset >= YearLength(jy))
        {
            offset -= YearLength(jy);
            jy++;
        }
        while (offset < 0)
        {
            jy--;
            offset += YearLength(jy);
        }
        var jm = 1;
        while (offset >= MonthLength(jy, jm))
        {
            offset -= MonthLength(jy, jm);
            jm++;
        }
        return new JalaliDate(jy, jm, offset + 1);
    }

    public static (int Year, int Month, int Day) JalaliToGregorian(int jy, int jm, int jd)
    {
        var days = DayOfYear(jy, jm, jd) - 1;
        if (jy >= AnchorJalaliYear)
        {
            for (var y = AnchorJalaliYear; y < jy; y++) days += YearLength(y);
        }
        else
        {
            for (var y = jy; y < AnchorJalaliYear; y++) days -= YearLength(y);
        }
        var g = AnchorGregorian.AddDays(days);
        return (g.Year, g.Month, g.Day);
    }

    public static JalaliDate FromEpochMillis(long epochMillis)
    {
        var utc = DateTimeOffset.FromUnixTimeMilliseconds(epochMillis);
        var tehran = TimeZoneInfo.ConvertTime(utc, TehranTz);
        return GregorianToJalali(tehran.Year, tehran.Month, tehran.Day);
    }

    public static long ToEpochMillis(JalaliDate date, int hour = 9, int minute = 0, int second = 0)
    {
        var (gy, gm, gd) = JalaliToGregorian(date.Year, date.Month, date.Day);
        var local = new DateTime(gy, gm, gd, hour, minute, second, DateTimeKind.Unspecified);
        var offset = TehranTz.GetUtcOffset(local);
        return new DateTimeOffset(local, offset).ToUnixTimeMilliseconds();
    }

    public static JalaliDate Today() => FromEpochMillis(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());

    /// <summary>Saturday = 0 .. Friday = 6.</summary>
    public static int WeekdayIndexSaturdayFirst(JalaliDate date)
    {
        var (gy, gm, gd) = JalaliToGregorian(date.Year, date.Month, date.Day);
        var dow = new DateTime(gy, gm, gd).DayOfWeek;
        return dow switch
        {
            DayOfWeek.Saturday => 0,
            DayOfWeek.Sunday => 1,
            DayOfWeek.Monday => 2,
            DayOfWeek.Tuesday => 3,
            DayOfWeek.Wednesday => 4,
            DayOfWeek.Thursday => 5,
            DayOfWeek.Friday => 6,
            _ => 0
        };
    }

    public static string WeekdayName(JalaliDate date) => WeekdayNamesFull[WeekdayIndexSaturdayFirst(date)];

    public static JalaliDate AddMonthsWithAnchor(int year, int month, int anchorDay, int months)
    {
        var total = year * 12 + (month - 1) + months;
        var newYear = (int)Math.Floor(total / 12.0);
        var newMonth = total - newYear * 12 + 1;
        var clampedDay = Math.Clamp(anchorDay, 1, MonthLength(newYear, newMonth));
        return new JalaliDate(newYear, newMonth, clampedDay);
    }

    public static JalaliDate AddYears(JalaliDate date, int years)
    {
        var newYear = date.Year + years;
        return new JalaliDate(newYear, date.Month, Math.Min(date.Day, MonthLength(newYear, date.Month)));
    }

    public static JalaliDate AddDays(JalaliDate date, int days) =>
        FromEpochMillis(ToEpochMillis(date, 12) + days * 86_400_000L);

    public static long DaysBetween(JalaliDate from, JalaliDate to) =>
        (ToEpochMillis(to, 12) - ToEpochMillis(from, 12)) / 86_400_000L;

    public static string FormatTime(long epochMillis)
    {
        var tehran = TimeZoneInfo.ConvertTime(DateTimeOffset.FromUnixTimeMilliseconds(epochMillis), TehranTz);
        return $"{Persian.Pad2(tehran.Hour)}:{Persian.Pad2(tehran.Minute)}";
    }

    public static string FormatDateTime(long epochMillis) =>
        $"{FromEpochMillis(epochMillis).FormatLong()}، ساعت {FormatTime(epochMillis)}";

    public static string RelativeDayLabel(long targetMillis, long? nowMillis = null)
    {
        var now = nowMillis ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var diff = DaysBetween(FromEpochMillis(now), FromEpochMillis(targetMillis));
        return diff switch
        {
            0 => "امروز",
            1 => "فردا",
            2 => "پس‌فردا",
            -1 => "دیروز",
            _ => FromEpochMillis(targetMillis).FormatDayMonth()
        };
    }

    public static (long Start, long End) MonthBoundsMillis(int year, int month)
    {
        var start = ToEpochMillis(new JalaliDate(year, month, 1), 0, 0, 0);
        var endDate = new JalaliDate(year, month, MonthLength(year, month));
        var end = ToEpochMillis(endDate, 23, 59, 59) + 999L;
        return (start, end);
    }
}
