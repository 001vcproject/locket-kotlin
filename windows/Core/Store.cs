using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Locket.Core;

public static class AppPaths
{
    /// <summary>Per-user data dir. LOCKET_DATA_DIR overrides (dev/tests/screenshots).</summary>
    public static string DataDir
    {
        get
        {
            var overrideDir = Environment.GetEnvironmentVariable("LOCKET_DATA_DIR");
            if (!string.IsNullOrWhiteSpace(overrideDir)) return overrideDir;
            var baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            return Path.Combine(baseDir, "Locket");
        }
    }

    public static string AuthFile => Path.Combine(DataDir, "auth.json");
    public static string StoreFile => Path.Combine(DataDir, "locket-store-v1.json");

    public static void Ensure() => Directory.CreateDirectory(DataDir);

    /// <summary>Atomic file replace (write temp in same dir, then move over).</summary>
    public static void WriteAtomic(string path, string content)
    {
        Ensure();
        var tmp = path + ".tmp";
        File.WriteAllText(tmp, content, Encoding.UTF8);
        File.Move(tmp, path, overwrite: true);
    }
}

/// <summary>Supabase session tokens. Stored only inside the encrypted local store.</summary>
public sealed class SupabaseSession
{
    public string AccessToken = "";
    public string RefreshToken = "";
    public long ExpiresAtSec;
    public string AccountId = "";
    public string? DeviceId;
    public string Email = "";

    public JsonObject ToJson() => new()
    {
        ["accessToken"] = AccessToken,
        ["refreshToken"] = RefreshToken,
        ["expiresAtSec"] = ExpiresAtSec,
        ["accountId"] = AccountId,
        ["deviceId"] = DeviceId ?? "",
        ["email"] = Email
    };

    public static SupabaseSession? FromJson(JsonObject? o)
    {
        if (o is null) return null;
        var s = new SupabaseSession
        {
            AccessToken = J.Str(o, "accessToken"),
            RefreshToken = J.Str(o, "refreshToken"),
            ExpiresAtSec = J.Long(o, "expiresAtSec"),
            AccountId = J.Str(o, "accountId"),
            DeviceId = J.StrOrNull(o, "deviceId"),
            Email = J.Str(o, "email")
        };
        return s.AccountId.Length > 0 ? s : null;
    }
}

/// <summary>
/// PIN bundle, mirroring Android PinLockManager: JSON {"dek":b64,"dbk":b64} wrapped
/// with a PBKDF2-HMAC-SHA256 KEK from the PIN (60k iterations, verified strictly by
/// the GCM tag — no separate PIN hash), then an outer device layer: DPAPI
/// (CurrentUser) on Windows, analogous to Android's Keystore outer wrap.
/// On non-Windows (Linux dev only) there is no DPAPI; the inner PIN wrap is stored
/// as-is and flagged outer="none-dev" so it is never mistaken for the real thing.
/// Failed attempts get the same exponential lockout penalties as Android.
/// </summary>
public sealed class PinBundle
{
    public const int PinKdfIterations = 60_000;

    public string AccountId = "";
    public string Email = "";
    public string DisplayName = "";
    public string DeviceId = "";
    public int PinLength = 4;
    public int FailedAttempts;
    public long LockoutUntilUnixMs;

    private WrappedKey? _wrapped;
    private string _outer = "none-dev"; // "dpapi" | "none-dev"
    private string _outerCiphertextB64 = "";

    public bool HasBundle => _wrapped is not null;
    public bool UsesDpapi => _outer == "dpapi";

    public static long LockoutPenaltyMs(int attempts) => attempts switch
    {
        < 3 => 0L,
        3 => 15_000L,
        4 => 30_000L,
        5 => 60_000L,
        6 => 180_000L,
        _ => 600_000L
    };

    public long RemainingLockoutMs(long nowMs) => Math.Max(0, LockoutUntilUnixMs - nowMs);

    public static PinBundle? Load()
    {
        try
        {
            if (!File.Exists(AppPaths.AuthFile)) return null;
            var root = J.ParseObject(File.ReadAllText(AppPaths.AuthFile, Encoding.UTF8));
            var bundle = new PinBundle
            {
                AccountId = J.Str(root, "accountId"),
                Email = J.Str(root, "email"),
                DisplayName = J.Str(root, "displayName"),
                DeviceId = J.Str(root, "deviceId"),
                PinLength = J.Int(root, "pinLength", 4),
                FailedAttempts = J.Int(root, "failedAttempts"),
                LockoutUntilUnixMs = J.Long(root, "lockoutUntilUnixMs"),
                _outer = J.Str(root, "outer", "none-dev"),
                _outerCiphertextB64 = J.Str(root, "outerCt")
            };
            if (root["bundle"] is JsonObject b)
            {
                bundle._wrapped = new WrappedKey(
                    J.Str(b, "ct"), J.Str(b, "iv"), J.Str(b, "salt"),
                    J.Int(b, "iter", PinKdfIterations));
            }
            return bundle.AccountId.Length > 0 ? bundle : null;
        }
        catch
        {
            return null;
        }
    }

    public void Save()
    {
        var root = new JsonObject
        {
            ["accountId"] = AccountId,
            ["email"] = Email,
            ["displayName"] = DisplayName,
            ["deviceId"] = DeviceId,
            ["pinLength"] = PinLength,
            ["failedAttempts"] = FailedAttempts,
            ["lockoutUntilUnixMs"] = LockoutUntilUnixMs,
            ["outer"] = _outer,
            ["outerCt"] = _outerCiphertextB64
        };
        if (_wrapped is not null && _outer != "dpapi")
        {
            root["bundle"] = new JsonObject
            {
                ["ct"] = _wrapped.WrappedBase64,
                ["iv"] = _wrapped.IvBase64,
                ["salt"] = _wrapped.SaltBase64,
                ["iter"] = _wrapped.Iterations
            };
        }
        AppPaths.WriteAtomic(AppPaths.AuthFile, root.ToJsonString());
    }

    /// <summary>Wraps {dek, dbk} under the PIN (+ DPAPI outer layer on Windows) and persists.</summary>
    public void StoreKeys(string pin, byte[] dek, byte[] dbk)
    {
        var normalized = Persian.ToLatinDigits(pin);
        var bundleJson = new JsonObject
        {
            ["dek"] = Crypto.B64(dek),
            ["dbk"] = Crypto.B64(dbk)
        }.ToJsonString();
        var bundleBytes = Encoding.UTF8.GetBytes(bundleJson);
        try
        {
            _wrapped = Crypto.WrapWithSecret(bundleBytes, normalized, PinKdfIterations);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(bundleBytes);
        }
        PinLength = normalized.Length;
        FailedAttempts = 0;
        LockoutUntilUnixMs = 0;
        ApplyOuterLayer();
        Save();
    }

    private void ApplyOuterLayer()
    {
        if (_wrapped is null) return;
        if (OperatingSystem.IsWindows())
        {
            var innerJson = new JsonObject
            {
                ["ct"] = _wrapped.WrappedBase64,
                ["iv"] = _wrapped.IvBase64,
                ["salt"] = _wrapped.SaltBase64,
                ["iter"] = _wrapped.Iterations
            }.ToJsonString();
            var protectedBytes = ProtectedData.Protect(
                Encoding.UTF8.GetBytes(innerJson), null, DataProtectionScope.CurrentUser);
            _outer = "dpapi";
            _outerCiphertextB64 = Crypto.B64(protectedBytes);
        }
        else
        {
            // Linux dev fallback: no DPAPI; inner PIN wrap only (flagged honestly).
            _outer = "none-dev";
            _outerCiphertextB64 = "";
        }
    }

    private WrappedKey? ReadWrapped()
    {
        if (_outer == "dpapi")
        {
            if (!OperatingSystem.IsWindows() || _outerCiphertextB64.Length == 0) return null;
            try
            {
                var plain = ProtectedData.Unprotect(
                    Crypto.B64Decode(_outerCiphertextB64), null, DataProtectionScope.CurrentUser);
                var b = J.ParseObject(Encoding.UTF8.GetString(plain));
                CryptographicOperations.ZeroMemory(plain);
                return new WrappedKey(J.Str(b, "ct"), J.Str(b, "iv"), J.Str(b, "salt"),
                    J.Int(b, "iter", PinKdfIterations));
            }
            catch
            {
                return null;
            }
        }
        return _wrapped;
    }

    public enum UnlockResult { Ok, WrongPin, LockedOut, NoBundle }

    /// <summary>Verifies the PIN strictly via the GCM tag; updates lockout state either way.</summary>
    public UnlockResult TryUnlock(string pin, out byte[]? dek, out byte[]? dbk)
    {
        dek = null;
        dbk = null;
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        if (RemainingLockoutMs(nowMs) > 0) return UnlockResult.LockedOut;
        var wrapped = ReadWrapped();
        if (wrapped is null) return UnlockResult.NoBundle;
        var normalized = Persian.ToLatinDigits(pin);
        var raw = Crypto.UnwrapWithSecret(wrapped, normalized);
        if (raw is null)
        {
            FailedAttempts++;
            var penalty = LockoutPenaltyMs(FailedAttempts);
            LockoutUntilUnixMs = penalty > 0 ? nowMs + penalty : 0;
            Save();
            return UnlockResult.WrongPin;
        }
        try
        {
            var obj = J.ParseObject(Encoding.UTF8.GetString(raw));
            var dekBytes = Crypto.B64Decode(J.Str(obj, "dek"));
            var dbkBytes = Crypto.B64Decode(J.Str(obj, "dbk"));
            if (dekBytes.Length != 32 || dbkBytes.Length != 32) return UnlockResult.WrongPin;
            dek = dekBytes;
            dbk = dbkBytes;
            FailedAttempts = 0;
            LockoutUntilUnixMs = 0;
            Save();
            return UnlockResult.Ok;
        }
        catch
        {
            return UnlockResult.WrongPin;
        }
        finally
        {
            CryptographicOperations.ZeroMemory(raw);
        }
    }

    public static void Delete()
    {
        try { if (File.Exists(AppPaths.AuthFile)) File.Delete(AppPaths.AuthFile); }
        catch { /* best effort */ }
    }
}

/// <summary>
/// Encrypted local JSON store (the Windows counterpart of the SQLCipher DB):
/// the whole document — records, outbox, quarantine, pull cursor, cached rates,
/// settings and the Supabase session — is AES-256-GCM encrypted under the random
/// 32-byte database key (dbk) that only the PIN bundle can unwrap.
/// File format: {"v":1,"ct":b64,"iv":b64}. Writes are atomic (temp + replace),
/// so a data change and its outbox entry commit together in one file write.
/// </summary>
public sealed class LocalStore
{
    public string AccountId = "";
    public string Email = "";
    public string DisplayName = "";
    public string DeviceId = "";
    public SupabaseSession? Session;
    public Dictionary<string, SyncRecord> Records = new();
    public Dictionary<string, Envelope> Outbox = new();
    public List<QuarantineEntry> Quarantine = new();
    public long LastPulledSeq;
    public long LastPulledAt;
    public HashSet<long> RecentPulledSeqs = new();
    public Dictionary<string, MarketRate> Rates = new();
    public bool HideAmounts;
    public bool DarkMode;
    public int AutoLockMinutes = 5;
    public long LastSyncAt;

    public sealed record QuarantineEntry(string RecordType, string RecordId, string ReasonFa, long Timestamp);

    public IEnumerable<SyncRecord> OfType(string type) =>
        Records.Values.Where(r => r.Type == type);

    public IEnumerable<SyncRecord> ActiveOfType(string type) =>
        OfType(type).Where(r => !r.Deleted);

    public SyncRecord? Find(string type, string id) =>
        Records.GetValueOrDefault(type + "|" + id);

    public JsonObject ToJson()
    {
        var records = new JsonArray();
        foreach (var r in Records.Values.OrderBy(r => r.Type).ThenBy(r => r.Id))
        {
            records.Add(new JsonObject
            {
                ["type"] = r.Type,
                ["id"] = r.Id,
                ["version"] = r.Version,
                ["updatedAt"] = r.UpdatedAt,
                ["deleted"] = r.Deleted,
                ["origin"] = r.OriginDeviceId,
                ["payload"] = r.Payload.DeepClone()
            });
        }
        var outbox = new JsonArray();
        foreach (var e in Outbox.Values.OrderBy(e => e.RecordType).ThenBy(e => e.RecordId))
        {
            outbox.Add(new JsonObject
            {
                ["accountId"] = e.AccountId,
                ["recordType"] = e.RecordType,
                ["recordId"] = e.RecordId,
                ["ciphertext"] = e.CiphertextBase64,
                ["iv"] = e.IvBase64,
                ["version"] = e.Version,
                ["updatedAt"] = e.UpdatedAt,
                ["deleted"] = e.Deleted,
                ["origin"] = e.OriginDeviceId
            });
        }
        var quarantine = new JsonArray();
        foreach (var q in Quarantine)
        {
            quarantine.Add(new JsonObject
            {
                ["recordType"] = q.RecordType,
                ["recordId"] = q.RecordId,
                ["reasonFa"] = q.ReasonFa,
                ["timestamp"] = q.Timestamp
            });
        }
        var rates = new JsonObject();
        foreach (var (key, rate) in Rates)
        {
            rates[key] = new JsonObject
            {
                ["priceRial"] = rate.PriceRial,
                ["changePercent"] = rate.ChangePercent,
                ["changeDirection"] = rate.ChangeDirection,
                ["sourceTimeText"] = rate.SourceTimeText,
                ["fetchedAt"] = rate.FetchedAt
            };
        }
        return new JsonObject
        {
            ["v"] = 1,
            ["accountId"] = AccountId,
            ["email"] = Email,
            ["displayName"] = DisplayName,
            ["deviceId"] = DeviceId,
            ["session"] = Session?.ToJson(),
            ["records"] = records,
            ["outbox"] = outbox,
            ["quarantine"] = quarantine,
            ["lastPulledSeq"] = LastPulledSeq,
            ["lastPulledAt"] = LastPulledAt,
            ["recentPulledSeqs"] = new JsonArray(RecentPulledSeqs.OrderBy(s => s).Select(s => (JsonNode)s).ToArray()),
            ["rates"] = rates,
            ["hideAmounts"] = HideAmounts,
            ["darkMode"] = DarkMode,
            ["autoLockMinutes"] = AutoLockMinutes,
            ["lastSyncAt"] = LastSyncAt
        };
    }

    public static LocalStore FromJson(JsonObject root)
    {
        var store = new LocalStore
        {
            AccountId = J.Str(root, "accountId"),
            Email = J.Str(root, "email"),
            DisplayName = J.Str(root, "displayName"),
            DeviceId = J.Str(root, "deviceId"),
            Session = SupabaseSession.FromJson(root["session"] as JsonObject),
            LastPulledSeq = J.Long(root, "lastPulledSeq"),
            LastPulledAt = J.Long(root, "lastPulledAt"),
            HideAmounts = J.Bool(root, "hideAmounts"),
            DarkMode = J.Bool(root, "darkMode"),
            AutoLockMinutes = J.Int(root, "autoLockMinutes", 5),
            LastSyncAt = J.Long(root, "lastSyncAt")
        };
        if (root["records"] is JsonArray records)
        {
            foreach (var node in records)
            {
                if (node is not JsonObject o) continue;
                var record = new SyncRecord
                {
                    Type = J.Str(o, "type"),
                    Id = J.Str(o, "id"),
                    Version = J.Long(o, "version", 1),
                    UpdatedAt = J.Long(o, "updatedAt"),
                    Deleted = J.Bool(o, "deleted"),
                    OriginDeviceId = J.Str(o, "origin"),
                    Payload = o["payload"] as JsonObject ?? new JsonObject()
                };
                if (record.Type.Length > 0 && record.Id.Length > 0)
                    store.Records[record.Key] = record;
            }
        }
        if (root["outbox"] is JsonArray outbox)
        {
            foreach (var node in outbox)
            {
                if (node is not JsonObject o) continue;
                var env = new Envelope(
                    J.Str(o, "accountId"), J.Str(o, "recordType"), J.Str(o, "recordId"),
                    J.Str(o, "ciphertext"), J.Str(o, "iv"),
                    J.Long(o, "version", 1), J.Long(o, "updatedAt"),
                    J.Bool(o, "deleted"), J.Str(o, "origin"));
                store.Outbox[env.RecordType + "|" + env.RecordId] = env;
            }
        }
        if (root["quarantine"] is JsonArray quarantine)
        {
            foreach (var node in quarantine)
            {
                if (node is not JsonObject o) continue;
                store.Quarantine.Add(new QuarantineEntry(
                    J.Str(o, "recordType"), J.Str(o, "recordId"),
                    J.Str(o, "reasonFa"), J.Long(o, "timestamp")));
            }
        }
        if (root["recentPulledSeqs"] is JsonArray seqs)
        {
            foreach (var node in seqs)
                if (node is JsonValue v && v.TryGetValue<long>(out var s))
                    store.RecentPulledSeqs.Add(s);
        }
        if (root["rates"] is JsonObject rates)
        {
            foreach (var (key, node) in rates)
            {
                if (node is not JsonObject o) continue;
                double? pct = o["changePercent"] is JsonValue pv && pv.TryGetValue<double>(out var d) ? d : null;
                store.Rates[key] = new MarketRate(key, J.Long(o, "priceRial"), pct,
                    J.Str(o, "changeDirection", "FLAT"), J.Str(o, "sourceTimeText"), J.Long(o, "fetchedAt"));
            }
        }
        return store;
    }

    public void Save(byte[] dbk)
    {
        var plain = ToJson().ToJsonString();
        var payload = Crypto.EncryptString(plain, dbk);
        var fileJson = new JsonObject
        {
            ["v"] = 1,
            ["ct"] = payload.CiphertextBase64,
            ["iv"] = payload.IvBase64
        }.ToJsonString();
        AppPaths.WriteAtomic(AppPaths.StoreFile, fileJson);
    }

    /// <summary>Loads and decrypts the store; null if absent or undecryptable with this dbk.</summary>
    public static LocalStore? Load(byte[] dbk)
    {
        try
        {
            if (!File.Exists(AppPaths.StoreFile)) return null;
            var root = J.ParseObject(File.ReadAllText(AppPaths.StoreFile, Encoding.UTF8));
            var plain = Crypto.DecryptString(
                new CipherPayload(J.Str(root, "ct"), J.Str(root, "iv")), dbk);
            if (plain is null) return null;
            return FromJson(J.ParseObject(plain));
        }
        catch
        {
            return null;
        }
    }

    public static bool Exists => File.Exists(AppPaths.StoreFile);

    public static void Delete()
    {
        try { if (File.Exists(AppPaths.StoreFile)) File.Delete(AppPaths.StoreFile); }
        catch { /* best effort */ }
    }
}
