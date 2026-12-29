package com.example.core.notifications

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.example.MainActivity
import com.example.R
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.data.MarketRateEntity
import com.example.core.data.ReminderEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.SafeLogger
import com.example.core.util.JalaliDate
import com.example.modules.notebook.RecurrenceSpec
import com.example.modules.notebook.ReminderKind
import com.example.modules.notebook.ReminderOccurrence
import com.example.modules.notebook.ReminderRecurrence
import com.example.modules.notebook.recurrenceSpec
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
    private const val LEGACY_CHANNEL_PERSISTENT = "locket_persistent_silent"
    const val CHANNEL_PERSISTENT = "locket_persistent_silent_v2"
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
    const val EXTRA_OCCURRENCE_TRIGGER = "locket_occurrence_trigger"
    const val EXTRA_IS_SNOOZE = "locket_is_snooze"
    const val NOTIF_ID_EXACT_ALARM_WARNING = 1002

    /**
     * M-04: set by AppContainer while the DB is unlocked. Every reminder
     * write made by a broadcast receiver / reconcile goes through
     * [persistReminder], which enqueues a sync record via this hook —
     * receiver writes no longer bypass the repository sync path.
     */
    @Volatile
    var onReminderChanged: (suspend (ReminderEntity) -> Unit)? = null

    /**
     * Task B: fired after [persistReminder]'s transaction commits so the
     * caller can refresh sync status (the enqueue inside the transaction
     * deliberately does not publish status before commit).
     */
    @Volatile
    var onReminderPersisted: (suspend (ReminderEntity) -> Unit)? = null

    /**
     * Upserts a reminder and enqueues its sync record (M-04) in ONE Room
     * transaction (Task B): if the enqueue throws (e.g. the app locked
     * mid-write and the DEK is gone) the reminder write rolls back with
     * it instead of leaving an unsynced change. Alarm scheduling by the
     * caller happens after this returns, i.e. after commit.
     */
    suspend fun persistReminder(db: LocketDatabase, reminder: ReminderEntity) {
        db.withTransaction {
            db.notebookDao().upsertReminder(reminder)
            onReminderChanged?.invoke(reminder)
        }
        onReminderPersisted?.invoke(reminder)
    }

    /** M-14: pure quiet-hours decision (wraps midnight; start==end = off). */
    fun isQuietHour(hour: Int, startHour: Int, endHour: Int): Boolean =
        if (startHour == endHour) false
        else if (startHour < endHour) hour in startHour until endHour
        else hour >= startHour || hour < endHour

    /**
     * M-14: channel + silence for a reminder alert, locked or not.
     * Medication (quiet-hours-exempt) always uses the medication channel
     * and is never silenced; other reminders are silent in quiet hours.
     */
    fun alertChannelAndSilence(
        exemptFromQuietHours: Boolean,
        quietHoursEnabled: Boolean,
        inQuietHours: Boolean
    ): Pair<String, Boolean> {
        val channel = if (exemptFromQuietHours) CHANNEL_MEDICATION else CHANNEL_REMINDERS
        val silent = quietHoursEnabled && inQuietHours && !exemptFromQuietHours
        return channel to silent
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    /** M-14: re-arm every indexed alarm (exact-alarm permission granted). */
    fun rescheduleAllFromIndex(context: Context) {
        val now = System.currentTimeMillis()
        for (entry in readAlarmIndex(context)) {
            val caughtUp = catchUpEntry(entry, now)
            saveAlarmIndexEntry(context, caughtUp)
            scheduleFromEntry(context, caughtUp, now)
        }
    }

    /**
     * M-14: neutral warning when exact alarms are denied, so reminders
     * arriving late is never a silent surprise. Tapping opens Settings.
     */
    fun showExactAlarmDeniedWarning(context: Context) {
        ensureChannels(context)
        if (!canPost(context)) return
        val openIntent = PendingIntent.getActivity(
            context,
            NOTIF_ID_EXACT_ALARM_WARNING,
            Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_NAV_TARGET, "settings")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.exact_alarm_denied_title))
            .setContentText(context.getString(R.string.exact_alarm_denied_text))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openIntent)
            .build()
        try {
            NotificationManagerCompat.from(context)
                .notify(NOTIF_ID_EXACT_ALARM_WARNING, notif)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently by user settings
        }
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        // Android ignores importance changes on an already-created channel ID,
        // so migrating to v2 guarantees existing installs get IMPORTANCE_MIN
        // (hidden from the top status bar, visible with the L icon in the shade).
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_PERSISTENT) }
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
        // M-14: reminder/medication/alert channels are VISIBILITY_PRIVATE:
        // on the lock screen only the neutral public version is shown.
        // The persistent «لاکت فعال است» and silent transaction channels
        // stay VISIBILITY_SECRET (shade-only guardrail).
        val reminders = NotificationChannel(
            CHANNEL_REMINDERS,
            context.getString(R.string.notif_channel_reminders),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE }
        val med = NotificationChannel(
            CHANNEL_MEDICATION,
            context.getString(R.string.notif_channel_medication),
            NotificationManager.IMPORTANCE_HIGH
        ).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            context.getString(R.string.notif_channel_alerts),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE }
        nm.createNotificationChannels(listOf(persistent, txSilent, reminders, med, alerts))
    }

    private fun canPost(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true

    /**
     * Builds the silent, ongoing, shade-only persistent notification card with
     * Locket's L logo and two user-selectable public TGJU market rates.
     *
     * Privacy & grouping guarantees:
     * - VISIBILITY_SECRET (never shown on lock screen) + IMPORTANCE_MIN (no status-bar icon).
     * - Strictly public market rates — never personal balances, holdings, or SMS details.
     * - Stays group summary for [GROUP_BANK_SMS]; reminders remain separate.
     * - Falls back cleanly to a plain text notification if custom RemoteViews fails.
     */
    fun buildPersistentStatusNotification(
        context: Context,
        ratesOverride: Map<String, MarketRateEntity>? = null,
        rateKey1Override: String? = null,
        rateKey2Override: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
        useCustomLayout: Boolean = true
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val settings = runCatching { AppSettingsStore(context).settings.value }.getOrNull()
        val cachedRates = ratesOverride ?: runCatching { NotificationRateCache.loadRates(context) }.getOrDefault(emptyMap())
        val model = PersistentNotificationFormatter.buildModel(
            titleFa = context.getString(R.string.persistent_notif_title),
            rateKey1 = rateKey1Override ?: settings?.notifRateKey1,
            rateKey2 = rateKey2Override ?: settings?.notifRateKey2,
            cachedRates = cachedRates,
            nowMillis = nowMillis
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_PERSISTENT)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(model.titleFa)
            .setContentText(model.plainFallbackText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setShowWhen(false)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_NONE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setGroup(GROUP_BANK_SMS)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(openIntent)

        if (useCustomLayout) {
            val applied = runCatching {
                val collapsed = buildCollapsedRateViews(context, model)
                val expanded = buildExpandedRateViews(context, model)
                builder
                    .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                    .setCustomContentView(collapsed)
                    .setCustomBigContentView(expanded)
                true
            }.getOrElse { err ->
                SafeLogger.w("LocketNotif", "Custom persistent RemoteViews failed; using plain fallback: ${err.javaClass.simpleName}")
                false
            }
            if (!applied) {
                builder.setStyle(NotificationCompat.BigTextStyle().bigText(model.plainFallbackText))
            }
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(model.plainFallbackText))
        }

        return builder.build()
    }

    private fun buildCollapsedRateViews(context: Context, model: PersistentNotificationModel): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.notif_persistent_collapsed)
        views.setTextViewText(R.id.notif_title, model.titleFa)
        views.setTextViewText(R.id.notif_updated_time, model.compactTimeFa)
        views.setTextColor(
            R.id.notif_updated_time,
            ContextCompat.getColor(
                context,
                if (model.isStale) R.color.notif_stale_text else R.color.notif_text_muted
            )
        )
        views.setViewVisibility(
            R.id.notif_updated_time,
            if (model.compactTimeFa.isNotEmpty()) View.VISIBLE else View.GONE
        )
        views.setTextViewText(R.id.notif_rate1_label, model.first.spec.shortTitleFa)
        views.setTextViewText(R.id.notif_rate1_price, model.first.priceLtrText)
        views.setTextViewText(R.id.notif_rate2_label, model.second.spec.shortTitleFa)
        views.setTextViewText(R.id.notif_rate2_price, model.second.priceLtrText)
        return views
    }

    private fun buildExpandedRateViews(context: Context, model: PersistentNotificationModel): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.notif_persistent_expanded)
        views.setTextViewText(R.id.notif_title, model.titleFa)
        views.setTextViewText(R.id.notif_updated_time, model.updatedTimeFa)
        views.setTextColor(
            R.id.notif_updated_time,
            ContextCompat.getColor(
                context,
                if (model.isStale) R.color.notif_stale_text else R.color.notif_text_muted
            )
        )

        bindRateTile(
            context = context,
            views = views,
            slot = model.first,
            labelId = R.id.notif_rate1_label,
            priceId = R.id.notif_rate1_price,
            unitId = R.id.notif_rate1_unit,
            deltaId = R.id.notif_rate1_delta
        )
        bindRateTile(
            context = context,
            views = views,
            slot = model.second,
            labelId = R.id.notif_rate2_label,
            priceId = R.id.notif_rate2_price,
            unitId = R.id.notif_rate2_unit,
            deltaId = R.id.notif_rate2_delta
        )
        return views
    }

    private fun bindRateTile(
        context: Context,
        views: RemoteViews,
        slot: PersistentRateSlot,
        labelId: Int,
        priceId: Int,
        unitId: Int,
        deltaId: Int
    ) {
        views.setTextViewText(labelId, slot.spec.titleFa)
        views.setTextViewText(priceId, slot.priceLtrText)
        views.setViewVisibility(unitId, if (slot.hasData) View.VISIBLE else View.GONE)
        if (slot.changeText.isNotEmpty() && slot.hasData) {
            views.setViewVisibility(deltaId, View.VISIBLE)
            views.setTextViewText(deltaId, slot.changeText)
            val isDown = slot.changeKind == RateChangeKind.DOWN
            views.setTextColor(
                deltaId,
                ContextCompat.getColor(
                    context,
                    if (isDown) R.color.notif_down_text else R.color.notif_up_text
                )
            )
        } else {
            views.setViewVisibility(deltaId, View.GONE)
        }
    }

    /** Shows or removes the silent ongoing persistent card notification based on SMS tracking setting. */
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

    /**
     * Neutral reminder alert posted when the encrypted DB is locked so no
     * plaintext metadata is accessed. M-14: it still honours quiet hours
     * and the medication channel (from the non-sensitive alarm index),
     * carries snooze actions that queue in the index while locked, and is
     * VISIBILITY_PRIVATE with itself as the neutral public version.
     */
    fun showLockedReminderNotification(context: Context, reminderId: String) {
        ensureChannels(context)
        if (!canPost(context)) return
        val entry = readAlarmIndexEntry(context, reminderId)
        val settings = AppSettingsStore(context).settings.value
        val (channelId, silent) = alertChannelAndSilence(
            exemptFromQuietHours = entry?.exemptFromQuietHours == true,
            quietHoursEnabled = settings.quietHoursEnabled,
            inQuietHours = isInQuietHours(
                settings.quietHoursStartHour, settings.quietHoursEndHour
            )
        )
        val openIntent = PendingIntent.getActivity(
            context,
            reminderId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_NAV_TARGET, "notebook_reminders")
                putExtra(EXTRA_REMINDER_ID, reminderId)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun snoozeIntent(minutes: Int): PendingIntent = PendingIntent.getBroadcast(
            context,
            (reminderId + "_locked_" + minutes + "m").hashCode(),
            Intent(context, LocketNotificationActionReceiver::class.java).apply {
                putExtra(EXTRA_REMINDER_ID, reminderId)
                putExtra(EXTRA_SNOOZE_MINUTES, minutes)
                putExtra(
                    EXTRA_OCCURRENCE_TRIGGER,
                    entry?.occurrenceTriggerAtMillis ?: 0L
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val publicVersion = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.reminder_notif_locked_title))
            .setContentText(context.getString(R.string.reminder_notif_locked_text))
            .build()
        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.reminder_notif_locked_title))
            .setContentText(context.getString(R.string.reminder_notif_locked_text))
            .setAutoCancel(true)
            .setSilent(silent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .addAction(0, "تعویق ۱ ساعت", snoozeIntent(60))
            .addAction(0, "تعویق ۳ ساعت", snoozeIntent(180))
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
        val (channelId, isSilentByQuiet) = alertChannelAndSilence(
            exemptFromQuietHours = kind.exemptFromQuietHours,
            quietHoursEnabled = quietHoursEnabled,
            inQuietHours = isInQuietHours(qStart, qEnd)
        )

        val relDay = JalaliCalendar.relativeDayLabel(ReminderRecurrence.occurrenceTriggerAt(reminder))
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
                putExtra(EXTRA_REMINDER_ID, reminder.id)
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
                putExtra(EXTRA_OCCURRENCE_TRIGGER, ReminderRecurrence.occurrenceTriggerAt(reminder))
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snooze3h = PendingIntent.getBroadcast(
            context,
            (reminder.id + "_3h").hashCode(),
            Intent(context, LocketNotificationActionReceiver::class.java).apply {
                putExtra(EXTRA_REMINDER_ID, reminder.id)
                putExtra(EXTRA_SNOOZE_MINUTES, 180)
                putExtra(EXTRA_OCCURRENCE_TRIGGER, ReminderRecurrence.occurrenceTriggerAt(reminder))
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // M-14: lock screen shows only the neutral public version — never
        // the reminder title (medication names, amounts, people).
        val publicVersion = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(context.getString(R.string.reminder_notif_locked_title))
            .setContentText(context.getString(R.string.reminder_notif_locked_text))
            .build()
        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_locket_mark)
            .setContentTitle(reminder.title)
            .setContentText(body)
            .setSilent(isSilentByQuiet)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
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

    /**
     * Minimal locked-readable alarm record (strictly NO title, notes, or amount).
     *
     * C-02: besides the armed main-alarm trigger it carries the non-sensitive
     * recurrence parameters and the current/next occurrence, so the receiver
     * can schedule the next occurrence while the encrypted DB is locked.
     * Snooze is stored separately from the recurrence schedule (H-03).
     * [triggerAtMillis] is the armed main alarm (0 = none armed, e.g. a due
     * one-off reminder); [occurrenceTriggerAtMillis] is the current
     * occurrence, which stays due until "done" or the next cycle fires.
     */
    data class AlarmIndexEntry(
        val id: String,
        val triggerAtMillis: Long,
        val exemptFromQuietHours: Boolean,
        val recurrence: String = "ONCE",
        val customIntervalDays: Int = 0,
        val anchorDay: Int = 1,
        val hourOfDay: Int = 9,
        val minuteOfHour: Int = 0,
        val advanceNoticeMinutes: Int = 0,
        val targetJalaliYear: Int = 0,
        val targetJalaliMonth: Int = 0,
        val targetJalaliDay: Int = 0,
        val occurrenceTriggerAtMillis: Long = triggerAtMillis,
        val nextTargetJalaliYear: Int = 0,
        val nextTargetJalaliMonth: Int = 0,
        val nextTargetJalaliDay: Int = 0,
        val nextOccurrenceTriggerAtMillis: Long = 0L,
        val lastFiredOccurrenceTriggerAtMillis: Long = 0L,
        val snoozeTriggerAtMillis: Long = 0L,
        val snoozeOccurrenceTriggerAtMillis: Long = 0L
    ) {
        fun spec(): RecurrenceSpec = RecurrenceSpec(
            recurrence = recurrence,
            customIntervalDays = customIntervalDays,
            anchorDay = anchorDay,
            hourOfDay = hourOfDay,
            minuteOfHour = minuteOfHour,
            advanceNoticeMinutes = advanceNoticeMinutes
        )

        /** Current occurrence, or null for legacy (pre-C-02) entries without a target date. */
        fun currentOccurrence(): ReminderOccurrence? =
            if (targetJalaliYear > 0 && targetJalaliMonth in 1..12 && targetJalaliDay in 1..31) {
                ReminderOccurrence(
                    JalaliDate(targetJalaliYear, targetJalaliMonth, targetJalaliDay),
                    occurrenceTriggerAtMillis
                )
            } else {
                null
            }

        fun nextOccurrence(): ReminderOccurrence? {
            val current = currentOccurrence() ?: return null
            if (nextOccurrenceTriggerAtMillis > 0L && nextTargetJalaliYear > 0) {
                return ReminderOccurrence(
                    JalaliDate(nextTargetJalaliYear, nextTargetJalaliMonth, nextTargetJalaliDay),
                    nextOccurrenceTriggerAtMillis
                )
            }
            return spec().nextOccurrence(current)
        }
    }

    /** Serializes an index entry (v2 pipe format; legacy v1 was "trigger|exempt"). */
    fun serializeAlarmIndexEntry(entry: AlarmIndexEntry): String = listOf(
        "v2",
        entry.triggerAtMillis.toString(),
        if (entry.exemptFromQuietHours) "1" else "0",
        entry.recurrence,
        entry.customIntervalDays.toString(),
        entry.anchorDay.toString(),
        entry.hourOfDay.toString(),
        entry.minuteOfHour.toString(),
        entry.advanceNoticeMinutes.toString(),
        entry.targetJalaliYear.toString(),
        entry.targetJalaliMonth.toString(),
        entry.targetJalaliDay.toString(),
        entry.occurrenceTriggerAtMillis.toString(),
        entry.nextTargetJalaliYear.toString(),
        entry.nextTargetJalaliMonth.toString(),
        entry.nextTargetJalaliDay.toString(),
        entry.nextOccurrenceTriggerAtMillis.toString(),
        entry.lastFiredOccurrenceTriggerAtMillis.toString(),
        entry.snoozeTriggerAtMillis.toString(),
        entry.snoozeOccurrenceTriggerAtMillis.toString()
    ).joinToString("|")

    fun parseAlarmIndexEntry(id: String, raw: String): AlarmIndexEntry? {
        val parts = raw.split("|")
        if (parts.firstOrNull() != "v2") {
            // Legacy v1: "trigger|exempt" — recurrence unknown until unlock reconcile.
            val ts = parts.getOrNull(0)?.toLongOrNull() ?: return null
            return AlarmIndexEntry(id, ts, parts.getOrNull(1) == "1")
        }
        fun longAt(i: Int): Long = parts.getOrNull(i)?.toLongOrNull() ?: 0L
        fun intAt(i: Int): Int = parts.getOrNull(i)?.toIntOrNull() ?: 0
        return AlarmIndexEntry(
            id = id,
            triggerAtMillis = longAt(1),
            exemptFromQuietHours = parts.getOrNull(2) == "1",
            recurrence = parts.getOrNull(3)?.takeIf { it.isNotBlank() } ?: "ONCE",
            customIntervalDays = intAt(4),
            anchorDay = intAt(5),
            hourOfDay = intAt(6),
            minuteOfHour = intAt(7),
            advanceNoticeMinutes = intAt(8),
            targetJalaliYear = intAt(9),
            targetJalaliMonth = intAt(10),
            targetJalaliDay = intAt(11),
            occurrenceTriggerAtMillis = longAt(12),
            nextTargetJalaliYear = intAt(13),
            nextTargetJalaliMonth = intAt(14),
            nextTargetJalaliDay = intAt(15),
            nextOccurrenceTriggerAtMillis = longAt(16),
            lastFiredOccurrenceTriggerAtMillis = longAt(17),
            snoozeTriggerAtMillis = longAt(18),
            snoozeOccurrenceTriggerAtMillis = longAt(19)
        )
    }

    fun saveAlarmIndexEntry(context: Context, entry: AlarmIndexEntry) {
        val prefs = context.getSharedPreferences(PREFS_ALARM_INDEX, Context.MODE_PRIVATE)
        prefs.edit().putString(entry.id, serializeAlarmIndexEntry(entry)).apply()
    }

    private fun removeAlarmIndexEntry(context: Context, reminderId: String) {
        val prefs = context.getSharedPreferences(PREFS_ALARM_INDEX, Context.MODE_PRIVATE)
        prefs.edit().remove(reminderId).apply()
    }

    fun readAlarmIndex(context: Context): List<AlarmIndexEntry> {
        val prefs = context.getSharedPreferences(PREFS_ALARM_INDEX, Context.MODE_PRIVATE)
        return prefs.all.mapNotNull { (id, value) ->
            val str = value as? String ?: return@mapNotNull null
            parseAlarmIndexEntry(id, str)
        }
    }

    fun readAlarmIndexEntry(context: Context, reminderId: String): AlarmIndexEntry? =
        readAlarmIndex(context).firstOrNull { it.id == reminderId }

    /**
     * Builds the index entry for [reminder], preserving a still-pending
     * snooze / last-fired marker from [existing], and never regressing
     * behind an index that advanced while locked (DB row not yet reconciled).
     */
    fun entryForReminder(
        reminder: ReminderEntity,
        nowMillis: Long,
        existing: AlarmIndexEntry? = null
    ): AlarmIndexEntry {
        val exempt = ReminderKind.fromId(reminder.reminderType).exemptFromQuietHours
        val current = ReminderRecurrence.currentOccurrence(reminder)
        if (existing != null &&
            existing.occurrenceTriggerAtMillis > current.triggerAtMillis &&
            existing.recurrence == reminder.recurrence &&
            existing.currentOccurrence() != null
        ) {
            val snoozeUntil = reminder.snoozedUntil?.takeIf { it > nowMillis }
            return existing.copy(
                exemptFromQuietHours = exempt,
                snoozeTriggerAtMillis = snoozeUntil ?: existing.snoozeTriggerAtMillis,
                snoozeOccurrenceTriggerAtMillis = if (snoozeUntil != null) {
                    existing.occurrenceTriggerAtMillis
                } else {
                    existing.snoozeOccurrenceTriggerAtMillis
                }
            )
        }
        val spec = reminder.recurrenceSpec()
        val next = spec.nextOccurrence(current)
        val mainAlarm = ReminderRecurrence.mainAlarmOccurrence(spec, current, nowMillis)
        val ownSnooze = reminder.snoozedUntil?.takeIf { it > nowMillis }
        val preservedSnooze = existing?.takeIf {
            it.snoozeTriggerAtMillis > nowMillis &&
                it.snoozeOccurrenceTriggerAtMillis == current.triggerAtMillis
        }
        return AlarmIndexEntry(
            id = reminder.id,
            triggerAtMillis = mainAlarm?.triggerAtMillis ?: 0L,
            exemptFromQuietHours = exempt,
            recurrence = spec.recurrence,
            customIntervalDays = spec.customIntervalDays,
            anchorDay = spec.anchorDay,
            hourOfDay = spec.hourOfDay,
            minuteOfHour = spec.minuteOfHour,
            advanceNoticeMinutes = spec.advanceNoticeMinutes,
            targetJalaliYear = current.date.year,
            targetJalaliMonth = current.date.month,
            targetJalaliDay = current.date.day,
            occurrenceTriggerAtMillis = current.triggerAtMillis,
            nextTargetJalaliYear = next?.date?.year ?: 0,
            nextTargetJalaliMonth = next?.date?.month ?: 0,
            nextTargetJalaliDay = next?.date?.day ?: 0,
            nextOccurrenceTriggerAtMillis = next?.triggerAtMillis ?: 0L,
            lastFiredOccurrenceTriggerAtMillis =
                existing?.lastFiredOccurrenceTriggerAtMillis ?: 0L,
            snoozeTriggerAtMillis = ownSnooze ?: preservedSnooze?.snoozeTriggerAtMillis ?: 0L,
            snoozeOccurrenceTriggerAtMillis = when {
                ownSnooze != null -> current.triggerAtMillis
                preservedSnooze != null -> preservedSnooze.snoozeOccurrenceTriggerAtMillis
                else -> 0L
            }
        )
    }

    private fun occurrenceForTrigger(
        spec: RecurrenceSpec,
        from: ReminderOccurrence,
        triggerAtMillis: Long
    ): ReminderOccurrence? {
        var occ = from
        var guard = 0
        while (occ.triggerAtMillis < triggerAtMillis && guard++ < 10_000) {
            occ = spec.nextOccurrence(occ) ?: return null
        }
        return occ.takeIf { it.triggerAtMillis == triggerAtMillis }
    }

    /**
     * Pure fire transition (C-02/H-03): given an index entry and the
     * occurrence that fired, returns the updated entry and whether to post
     * an alert. Firing never advances the current occurrence by itself —
     * it arms the next occurrence; the target only moves when a later
     * cycle fires (or the user taps done). Snooze fires never advance.
     */
    fun transitionOnFire(
        entry: AlarmIndexEntry,
        firedOccurrenceTriggerAtMillis: Long,
        isSnooze: Boolean,
        nowMillis: Long
    ): Pair<AlarmIndexEntry, Boolean> {
        if (isSnooze) {
            val cleared = if (firedOccurrenceTriggerAtMillis == 0L ||
                entry.snoozeOccurrenceTriggerAtMillis == firedOccurrenceTriggerAtMillis
            ) {
                entry.copy(snoozeTriggerAtMillis = 0L, snoozeOccurrenceTriggerAtMillis = 0L)
            } else {
                entry
            }
            return cleared to true
        }
        val fired = if (firedOccurrenceTriggerAtMillis > 0L) {
            firedOccurrenceTriggerAtMillis
        } else {
            entry.triggerAtMillis
        }
        val current = entry.currentOccurrence()
            // Legacy entry: recurrence unknown until unlock reconcile, so
            // disarm after this fire instead of refiring a past trigger.
            ?: return entry.copy(
                triggerAtMillis = 0L,
                lastFiredOccurrenceTriggerAtMillis = fired
            ) to (entry.lastFiredOccurrenceTriggerAtMillis != fired)
        if (fired < current.triggerAtMillis) return entry to false // stale alarm
        val spec = entry.spec()
        val newCurrent = if (fired == current.triggerAtMillis) {
            current
        } else {
            occurrenceForTrigger(spec, current, fired) ?: return entry to false
        }
        val snoozeSuppresses = entry.snoozeTriggerAtMillis > nowMillis &&
            entry.snoozeOccurrenceTriggerAtMillis == fired
        val notify = entry.lastFiredOccurrenceTriggerAtMillis != fired && !snoozeSuppresses
        val next = spec.nextOccurrence(newCurrent)
        val updated = entry.copy(
            triggerAtMillis = next?.triggerAtMillis ?: 0L,
            targetJalaliYear = newCurrent.date.year,
            targetJalaliMonth = newCurrent.date.month,
            targetJalaliDay = newCurrent.date.day,
            occurrenceTriggerAtMillis = newCurrent.triggerAtMillis,
            nextTargetJalaliYear = next?.date?.year ?: 0,
            nextTargetJalaliMonth = next?.date?.month ?: 0,
            nextTargetJalaliDay = next?.date?.day ?: 0,
            nextOccurrenceTriggerAtMillis = next?.triggerAtMillis ?: 0L,
            lastFiredOccurrenceTriggerAtMillis = fired,
            snoozeTriggerAtMillis = if (entry.snoozeOccurrenceTriggerAtMillis < fired) {
                0L
            } else {
                entry.snoozeTriggerAtMillis
            },
            snoozeOccurrenceTriggerAtMillis = if (entry.snoozeOccurrenceTriggerAtMillis < fired) {
                0L
            } else {
                entry.snoozeOccurrenceTriggerAtMillis
            }
        )
        return updated to notify
    }

    /**
     * Catch-up for elapsed cycles (device off / locked): current occurrence
     * becomes the latest due one and the next future occurrence is armed.
     * Expired snoozes are dropped (boot notifies recent ones before this).
     */
    fun catchUpEntry(entry: AlarmIndexEntry, nowMillis: Long): AlarmIndexEntry {
        val current = entry.currentOccurrence()
            // Legacy entry with a past trigger: disarm (boot alerts once
            // for recent ones; unlock reconcile rebuilds recurrence).
            ?: return if (entry.triggerAtMillis in 1..nowMillis) {
                entry.copy(triggerAtMillis = 0L)
            } else {
                entry
            }
        val spec = entry.spec()
        val latestDue = ReminderRecurrence.latestDueOccurrence(spec, current, nowMillis)
        val next = spec.nextOccurrence(latestDue)
        val mainAlarm = ReminderRecurrence.mainAlarmOccurrence(spec, latestDue, nowMillis)
        val snoozeAlive = entry.snoozeTriggerAtMillis > nowMillis &&
            entry.snoozeOccurrenceTriggerAtMillis == latestDue.triggerAtMillis
        return entry.copy(
            triggerAtMillis = mainAlarm?.triggerAtMillis ?: 0L,
            targetJalaliYear = latestDue.date.year,
            targetJalaliMonth = latestDue.date.month,
            targetJalaliDay = latestDue.date.day,
            occurrenceTriggerAtMillis = latestDue.triggerAtMillis,
            nextTargetJalaliYear = next?.date?.year ?: 0,
            nextTargetJalaliMonth = next?.date?.month ?: 0,
            nextTargetJalaliDay = next?.date?.day ?: 0,
            nextOccurrenceTriggerAtMillis = next?.triggerAtMillis ?: 0L,
            snoozeTriggerAtMillis = if (snoozeAlive) entry.snoozeTriggerAtMillis else 0L,
            snoozeOccurrenceTriggerAtMillis = if (snoozeAlive) {
                entry.snoozeOccurrenceTriggerAtMillis
            } else {
                0L
            }
        )
    }

    private fun mainAlarmPendingIntent(
        context: Context,
        reminderId: String,
        occurrenceTriggerAtMillis: Long
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        reminderId.hashCode(),
        Intent(context, LocketReminderReceiver::class.java).apply {
            putExtra(EXTRA_REMINDER_ID, reminderId)
            putExtra(EXTRA_OCCURRENCE_TRIGGER, occurrenceTriggerAtMillis)
            putExtra(EXTRA_IS_SNOOZE, false)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun snoozeAlarmPendingIntent(
        context: Context,
        reminderId: String,
        occurrenceTriggerAtMillis: Long
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        (reminderId + "_snooze_alarm").hashCode(),
        Intent(context, LocketReminderReceiver::class.java).apply {
            putExtra(EXTRA_REMINDER_ID, reminderId)
            putExtra(EXTRA_OCCURRENCE_TRIGGER, occurrenceTriggerAtMillis)
            putExtra(EXTRA_IS_SNOOZE, true)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun cancelMainAlarm(context: Context, reminderId: String) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(mainAlarmPendingIntent(context, reminderId, 0L))
    }

    private fun cancelSnoozeAlarm(context: Context, reminderId: String) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(snoozeAlarmPendingIntent(context, reminderId, 0L))
    }

    fun cancelReminderAlarm(context: Context, reminderId: String) {
        cancelMainAlarm(context, reminderId)
        cancelSnoozeAlarm(context, reminderId)
        removeAlarmIndexEntry(context, reminderId)
    }

    /** Arms main + snooze alarms exactly as described by [entry]. */
    fun scheduleFromEntry(context: Context, entry: AlarmIndexEntry, nowMillis: Long) {
        if (entry.triggerAtMillis > 0L) {
            scheduleAlarmRaw(context, entry.id, entry.triggerAtMillis, entry.triggerAtMillis, false)
        } else {
            cancelMainAlarm(context, entry.id)
        }
        if (entry.snoozeTriggerAtMillis > nowMillis) {
            scheduleAlarmRaw(
                context,
                entry.id,
                entry.snoozeTriggerAtMillis,
                entry.snoozeOccurrenceTriggerAtMillis,
                true
            )
        } else {
            cancelSnoozeAlarm(context, entry.id)
        }
    }

    fun scheduleReminderAlarm(context: Context, reminder: ReminderEntity) {
        if (reminder.completed || reminder.deleted) {
            cancelReminderAlarm(context, reminder.id)
            return
        }
        val now = System.currentTimeMillis()
        val entry = entryForReminder(reminder, now, readAlarmIndexEntry(context, reminder.id))
        saveAlarmIndexEntry(context, entry)
        scheduleFromEntry(context, entry, now)
    }

    fun scheduleAlarmRaw(
        context: Context,
        reminderId: String,
        triggerAtMillis: Long,
        occurrenceTriggerAtMillis: Long = triggerAtMillis,
        isSnooze: Boolean = false
    ) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = if (isSnooze) {
            snoozeAlarmPendingIntent(context, reminderId, occurrenceTriggerAtMillis)
        } else {
            mainAlarmPendingIntent(context, reminderId, occurrenceTriggerAtMillis)
        }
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

    /**
     * Locked-state fire handling (C-02): advance the index schedule and arm
     * the next occurrence without touching the encrypted DB. Returns
     * whether a neutral alert should be posted.
     */
    fun applyLockedFire(
        context: Context,
        reminderId: String,
        firedOccurrenceTriggerAtMillis: Long,
        isSnooze: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val entry = readAlarmIndexEntry(context, reminderId) ?: return !isSnooze
        val (updated, notify) = transitionOnFire(
            entry, firedOccurrenceTriggerAtMillis, isSnooze, nowMillis
        )
        saveAlarmIndexEntry(context, updated)
        scheduleFromEntry(context, updated, nowMillis)
        return notify
    }

    /** Records a snooze in the index only (DB locked); main schedule untouched. */
    fun applyLockedSnooze(
        context: Context,
        reminderId: String,
        occurrenceTriggerAtMillis: Long,
        snoozeMinutes: Int,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val entry = readAlarmIndexEntry(context, reminderId) ?: return
        val updated = entry.copy(
            snoozeTriggerAtMillis = nowMillis + snoozeMinutes * 60_000L,
            snoozeOccurrenceTriggerAtMillis = if (occurrenceTriggerAtMillis > 0L) {
                occurrenceTriggerAtMillis
            } else {
                entry.occurrenceTriggerAtMillis
            }
        )
        saveAlarmIndexEntry(context, updated)
        scheduleFromEntry(context, updated, nowMillis)
    }

    /**
     * Reconciles DB rows, the locked-readable index and AlarmManager on
     * unlock (C-02): syncs occurrences that advanced while locked, catches
     * up overdue recurring reminders to the latest due occurrence, arms the
     * next future alarm, and alerts once for a recently-due occurrence that
     * never fired. One-off overdue reminders stay due (no alarm) until done.
     */
    suspend fun reconcileAllAlarmsFromDb(context: Context, db: LocketDatabase) {
        val pending = db.notebookDao().getAllPendingRemindersAcrossAccounts()
        val activeIds = pending.map { it.id }.toSet()
        readAlarmIndex(context).filter { it.id !in activeIds }.forEach {
            cancelReminderAlarm(context, it.id)
        }
        val now = System.currentTimeMillis()
        val settings = AppSettingsStore(context).settings.value
        for (r in pending) {
            val existing = readAlarmIndexEntry(context, r.id)
            var effective = r
            // Occurrences advanced while locked live only in the index: sync DB.
            val indexOccurrence = existing?.currentOccurrence()
            if (existing != null && indexOccurrence != null &&
                indexOccurrence.triggerAtMillis >
                ReminderRecurrence.occurrenceTriggerAt(effective) &&
                existing.recurrence == effective.recurrence
            ) {
                effective = ReminderRecurrence.advancedTo(effective, indexOccurrence, now)
                if (existing.snoozeTriggerAtMillis > now &&
                    existing.snoozeOccurrenceTriggerAtMillis == indexOccurrence.triggerAtMillis
                ) {
                    effective = effective.copy(snoozedUntil = existing.snoozeTriggerAtMillis)
                }
            }
            // Catch up cycles that elapsed with no fire (device off).
            val spec = effective.recurrenceSpec()
            val latestDue = ReminderRecurrence.latestDueOccurrence(
                spec, ReminderRecurrence.currentOccurrence(effective), now
            )
            if (latestDue.triggerAtMillis !=
                ReminderRecurrence.occurrenceTriggerAt(effective)
            ) {
                val keepSnooze = effective.snoozedUntil?.takeIf {
                    it > now &&
                        ReminderRecurrence.occurrenceTriggerAt(effective) ==
                        latestDue.triggerAtMillis
                }
                effective = ReminderRecurrence.advancedTo(effective, latestDue, now)
                    .copy(snoozedUntil = keepSnooze)
            }
            if (effective.snoozedUntil != null && effective.snoozedUntil <= now) {
                effective = effective.copy(
                    snoozedUntil = null,
                    nextTriggerAt = ReminderRecurrence.occurrenceTriggerAt(effective)
                )
            }
            if (effective != r) {
                // A lock racing this reconcile rolls the write back
                // (atomic persist); the alarm index still arms the next
                // occurrence and the next unlock reconciles again.
                runCatching { LocketNotifications.persistReminder(db, effective) }
                    .onFailure {
                        SafeLogger.w("Reminders", "Reconcile persist rolled back")
                    }
            }
            scheduleReminderAlarm(context, effective)
            // Alert once for a recently due occurrence that never fired.
            val occurrenceTrigger = ReminderRecurrence.occurrenceTriggerAt(effective)
            val entryAfter = readAlarmIndexEntry(context, effective.id)
            val snoozed = effective.snoozedUntil?.let { it > now } == true ||
                (entryAfter?.snoozeTriggerAtMillis ?: 0L) > now
            if (occurrenceTrigger in (now - 24 * 60 * 60 * 1000L)..now &&
                entryAfter != null &&
                entryAfter.lastFiredOccurrenceTriggerAtMillis != occurrenceTrigger &&
                !snoozed
            ) {
                showReminderNotification(
                    context, effective,
                    settings.quietHoursEnabled,
                    settings.quietHoursStartHour,
                    settings.quietHoursEndHour
                )
                saveAlarmIndexEntry(
                    context,
                    entryAfter.copy(lastFiredOccurrenceTriggerAtMillis = occurrenceTrigger)
                )
            }
        }
    }

    private fun isInQuietHours(startHour: Int, endHour: Int): Boolean {
        val h = Calendar.getInstance(JalaliCalendar.TEHRAN_TZ).get(Calendar.HOUR_OF_DAY)
        return isQuietHour(h, startHour, endHour)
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
        com.example.modules.assets.MarketRatesRefreshScheduler.ensureScheduled(context)
        val now = System.currentTimeMillis()
        val twentyFourHoursAgo = now - 24 * 60 * 60 * 1000L
        val db = LocketDatabase.getOpenInstanceOrNull()
        if (db == null) {
            // Locked: catch up elapsed cycles from the index alone, alert
            // once (neutral) for a recently due occurrence/snooze, and arm
            // the next future occurrence so recurrence survives reboot.
            for (entry in LocketNotifications.readAlarmIndex(context)) {
                val caughtUp = LocketNotifications.catchUpEntry(entry, now)
                val occurrence = caughtUp.occurrenceTriggerAtMillis
                val dueRecently = occurrence in twentyFourHoursAgo..now &&
                    caughtUp.lastFiredOccurrenceTriggerAtMillis != occurrence &&
                    caughtUp.snoozeTriggerAtMillis <= now
                val snoozeDueRecently = entry.snoozeTriggerAtMillis in twentyFourHoursAgo..now
                val toSave = if (dueRecently) {
                    caughtUp.copy(lastFiredOccurrenceTriggerAtMillis = occurrence)
                } else {
                    caughtUp
                }
                if (dueRecently || snoozeDueRecently) {
                    LocketNotifications.showLockedReminderNotification(context, entry.id)
                }
                // Persist + arm via a fire-free path: save through schedule
                // of the caught-up entry.
                LocketNotifications.saveAlarmIndexEntry(context, toSave)
                LocketNotifications.scheduleFromEntry(context, toSave, now)
            }
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                LocketNotifications.reconcileAllAlarmsFromDb(context, db)
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class LocketReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(LocketNotifications.EXTRA_REMINDER_ID) ?: return
        val firedOccurrence = intent.getLongExtra(
            LocketNotifications.EXTRA_OCCURRENCE_TRIGGER, 0L
        )
        val isSnooze = intent.getBooleanExtra(LocketNotifications.EXTRA_IS_SNOOZE, false)
        val db = LocketDatabase.getOpenInstanceOrNull()
        if (db == null) {
            // C-02: locked — neutral alert, and the index arms the next
            // occurrence so daily/monthly recurrence does not stop here.
            val notify = LocketNotifications.applyLockedFire(
                context, id, firedOccurrence, isSnooze
            )
            if (notify) {
                LocketNotifications.showLockedReminderNotification(context, id)
            }
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = AppSettingsStore(context).settings.value
                val dao = db.notebookDao()
                val reminder = dao.findReminderById(id)
                if (reminder == null || reminder.completed || reminder.deleted) {
                    LocketNotifications.cancelReminderAlarm(context, id)
                    return@launch
                }
                val now = System.currentTimeMillis()
                val currentTrigger = ReminderRecurrence.occurrenceTriggerAt(reminder)
                if (isSnooze) {
                    // H-03: snooze fire alerts for the same occurrence and
                    // never advances the recurrence.
                    val cleared = if (reminder.snoozedUntil != null &&
                        (firedOccurrence == 0L || firedOccurrence == currentTrigger)
                    ) {
                        reminder.copy(
                            snoozedUntil = null,
                            nextTriggerAt = currentTrigger,
                            updatedAt = now,
                            version = reminder.version + 1
                        ).also {
                            runCatching { LocketNotifications.persistReminder(db, it) }
                                .onFailure {
                                    SafeLogger.w("Reminders", "Snooze-clear persist rolled back")
                                }
                        }
                    } else {
                        reminder
                    }
                    LocketNotifications.showReminderNotification(
                        context, cleared, settings.quietHoursEnabled,
                        settings.quietHoursStartHour, settings.quietHoursEndHour
                    )
                    LocketNotifications.scheduleReminderAlarm(context, cleared)
                    return@launch
                }
                val fired = if (firedOccurrence > 0L) firedOccurrence else currentTrigger
                if (fired < currentTrigger) {
                    // Stale alarm for an already-advanced occurrence.
                    LocketNotifications.scheduleReminderAlarm(context, reminder)
                    return@launch
                }
                var effective = reminder
                if (fired > currentTrigger) {
                    // Next cycle fired: advance the stored occurrence to it
                    // exactly once, then arm the following occurrence.
                    val spec = reminder.recurrenceSpec()
                    val indexOccurrence = LocketNotifications
                        .readAlarmIndexEntry(context, id)?.currentOccurrence()
                    val target = when {
                        indexOccurrence != null &&
                            indexOccurrence.triggerAtMillis == fired -> indexOccurrence
                        else -> {
                            var occ = ReminderRecurrence.currentOccurrence(reminder)
                            var guard = 0
                            while (occ.triggerAtMillis < fired && guard++ < 10_000) {
                                occ = spec.nextOccurrence(occ) ?: break
                            }
                            occ.takeIf { it.triggerAtMillis == fired }
                        }
                    }
                    if (target != null) {
                        effective = ReminderRecurrence.advancedTo(reminder, target, now)
                        runCatching { LocketNotifications.persistReminder(db, effective) }
                            .onFailure {
                                SafeLogger.w("Reminders", "Advance persist rolled back")
                            }
                    }
                }
                val snoozeSuppresses = effective.snoozedUntil?.let { it > now } == true
                if (!snoozeSuppresses) {
                    LocketNotifications.showReminderNotification(
                        context, effective, settings.quietHoursEnabled,
                        settings.quietHoursStartHour, settings.quietHoursEndHour
                    )
                }
                // Arm next occurrence; current stays due until done/superseded.
                LocketNotifications.scheduleReminderAlarm(context, effective)
                LocketNotifications.readAlarmIndexEntry(context, id)?.let { entry ->
                    LocketNotifications.saveAlarmIndexEntry(
                        context,
                        entry.copy(lastFiredOccurrenceTriggerAtMillis = fired)
                    )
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
        val occurrence = intent.getLongExtra(
            LocketNotifications.EXTRA_OCCURRENCE_TRIGGER, 0L
        )
        val db = LocketDatabase.getOpenInstanceOrNull()
        if (db == null) {
            // Snooze tapped after the app locked: keep it in the index as a
            // separate one-off alarm; recurrence schedule is untouched.
            LocketNotifications.applyLockedSnooze(context, id, occurrence, snoozeMin)
            NotificationManagerCompat.from(context).cancel(id.hashCode())
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = db.notebookDao()
                val reminder = dao.findReminderById(id) ?: return@launch
                val now = System.currentTimeMillis()
                val currentTrigger = ReminderRecurrence.occurrenceTriggerAt(reminder)
                if (occurrence > 0L && occurrence < currentTrigger) {
                    // Stale notification from a previous cycle: one-off
                    // snooze alert only, stored occurrence must not move.
                    LocketNotifications.applyLockedSnooze(context, id, occurrence, snoozeMin, now)
                } else {
                    // H-03: snooze never overwrites the occurrence trigger.
                    val updated = reminder.copy(
                        snoozedUntil = now + snoozeMin * 60_000L,
                        nextTriggerAt = currentTrigger,
                        updatedAt = now,
                        version = reminder.version + 1
                    )
                    runCatching { LocketNotifications.persistReminder(db, updated) }
                        .onFailure {
                            SafeLogger.w("Reminders", "Snooze persist rolled back")
                        }
                    LocketNotifications.scheduleReminderAlarm(context, updated)
                }
                NotificationManagerCompat.from(context).cancel(id.hashCode())
            } finally {
                pendingResult.finish()
            }
        }
    }
}

/**
 * M-14: exact-alarm permission changes. When the user grants
 * SCHEDULE_EXACT_ALARM in system settings, every indexed reminder is
 * re-armed exactly immediately (previously alarms stayed inexact until
 * the next unlock/boot). When it is denied/revoked, the user gets a
 * neutral warning instead of silently late reminders.
 */
class LocketExactAlarmPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !=
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        ) {
            return
        }
        if (LocketNotifications.canScheduleExactAlarms(context)) {
            val db = LocketDatabase.getOpenInstanceOrNull()
            if (db == null) {
                LocketNotifications.rescheduleAllFromIndex(context)
            } else {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        LocketNotifications.reconcileAllAlarmsFromDb(context, db)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        } else {
            LocketNotifications.showExactAlarmDeniedWarning(context)
        }
    }
}
