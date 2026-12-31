using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>
/// Clearly-fake demo data for headless screenshots and the self-test.
/// No real credentials, accounts, or personal data — names/numbers are invented.
/// </summary>
public static class FakeData
{
    public const string AccountId = "00000000-0000-4000-8000-000000000001";

    private static SyncRecord Rec(string type, string id, JsonObject payload, long updatedAt)
    {
        payload["id"] = id;
        payload["version"] = 1L;
        payload["updatedAt"] = updatedAt;
        payload["deleted"] = false;
        return new SyncRecord
        {
            Type = type, Id = id, Version = 1, UpdatedAt = updatedAt, Payload = payload
        };
    }

    public static LocalStore BuildStore()
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var day = 86_400_000L;
        var store = new LocalStore
        {
            AccountId = AccountId,
            Email = "demo@example.com",
            DisplayName = "کاربر نمونه",
            DeviceId = "00000000-0000-4000-8000-000000000002",
            LastSyncAt = now - 5 * 60_000,
            LastPulledSeq = 42
        };
        void Add(SyncRecord r) => store.Records[r.Key] = r;

        foreach (var c in Categories.CreateDefaults(AccountId, now - 30 * day)) Add(c);

        Add(Rec(RecordTypes.BankAccount, "acc-mellat", new JsonObject
        {
            ["bankId"] = "mellat", ["displayName"] = "حساب اصلی ملت", ["maskedTail"] = "1234",
            ["cardNumber"] = "6104331234561232", ["accountNumber"] = "1234567890",
            ["iban"] = "123456789012345678901234", ["expiry"] = "0807", ["cvv2"] = "123",
            ["latestBalanceRial"] = 845_230_000L, ["latestBalanceAt"] = now - day,
            ["includeInTotal"] = true, ["hidden"] = false, ["createdAt"] = now - 90 * day
        }, now - day));
        Add(Rec(RecordTypes.BankAccount, "acc-blu", new JsonObject
        {
            ["bankId"] = "blu", ["displayName"] = "بلوبانک", ["maskedTail"] = "9876",
            ["cardNumber"] = "", ["accountNumber"] = "", ["iban"] = "", ["expiry"] = "", ["cvv2"] = "",
            ["latestBalanceRial"] = 126_500_000L, ["latestBalanceAt"] = now - 2 * day,
            ["includeInTotal"] = true, ["hidden"] = false, ["createdAt"] = now - 60 * day
        }, now - 2 * day));
        Add(Rec(RecordTypes.BankAccount, "acc-melli", new JsonObject
        {
            ["bankId"] = "melli", ["displayName"] = "پس‌انداز ملی", ["maskedTail"] = "5555",
            ["cardNumber"] = "", ["accountNumber"] = "", ["iban"] = "", ["expiry"] = "", ["cvv2"] = "",
            ["latestBalanceRial"] = 2_400_000_000L, ["latestBalanceAt"] = now - 3 * day,
            ["includeInTotal"] = true, ["hidden"] = false, ["createdAt"] = now - 120 * day
        }, now - 3 * day));
        // Duplicate Mellat card (same bank + same tail 1234) — must merge into acc-mellat!
        Add(Rec(RecordTypes.BankAccount, "acc-mellat-dup", new JsonObject
        {
            ["bankId"] = "mellat", ["displayName"] = "ملت تکراری", ["maskedTail"] = "1234",
            ["cardNumber"] = "", ["accountNumber"] = "", ["iban"] = "", ["expiry"] = "", ["cvv2"] = "",
            ["latestBalanceRial"] = 850_000_000L, ["latestBalanceAt"] = now - 12 * 3_600_000L,
            ["includeInTotal"] = true, ["hidden"] = false, ["createdAt"] = now - 10 * day
        }, now - 12 * 3_600_000L));
        // Zero approved transactions — must NOT be shown or counted in total!
        Add(Rec(RecordTypes.BankAccount, "acc-empty-no-tx", new JsonObject
        {
            ["bankId"] = "saman", ["displayName"] = "حساب بدون تراکنش", ["maskedTail"] = "7777",
            ["cardNumber"] = "", ["accountNumber"] = "", ["iban"] = "", ["expiry"] = "", ["cvv2"] = "",
            ["latestBalanceRial"] = 999_000_000L, ["latestBalanceAt"] = now - day,
            ["includeInTotal"] = true, ["hidden"] = false, ["createdAt"] = now - 5 * day
        }, now - day));
        // Hidden account with approved tx — must show ONLY in collapsible Hidden section.
        Add(Rec(RecordTypes.BankAccount, "acc-hidden-sepah", new JsonObject
        {
            ["bankId"] = "sepah", ["displayName"] = "سپرده پنهان سپه", ["maskedTail"] = "4444",
            ["cardNumber"] = "", ["accountNumber"] = "", ["iban"] = "", ["expiry"] = "", ["cvv2"] = "",
            ["latestBalanceRial"] = 320_000_000L, ["latestBalanceAt"] = now - 4 * day,
            ["includeInTotal"] = false, ["hidden"] = true, ["createdAt"] = now - 80 * day
        }, now - 4 * day));

        var txData = new[]
        {
            ("tx1", "acc-mellat", "mellat", "OUT", 4_850_000L, "خرید از فروشگاه نمونه", "exp_groceries", 1),
            ("tx2", "acc-mellat", "mellat", "IN", 450_000_000L, "واریز حقوق نمونه", "inc_salary", 2),
            ("tx3", "acc-blu", "blu", "OUT", 1_200_000L, "شارژ اینترنت", "exp_bills", 2),
            ("tx4", "acc-mellat", "mellat", "OUT", 25_000_000L, "اجاره نمونه", "exp_housing", 4),
            ("tx5", "acc-melli", "melli", "IN", 8_500_000L, "سود بانکی", "inc_interest", 5),
            ("tx6", "acc-blu", "blu", "OUT", 3_400_000L, "کافه نمونه", "exp_food", 6),
            ("tx7", "acc-hidden-sepah", "sepah", "IN", 12_000_000L, "سود سپرده پنهان", "inc_interest", 7),
        };
        foreach (var (id, acc, bank, dir, amount, merchant, cat, daysAgo) in txData)
        {
            Add(Rec(RecordTypes.BankTransaction, id, new JsonObject
            {
                ["bankAccountId"] = acc, ["bankId"] = bank, ["fingerprint"] = "fp-" + id,
                ["direction"] = dir, ["amountRial"] = amount, ["feeRial"] = 0L,
                ["occurredAt"] = now - daysAgo * day, ["arrivalAt"] = now - daysAgo * day,
                ["txType"] = dir == "IN" ? "SALARY" : "POS", ["channel"] = "POS",
                ["merchantOrCounterparty"] = merchant,
                ["categoryId"] = $"{AccountId}_{cat}", ["reason"] = "",
                ["isInternalTransfer"] = false, ["internalTransferExcluded"] = false,
                ["isAdjustment"] = false, ["pendingApproval"] = false,
                ["senderAddress"] = "", ["createdAt"] = now - daysAgo * day
            }, now - daysAgo * day));
        }

        Add(Rec(RecordTypes.OtherAsset, "asset-gold", new JsonObject
        {
            ["assetKey"] = "geram18", ["customName"] = "", ["unitFa"] = "گرم",
            ["quantity"] = 12.5, ["note"] = "", ["createdAt"] = now - 40 * day
        }, now - 40 * day));
        Add(Rec(RecordTypes.OtherAsset, "asset-usd", new JsonObject
        {
            ["assetKey"] = "price_dollar_rl", ["customName"] = "", ["unitFa"] = "دلار",
            ["quantity"] = 800.0, ["note"] = "", ["createdAt"] = now - 20 * day
        }, now - 20 * day));
        Add(Rec(RecordTypes.OtherAsset, "asset-coin", new JsonObject
        {
            ["assetKey"] = "sekee", ["customName"] = "", ["unitFa"] = "عدد",
            ["quantity"] = 3.0, ["note"] = "", ["createdAt"] = now - 15 * day
        }, now - 15 * day));

        var today = Jalali.Today();
        Add(Rec(RecordTypes.Note, "note1", new JsonObject
        {
            ["title"] = "برنامه هفته", ["noteType"] = "NOTE",
            ["bodyEncrypted"] = "", ["bodyIv"] = "", ["pinned"] = true,
            ["archived"] = false, ["trashed"] = false, ["createdAt"] = now - 2 * day,
            ["_fakeBody"] = "شنبه: جلسه نمونه\nیکشنبه: خرید\nدوشنبه: ورزش"
        }, now - 2 * day));
        Add(Rec(RecordTypes.Note, "note2", new JsonObject
        {
            ["title"] = "چک‌لیست سفر نمونه", ["noteType"] = "CHECKLIST",
            ["bodyEncrypted"] = "", ["bodyIv"] = "", ["pinned"] = false,
            ["archived"] = false, ["trashed"] = false, ["createdAt"] = now - 5 * day,
            ["_fakeBody"] = "[{\"id\":\"c1\",\"text\":\"گذرنامه\",\"checked\":true},{\"id\":\"c2\",\"text\":\"بلیت\",\"checked\":false}]"
        }, now - 5 * day));

        var remDate = Jalali.AddDays(today, 3);
        Add(Rec(RecordTypes.Reminder, "rem1", new JsonObject
        {
            ["title"] = "تمدید بیمه نمونه", ["reminderType"] = "EXPIRY", ["notes"] = "",
            ["targetJalaliYear"] = remDate.Year, ["targetJalaliMonth"] = remDate.Month,
            ["targetJalaliDay"] = remDate.Day, ["anchorDay"] = remDate.Day,
            ["hourOfDay"] = 9, ["minuteOfHour"] = 0, ["recurrence"] = "YEARLY_JALALI",
            ["customIntervalDays"] = 0, ["advanceNoticeMinutes"] = 1440,
            ["nextTriggerAt"] = Jalali.ToEpochMillis(remDate, 9) - 1440 * 60_000L,
            ["completed"] = false, ["createdAt"] = now - 10 * day
        }, now - 10 * day));
        var rem2 = Jalali.AddDays(today, 1);
        Add(Rec(RecordTypes.Reminder, "rem2", new JsonObject
        {
            ["title"] = "قرار دندان‌پزشکی نمونه", ["reminderType"] = "APPOINTMENT", ["notes"] = "",
            ["targetJalaliYear"] = rem2.Year, ["targetJalaliMonth"] = rem2.Month,
            ["targetJalaliDay"] = rem2.Day, ["anchorDay"] = rem2.Day,
            ["hourOfDay"] = 16, ["minuteOfHour"] = 30, ["recurrence"] = "ONCE",
            ["customIntervalDays"] = 0, ["advanceNoticeMinutes"] = 60,
            ["nextTriggerAt"] = Jalali.ToEpochMillis(rem2, 16, 30) - 60 * 60_000L,
            ["completed"] = false, ["createdAt"] = now - 3 * day
        }, now - 3 * day));

        var due = Jalali.AddDays(today, 12);
        Add(Rec(RecordTypes.Debt, "debt1", new JsonObject
        {
            ["itemKind"] = "DEBT", ["direction"] = "OWED_TO_ME", ["personName"] = "دوست نمونه",
            ["title"] = "قرض نمونه", ["totalAmountRial"] = 100_000_000L, ["paidAmountRial"] = 40_000_000L,
            ["dueJalaliYear"] = due.Year, ["dueJalaliMonth"] = due.Month, ["dueJalaliDay"] = due.Day,
            ["note"] = "", ["status"] = "OPEN", ["installmentScheduleJson"] = "[]",
            ["createdAt"] = now - 20 * day
        }, now - 20 * day));
        var due2 = Jalali.AddDays(today, -2);
        Add(Rec(RecordTypes.Debt, "debt2", new JsonObject
        {
            ["itemKind"] = "CHECK", ["direction"] = "CHECK_ISSUED", ["personName"] = "فروشگاه نمونه",
            ["title"] = "چک خرید نمونه", ["totalAmountRial"] = 250_000_000L, ["paidAmountRial"] = 0L,
            ["dueJalaliYear"] = due2.Year, ["dueJalaliMonth"] = due2.Month, ["dueJalaliDay"] = due2.Day,
            ["bankId"] = "mellat", ["checkNumberTail"] = "4321",
            ["note"] = "", ["status"] = "PENDING", ["installmentScheduleJson"] = "[]",
            ["createdAt"] = now - 30 * day
        }, now - 30 * day));

        var emailId = VaultHierarchy.DeterministicEmailId(AccountId, "demo@example.com");
        Add(Rec(RecordTypes.VaultItem, emailId, new JsonObject
        {
            ["itemKind"] = "EMAIL", ["title"] = "ایمیل اصلی نمونه",
            ["usernameOrLabel"] = "demo@example.com", ["websiteOrApp"] = "example.com",
            ["secretEncrypted"] = "", ["secretIv"] = "", ["totpMetaEncrypted"] = "", ["totpMetaIv"] = "",
            ["notesEncrypted"] = "", ["notesIv"] = "", ["favorite"] = true,
            ["trashed"] = false, ["parentId"] = "", ["createdAt"] = now - 50 * day,
            ["_fakeSecret"] = "demo-password-123", ["_fakeNotes"] = ""
        }, now - 50 * day));
        Add(Rec(RecordTypes.VaultItem, "vault-site1", new JsonObject
        {
            ["itemKind"] = "LOGIN", ["title"] = "سایت نمونه",
            ["usernameOrLabel"] = "demo-user", ["websiteOrApp"] = "example.com",
            ["secretEncrypted"] = "", ["secretIv"] = "", ["totpMetaEncrypted"] = "", ["totpMetaIv"] = "",
            ["notesEncrypted"] = "", ["notesIv"] = "", ["favorite"] = false,
            ["trashed"] = false, ["parentId"] = emailId, ["createdAt"] = now - 45 * day,
            ["_fakeSecret"] = "site-demo-pass", ["_fakeNotes"] = "یادداشت نمونه"
        }, now - 45 * day));
        Add(Rec(RecordTypes.VaultItem, "vault-totp1", new JsonObject
        {
            ["itemKind"] = "TOTP", ["title"] = "احراز هویت سایت نمونه",
            ["usernameOrLabel"] = "demo-user", ["websiteOrApp"] = "example.com",
            ["secretEncrypted"] = "", ["secretIv"] = "", ["totpMetaEncrypted"] = "", ["totpMetaIv"] = "",
            ["notesEncrypted"] = "", ["notesIv"] = "", ["favorite"] = false,
            ["trashed"] = false, ["parentId"] = "vault-site1", ["createdAt"] = now - 45 * day,
            ["_fakeSecret"] = "JBSWY3DPEHPK3PXP", ["_fakeNotes"] = "",
            ["_fakeTotpMeta"] = "{\"algorithm\":\"SHA1\",\"digits\":6,\"period\":30,\"issuer\":\"example.com\"}"
        }, now - 45 * day));
        Add(Rec(RecordTypes.VaultItem, "vault-token1", new JsonObject
        {
            ["itemKind"] = "TOKEN", ["title"] = "کلید API نمونه",
            ["usernameOrLabel"] = "api-key", ["websiteOrApp"] = "",
            ["secretEncrypted"] = "", ["secretIv"] = "", ["totpMetaEncrypted"] = "", ["totpMetaIv"] = "",
            ["notesEncrypted"] = "", ["notesIv"] = "", ["favorite"] = false,
            ["trashed"] = false, ["parentId"] = VaultHierarchy.UnassignedParentId,
            ["createdAt"] = now - 10 * day,
            ["_fakeSecret"] = "demo-token-abcdef", ["_fakeNotes"] = ""
        }, now - 10 * day));

        // Clearly-fake cached rates (screenshot only; real app fetches TGJU).
        store.Rates["geram18"] = new MarketRate("geram18", 45_000_000, 1.25, "UP", "", now - 3600_000);
        store.Rates["price_dollar_rl"] = new MarketRate("price_dollar_rl", 820_000, -0.42, "DOWN", "", now - 3600_000);
        store.Rates["sekee"] = new MarketRate("sekee", 520_000_000, 0.85, "UP", "", now - 3600_000);
        store.Rates["price_eur"] = new MarketRate("price_eur", 890_000, 0.31, "UP", "", now - 3600_000);
        store.Rates["nim"] = new MarketRate("nim", 285_000_000, 0.64, "UP", "", now - 3600_000);
        store.Rates["rob"] = new MarketRate("rob", 165_000_000, -0.18, "DOWN", "", now - 3600_000);
        return store;
    }

    /// <summary>Encrypts the _fake* plaintext placeholders under the session DEK and removes them.</summary>
    public static void ReEncryptSecrets(LocalStore store, byte[] dek)
    {
        foreach (var record in store.Records.Values)
        {
            if (record.Type == RecordTypes.Note && record.Payload["_fakeBody"] is not null)
            {
                var enc = Crypto.EncryptString(J.Str(record.Payload, "_fakeBody"), dek);
                record.Payload["bodyEncrypted"] = enc.CiphertextBase64;
                record.Payload["bodyIv"] = enc.IvBase64;
                record.Payload.Remove("_fakeBody");
            }
            if (record.Type == RecordTypes.VaultItem && record.Payload["_fakeSecret"] is not null)
            {
                var secret = Crypto.EncryptString(J.Str(record.Payload, "_fakeSecret"), dek);
                record.Payload["secretEncrypted"] = secret.CiphertextBase64;
                record.Payload["secretIv"] = secret.IvBase64;
                var notes = Crypto.EncryptString(J.Str(record.Payload, "_fakeNotes"), dek);
                record.Payload["notesEncrypted"] = notes.CiphertextBase64;
                record.Payload["notesIv"] = notes.IvBase64;
                if (record.Payload["_fakeTotpMeta"] is not null)
                {
                    var meta = Crypto.EncryptString(J.Str(record.Payload, "_fakeTotpMeta"), dek);
                    record.Payload["totpMetaEncrypted"] = meta.CiphertextBase64;
                    record.Payload["totpMetaIv"] = meta.IvBase64;
                    record.Payload.Remove("_fakeTotpMeta");
                }
                record.Payload.Remove("_fakeSecret");
                record.Payload.Remove("_fakeNotes");
            }
        }
    }

    public static List<DeviceSession> BuildDevices()
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var day = 86_400_000L;
        return new List<DeviceSession>
        {
            new("00000000-0000-4000-8000-000000000002", AccountId, "رایانه نمونه ویندوز", "windows",
                now - 2 * day, now - 5 * 60_000, null, IsCurrent: true),
            new("00000000-0000-4000-8000-000000000003", AccountId, "گوشی اصلی اندروید", "android",
                now - 60 * day, now - 30 * 60_000, null, IsCurrent: false),
            new("00000000-0000-4000-8000-000000000004", AccountId, "رایانه نمونه ویندوز", "windows",
                now - 20 * day, now - 8 * day, null, IsCurrent: false),
            new("00000000-0000-4000-8000-000000000005", AccountId, "تبلت قدیمی", "android",
                now - 120 * day, now - 45 * day, null, IsCurrent: false),
            new("00000000-0000-4000-8000-000000000006", AccountId, "گوشی لغوشده", "android",
                now - 90 * day, now - 70 * day, now - 65 * day, IsCurrent: false)
        };
    }
}
