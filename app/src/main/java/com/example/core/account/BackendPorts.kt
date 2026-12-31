package com.example.core.account

import com.example.core.crypto.WrappedKey
import com.example.core.util.AppError
import com.example.core.util.AppResult
import kotlinx.coroutines.flow.Flow

enum class AccountRole { MAIN_ADMIN, MEMBER }

data class AccountProfile(
    val id: String,
    val email: String,
    val displayName: String,
    val avatarInitial: String,
    val role: AccountRole,
    val emailVerified: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

data class AccountKeyBundle(
    val accountId: String,
    val passwordWrap: WrappedKey,
    val recoveryWrap: WrappedKey,
    val keyVersion: Int = 1
)

data class InviteRecord(
    val id: String,
    val invitedEmail: String,
    val codeHash: String,
    val createdBy: String,
    val expiresAt: Long,
    val usedBy: String? = null,
    val usedAt: Long? = null,
    val revokedAt: Long? = null,
    val createdAt: Long
) {
    fun isUsable(nowMillis: Long): Boolean =
        usedAt == null && revokedAt == null && expiresAt > nowMillis
}

data class CreatedInvite(
    val record: InviteRecord,
    val plainCodeOnce: String
)

data class DeviceSession(
    val id: String,
    val accountId: String,
    val deviceName: String,
    val platform: String = "android",
    val lastSeenAt: Long,
    val firstSeenAt: Long = lastSeenAt,
    val revokedAt: Long? = null,
    val isCurrent: Boolean = false
)

/**
 * Sync envelope holding ONLY device-encrypted ciphertext.
 * Neither LocalMockBackend nor a future Supabase backend ever sees readable data.
 *
 * [ciphertextBase64] is base64 AES-256-GCM output; records written by
 * current builds additionally carry the `locket-sync-v2:` marker prefix
 * and are AAD-bound to the envelope metadata (see SyncRecordCrypto).
 * Legacy unprefixed ciphertexts remain readable.
 */
data class EncryptedEnvelope(
    val accountId: String,
    val recordType: String,
    val recordId: String,
    val ciphertextBase64: String,
    val ivBase64: String,
    val version: Long,
    val updatedAt: Long,
    val deleted: Boolean,
    val originDeviceId: String,
    val serverSeq: Long = 0L
)

data class AuthSession(
    val profile: AccountProfile,
    val deviceId: String,
    val dek: ByteArray
)

enum class SyncStateKind {
    LOCAL_MODE,
    NOT_CONNECTED,
    QUEUED_WAITING,
    SYNCING,
    OFFLINE,
    WAITING_WIFI,
    FAILED_RETRY,
    MOCK_UP_TO_DATE
}

data class SyncStatus(
    val kind: SyncStateKind,
    val pendingOutboxCount: Int = 0,
    val quarantinedCount: Int = 0,
    val lastAttemptAt: Long? = null,
    val lastPushAt: Long? = null,
    val lastPullAt: Long? = null,
    val lastErrorFa: String? = null
) {
    val labelFa: String
        get() = when (kind) {
            SyncStateKind.LOCAL_MODE -> "حالت محلی (همگام‌سازی هنوز متصل نشده است)"
            SyncStateKind.NOT_CONNECTED -> "همگام‌سازی ابری متصل نیست"
            SyncStateKind.QUEUED_WAITING -> "تغییرات در صف همگام‌سازی محلی"
            SyncStateKind.SYNCING -> "در حال همگام‌سازی..."
            SyncStateKind.OFFLINE -> "آفلاین — داده‌ها روی گوشی ذخیره شده‌اند"
            SyncStateKind.WAITING_WIFI -> "در انتظار وای‌فای برای همگام‌سازی"
            SyncStateKind.FAILED_RETRY -> "خطای همگام‌سازی — آماده تلاش مجدد"
            SyncStateKind.MOCK_UP_TO_DATE -> "همگام‌سازی به‌روز است"
        }
}

/** Port 1: Authentication, key wrapping, recovery, and email flow state. */
interface AuthPort {
    val isCloudConnected: Boolean
    suspend fun hasAnyAccount(): Boolean
    suspend fun register(
        email: String,
        password: String,
        displayName: String,
        inviteCode: String?,
        deviceName: String
    ): AppResult<Pair<AuthSession, String /* one-time recovery key */>>

    suspend fun signIn(
        email: String,
        password: String,
        deviceName: String
    ): AppResult<AuthSession>

    /**
     * C-01: re-wraps the account DEK under a freshly generated recovery key
     * and returns the new key (shown once). Used when setup was interrupted
     * by process death after the original key was displayed: the old key is
     * invalidated. [dek] must be the authenticated session DEK.
     */
    suspend fun regenerateRecoveryKey(
        accountId: String,
        dek: ByteArray
    ): AppResult<String> =
        AppResult.Err(com.example.core.util.AppError.ServerNotConfigured)

    suspend fun changePassword(
        accountId: String,
        currentPassword: String,
        newPassword: String
    ): AppResult<Unit>

    suspend fun resetPasswordWithRecoveryKey(
        email: String,
        recoveryKey: String,
        newPassword: String
    ): AppResult<AuthSession>

    suspend fun requestEmailVerification(accountId: String): AppResult<Unit>
    suspend fun requestEmailPasswordReset(email: String): AppResult<Unit>
    suspend fun signOut(accountId: String, deviceId: String): AppResult<Unit>
}

/** Port 2: Profile editing & main-admin invite management. */
interface AccountAdminPort {
    suspend fun getProfile(accountId: String): AppResult<AccountProfile>
    suspend fun updateProfile(
        accountId: String,
        displayName: String
    ): AppResult<AccountProfile>

    suspend fun createInvite(
        adminAccountId: String,
        invitedEmail: String
    ): AppResult<CreatedInvite>

    suspend fun listInvites(adminAccountId: String): AppResult<List<InviteRecord>>
    suspend fun revokeInvite(adminAccountId: String, inviteId: String): AppResult<Unit>
}

/**
 * Typed per-row outcome for a sync push (C-02).
 * Only [Accepted] rows may be deleted from the local outbox.
 */
sealed interface PushRowResult {
    val envelope: EncryptedEnvelope

    data class Accepted(
        override val envelope: EncryptedEnvelope,
        val stored: EncryptedEnvelope
    ) : PushRowResult

    data class Superseded(
        override val envelope: EncryptedEnvelope,
        val reasonFa: String
    ) : PushRowResult

    data class RetryableFailure(
        override val envelope: EncryptedEnvelope,
        val error: AppError
    ) : PushRowResult

    data class PermanentFailure(
        override val envelope: EncryptedEnvelope,
        val error: AppError
    ) : PushRowResult
}

/** Port 3: Ciphertext-only remote record storage. */
interface RemoteStorePort {
    suspend fun pushBatch(
        accountId: String,
        deviceId: String,
        envelopes: List<EncryptedEnvelope>
    ): AppResult<List<EncryptedEnvelope>>

    /**
     * C-02: Per-row typed push contract so callers never mistake validation,
     * auth, quota, schema mismatch, or clock skew failures for accepted writes.
     */
    suspend fun pushBatchTyped(
        accountId: String,
        deviceId: String,
        envelopes: List<EncryptedEnvelope>
    ): AppResult<List<PushRowResult>> {
        if (envelopes.isEmpty()) return AppResult.Ok(emptyList())
        return when (val res = pushBatch(accountId, deviceId, envelopes)) {
            is AppResult.Ok -> {
                val acceptedByKey = res.value.associateBy { "${it.accountId}|${it.recordType}|${it.recordId}" }
                AppResult.Ok(
                    envelopes.map { env ->
                        val stored = acceptedByKey["${env.accountId}|${env.recordType}|${env.recordId}"]
                        if (stored != null) PushRowResult.Accepted(env, stored)
                        else PushRowResult.RetryableFailure(env, AppError.ServerUnavailable)
                    }
                )
            }
            is AppResult.Err -> AppResult.Err(res.error)
        }
    }

    suspend fun pullSince(
        accountId: String,
        deviceId: String,
        sinceUpdatedAt: Long
    ): AppResult<List<EncryptedEnvelope>>

    /** T14: Monotonic server sequence cursor pull (no same-millisecond skips or duplicates). */
    suspend fun pullSinceSeq(
        accountId: String,
        deviceId: String,
        sinceSeq: Long,
        limit: Int = 50
    ): AppResult<List<EncryptedEnvelope>> = pullSince(accountId, deviceId, sinceSeq)

    /** Diagnostic/test hook returning raw stored envelopes (always ciphertext). */
    suspend fun inspectRawStoredEnvelopes(accountId: String): List<EncryptedEnvelope>
}

/** Port 4: Foreground-only realtime change notifications. */
interface RealtimePort {
    fun observeChanges(accountId: String): Flow<EncryptedEnvelope>
    fun startForeground()
    fun stop()
}

/** Port 5: Device/session listing, rename, revoke, and sign-out everywhere. */
interface DeviceSessionPort {
    suspend fun listDevices(accountId: String, currentDeviceId: String): AppResult<List<DeviceSession>>
    suspend fun renameDevice(accountId: String, deviceId: String, newName: String): AppResult<Unit>
    suspend fun revokeDevice(accountId: String, deviceId: String): AppResult<Unit>
    suspend fun signOutEverywhere(accountId: String, keepDeviceId: String? = null): AppResult<Unit>
    suspend fun isDeviceRevoked(accountId: String, deviceId: String): Boolean
}
