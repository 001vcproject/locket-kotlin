using System.Security.Cryptography;
using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>
/// Application state and domain mutations. Every mutation bumps version +
/// updatedAt, writes the record and its encrypted outbox envelope, and persists
/// the encrypted store in one atomic file write (the Windows counterpart of
/// Android's atomic data+outbox Room transaction), then schedules a debounced sync.
/// </summary>
public sealed class AppController
{
    public LocalStore Store { get; private set; } = new();
    public SupabaseClient Client { get; } = new();
    public SyncEngine? Sync { get; private set; }
    public byte[]? Dek { get; private set; }
    private byte[]? _dbk;
    private Timer? _syncTimer;
    private Timer? _autoSyncTimer;
    private Timer? _ratesTimer;

    public List<DeviceSession> Devices { get; private set; } = new();
    public string? LastDevicesError { get; private set; }

    public bool IsUnlocked => Dek is not null && Sync is not null;
    public event Action? DataChanged;
    public event Action? SyncStatusChanged;

    public static long NowMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    private void WireClient()
    {
        Client.Session = Store.Session;
        Client.OnSessionChanged = () =>
        {
            Store.Session = Client.Session;
            if (_dbk is not null && IsUnlocked) Store.Save(_dbk);
        };
    }

    /// <summary>First sign-in (or re-sign-in after sign-out): Supabase auth -> DEK, then PIN setup.</summary>
    public async Task<(string AccountId, string Email, string DisplayName, string DeviceId, byte[] Dek)>
        SignInAsync(string email, string password)
    {
        var deviceName = Environment.MachineName.Length > 0
            ? $"رایانه {Environment.MachineName}" : "رایانه ویندوزی";
        var result = await Client.SignInAsync(email, password, deviceName);
        return (result.Profile.Id, result.Profile.Email, result.Profile.DisplayName,
            result.DeviceId, result.Dek);
    }

    /// <summary>
    /// Completes setup after sign-in + PIN choice: creates (or reuses, when the same
    /// account signs back in) the encrypted store, wraps {dek,dbk} under the PIN,
    /// seeds default categories if none exist, then pulls everything via sync.
    /// </summary>
    public async Task CompleteSetupAsync(string accountId, string email, string displayName,
        string deviceId, byte[] dek, string pin)
    {
        byte[] dbk;
        LocalStore store;
        var existingBundle = PinBundle.Load();
        if (existingBundle is not null && existingBundle.AccountId == accountId &&
            existingBundle.TryUnlock(pin, out _, out var existingDbk) == PinBundle.UnlockResult.Ok &&
            existingDbk is not null && LocalStore.Load(existingDbk) is { } existingStore &&
            existingStore.AccountId == accountId)
        {
            dbk = existingDbk;
            store = existingStore;
        }
        else
        {
            dbk = Crypto.GenerateDek();
            store = new LocalStore();
        }
        store.AccountId = accountId;
        store.Email = email;
        store.DisplayName = displayName;
        store.DeviceId = deviceId;
        store.Session = Client.Session;
        Store = store;
        Dek = dek;
        _dbk = dbk;
        WireClient();
        var bundle = new PinBundle
        {
            AccountId = accountId,
            Email = email,
            DisplayName = displayName,
            DeviceId = deviceId
        };
        bundle.StoreKeys(pin, dek, dbk);
        Sync = new SyncEngine(Store, Client, Dek, _dbk);
        Sync.StatusChanged += () => SyncStatusChanged?.Invoke();
        Store.Save(_dbk);
        await Sync.SyncOnceAsync();
        EnsureDefaultCategories();
        DataChanged?.Invoke();
        _ = RefreshRatesAsync();
    }

    /// <summary>PIN unlock of an existing installation. Returns an error message or null.</summary>
    public string? UnlockWithPin(string pin)
    {
        var bundle = PinBundle.Load();
        if (bundle is null) return "حسابی روی این رایانه ثبت نشده است.";
        var result = bundle.TryUnlock(pin, out var dek, out var dbk);
        switch (result)
        {
            case PinBundle.UnlockResult.LockedOut:
                var remainSec = (int)Math.Ceiling(bundle.RemainingLockoutMs(NowMs()) / 1000.0);
                return $"به‌دلیل تلاش‌های ناموفق، {Persian.ToPersianDigits(remainSec.ToString())} ثانیه صبر کنید.";
            case PinBundle.UnlockResult.WrongPin:
                return "پین نادرست است.";
            case PinBundle.UnlockResult.NoBundle:
                return "کلید قفل روی این رایانه خوانا نیست؛ دوباره وارد حساب شوید.";
        }
        var store = LocalStore.Load(dbk!);
        if (store is null || store.AccountId != bundle.AccountId)
            return "داده محلی خوانا نیست؛ دوباره وارد حساب شوید.";
        Store = store;
        Dek = dek;
        _dbk = dbk;
        WireClient();
        Sync = new SyncEngine(Store, Client, Dek!, _dbk!);
        Sync.StatusChanged += () => SyncStatusChanged?.Invoke();
        Sync.RefreshStatus();
        DataChanged?.Invoke();
        ScheduleSync(800);
        _ = RefreshRatesAsync();
        return null;
    }

    /// <summary>Locks: zeroizes keys in memory; data stays encrypted on disk.</summary>
    public void Lock()
    {
        if (Dek is not null) CryptographicOperations.ZeroMemory(Dek);
        if (_dbk is not null) CryptographicOperations.ZeroMemory(_dbk);
        Dek = null;
        _dbk = null;
        Sync = null;
        _syncTimer?.Dispose();
        _syncTimer = null;
        _autoSyncTimer?.Dispose();
        _autoSyncTimer = null;
    }

    /// <summary>Sign out: server logout (best effort) + wipe local bundle and store.</summary>
    public async Task SignOutAsync()
    {
        try { await Client.SignOutAsync(); } catch { /* wipe proceeds */ }
        Lock();
        PinBundle.Delete();
        LocalStore.Delete();
        Store = new LocalStore();
        DataChanged?.Invoke();
    }

    /// <summary>Persists local-only settings (hide amounts, auto-lock) into the encrypted store.</summary>
    public void SaveSettings()
    {
        if (_dbk is not null && IsUnlocked) Store.Save(_dbk);
    }

    public void ChangePin(string newPin)
    {
        if (Dek is null || _dbk is null) return;
        var bundle = PinBundle.Load() ?? new PinBundle();
        bundle.AccountId = Store.AccountId;
        bundle.Email = Store.Email;
        bundle.DisplayName = Store.DisplayName;
        bundle.DeviceId = Store.DeviceId;
        bundle.StoreKeys(newPin, Dek, _dbk);
    }

    // ------------------------------------------------------------ mutations

    /// <summary>Applies a local edit: version+1, updatedAt=now, record+outbox+store, debounced sync.</summary>
    public SyncRecord Mutate(SyncRecord record, bool tombstone = false)
    {
        var now = NowMs();
        var existing = Store.Find(record.Type, record.Id);
        record.Version = (existing?.Version ?? record.Version) + (existing is null && record.Version > 0 ? 0 : 1);
        if (existing is null && record.Version == 0) record.Version = 1;
        record.UpdatedAt = now;
        record.Deleted = tombstone || record.Deleted;
        record.OriginDeviceId = Store.DeviceId;
        record.Payload["id"] = record.Id;
        record.Payload["version"] = record.Version;
        record.Payload["updatedAt"] = record.UpdatedAt;
        record.Payload["deleted"] = record.Deleted;
        Store.Records[record.Key] = record;
        Sync?.Enqueue(record);
        if (_dbk is not null) Store.Save(_dbk);
        DataChanged?.Invoke();
        ScheduleSync(1500);
        return record;
    }

    public SyncRecord NewRecord(string type, JsonObject payload, string? id = null) => new()
    {
        Type = type,
        Id = id ?? Guid.NewGuid().ToString(),
        Version = 0,
        Payload = payload
    };

    private void EnsureDefaultCategories()
    {
        if (Store.ActiveOfType(RecordTypes.Category).Any()) return;
        var now = NowMs();
        foreach (var category in Categories.CreateDefaults(Store.AccountId, now))
        {
            Store.Records[category.Key] = category;
            Sync?.Enqueue(category);
        }
        if (_dbk is not null) Store.Save(_dbk);
        ScheduleSync(1500);
    }

    public void ScheduleSync(int delayMs = 1500)
    {
        if (Sync is null) return;
        _syncTimer?.Dispose();
        _syncTimer = new Timer(async _ =>
        {
            if (Sync is null) return;
            await Sync.SyncOnceAsync();
            DataChanged?.Invoke();
        }, null, delayMs, Timeout.Infinite);
    }

    public async Task<SyncCycleResult?> SyncNowAsync()
    {
        if (Sync is null) return null;
        var result = await Sync.SyncOnceAsync();
        DataChanged?.Invoke();
        return result;
    }

    // ------------------------------------------------------------ rates

    public async Task RefreshRatesAsync()
    {
        var rates = await Tgju.FetchRatesAsync();
        if (rates is null || rates.Count == 0) return;
        foreach (var rate in rates) Store.Rates[rate.AssetKey] = rate;
        if (_dbk is not null && IsUnlocked) Store.Save(_dbk);
        DataChanged?.Invoke();
    }

    public void StartRatesTimer()
    {
        _ratesTimer?.Dispose();
        _ratesTimer = new Timer(async _ => await RefreshRatesAsync(), null,
            TimeSpan.FromHours(3), TimeSpan.FromHours(3));
        _autoSyncTimer?.Dispose();
        _autoSyncTimer = new Timer(async _ =>
        {
            if (IsUnlocked && Sync is not null && Client.Session is not null)
            {
                try { await SyncNowAsync(); } catch { /* retried on next tick */ }
            }
        }, null, TimeSpan.FromMinutes(2), TimeSpan.FromMinutes(2));
    }

    // --------------------------------------------------------- device sessions

    public async Task RefreshDevicesAsync()
    {
        LastDevicesError = null;
        if (Client.Session is null || Store.AccountId.Length == 0) return;
        try
        {
            Devices = await Client.ListDevicesAsync(Store.AccountId, Store.DeviceId);
        }
        catch (SupabaseException e)
        {
            LastDevicesError = e.Message;
        }
        DataChanged?.Invoke();
    }

    public async Task<string?> RenameDeviceAsync(string deviceId, string newName)
    {
        try
        {
            await Client.RenameDeviceAsync(Store.AccountId, deviceId, newName);
            await RefreshDevicesAsync();
            return null;
        }
        catch (SupabaseException e)
        {
            return e.Message;
        }
    }

    public async Task<string?> RevokeDeviceAsync(string deviceId)
    {
        try
        {
            await Client.RevokeDeviceAsync(Store.AccountId, deviceId);
            if (deviceId == Store.DeviceId)
            {
                Lock();
                return null;
            }
            await RefreshDevicesAsync();
            return null;
        }
        catch (SupabaseException e)
        {
            return e.Message;
        }
    }

    public async Task<string?> SignOutEverywhereAsync()
    {
        try
        {
            await Client.SignOutEverywhereAsync(Store.AccountId, Store.DeviceId);
            await RefreshDevicesAsync();
            return null;
        }
        catch (SupabaseException e)
        {
            return e.Message;
        }
    }

    public async Task<(int Revoked, int Failed, string? Error)> CleanupOldDevicesAsync(IEnumerable<string> deviceIds)
    {
        var targets = deviceIds.Distinct(StringComparer.Ordinal)
            .Where(id => id.Length > 0 && id != Store.DeviceId)
            .ToList();
        var revoked = 0;
        var failed = 0;
        string? lastErr = null;
        foreach (var id in targets)
        {
            try
            {
                await Client.RevokeDeviceAsync(Store.AccountId, id);
                revoked++;
            }
            catch (SupabaseException e)
            {
                failed++;
                lastErr = e.Message;
            }
        }
        await RefreshDevicesAsync();
        return (revoked, failed, lastErr);
    }

    // ------------------------------------------------------------ domain helpers

    /// <summary>Unit price (Rial) for an other-asset: TGJU rate, else manual price.</summary>
    public long? AssetUnitPriceRial(SyncRecord asset)
    {
        var key = J.Str(asset.Payload, "assetKey");
        if (Store.Rates.TryGetValue(key, out var rate)) return rate.PriceRial;
        return J.LongOrNull(asset.Payload, "manualUnitPriceRial");
    }

    public long? AssetValueRial(SyncRecord asset)
    {
        var price = AssetUnitPriceRial(asset);
        if (price is null) return null;
        var quantity = J.Double(asset.Payload, "quantity");
        return (long)Math.Round(quantity * price.Value);
    }

    public AccountDisplay.AccountDisplayResult GetAccountDisplay() =>
        AccountDisplay.Build(
            Store.ActiveOfType(RecordTypes.BankAccount),
            Store.ActiveOfType(RecordTypes.BankTransaction));

    public long TotalBankBalanceRial() => GetAccountDisplay().TotalBalanceRial;

    public long TotalOtherAssetsRial() =>
        Store.ActiveOfType(RecordTypes.OtherAsset).Sum(a => AssetValueRial(a) ?? 0);

    /// <summary>Decrypts a note body (DEK). Null = undecryptable; never overwrite such a note.</summary>
    public string? DecryptNoteBody(SyncRecord note)
    {
        if (Dek is null) return null;
        var ct = J.Str(note.Payload, "bodyEncrypted");
        var iv = J.Str(note.Payload, "bodyIv");
        if (ct.Length == 0) return "";
        return Crypto.DecryptString(new CipherPayload(ct, iv), Dek);
    }

    public (string? Secret, string? Notes, string? TotpMetaJson) DecryptVaultItem(SyncRecord item)
    {
        if (Dek is null) return (null, null, null);
        string? Dec(string ctKey, string ivKey)
        {
            var ct = J.Str(item.Payload, ctKey);
            if (ct.Length == 0) return "";
            return Crypto.DecryptString(new CipherPayload(ct, J.Str(item.Payload, ivKey)), Dek);
        }
        return (Dec("secretEncrypted", "secretIv"), Dec("notesEncrypted", "notesIv"),
            Dec("totpMetaEncrypted", "totpMetaIv"));
    }

    public (string Ct, string Iv) EncryptWithDek(string plaintext)
    {
        var payload = Crypto.EncryptString(plaintext, Dek!);
        return (payload.CiphertextBase64, payload.IvBase64);
    }

    /// <summary>Fake-data mode for screenshots/self-test: in-memory store, no network, no disk.</summary>
    public void LoadFakeData()
    {
        Store = FakeData.BuildStore();
        Dek = Crypto.GenerateDek();
        _dbk = Crypto.GenerateDek();
        // Re-encrypt note/vault bodies under this session DEK so reveal works in screenshots.
        FakeData.ReEncryptSecrets(Store, Dek);
        Sync = new SyncEngine(Store, Client, Dek, _dbk);
        Sync.StatusChanged += () => SyncStatusChanged?.Invoke();
        Devices = FakeData.BuildDevices();
    }
}
