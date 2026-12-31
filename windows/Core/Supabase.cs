using System.Net;
using System.Text;
using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>
/// Supabase config copied from Android SupabaseConfig.kt (dedicated "Locket Kotlin"
/// project). Only the public anon/publishable key — RLS + device-bound sessions
/// enforce access; never a service_role key.
/// </summary>
public static class SupabaseConfig
{
    public const string ProjectUrl = "https://mthlcoisnwacsefgemwv.supabase.co";
    public const string PublishableAnonKey =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Im10aGxjb2lzbndhY3NlZmdlbXd2Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTg0NDkxNzksImV4cCI6MjExNDAyNTE3OX0.xc4q62hZh9tvv-GrLStpawrRGqvULt9hcpHiXIEPvYI";
}

public sealed class SupabaseException(string messageFa, int status = 0, string rawBody = "")
    : Exception(messageFa)
{
    public int Status { get; } = status;
    public string RawBody { get; } = rawBody;
    public bool IsWrongCredentials => Message.Contains("ایمیل یا رمز عبور");
    public bool IsUnauthorized => Status is 401 or 403;
    public bool IsDeviceRevoked => RawBody.ToLowerInvariant().Contains("device_revoked");
    public bool IsOffline => Status == 0;
    public bool IsRateLimited => Status == 429;
}

public sealed record AccountProfile(string Id, string Email, string DisplayName, string Role);

public sealed record DeviceSession(
    string Id,
    string AccountId,
    string DeviceName,
    string Platform,
    long FirstSeenAt,
    long LastSeenAt,
    long? RevokedAt,
    bool IsCurrent);

public sealed record DeviceSessionClassification(
    HashSet<string> StaleIds,
    HashSet<string> DuplicateIds)
{
    public HashSet<string> CleanupTargetIds => StaleIds.Concat(DuplicateIds).ToHashSet(StringComparer.Ordinal);
    public bool HasCleanupTargets => StaleIds.Count > 0 || DuplicateIds.Count > 0;
}

public static class DeviceSessionCleanup
{
    public const int DefaultStaleDays = 30;
    private const long DayMs = 86_400_000L;

    public static string NormalizedKey(DeviceSession d)
    {
        var name = string.Join(" ", d.DeviceName.Trim().Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
        return $"{d.Platform.Trim().ToLowerInvariant()}|{name.ToLowerInvariant()}";
    }

    public static DeviceSessionClassification Classify(
        IEnumerable<DeviceSession> devices, long nowMs, int staleDays = DefaultStaleDays)
    {
        var active = devices.Where(d => d.RevokedAt is null).ToList();
        var thresholdMs = Math.Max(1, staleDays) * DayMs;
        var stale = active
            .Where(d => !d.IsCurrent && d.LastSeenAt > 0 && nowMs - d.LastSeenAt >= thresholdMs)
            .Select(d => d.Id)
            .ToHashSet(StringComparer.Ordinal);
        var dupes = new HashSet<string>(StringComparer.Ordinal);
        foreach (var group in active.GroupBy(NormalizedKey))
        {
            var members = group.ToList();
            if (members.Count <= 1) continue;
            var keeper = members
                .OrderByDescending(d => d.IsCurrent)
                .ThenByDescending(d => d.LastSeenAt)
                .ThenByDescending(d => d.FirstSeenAt)
                .ThenByDescending(d => d.Id, StringComparer.Ordinal)
                .First();
            foreach (var s in members)
                if (s.Id != keeper.Id && !s.IsCurrent) dupes.Add(s.Id);
        }
        return new DeviceSessionClassification(stale, dupes);
    }
}

public enum PushOutcome { Accepted, Superseded, RetryableFailure, PermanentFailure }
public sealed record PushRowResult(Envelope Envelope, PushOutcome Outcome, Envelope? Stored, string? ErrorFa);

/// <summary>
/// Supabase Auth + PostgREST client, ported from Android SupabaseBackend.
/// Sign-in derives the domain-separated auth secret (PBKDF2 UTF-8, 120k) with
/// transparent legacy raw-password fallback + migration, registers this device
/// with platform "windows", then unwraps the DEK from key_wraps (wrap secret,
/// legacy raw-password fallback). The DEK never leaves the device unwrapped.
/// </summary>
public sealed class SupabaseClient
{
    private const int MaxBodyBytes = 16 * 1024 * 1024;
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(30) };
    private readonly SemaphoreSlim _mutex = new(1, 1);

    public SupabaseSession? Session { get; set; }
    /// <summary>Called whenever the session changes so the caller can persist it (encrypted store).</summary>
    public Action? OnSessionChanged { get; set; }

    private sealed record HttpOutcome(int Status, string Body);

    private async Task<HttpOutcome> RawRequest(string method, string path, JsonNode? body,
        string? accessToken, string? prefer = null)
    {
        using var req = new HttpRequestMessage(new HttpMethod(method),
            SupabaseConfig.ProjectUrl.TrimEnd('/') + path);
        req.Headers.TryAddWithoutValidation("apikey", SupabaseConfig.PublishableAnonKey);
        req.Headers.TryAddWithoutValidation("Authorization",
            "Bearer " + (accessToken ?? SupabaseConfig.PublishableAnonKey));
        req.Headers.TryAddWithoutValidation("Accept", "application/json");
        if (prefer is not null) req.Headers.TryAddWithoutValidation("Prefer", prefer);
        if (body is not null)
            req.Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json");
        HttpResponseMessage res;
        try
        {
            res = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException)
        {
            throw new SupabaseException("اتصال اینترنت برقرار نیست.", 0);
        }
        using (res)
        {
            var bytes = await res.Content.ReadAsByteArrayAsync();
            if (bytes.Length > MaxBodyBytes)
                throw new SupabaseException("پاسخ سرور بیش از حد بزرگ بود.", (int)res.StatusCode);
            var text = Encoding.UTF8.GetString(bytes);
            if (res.IsSuccessStatusCode) return new HttpOutcome((int)res.StatusCode, text);
            throw new SupabaseException(MapHttpError((int)res.StatusCode, text), (int)res.StatusCode, text);
        }
    }

    /// <summary>Maps GoTrue/PostgREST errors to honest Persian messages. Never echoes secrets.</summary>
    internal static string MapHttpError(int status, string body)
    {
        var text = body.ToLowerInvariant();
        if (status == 429) return "درخواست‌های زیادی ارسال شده است؛ کمی صبر کنید.";
        if (text.Contains("invite_required")) return "برای ثبت‌نام کد دعوت معتبر لازم است.";
        if (text.Contains("device_revoked")) return "این دستگاه از حساب حذف شده است.";
        if (text.Contains("admin_required")) return "این کار فقط برای مدیر اصلی مجاز است.";
        if (text.Contains("already_registered") || text.Contains("user already registered") ||
            text.Contains("already been registered")) return "این ایمیل قبلاً ثبت شده است.";
        if (text.Contains("invalid login credentials") || text.Contains("invalid_credentials"))
            return "ایمیل یا رمز عبور نادرست است.";
        if (text.Contains("email not confirmed")) return "ایمیل این حساب هنوز تأیید نشده است.";
        if (text.Contains("stale_version") || text.Contains("sync_record_rollback"))
            return "نسخه جدیدتری از این رکورد روی سرور هست.";
        if (text.Contains("sync_quota_exceeded") || text.Contains("device_quota_exceeded"))
            return "سقف ذخیره‌سازی سرور برای این حساب پر شده است.";
        if (text.Contains("sync_record_stamp")) return "زمان دستگاه با سرور همخوان نیست (خطای ساعت).";
        if (text.Contains("sync_records_record_type_check") || text.Contains("23514") || text.Contains("record_type"))
            return "نوع رکورد در طرح‌واره سرور پشتیبانی نمی‌شود.";
        if (status is 401 or 403) return "نشست شما معتبر نیست؛ دوباره وارد شوید.";
        if (status >= 500) return "سرور در دسترس نیست؛ بعداً تلاش کنید.";
        return $"درخواست به سرور ناموفق بود (کد {Persian.ToPersianDigits(status.ToString())}).";
    }

    private SupabaseSession AdoptAuthResponse(string body, string fallbackEmail)
    {
        var o = J.ParseObject(body);
        var access = J.Str(o, "access_token");
        var refresh = J.Str(o, "refresh_token");
        var user = o["user"] as JsonObject;
        var uid = user is null ? "" : J.Str(user, "id");
        if (access.Length == 0 || refresh.Length == 0 || uid.Length == 0)
            throw new SupabaseException("پاسخ ورود سرور ناقص بود.");
        var expiresIn = J.Long(o, "expires_in", 3600);
        var session = new SupabaseSession
        {
            AccessToken = access,
            RefreshToken = refresh,
            ExpiresAtSec = DateTimeOffset.UtcNow.ToUnixTimeSeconds() + expiresIn,
            AccountId = uid,
            DeviceId = Session?.AccountId == uid ? Session.DeviceId : null,
            Email = user is not null && J.Str(user, "email").Length > 0 ? J.Str(user, "email") : fallbackEmail
        };
        Session = session;
        OnSessionChanged?.Invoke();
        return session;
    }

    private async Task<SupabaseSession> EnsureSession(string? accountId = null)
    {
        var s = Session ?? throw new SupabaseException("نشست شما معتبر نیست؛ دوباره وارد شوید.", 401);
        if (accountId is not null && s.AccountId != accountId)
            throw new SupabaseException("نشست شما معتبر نیست؛ دوباره وارد شوید.", 401);
        var nowSec = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        if (s.ExpiresAtSec > nowSec + 60) return s;
        try
        {
            var res = await RawRequest("POST", "/auth/v1/token?grant_type=refresh_token",
                new JsonObject { ["refresh_token"] = s.RefreshToken }, null);
            return AdoptAuthResponse(res.Body, s.Email);
        }
        catch (SupabaseException e) when (e.IsUnauthorized || e.IsWrongCredentials)
        {
            Session = null;
            OnSessionChanged?.Invoke();
            throw new SupabaseException("نشست شما منقضی شده است؛ دوباره وارد شوید.", 401);
        }
    }

    private static string Enc(string value) => Uri.EscapeDataString(value);

    private async Task<AccountProfile> FetchProfile(SupabaseSession s)
    {
        var res = await RawRequest("GET", $"/rest/v1/profiles?id=eq.{Enc(s.AccountId)}&select=*", null, s.AccessToken);
        var arr = JsonNode.Parse(res.Body) as JsonArray;
        if (arr is null || arr.Count == 0 || arr[0] is not JsonObject o)
            throw new SupabaseException("حساب کاربری روی سرور پیدا نشد.");
        return new AccountProfile(
            J.Str(o, "id"), J.Str(o, "email"), J.Str(o, "display_name"),
            J.Str(o, "role") == "main_admin" ? "MAIN_ADMIN" : "MEMBER");
    }

    private sealed record KeyBundle(WrappedKey PasswordWrap, int KeyVersion);

    private async Task<KeyBundle> FetchKeyWraps(SupabaseSession s)
    {
        var res = await RawRequest("GET", $"/rest/v1/key_wraps?account_id=eq.{Enc(s.AccountId)}&select=*", null, s.AccessToken);
        var arr = JsonNode.Parse(res.Body) as JsonArray;
        if (arr is null || arr.Count != 1 || arr[0] is not JsonObject o)
            throw new SupabaseException("کلید رمزنگاری حساب روی سرور پیدا نشد.");
        return new KeyBundle(new WrappedKey(
            J.Str(o, "password_wrapped_dek"),
            J.Str(o, "password_wrap_iv"),
            J.Str(o, "password_kdf_salt"),
            J.Int(o, "password_kdf_iterations")), J.Int(o, "key_version", 1));
    }

    /// <summary>Registers this Windows device (platform "windows", allowed by the schema check).</summary>
    private async Task<string> RegisterDevice(SupabaseSession s, string deviceName)
    {
        var parameters = new JsonObject
        {
            ["p_device_name"] = deviceName.Length > 0 ? deviceName : "رایانه ویندوزی",
            ["p_platform"] = "windows"
        };
        var res = await RawRequest("POST", "/rest/v1/rpc/register_device", parameters, s.AccessToken);
        var o = J.ParseObject(res.Body);
        var deviceId = J.Str(o, "id");
        if (deviceId.Length == 0) throw new SupabaseException("ثبت دستگاه روی سرور ناموفق بود.");
        s.DeviceId = deviceId;
        OnSessionChanged?.Invoke();
        return deviceId;
    }

    private async Task<bool> KeyWrapPatchConfirmed(SupabaseSession s, JsonObject patch)
    {
        try
        {
            var res = await RawRequest("PATCH",
                $"/rest/v1/key_wraps?account_id=eq.{Enc(s.AccountId)}", patch, s.AccessToken,
                prefer: "return=representation");
            var arr = JsonNode.Parse(res.Body) as JsonArray;
            return arr is { Count: 1 } && arr[0] is JsonObject row &&
                   J.Str(row, "account_id") == s.AccountId;
        }
        catch
        {
            return false;
        }
    }

    public sealed record SignInResult(AccountProfile Profile, string DeviceId, byte[] Dek);

    /// <summary>
    /// Sign-in with the same semantics as Android: derived auth secret first,
    /// legacy raw-password fallback, register_device (windows), profile,
    /// key_wraps unwrap (wrap secret, legacy fallback), and safe legacy
    /// migration with rollback when a legacy path was used.
    /// </summary>
    public async Task<SignInResult> SignInAsync(string email, string password, string deviceName)
    {
        await _mutex.WaitAsync();
        try
        {
            var cleanEmail = email.Trim().ToLowerInvariant();
            var authSecret = Crypto.DeriveAuthSecret(password, cleanEmail);
            var wrapSecret = Crypto.DeriveDekWrappingSecret(password);
            var usedLegacyAuth = false;
            SupabaseSession s;
            try
            {
                var grant = await RawRequest("POST", "/auth/v1/token?grant_type=password",
                    new JsonObject { ["email"] = cleanEmail, ["password"] = authSecret }, null);
                s = AdoptAuthResponse(grant.Body, cleanEmail);
            }
            catch (SupabaseException e) when (e.IsWrongCredentials)
            {
                var legacy = await RawRequest("POST", "/auth/v1/token?grant_type=password",
                    new JsonObject { ["email"] = cleanEmail, ["password"] = password }, null);
                usedLegacyAuth = true;
                s = AdoptAuthResponse(legacy.Body, cleanEmail);
            }
            var deviceId = await RegisterDevice(s, deviceName);
            var profile = await FetchProfile(s);
            var bundle = await FetchKeyWraps(s);

            var usedLegacyWrap = false;
            byte[]? dek;
            if (usedLegacyAuth)
            {
                dek = Crypto.UnwrapWithSecret(bundle.PasswordWrap, password);
                if (dek is not null) usedLegacyWrap = true;
                else dek = Crypto.UnwrapWithSecret(bundle.PasswordWrap, wrapSecret);
            }
            else
            {
                dek = Crypto.UnwrapWithSecret(bundle.PasswordWrap, wrapSecret);
                if (dek is null)
                {
                    dek = Crypto.UnwrapWithSecret(bundle.PasswordWrap, password);
                    if (dek is not null) usedLegacyWrap = true;
                }
            }
            if (dek is null)
                throw new SupabaseException("رمزگشایی کلید حساب ناموفق بود؛ رمز عبور را بررسی کنید.");

            if (usedLegacyAuth || usedLegacyWrap)
            {
                var nextVersion = bundle.KeyVersion;
                var wrapUpdated = false;
                if (usedLegacyWrap)
                {
                    var upgraded = Crypto.WrapWithSecret(dek, wrapSecret);
                    var patch = new JsonObject
                    {
                        ["password_wrapped_dek"] = upgraded.WrappedBase64,
                        ["password_kdf_salt"] = upgraded.SaltBase64,
                        ["password_kdf_iterations"] = upgraded.Iterations,
                        ["password_wrap_iv"] = upgraded.IvBase64,
                        ["key_version"] = bundle.KeyVersion + 1
                    };
                    if (await KeyWrapPatchConfirmed(s, patch))
                    {
                        wrapUpdated = true;
                        nextVersion = bundle.KeyVersion + 1;
                    }
                }
                if (usedLegacyAuth && (!usedLegacyWrap || wrapUpdated))
                {
                    try
                    {
                        await RawRequest("PUT", "/auth/v1/user",
                            new JsonObject { ["password"] = authSecret }, s.AccessToken);
                    }
                    catch
                    {
                        if (wrapUpdated)
                        {
                            var rollback = new JsonObject
                            {
                                ["password_wrapped_dek"] = bundle.PasswordWrap.WrappedBase64,
                                ["password_kdf_salt"] = bundle.PasswordWrap.SaltBase64,
                                ["password_kdf_iterations"] = bundle.PasswordWrap.Iterations,
                                ["password_wrap_iv"] = bundle.PasswordWrap.IvBase64,
                                ["key_version"] = nextVersion + 1
                            };
                            await KeyWrapPatchConfirmed(s, rollback);
                        }
                    }
                }
            }
            return new SignInResult(profile, deviceId, dek);
        }
        finally
        {
            _mutex.Release();
        }
    }

    public async Task SignOutAsync()
    {
        await _mutex.WaitAsync();
        try
        {
            var s = Session;
            if (s is not null)
            {
                try
                {
                    await RawRequest("POST", "/auth/v1/logout?scope=local", new JsonObject(), s.AccessToken);
                }
                catch { /* local sign-out proceeds regardless */ }
                Session = null;
                OnSessionChanged?.Invoke();
            }
        }
        finally
        {
            _mutex.Release();
        }
    }

    // ------------------------------------------------------------------ sync

    private static JsonObject EnvelopeToJson(Envelope env, string? originDeviceId)
    {
        var o = new JsonObject
        {
            ["account_id"] = env.AccountId,
            ["record_type"] = env.RecordType,
            ["record_id"] = env.RecordId,
            ["ciphertext"] = env.CiphertextBase64,
            ["iv"] = env.IvBase64,
            ["version"] = env.Version,
            ["updated_at"] = env.UpdatedAt,
            ["deleted"] = env.Deleted
        };
        if (originDeviceId is not null) o["origin_device_id"] = originDeviceId;
        return o;
    }

    private static Envelope EnvelopeFromJson(JsonObject o) => new(
        J.Str(o, "account_id"), J.Str(o, "record_type"), J.Str(o, "record_id"),
        J.Str(o, "ciphertext"), J.Str(o, "iv"),
        J.Long(o, "version", 1), J.Long(o, "updated_at"), J.Bool(o, "deleted"),
        J.Str(o, "origin_device_id"), J.Long(o, "server_seq"));

    private static bool IsUuid(string value) => Guid.TryParse(value, out _);

    internal static PushOutcome ClassifyPushFailure(SupabaseException e)
    {
        var text = e.RawBody.ToLowerInvariant();
        if (text.Contains("stale_version") || text.Contains("sync_record_rollback"))
            return PushOutcome.Superseded;
        if (e.IsDeviceRevoked || e.IsUnauthorized || e.IsOffline || e.IsRateLimited ||
            e.Status >= 500)
            return PushOutcome.RetryableFailure;
        return PushOutcome.PermanentFailure;
    }

    /// <summary>Batch upsert; on a row-level rejection retries row-by-row with typed outcomes (Android C-02).</summary>
    public async Task<List<PushRowResult>> PushBatchTypedAsync(
        string accountId, string deviceId, List<Envelope> envelopes)
    {
        if (envelopes.Count == 0) return new List<PushRowResult>();
        await _mutex.WaitAsync();
        try
        {
            var s = await EnsureSession(accountId);
            var origin = IsUuid(deviceId) ? deviceId : s.DeviceId;
            var mine = envelopes.Where(e => e.AccountId == accountId).ToList();
            var payload = new JsonArray(mine.Select(e => (JsonNode)EnvelopeToJson(e, origin)).ToArray());
            try
            {
                var res = await RawRequest("POST",
                    "/rest/v1/sync_records?on_conflict=account_id,record_type,record_id",
                    payload, s.AccessToken, prefer: "resolution=merge-duplicates,return=representation");
                var arr = JsonNode.Parse(res.Body) as JsonArray ?? new JsonArray();
                var storedByKey = new Dictionary<string, Envelope>();
                foreach (var node in arr)
                    if (node is JsonObject o)
                    {
                        var env = EnvelopeFromJson(o);
                        storedByKey[$"{env.AccountId}|{env.RecordType}|{env.RecordId}"] = env;
                    }
                return mine.Select(env =>
                {
                    var stored = storedByKey.GetValueOrDefault($"{env.AccountId}|{env.RecordType}|{env.RecordId}");
                    return stored is not null
                        ? new PushRowResult(env, PushOutcome.Accepted, stored, null)
                        : new PushRowResult(env, PushOutcome.RetryableFailure, null, "سرور در دسترس نیست؛ بعداً تلاش کنید.");
                }).ToList();
            }
            catch (SupabaseException batchError)
            {
                if (batchError.IsDeviceRevoked || batchError.IsUnauthorized || batchError.IsOffline ||
                    batchError.IsRateLimited || batchError.Status >= 500)
                    throw;
                var results = new List<PushRowResult>();
                foreach (var env in mine)
                {
                    var single = new JsonArray { EnvelopeToJson(env, origin) };
                    try
                    {
                        var res = await RawRequest("POST",
                            "/rest/v1/sync_records?on_conflict=account_id,record_type,record_id",
                            single, s.AccessToken, prefer: "resolution=merge-duplicates,return=representation");
                        var arr = JsonNode.Parse(res.Body) as JsonArray;
                        var stored = arr is { Count: > 0 } && arr[0] is JsonObject o
                            ? EnvelopeFromJson(o) : env;
                        results.Add(new PushRowResult(env, PushOutcome.Accepted, stored, null));
                    }
                    catch (SupabaseException rowError)
                    {
                        var outcome = ClassifyPushFailure(rowError);
                        results.Add(new PushRowResult(env, outcome, null,
                            outcome == PushOutcome.Superseded
                                ? "نسخه جدیدتری از این رکورد روی سرور وجود دارد."
                                : rowError.Message));
                        if (outcome == PushOutcome.RetryableFailure &&
                            (rowError.IsDeviceRevoked || rowError.IsUnauthorized ||
                             rowError.IsOffline || rowError.IsRateLimited))
                            break;
                    }
                }
                return results;
            }
        }
        finally
        {
            _mutex.Release();
        }
    }

    /// <summary>Monotonic server_seq cursor pull (Android pullSinceSeq).</summary>
    public async Task<List<Envelope>> PullSinceSeqAsync(string accountId, long sinceSeq, int limit = 25)
    {
        await _mutex.WaitAsync();
        try
        {
            var s = await EnsureSession(accountId);
            var bounded = Math.Clamp(limit, 1, 500);
            var path = $"/rest/v1/sync_records?account_id=eq.{Enc(accountId)}" +
                       $"&server_seq=gt.{sinceSeq}&order=server_seq.asc&limit={bounded}&select=*";
            var res = await RawRequest("GET", path, null, s.AccessToken);
            var arr = JsonNode.Parse(res.Body) as JsonArray ?? new JsonArray();
            return arr.OfType<JsonObject>().Select(EnvelopeFromJson).ToList();
        }
        finally
        {
            _mutex.Release();
        }
    }

    // --------------------------------------------------------- device sessions

    private static long? ParseTimestampMs(JsonObject o, string key)
    {
        if (!o.TryGetPropertyValue(key, out var node) || node is null) return null;
        if (node is JsonValue v)
        {
            if (v.TryGetValue<long>(out var l)) return l;
            if (v.TryGetValue<string>(out var s))
            {
                if (long.TryParse(s, out var parsed)) return parsed;
                if (DateTimeOffset.TryParse(s, out var dto)) return dto.ToUnixTimeMilliseconds();
            }
        }
        return null;
    }

    public async Task<List<DeviceSession>> ListDevicesAsync(string accountId, string currentDeviceId)
    {
        await _mutex.WaitAsync();
        try
        {
            var s = await EnsureSession(accountId);
            var path = $"/rest/v1/devices?account_id=eq.{Enc(accountId)}&order=last_seen_at.desc&select=*";
            var res = await RawRequest("GET", path, null, s.AccessToken);
            var arr = JsonNode.Parse(res.Body) as JsonArray ?? new JsonArray();
            var list = new List<DeviceSession>();
            foreach (var o in arr.OfType<JsonObject>())
            {
                var id = J.Str(o, "id");
                if (id.Length == 0) continue;
                var lastSeen = ParseTimestampMs(o, "last_seen_at") ?? 0;
                var firstSeen = ParseTimestampMs(o, "created_at") ?? ParseTimestampMs(o, "first_seen_at") ?? lastSeen;
                var revokedAt = ParseTimestampMs(o, "revoked_at");
                list.Add(new DeviceSession(
                    id, accountId,
                    J.Str(o, "device_name", "دستگاه"),
                    J.Str(o, "platform", "android"),
                    firstSeen, lastSeen, revokedAt,
                    id == currentDeviceId));
            }
            return list;
        }
        finally
        {
            _mutex.Release();
        }
    }

    public async Task RenameDeviceAsync(string accountId, string deviceId, string newName)
    {
        var clean = newName.Trim();
        if (clean.Length == 0) throw new SupabaseException("نام دستگاه نمی‌تواند خالی باشد.");
        await _mutex.WaitAsync();
        try
        {
            var s = await EnsureSession(accountId);
            await RawRequest("POST", "/rest/v1/rpc/rename_device",
                new JsonObject { ["p_device_id"] = deviceId, ["p_new_name"] = clean }, s.AccessToken);
        }
        finally
        {
            _mutex.Release();
        }
    }

    public async Task RevokeDeviceAsync(string accountId, string deviceId)
    {
        await _mutex.WaitAsync();
        try
        {
            var s = await EnsureSession(accountId);
            await RawRequest("POST", "/rest/v1/rpc/revoke_device",
                new JsonObject { ["p_device_id"] = deviceId }, s.AccessToken);
        }
        finally
        {
            _mutex.Release();
        }
    }

    public async Task SignOutEverywhereAsync(string accountId, string? keepDeviceId)
    {
        await _mutex.WaitAsync();
        try
        {
            var s = await EnsureSession(accountId);
            var p = new JsonObject();
            if (!string.IsNullOrEmpty(keepDeviceId)) p["p_keep_device_id"] = keepDeviceId;
            await RawRequest("POST", "/rest/v1/rpc/sign_out_everywhere", p, s.AccessToken);
        }
        finally
        {
            _mutex.Release();
        }
    }
}
