package com.example.modules.accounting

import android.content.Context
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.KeystoreProvider
import com.example.core.util.SafeLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Encrypted temporary spool for bank-SMS payloads received while the SQLCipher
 * database is locked and closed.
 *
 * Security invariants:
 * - Every queued entry is sealed individually with AES-256-GCM via [KeystoreProvider]
 *   (random IV per message). No plaintext SMS text is ever written to disk.
 * - Immediately shredded (deleted) after being drained into the parser on unlock.
 * - Works today for Share-while-locked payloads and serves as the ready seam if a
 *   passive BroadcastReceiver is enabled in a non-Creator-Program build.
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

    fun enqueue(input: RawSmsInput) {
        synchronized(lock) {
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
                    .put("ct", encrypted.ciphertextBase64)
                    .put("iv", encrypted.ivBase64)
            )
            spoolFile.writeText(entries.toString())
        }
    }

    fun pendingCount(): Int = synchronized(lock) {
        if (!spoolFile.exists()) 0 else readArrayLocked().length()
    }

    /**
     * Decrypts all queued entries, shreds the spool file immediately so zero raw SMS
     * persists after processing, and returns the decoded messages in arrival order.
     */
    fun drainAll(): List<RawSmsInput> = synchronized(lock) {
        if (!spoolFile.exists()) return emptyList()
        val entries = readArrayLocked()
        val results = mutableListOf<RawSmsInput>()
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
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
                    RawSmsInput(
                        sender = parsed.optString("sender", "BANK"),
                        body = parsed.optString("body", ""),
                        receivedAtMillis = parsed.optLong("ts", System.currentTimeMillis())
                    )
                )
            }
            decrypted.fill(0)
        }
        shredFileLocked()
        return results
    }

    fun clear() = synchronized(lock) {
        shredFileLocked()
    }

    private fun readArrayLocked(): JSONArray {
        val f = spoolFile
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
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
    }
}
