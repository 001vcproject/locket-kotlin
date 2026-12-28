package com.example.core.util

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * L-04: bounded reading of user-picked files. Callers must invoke this on
 * Dispatchers.IO; the size cap is enforced while streaming so a huge file
 * is rejected without ever being fully loaded into memory.
 */
object PickedFileReader {
    /** SMS text exports are plain text; 4 MiB is far beyond any real export. */
    const val MAX_SMS_TEXT_BYTES: Int = 4 * 1024 * 1024

    /** Encrypted backup (format v2) cap; generous for vault/notebook data. */
    const val MAX_BACKUP_BYTES: Int = 16 * 1024 * 1024

    class FileTooLargeException(val maxBytes: Int) :
        Exception("Picked file exceeds the $maxBytes byte limit")

    /**
     * Reads [input] fully as UTF-8 text, throwing [FileTooLargeException]
     * as soon as more than [maxBytes] bytes arrive. Does not close [input];
     * the caller owns it (use `use {}`).
     */
    fun readTextLimited(input: InputStream, maxBytes: Int): String {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw FileTooLargeException(maxBytes)
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
