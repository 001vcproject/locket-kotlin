using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Locket.Core;

/// <summary>Port of Android PersianFormat + Money (exact Rial stored, integer Toman displayed).</summary>
public static class Persian
{
    private const string PersianDigits = "۰۱۲۳۴۵۶۷۸۹";
    private const string ArabicDigits = "٠١٢٣٤٥٦٧٨٩";
    public const char Zwnj = '\u200C';

    public static string ToPersianDigits(string input)
    {
        var sb = new StringBuilder(input.Length);
        foreach (var ch in input)
        {
            if (ch is >= '0' and <= '9') sb.Append(PersianDigits[ch - '0']);
            else if (ArabicDigits.Contains(ch)) sb.Append(PersianDigits[ArabicDigits.IndexOf(ch)]);
            else sb.Append(ch);
        }
        return sb.ToString();
    }

    public static string ToLatinDigits(string input)
    {
        var sb = new StringBuilder(input.Length);
        foreach (var ch in input)
        {
            if (PersianDigits.Contains(ch)) sb.Append((char)('0' + PersianDigits.IndexOf(ch)));
            else if (ArabicDigits.Contains(ch)) sb.Append((char)('0' + ArabicDigits.IndexOf(ch)));
            else sb.Append(ch);
        }
        return sb.ToString();
    }

    /// <summary>Thousands-separated Persian digits, e.g. ۱٬۲۳۴ (minus sign U+2212 like Android).</summary>
    public static string FormatInteger(long value)
    {
        var negative = value < 0;
        var absStr = Math.Abs(value).ToString(CultureInfo.InvariantCulture);
        var sb = new StringBuilder();
        if (negative) sb.Append('−');
        for (var i = 0; i < absStr.Length; i++)
        {
            sb.Append(absStr[i]);
            var remaining = absStr.Length - 1 - i;
            if (remaining > 0 && remaining % 3 == 0) sb.Append('٬');
        }
        return ToPersianDigits(sb.ToString());
    }

    public static string Pad2(int value) => ToPersianDigits(value.ToString("00", CultureInfo.InvariantCulture));

    public static string FormatMaskedCardTail(string? tail)
    {
        var digits = new string(ToLatinDigits(tail ?? "").Where(char.IsDigit).ToArray());
        if (digits.Length == 0) return "نامشخص";
        var last4 = digits.Length >= 4 ? digits[^4..] : digits;
        return "•••• " + last4;
    }

    public static string NormalizePersian(string raw)
    {
        if (raw.Length == 0) return raw;
        var sb = new StringBuilder(raw.Length);
        foreach (var ch in raw)
        {
            switch (ch)
            {
                case '\u064A': case '\u0649': case '\u06CC': case '\u0620': sb.Append('ی'); break;
                case '\u0643': case '\u06AA': sb.Append('ک'); break;
                case '\u0629': case '\u06C0': case '\u06BE': sb.Append('ه'); break;
                case '\u0623': case '\u0625': case '\u0622': case '\u0671': sb.Append('ا'); break;
                case '\u0624': sb.Append('و'); break;
                case '\u0626': sb.Append('ی'); break;
                case '\u0640': break;
                case '\u064B': case '\u064C': case '\u064D': case '\u064E':
                case '\u064F': case '\u0650': case '\u0651': case '\u0652':
                case '\u0670': break;
                case '\u200E': case '\u200F': case '\u202A': case '\u202B':
                case '\u202C': case '\u202D': case '\u202E': case '\uFEFF': break;
                default: sb.Append(ch); break;
            }
        }
        return Regex.Replace(sb.ToString(), "[\\t ]+", " ").Trim();
    }

    public static string SearchKey(string raw) =>
        Regex.Replace(ToLatinDigits(NormalizePersian(raw)).Replace(Zwnj, ' ').ToLowerInvariant(), "\\s+", " ").Trim();
}

public static class Money
{
    public const string HiddenMask = "••••••";

    /// <summary>Exact Rial -> integer Toman by dropping the final Rial digit (truncation toward zero).</summary>
    public static long RialToToman(long rial) => rial / 10L;

    public static long TomanToRial(long toman)
    {
        try { return checked(toman * 10L); }
        catch (OverflowException) { return toman < 0 ? long.MinValue : long.MaxValue; }
    }

    public static string FormatTomanFromRial(long rial, bool hideAmounts = false, bool showUnit = true, bool showSign = false)
    {
        if (hideAmounts) return showUnit ? HiddenMask + " تومان" : HiddenMask;
        var toman = RialToToman(rial);
        var sign = showSign && toman > 0 ? "+" : "";
        var num = Persian.FormatInteger(toman);
        return showUnit ? $"{sign}{num} تومان" : $"{sign}{num}";
    }

    /// <summary>Strict Toman text input (Persian/Latin digits, separators) -> Long Toman, else null.</summary>
    public static long? ParseTomanInput(string raw)
    {
        var cleaned = Persian.ToLatinDigits(raw)
            .Replace(",", "").Replace("٬", "").Replace("_", "").Replace(" ", "").Trim();
        if (cleaned.Length == 0 || !Regex.IsMatch(cleaned, "^\\d+$")) return null;
        return long.TryParse(cleaned, NumberStyles.None, CultureInfo.InvariantCulture, out var v) ? v : null;
    }
}

/// <summary>Port of Android BankCardInfo (card/IBAN/expiry/CVV2 validation, bare Latin storage).</summary>
public static class BankCardInfo
{
    public static string Digits(string raw, int max) =>
        new(Persian.ToLatinDigits(raw).Where(c => c is >= '0' and <= '9').Take(max).ToArray());

    public static string IbanDigits(string raw) => Digits(raw, 24);

    public static string AccountNumber(string raw) =>
        new(Persian.ToLatinDigits(raw).Where(c => c is >= '0' and <= '9' || c is '.' or '-' or '/').Take(30).ToArray());

    public static string GroupCard(string number) =>
        string.Join(" ", Chunk(number, 4));

    public static string FullIban(string ibanDigits) => ibanDigits.Length == 0 ? "" : "IR" + ibanDigits;
    public static string GroupIban(string ibanDigits) => string.Join(" ", Chunk(FullIban(ibanDigits), 4));

    public static string FormatExpiry(string value) =>
        value.Length == 4 ? $"{value[..2]}/{value[2..]}" : value;

    private static IEnumerable<string> Chunk(string s, int size)
    {
        for (var i = 0; i < s.Length; i += size) yield return s.Substring(i, Math.Min(size, s.Length - i));
    }

    public static string? CardError(string v)
    {
        if (v.Length == 0) return null;
        if (v.Length != 16) return "شماره کارت ۱۶ رقم است";
        if (!IsValidLuhn(v)) return "شماره کارت درست نیست؛ رقم‌ها را دوباره بررسی کنید";
        return null;
    }

    private static bool IsValidLuhn(string v)
    {
        var sum = 0;
        var reversed = v.Reverse().ToArray();
        for (var i = 0; i < reversed.Length; i++)
        {
            var d = reversed[i] - '0';
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
        }
        return sum % 10 == 0;
    }

    public static string? IbanError(string v)
    {
        if (v.Length == 0) return null;
        if (v.Length != 24) return "شبا بعد از IR باید ۲۴ رقم باشد";
        if (!IsValidIban(v)) return "شماره شبا درست نیست؛ رقم‌ها را دوباره بررسی کنید";
        return null;
    }

    private static bool IsValidIban(string v)
    {
        var rearranged = v[2..] + "1827" + v[..2];
        var rem = 0;
        foreach (var c in rearranged) rem = (rem * 10 + (c - '0')) % 97;
        return rem == 1;
    }

    public static string? ExpiryError(string v) =>
        v.Length == 0 || (v.Length == 4 && v.All(c => c is >= '0' and <= '9') &&
                          int.Parse(v[2..], CultureInfo.InvariantCulture) is >= 1 and <= 12)
            ? null
            : "تاریخ را به شکل سال و ماه بنویسید؛ مثلاً 0807";

    public static string? CvvError(string v) =>
        v.Length == 0 || v.Length is 3 or 4 ? null : "CVV2 سه یا چهار رقم است";
}
