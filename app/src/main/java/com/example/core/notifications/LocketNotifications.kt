package com.example.core.notifications

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.data.ReminderEntity
import com.example.core.util.JalaliCalendar
import com.example.modules.notebook.ReminderKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Centralized notification manager for Locket:
 * - Persistent silent shade notification «لاکت فعال است» with custom ic_locket_mark (IMPORTANCE_MIN, no badge, no sound).
 * - Grouped silent bank-SMS notifications (NO amount on lock screen, VISIBILITY_SECRET).
 * - Life reminder notifications with relative today/tomorrow wording, grouped by kind, quiet hours (medication exempt), and 1h/3h snooze actions.
 */
object LocketNotifications {
    const val CHANNEL_PERSISTENT = "locket_persistent_silent"
    const val CHANNEL_TRANSACTIONS = "locket_transactions_silent"
    const val CHANNEL_REMINDERS = "locket_reminders"
    const val CHANNEL_MEDICATION = "locket_medication"
    const val CHANNEL_ALERTS = "locket_alerts"

    const val GROUP_BANK_SMS = "locket_group_bank_sms"
    const val NOTIF_ID_PERSISTENT = 1001
    const val EXTRA_NAV_TARGET = "locket_nav_target"
    const val EXTRA_TX_ID = "locket_tx_id"
    const val EXTRA_REMINDER_ID = "locket_reminder_id"
    const val EXTRA_SNOOZE_MINUTES = "locket_snooze_min"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val persistent = NotificationChannel(
            CHANNEL_PERSISTENT,
            context.getString(R.string.notif_channel_persistent),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        val txSilent = NotificationChannel(
            CHANNEL_TRANSACTIONS,
            context.getString(R.string.notif_channel_transactions),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        val reminders = NotificationChannel(
            CHANNEL_REMINDERS,
            context.getString(R.string.notif_channel_reminders),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        val med = NotificationChannel(
            CHANNEL_MEDICATION,
            context.getString(R.string.notif_channel_medication),
            NotificationManager.IMPORTANCE_HIGH
        )
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            context.getString(R.string.notif_channel_alerts),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannels(listOf(persistent, txSilent, reminders, med, alerts))
    }

    private fun canPost(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true

    /** Builds the persistent silent shade notification with ONLY «لاکت فعال است». */
    fun buildPersistentStatusNotification(context: Context): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_PERSISTENT)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.persistent_notif_title))
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setGroup(GROUP_BANK_SMS)
            .setGroupSummary(true)
            .setContentIntent(openIntent)
            .build()
    }

    /** Shows or removes the silent ongoing «لاکت فعال است» notification based on SMS tracking setting. */
    fun syncPersistentStatusNotification(context: Context, enabled: Boolean) {
        ensureChannels(context)
        val nm = NotificationManagerCompat.from(context)
        if (!enabled) {
            nm.cancel(NOTIF_ID_PERSISTENT)
            return
        }
        if (!canPost(context)) return

        val notification = buildPersistentStatusNotification(context)

        try {
            nm.notify(NOTIF_ID_PERSISTENT, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently by user settings
        }
    }

    /** Builds a strictly neutral silent transaction notification (no bank name, direction, or amount). */
    fun buildSilentTransactionNotification(context: Context, txId: String): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            txId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_NAV_TARGET, "tx_detail")
                putExtra(EXTRA_TX_ID, txId)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_TRANSACTIONS)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.tx_notif_neutral_title))
            .setContentText(context.getString(R.string.tx_notif_neutral_text))
            .setSilent(true)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setGroup(GROUP_BANK_SMS)
            .setContentIntent(openIntent)
            .build()
    }

    /** Silent neutral transaction notification grouped under persistent summary — NEVER leaks bank, direction, or amount. */
    fun showSilentTransactionNotification(context: Context, txId: String) {
        ensureChannels(context)
        if (!canPost(context)) return

        val notif = buildSilentTransactionNotification(context, txId)
        try {
            NotificationManagerCompat.from(context).notify(txId.hashCode(), notif)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently by user settings
        }
    }

    /** Neutral reminder alert posted when the encrypted DB is locked so no plaintext metadata is accessed. */
    fun showLockedReminderNotification(context: Context, reminderId: String) {
        ensureChannels(context)
        if (!canPost(context)) return
        val openIntent = PendingIntent.getActivity(
            context,
            reminderId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_NAV_TARGET, "notebook_reminders")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.reminder_notif_locked_title))
            .setContentText(context.getString(R.string.reminder_notif_locked_text))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(openIntent)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(reminderId.hashCode(), notif)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently by user settings
        }
    }

    fun showReminderNotification(context: Context, reminder: ReminderEntity, quietHoursEnabled: Boolean, qStart: Int, qEnd: Int) {
        ensureChannels(context)
        if (!canPost(context)) return

        val kind = ReminderKind.fromId(reminder.reminderType)
        val inQuiet = isInQuietHours(qStart, qEnd)
        val isSilentByQuiet = quietHoursEnabled && inQuiet && !kind.exemptFromQuietHours
        val channelId = if (kind.exemptFromQuietHours) CHANNEL_MEDICATION else CHANNEL_REMINDERS

        val relDay = JalaliCalendar.relativeDayLabel(reminder.nextTriggerAt)
        val body = buildString {
            append("${kind.labelFa} • $relDay")
            if (reminder.birthYearJalali != null && kind == ReminderKind.BIRTHDAY) {
                JalaliCalendar.turningAge(reminder.birthYearJalali, reminder.targetJalaliYear)?.let { age ->
                    append(" • تولد ${com.example.core.util.PersianFormat.formatInt(age)} سالگی")
                }
            }
        }

        val openIntent = PendingIntent.getActivity(
            context,
            reminder.id.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_NAV_TARGET, "notebook_reminders")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snooze1h = PendingIntent.getBroadcast(
            context,
            (reminder.id + "_1h").hashCode(),
            Intent(context, LocketNotificationActionReceiver::class.java).apply {
                putExtra(EXTRA_REMINDER_ID, reminder.id)
                putExtra(EXTRA_SNOOZE_MINUTES, 60)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snooze3h = PendingIntent.getBroadcast(
            context,
            (reminder.id + "_3h").hashCode(),
            Intent(context, LocketNotificationActionReceiver::class.java).apply {
                putExtra(EXTRA_REMINDER_ID, reminder.id)
                putExtra(EXTRA_SNOOZE_MINUTES, 180)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(reminder.title)
            .setContentText(body)
            .setSilent(isSilentByQuiet)
            .setAutoCancel(true)
            .setGroup("locket_reminder_${kind.id}")
            .addAction(0, "تعویق ۱ ساعت", snooze1h)
            .addAction(0, "تعویق ۳ ساعت", snooze3h)
            .setContentIntent(openIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(reminder.id.hashCode(), notif)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently by user settings
        }
    }

    private const val PREFS_ALARM_INDEX = "locket_alarm_index_v1"

    /** Minimal locked-readable alarm record (strictly NO title, notes, or amount). */
    data class AlarmIndexEntry(
        val id: String,
        val triggerAtMillis: Long,
        val exemptFromQuietHours: Boolean
    )

    private fun saveAlarmIndexEntry(context: Context, entry: AlarmIndexEntry) {
        val prefs = context.getSharedPreferences(PREFS_ALARM_INDEX, Context.MODE_PRIVATE)
        prefs.edit().putString(entry.id, "${entry.triggerAtMillis}|${if (entry.exemptFromQuietHours) 1 else 0}").apply()
    }

    private fun removeAlarmIndexEntry(context: Context, reminderId: String) {
        val prefs = context.getSharedPreferences(PREFS_ALARM_INDEX, Context.MODE_PRIVATE)
        prefs.edit().remove(reminderId).apply()
    }

    fun readAlarmIndex(context: Context): List<AlarmIndexEntry> {
        val prefs = context.getSharedPreferences(PREFS_ALARM_INDEX, Context.MODE_PRIVATE)
        return prefs.all.mapNotNull { (id, value) ->
            val str = value as? String ?: return@mapNotNull null
            val parts = str.split("|")
            val ts = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val exempt = parts.getOrNull(1) == "1"
            AlarmIndexEntry(id, ts, exempt)
        }
    }

    fun cancelReminderAlarm(context: Context, reminderId: String) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context,
            reminderId.hashCode(),
            Intent(context, LocketReminderReceiver::class.java).apply {
                putExtra(EXTRA_REMINDER_ID, reminderId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am?.cancel(pi)
        removeAlarmIndexEntry(context, reminderId)
    }

    fun scheduleReminderAlarm(context: Context, reminder: ReminderEntity) {
        if (reminder.completed || reminder.deleted) {
            cancelReminderAlarm(context, reminder.id)
            return
        }
        val exempt = ReminderKind.fromId(reminder.reminderType).exemptFromQuietHours
        val trigger = reminder.nextTriggerAt.coerceAtLeast(System.currentTimeMillis() + 5_000L)
        saveAlarmIndexEntry(context, AlarmIndexEntry(reminder.id, reminder.nextTriggerAt, exempt))
        scheduleAlarmRaw(context, reminder.id, trigger)
    }

    fun scheduleAlarmRaw(context: Context, reminderId: String, triggerAtMillis: Long) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            reminderId.hashCode(),
            Intent(context, LocketReminderReceiver::class.java).apply {
                putExtra(EXTRA_REMINDER_ID, reminderId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val trigger = triggerAtMillis.coerceAtLeast(System.currentTimeMillis() + 5_000L)
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.canScheduleExactAlarms() else true
        runCatching {
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            }
        }
    }

    /** Reconciles the locked-readable alarm index and AlarmManager schedule from the unlocked DB. */
    suspend fun reconcileAllAlarmsFromDb(context: Context, db: LocketDatabase) {
        val pending = db.notebookDao().getAllPendingRemindersAcrossAccounts()
        val activeIds = pending.map { it.id }.toSet()
        // Remove stale entries no longer in DB
        readAlarmIndex(context).filter { it.id !in activeIds }.forEach {
            cancelReminderAlarm(context, it.id)
        }
        val now = System.currentTimeMillis()
        for (r in pending) {
            if (r.nextTriggerAt > now) {
                scheduleReminderAlarm(context, r)
            } else {
                saveAlarmIndexEntry(
                    context,
                    AlarmIndexEntry(r.id, r.nextTriggerAt, ReminderKind.fromId(r.reminderType).exemptFromQuietHours)
                )
            }
        }
    }

    private fun isInQuietHours(startHour: Int, endHour: Int): Boolean {
        val h = Calendar.getInstance(JalaliCalendar.TEHRAN_TZ).get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) h in startHour until endHour
        else h >= startHour || h < endHour
    }
}

/** Restores the persistent notification and reschedules alarms from minimal locked-readable index on boot/update. */
class LocketBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = AppSettingsStore(context).settings.value
        LocketNotifications.syncPersistentStatusNotification(
            context,
            settings.setupCompleted && settings.smsTrackingEnabled
        )
        val now = System.currentTimeMillis()
        val twentyFourHoursAgo = now - 24 * 60 * 60 * 1000L
        val db = LocketDatabase.getOpenInstanceOrNull()
        if (db == null) {
            // T07: Even when locked, reschedule alarms & deliver overdue (<24h) neutral alerts from the minimal index
            val entries = LocketNotifications.readAlarmIndex(context)
            for (entry in entries) {
                if (entry.triggerAtMillis in twentyFourHoursAgo..now) {
                    LocketNotifications.showLockedReminderNotification(context, entry.id)
                } else if (entry.triggerAtMillis > now) {
                    LocketNotifications.scheduleAlarmRaw(context, entry.id, entry.triggerAtMillis)
                }
            }
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val reminders = db.notebookDao().getAllPendingRemindersAcrossAccounts()
                for (r in reminders) {
                    if (r.nextTriggerAt in twentyFourHoursAgo..now) {
                        LocketNotifications.showReminderNotification(
                            context, r, settings.quietHoursEnabled, settings.quietHoursStartHour, settings.quietHoursEndHour
                        )
                    } else if (r.nextTriggerAt > now) {
                        LocketNotifications.scheduleReminderAlarm(context, r)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class LocketReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(LocketNotifications.EXTRA_REMINDER_ID) ?: return
        val db = LocketDatabase.getOpenInstanceOrNull()
        if (db == null) {
            // Post neutral alert without opening encrypted DB in locked state
            LocketNotifications.showLockedReminderNotification(context, id)
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = AppSettingsStore(context).settings.value
                val reminder = db.notebookDao().findReminderById(id)
                if (reminder != null && !reminder.completed && !reminder.deleted) {
                    LocketNotifications.showReminderNotification(
                        context, reminder, settings.quietHoursEnabled, settings.quietHoursStartHour, settings.quietHoursEndHour
                    )
                    // T07: Advance recurring reminders automatically when fired (preserving anchorDay)
                    if (reminder.recurrence != "ONCE") {
                        val nextDate = com.example.modules.notebook.NotebookRepository.computeNextOccurrenceDate(reminder)
                        if (nextDate != null) {
                            val nextTrigger = JalaliCalendar.toEpochMillis(nextDate, reminder.hourOfDay, reminder.minuteOfHour, 0) -
                                reminder.advanceNoticeMinutes * 60_000L
                            val advanced = reminder.copy(
                                targetJalaliYear = nextDate.year,
                                targetJalaliMonth = nextDate.month,
                                targetJalaliDay = nextDate.day,
                                nextTriggerAt = nextTrigger,
                                snoozedUntil = null,
                                updatedAt = System.currentTimeMillis(),
                                version = reminder.version + 1
                            )
                            db.notebookDao().upsertReminder(advanced)
                            LocketNotifications.scheduleReminderAlarm(context, advanced)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class LocketNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(LocketNotifications.EXTRA_REMINDER_ID) ?: return
        val snoozeMin = intent.getIntExtra(LocketNotifications.EXTRA_SNOOZE_MINUTES, 60)
        val db = LocketDatabase.getOpenInstanceOrNull() ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = db.notebookDao()
                val reminder = dao.findReminderById(id) ?: return@launch
                val until = System.currentTimeMillis() + snoozeMin * 60_000L
                val updated = reminder.copy(snoozedUntil = until, nextTriggerAt = until, updatedAt = System.currentTimeMillis())
                dao.upsertReminder(updated)
                LocketNotifications.scheduleReminderAlarm(context, updated)
                NotificationManagerCompat.from(context).cancel(id.hashCode())
            } finally {
                pendingResult.finish()
            }
        }
    }
}
