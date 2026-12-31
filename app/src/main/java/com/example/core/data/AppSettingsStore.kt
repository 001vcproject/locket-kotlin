package com.example.core.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Standard 3-way Android appearance mode. */
enum class AppThemeMode(val id: String, val labelFa: String) {
    SYSTEM("system", "سیستم"),
    LIGHT("light", "روشن"),
    DARK("dark", "تیره");

    companion object {
        fun fromId(id: String?): AppThemeMode? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Strongly-typed persisted settings separated explicitly into:
 * - Synced user preferences (safe to sync encrypted when a server is connected)
 * - Device-local settings (lock, permissions, SMS tracking — NEVER synced to other devices)
 */
data class LocketSettings(
    // Syncable preferences
    val hideAmounts: Boolean = false,
    val autoCategorySuggestions: Boolean = true,
    val detectInternalTransfers: Boolean = true,
    val silentTransactionNotifications: Boolean = false,
    val quietHoursEnabled: Boolean = true,
    val quietHoursStartHour: Int = 23,
    val quietHoursEndHour: Int = 7,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,

    // Device-local only (NEVER synced)
    val fingerprintEnabled: Boolean = false,
    val autoLockMinutes: Int = 1, // 0 = immediate, 1, 5, 15
    val clipboardClearSeconds: Int = 30, // 10, 30, 60
    val screenProtectionEnabled: Boolean = true, // T17: whole-activity FLAG_SECURE (device-local)
    val autoSyncEnabled: Boolean = true,
    val wifiOnlySync: Boolean = true,
    val smsTrackingEnabled: Boolean = true,
    val setupStepIndex: Int = 0, // 0=permissions, 1=account, 2=encryption/recovery, 3=pin, 4=import, 5=done
    val setupCompleted: Boolean = false,
    val permissionsDeferred: Boolean = false,
    val batteryGuideConfirmed: Boolean = false,
    val xiaomiAutostartConfirmed: Boolean = false,
    val activeAccountId: String? = null,
    val activeDeviceId: String? = null,
    val otherAssetsReseededV1: Boolean = false,
    val notifRateKey1: String = "price_dollar_rl",
    val notifRateKey2: String = "geram18",
    val settingsSyncVersion: Long = 1L,
    val settingsSyncUpdatedAt: Long = 0L,
    val lastBackupAtMillis: Long = 0L,
    val backupNudgeDismissedAtMillis: Long = 0L,
    val lastSyncPushAtMillis: Long = 0L,
    val lastSyncPullAtMillis: Long = 0L,
    val categoryRulesJson: String = "[]"
) {
    /** Convenience flag retained for syncable boolean serialization. */
    val darkTheme: Boolean get() = themeMode == AppThemeMode.DARK

    /** Exports ONLY syncable keys (never device-local lock or permission choices). */
    fun toSyncableMap(): Map<String, Any> = mapOf(
        "hideAmounts" to hideAmounts,
        "autoCategorySuggestions" to autoCategorySuggestions,
        "detectInternalTransfers" to detectInternalTransfers,
        "silentTransactionNotifications" to silentTransactionNotifications,
        "quietHoursEnabled" to quietHoursEnabled,
        "quietHoursStartHour" to quietHoursStartHour,
        "quietHoursEndHour" to quietHoursEndHour,
        "themeMode" to themeMode.id
    )
}

class AppSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<LocketSettings> = _settings.asStateFlow()

    private fun read(): LocketSettings {
        val storedMode = AppThemeMode.fromId(prefs.getString("theme_mode", null))
            ?: if (prefs.contains("dark_theme")) {
                if (prefs.getBoolean("dark_theme", true)) AppThemeMode.DARK else AppThemeMode.LIGHT
            } else {
                AppThemeMode.SYSTEM
            }

        return LocketSettings(
            hideAmounts = prefs.getBoolean("hide_amounts", false),
            autoCategorySuggestions = prefs.getBoolean("auto_suggest", true),
            detectInternalTransfers = prefs.getBoolean("detect_internal", true),
            silentTransactionNotifications = prefs.getBoolean("silent_tx_notif", false),
            quietHoursEnabled = prefs.getBoolean("quiet_enabled", true),
            quietHoursStartHour = prefs.getInt("quiet_start", 23),
            quietHoursEndHour = prefs.getInt("quiet_end", 7),
            themeMode = storedMode,
            fingerprintEnabled = prefs.getBoolean("device_fingerprint", false),
            autoLockMinutes = prefs.getInt("device_autolock_min", 1),
            clipboardClearSeconds = prefs.getInt("device_clip_sec", 30),
            screenProtectionEnabled = prefs.getBoolean("device_screen_protect", true),
            autoSyncEnabled = prefs.getBoolean("device_auto_sync", true),
            wifiOnlySync = prefs.getBoolean("device_wifi_only", true),
            smsTrackingEnabled = prefs.getBoolean("device_sms_tracking", true),
            setupStepIndex = prefs.getInt("device_setup_step", 0),
            setupCompleted = prefs.getBoolean("device_setup_done", false),
            permissionsDeferred = prefs.getBoolean("device_perm_deferred", false),
            batteryGuideConfirmed = prefs.getBoolean("device_battery_ok", false),
            xiaomiAutostartConfirmed = prefs.getBoolean("device_xiaomi_ok", false),
            activeAccountId = prefs.getString("device_active_account", null),
            activeDeviceId = prefs.getString("device_active_device", null),
            otherAssetsReseededV1 = prefs.getBoolean("device_other_assets_reseeded_v1", false),
            notifRateKey1 = prefs.getString("device_notif_rate_1", "price_dollar_rl") ?: "price_dollar_rl",
            notifRateKey2 = prefs.getString("device_notif_rate_2", "geram18") ?: "geram18",
            settingsSyncVersion = prefs.getLong("settings_sync_version", 1L),
            settingsSyncUpdatedAt = prefs.getLong("settings_sync_updated_at", 0L),
            lastBackupAtMillis = prefs.getLong("device_last_backup_at", 0L),
            backupNudgeDismissedAtMillis = prefs.getLong("device_backup_nudge_dismissed_at", 0L),
            lastSyncPushAtMillis = prefs.getLong("device_last_sync_push_at", 0L),
            lastSyncPullAtMillis = prefs.getLong("device_last_sync_pull_at", 0L),
            categoryRulesJson = prefs.getString("device_category_rules_json", "[]") ?: "[]"
        )
    }

    fun update(transform: (LocketSettings) -> LocketSettings) {
        val next = transform(_settings.value)
        prefs.edit()
            .putBoolean("hide_amounts", next.hideAmounts)
            .putBoolean("auto_suggest", next.autoCategorySuggestions)
            .putBoolean("detect_internal", next.detectInternalTransfers)
            .putBoolean("silent_tx_notif", next.silentTransactionNotifications)
            .putBoolean("quiet_enabled", next.quietHoursEnabled)
            .putInt("quiet_start", next.quietHoursStartHour)
            .putInt("quiet_end", next.quietHoursEndHour)
            .putString("theme_mode", next.themeMode.id)
            .putBoolean("dark_theme", next.themeMode == AppThemeMode.DARK)
            .putBoolean("device_fingerprint", next.fingerprintEnabled)
            .putInt("device_autolock_min", next.autoLockMinutes)
            .putInt("device_clip_sec", next.clipboardClearSeconds)
            .putBoolean("device_screen_protect", next.screenProtectionEnabled)
            .putBoolean("device_auto_sync", next.autoSyncEnabled)
            .putBoolean("device_wifi_only", next.wifiOnlySync)
            .putBoolean("device_sms_tracking", next.smsTrackingEnabled)
            .putInt("device_setup_step", next.setupStepIndex)
            .putBoolean("device_setup_done", next.setupCompleted)
            .putBoolean("device_perm_deferred", next.permissionsDeferred)
            .putBoolean("device_battery_ok", next.batteryGuideConfirmed)
            .putBoolean("device_xiaomi_ok", next.xiaomiAutostartConfirmed)
            .putString("device_active_account", next.activeAccountId)
            .putString("device_active_device", next.activeDeviceId)
            .putBoolean("device_other_assets_reseeded_v1", next.otherAssetsReseededV1)
            .putString("device_notif_rate_1", next.notifRateKey1)
            .putString("device_notif_rate_2", next.notifRateKey2)
            .putLong("settings_sync_version", next.settingsSyncVersion)
            .putLong("settings_sync_updated_at", next.settingsSyncUpdatedAt)
            .putLong("device_last_backup_at", next.lastBackupAtMillis)
            .putLong("device_backup_nudge_dismissed_at", next.backupNudgeDismissedAtMillis)
            .putLong("device_last_sync_push_at", next.lastSyncPushAtMillis)
            .putLong("device_last_sync_pull_at", next.lastSyncPullAtMillis)
            .putString("device_category_rules_json", next.categoryRulesJson)
            .apply()
        _settings.value = next
    }

    companion object {
        private const val PREFS_NAME = "locket_settings_prefs"
    }
}
