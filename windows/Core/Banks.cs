namespace Locket.Core;

/// <summary>Iranian bank brand identity (id/name/short name/color) ported from Android IranianBanks.
/// Sender/BIN matching is SMS-only and intentionally not ported (no SMS on Windows).</summary>
public sealed record BankInfo(string Id, string NameFa, string ShortNameFa, string ColorHex);

public static class Banks
{
    public static readonly BankInfo[] All =
    {
        new("mellat", "بانک ملت", "ملت", "#FFDC2626"),
        new("dima", "بانک دیجیتال دیما (ملت)", "دیما", "#FFE11D48"),
        new("blu", "بلوبانک (سامان)", "بلو", "#FF0EA5E9"),
        new("melli", "بانک ملی ایران", "ملی", "#FF1D4ED8"),
        new("sepah", "بانک سپه", "سپه", "#FF0369A1"),
        new("saderat", "بانک صادرات ایران", "صادرات", "#FF1E40AF"),
        new("tejarat", "بانک تجارت", "تجارت", "#FF2563EB"),
        new("keshavarzi", "بانک کشاورزی", "کشاورزی", "#FF15803D"),
        new("maskan", "بانک مسکن", "مسکن", "#FFEA580C"),
        new("refah", "بانک رفاه کارگران", "رفاه", "#FF0284C7"),
        new("pasargad", "بانک پاسارگاد", "پاسارگاد", "#FFF59E0B"),
        new("saman", "بانک سامان", "سامان", "#FF0891B2"),
        new("parsian", "بانک پارسیان", "پارسیان", "#FF9F1239"),
        new("eghtesad_novin", "بانک اقتصاد نوین", "اقتصاد نوین", "#FF6D28D9"),
        new("shahr", "بانک شهر", "شهر", "#FFBE123C"),
        new("sina", "بانک سینا", "سینا", "#FF0D9488"),
        new("karafarin", "بانک کارآفرین", "کارآفرین", "#FF0F766E"),
        new("sarmayeh", "بانک سرمایه", "سرمایه", "#FF4F46E5"),
        new("dey", "بانک دی", "دی", "#FF0284C7"),
        new("gardeshgari", "بانک گردشگری", "گردشگری", "#FFD97706"),
        new("iran_zamin", "بانک ایران زمین", "ایران زمین", "#FF7C3AED"),
        new("middle_east", "بانک خاورمیانه", "خاورمیانه", "#FF334155"),
        new("ayandeh", "بانک آینده", "آینده", "#FF78350F"),
        new("resalat", "بانک قرض‌الحسنه رسالت", "رسالت", "#FF059669"),
        new("mehr_iran", "بانک قرض‌الحسنه مهر ایران", "مهر ایران", "#FF16A34A"),
        new("post_bank", "پست بانک ایران", "پست بانک", "#FF15803D"),
        new("sanat_madan", "بانک صنعت و معدن", "صنعت و معدن", "#FF475569"),
        new("tosee_saderat", "بانک توسعه صادرات", "توسعه صادرات", "#FF1E3A8A"),
        new("tosee_taavon", "بانک توسعه تعاون", "توسعه تعاون", "#FF047857"),
        new("melal", "مؤسسه اعتباری ملل", "ملل", "#FF1D4ED8"),
        new("noor", "مؤسسه اعتباری نور", "نور", "#FF0369A1"),
        new("iran_venezuela", "بانک مشترک ایران و ونزوئلا", "ایران‌ونزوئلا", "#FF64748B"),
    };

    public static readonly BankInfo Unknown = new("unknown", "بانک نامشخص", "نامشخص", "#FF64748B");

    public static BankInfo ById(string? id) => All.FirstOrDefault(b => b.Id == id) ?? Unknown;
}
