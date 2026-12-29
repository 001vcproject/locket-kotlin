package com.example.modules.assets

import com.example.core.data.AssetsDao
import com.example.core.data.MarketRateEntity
import com.example.core.util.AppResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class MarketRatesStatus(
    val isRefreshing: Boolean = false,
    val lastFetchedAt: Long? = null,
    val isOfflineOrError: Boolean = false,
    val errorFa: String? = null
) {
    fun isStale(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val fetched = lastFetchedAt ?: return false
        return (nowMillis - fetched) > MarketRatesRepository.STALE_THRESHOLD_MS
    }
}

/**
 * Room-backed cache & throttled fetcher for TGJU live rates.
 *
 * Caching & battery policy:
 * - Auto-refresh runs ONLY when unlocked/foregrounded and cached rates are older than 15 minutes.
 * - Manual refresh enforces a 30-second cooldown to avoid wasteful requests.
 * - Zero background polling timers when locked or backgrounded.
 * - On network error/offline, keeps last known cached prices & their original timestamp untouched.
 */
class MarketRatesRepository(
    private val assetsDao: AssetsDao,
    private val fetcher: suspend (Long) -> AppResult<List<MarketRateEntity>> = { now ->
        TgjuRateClient.fetchRates(fetchedAtMillis = now)
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onRatesUpdated: ((List<MarketRateEntity>) -> Unit)? = null
) {
    private val refreshMutex = Mutex()
    @Volatile private var lastAttemptAt: Long = 0L

    private val _status = MutableStateFlow(MarketRatesStatus())
    val status: StateFlow<MarketRatesStatus> = _status.asStateFlow()

    fun observeRates(): Flow<List<MarketRateEntity>> = assetsDao.observeMarketRates()

    suspend fun hydrateLastFetchedFromDb() {
        val cached = assetsDao.getMarketRatesOnce()
        val latest = cached.maxOfOrNull { it.fetchedAt }
        if (latest != null && latest > (_status.value.lastFetchedAt ?: 0L)) {
            _status.value = _status.value.copy(lastFetchedAt = latest)
        }
        if (cached.isNotEmpty()) {
            onRatesUpdated?.invoke(cached)
        }
    }

    suspend fun refreshIfNeeded(force: Boolean = false): Boolean = refreshMutex.withLock {
        val now = clock()
        val cached = assetsDao.getMarketRatesOnce()
        val latestFetched = cached.maxOfOrNull { it.fetchedAt }
        if (latestFetched != null && _status.value.lastFetchedAt != latestFetched) {
            _status.value = _status.value.copy(lastFetchedAt = latestFetched)
        }

        if (!shouldFetch(latestFetched, lastAttemptAt, now, force)) {
            return@withLock false
        }

        lastAttemptAt = now
        _status.value = _status.value.copy(isRefreshing = true, errorFa = null)
        when (val res = fetcher(now)) {
            is AppResult.Ok -> {
                val cachedByKey = cached.associateBy { it.assetKey }
                val accepted = filterPlausibleRates(res.value, cachedByKey, now)
                if (accepted.isNotEmpty()) {
                    assetsDao.upsertMarketRates(accepted)
                    onRatesUpdated?.invoke(accepted)
                    _status.value = MarketRatesStatus(
                        isRefreshing = false,
                        lastFetchedAt = now,
                        isOfflineOrError = false,
                        errorFa = null
                    )
                    true
                } else {
                    _status.value = _status.value.copy(
                        isRefreshing = false,
                        isOfflineOrError = true,
                        errorFa = "پاسخ معتبری از منبع نرخ دریافت نشد."
                    )
                    false
                }
            }
            is AppResult.Err -> {
                _status.value = _status.value.copy(
                    isRefreshing = false,
                    isOfflineOrError = true,
                    errorFa = if (latestFetched != null) {
                        "اتصال برقرار نشد؛ آخرین نرخ ذخیره‌شده نمایش داده می‌شود."
                    } else {
                        "دریافت نرخ روز ناموفق بود. اتصال اینترنت را بررسی کنید."
                    }
                )
                false
            }
        }
    }

    companion object {
        const val MIN_AUTO_REFRESH_INTERVAL_MS = 15 * 60_000L // 15 minutes
        const val MIN_MANUAL_REFRESH_COOLDOWN_MS = 30_000L // 30 seconds
        const val STALE_THRESHOLD_MS = 60 * 60_000L // 60 minutes
        private const val MAX_PLAUSIBLE_JUMP_WINDOW_MS = 7L * 24 * 60 * 60_000L
        private const val MAX_PLAUSIBLE_JUMP_RATIO = 0.60

        fun isItemStale(rate: MarketRateEntity, nowMillis: Long = System.currentTimeMillis()): Boolean =
            (nowMillis - rate.fetchedAt) > STALE_THRESHOLD_MS

        internal fun filterPlausibleRates(
            incoming: List<MarketRateEntity>,
            cachedByKey: Map<String, MarketRateEntity>,
            nowMillis: Long
        ): List<MarketRateEntity> = incoming.filter { rate ->
            if (rate.priceRial <= 0L) return@filter false
            val prev = cachedByKey[rate.assetKey] ?: return@filter true
            if (prev.priceRial <= 0L || (nowMillis - prev.fetchedAt) > MAX_PLAUSIBLE_JUMP_WINDOW_MS) {
                return@filter true
            }
            val ratio = kotlin.math.abs(rate.priceRial - prev.priceRial).toDouble() / prev.priceRial.toDouble()
            ratio <= MAX_PLAUSIBLE_JUMP_RATIO
        }

        internal fun shouldFetch(
            lastFetchedAt: Long?,
            lastAttemptAt: Long,
            nowMillis: Long,
            force: Boolean
        ): Boolean {
            if (force) {
                return lastAttemptAt == 0L || (nowMillis - lastAttemptAt) >= MIN_MANUAL_REFRESH_COOLDOWN_MS
            }
            if (lastFetchedAt == null) {
                return lastAttemptAt == 0L || (nowMillis - lastAttemptAt) >= MIN_MANUAL_REFRESH_COOLDOWN_MS
            }
            return (nowMillis - lastFetchedAt) >= MIN_AUTO_REFRESH_INTERVAL_MS &&
                (nowMillis - lastAttemptAt) >= MIN_MANUAL_REFRESH_COOLDOWN_MS
        }
    }
}
