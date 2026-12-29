package com.example.core.sync

import com.example.core.account.EncryptedEnvelope
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.util.AppError
import com.example.core.util.AppResult
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Metadata-bound encryption for sync records (AAD v2), backward compatible
 * with the legacy unbound format already stored on the server and in the
 * local outbox.
 *
 * Wire format: new ciphertexts carry the [V2_PREFIX] marker inside the
 * existing ciphertext text column, followed by the usual base64 AES-256-GCM
 * payload. No server or Room schema change is needed, so records written
 * before this change stay readable and the live Supabase table accepts new
 * records as-is (its ciphertext column is plain text with a length check).
 *
 * AAD binding: the GCM tag covers the account (user) id, record type,
 * record id, version, updatedAt stamp, and tombstone flag. A ciphertext
 * transplanted onto another account/record, replayed at a different
 * version, or with its stamp/tombstone flipped fails authentication and
 * is quarantined by [SyncEngine] instead of being applied.
 *
 * Deliberately NOT bound:
 * - originDeviceId: the server may substitute the session device on push
 *   and nulls the column when a device row is deleted
 *   (`on delete set null`), so binding it would brick records.
 * - serverSeq: assigned by the server after encryption.
 *
 * Downgrade safety: a v2 ciphertext is only ever decrypted with its AAD —
 * there is no fallback to the legacy path. Stripping the prefix makes the
 * legacy (no-AAD) tag check fail, and adding the prefix to a legacy
 * ciphertext makes the AAD tag check fail, so neither direction can be
 * used to unbind a record. Unknown future `locket-sync-v*` markers are
 * rejected outright rather than guessed at.
 */
object SyncRecordCrypto {

    /** Marker prefixing every AAD-bound (v2) sync ciphertext. */
    const val V2_PREFIX = "locket-sync-v2:"

    private const val ANY_VERSION_PREFIX = "locket-sync-v"
    private const val AAD_DOMAIN = "locket-sync-record-aad-v2"

    fun isAadBound(ciphertextBase64: String): Boolean =
        ciphertextBase64.startsWith(V2_PREFIX)

    /**
     * Canonical AAD bytes for one record's metadata. Fields are
     * length-prefixed so no field value (record ids are free-form text)
     * can shift a boundary and alias a different metadata tuple.
     * The account id is lowercased because it is a UUID whose canonical
     * server rendering is lowercase; every other field is exact.
     */
    fun aadFor(
        accountId: String,
        recordType: String,
        recordId: String,
        version: Long,
        updatedAt: Long,
        deleted: Boolean
    ): ByteArray {
        val fields = listOf(
            AAD_DOMAIN,
            accountId.trim().lowercase(),
            recordType,
            recordId,
            version.toString(),
            updatedAt.toString(),
            if (deleted) "1" else "0"
        )
        val out = ByteArrayOutputStream()
        for (field in fields) {
            val bytes = field.toByteArray(StandardCharsets.UTF_8)
            out.write((bytes.size ushr 24) and 0xFF)
            out.write((bytes.size ushr 16) and 0xFF)
            out.write((bytes.size ushr 8) and 0xFF)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    fun aadFor(record: PlainSyncRecord): ByteArray = aadFor(
        accountId = record.accountId,
        recordType = record.recordType,
        recordId = record.recordId,
        version = record.version,
        updatedAt = record.updatedAt,
        deleted = record.deleted
    )

    fun aadFor(envelope: EncryptedEnvelope): ByteArray = aadFor(
        accountId = envelope.accountId,
        recordType = envelope.recordType,
        recordId = envelope.recordId,
        version = envelope.version,
        updatedAt = envelope.updatedAt,
        deleted = envelope.deleted
    )

    /**
     * Encrypts [record]'s payload bound to its metadata. The returned
     * payload's ciphertext carries [V2_PREFIX]; its IV is plain base64.
     */
    fun encrypt(record: PlainSyncRecord, dek: ByteArray): CipherPayload {
        val payload = CryptoEngine.encryptString(record.jsonPayload, dek, aad = aadFor(record))
        return payload.copy(ciphertextBase64 = V2_PREFIX + payload.ciphertextBase64)
    }

    /**
     * Decrypts a pulled/stored envelope. V2 ciphertexts authenticate
     * against the envelope's own metadata; legacy unprefixed ciphertexts
     * (written before AAD binding, including ones still queued in an old
     * outbox) decrypt exactly as before.
     */
    fun decrypt(envelope: EncryptedEnvelope, dek: ByteArray): AppResult<String> {
        val stored = envelope.ciphertextBase64
        return when {
            stored.startsWith(V2_PREFIX) -> CryptoEngine.decryptString(
                CipherPayload(stored.removePrefix(V2_PREFIX), envelope.ivBase64),
                dek,
                aad = aadFor(envelope)
            )
            stored.startsWith(ANY_VERSION_PREFIX) ->
                // A newer format this build does not understand: fail
                // closed (quarantine) instead of mis-decrypting.
                AppResult.Err(AppError.EncryptionFailed)
            else -> CryptoEngine.decryptString(
                CipherPayload(stored, envelope.ivBase64),
                dek
            )
        }
    }
}
