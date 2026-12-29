package com.example

import com.example.core.account.EncryptedEnvelope
import com.example.core.account.SupabaseBackend
import com.example.core.account.SupabaseSessionStore
import com.example.core.account.SupabaseTransport
import com.example.core.crypto.CryptoEngine
import com.example.core.util.AppError
import com.example.core.util.AppResult
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SupabaseBackendTest {

    private class MemoryStore : SupabaseSessionStore {
        var value: String? = null
        override fun load(): String? = value
        override fun save(json: String?) {
            value = json
        }
    }

    private data class Call(
        val method: String,
        val url: String,
        val body: String?,
        val headers: Map<String, String> = emptyMap()
    )

    private class FakeTransport(
        val handler: (Call) -> SupabaseTransport.Response
    ) : SupabaseTransport {
        val calls = mutableListOf<Call>()
        override fun request(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String?
        ): SupabaseTransport.Response {
            val call = Call(method, url, body, headers)
            calls.add(call)
            return handler(call)
        }
    }

    private val uid = "11111111-1111-1111-1111-111111111111"
    private val deviceId = "dddddddd-dddd-dddd-dddd-dddddddddddd"

    private fun authBody(email: String = "owner@example.test"): String =
        JSONObject()
            .put("access_token", "access-token")
            .put("refresh_token", "refresh-token")
            .put("expires_in", 3600)
            .put("user", JSONObject().put("id", uid).put("email", email))
            .toString()

    private fun profileBody(role: String = "main_admin"): String =
        JSONArray().put(
            JSONObject()
                .put("id", uid).put("email", "owner@example.test")
                .put("display_name", "مالک").put("avatar_initial", "م")
                .put("role", role).put("created_at", 1000L).put("updated_at", 1000L)
        ).toString()

    private fun deviceBody(): String =
        JSONObject().put("id", deviceId).put("account_id", uid)
            .put("device_name", "Phone").put("platform", "android")
            .put("last_seen_at", 1000L).put("created_at", 1000L).toString()

    private fun backend(transport: FakeTransport, store: MemoryStore = MemoryStore()) =
        SupabaseBackend(
            projectUrl = "https://example.supabase.co",
            anonKey = "anon-key",
            transport = transport,
            sessionStore = store,
            kdfIterations = 10_000
        )

    @Test
    fun `register first account becomes main admin and stores only wraps`() = runTest {
        val store = MemoryStore()
        val transport = FakeTransport { call ->
            when {
                call.url.endsWith("/auth/v1/signup") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(
                        201,
                        JSONArray().put(JSONObject().put("account_id", uid)).toString()
                    )
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val res = backend(transport, store).register(
            "Owner@Example.test", "password-123", "مالک", null, "Phone"
        )
        assertTrue(res is AppResult.Ok)
        val (session, recovery) = (res as AppResult.Ok).value
        assertEquals(uid, session.profile.id)
        assertEquals(deviceId, session.deviceId)
        assertEquals(32, session.dek.size)
        assertTrue(recovery.isNotBlank())
        val wrapCall = transport.calls.first { it.url.contains("/rest/v1/key_wraps") }
        val row = JSONObject(wrapCall.body!!)
        assertTrue(row.getString("password_wrap_iv").isNotBlank())
        assertTrue(row.getString("recovery_wrap_iv").isNotBlank())
        assertFalse(wrapCall.body!!.contains("password-123"))
        // Registration wrap insert is insert-only, never an upsert.
        assertEquals("return=representation", wrapCall.headers["Prefer"])
        assertNotNull(store.value)
        assertTrue(store.value!!.contains("refresh-token"))
    }

    @Test
    fun `register invite gate errors map honestly`() = runTest {
        val transport = FakeTransport {
            SupabaseTransport.Response(
                403, """{"error":{"http_code":403,"message":"invite_required"}}"""
            )
        }
        val noCode = backend(transport).register(
            "a@example.test", "password-123", "الف", null, "Phone"
        )
        assertEquals(AppError.InviteRequired, (noCode as AppResult.Err).error)
        val badCode = backend(transport).register(
            "a@example.test", "password-123", "الف", "XXXX-XXXX", "Phone"
        )
        assertEquals(AppError.InviteInvalidOrExpired, (badCode as AppResult.Err).error)
    }

    @Test
    fun `sign in unwraps DEK from server key wraps`() = runTest {
        val dek = CryptoEngine.generateDek()
        val pwWrap = CryptoEngine.wrapDekWithSecret(dek, "password-123", 10_000)
        val recWrap = CryptoEngine.wrapDekWithSecret(dek, "RECOVERY", 10_000)
        val wraps = JSONArray().put(
            JSONObject()
                .put("account_id", uid)
                .put("password_wrapped_dek", pwWrap.wrappedBase64)
                .put("password_kdf_salt", pwWrap.saltBase64)
                .put("password_kdf_iterations", pwWrap.iterations)
                .put("password_wrap_iv", pwWrap.ivBase64)
                .put("recovery_wrapped_dek", recWrap.wrappedBase64)
                .put("recovery_kdf_salt", recWrap.saltBase64)
                .put("recovery_kdf_iterations", recWrap.iterations)
                .put("recovery_wrap_iv", recWrap.ivBase64)
                .put("key_version", 1)
        ).toString()
        val transport = FakeTransport { call ->
            when {
                call.url.contains("grant_type=password") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody("member"))
                call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(200, wraps)
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val res = backend(transport).signIn("owner@example.test", "password-123", "Phone")
        assertTrue(res is AppResult.Ok)
        assertArrayEquals(dek, (res as AppResult.Ok).value.dek)
    }

    @Test
    fun `push batch falls back per row and treats stale as superseded`() = runTest {
        val store = MemoryStore()
        var syncCalls = 0
        val transport = FakeTransport { call ->
            when {
                call.url.contains("grant_type=password") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.url.contains("/rest/v1/key_wraps") -> {
                    val dek = ByteArray(32) { 1 }
                    val w = CryptoEngine.wrapDekWithSecret(dek, "password-123", 10_000)
                    SupabaseTransport.Response(
                        200, JSONArray().put(
                            JSONObject()
                                .put("password_wrapped_dek", w.wrappedBase64)
                                .put("password_kdf_salt", w.saltBase64)
                                .put("password_kdf_iterations", w.iterations)
                                .put("password_wrap_iv", w.ivBase64)
                                .put("recovery_wrapped_dek", w.wrappedBase64)
                                .put("recovery_kdf_salt", w.saltBase64)
                                .put("recovery_kdf_iterations", w.iterations)
                                .put("recovery_wrap_iv", w.ivBase64)
                                .put("key_version", 1)
                        ).toString()
                    )
                }
                call.url.contains("/rest/v1/sync_records") -> {
                    syncCalls++
                    if (syncCalls == 1) {
                        SupabaseTransport.Response(
                            403, """{"message":"STALE_VERSION"}"""
                        )
                    } else if (call.body!!.contains("\"record_id\":\"r1\"")) {
                        SupabaseTransport.Response(
                            200, JSONArray().put(
                                JSONObject()
                                    .put("account_id", uid).put("record_type", "note")
                                    .put("record_id", "r1").put("ciphertext", "Y3Q=")
                                    .put("iv", "aXY=").put("version", 2L)
                                    .put("updated_at", 2000L).put("deleted", false)
                                    .put("origin_device_id", deviceId)
                                    .put("server_seq", 42L)
                            ).toString()
                        )
                    } else {
                        SupabaseTransport.Response(
                            403, """{"message":"sync_record_rollback"}"""
                        )
                    }
                }
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val b = backend(transport, store)
        val signIn = b.signIn("owner@example.test", "password-123", "Phone")
        assertTrue(signIn is AppResult.Ok)
        val envs = listOf(
            EncryptedEnvelope(uid, "note", "r1", "Y3Q=", "aXY=", 2L, 2000L, false, deviceId),
            EncryptedEnvelope(uid, "note", "r2", "Y3Q=", "aXY=", 1L, 2000L, false, deviceId)
        )
        val typed = b.pushBatchTyped(uid, deviceId, envs)
        assertTrue(typed is AppResult.Ok)
        val rows = (typed as AppResult.Ok).value
        assertEquals(2, rows.size)
        assertTrue(rows[0] is com.example.core.account.PushRowResult.Accepted)
        assertEquals(42L, (rows[0] as com.example.core.account.PushRowResult.Accepted).stored.serverSeq)
        assertTrue(rows[1] is com.example.core.account.PushRowResult.Superseded)
    }

    @Test
    fun `hasAnyAccount reflects bootstrap and fails safe offline`() = runTest {
        val fresh = backend(FakeTransport {
            SupabaseTransport.Response(200, "true")
        })
        assertFalse(fresh.hasAnyAccount())
        val taken = backend(FakeTransport {
            SupabaseTransport.Response(200, "false")
        })
        assertTrue(taken.hasAnyAccount())
        val offline = backend(FakeTransport { throw IOException("offline") })
        assertTrue(offline.hasAnyAccount())
    }

    @Test
    fun `isDeviceRevoked is false offline and true when server says revoked`() = runTest {
        val store = MemoryStore()
        val transport = FakeTransport { call ->
            when {
                call.url.contains("grant_type=password") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(200, "[]")
                call.url.contains("/rest/v1/devices") ->
                    SupabaseTransport.Response(
                        200, JSONArray().put(
                            JSONObject().put("revoked_at", 123456L)
                        ).toString()
                    )
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val b = backend(transport, store)
        // No session yet: unknown -> false (local unlock keeps working).
        assertFalse(b.isDeviceRevoked(uid, deviceId))
        b.signIn("owner@example.test", "password-123", "Phone")
        assertTrue(b.isDeviceRevoked(uid, deviceId))
    }

    @Test
    fun `email and recovery reset paths are honest errors`() = runTest {
        val b = backend(FakeTransport { SupabaseTransport.Response(500, "{}") })
        assertTrue(b.requestEmailPasswordReset("a@example.test") is AppResult.Err)
        assertTrue(b.requestEmailVerification(uid) is AppResult.Err)
        val reset = b.resetPasswordWithRecoveryKey(
            "a@example.test", "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789", "new-password-1"
        )
        assertTrue(reset is AppResult.Err)
        assertTrue(
            (reset as AppResult.Err).error.userMessageFa.contains("فعال نیست")
        )
    }

    @Test
    fun `createInvite returns server generated code once`() = runTest {
        val store = MemoryStore()
        val transport = FakeTransport { call ->
            when {
                call.url.contains("grant_type=password") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(200, "[]")
                call.url.contains("/rpc/create_invite") ->
                    SupabaseTransport.Response(
                        200, JSONArray().put(
                            JSONObject()
                                .put("id", "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee")
                                .put("invited_email", "member@example.test")
                                .put("plain_code", "0123ABCD-4567EF89-0123ABCD-4567EF89")
                                .put("expires_at", 9999L).put("created_at", 1000L)
                        ).toString()
                    )
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val b = backend(transport, store)
        b.signIn("owner@example.test", "password-123", "Phone")
        val res = b.createInvite(uid, "Member@Example.test")
        assertTrue(res is AppResult.Ok)
        val created = (res as AppResult.Ok).value
        assertEquals("0123ABCD-4567EF89-0123ABCD-4567EF89", created.plainCodeOnce)
        assertEquals("", created.record.codeHash)
    }
}
