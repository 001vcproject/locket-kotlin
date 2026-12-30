using System.Text;
using System.Text.Json.Nodes;

namespace Locket.Core;

public sealed record SyncCycleResult(int Pushed, int Applied, string? ErrorFa, bool AlreadyRunning = false);

/// <summary>
/// Offline-first sync over the encrypted local store, mirroring Android SyncEngine:
/// persistent encrypted outbox, AAD v2 envelopes, batched typed push (only Accepted
/// rows leave the outbox), server_seq pull with a 1000-seq overlap window + seen-set,
/// decrypt failures quarantined with the cursor clamped before them, deterministic
/// merge (version -> tombstone -> updatedAt -> originDeviceId), and superseded
/// pushes re-queued bumped above the remote version after pull.
/// The store file write is the atomic commit for records + outbox + cursor together.
/// </summary>
public sealed class SyncEngine
{
    public const int BatchSize = 25;
    public const int MaxPayloadBytes = 256 * 1024;
    public const long PullOverlapSeq = 1000;

    private readonly LocalStore _store;
    private readonly SupabaseClient _client;
    private readonly byte[] _dek;
    private readonly byte[] _dbk;
    private int _running;

    public string StatusFa { get; private set; } = "همگام‌سازی به‌روز است";
    public event Action? StatusChanged;

    public SyncEngine(LocalStore store, SupabaseClient client, byte[] dek, byte[] dbk)
    {
        _store = store;
        _client = client;
        _dek = dek;
        _dbk = dbk;
    }

    public int PendingCount => _store.Outbox.Count;
    public int QuarantinedCount => _store.Quarantine.Count;

    private void SetStatus(string statusFa)
    {
        StatusFa = statusFa;
        StatusChanged?.Invoke();
    }

    public void RefreshStatus() =>
        SetStatus(PendingCount > 0 ? "تغییرات در صف همگام‌سازی محلی" : "همگام‌سازی به‌روز است");

    /// <summary>
    /// Encrypts a record (AAD v2) into the outbox. Version-guarded: a stale envelope
    /// never overwrites a newer queued one. Caller persists the store.
    /// </summary>
    public bool Enqueue(SyncRecord record)
    {
        if (!RecordTypes.All.Contains(record.Type))
        {
            AddQuarantine(record.Type, record.Id, "نوع رکورد برای همگام‌سازی شناخته‌شده نیست و در صف قرنطینه شد.");
            return false;
        }
        if (Encoding.UTF8.GetByteCount(record.PayloadJsonForSync()) > MaxPayloadBytes)
        {
            AddQuarantine(record.Type, record.Id, "حجم رکورد بیش از حد مجاز همگام‌سازی است و در صف قرنطینه شد.");
            return false;
        }
        var payload = SyncCrypto.Encrypt(_store.AccountId, record, _dek);
        var env = new Envelope(_store.AccountId, record.Type, record.Id,
            payload.CiphertextBase64, payload.IvBase64,
            record.Version, record.UpdatedAt, record.Deleted, _store.DeviceId);
        var key = env.RecordType + "|" + env.RecordId;
        if (_store.Outbox.TryGetValue(key, out var existing) &&
            (existing.Version > env.Version ||
             existing.Version == env.Version && existing.UpdatedAt > env.UpdatedAt))
            return true;
        _store.Outbox[key] = env;
        return true;
    }

    private void AddQuarantine(string type, string id, string reasonFa)
    {
        _store.Quarantine.RemoveAll(q => q.RecordType == type && q.RecordId == id);
        _store.Quarantine.Add(new LocalStore.QuarantineEntry(
            type, id, reasonFa, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));
    }

    private void RemoveQuarantine(string type, string id) =>
        _store.Quarantine.RemoveAll(q => q.RecordType == type && q.RecordId == id);

    public async Task<SyncCycleResult> SyncOnceAsync()
    {
        if (Interlocked.Exchange(ref _running, 1) == 1)
            return new SyncCycleResult(0, 0, null, AlreadyRunning: true);
        try
        {
            SetStatus("در حال همگام‌سازی...");
            var totalPushed = 0;
            var superseded = new List<Envelope>();

            // ---- push phase
            var pushError = await DrainPush(e => superseded.Add(e), n => totalPushed += n);
            if (pushError is not null)
            {
                _store.Save(_dbk);
                SetStatus(pushError);
                return new SyncCycleResult(totalPushed, 0, pushError);
            }
            _store.Save(_dbk);

            // ---- pull phase
            var (applied, pulled, pullError) = await PullPhase();
            if (pullError is not null)
            {
                _store.Save(_dbk);
                SetStatus(pullError);
                return new SyncCycleResult(totalPushed, applied, pullError);
            }
            _store.Save(_dbk);

            // ---- reconcile superseded: bump local above remote, re-enqueue, push again
            if (superseded.Count > 0)
            {
                var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                var requeued = false;
                foreach (var env in superseded)
                {
                    var local = _store.Find(env.RecordType, env.RecordId);
                    if (local is null) continue;
                    var remote = pulled.FirstOrDefault(r => r.Type == env.RecordType && r.Id == env.RecordId);
                    var nextVersion = Math.Max(env.Version, remote?.Version ?? env.Version) + 1;
                    // Only re-queue when the local copy still differs from what the
                    // pull applied; if merge already took the remote, converge silently.
                    if (local.Version >= nextVersion) continue;
                    local.Version = nextVersion;
                    local.UpdatedAt = Math.Max(local.UpdatedAt, now);
                    local.Payload["version"] = local.Version;
                    local.Payload["updatedAt"] = local.UpdatedAt;
                    Enqueue(local);
                    requeued = true;
                }
                if (requeued)
                {
                    _store.Save(_dbk);
                    var retryError = await DrainPush(_ => { }, n => totalPushed += n);
                    _store.Save(_dbk);
                    if (retryError is not null)
                    {
                        SetStatus(retryError);
                        return new SyncCycleResult(totalPushed, applied, retryError);
                    }
                }
            }

            _store.LastSyncAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            _store.Save(_dbk);
            RefreshStatus();
            return new SyncCycleResult(totalPushed, applied, null);
        }
        catch (SupabaseException e)
        {
            try { _store.Save(_dbk); } catch { /* keep original error */ }
            SetStatus(e.Message);
            return new SyncCycleResult(0, 0, e.Message);
        }
        finally
        {
            Interlocked.Exchange(ref _running, 0);
        }
    }

    private async Task<string?> DrainPush(Action<Envelope> onSuperseded, Action<int> onPushed)
    {
        var skipped = new HashSet<string>();
        for (var loop = 0; loop < 200; loop++)
        {
            var batch = _store.Outbox.Values
                .Where(e => !skipped.Contains(e.RecordType + "|" + e.RecordId))
                .OrderBy(e => e.RecordType).ThenBy(e => e.RecordId)
                .Take(BatchSize).ToList();
            if (batch.Count == 0) return null;
            List<PushRowResult> results;
            try
            {
                results = await _client.PushBatchTypedAsync(_store.AccountId, _store.DeviceId, batch);
            }
            catch (SupabaseException e)
            {
                return e.Message;
            }
            var madeProgress = false;
            foreach (var row in results)
            {
                var env = row.Envelope;
                var key = env.RecordType + "|" + env.RecordId;
                switch (row.Outcome)
                {
                    case PushOutcome.Accepted:
                        if (_store.Outbox.TryGetValue(key, out var queued) && queued.Version == env.Version)
                        {
                            _store.Outbox.Remove(key);
                            madeProgress = true;
                        }
                        RemoveQuarantine(env.RecordType, env.RecordId);
                        onPushed(1);
                        break;
                    case PushOutcome.Superseded:
                        onSuperseded(env);
                        skipped.Add(key);
                        madeProgress = true;
                        break;
                    case PushOutcome.PermanentFailure:
                        AddQuarantine(env.RecordType, env.RecordId,
                            row.ErrorFa ?? "ارسال این رکورد ناموفق بود.");
                        skipped.Add(key);
                        madeProgress = true;
                        break;
                    case PushOutcome.RetryableFailure:
                        return row.ErrorFa ?? "همگام‌سازی ناموفق بود؛ بعداً تلاش کنید.";
                }
            }
            _store.Save(_dbk);
            if (!madeProgress) return null;
        }
        return null;
    }

    private async Task<(int Applied, List<SyncRecord> Pulled, string? ErrorFa)> PullPhase()
    {
        var pulled = new List<SyncRecord>();
        var applied = 0;
        var committedSeq = _store.LastPulledSeq;
        var watermark = _store.LastPulledAt;
        var pullCursor = Math.Max(0, committedSeq - PullOverlapSeq);
        var seen = new HashSet<long>(_store.RecentPulledSeqs);
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

        for (var pageLoop = 0; pageLoop < 400; pageLoop++)
        {
            List<Envelope> page;
            try
            {
                page = await _client.PullSinceSeqAsync(_store.AccountId, pullCursor, BatchSize);
            }
            catch (SupabaseException e)
            {
                return (applied, pulled, e.Message);
            }
            if (page.Count == 0) break;

            var advanced = false;
            long? minFailedSeq = null;
            var pageItems = new List<(long Seq, SyncRecord Record)>();
            var pageMaxSeq = committedSeq;
            var pageMaxWatermark = watermark;

            foreach (var env in page)
            {
                if (env.ServerSeq > pullCursor)
                {
                    pullCursor = env.ServerSeq;
                    advanced = true;
                }
                if (env.ServerSeq > 0 && seen.Contains(env.ServerSeq)) continue;
                if (!RecordTypes.All.Contains(env.RecordType))
                {
                    AddQuarantine(env.RecordType, env.RecordId,
                        "نوع این رکورد در این نسخه شناخته‌شده نیست و برای بررسی نگه داشته شد.");
                    if (env.ServerSeq > 0)
                        minFailedSeq = minFailedSeq is null ? env.ServerSeq : Math.Min(minFailedSeq.Value, env.ServerSeq);
                    continue;
                }
                var plain = SyncCrypto.Decrypt(env, _dek);
                if (plain is null)
                {
                    AddQuarantine(env.RecordType, env.RecordId,
                        "این رکورد با کلید فعلی رمزگشایی نشد و قرنطینه گردید.");
                    if (env.ServerSeq > 0)
                        minFailedSeq = minFailedSeq is null ? env.ServerSeq : Math.Min(minFailedSeq.Value, env.ServerSeq);
                    continue;
                }
                JsonObject payload;
                try { payload = J.ParseObject(plain); }
                catch
                {
                    AddQuarantine(env.RecordType, env.RecordId,
                        "این رکورد با کلید فعلی رمزگشایی نشد و قرنطینه گردید.");
                    if (env.ServerSeq > 0)
                        minFailedSeq = minFailedSeq is null ? env.ServerSeq : Math.Min(minFailedSeq.Value, env.ServerSeq);
                    continue;
                }
                var record = new SyncRecord
                {
                    Type = env.RecordType,
                    Id = env.RecordId,
                    Version = env.Version,
                    UpdatedAt = env.UpdatedAt,
                    Deleted = env.Deleted,
                    OriginDeviceId = env.OriginDeviceId,
                    Payload = payload
                };
                pageItems.Add((env.ServerSeq, record));
                if (env.ServerSeq > pageMaxSeq) pageMaxSeq = env.ServerSeq;
                if (env.UpdatedAt > pageMaxWatermark) pageMaxWatermark = env.UpdatedAt;
            }

            // Apply page (parents first) and commit cursor in the same store write.
            foreach (var (seq, record) in pageItems.OrderBy(i => RecordTypes.ApplyOrder(i.Record.Type)))
            {
                var existing = _store.Find(record.Type, record.Id);
                if (SyncMerge.ShouldAccept(existing, record))
                {
                    _store.Records[record.Key] = record;
                    applied++;
                }
                pulled.Add(record);
                if (seq > 0) seen.Add(seq);
            }
            committedSeq = minFailedSeq is null
                ? pageMaxSeq
                : Math.Min(pageMaxSeq, Math.Max(committedSeq, minFailedSeq.Value - 1));
            watermark = pageMaxWatermark;
            var windowStart = Math.Max(0, committedSeq - PullOverlapSeq);
            _store.LastPulledSeq = committedSeq;
            _store.LastPulledAt = watermark;
            _store.RecentPulledSeqs = seen.Where(s => s > windowStart).ToHashSet();
            _store.Save(_dbk);

            if (page.Count < BatchSize || !advanced) break;
        }
        return (applied, pulled, null);
    }
}
