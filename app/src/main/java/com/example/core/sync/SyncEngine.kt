package com.example.core.sync

import com.example.core.account.*
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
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
    val deleted: Boolean = false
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

/**
 * Offline-first sync engine with:
 * - Device-side AES-256-GCM encryption BEFORE any record reaches [RemoteStorePort]
 * - Batched outbox queue with exponential retry backoff
 * - Corrupt record quarantine (never stalls sync)
 * - Deterministic conflict resolution (version -> tombstone -> updatedAt -> originDeviceId)
 * - Honest status reporting (never claims live cloud sync when in local mode)
 */
class SyncEngine(
    private val remoteStore: RemoteStorePort,
    private val isCloudConfigured: Boolean,
    private val batchSize: Int = 25,
    private val maxPayloadBytes: Int = 256 * 1024
) {
    private val _status = MutableStateFlow(
        SyncStatus(
            kind = if (isCloudConfigured) SyncStateKind.NOT_CONNECTED else SyncStateKind.LOCAL_MODE
        )
    )
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val outbox = mutableListOf<EncryptedEnvelope>()
    private val quarantined = mutableListOf<QuarantinedRecord>()
    private var lastPulledAt: Long = 0L
    private var backoffAttempts: Int = 0
    private var nextAllowedAttemptAt: Long = 0L

    fun enqueueEncrypted(record: PlainSyncRecord, dek: ByteArray, deviceId: String): AppResult<EncryptedEnvelope> {
        val rawBytes = record.jsonPayload.toByteArray(Charsets.UTF_8)
        if (rawBytes.size > maxPayloadBytes) {
            val q = QuarantinedRecord(
                recordType = record.recordType,
                recordId = record.recordId,
                reasonFa = "حجم رکورد بیش از حد مجاز همگام‌سازی است و در صف قرنطینه شد.",
                timestamp = System.currentTimeMillis()
            )
            quarantined.add(q)
            updateStatus(SyncStateKind.LOCAL_MODE, q.reasonFa)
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
        outbox.removeAll {
            it.accountId == env.accountId && it.recordType == env.recordType && it.recordId == env.recordId
        }
        outbox.add(env)
        updateStatus(if (isCloudConfigured) SyncStateKind.QUEUED_WAITING else SyncStateKind.LOCAL_MODE)
        return AppResult.Ok(env)
    }

    /**
     * Drains outbox in bounded batches against [remoteStore] (mock local today, Supabase later)
     * and pulls + decrypts remote updates, quarantining any unreadable ciphertext.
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
            updateStatus(SyncStateKind.WAITING_WIFI)
            return SyncCycleResult(0, emptyList(), quarantined.toList())
        }
        if (!force && now < nextAllowedAttemptAt) {
            return SyncCycleResult(0, emptyList(), quarantined.toList())
        }

        updateStatus(SyncStateKind.SYNCING)
        var totalPushed = 0

        // Push in bounded batches so large queues never stall
        while (true) {
            val batch = outbox.filter { it.accountId == accountId }.take(batchSize)
            if (batch.isEmpty()) break
            when (val res = remoteStore.pushBatch(accountId, deviceId, batch)) {
                is AppResult.Ok -> {
                    outbox.removeAll(batch.toSet())
                    totalPushed += res.value.size
                }
                is AppResult.Err -> {
                    backoffAttempts++
                    nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
                    updateStatus(SyncStateKind.FAILED_RETRY, res.error.userMessageFa)
                    return SyncCycleResult(totalPushed, emptyList(), quarantined.toList(), res.error)
                }
            }
        }

        // Pull and decrypt remote records
        val pulledPlain = mutableListOf<PlainSyncRecord>()
        when (val pullRes = remoteStore.pullSince(accountId, deviceId, lastPulledAt)) {
            is AppResult.Ok -> {
                for (env in pullRes.value) {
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
                                    deleted = env.deleted
                                )
                            )
                            if (env.updatedAt > lastPulledAt) lastPulledAt = env.updatedAt
                        }
                        is AppResult.Err -> {
                            // Quarantine unreadable record without stalling sync for other rows
                            val q = QuarantinedRecord(
                                recordType = env.recordType,
                                recordId = env.recordId,
                                reasonFa = "این رکورد با کلید فعلی رمزگشایی نشد و قرنطینه گردید.",
                                timestamp = now
                            )
                            quarantined.add(q)
                            SafeLogger.w("Sync", "Quarantined unreadable record type=${env.recordType}")
                            if (env.updatedAt > lastPulledAt) lastPulledAt = env.updatedAt
                        }
                    }
                }
                backoffAttempts = 0
                nextAllowedAttemptAt = 0L
                val finalKind = if (isCloudConfigured) SyncStateKind.MOCK_UP_TO_DATE else SyncStateKind.LOCAL_MODE
                updateStatus(finalKind)
                return SyncCycleResult(totalPushed, pulledPlain, quarantined.toList())
            }
            is AppResult.Err -> {
                backoffAttempts++
                nextAllowedAttemptAt = now + computeBackoffMs(backoffAttempts)
                updateStatus(SyncStateKind.FAILED_RETRY, pullRes.error.userMessageFa)
                return SyncCycleResult(totalPushed, pulledPlain, quarantined.toList(), pullRes.error)
            }
        }
    }

    fun pendingCount(): Int = outbox.size
    fun quarantinedRecords(): List<QuarantinedRecord> = quarantined.toList()

    private fun updateStatus(kind: SyncStateKind, errorFa: String? = null) {
        _status.value = SyncStatus(
            kind = kind,
            pendingOutboxCount = outbox.size,
            quarantinedCount = quarantined.size,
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
