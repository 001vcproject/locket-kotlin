package com.example.modules.accounting

import android.content.Context
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.KeystoreProvider
import com.example.core.util.SafeLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Decrypted spooled SMS paired with a stable entry id for commit-before-delete semantics (T11). */
data class SpooledSmsItem(
    val id: String,
    val input: RawSmsInput
)

/**
 * Encrypted temporary spool for bank-SMS payloads received while the SQLCipher
 * database is locked and closed.
 *
 * Security & durability invariants:
 * - Every queued entry is sealed individually with AES-256-GCM via [KeystoreProvider]
 *   (random IV per message). No plaintext SMS text is ever written to disk.
 * - All writes use atomic temp-file + fsync + rename so crashes never corrupt or truncate the spool.
 * - Callers should use [peekAll] -> commit to DB -> [removeByIds] so a failed import never loses SMS.
 */
class LockedSmsSpool(
    private val spoolDir: File,
    private val keystore: KeystoreProvider,
    private val maxEntries: Int = MAX_ENTRIES,
    private val ttlMillis: Long = TTL_MILLIS,
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context, keystore: KeystoreProvider) :
        this(File(context.filesDir, "locked_sms_spool"), keystore)

    private val lock = Any()
    private val spoolFile: File
        get() {
            if (!spoolDir.exists()) spoolDir.mkdirs()
            return File(spoolDir, "pending_encrypted_sms_v1.json")
        }

    /**
     * Encrypts and appends a non-OTP bank SMS entry to the spool.
     * Returns the stable entry ID for commit-before-delete ([removeByIds]),
     * or null if rejected by the defense-in-depth OTP guard (H-01).
     */
    fun enqueue(input: RawSmsInput): String? {
        if (IranianBankSmsParser.isOtpMessage(input.body)) {
            SafeLogger.w("LockedSmsSpool", "Rejected OTP payload from encrypted spool")
            return null
        }
        if (input.body.length > MAX_BODY_CHARS || input.sender.length > MAX_SENDER_CHARS) {
            SafeLogger.w("LockedSmsSpool", "Rejected oversized spool payload")
            return null
        }
        return synchronized(lock) {
            val now = nowMillis()
            val entries = pruneExpiredLocked(readArrayLocked(), now)
            // Hard cap: a flood of (spoofed) SMS while locked must not
            // grow the spool without bound / fill the disk. When full,
            // reject the NEW entry and keep the already-queued ones
            // (earliest real transactions) instead of evicting them.
            if (entries.length() >= maxEntries) {
                if (entries.length() > 0) writeAtomicLocked(entries.toString())
                SafeLogger.w("LockedSmsSpool", "Spool full; rejecting new entry")
                return null
            }
            val id = UUID.randomUUID().toString()
            val json = JSONObject()
                .put("sender", input.sender)
                .put("body", input.body)
                .put("ts", input.receivedAtMillis)
                .toString()
                .toByteArray(Charsets.UTF_8)
            val encrypted = keystore.encryptWithDeviceKey(json)
            json.fill(0)

            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("ct", encrypted.ciphertextBase64)
                    .put("iv", encrypted.ivBase64)
                    // Plaintext enqueue timestamp (no content) so TTL
                    // pruning never needs to decrypt first.
                    .put("enqueuedAt", now)
            )
            writeAtomicLocked(entries.toString())
            id
        }
    }

    fun pendingCount(): Int = synchronized(lock) {
        if (!spoolFile.exists()) {
            0
        } else {
            val pruned = pruneExpiredLocked(readArrayLocked(), nowMillis())
            persistPrunedLocked(pruned)
            pruned.length()
        }
    }

    /**
     * Decrypts all queued entries WITHOUT deleting them from disk.
     * After committing the parsed rows into the encrypted DB, call [removeByIds] with the processed IDs.
     */
    fun peekAll(): List<SpooledSmsItem> = synchronized(lock) {
        if (!spoolFile.exists()) return emptyList()
        val entries = pruneExpiredLocked(readArrayLocked(), nowMillis())
        persistPrunedLocked(entries)
        val results = mutableListOf<SpooledSmsItem>()
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { "legacy_$i" }
            val ct = obj.optString("ct")
            val iv = obj.optString("iv")
            if (ct.isEmpty() || iv.isEmpty()) continue
            val decrypted = keystore.decryptWithDeviceKey(CipherPayload(ct, iv)).getOrNull()
            if (decrypted == null) {
                SafeLogger.w("LockedSmsSpool", "Dropped unreadable spool entry")
                continue
            }
            runCatching {
                val parsed = JSONObject(String(decrypted, Charsets.UTF_8))
                results.add(
                    SpooledSmsItem(
                        id = id,
                        input = RawSmsInput(
                            sender = parsed.optString("sender", "BANK"),
                            body = parsed.optString("body", ""),
                            receivedAtMillis = parsed.optLong("ts", System.currentTimeMillis())
                        )
                    )
                )
            }
            decrypted.fill(0)
        }
        return results
    }

    /**
     * Removes only the entries whose IDs are in [processedIds].
     * Shreds (overwrites + deletes) the spool file once no entries remain.
     */
    fun removeByIds(processedIds: Set<String>) {
        if (processedIds.isEmpty()) return
        synchronized(lock) {
            if (!spoolFile.exists()) return
            val entries = readArrayLocked()
            val remaining = JSONArray()
            for (i in 0 until entries.length()) {
                val obj = entries.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { "legacy_$i" }
                if (id !in processedIds) remaining.put(obj)
            }
            if (remaining.length() == 0) {
                shredFileLocked()
            } else {
                writeAtomicLocked(remaining.toString())
            }
        }
    }

    /**
     * Decrypts all queued entries, shreds the spool file immediately, and returns the decoded messages.
     * Prefer [peekAll] + [removeByIds] for crash-safe commit-before-delete flows.
     */
    fun drainAll(): List<RawSmsInput> = synchronized(lock) {
        val items = peekAll()
        shredFileLocked()
        return items.map { it.input }
    }

    fun clear() = synchronized(lock) {
        shredFileLocked()
    }

    /**
     * Drops entries older than the TTL. Legacy entries without an
     * `enqueuedAt` fall back to the spool file's mtime, so a spool left
     * untouched past the TTL still expires instead of living forever.
     */
    private fun pruneExpiredLocked(entries: JSONArray, now: Long): JSONArray {
        val legacyTs = runCatching { spoolFile.lastModified() }.getOrDefault(now)
        val kept = JSONArray()
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            val enqueuedAt = if (obj.has("enqueuedAt")) obj.optLong("enqueuedAt", now) else legacyTs
            if (now - enqueuedAt <= ttlMillis) kept.put(obj)
        }
        return kept
    }

    private fun persistPrunedLocked(entries: JSONArray) {
        // Only rewrite when pruning actually removed something; callers
        // compare against the on-disk length via a fresh read would race
        // the lock, so track by re-reading under the same lock is safe
        // but wasteful — instead always persist the pruned set when the
        // file exists and differs in length from what is on disk.
        if (!spoolFile.exists()) return
        val onDisk = readArrayLocked()
        if (onDisk.length() == entries.length()) return
        if (entries.length() == 0) shredFileLocked() else writeAtomicLocked(entries.toString())
    }

    private fun readArrayLocked(): JSONArray {
        val f = spoolFile
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrElse {
            val bad = File(spoolDir, "${f.name}.bad")
            runCatching {
                if (bad.exists()) bad.delete()
                f.renameTo(bad)
            }
            SafeLogger.e("LockedSmsSpool", "Corrupt spool preserved as ${bad.name}")
            JSONArray()
        }
    }

    private fun writeAtomicLocked(content: String) {
        val target = spoolFile
        val tmp = File(spoolDir, "${target.name}.tmp")
        val bytes = content.toByteArray(Charsets.UTF_8)
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            if (target.exists()) target.delete()
            check(tmp.renameTo(target)) { "Atomic rename failed for encrypted SMS spool" }
        }
    }

    private fun shredFileLocked() {
        val f = File(spoolDir, "pending_encrypted_sms_v1.json")
        if (f.exists()) {
            runCatching {
                val size = f.length().toInt().coerceIn(0, 64 * 1024)
                if (size > 0) f.writeBytes(ByteArray(size))
            }
            f.delete()
        }
        val tmp = File(spoolDir, "pending_encrypted_sms_v1.json.tmp")
        if (tmp.exists()) runCatching { tmp.delete() }
    }

    companion object {
        /** Max queued SMS while locked; far above any real locked period. */
        const val MAX_ENTRIES: Int = 500

        /** Entries not drained within 90 days (the import window) expire. */
        const val TTL_MILLIS: Long = 90L * 24 * 60 * 60 * 1000

        const val MAX_BODY_CHARS: Int = 64 * 1024
        const val MAX_SENDER_CHARS: Int = 256
    }
}
