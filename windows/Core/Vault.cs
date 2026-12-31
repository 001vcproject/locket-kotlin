using System.Security.Cryptography;
using System.Text.RegularExpressions;

namespace Locket.Core;

/// <summary>RFC 6238 TOTP, ported from Android TotpEngine (SHA1/256/512, 6/8 digits, Base32).</summary>
public static class Totp
{
    private const string Base32Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    public const int MinSecretBytes = 10;

    /// <summary>Absent/blank = SHA1 (otpauth default); present-but-unknown = null (reject).</summary>
    public static HashAlgorithmName? AlgorithmFromString(string? raw) =>
        raw?.Trim().ToUpperInvariant().Replace("-", "").Replace("_", "") switch
        {
            null or "" => HashAlgorithmName.SHA1,
            "SHA1" => HashAlgorithmName.SHA1,
            "SHA256" => HashAlgorithmName.SHA256,
            "SHA512" => HashAlgorithmName.SHA512,
            _ => null
        };

    public static byte[]? DecodeBase32(string input)
    {
        var cleaned = Regex.Replace(input.ToUpperInvariant(), "[\\s\\-=]", "");
        if (cleaned.Length == 0) return null;
        var output = new List<byte>();
        var buffer = 0;
        var bitsLeft = 0;
        foreach (var c in cleaned)
        {
            var idx = Base32Alphabet.IndexOf(c);
            if (idx < 0) return null;
            buffer = (buffer << 5) | idx;
            bitsLeft += 5;
            if (bitsLeft >= 8)
            {
                output.Add((byte)((buffer >> (bitsLeft - 8)) & 0xFF));
                bitsLeft -= 8;
            }
        }
        return output.Count == 0 ? null : output.ToArray();
    }

    public static bool IsSecretLongEnough(string secretBase32) =>
        (DecodeBase32(secretBase32)?.Length ?? 0) >= MinSecretBytes;

    public static string? GenerateCode(string secretBase32, HashAlgorithmName algorithm,
        int digits = 6, int periodSeconds = 30, long? epochSeconds = null)
    {
        if (digits is not (6 or 8) || periodSeconds <= 0) return null;
        var key = DecodeBase32(secretBase32);
        if (key is null || key.Length < MinSecretBytes) return null;
        try
        {
            var counter = (epochSeconds ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds()) / periodSeconds;
            var counterBytes = new byte[8];
            for (var i = 7; i >= 0; i--)
            {
                counterBytes[i] = (byte)(counter & 0xFF);
                counter >>= 8;
            }
            using HMAC hmac = algorithm == HashAlgorithmName.SHA256 ? new HMACSHA256(key)
                : algorithm == HashAlgorithmName.SHA512 ? new HMACSHA512(key)
                : new HMACSHA1(key);
            var hash = hmac.ComputeHash(counterBytes);
            var offset = hash[^1] & 0x0F;
            var binary = ((hash[offset] & 0x7F) << 24) | ((hash[offset + 1] & 0xFF) << 16) |
                         ((hash[offset + 2] & 0xFF) << 8) | (hash[offset + 3] & 0xFF);
            var mod = digits == 8 ? 100_000_000 : 1_000_000;
            return (binary % mod).ToString().PadLeft(digits, '0');
        }
        finally
        {
            CryptographicOperations.ZeroMemory(key);
        }
    }

    public static int SecondsRemaining(int periodSeconds = 30, long? epochSeconds = null)
    {
        var now = epochSeconds ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        var remaining = periodSeconds - (int)(now % periodSeconds);
        return remaining == 0 ? periodSeconds : remaining;
    }
}

/// <summary>
/// Vault email hierarchy, ported from Android VaultHierarchyBuilder:
/// EMAIL inboxes (parentId="") -> LOGIN sites -> TOKEN/TOTP extra fields;
/// extra fields may also hang directly off an inbox. The detach sentinel
/// "__locket_unassigned__" means deliberately unassigned.
/// </summary>
public static class VaultHierarchy
{
    public const string UnassignedParentId = "__locket_unassigned__";

    public static bool IsUnassignedParent(string parentId) =>
        parentId.Length == 0 || parentId == UnassignedParentId;

    private static readonly Regex EmailRegex = new(
        "^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+$",
        RegexOptions.Compiled);

    public static string NormalizeEmail(string raw) => raw.Trim().ToLowerInvariant();

    public static bool IsValidEmail(string raw)
    {
        var norm = NormalizeEmail(raw);
        return norm.Length is >= 5 and <= 254 && EmailRegex.IsMatch(norm);
    }

    public static string EmailDomain(string email)
    {
        var norm = NormalizeEmail(email);
        var at = norm.LastIndexOf('@');
        return at > 0 && at < norm.Length - 1 ? norm[(at + 1)..] : "";
    }

    /// <summary>Deterministic inbox id so two devices converge (Android deterministicEmailId).</summary>
    public static string DeterministicEmailId(string accountId, string normalizedEmail)
    {
        var digest = Crypto.Sha256Hex($"locket-vault-email|{accountId}|{NormalizeEmail(normalizedEmail)}");
        return "vmail_" + digest[..24];
    }

    public sealed record SiteGroup(SyncRecord Site, List<SyncRecord> ExtraFields);
    public sealed record InboxGroup(SyncRecord Email, List<SyncRecord> ExtraFields, List<SiteGroup> Sites)
    {
        public string DisplayEmail
        {
            get
            {
                var user = J.Str(Email.Payload, "usernameOrLabel");
                return user.Length > 0 ? user : J.Str(Email.Payload, "title");
            }
        }
    }

    public sealed record Hierarchy(List<InboxGroup> Inboxes, List<SyncRecord> Unassigned, List<SyncRecord> Trashed);

    private static string Kind(SyncRecord r) => J.Str(r.Payload, "itemKind");
    private static string Parent(SyncRecord r) => J.Str(r.Payload, "parentId");
    private static bool Fav(SyncRecord r) => J.Bool(r.Payload, "favorite");

    public static Hierarchy Build(IEnumerable<SyncRecord> items)
    {
        var nonDeleted = items.Where(r => !r.Deleted).ToList();
        var trashed = nonDeleted.Where(r => J.Bool(r.Payload, "trashed"))
            .OrderByDescending(r => J.LongOrNull(r.Payload, "trashedAt") ?? r.UpdatedAt).ToList();
        var active = nonDeleted.Where(r => !J.Bool(r.Payload, "trashed")).ToList();

        var emails = active.Where(r => Kind(r) == "EMAIL")
            .OrderByDescending(Fav)
            .ThenBy(r => NormalizeEmail(J.Str(r.Payload, "usernameOrLabel") is { Length: > 0 } u ? u : J.Str(r.Payload, "title")))
            .ToList();

        var childrenByParent = active
            .Where(r => Parent(r).Length > 0 && Kind(r) != "EMAIL")
            .GroupBy(Parent)
            .ToDictionary(g => g.Key, g => g.ToList());

        var placed = new HashSet<string>();
        var inboxes = new List<InboxGroup>();
        foreach (var email in emails)
        {
            placed.Add(email.Id);
            var direct = childrenByParent.GetValueOrDefault(email.Id) ?? new List<SyncRecord>();
            var sites = direct.Where(r => Kind(r) == "LOGIN")
                .OrderByDescending(Fav).ThenBy(r => Persian.SearchKey(J.Str(r.Payload, "title"))).ToList();
            var extras = direct.Where(r => Kind(r) != "LOGIN")
                .OrderByDescending(Fav).ThenBy(Kind)
                .ThenBy(r => Persian.SearchKey(J.Str(r.Payload, "title"))).ToList();
            extras.ForEach(r => placed.Add(r.Id));
            var siteGroups = new List<SiteGroup>();
            foreach (var site in sites)
            {
                placed.Add(site.Id);
                var siteChildren = (childrenByParent.GetValueOrDefault(site.Id) ?? new List<SyncRecord>())
                    .Where(r => Kind(r) != "LOGIN")
                    .OrderByDescending(Fav).ThenBy(Kind)
                    .ThenBy(r => Persian.SearchKey(J.Str(r.Payload, "title"))).ToList();
                siteChildren.ForEach(r => placed.Add(r.Id));
                siteGroups.Add(new SiteGroup(site, siteChildren));
            }
            inboxes.Add(new InboxGroup(email, extras, siteGroups));
        }

        var unassigned = active.Where(r => !placed.Contains(r.Id))
            .OrderByDescending(Fav).ThenBy(Kind)
            .ThenBy(r => Persian.SearchKey(J.Str(r.Payload, "title"))).ToList();
        return new Hierarchy(inboxes, unassigned, trashed);
    }

    public sealed record SimplifiedInbox(SyncRecord Email, List<SyncRecord> Fields)
    {
        public string DisplayEmail
        {
            get
            {
                var user = J.Str(Email.Payload, "usernameOrLabel");
                return user.Length > 0 ? user : J.Str(Email.Payload, "title");
            }
        }
    }

    public sealed record SimplifiedHierarchy(
        List<SimplifiedInbox> Inboxes,
        List<SyncRecord> Unassigned,
        List<SyncRecord> Trashed);

    /// <summary>
    /// Simplified email-first view mirroring Android: removes Linked Sites hierarchy
    /// while preserving any legacy LOGIN rows (and their children) as flat fields
    /// directly under their email so nothing is ever lost or hidden.
    /// </summary>
    public static SimplifiedHierarchy BuildSimplified(IEnumerable<SyncRecord> items)
    {
        var full = Build(items);
        var inboxes = full.Inboxes.Select(inbox =>
        {
            var flat = new List<SyncRecord>();
            flat.AddRange(inbox.ExtraFields);
            foreach (var site in inbox.Sites)
            {
                flat.Add(site.Site);
                flat.AddRange(site.ExtraFields);
            }
            var ordered = flat
                .OrderByDescending(Fav)
                .ThenBy(r => Kind(r) == "TOKEN" ? 0 : Kind(r) == "TOTP" ? 1 : 2)
                .ThenBy(r => Persian.SearchKey(J.Str(r.Payload, "title")))
                .ToList();
            return new SimplifiedInbox(inbox.Email, ordered);
        }).ToList();
        return new SimplifiedHierarchy(inboxes, full.Unassigned, full.Trashed);
    }

    /// <summary>Formats an entire email vault entry (email + password + all fields) for Copy All.</summary>
    public static string FormatCopyAll(
        SimplifiedInbox inbox,
        Func<SyncRecord, (string? Secret, string? Notes, string? TotpMetaJson)> decrypt)
    {
        var sb = new System.Text.StringBuilder();
        sb.AppendLine($"ایمیل: {inbox.DisplayEmail}");
        var (emailSecret, emailNotes, _) = decrypt(inbox.Email);
        if (!string.IsNullOrEmpty(emailSecret))
            sb.AppendLine($"رمز عبور: {emailSecret}");
        if (!string.IsNullOrWhiteSpace(emailNotes))
            sb.AppendLine($"یادداشت: {emailNotes}");
        foreach (var field in inbox.Fields)
        {
            var label = J.Str(field.Payload, "title");
            if (label.Length == 0) label = J.Str(field.Payload, "usernameOrLabel", KindFa(Kind(field)));
            var (secret, notes, metaJson) = decrypt(field);
            if (Kind(field) == "TOTP" && !string.IsNullOrEmpty(secret))
            {
                var meta = !string.IsNullOrEmpty(metaJson) ? J.ParseObject(metaJson) : new System.Text.Json.Nodes.JsonObject();
                var alg = Totp.AlgorithmFromString(J.Str(meta, "algorithm"));
                var code = alg is null ? null : Totp.GenerateCode(secret, alg.Value, J.Int(meta, "digits", 6), J.Int(meta, "period", 30));
                sb.AppendLine($"{label} (TOTP): {code ?? secret}");
            }
            else if (!string.IsNullOrEmpty(secret))
            {
                var userHint = J.Str(field.Payload, "usernameOrLabel");
                if (userHint.Length > 0 && userHint != label)
                    sb.AppendLine($"{label} ({userHint}): {secret}");
                else
                    sb.AppendLine($"{label}: {secret}");
            }
            if (!string.IsNullOrWhiteSpace(notes))
                sb.AppendLine($"  یادداشت {label}: {notes}");
        }
        return sb.ToString().TrimEnd();
    }

    public static string KindFa(string kind) => kind switch
    {
        "EMAIL" => "ایمیل",
        "LOGIN" => "ورود قدیمی",
        "TOTP" => "کد یک‌بارمصرف",
        "TOKEN" => "توکن / فیلد امن",
        _ => "مورد امن"
    };
}
