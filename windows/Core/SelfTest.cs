using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>
/// Console self-test (`Locket.exe --selftest`): crypto vectors cross-checked against
/// an independent PBKDF2/AAD computation, sync merge rules, Jalali anchors, Toman
/// truncation, card/IBAN validation, TGJU parsing, encrypted store + PIN bundle
/// round-trips in a temp dir, unknown-field preservation, vault hierarchy, TOTP.
/// Exit code 0 = all passed. No network, no real credentials/data.
/// </summary>
public static class SelfTest
{
    private static int _passed;
    private static int _failed;

    private static void Check(string name, bool condition)
    {
        if (condition)
        {
            _passed++;
            Console.WriteLine($"  PASS {name}");
        }
        else
        {
            _failed++;
            Console.WriteLine($"  FAIL {name}");
        }
    }

    private static string Hex(byte[] bytes) => Convert.ToHexString(bytes).ToLowerInvariant();

    public static int Run()
    {
        Console.WriteLine("Locket Windows self-test");
        CryptoVectors();
        SyncCryptoChecks();
        MergeChecks();
        JalaliChecks();
        MoneyChecks();
        CardChecks();
        TgjuChecks();
        StoreAndPinChecks();
        VaultChecks();
        AccountDisplayChecks();
        DeviceCleanupChecks();
        Console.WriteLine($"Self-test: {_passed} passed, {_failed} failed.");
        return _failed == 0 ? 0 : 1;
    }

    private static void CryptoVectors()
    {
        Console.WriteLine("[crypto]");
        // RFC-style PBKDF2-HMAC-SHA256 vector (password/salt/1).
        Check("pbkdf2 ascii vector",
            Hex(Rfc2898DeriveBytes.Pbkdf2(Encoding.UTF8.GetBytes("password"),
                Encoding.UTF8.GetBytes("salt"), 1, HashAlgorithmName.SHA256, 32)) ==
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b");
        // Persian password, UTF-8 bytes, salt 0..15, 120k — independently computed.
        var salt = Enumerable.Range(0, 16).Select(i => (byte)i).ToArray();
        Check("pbkdf2 persian utf8 120k",
            Hex(Crypto.DeriveKey("رمزعبور123", salt, 120_000)) ==
            "e885d56eb3f1c3d6adaf4d543b78aca29b38456e5d5b46860bc9c9af34ee93ad");
        Check("auth secret derivation",
            Crypto.DeriveAuthSecret("رمزعبور123", "User@Example.com") ==
            "MA8MWiq99rECm1T65yheogUCoJ9kF2axty77HrZoNYs=");
        Check("dek wrap secret domain",
            Crypto.DeriveDekWrappingSecret("abc") == "locket-dek-wrap-v1|abc");
        Check("kdf bounds",
            Crypto.IsKdfParamsInBounds(120_000, 16) &&
            !Crypto.IsKdfParamsInBounds(10, 16) &&
            !Crypto.IsKdfParamsInBounds(5_000_000, 16) &&
            !Crypto.IsKdfParamsInBounds(120_000, 4));

        var dek = Crypto.GenerateDek();
        var payload = Crypto.EncryptString("سلام لاکت", dek);
        Check("aes-gcm roundtrip", Crypto.DecryptString(payload, dek) == "سلام لاکت");
        var wrongKey = Crypto.GenerateDek();
        Check("aes-gcm wrong key fails", Crypto.DecryptString(payload, wrongKey) is null);
        var tampered = payload with
        {
            CiphertextBase64 = Crypto.B64(Crypto.B64Decode(payload.CiphertextBase64)
                .Select((b, i) => i == 0 ? (byte)(b ^ 1) : b).ToArray())
        };
        Check("aes-gcm tamper fails", Crypto.DecryptString(tampered, dek) is null);

        var wrapped = Crypto.WrapWithSecret(dek, Crypto.DeriveDekWrappingSecret("رمزعبور123"));
        var unwrapped = Crypto.UnwrapWithSecret(wrapped, Crypto.DeriveDekWrappingSecret("رمزعبور123"));
        Check("wrap/unwrap dek", unwrapped is not null && unwrapped.SequenceEqual(dek));
        Check("unwrap wrong secret fails",
            Crypto.UnwrapWithSecret(wrapped, Crypto.DeriveDekWrappingSecret("wrong")) is null);
        Check("unwrap legacy raw password path",
            Crypto.UnwrapWithSecret(
                Crypto.WrapWithSecret(dek, "legacy-pass"), "legacy-pass")?.SequenceEqual(dek) == true);
    }

    private static void SyncCryptoChecks()
    {
        Console.WriteLine("[sync crypto AAD v2]");
        var aad = SyncCrypto.AadFor("AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE", "note", "rec-1", 3, 1700000000000, false);
        Check("aad exact bytes (length-prefixed, account lowercased)",
            Hex(aad) ==
            "000000196c6f636b65742d73796e632d7265636f72642d6161642d7632" +
            "0000002461616161616161612d626262622d636363632d646464642d656565656565656565656565" +
            "000000046e6f7465" + "000000057265632d31" + "0000000133" +
            "0000000d31373030303030303030303030" + "0000000130");

        var dek = Crypto.GenerateDek();
        var record = new SyncRecord
        {
            Type = RecordTypes.Note, Id = "rec-1", Version = 3, UpdatedAt = 1700000000000,
            Payload = new JsonObject { ["id"] = "rec-1", ["title"] = "تست", ["futureField"] = "keep-me" }
        };
        var accountId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        var encrypted = SyncCrypto.Encrypt(accountId, record, dek);
        Check("v2 prefix", encrypted.CiphertextBase64.StartsWith(SyncCrypto.V2Prefix));
        var envelope = new Envelope(accountId, "note", "rec-1",
            encrypted.CiphertextBase64, encrypted.IvBase64, 3, 1700000000000, false, "dev");
        var plain = SyncCrypto.Decrypt(envelope, dek);
        Check("v2 roundtrip + unknown field preserved",
            plain is not null && plain.Contains("keep-me"));
        Check("v2 transplant to other record fails",
            SyncCrypto.Decrypt(envelope with { RecordId = "rec-2" }, dek) is null);
        Check("v2 version replay fails",
            SyncCrypto.Decrypt(envelope with { Version = 4 }, dek) is null);
        Check("v2 tombstone flip fails",
            SyncCrypto.Decrypt(envelope with { Deleted = true }, dek) is null);
        Check("v2 stripped prefix fails",
            SyncCrypto.Decrypt(envelope with
            {
                CiphertextBase64 = encrypted.CiphertextBase64[SyncCrypto.V2Prefix.Length..]
            }, dek) is null);
        Check("unknown future version fails closed",
            SyncCrypto.Decrypt(envelope with { CiphertextBase64 = "locket-sync-v9:AAAA" }, dek) is null);

        // Legacy unbound record still decrypts.
        var legacy = Crypto.EncryptString("{\"id\":\"old\"}", dek);
        var legacyEnv = new Envelope(accountId, "note", "old",
            legacy.CiphertextBase64, legacy.IvBase64, 1, 1000, false, "dev");
        Check("legacy unbound decrypts", SyncCrypto.Decrypt(legacyEnv, dek) == "{\"id\":\"old\"}");
    }

    private static void MergeChecks()
    {
        Console.WriteLine("[sync merge]");
        Check("no existing accepts", SyncMerge.ShouldAccept(null, null, null, 1, false, 100, "dev-a"));
        Check("higher version wins", SyncMerge.ShouldAccept(2, false, 200, 3, false, 100, "dev-a"));
        Check("lower version loses", !SyncMerge.ShouldAccept(3, false, 100, 2, false, 999, "dev-a"));
        Check("equal version tombstone wins", SyncMerge.ShouldAccept(2, false, 200, 2, true, 100, "dev-a"));
        Check("tombstone never resurrects", !SyncMerge.ShouldAccept(2, true, 100, 2, false, 999, "dev-a"));
        Check("equal version newer updatedAt wins", SyncMerge.ShouldAccept(2, false, 100, 2, false, 200, "dev-a"));
        Check("equal version older updatedAt loses", !SyncMerge.ShouldAccept(2, false, 200, 2, false, 100, "dev-a"));
        Check("identical stamp unknown origin is no-op",
            !SyncMerge.ShouldAccept(2, false, 100, 2, false, 100, "dev-a", ""));
        Check("identical stamp origin tie-break",
            SyncMerge.ShouldAccept(2, false, 100, 2, false, 100, "dev-b", "dev-a") &&
            !SyncMerge.ShouldAccept(2, false, 100, 2, false, 100, "dev-a", "dev-b"));

        // Deleted bank account payload never re-syncs card details.
        var account = new SyncRecord
        {
            Type = RecordTypes.BankAccount, Id = "a1", Version = 5, UpdatedAt = 500, Deleted = true,
            Payload = new JsonObject
            {
                ["id"] = "a1", ["cardNumber"] = "6104331234561232", ["cvv2"] = "123",
                ["displayName"] = "x", ["futureField"] = 7
            }
        };
        var json = account.PayloadJsonForSync();
        Check("deleted account strips card details, keeps unknown fields",
            !json.Contains("6104331234561232") && json.Contains("futureField"));
    }

    private static void JalaliChecks()
    {
        Console.WriteLine("[jalali]");
        Check("2024-03-20 = 1403-01-01", Jalali.GregorianToJalali(2024, 3, 20) == new JalaliDate(1403, 1, 1));
        Check("2023-03-21 = 1402-01-01", Jalali.GregorianToJalali(2023, 3, 21) == new JalaliDate(1402, 1, 1));
        Check("1979-02-11 = 1357-11-22", Jalali.GregorianToJalali(1979, 2, 11) == new JalaliDate(1357, 11, 22));
        Check("1403-01-01 -> 2024-03-20", Jalali.JalaliToGregorian(1403, 1, 1) == (2024, 3, 20));
        Check("1400-01-01 -> 2021-03-21", Jalali.JalaliToGregorian(1400, 1, 1) == (2021, 3, 21));
        Check("1404-01-01 -> 2025-03-21", Jalali.JalaliToGregorian(1404, 1, 1) == (2025, 3, 21));
        Check("1357-11-22 -> 1979-02-11", Jalali.JalaliToGregorian(1357, 11, 22) == (1979, 2, 11));
        var sweepOk = true;
        for (var y = 1300; y <= 1450 && sweepOk; y++)
        for (var m = 1; m <= 12 && sweepOk; m++)
        {
            var (gy, gm, gd) = Jalali.JalaliToGregorian(y, m, 1);
            sweepOk = Jalali.GregorianToJalali(gy, gm, gd) == new JalaliDate(y, m, 1);
        }
        Check("jalali roundtrip sweep 1300-1450", sweepOk);
        Check("leap years", Jalali.IsLeapYear(1399) && Jalali.IsLeapYear(1403) && Jalali.IsLeapYear(1408) &&
                            !Jalali.IsLeapYear(1402) && !Jalali.IsLeapYear(1404) && !Jalali.IsLeapYear(1405));
        Check("esfand length", Jalali.MonthLength(1403, 12) == 30 && Jalali.MonthLength(1404, 12) == 29);
        var roundtrip = Jalali.FromEpochMillis(Jalali.ToEpochMillis(new JalaliDate(1405, 10, 9), 12));
        Check("epoch roundtrip", roundtrip == new JalaliDate(1405, 10, 9));
        Check("add months anchor clamp",
            Jalali.AddMonthsWithAnchor(1404, 1, 31, 6) == new JalaliDate(1404, 7, 30) &&
            Jalali.AddMonthsWithAnchor(1404, 7, 31, 1) == new JalaliDate(1404, 8, 30));
        Check("weekday saturday-first (1403-01-01 was Wednesday=4)",
            Jalali.WeekdayIndexSaturdayFirst(new JalaliDate(1403, 1, 1)) == 4);
    }

    private static void MoneyChecks()
    {
        Console.WriteLine("[money/persian]");
        Check("rial->toman truncation", Money.RialToToman(1234) == 123 && Money.RialToToman(-1234) == -123);
        Check("toman->rial", Money.TomanToRial(123) == 1230);
        Check("format toman persian", Money.FormatTomanFromRial(12_340_000) == "۱٬۲۳۴٬۰۰۰ تومان");
        Check("format integer negative", Persian.FormatInteger(-1234567) == "−۱٬۲۳۴٬۵۶۷");
        Check("parse toman persian digits", Money.ParseTomanInput("۱۲٬۳۴۵") == 12345);
        Check("parse toman rejects junk", Money.ParseTomanInput("12a") is null && Money.ParseTomanInput("") is null);
        Check("digits conversion", Persian.ToLatinDigits("۰۱۲٣٤۵") == "012345" &&
                                    Persian.ToPersianDigits("012345") == "۰۱۲۳۴۵");
        Check("search key normalizes", Persian.SearchKey("بانك  ملی") == "بانک ملی");
    }

    private static void CardChecks()
    {
        Console.WriteLine("[card/iban]");
        Check("luhn valid card", BankCardInfo.CardError("6104331234561232") is null &&
                                 BankCardInfo.CardError("4111111111111111") is null);
        Check("luhn invalid card", BankCardInfo.CardError("4111111111111112") is not null);
        Check("card length", BankCardInfo.CardError("123") is not null && BankCardInfo.CardError("") is null);
        // Valid Iranian IBAN example structure: IR + 24 digits with mod-97 == 1.
        var iban = "062960000000100324200001";
        Check("iban mod97", BankCardInfo.IbanError(iban) is null && BankCardInfo.IbanError("062960000000100324200002") is not null);
        Check("iban length", BankCardInfo.IbanError("12345") is not null);
        Check("expiry", BankCardInfo.ExpiryError("0807") is null && BankCardInfo.ExpiryError("0813") is not null);
        Check("cvv2", BankCardInfo.CvvError("123") is null && BankCardInfo.CvvError("12") is not null);
        Check("group card", BankCardInfo.GroupCard("6104331234561232") == "6104 3312 3456 1232");
    }

    private static void TgjuChecks()
    {
        Console.WriteLine("[tgju]");
        var sample = """
        {"current":{
          "geram18":{"p":"45,000,000","dp":"1.25","dt":"high","t":"12:00"},
          "price_dollar_rl":{"p":"820000","dp":"0.42","dt":"low","t":"12:00"},
          "sekee":{"p":"0","dp":"0","dt":"","t":""},
          "nim":{"p":"not-a-number","dp":"","dt":"","t":""}
        }}
        """;
        var rates = Tgju.ParseTgjuJson(sample, 1000);
        Check("tgju parses valid, omits invalid/zero",
            rates.Count == 2 &&
            rates.First(r => r.AssetKey == "geram18").PriceRial == 45_000_000 &&
            rates.First(r => r.AssetKey == "price_dollar_rl").ChangePercent == -0.42);
        Check("tgju flat shape", Tgju.ParseTgjuJson(
            "{\"geram18\":{\"p\":1000}}", 1000).Count == 1);
        Check("quantity parse/format",
            AssetCatalog.ParseQuantityInput("۱۲٫۵") == 12.5 &&
            AssetCatalog.FormatQuantityFa(12.5, "گرم") == "۱۲٫۵ گرم");
    }

    private static void StoreAndPinChecks()
    {
        Console.WriteLine("[store/pin bundle]");
        var tempDir = Path.Combine(Path.GetTempPath(), "locket-selftest-" + Guid.NewGuid().ToString("N"));
        var previous = Environment.GetEnvironmentVariable("LOCKET_DATA_DIR");
        Environment.SetEnvironmentVariable("LOCKET_DATA_DIR", tempDir);
        try
        {
            var dek = Crypto.GenerateDek();
            var dbk = Crypto.GenerateDek();
            var store = new LocalStore
            {
                AccountId = FakeData.AccountId, Email = "demo@example.com",
                DisplayName = "نمونه", DeviceId = "dev-1"
            };
            store.Records["note|n1"] = new SyncRecord
            {
                Type = RecordTypes.Note, Id = "n1", Version = 2, UpdatedAt = 123,
                Payload = new JsonObject { ["id"] = "n1", ["title"] = "ت", ["futureField"] = "x" }
            };
            store.Outbox["note|n1"] = new Envelope(FakeData.AccountId, "note", "n1",
                "locket-sync-v2:AAAA", "BBBB", 2, 123, false, "dev-1");
            store.Save(dbk);
            var onDisk = File.ReadAllText(AppPaths.StoreFile);
            Check("store file is ciphertext only",
                !onDisk.Contains("futureField") && !onDisk.Contains("demo@example.com"));
            var loaded = LocalStore.Load(dbk);
            Check("store roundtrip + unknown field",
                loaded is not null && loaded.Records["note|n1"].Payload["futureField"]?.ToString() == "x" &&
                loaded.Outbox.Count == 1);
            Check("store wrong dbk fails", LocalStore.Load(Crypto.GenerateDek()) is null);

            var bundle = new PinBundle
            {
                AccountId = FakeData.AccountId, Email = "demo@example.com",
                DisplayName = "نمونه", DeviceId = "dev-1"
            };
            bundle.StoreKeys("1234", dek, dbk);
            var authOnDisk = File.ReadAllText(AppPaths.AuthFile);
            Check("pin bundle file has no plaintext keys",
                !authOnDisk.Contains(Crypto.B64(dek)) && !authOnDisk.Contains(Crypto.B64(dbk)));
            var reloaded = PinBundle.Load();
            Check("pin bundle reloads", reloaded is not null && reloaded.PinLength == 4);
            var wrong = reloaded!.TryUnlock("9999", out _, out _);
            Check("wrong pin rejected", wrong == PinBundle.UnlockResult.WrongPin);
            var ok = reloaded.TryUnlock("۱۲۳۴", out var dek2, out var dbk2);
            Check("pin unlock (persian digits) returns keys",
                ok == PinBundle.UnlockResult.Ok && dek2!.SequenceEqual(dek) && dbk2!.SequenceEqual(dbk));
            Check("lockout penalties", PinBundle.LockoutPenaltyMs(2) == 0 &&
                                       PinBundle.LockoutPenaltyMs(3) == 15_000 &&
                                       PinBundle.LockoutPenaltyMs(7) == 600_000);
            if (OperatingSystem.IsWindows())
                Check("dpapi outer layer on windows", reloaded.UsesDpapi);
            else
                Check("linux dev fallback flagged", !reloaded.UsesDpapi);
        }
        finally
        {
            Environment.SetEnvironmentVariable("LOCKET_DATA_DIR", previous);
            try { Directory.Delete(tempDir, recursive: true); } catch { /* temp */ }
        }
    }

    private static void VaultChecks()
    {
        Console.WriteLine("[vault/totp]");
        var store = FakeData.BuildStore();
        var hierarchy = VaultHierarchy.Build(store.ActiveOfType(RecordTypes.VaultItem));
        Check("hierarchy inbox/sites/extras",
            hierarchy.Inboxes.Count == 1 &&
            hierarchy.Inboxes[0].Sites.Count == 1 &&
            hierarchy.Inboxes[0].Sites[0].ExtraFields.Count == 1 &&
            hierarchy.Unassigned.Count == 1);
        Check("deterministic email id",
            VaultHierarchy.DeterministicEmailId(FakeData.AccountId, "Demo@Example.com") ==
            VaultHierarchy.DeterministicEmailId(FakeData.AccountId, "demo@example.com"));
        // RFC 6238 SHA1 test secret "12345678901234567890" base32, T=59 -> 94287082 (8 digits).
        var code = Totp.GenerateCode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
            HashAlgorithmName.SHA1, digits: 8, periodSeconds: 30, epochSeconds: 59);
        Check("totp rfc6238 vector", code == "94287082");
        Check("totp unknown algorithm rejected", Totp.AlgorithmFromString("MD5") is null);
        Check("debt effective status overdue",
            NotebookLabels.EffectiveDebtStatus(new JsonObject
            {
                ["status"] = "OPEN", ["itemKind"] = "DEBT",
                ["totalAmountRial"] = 100L, ["paidAmountRial"] = 0L,
                ["dueJalaliYear"] = 1400, ["dueJalaliMonth"] = 1, ["dueJalaliDay"] = 1
            }) == "OVERDUE");
        var simplified = VaultHierarchy.BuildSimplified(store.ActiveOfType(RecordTypes.VaultItem));
        Check("simplified vault preserves legacy LOGIN and child TOTP under email",
            simplified.Inboxes.Count == 1 && simplified.Inboxes[0].Fields.Count == 2);
        var copyAll = VaultHierarchy.FormatCopyAll(simplified.Inboxes[0], _ => ("secret-123", "", ""));
        Check("vault copy-all includes email and fields",
            copyAll.Contains("demo@example.com") && copyAll.Contains("secret-123"));
        Check("record types include settings and category_rule",
            RecordTypes.All.Contains(RecordTypes.Settings) &&
            RecordTypes.All.Contains(RecordTypes.CategoryRule));
    }

    private static void AccountDisplayChecks()
    {
        Console.WriteLine("[account display rules]");
        var store = FakeData.BuildStore();
        var result = AccountDisplay.Build(
            store.ActiveOfType(RecordTypes.BankAccount),
            store.ActiveOfType(RecordTypes.BankTransaction));
        Check("same-bank same-tail Mellat merged into single row",
            result.Visible.Count(a => a.BankId == "mellat") == 1 &&
            result.MergedDuplicateCount == 1);
        Check("merged Mellat keeps newer balance and fills card details",
            result.Visible.First(a => a.BankId == "mellat").LatestBalanceRial == 850_000_000L &&
            result.Visible.First(a => a.BankId == "mellat").CardNumber == "6104331234561232");
        Check("zero-approved-tx account excluded completely",
            result.ExcludedNoTxCount == 1 &&
            result.Visible.All(a => a.BankId != "saman") &&
            result.Hidden.All(a => a.BankId != "saman"));
        Check("hidden account separated into Hidden list",
            result.Hidden.Count == 1 && result.Hidden[0].BankId == "sepah" &&
            result.Visible.All(a => a.BankId != "sepah"));
        Check("total excludes zero-tx and hidden accounts",
            result.TotalBalanceRial == 850_000_000L + 126_500_000L + 2_400_000_000L);
    }

    private static void DeviceCleanupChecks()
    {
        Console.WriteLine("[device session cleanup]");
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var devices = FakeData.BuildDevices();
        var classified = DeviceSessionCleanup.Classify(devices, now);
        Check("duplicate windows session flagged while current protected",
            classified.DuplicateIds.Contains("00000000-0000-4000-8000-000000000004") &&
            !classified.DuplicateIds.Contains("00000000-0000-4000-8000-000000000002"));
        Check("stale 45-day device flagged",
            classified.StaleIds.Contains("00000000-0000-4000-8000-000000000005"));
        Check("revoked and active fresh devices excluded from cleanup",
            !classified.CleanupTargetIds.Contains("00000000-0000-4000-8000-000000000003") &&
            !classified.CleanupTargetIds.Contains("00000000-0000-4000-8000-000000000006") &&
            !classified.CleanupTargetIds.Contains("00000000-0000-4000-8000-000000000002"));
    }
}
