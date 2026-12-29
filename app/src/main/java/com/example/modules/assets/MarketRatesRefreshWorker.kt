package com.example.modules.assets

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.core.data.AppSettingsStore
import com.example.core.data.MarketRateEntity
import com.example.core.notifications.LocketNotifications
import com.example.core.notifications.NotificationRateCache
import com.example.core.util.AppResult
import com.example.core.util.SafeLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/**
 * Single batched TGJU public-rate refresh helper usable both while the app is
 * locked (cold start / pre-PIN app open) and from the 3-hour background worker.
 *
 * Privacy: touches ONLY public market rates in [NotificationRateCache] — never
 * opens the encrypted database, never reads balances, holdings, or SMS data.
 */
object PublicRateRefresher {
    const val BACKGROUND_INTERVAL_MS = MarketRatesRepository.BACKGROUND_REFRESH_INTERVAL_MS
    const val JITTER_TOLERANCE_MS = 5 * 60_000L // 5 min slack for WorkManager batching
    const val COALESCE_FLOOR_MS = MarketRatesRepository.MIN_MANUAL_REFRESH_COOLDOWN_MS

    private val mutex = Mutex()

    /**
     * Pure decision rule for background refresh: fetch only when there is no
     * cached rate yet or the newest rate is older than ~3 hours, honoring the
     * short anti-spam coalescing floor.
     */
    fun shouldBackgroundFetch(
        latestFetchedAt: Long?,
        lastAttemptAt: Long,
        nowMillis: Long
    ): Boolean {
        val cooldownOk = lastAttemptAt == 0L || (nowMillis - lastAttemptAt) >= COALESCE_FLOOR_MS
        if (!cooldownOk) return false
        if (latestFetchedAt == null || latestFetchedAt <= 0L) return true
        return (nowMillis - latestFetchedAt) >= (BACKGROUND_INTERVAL_MS - JITTER_TOLERANCE_MS)
    }

    /**
     * Computes delay until the next 3-hour background check based on the newest
     * cached fetch timestamp, so opening the app or refreshing resets the window
     * instead of polling on a fixed blind interval.
     */
    fun computeNextDelayMs(
        latestFetchedAt: Long?,
        nowMillis: Long
    ): Long {
        if (latestFetchedAt == null || latestFetchedAt <= 0L) return BACKGROUND_INTERVAL_MS
        val elapsed = (nowMillis - latestFetchedAt).coerceAtLeast(0L)
        return (BACKGROUND_INTERVAL_MS - elapsed).coerceIn(0L, BACKGROUND_INTERVAL_MS)
    }

    suspend fun refresh(
        context: Context,
        force: Boolean,
        fetcher: suspend (Long) -> AppResult<List<MarketRateEntity>> = { now ->
            TgjuRateClient.fetchRates(fetchedAtMillis = now)
        },
        clock: () -> Long = { System.currentTimeMillis() }
    ): Boolean = mutex.withLock {
        val appContext = context.applicationContext
        val now = clock()
        val cachedByKey = NotificationRateCache.loadRates(appContext)
        val latestFetched = cachedByKey.values.maxOfOrNull { it.fetchedAt }?.takeIf { it > 0L }
        val lastAttempt = NotificationRateCache.getLastAttemptAt(appContext)

        val shouldRun = if (force) {
            lastAttempt == 0L || (now - lastAttempt) >= COALESCE_FLOOR_MS
        } else {
            shouldBackgroundFetch(latestFetched, lastAttempt, now)
        }
        if (!shouldRun) return@withLock false

        NotificationRateCache.setLastAttemptAt(appContext, now)
        when (val res = fetcher(now)) {
            is AppResult.Ok -> {
                val accepted = MarketRatesRepository.filterPlausibleRates(res.value, cachedByKey, now)
                if (accepted.isEmpty()) return@withLock false
                NotificationRateCache.saveRates(appContext, accepted)
                val settings = AppSettingsStore(appContext).settings.value
                if (settings.setupCompleted && settings.smsTrackingEnabled) {
                    LocketNotifications.syncPersistentStatusNotification(appContext, enabled = true)
                    MarketRatesRefreshScheduler.scheduleNext(
                        appContext,
                        delayMs = BACKGROUND_INTERVAL_MS,
                        replace = true
                    )
                }
                true
            }
            is AppResult.Err -> {
                SafeLogger.w("RatesRefresh", "Public rate refresh failed: ${res.error::class.simpleName}")
                false
            }
        }
    }
}

/**
 * Battery-optimal one-shot WorkManager scheduler for the 3-hour rate refresh.
 *
 * Why OneTimeWorkRequest (REPLACE) instead of PeriodicWorkRequest?
 * - Opening the app resets the 3-hour countdown, so active users trigger ZERO
 *   background fetches.
 * - Idle users trigger at most 1 batched HTTPS GET every 3 hours (<= 8/day),
 *   strictly gated by NetworkType.CONNECTED and scheduled inside OS Doze /
 *   App Standby windows with zero manual wakelocks and zero polling loops.
 */
object MarketRatesRefreshScheduler {
    const val UNIQUE_WORK_NAME = "locket_market_rates_3h"
    const val BACKOFF_MINUTES = 30L
    const val MAX_RETRY_ATTEMPTS = 3

    fun buildWorkRequest(delayMs: Long) =
        OneTimeWorkRequestBuilder<MarketRatesRefreshWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .build()

    fun scheduleNext(
        context: Context,
        delayMs: Long = PublicRateRefresher.BACKGROUND_INTERVAL_MS,
        replace: Boolean = true
    ) {
        val appContext = context.applicationContext
        val settings = runCatching { AppSettingsStore(appContext).settings.value }.getOrNull()
        if (settings == null || !settings.setupCompleted || !settings.smsTrackingEnabled) {
            cancel(appContext)
            return
        }
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        runCatching {
            WorkManager.getInstance(appContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, buildWorkRequest(delayMs))
        }.onFailure { err ->
            SafeLogger.w("RatesRefresh", "WorkManager schedule skipped: ${err.javaClass.simpleName}")
        }
    }

    fun ensureScheduled(context: Context) {
        val appContext = context.applicationContext
        val latest = NotificationRateCache.getLatestFetchedAt(appContext)
        val delay = PublicRateRefresher.computeNextDelayMs(latest, System.currentTimeMillis())
        scheduleNext(appContext, delayMs = delay, replace = false)
    }

    fun cancel(context: Context) {
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}

class MarketRatesRefreshWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = AppSettingsStore(applicationContext).settings.value
        if (!settings.setupCompleted || !settings.smsTrackingEnabled) {
            return Result.success()
        }

        val now = System.currentTimeMillis()
        val latest = NotificationRateCache.getLatestFetchedAt(applicationContext)
        val lastAttempt = NotificationRateCache.getLastAttemptAt(applicationContext)

        // Already fresh (e.g. user opened app shortly before this window) — just push timer forward.
        if (latest != null && (now - latest) < (PublicRateRefresher.BACKGROUND_INTERVAL_MS - PublicRateRefresher.JITTER_TOLERANCE_MS)) {
            MarketRatesRefreshScheduler.scheduleNext(
                applicationContext,
                delayMs = PublicRateRefresher.computeNextDelayMs(latest, now),
                replace = true
            )
            return Result.success()
        }

        if (!PublicRateRefresher.shouldBackgroundFetch(latest, lastAttempt, now)) {
            MarketRatesRefreshScheduler.scheduleNext(
                applicationContext,
                delayMs = PublicRateRefresher.BACKGROUND_INTERVAL_MS,
                replace = true
            )
            return Result.success()
        }

        val refreshed = PublicRateRefresher.refresh(applicationContext, force = false)
        return when {
            refreshed -> Result.success() // PublicRateRefresher already scheduled the next +3h cycle.
            runAttemptCount < MarketRatesRefreshScheduler.MAX_RETRY_ATTEMPTS -> Result.retry()
            else -> {
                // Bound retries during prolonged outages — wait a full 3h cycle instead of draining battery.
                MarketRatesRefreshScheduler.scheduleNext(
                    applicationContext,
                    delayMs = PublicRateRefresher.BACKGROUND_INTERVAL_MS,
                    replace = true
                )
                Result.success()
            }
        }
    }
}
