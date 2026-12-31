package com.example.core.sync

import com.example.core.account.*
import com.example.core.data.SyncDao
import com.example.core.data.SyncMetaEntity
import com.example.core.data.SyncQuarantineEntity
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.SafeLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.UUID

/** Sync-ready record envelope produced locally before encryption. */
data class PlainSyncRecord(
    val accountId: String,
    val recordType: String,
    val recordId: String = UUID.randomUUID().toString(),
    val jsonPayload: String,
    val version: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val originDeviceId: String = ""
)

/** Quarantined unreadable/corrupt record so it never blocks the rest of sync. */
data class QuarantinedRecord(
    val recordType: String,
    val recordId: String,
    val reasonFa: String,
    val timestamp: Long
)

/** Result of a sync drain/pull cycle. */
data class SyncCycleResult(
    val pushedCount: Int,
    val pulledRecords: List<PlainSyncRecord>,
    val quarantined: List<QuarantinedRecord>,
    val error: AppError? = null,
    val appliedCount: Int = 0,
    val supersededEnvelopes: List<EncryptedEnvelope> = emptyList(),
    val permanentFailures: List<QuarantinedRecord> = emptyList(),
    /** True when this call was coalesced away because a cycle is already running. */
    val alreadyRunning: Boolean = false
)

/**
 * Callback invoked per pulled page so records and the pull watermark commit
 * atomically inside a single SQLite transaction (C-03).
 */
fun interface SyncPageApplier {
    suspend fun applyPageAndCommitCursor(
        accountId: String,
        items: List<Pair<Long, PlainSyncRecord>>,
        previousSeqCursor: Long,
        previousWatermark: Long,
        previousSeenSeqs: Set<Long>,
        minDecryptFailedSeq: Long?,
        nowMillis: Long
    ): SyncRecordApplier.PageApplyResult
}

/** Persistent storage abstraction for encrypted sync outbox, quarantine, and pull watermark. */
interface SyncOutboxStore {
    suspend fun upsertOutbox(envelope: EncryptedEnvelope, enqueuedAt: Long)
    suspend fun getOutboxBatch(accountId: String, limit: Int): List<EncryptedEnvelope>
    suspend fun deleteOutbox(accountId: String, recordType: String, recordId: String)
    suspend fun deleteOutboxIfVersion(accountId: String, recordType: String, recordId: String, version: Long): Int
    suspend fun countOutbox(accountId: String): Int

    suspend fun upsertQuarantine(accountId: String, record: QuarantinedRecord)
    suspend fun deleteQuarantine(accountId: String, recordType: String, recordId: String) {}
    suspend fun getQuarantined(accountId: String): List<QuarantinedRecord>
    suspend fun countQuarantined(accountId: String): Int

    suspend fun getLastPulledAt(accountId: String): Long
    suspend fun setLastPulledAt(accountId: String, timestamp: Long)
    suspend fun getLastPulledSeq(accountId: String): Long
    suspend fun setLastPulledSeq(accountId: String, seq: Long, timestamp: Long)

    /** M-04: server_seq values already delivered in the overlap window. */
    suspend fun getRecentPulledSeqs(accountId: String): Set<Long>
    suspend fun setPullState(
        accountId: String,
        seq: Long,
        timestamp: Long,
        recentPulledSeqs: Set<Long>
    )
}

/**
 * Thrown when a sync record cannot be queued because the encrypted
 * database (or the account DEK) is unavailable. Callers run the data
 * write and the outbox enqueue in ONE Room transaction, so this
 * exception rolls the data write back instead of silently leaving a
 * local change that would never sync (Task B: atomic data+outbox).
 */
class SyncOutboxUnavailableException(message: String) : IllegalStateException(message)

/** Room-backed persistent encrypted outbox surviving process restarts inside SQLCipher DB. */
class RoomSyncOutboxStore(
    private val syncDaoProvider: () -> SyncDao?
) : SyncOutboxStore {
    /**
     * Writes that must never be dropped silently fail loudly when the
     * database is closed/locked. Reads, deletes and cursor writes stay
     * fail-safe no-ops: a missed delete only re-pushes, a missed cursor
     * write only re-pulls, and status reads while locked report zero.
     */
    private fun requireDao(): SyncDao = syncDaoProvider()
        ?: throw SyncOutboxUnavailableException(
            "Encrypted database is unavailable; sync record was not queued."
        )

    override suspend fun upsertOutbox(envelope: EncryptedEnvelope, enqueuedAt: Long) {
        val dao = requireDao()
        // Version-guarded: never let a stale envelope overwrite a newer
        // queued one for the same record (see SyncDao).
        dao.upsertOutboxItemIfNewer(
            accountId = envelope.accountId,
            recordType = envelope.recordType,
            recordId = envelope.recordId,
            ciphertextBase64 = envelope.ciphertextBase64,
            ivBase64 = envelope.ivBase64,
            version = envelope.version,
            updatedAt = envelope.updatedAt,
            deleted = envelope.deleted,
            originDeviceId = envelope.originDeviceId,
            enqueuedAt = enqueuedAt
        )
    }

    override suspend fun getOutboxBatch(accountId: String, limit: Int): List<EncryptedEnvelope> {
        val dao = syncDaoProvider() ?: return emptyList()
        return dao.getOutboxBatch(accountId, limit).map {
            EncryptedEnvelope(
                accountId = it.accountId,
                recordType = it.recordType,
                recordId = it.recordId,
                ciphertextBase64 = it.ciphertextBase64,
                ivBase64 = it.ivBase64,
                version = it.version,
                updatedAt = it.updatedAt,
                deleted = it.deleted,
                originDeviceId = it.originDeviceId
            )
        }
    }

    override suspend fun deleteOutbox(accountId: String, recordType: String, recordId: String) {
        syncDaoProvider()?.deleteOutboxItem(accountId, recordType, recordId)
    }

    override suspend fun deleteOutboxIfVersion(
        accountId: String,
        recordType: String,
        recordId: String,
        version: Long
    ): Int = syncDaoProvider()?.deleteOutboxItemIfVersion(accountId, recordType, recordId, version) ?: 0

    override suspend fun countOutbox(accountId: String): Int =
        syncDaoProvider()?.countOutbox(accountId) ?: 0

    override suspend fun upsertQuarantine(accountId: String, record: QuarantinedRecord) {
        // Quarantine is the visible record of a failed sync item; dropping
        // it silently would hide the failure, so it throws like upsertOutbox.
        requireDao().upsertQuarantine(
            SyncQuarantineEntity(
                accountId = accountId,
                recordType = record.recordType,
                recordId = record.recordId,
                reasonFa = record.reasonFa,
                timestamp = record.timestamp
            )
        )
    }

    override suspend fun deleteQuarantine(accountId: String, recordType: String, recordId: String) {
        syncDaoProvider()?.deleteQuarantineItem(accountId, recordType, recordId)
    }

    override suspend fun getQuarantined(accountId: String): List<QuarantinedRecord> =
        syncDaoProvider()?.getQuarantined(accountId)?.map {
            QuarantinedRecord(it.recordType, it.recordId, it.reasonFa, it.timestamp)
        } ?: emptyList()

    override suspend fun countQuarantined(accountId: String): Int =
        syncDaoProvider()?.countQuarantined(accountId) ?: 0

    override suspend fun getLastPulledAt(accountId: String): Long =
        syncDaoProvider()?.getLastPulledAt(accountId) ?: 0L

    override suspend fun setLastPulledAt(accountId: String, timestamp: Long) {
        val dao = syncDaoProvider() ?: return
        val existing = dao.getMeta(accountId)
        dao.upsertMeta(
            SyncMetaEntity(
                accountId, timestamp,
                existing?.lastPulledSeq ?: 0L,
                existing?.recentPulledSeqs ?: ""
            )
        )
    }

    override suspend fun getLastPulledSeq(accountId: String): Long =
        syncDaoProvider()?.getLastPulledSeq(accountId) ?: 0L

    override suspend fun setLastPulledSeq(accountId: String, seq: Long, timestamp: Long) {
        val dao = syncDaoProvider() ?: return
        val existing = dao.getMeta(accountId)
        dao.upsertMeta(
            SyncMetaEntity(accountId, timestamp, seq, existing?.recentPulledSeqs ?: "")
        )
    }

    override suspend fun getRecentPulledSeqs(accountId: String): Set<Long> =
        syncDaoProvider()?.getMeta(accountId)?.recentPulledSeqs
            ?.split(",")
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?.toSet()
            ?: emptySet()

    override suspend fun setPullState(
        accountId: String,
        seq: Long,
        timestamp: Long,
        recentPulledSeqs: Set<Long>
    ) {
        syncDaoProvider()?.upsertMeta(
            SyncMetaEntity(
                accountId, timestamp, seq,
                recentPulledSeqs.sorted().joinToString(",")
            )
        )
    }
}

/** Pure JVM in-memory outbox store used solely for fast unit tests. */
class InMemorySyncOutboxStore : SyncOutboxStore {
    private val outbox = linkedMapOf<String, Pair<Long, EncryptedEnvelope>>()
    private val quarantine = linkedMapOf<String, Pair<String, QuarantinedRecord>>()
    private val watermarks = mutableMapOf<String, Long>()
    private val seqWatermarks = mutableMapOf<String, Long>()
    private val recentSeqs = mutableMapOf<String, Set<Long>>()

    override suspend fun upsertOutbox(envelope: EncryptedEnvelope, enqueuedAt: Long) {
        val key = "${envelope.accountId}|${envelope.recordType}|${envelope.recordId}"
        val existing = outbox[key]?.second
        // Same version guard as the Room store.
        if (existing != null &&
            (existing.version > envelope.version ||
                (existing.version == envelope.version && existing.updatedAt > envelope.updatedAt))
        ) {
            return
        }
        outbox[key] = enqueuedAt to envelope
    }

    override suspend fun getOutboxBatch(accountId: String, limit: Int): List<EncryptedEnvelope> =
        outbox.values
            .filter { it.second.accountId == accountId }
            .sortedBy { it.first }
            .take(limit)
            .map { it.second }

    override suspend fun deleteOutbox(accountId: String, recordType: String, recordId: String) {
        outbox.remove("$accountId|$recordType|$recordId")
    }

    override suspend fun deleteOutboxIfVersion(
        accountId: String,
        recordType: String,
        recordId: String,
        version: Long
    ): Int {
        val key = "$accountId|$recordType|$recordId"
        val cur = outbox[key] ?: return 0
        return if (cur.second.version == version) {
            outbox.remove(key)
            1
        } else 0
    }

    override suspend fun countOutbox(accountId: String): Int =
        outbox.values.count { it.second.accountId == accountId }

    override suspend fun upsertQuarantine(accountId: String, record: QuarantinedRecord) {
        quarantine["$accountId|${record.recordType}|${record.recordId}"] = accountId to record
    }

    override suspend fun deleteQuarantine(accountId: String, recordType: String, recordId: String) {
        quarantine.remove("$accountId|$recordType|$recordId")
    }

    override suspend fun getQuarantined(accountId: String): List<QuarantinedRecord> =
        quarantine.values.filter { it.first == accountId }.map { it.second }

    override suspend fun countQuarantined(accountId: String): Int =
        quarantine.values.count { it.first == accountId }

    override suspend fun getLastPulledAt(accountId: String): Long = watermarks[accountId] ?: 0L

    override suspend fun setLastPulledAt(accountId: String, timestamp: Long) {
        watermarks[accountId] = timestamp
    }

    override suspend fun getLastPulledSeq(accountId: String): Long = seqWatermarks[accountId] ?: 0L

    override suspend fun setLastPulledSeq(accountId: String, seq: Long, timestamp: Long) {
        seqWatermarks[accountId] = seq
        watermarks[accountId] = timestamp
    }

    override suspend fun getRecentPulledSeqs(accountId: String): Set<Long> =
        recentSeqs[accountId] ?: emptySet()

    override suspend fun setPullState(
        accountId: String,
        seq: Long,
        timestamp: Long,
        recentPulledSeqs: Set<Long>
    ) {
        seqWatermarks[accountId] = seq
        watermarks[accountId] = timestamp
        recentSeqs[accountId] = recentPulledSeqs
    }
}

/**
 * Offline-first sync engine with:
 * - Persistent encrypted outbox stored inside the SQLCipher database (survives restarts)
 * - Device-side AES-256-GCM encryption BEFORE any record reaches [RemoteStorePort]
 * - Batched outbox draining with exponential retry backoff
 * - Persistent corrupt-record quarantine (never stalls sync)
 * - Persisted per-account pull watermark (`lastPulledAt`)
 * - Deterministic conflict resolution (version -> tombstone -> updatedAt -> originDeviceId)
 * - Honest status reporting (never claims live cloud sync when in local mode)
 */
class SyncEngine(
    private val remoteStore: RemoteStorePort,
    private val isCloudConfigured: Boolean,
    private val outboxStore: SyncOutboxStore = InMemorySyncOutboxStore(),
    private val batchSize: Int = 25,
    private val maxPayloadBytes: Int = 256 * 1024
) {
    private val _status = MutableStateFlow(
        SyncStatus(
            kind = if (isCloudConfigured) SyncStateKind.NOT_CONNECTED else SyncStateKind.LOCAL_MODE
        )
    )
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** Single-flight guard: at most one push/pull cycle runs at a time. */
    private val syncMutex = Mutex()

    private var backoffAttempts: Int = 0
    private var nextAllowedAttemptAt: Long = 0L
    @Volatile private var lastPushAtMillis: Long? = null
    @Volatile private var lastPullAtMillis: Long? = null

    fun seedTimestamps(pushAt: Long, pullAt: Long) {
        if (pushAt > 0L) lastPushAtMillis = pushAt
        if (pullAt > 0L) lastPullAtMillis = pullAt
        _status.value = _status.value.copy(
            lastPushAt = lastPushAtMillis,
            lastPullAt = lastPullAtMillis
        )
    }

    suspend fun refreshStatus(accountId: String) {
        val pending = outboxStore.countOutbox(accountId)
        val quar = outboxStore.countQuarantined(accountId)
        val kind = when {
            isCloudConfigured && pending > 0 -> SyncStateKind.QUEUED_WAITING
            isCloudConfigured -> SyncStateKind.NOT_CONNECTED
            else -> SyncStateKind.LOCAL_MODE
        }
        _status.value = _status.value.copy(
            kind = kind,
            pendingOutboxCount = pending,
            quarantinedCount = quar,
            lastPushAt = lastPushAtMillis,
            lastPullAt = lastPullAtMillis
        )
    }

    /**
     * Encrypts [record] and queues it in the persistent outbox.
     *
     * [refreshStatus] must be false when the caller runs inside the Room
     * transaction that also writes the data row (Task B): publishing a
     * pending count before commit would report a queue entry that a
     * rollback then erases, and bulk imports would pay two count queries
     * per record. The caller refreshes status once after commit instead
     * (see AppContainer's onTransactionCommitted wiring).
     */
    suspend fun enqueueEncrypted(
        record: PlainSyncRecord,
        dek: ByteArray,
        deviceId: String,
        refreshStatus: Boolean = true
    ): AppResult<EncryptedEnvelope> {
        if (record.recordType !in SyncRecordSerializer.ALL_RECORD_TYPES) {
            // Unknown local type can never be accepted by the server
            // allowlist; quarantine visibly instead of queueing a
            // permanent-failure loop or dropping it silently.
            val q = QuarantinedRecord(
                recordType = record.recordType,
                recordId = record.recordId,
                reasonFa = "نوع رکورد برای همگام‌سازی شناخته‌شده نیست و در صف قرنطینه شد.",
                timestamp = System.currentTimeMillis()
            )
            outboxStore.upsertQuarantine(record.accountId, q)
            return AppResult.Err(AppError.CorruptRecord(record.recordType))
        }
        val rawBytes = record.jsonPayload.toByteArray(Charsets.UTF_8)
        if (rawBytes.size > maxPayloadBytes) {
            val q = QuarantinedRecord(
                recordType = record.recordType,
                recordId = record.recordId,
                reasonFa = "حجم رکورد بیش از حد مجاز همگام‌سازی است و در صف قرنطینه شد.",
                timestamp = System.currentTimeMillis()
            )
            outboxStore.upsertQuarantine(record.accountId, q)
            if (refreshStatus) {
                updateStatus(record.accountId, SyncStateKind.LOCAL_MODE, q.reasonFa)
            }
            return AppResult.Err(AppError.CorruptRecord(record.recordType))
        }
        // AAD v2: bind the ciphertext to this record's metadata
        // (account/type/id/version/stamp/tombstone) so it cannot be
        // transplanted or replayed under different metadata. Legacy
        // unbound records already on the server stay readable on pull.
        val payload = SyncRecordCrypto.encrypt(record, dek)
        val env = EncryptedEnvelope(
            accountId = record.accountId,
            recordType = record.recordType,
            recordId = record.recordId,
            ciphertextBase64 = payload.ciphertextBase64,
            ivBase64 = payload.ivBase64,
            version = record.version,
            updatedAt = record.updatedAt,
            deleted = record.deleted,
            originDeviceId = deviceId
        )
        outboxStore.upsertOutbox(env, System.currentTimeMillis())
        if (refreshStatus) {
            updateStatus(record.accountId, if (isCloudConfigured) SyncStateKind.QUEUED_WAITING else SyncStateKind.LOCAL_MODE)
        }
        return AppResult.Ok(env)
    }

    /**
     * Drains the persistent outbox in bounded batches against [remoteStore] using
     * typed per-row results (C-02) and pulls + decrypts remote updates since the
     * persisted watermark, committing each page and its cursor atomically (C-03).
     *
     * When a push returns [PushRowResult.Superseded], the outbox row is kept
     * intact; after pulling the winning remote record, [onResolveSuperseded] may
     * return merged records bumped above the remote version so the engine retries
     * and converges across devices.
     *
     * Single-flight entry point. Concurrent callers (auto-sync on unlock +
     * foreground + manual button) previously ran overlapping cycles that
     * double-pushed, raced the pull cursor/seen-set, and clobbered each
     * other's backoff/status. A second call now returns immediately with
     * [SyncCycleResult.alreadyRunning] instead of queueing behind (and
     * possibly outliving) the running cycle.
     */
    suspend fun syncOnce(
        accountId: String,
        deviceId: String,
        dek: ByteArray,
        isOnWifi: Boolean,
        wifiOnly: Boolean,
        force: Boolean = false,
        pageApplier: SyncPageApplier? = null,
        onResolveSuperseded: (suspend (
            accountId: String,
            superseded: List<EncryptedEnvelope>,
            remoteRecords: List<PlainSyncRecord>
        ) -> List<PlainSyncRecord>)? = null
    ): SyncCycleResult {
        if (!syncMutex.tryLock()) {
            return SyncCycleResult(
                pushedCount = 0,
                pulledRecords = emptyList(),
                quarantined = outboxStore.getQuarantined(accountId),
                alreadyRunning = true
            )
        }
        return try {
            syncOnceLocked(
                accountId, deviceId, dek, isOnWifi, wifiOnly, force,
                pageApplier, onResolveSuperseded
            )
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun syncOnceLocked(
        accountId: String,
        deviceId: String,
        dek: ByteArray,
        isOnWifi: Boolean,
        wifiOnly: Boolean,
        force: Boolean = false,
        pageApplier: SyncPageApplier? = null,
        onResolveSuperseded: (suspend (
            accountId: String,
            superseded: List<EncryptedEnvelope>,
            remoteRecords: List<PlainSyncRecord>
        ) -> List<PlainSyncRecord>)? = null
    ): SyncCycleResult {
        val now = System.currentTimeMillis()
        if (wifiOnly && !isOnWifi && !force && isCloudConfigured) {
            updateStatus(accountId, SyncStateKind.WAITING_WIFI)
            return SyncCycleResult(0, emptyList(), outboxStore.getQuarantined(accountId))
        }
        if (!force && now < nextAllowedAttemptAt) {
            return SyncCycleResult(0, emptyList(), outboxStore.getQuarantined(accountId))
        }

        updateStatus(accountId, SyncStateKind.SYNCING)
        var totalPushed = 0
        var totalApplied = 0
        val supersededEnvelopes = mutableListOf<EncryptedEnvelope>()
        val permanentFailures = mutableListOf<QuarantinedRecord>()
        val pulledPlain = mutableListOf<PlainSyncRecord>()
        var lastError: AppError? = null

        suspend fun drainPushPhase(): AppError? {
            val skippedKeys = mutableSetOf<String>()
            var safetyLoops = 0
            while (safetyLoops < 200) {
                safetyLoops++
                val fetchLimit = (batchSize + skippedKeys.size).coerceAtLeast(batchSize)
                val all = outboxStore.getOutboxBatch(accountId, fetchLimit)
                val batch = all.filter { "${it.recordType}|${it.recordId}" !in skippedKeys }.take(batchSize)
                if (batch.isEmpty()) break

                when (val res = remoteStore.pushBatchTyped(accountId, deviceId, batch)) {
                    is AppResult.Ok -> {
                        var madeProgress = false
                        var retryError: AppError? = null
                        for (row in res.value) {
                            val env = row.envelope
                            val key = "${env.recordType}|${env.recordId}"
                            when (row) {
                                is PushRowResult.Accepted -> {
                                    val deleted = outboxStore.deleteOutboxIfVersion(
                                        env.accountId, env.recordType, env.recordId, env.version
                                    )
                                    outboxStore.deleteQuarantine(env.accountId, env.recordType, env.recordId)
                                    if (deleted > 0) madeProgress = true
                                    totalPushed++
                                    lastPushAtMillis = System.currentTimeMillis()
                                }
                                is PushRowResult.Superseded -> {
                                    // C-02: NEVER delete on superseded! Keep in outbox so pull+merge+bump can reconcile.
                                    supersededEnvelopes.add(env)
                                    skippedKeys.add(key)
                                    madeProgress = true
                                }
                                is PushRowResult.PermanentFailure -> {
                                    // C-02: Keep visible in quarantine AND keep in outbox (never silently drop).
                                    val q = QuarantinedRecord(
                                        recordType = env.recordType,
                                        recordId = env.recordId,
                                        reasonFa = row.error.userMessageFa,
                                        timestamp = now
                                    )
                                    outboxStore.upsertQuarantine(accountId, q)
                                    permanentFailures.add(q)
                                    skippedKeys.add(key)
                                    lastError = row.error
                                    madeProgress = true
                                }
                                is PushRowResult.RetryableFailure -> {
                                    // C-02: Keep in outbox and back off.
                                    retryError = row.error
                                    break
                                }
                            }
                        }
                        if (retryError != null) return retryError
                        if (!madeProgress) break
                    }
                    is AppResult.Err -> return res.error
                }
            }
            return null
        }

        val pushErr = drainPushPhase()
        if (pushErr != null) {
            backoffAttempts++
            nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
            updateStatus(accountId, SyncStateKind.FAILED_RETRY, pushErr.userMessageFa)
            return SyncCycleResult(
                totalPushed, emptyList(), outboxStore.getQuarantined(accountId),
                pushErr, appliedCount = 0,
                supersededEnvelopes = supersededEnvelopes,
                permanentFailures = permanentFailures
            )
        }

        // Pull phase with atomic page commit + overlap window (C-03, M-04)
        suspend fun runPullPhase(): AppError? {
            var watermark = outboxStore.getLastPulledAt(accountId)
            var committedSeqCursor = outboxStore.getLastPulledSeq(accountId)
            var pullCursor = pullStartSeq(committedSeqCursor)
            val seenSeqs = outboxStore.getRecentPulledSeqs(accountId).toMutableSet()
            var pageLoops = 0
            while (pageLoops < 400) {
                pageLoops++
                when (val pullRes = remoteStore.pullSinceSeq(accountId, deviceId, pullCursor, batchSize)) {
                    is AppResult.Ok -> {
                        val page = pullRes.value
                        if (page.isEmpty()) break
                        var advancedReadCursor = false
                        var minDecryptFailedSeq: Long? = null
                        val pageItems = mutableListOf<Pair<Long, PlainSyncRecord>>()
                        var pageMaxSeq = committedSeqCursor
                        var pageMaxWatermark = watermark
                        val pageDecryptedSeqs = mutableSetOf<Long>()

                        for (env in page) {
                            if (env.serverSeq > pullCursor) {
                                pullCursor = env.serverSeq
                                advancedReadCursor = true
                            }
                            if (env.serverSeq > 0L && env.serverSeq in seenSeqs) {
                                continue
                            }
                            if (env.recordType !in SyncRecordSerializer.ALL_RECORD_TYPES) {
                                // Unknown type (e.g. written by a newer app
                                // version): quarantine and clamp the cursor
                                // before its seq exactly like a decrypt
                                // failure — never count it applied, never
                                // advance past it, never drop it silently.
                                val q = QuarantinedRecord(
                                    recordType = env.recordType,
                                    recordId = env.recordId,
                                    reasonFa = "نوع این رکورد در این نسخه شناخته‌شده نیست و برای بررسی نگه داشته شد.",
                                    timestamp = now
                                )
                                outboxStore.upsertQuarantine(accountId, q)
                                if (env.serverSeq > 0L) {
                                    minDecryptFailedSeq = minDecryptFailedSeq?.let { minOf(it, env.serverSeq) }
                                        ?: env.serverSeq
                                }
                                SafeLogger.w("Sync", "Quarantined unknown record type=${env.recordType}")
                                continue
                            }
                            // V2 records authenticate against the
                            // envelope metadata (tamper/transplant =>
                            // quarantine below); legacy records decrypt
                            // unbound exactly as before.
                            val decrypted = SyncRecordCrypto.decrypt(env, dek)
                            when (decrypted) {
                                is AppResult.Ok -> {
                                    val plain = PlainSyncRecord(
                                        accountId = env.accountId,
                                        recordType = env.recordType,
                                        recordId = env.recordId,
                                        jsonPayload = decrypted.value,
                                        version = env.version,
                                        updatedAt = env.updatedAt,
                                        deleted = env.deleted,
                                        originDeviceId = env.originDeviceId
                                    )
                                    pageItems.add(env.serverSeq to plain)
                                    if (env.serverSeq > 0L) {
                                        pageDecryptedSeqs.add(env.serverSeq)
                                        if (env.serverSeq > pageMaxSeq) pageMaxSeq = env.serverSeq
                                    }
                                    if (env.updatedAt > pageMaxWatermark) pageMaxWatermark = env.updatedAt
                                }
                                is AppResult.Err -> {
                                    // C-03: Quarantine visibly, NEVER mark seen, and clamp committed cursor before this seq!
                                    val q = QuarantinedRecord(
                                        recordType = env.recordType,
                                        recordId = env.recordId,
                                        reasonFa = "این رکورد با کلید فعلی رمزگشایی نشد و قرنطینه گردید.",
                                        timestamp = now
                                    )
                                    outboxStore.upsertQuarantine(accountId, q)
                                    if (env.serverSeq > 0L) {
                                        minDecryptFailedSeq = minDecryptFailedSeq?.let { minOf(it, env.serverSeq) }
                                            ?: env.serverSeq
                                    }
                                    SafeLogger.w("Sync", "Quarantined unreadable record type=${env.recordType}")
                                }
                            }
                        }

                        if (pageApplier != null) {
                            val pageRes = pageApplier.applyPageAndCommitCursor(
                                accountId = accountId,
                                items = pageItems,
                                previousSeqCursor = committedSeqCursor,
                                previousWatermark = watermark,
                                previousSeenSeqs = seenSeqs,
                                minDecryptFailedSeq = minDecryptFailedSeq,
                                nowMillis = now
                            )
                            pageRes.failedRecords.forEach { outboxStore.upsertQuarantine(accountId, it) }
                            if (pageRes.fatalError != null) {
                                return AppError.ServerUnavailable
                            }
                            totalApplied += pageRes.appliedCount
                            pulledPlain.addAll(pageItems.filter { it.first == 0L || it.first in pageRes.succeededSeqs }.map { it.second })
                            seenSeqs.addAll(pageRes.succeededSeqs)
                            committedSeqCursor = outboxStore.getLastPulledSeq(accountId)
                            watermark = outboxStore.getLastPulledAt(accountId)
                        } else {
                            // No DB transaction applier provided: still NEVER advance past decrypt failures
                            pulledPlain.addAll(pageItems.map { it.second })
                            seenSeqs.addAll(pageDecryptedSeqs)
                            committedSeqCursor = minDecryptFailedSeq
                                ?.let { minOf(pageMaxSeq, (it - 1L).coerceAtLeast(committedSeqCursor)) }
                                ?: pageMaxSeq
                            watermark = pageMaxWatermark
                            val windowStart = pullStartSeq(committedSeqCursor)
                            outboxStore.setPullState(
                                accountId, committedSeqCursor, watermark,
                                seenSeqs.filter { it > windowStart }.toSet()
                            )
                        }
                        if (page.size < batchSize || !advancedReadCursor) break
                    }
                    is AppResult.Err -> return pullRes.error
                }
            }
            return null
        }

        val pullErr = runPullPhase()
        if (pullErr != null) {
            backoffAttempts++
            nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
            updateStatus(accountId, SyncStateKind.FAILED_RETRY, pullErr.userMessageFa)
            return SyncCycleResult(
                totalPushed, pulledPlain, outboxStore.getQuarantined(accountId),
                pullErr, appliedCount = totalApplied,
                supersededEnvelopes = supersededEnvelopes,
                permanentFailures = permanentFailures
            )
        }
        lastPullAtMillis = System.currentTimeMillis()

        // C-02: Reconcile any superseded pushes by merging against pulled remote state,
        // bumping version strictly above remote, re-enqueueing, and pushing again.
        if (supersededEnvelopes.isNotEmpty() && onResolveSuperseded != null) {
            val resolved = onResolveSuperseded(accountId, supersededEnvelopes.toList(), pulledPlain.toList())
            if (resolved.isNotEmpty()) {
                supersededEnvelopes.clear()
                resolved.forEach { enqueueEncrypted(it, dek, deviceId) }
                val retryPushErr = drainPushPhase()
                if (retryPushErr != null) {
                    backoffAttempts++
                    nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
                    updateStatus(accountId, SyncStateKind.FAILED_RETRY, retryPushErr.userMessageFa)
                    return SyncCycleResult(
                        totalPushed, pulledPlain, outboxStore.getQuarantined(accountId),
                        retryPushErr, appliedCount = totalApplied,
                        supersededEnvelopes = supersededEnvelopes,
                        permanentFailures = permanentFailures
                    )
                }
            }
        }

        backoffAttempts = 0
        nextAllowedAttemptAt = 0L
        val finalKind = when {
            lastError != null -> SyncStateKind.FAILED_RETRY
            isCloudConfigured -> SyncStateKind.MOCK_UP_TO_DATE
            else -> SyncStateKind.LOCAL_MODE
        }
        updateStatus(accountId, finalKind, lastError?.userMessageFa)
        return SyncCycleResult(
            totalPushed, pulledPlain, outboxStore.getQuarantined(accountId),
            error = lastError,
            appliedCount = totalApplied,
            supersededEnvelopes = supersededEnvelopes,
            permanentFailures = permanentFailures
        )
    }

    suspend fun pendingCount(accountId: String): Int = outboxStore.countOutbox(accountId)
    suspend fun quarantinedRecords(accountId: String): List<QuarantinedRecord> = outboxStore.getQuarantined(accountId)
    suspend fun lastPulledAt(accountId: String): Long = outboxStore.getLastPulledAt(accountId)
    suspend fun lastPulledSeq(accountId: String): Long = outboxStore.getLastPulledSeq(accountId)

    /**
     * Clears all quarantined markers for [accountId] without dropping any
     * pending outbox rows so the next sync cycle retries them cleanly.
     */
    suspend fun retryAllQuarantined(accountId: String): Int {
        val items = outboxStore.getQuarantined(accountId)
        for (item in items) {
            outboxStore.deleteQuarantine(accountId, item.recordType, item.recordId)
        }
        backoffAttempts = 0
        nextAllowedAttemptAt = 0L
        refreshStatus(accountId)
        return items.size
    }

    private suspend fun updateStatus(accountId: String, kind: SyncStateKind, errorFa: String? = null) {
        _status.value = SyncStatus(
            kind = kind,
            pendingOutboxCount = outboxStore.countOutbox(accountId),
            quarantinedCount = outboxStore.countQuarantined(accountId),
            lastAttemptAt = System.currentTimeMillis(),
            lastErrorFa = errorFa,
            lastPushAt = lastPushAtMillis,
            lastPullAt = lastPullAtMillis
        )
    }

    companion object {
        /** M-04: how far behind the stored cursor each pull re-reads. */
        const val PULL_OVERLAP_SEQ: Long = 1_000L

        fun pullStartSeq(storedCursor: Long): Long =
            (storedCursor - PULL_OVERLAP_SEQ).coerceAtLeast(0L)

        fun computeBackoffMs(attempt: Int): Long {
            val base = 5_000L
            val shifted = base shl attempt.coerceIn(0, 8)
            return shifted.coerceAtMost(15 * 60_000L)
        }
    }
}
