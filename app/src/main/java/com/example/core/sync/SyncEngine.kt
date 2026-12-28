package com.example.core.sync

import com.example.core.account.*
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.data.SyncDao
import com.example.core.data.SyncMetaEntity
import com.example.core.data.SyncOutboxEntity
import com.example.core.data.SyncQuarantineEntity
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.SafeLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val error: AppError? = null
)

/** Persistent storage abstraction for encrypted sync outbox, quarantine, and pull watermark. */
interface SyncOutboxStore {
    suspend fun upsertOutbox(envelope: EncryptedEnvelope, enqueuedAt: Long)
    suspend fun getOutboxBatch(accountId: String, limit: Int): List<EncryptedEnvelope>
    suspend fun deleteOutbox(accountId: String, recordType: String, recordId: String)
    suspend fun deleteOutboxIfVersion(accountId: String, recordType: String, recordId: String, version: Long): Int
    suspend fun countOutbox(accountId: String): Int

    suspend fun upsertQuarantine(accountId: String, record: QuarantinedRecord)
    suspend fun getQuarantined(accountId: String): List<QuarantinedRecord>
    suspend fun countQuarantined(accountId: String): Int

    suspend fun getLastPulledAt(accountId: String): Long
    suspend fun setLastPulledAt(accountId: String, timestamp: Long)
    suspend fun getLastPulledSeq(accountId: String): Long
    suspend fun setLastPulledSeq(accountId: String, seq: Long, timestamp: Long)
}

/** Room-backed persistent encrypted outbox surviving process restarts inside SQLCipher DB. */
class RoomSyncOutboxStore(
    private val syncDaoProvider: () -> SyncDao?
) : SyncOutboxStore {
    override suspend fun upsertOutbox(envelope: EncryptedEnvelope, enqueuedAt: Long) {
        val dao = syncDaoProvider() ?: return
        dao.upsertOutboxItem(
            SyncOutboxEntity(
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
        syncDaoProvider()?.upsertQuarantine(
            SyncQuarantineEntity(
                accountId = accountId,
                recordType = record.recordType,
                recordId = record.recordId,
                reasonFa = record.reasonFa,
                timestamp = record.timestamp
            )
        )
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
        val seq = getLastPulledSeq(accountId)
        syncDaoProvider()?.upsertMeta(SyncMetaEntity(accountId, timestamp, seq))
    }

    override suspend fun getLastPulledSeq(accountId: String): Long =
        syncDaoProvider()?.getLastPulledSeq(accountId) ?: 0L

    override suspend fun setLastPulledSeq(accountId: String, seq: Long, timestamp: Long) {
        syncDaoProvider()?.upsertMeta(SyncMetaEntity(accountId, timestamp, seq))
    }
}

/** Pure JVM in-memory outbox store used solely for fast unit tests. */
class InMemorySyncOutboxStore : SyncOutboxStore {
    private val outbox = linkedMapOf<String, Pair<Long, EncryptedEnvelope>>()
    private val quarantine = linkedMapOf<String, Pair<String, QuarantinedRecord>>()
    private val watermarks = mutableMapOf<String, Long>()
    private val seqWatermarks = mutableMapOf<String, Long>()

    override suspend fun upsertOutbox(envelope: EncryptedEnvelope, enqueuedAt: Long) {
        outbox["${envelope.accountId}|${envelope.recordType}|${envelope.recordId}"] = enqueuedAt to envelope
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

    private var backoffAttempts: Int = 0
    private var nextAllowedAttemptAt: Long = 0L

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
            quarantinedCount = quar
        )
    }

    suspend fun enqueueEncrypted(
        record: PlainSyncRecord,
        dek: ByteArray,
        deviceId: String
    ): AppResult<EncryptedEnvelope> {
        val rawBytes = record.jsonPayload.toByteArray(Charsets.UTF_8)
        if (rawBytes.size > maxPayloadBytes) {
            val q = QuarantinedRecord(
                recordType = record.recordType,
                recordId = record.recordId,
                reasonFa = "حجم رکورد بیش از حد مجاز همگام‌سازی است و در صف قرنطینه شد.",
                timestamp = System.currentTimeMillis()
            )
            outboxStore.upsertQuarantine(record.accountId, q)
            updateStatus(record.accountId, SyncStateKind.LOCAL_MODE, q.reasonFa)
            return AppResult.Err(AppError.CorruptRecord(record.recordType))
        }
        val payload = CryptoEngine.encryptString(record.jsonPayload, dek)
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
        updateStatus(record.accountId, if (isCloudConfigured) SyncStateKind.QUEUED_WAITING else SyncStateKind.LOCAL_MODE)
        return AppResult.Ok(env)
    }

    /**
     * Drains the persistent outbox in bounded batches against [remoteStore] (mock local today,
     * Supabase later) and pulls + decrypts remote updates since the persisted watermark,
     * quarantining any unreadable ciphertext without stalling sync.
     */
    suspend fun syncOnce(
        accountId: String,
        deviceId: String,
        dek: ByteArray,
        isOnWifi: Boolean,
        wifiOnly: Boolean,
        force: Boolean = false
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

        // Push in bounded batches from persistent outbox
        while (true) {
            val batch = outboxStore.getOutboxBatch(accountId, batchSize)
            if (batch.isEmpty()) break
            when (val res = remoteStore.pushBatch(accountId, deviceId, batch)) {
                is AppResult.Ok -> {
                    // T14: Delete ONLY if the outbox row still holds the exact version we just pushed
                    // so concurrent newer local edits are never wiped!
                    var deletedAny = false
                    for (env in batch) {
                        val deleted = outboxStore.deleteOutboxIfVersion(
                            env.accountId, env.recordType, env.recordId, env.version
                        )
                        if (deleted > 0) deletedAny = true
                    }
                    totalPushed += res.value.size
                    if (!deletedAny && batch.isNotEmpty()) break // Avoid infinite loop if every row advanced concurrently
                }
                is AppResult.Err -> {
                    backoffAttempts++
                    nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
                    updateStatus(accountId, SyncStateKind.FAILED_RETRY, res.error.userMessageFa)
                    return SyncCycleResult(totalPushed, emptyList(), outboxStore.getQuarantined(accountId), res.error)
                }
            }
        }

        // Pull and decrypt remote records using paginated monotonic serverSeq cursor (T14)
        var watermark = outboxStore.getLastPulledAt(accountId)
        var seqCursor = outboxStore.getLastPulledSeq(accountId)
        val pulledPlain = mutableListOf<PlainSyncRecord>()
        var pageLoops = 0
        while (pageLoops < 100) {
            pageLoops++
            when (val pullRes = remoteStore.pullSinceSeq(accountId, deviceId, seqCursor, batchSize)) {
                is AppResult.Ok -> {
                    val page = pullRes.value
                    if (page.isEmpty()) break
                    var advanced = false
                    for (env in page) {
                        val decrypted = CryptoEngine.decryptString(
                            CipherPayload(env.ciphertextBase64, env.ivBase64),
                            dek
                        )
                        when (decrypted) {
                            is AppResult.Ok -> {
                                pulledPlain.add(
                                    PlainSyncRecord(
                                        accountId = env.accountId,
                                        recordType = env.recordType,
                                        recordId = env.recordId,
                                        jsonPayload = decrypted.value,
                                        version = env.version,
                                        updatedAt = env.updatedAt,
                                        deleted = env.deleted,
                                        originDeviceId = env.originDeviceId
                                    )
                                )
                            }
                            is AppResult.Err -> {
                                val q = QuarantinedRecord(
                                    recordType = env.recordType,
                                    recordId = env.recordId,
                                    reasonFa = "این رکورد با کلید فعلی رمزگشایی نشد و قرنطینه گردید.",
                                    timestamp = now
                                )
                                outboxStore.upsertQuarantine(accountId, q)
                                SafeLogger.w("Sync", "Quarantined unreadable record type=${env.recordType}")
                            }
                        }
                        if (env.updatedAt > watermark) {
                            watermark = env.updatedAt
                        }
                        if (env.serverSeq > seqCursor) {
                            seqCursor = env.serverSeq
                            advanced = true
                        }
                    }
                    outboxStore.setLastPulledSeq(accountId, seqCursor, watermark)
                    if (page.size < batchSize || !advanced) break
                }
                is AppResult.Err -> {
                    backoffAttempts++
                    nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
                    updateStatus(accountId, SyncStateKind.FAILED_RETRY, pullRes.error.userMessageFa)
                    return SyncCycleResult(totalPushed, pulledPlain, outboxStore.getQuarantined(accountId), pullRes.error)
                }
            }
        }
        backoffAttempts = 0
        nextAllowedAttemptAt = 0L
        val finalKind = if (isCloudConfigured) SyncStateKind.MOCK_UP_TO_DATE else SyncStateKind.LOCAL_MODE
        updateStatus(accountId, finalKind)
        return SyncCycleResult(totalPushed, pulledPlain, outboxStore.getQuarantined(accountId))
    }

    suspend fun pendingCount(accountId: String): Int = outboxStore.countOutbox(accountId)
    suspend fun quarantinedRecords(accountId: String): List<QuarantinedRecord> = outboxStore.getQuarantined(accountId)
    suspend fun lastPulledAt(accountId: String): Long = outboxStore.getLastPulledAt(accountId)
    suspend fun lastPulledSeq(accountId: String): Long = outboxStore.getLastPulledSeq(accountId)

    private suspend fun updateStatus(accountId: String, kind: SyncStateKind, errorFa: String? = null) {
        _status.value = SyncStatus(
            kind = kind,
            pendingOutboxCount = outboxStore.countOutbox(accountId),
            quarantinedCount = outboxStore.countQuarantined(accountId),
            lastAttemptAt = System.currentTimeMillis(),
            lastErrorFa = errorFa
        )
    }

    companion object {
        fun computeBackoffMs(attempt: Int): Long {
            val base = 5_000L
            val shifted = base shl attempt.coerceIn(0, 8)
            return shifted.coerceAtMost(15 * 60_000L)
        }
    }
}
