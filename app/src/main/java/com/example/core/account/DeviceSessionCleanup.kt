package com.example.core.account

/**
 * Classifies active device sessions to surface stale (long-inactive) and
 * duplicate (same device registered multiple times) sessions for safe
 * one-tap cleanup. The current device session is never marked for cleanup.
 */
data class DeviceSessionClassification(
    val staleIds: Set<String>,
    val duplicateIds: Set<String>
) {
    val cleanupTargetIds: Set<String> = staleIds + duplicateIds
    val hasCleanupTargets: Boolean get() = cleanupTargetIds.isNotEmpty()
}

object DeviceSessionCleanup {
    const val DEFAULT_STALE_DAYS = 30L
    private const val DAY_MS = 86_400_000L

    fun normalizedKey(device: DeviceSession): String =
        "${device.platform.trim().lowercase()}|${device.deviceName.trim().replace(Regex("\\s+"), " ").lowercase()}"

    fun classify(
        devices: List<DeviceSession>,
        nowMillis: Long,
        staleThresholdDays: Long = DEFAULT_STALE_DAYS
    ): DeviceSessionClassification {
        val active = devices.filter { it.revokedAt == null }
        val staleThresholdMs = staleThresholdDays.coerceAtLeast(1L) * DAY_MS

        val staleIds = active
            .filter { !it.isCurrent && it.lastSeenAt > 0L && (nowMillis - it.lastSeenAt) >= staleThresholdMs }
            .map { it.id }
            .toSet()

        val duplicateIds = mutableSetOf<String>()
        val groups = active.groupBy { normalizedKey(it) }
        for ((_, group) in groups) {
            if (group.size <= 1) continue
            val keeper = group.maxWithOrNull(
                compareBy<DeviceSession> { it.isCurrent }
                    .thenBy { it.lastSeenAt }
                    .thenBy { it.firstSeenAt }
                    .thenBy { it.id }
            ) ?: continue
            group.forEach { session ->
                if (session.id != keeper.id && !session.isCurrent) {
                    duplicateIds.add(session.id)
                }
            }
        }

        return DeviceSessionClassification(
            staleIds = staleIds,
            duplicateIds = duplicateIds
        )
    }
}
