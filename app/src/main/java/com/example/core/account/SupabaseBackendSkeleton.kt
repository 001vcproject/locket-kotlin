package com.example.core.account

import com.example.core.config.SupabaseConfig
import com.example.core.util.AppError
import com.example.core.util.AppResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * SUPABASE IMPLEMENTATION SKELETON (Plug-in point for future server connection).
 *
 * Switching from [LocalMockBackend] to this class in `AppContainer.kt` is a single
 * configuration change once `SupabaseConfig` is populated and the SQL migration in
 * `supabase/migrations/0001_locket_schema.sql` has been applied to your project.
 *
 * Every method honestly reports [AppError.ServerNotConfigured] until wired.
 */
class SupabaseBackendSkeleton(
    private val projectUrl: String = SupabaseConfig.PROJECT_URL,
    private val anonKey: String = SupabaseConfig.PUBLISHABLE_ANON_KEY
) : AuthPort, AccountAdminPort, RemoteStorePort, RealtimePort, DeviceSessionPort {

    override val isCloudConnected: Boolean
        get() = SupabaseConfig.isConfigured

    private fun notReady(): AppResult<Nothing> = AppResult.Err(AppError.ServerNotConfigured)

    override suspend fun hasAnyAccount(): Boolean = false

    override suspend fun register(
        email: String, password: String, displayName: String, inviteCode: String?, deviceName: String
    ): AppResult<Pair<AuthSession, String>> {
        // TODO(Supabase): POST /auth/v1/signup then call RPC public.register_locket_profile()
        //  and upsert public.key_wraps + public.devices using caller JWT.
        return notReady()
    }

    override suspend fun signIn(
        email: String, password: String, deviceName: String
    ): AppResult<AuthSession> {
        // TODO(Supabase): POST /auth/v1/token?grant_type=password, fetch public.key_wraps,
        //  unwrap DEK locally with password-derived KEK, register device in public.devices.
        return notReady()
    }

    override suspend fun changePassword(
        accountId: String, currentPassword: String, newPassword: String
    ): AppResult<Unit> {
        // TODO(Supabase): Re-authenticate, re-wrap DEK locally with new password, update key_wraps + auth password.
        return notReady()
    }

    override suspend fun resetPasswordWithRecoveryKey(
        email: String, recoveryKey: String, newPassword: String
    ): AppResult<AuthSession> {
        // TODO(Supabase): Unwrap recovery_wrapped_dek locally, re-wrap with new password, update auth password.
        return notReady()
    }

    override suspend fun requestEmailVerification(accountId: String): AppResult<Unit> {
        // TODO(Supabase): Trigger email verification only when SMTP is configured.
        return notReady()
    }

    override suspend fun requestEmailPasswordReset(email: String): AppResult<Unit> {
        // TODO(Supabase): POST /auth/v1/recover with SupabaseConfig.AUTH_REDIRECT_URL.
        return notReady()
    }

    override suspend fun signOut(accountId: String, deviceId: String): AppResult<Unit> = notReady()

    override suspend fun getProfile(accountId: String): AppResult<AccountProfile> = notReady()

    override suspend fun updateProfile(accountId: String, displayName: String): AppResult<AccountProfile> {
        // TODO(Supabase): PATCH /rest/v1/profiles?id=eq.<accountId>
        return notReady()
    }

    override suspend fun createInvite(adminAccountId: String, invitedEmail: String): AppResult<CreatedInvite> {
        // TODO(Supabase): INSERT into public.invites (code_hash only, 30-day expiry).
        return notReady()
    }

    override suspend fun listInvites(adminAccountId: String): AppResult<List<InviteRecord>> = notReady()
    override suspend fun revokeInvite(adminAccountId: String, inviteId: String): AppResult<Unit> = notReady()

    override suspend fun pushBatch(
        accountId: String, deviceId: String, envelopes: List<EncryptedEnvelope>
    ): AppResult<List<EncryptedEnvelope>> {
        // TODO(Supabase): Upsert encrypted envelopes into public.sync_records with X-Locket-Device-Id header.
        return notReady()
    }

    override suspend fun pullSince(
        accountId: String, deviceId: String, sinceUpdatedAt: Long
    ): AppResult<List<EncryptedEnvelope>> {
        // TODO(Supabase): SELECT * FROM public.sync_records WHERE updated_at > sinceUpdatedAt ORDER BY updated_at ASC.
        return notReady()
    }

    override suspend fun inspectRawStoredEnvelopes(accountId: String): List<EncryptedEnvelope> = emptyList()

    override fun observeChanges(accountId: String): Flow<EncryptedEnvelope> {
        // TODO(Supabase): Subscribe to Realtime postgres_changes on public.sync_records while foregrounded.
        return emptyFlow()
    }

    override fun startForeground() = Unit
    override fun stop() = Unit

    override suspend fun listDevices(accountId: String, currentDeviceId: String): AppResult<List<DeviceSession>> = notReady()
    override suspend fun renameDevice(accountId: String, deviceId: String, newName: String): AppResult<Unit> = notReady()
    override suspend fun revokeDevice(accountId: String, deviceId: String): AppResult<Unit> = notReady()
    override suspend fun signOutEverywhere(accountId: String, keepDeviceId: String?): AppResult<Unit> = notReady()
    override suspend fun isDeviceRevoked(accountId: String, deviceId: String): Boolean = false
}
