package com.example

import com.example.core.account.EncryptedEnvelope
import com.example.core.account.RemoteStorePort
import com.example.core.crypto.CryptoEngine
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncRecordCrypto
import com.example.core.util.AppResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AAD v2 sync binding: new ciphertexts authenticate against their record
 * metadata (account/type/id/version/stamp/tombstone), legacy unbound
 * ciphertexts already on the server/in the outbox stay readable, and
 * neither stripping nor forging the version marker can unbind a record.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncAadBindingTest {

    private val accountId = "11111111-1111-1111-1111-111111111111"
    private val deviceId = "dddddddd-dddd-dddd-dddd-dddddddddddd"
    private val dek = CryptoEngine.generateDek()

    private fun record(
        recordId: String = "note-1",
        version: Long = 3L,
        updatedAt: Long = 1_750_000_000_000L,
        deleted: Boolean = false
    ) = PlainSyncRecord(
        accountId = accountId,
        recordType = "note",
        recordId = recordId,
        jsonPayload = """{"id":"$recordId","title":"محرمانه"}""",
        version = version,
        updatedAt = updatedAt,
        deleted = deleted,
        originDeviceId = deviceId
    )

    private fun envelopeOf(rec: PlainSyncRecord): EncryptedEnvelope {
        val payload = SyncRecordCrypto.encrypt(rec, dek)
        return EncryptedEnvelope(
            accountId = rec.accountId,
            recordType = rec.recordType,
            recordId = rec.recordId,
            ciphertextBase64 = payload.ciphertextBase64,
            ivBase64 = payload.ivBase64,
            version = rec.version,
            updatedAt = rec.updatedAt,
            deleted = rec.deleted,
            originDeviceId = deviceId,
            serverSeq = 7L
        )
    }

    @Test
    fun `new records are prefixed and decrypt only under their own metadata`() {
        val rec = record()
        val env = envelopeOf(rec)
        assertTrue(env.ciphertextBase64.startsWith(SyncRecordCrypto.V2_PREFIX))
        assertTrue(SyncRecordCrypto.isAadBound(env.ciphertextBase64))
        val plain = SyncRecordCrypto.decrypt(env, dek)
        assertTrue(plain is AppResult.Ok)
        assertEquals(rec.jsonPayload, (plain as AppResult.Ok).value)
    }

    @Test
    fun `tampering any bound metadata field fails authentication`() {
        val env = envelopeOf(record())
        val tampered = listOf(
            env.copy(accountId = "22222222-2222-2222-2222-222222222222"),
            env.copy(recordType = "reminder"),
            env.copy(recordId = "note-2"),
            env.copy(version = env.version + 1),
            env.copy(version = env.version - 1),
            env.copy(updatedAt = env.updatedAt + 1),
            env.copy(deleted = true)
        )
        for (bad in tampered) {
            assertTrue(
                "tampered envelope must not decrypt: $bad",
                SyncRecordCrypto.decrypt(bad, dek) is AppResult.Err
            )
        }
    }

    @Test
    fun `ciphertext transplanted onto another record fails`() {
        val donor = envelopeOf(record(recordId = "note-1"))
        val victim = envelopeOf(record(recordId = "note-2"))
        val transplanted = victim.copy(
            ciphertextBase64 = donor.ciphertextBase64,
            ivBase64 = donor.ivBase64
        )
        assertTrue(SyncRecordCrypto.decrypt(transplanted, dek) is AppResult.Err)
    }

    @Test
    fun `origin device and server seq are not bound so server rewrites stay readable`() {
        // Push may substitute the session device and the FK nulls the
        // column on device deletion; server_seq is assigned post-encrypt.
        val env = envelopeOf(record())
        val rewritten = env.copy(originDeviceId = "", serverSeq = 99L)
        assertTrue(SyncRecordCrypto.decrypt(rewritten, dek) is AppResult.Ok)
    }

    @Test
    fun `legacy unbound ciphertext from before AAD still decrypts`() {
        val rec = record()
        val legacy = CryptoEngine.encryptString(rec.jsonPayload, dek)
        assertFalse(legacy.ciphertextBase64.startsWith(SyncRecordCrypto.V2_PREFIX))
        val env = EncryptedEnvelope(
            accountId = rec.accountId,
            recordType = rec.recordType,
            recordId = rec.recordId,
            ciphertextBase64 = legacy.ciphertextBase64,
            ivBase64 = legacy.ivBase64,
            version = rec.version,
            updatedAt = rec.updatedAt,
            deleted = rec.deleted,
            originDeviceId = deviceId,
            serverSeq = 1L
        )
        val plain = SyncRecordCrypto.decrypt(env, dek)
        assertTrue(plain is AppResult.Ok)
        assertEquals(rec.jsonPayload, (plain as AppResult.Ok).value)
    }

    @Test
    fun `stripping or forging the version marker cannot unbind a record`() {
        val env = envelopeOf(record())
        val stripped = env.copy(
            ciphertextBase64 = env.ciphertextBase64.removePrefix(SyncRecordCrypto.V2_PREFIX)
        )
        assertTrue(SyncRecordCrypto.decrypt(stripped, dek) is AppResult.Err)

        val legacy = CryptoEngine.encryptString(record().jsonPayload, dek)
        val forged = env.copy(
            ciphertextBase64 = SyncRecordCrypto.V2_PREFIX + legacy.ciphertextBase64,
            ivBase64 = legacy.ivBase64
        )
        assertTrue(SyncRecordCrypto.decrypt(forged, dek) is AppResult.Err)

        val future = env.copy(
            ciphertextBase64 = "locket-sync-v3:" +
                env.ciphertextBase64.removePrefix(SyncRecordCrypto.V2_PREFIX)
        )
        assertTrue(SyncRecordCrypto.decrypt(future, dek) is AppResult.Err)
    }

    @Test
    fun `aad encoding cannot alias different metadata tuples`() {
        val a = SyncRecordCrypto.aadFor(accountId, "note", "x|3", 1L, 2L, false)
        val b = SyncRecordCrypto.aadFor(accountId, "note|x", "3", 1L, 2L, false)
        assertFalse(a.contentEquals(b))
        // Account UUID case is canonicalized (server renders lowercase).
        val upper = SyncRecordCrypto.aadFor(
            "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA", "note", "x", 1L, 2L, false
        )
        val lower = SyncRecordCrypto.aadFor(
            "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "note", "x", 1L, 2L, false
        )
        assertTrue(upper.contentEquals(lower))
    }

    private class FakeRemote : RemoteStorePort {
        val stored = linkedMapOf<String, EncryptedEnvelope>()
        private var seq = 0L
        override suspend fun pushBatch(
            accountId: String,
            deviceId: String,
            envelopes: List<EncryptedEnvelope>
        ): AppResult<List<EncryptedEnvelope>> {
            val out = envelopes.map { env ->
                val withSeq = env.copy(serverSeq = ++seq)
                stored["${env.accountId}|${env.recordType}|${env.recordId}"] = withSeq
                withSeq
            }
            return AppResult.Ok(out)
        }

        override suspend fun pullSince(
            accountId: String,
            deviceId: String,
            sinceUpdatedAt: Long
        ): AppResult<List<EncryptedEnvelope>> =
            AppResult.Ok(stored.values.filter { it.accountId == accountId })

        override suspend fun pullSinceSeq(
            accountId: String,
            deviceId: String,
            sinceSeq: Long,
            limit: Int
        ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(
            stored.values
                .filter { it.accountId == accountId && it.serverSeq > sinceSeq }
                .sortedBy { it.serverSeq }
                .take(limit)
        )

        override suspend fun inspectRawStoredEnvelopes(
            accountId: String
        ): List<EncryptedEnvelope> = stored.values.filter { it.accountId == accountId }
    }

    @Test
    fun `engine enqueues AAD-bound records and a second device pulls them`() = runTest {
        val remote = FakeRemote()
        val outboxA = InMemorySyncOutboxStore()
        val engineA = SyncEngine(remote, isCloudConfigured = true, outboxStore = outboxA)
        val rec = record()
        val enqueued = engineA.enqueueEncrypted(rec, dek, deviceId)
        assertTrue(enqueued is AppResult.Ok)
        val queued = outboxA.getOutboxBatch(accountId, 10).single()
        assertTrue(queued.ciphertextBase64.startsWith(SyncRecordCrypto.V2_PREFIX))

        val pushCycle = engineA.syncOnce(accountId, deviceId, dek, true, true, force = true)
        assertEquals(1, pushCycle.pushedCount)
        assertTrue(remote.stored.values.single().ciphertextBase64
            .startsWith(SyncRecordCrypto.V2_PREFIX))

        val engineB = SyncEngine(
            remote, isCloudConfigured = true, outboxStore = InMemorySyncOutboxStore()
        )
        val pullCycle = engineB.syncOnce(accountId, deviceId, dek, true, true, force = true)
        assertEquals(1, pullCycle.pulledRecords.size)
        assertEquals(rec.jsonPayload, pullCycle.pulledRecords.single().jsonPayload)
        assertTrue(pullCycle.quarantined.isEmpty())
    }

    @Test
    fun `engine pulls legacy records but quarantines metadata-tampered v2 records`() = runTest {
        val remote = FakeRemote()
        val legacyRec = record(recordId = "legacy-1", version = 1L)
        val legacyPayload = CryptoEngine.encryptString(legacyRec.jsonPayload, dek)
        remote.pushBatch(
            accountId, deviceId,
            listOf(
                EncryptedEnvelope(
                    accountId, "note", "legacy-1",
                    legacyPayload.ciphertextBase64, legacyPayload.ivBase64,
                    1L, legacyRec.updatedAt, false, deviceId
                )
            )
        )
        // V2 record whose stored version was bumped after encryption
        // (replay/transplant attempt): must quarantine, never apply,
        // and must not advance the pull cursor past it.
        val tampered = envelopeOf(record(recordId = "tampered-1", version = 3L))
            .copy(version = 4L, serverSeq = 0L)
        remote.pushBatch(accountId, deviceId, listOf(tampered))

        val outbox = InMemorySyncOutboxStore()
        val engine = SyncEngine(remote, isCloudConfigured = true, outboxStore = outbox)
        val cycle = engine.syncOnce(accountId, deviceId, dek, true, true, force = true)

        assertEquals(listOf("legacy-1"), cycle.pulledRecords.map { it.recordId })
        assertEquals(listOf("tampered-1"), cycle.quarantined.map { it.recordId })
        assertEquals(
            "cursor must stay before the tampered record's seq",
            1L, outbox.getLastPulledSeq(accountId)
        )
    }
}
