using System.Globalization;
using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>Default transaction categories, identical ids/names to Android DefaultCategories.</summary>
public static class Categories
{
    public const string CatInternalTransfer = "neutral_internal_transfer";
    public const string CatOpeningBalance = "neutral_opening_balance";

    /// <summary>Category kind for a transaction direction (IN->INCOME, OUT->EXPENSE, NEUTRAL->NEUTRAL).</summary>
    public static string? KindForDirection(string direction) => direction.ToUpperInvariant() switch
    {
        "IN" => "INCOME",
        "OUT" => "EXPENSE",
        "NEUTRAL" => "NEUTRAL",
        _ => null
    };

    public static List<SyncRecord> ForDirection(IEnumerable<SyncRecord> categories, string direction)
    {
        var wanted = KindForDirection(direction);
        if (wanted is null) return new List<SyncRecord>();
        return categories
            .Where(c => !c.Deleted && !J.Bool(c.Payload, "hidden"))
            .Where(c =>
            {
                var kind = J.Str(c.Payload, "kind").ToUpperInvariant();
                return kind == wanted || kind == "NEUTRAL";
            })
            .OrderBy(c => J.Int(c.Payload, "sortOrder"))
            .ToList();
    }

    /// <summary>Seed records for a fresh account (only created locally if none arrived via sync).</summary>
    public static List<SyncRecord> CreateDefaults(string accountId, long now)
    {
        var income = new[]
        {
            ("inc_salary", "حقوق"), ("inc_pension", "بازنشستگی"),
            ("inc_dividend", "سود سهام (شامل عدالت)"), ("inc_interest", "سود بانکی"),
            ("inc_refund", "بازگشت وجه"), ("inc_person", "دریافت از شخص"),
            ("inc_loan", "دریافت وام"), ("inc_other", "سایر درآمدها")
        };
        var expense = new[]
        {
            ("exp_groceries", "خرید روزمره و سوپرمارکت"), ("exp_food", "غذا و رستوران"),
            ("exp_transport", "حمل‌ونقل و سوخت"), ("exp_bills", "قبوض و خدمات"),
            ("exp_housing", "مسکن و اجاره"), ("exp_health", "درمان و دارو"),
            ("exp_clothing", "پوشاک"), ("exp_education", "آموزش"),
            ("exp_entertainment", "سرگرمی و اشتراک"), ("exp_installment", "پرداخت قسط"),
            ("exp_debt", "بازپرداخت بدهی"), ("exp_check", "پرداخت چک"),
            ("exp_fee", "کارمزد بانکی"), ("exp_tax_ins", "مالیات و بیمه"),
            ("exp_gift", "هدیه و خیریه"), ("exp_person", "انتقال به شخص"),
            ("exp_online", "خرید اینترنتی"), ("exp_other", "سایر هزینه‌ها")
        };
        var neutral = new[]
        {
            (CatInternalTransfer, "انتقال بین حساب‌های خودم"),
            (CatOpeningBalance, "مانده افتتاحیه / تعدیل تراز")
        };
        var list = new List<SyncRecord>();
        void Add((string Id, string Name)[] items, string kind)
        {
            for (var i = 0; i < items.Length; i++)
            {
                var id = $"{accountId}_{items[i].Id}";
                list.Add(new SyncRecord
                {
                    Type = RecordTypes.Category,
                    Id = id,
                    Version = 1,
                    UpdatedAt = now,
                    Payload = new JsonObject
                    {
                        ["id"] = id,
                        ["nameFa"] = items[i].Name,
                        ["kind"] = kind,
                        ["isDefault"] = true,
                        ["hidden"] = false,
                        ["sortOrder"] = i,
                        ["updatedAt"] = now,
                        ["version"] = 1L,
                        ["deleted"] = false
                    }
                });
            }
        }
        Add(income, "INCOME");
        Add(expense, "EXPENSE");
        Add(neutral, "NEUTRAL");
        return list;
    }
}

/// <summary>Tracked other-asset specs (TGJU keys), ported from Android AssetCatalog.</summary>
public sealed record AssetSpec(string Key, string TitleFa, string ShortTitleFa, string UnitFa,
    string? TgjuKey, string ColorHex, bool ShowOnHomeCard, bool DecimalAllowed, string Badge);

public static class AssetCatalog
{
    public const string CustomKey = "custom";

    public static readonly AssetSpec[] Tracked =
    {
        new("geram18", "طلای ۱۸ عیار", "طلا ۱۸", "گرم", "geram18", "#FFD4A017", true, true, "۱۸k"),
        new("price_dollar_rl", "دلار آمریکا", "دلار", "دلار", "price_dollar_rl", "#FF10B981", true, true, "$"),
        new("sekee", "سکه امامی", "امامی", "عدد", "sekee", "#FFE09F1F", true, false, "س"),
        new("nim", "نیم سکه", "نیم سکه", "عدد", "nim", "#FFD97706", true, false, "½"),
        new("rob", "ربع سکه", "ربع سکه", "عدد", "rob", "#FFB45309", true, false, "¼"),
        new("price_eur", "یورو", "یورو", "یورو", "price_eur", "#FF3B82F6", true, true, "€"),
        new("price_aed", "درهم امارات", "درهم", "درهم", "price_aed", "#FF06B6D4", false, true, "د"),
        new("sekeb", "سکه بهار آزادی", "بهار آزادی", "عدد", "sekeb", "#FFCA8A04", false, false, "ب"),
        new("gerami", "سکه گرمی", "گرمی", "عدد", "gerami", "#FF92400E", false, false, "گ"),
        new("geram24", "طلای ۲۴ عیار", "طلا ۲۴", "گرم", "geram24", "#FFC89211", false, true, "۲۴k"),
        new("silver_999", "نقره ۹۹۹", "نقره", "گرم", "silver_999", "#FF64748B", false, true, "Ag"),
    };

    public static readonly AssetSpec Custom =
        new(CustomKey, "دارایی دلخواه", "دلخواه", "واحد", null, "#FF8B5CF6", false, true, "★");

    public static readonly AssetSpec[] AllForPicker = Tracked.Concat(new[] { Custom }).ToArray();

    public static readonly string[] HomeRateKeys =
        { "geram18", "price_dollar_rl", "sekee", "price_eur", "nim", "rob" };

    public static HashSet<string> TgjuKeys => Tracked.Where(t => t.TgjuKey != null).Select(t => t.TgjuKey!).ToHashSet();

    public static AssetSpec ByKey(string key) => AllForPicker.FirstOrDefault(t => t.Key == key) ?? Custom;

    public static string DisplayTitle(string assetKey, string customName) =>
        customName.Trim().Length > 0 ? customName.Trim() : ByKey(assetKey).TitleFa;

    public static string FormatQuantityFa(double quantity, string unitFa)
    {
        var numStr = double.IsFinite(quantity)
            ? Math.Round(quantity, 4, MidpointRounding.AwayFromZero)
                .ToString("0.####", CultureInfo.InvariantCulture).Replace('.', '٫')
            : "0";
        var persian = Persian.ToPersianDigits(numStr);
        return unitFa.Length > 0 ? $"{persian} {unitFa}" : persian;
    }

    public static double? ParseQuantityInput(string raw)
    {
        var normalized = Persian.ToLatinDigits(raw).Trim()
            .Replace("٬", "").Replace(",", ".").Replace("٫", ".");
        if (normalized.Length == 0) return null;
        if (!double.TryParse(normalized, NumberStyles.Float, CultureInfo.InvariantCulture, out var value))
            return null;
        if (!double.IsFinite(value) || value <= 0 || value > 1_000_000_000) return null;
        return value;
    }
}

/// <summary>Reminder kinds / recurrence / debt labels, same ids as Android.</summary>
public static class NotebookLabels
{
    public static readonly (string Id, string LabelFa)[] ReminderKinds =
    {
        ("BIRTHDAY", "تولد"), ("APPOINTMENT", "قرار و جلسه"), ("ANNIVERSARY", "سالگرد ازدواج"),
        ("MEMORIAL", "سالگرد و یادبود"), ("BILL_RENT", "قبض و اجاره"),
        ("EXPIRY", "انقضای مدرک، بیمه یا گارانتی"), ("SUBSCRIPTION", "تمدید اشتراک"),
        ("MEDICATION", "دارو"), ("VEHICLE", "سرویس خودرو"), ("TRAVEL", "سفر"),
        ("FOLLOW_UP", "پیگیری"), ("CUSTOM", "سفارشی")
    };

    public static string ReminderKindFa(string id) =>
        ReminderKinds.FirstOrDefault(k => k.Id == id).LabelFa ?? "سفارشی";

    public static readonly (string Id, string LabelFa)[] Recurrences =
    {
        ("ONCE", "یک‌بار"), ("DAILY", "روزانه"), ("WEEKLY", "هفتگی"),
        ("MONTHLY_JALALI", "ماهانه (جلالی)"), ("YEARLY_JALALI", "سالانه (جلالی)"),
        ("CUSTOM_DAYS", "هر چند روز")
    };

    public static string RecurrenceFa(string id) =>
        Recurrences.FirstOrDefault(r => r.Id == id).LabelFa ?? id;

    public static readonly (string Id, string LabelFa)[] DebtKinds =
    {
        ("DEBT", "بدهی / طلب"), ("INSTALLMENT_PLAN", "قسط‌بندی"), ("CHECK", "چک")
    };

    public static readonly (string Id, string LabelFa)[] DebtDirections =
    {
        ("I_OWE", "بدهکارم"), ("OWED_TO_ME", "طلبکارم"),
        ("CHECK_ISSUED", "چک داده‌ام"), ("CHECK_RECEIVED", "چک گرفته‌ام")
    };

    public static string DebtDirectionFa(string id) =>
        DebtDirections.FirstOrDefault(d => d.Id == id).LabelFa ?? id;

    public static string DebtStatusFa(string status) => status switch
    {
        "OPEN" => "باز",
        "SETTLED" => "تسویه‌شده",
        "OVERDUE" => "سررسید گذشته",
        "PENDING" => "در انتظار",
        "CLEARED" => "پاس‌شده",
        "BOUNCED" => "برگشتی",
        "RETURNED" => "عودت‌شده",
        _ => status
    };

    /// <summary>Effective debt status derived at read time (Android effectiveDebtStatus).</summary>
    public static string EffectiveDebtStatus(JsonObject debt, JalaliDate? today = null)
    {
        var status = J.Str(debt, "status", "OPEN");
        if (status is "SETTLED" or "CLEARED" or "RETURNED" or "BOUNCED") return status;
        if (J.Long(debt, "paidAmountRial") >= J.Long(debt, "totalAmountRial"))
            return J.Str(debt, "itemKind") == "CHECK" ? "CLEARED" : "SETTLED";
        var due = new JalaliDate(J.Int(debt, "dueJalaliYear"), J.Int(debt, "dueJalaliMonth", 1), J.Int(debt, "dueJalaliDay", 1));
        var t = today ?? Jalali.Today();
        return Jalali.ToEpochMillis(due, 0) < Jalali.ToEpochMillis(t, 0) ? "OVERDUE" : status;
    }

    /// <summary>Next occurrence date for a recurring reminder (anchor-day preserving), else null.</summary>
    public static JalaliDate? NextOccurrenceDate(JsonObject reminder)
    {
        var current = new JalaliDate(J.Int(reminder, "targetJalaliYear"),
            J.Int(reminder, "targetJalaliMonth", 1), J.Int(reminder, "targetJalaliDay", 1));
        var anchor = J.Int(reminder, "anchorDay", current.Day);
        if (anchor is < 1 or > 31) anchor = current.Day;
        return J.Str(reminder, "recurrence") switch
        {
            "DAILY" => Jalali.AddDays(current, 1),
            "WEEKLY" => Jalali.AddDays(current, 7),
            "MONTHLY_JALALI" => Jalali.AddMonthsWithAnchor(current.Year, current.Month, anchor, 1),
            "YEARLY_JALALI" => Jalali.AddYears(current, 1),
            "CUSTOM_DAYS" when J.Int(reminder, "customIntervalDays") > 0 =>
                Jalali.AddDays(current, J.Int(reminder, "customIntervalDays")),
            _ => null
        };
    }

    /// <summary>Next reminder trigger from its Jalali target (advance notice subtracted).</summary>
    public static long ReminderTriggerAt(JsonObject reminder)
    {
        var date = new JalaliDate(
            J.Int(reminder, "targetJalaliYear"), J.Int(reminder, "targetJalaliMonth", 1),
            J.Int(reminder, "targetJalaliDay", 1));
        var baseMs = Jalali.ToEpochMillis(date, J.Int(reminder, "hourOfDay", 9), J.Int(reminder, "minuteOfHour"));
        return baseMs - J.Int(reminder, "advanceNoticeMinutes") * 60_000L;
    }
}
