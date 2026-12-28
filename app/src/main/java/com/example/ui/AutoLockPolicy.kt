package com.example.ui

/** Real external ActivityResult launches that may exempt one backgrounding from auto-lock (H-02). */
enum class ExternalActivityKind { FILE_PICKER, PERMISSION_REQUEST }

/**
 * H-02: a scoped, single-launch auto-lock exemption.
 *
 * Only a real ActivityResult launch (file picker, permission request) may
 * begin one; BiometricPrompt never does (it does not stop the process, and
 * the old unconsumed token exempted the next real backgrounding for 90s and
 * kept vault reveals visible). The token is cleared by the result callback,
 * so the next backgrounding is never exempt. A generous expiry only guards
 * against a launch that never delivers a result.
 */
class ExternalActivityExemption(
    private val maxDurationMs: Long = DEFAULT_MAX_DURATION_MS
) {
    @Volatile private var kind: ExternalActivityKind? = null
    @Volatile private var launchedAtMs: Long = 0L

    fun begin(kind: ExternalActivityKind, nowMs: Long = System.currentTimeMillis()) {
        this.kind = kind
        launchedAtMs = nowMs
    }

    fun clear() {
        kind = null
        launchedAtMs = 0L
    }

    fun isActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (kind == null || launchedAtMs == 0L) return false
        val elapsed = nowMs - launchedAtMs
        if (elapsed !in 0..maxDurationMs) {
            clear()
            return false
        }
        return true
    }

    fun activeKind(nowMs: Long = System.currentTimeMillis()): ExternalActivityKind? =
        if (isActive(nowMs)) kind else null

    companion object {
        const val DEFAULT_MAX_DURATION_MS: Long = 10 * 60_000L
    }
}

/** H-01: delay after process backgrounding before the delayed auto-lock job fires. */
fun autoLockDelayMs(autoLockMinutes: Int): Long =
    if (autoLockMinutes <= 0) 0L else autoLockMinutes * 60_000L
