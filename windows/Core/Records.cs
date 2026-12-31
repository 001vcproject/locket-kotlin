using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>Sync record types — must match the Supabase check constraint (Android SyncRecordSerializer).</summary>
public static class RecordTypes
{
    public const string BankSender = "bank_sender";
    public const string BankAccount = "bank_account";
    public const string BankTransaction = "bank_transaction";
    public const string Category = "tx_category";
    public const string Note = "note";
    public const string Reminder = "reminder";
    public const string Debt = "debt";
    public const string DebtPayment = "debt_payment";
    public const string VaultItem = "vault_item";
    public const string OtherAsset = "other_asset";
    public const string Settings = "settings";
    public const string CategoryRule = "category_rule";

    public static readonly string[] All =
    {
        BankSender, BankAccount, BankTransaction, Category, Note,
        Reminder, Debt, DebtPayment, VaultItem, OtherAsset,
        Settings, CategoryRule
    };

    /// <summary>Apply parents before dependents (Android SyncRecordApplier.typeApplyOrder).</summary>
    public static int ApplyOrder(string type) => type switch
    {
        BankSender => 0,
        Category => 1,
        BankAccount => 2,
        BankTransaction => 3,
        OtherAsset => 4,
        Debt => 5,
        DebtPayment => 6,
        Reminder => 7,
        Note => 8,
        VaultItem => 9,
        Settings => 10,
        CategoryRule => 11,
        _ => 99
    };
}

/// <summary>
/// One syncable record as a generic JSON object. Unknown fields written by other
/// app versions are preserved verbatim through load/edit/save/sync — only the
/// fields this build edits are touched.
/// </summary>
public sealed class SyncRecord
{
    public required string Type { get; init; }
    public required string Id { get; init; }
    public long Version { get; set; }
    public long UpdatedAt { get; set; }
    public bool Deleted { get; set; }
    public string OriginDeviceId { get; set; } = "";
    public required JsonObject Payload { get; set; }

    public string Key => Type + "|" + Id;

    public SyncRecord Clone() => new()
    {
        Type = Type,
        Id = Id,
        Version = Version,
        UpdatedAt = UpdatedAt,
        Deleted = Deleted,
        OriginDeviceId = OriginDeviceId,
        Payload = (JsonObject)Payload.DeepClone()
    };

    /// <summary>
    /// The exact JSON payload that gets encrypted for sync. Mirrors Android
    /// SyncRecordSerializer: id/version/updatedAt/deleted always present, and a
    /// deleted bank account never re-syncs its card details.
    /// </summary>
    public string PayloadJsonForSync()
    {
        var p = (JsonObject)Payload.DeepClone();
        p["id"] = Id;
        p["version"] = Version;
        p["updatedAt"] = UpdatedAt;
        p["deleted"] = Deleted;
        if (Type == RecordTypes.BankAccount && Deleted)
        {
            p["cardNumber"] = "";
            p["accountNumber"] = "";
            p["iban"] = "";
            p["expiry"] = "";
            p["cvv2"] = "";
        }
        return p.ToJsonString();
    }
}

/// <summary>Ciphertext-only sync envelope (Android EncryptedEnvelope / sync_records row).</summary>
public sealed record Envelope(
    string AccountId,
    string RecordType,
    string RecordId,
    string CiphertextBase64,
    string IvBase64,
    long Version,
    long UpdatedAt,
    bool Deleted,
    string OriginDeviceId,
    long ServerSeq = 0);

public static class SyncMerge
{
    /// <summary>
    /// Deterministic conflict rule, identical to Android SyncRecordApplier.shouldAccept:
    /// higher version wins; equal version -> tombstone wins; then newer updatedAt;
    /// identical stamp with unknown local origin is a re-delivery no-op; otherwise
    /// originDeviceId lexicographic tie-break.
    /// </summary>
    public static bool ShouldAccept(
        long? existingVersion, bool? existingDeleted, long? existingUpdatedAt,
        long incomingVersion, bool incomingDeleted, long incomingUpdatedAt,
        string incomingOriginDeviceId, string existingOriginDeviceId = "")
    {
        if (existingVersion is null) return true;
        if (incomingVersion > existingVersion.Value) return true;
        if (incomingVersion < existingVersion.Value) return false;
        if (incomingDeleted && existingDeleted == false) return true;
        if (!incomingDeleted && existingDeleted == true) return false;
        var existingTs = existingUpdatedAt ?? 0L;
        if (incomingUpdatedAt != existingTs) return incomingUpdatedAt > existingTs;
        if (existingOriginDeviceId.Length == 0) return false;
        return string.CompareOrdinal(incomingOriginDeviceId, existingOriginDeviceId) > 0;
    }

    public static bool ShouldAccept(SyncRecord? existing, SyncRecord incoming) =>
        ShouldAccept(existing?.Version, existing?.Deleted, existing?.UpdatedAt,
            incoming.Version, incoming.Deleted, incoming.UpdatedAt,
            incoming.OriginDeviceId, existing?.OriginDeviceId ?? "");
}

/// <summary>Typed accessors over generic record payloads. Missing/null -> default, never throws.</summary>
public static class J
{
    public static string Str(JsonObject o, string key, string fallback = "")
    {
        if (!o.TryGetPropertyValue(key, out var node) || node is null) return fallback;
        return node is JsonValue v && v.TryGetValue<string>(out var s) ? s : node.ToString();
    }

    public static string? StrOrNull(JsonObject o, string key)
    {
        if (!o.TryGetPropertyValue(key, out var node) || node is null) return null;
        var s = Str(o, key);
        return s.Length == 0 ? null : s;
    }

    public static long Long(JsonObject o, string key, long fallback = 0)
    {
        if (!o.TryGetPropertyValue(key, out var node) || node is null) return fallback;
        if (node is JsonValue v)
        {
            if (v.TryGetValue<long>(out var l)) return l;
            if (v.TryGetValue<double>(out var d) && double.IsFinite(d)) return (long)d;
            if (v.TryGetValue<string>(out var s) &&
                long.TryParse(Persian.ToLatinDigits(s), NumberStyles.Integer, CultureInfo.InvariantCulture, out var parsed))
                return parsed;
        }
        return fallback;
    }

    public static long? LongOrNull(JsonObject o, string key) =>
        o.TryGetPropertyValue(key, out var node) && node is not null ? Long(o, key) : null;

    public static int Int(JsonObject o, string key, int fallback = 0) => (int)Long(o, key, fallback);

    public static double Double(JsonObject o, string key, double fallback = 0)
    {
        if (!o.TryGetPropertyValue(key, out var node) || node is null) return fallback;
        if (node is JsonValue v)
        {
            if (v.TryGetValue<double>(out var d)) return d;
            if (v.TryGetValue<long>(out var l)) return l;
            if (v.TryGetValue<string>(out var s) &&
                double.TryParse(Persian.ToLatinDigits(s), NumberStyles.Float, CultureInfo.InvariantCulture, out var parsed))
                return parsed;
        }
        return fallback;
    }

    public static bool Bool(JsonObject o, string key, bool fallback = false)
    {
        if (!o.TryGetPropertyValue(key, out var node) || node is null) return fallback;
        if (node is JsonValue v)
        {
            if (v.TryGetValue<bool>(out var b)) return b;
            if (v.TryGetValue<long>(out var l)) return l != 0;
        }
        return fallback;
    }

    public static void Set(JsonObject o, string key, string? value)
    {
        if (value is null) o.Remove(key);
        else o[key] = value;
    }

    public static void Set(JsonObject o, string key, long? value)
    {
        if (value is null) o.Remove(key);
        else o[key] = value.Value;
    }

    public static JsonObject ParseObject(string json) =>
        JsonNode.Parse(json) as JsonObject ?? new JsonObject();
}
