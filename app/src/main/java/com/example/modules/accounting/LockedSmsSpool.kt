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
    private val keystore: KeystoreProvider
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
        return synchronized(lock) {
            val id = UUID.randomUUID().toString()
            val json = JSONObject()
                .put("sender", input.sender)
                .put("body", input.body)
                .put("ts", input.receivedAtMillis)
                .toString()
                .toByteArray(Charsets.UTF_8)
            val encrypted = keystore.encryptWithDeviceKey(json)
            json.fill(0)

            val entries = readArrayLocked()
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("ct", encrypted.ciphertextBase64)
                    .put("iv", encrypted.ivBase64)
            )
            writeAtomicLocked(entries.toString())
            id
        }
    }

    fun pendingCount(): Int = synchronized(lock) {
        if (!spoolFile.exists()) 0 else readArrayLocked().length()
    }

    /**
     * Decrypts all queued entries WITHOUT deleting them from disk.
     * After committing the parsed rows into the encrypted DB, call [removeByIds] with the processed IDs.
     */
    fun peekAll(): List<SpooledSmsItem> = synchronized(lock) {
        if (!spoolFile.exists()) return emptyList()
        val entries = readArrayLocked()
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
}
