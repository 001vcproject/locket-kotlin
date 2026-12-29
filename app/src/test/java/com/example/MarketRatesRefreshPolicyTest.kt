package com.example

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.data.MarketRateEntity
import com.example.core.notifications.NotificationRateCache
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.MarketRatesRefreshScheduler
import com.example.modules.assets.MarketRatesRepository
import com.example.modules.assets.PublicRateRefresher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MarketRatesRefreshPolicyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setMinimumLoggingLevel(Log.DEBUG)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        NotificationRateCache.clear(context)
        AppSettingsStore(context).update {
            it.copy(setupCompleted = true, smsTrackingEnabled = true)
        }
    }

    @Test
    fun `shouldBackgroundFetch enforces 3-hour window and 30s coalescing floor`() {
        val t0 = 1_760_000_000_000L
        val threeHours = PublicRateRefresher.BACKGROUND_INTERVAL_MS

        // Never fetched -> should fetch immediately
        assertTrue(PublicRateRefresher.shouldBackgroundFetch(null, 0L, t0))

        // Inside 30s coalescing floor -> skip
        assertFalse(PublicRateRefresher.shouldBackgroundFetch(null, t0 - 10_000L, t0))

        // 2 hours old -> skip background fetch
        assertFalse(PublicRateRefresher.shouldBackgroundFetch(t0 - 2 * 60 * 60_000L, t0 - 2 * 60 * 60_000L, t0))

        // Exactly 3h old -> fetch
        assertTrue(PublicRateRefresher.shouldBackgroundFetch(t0 - threeHours, t0 - threeHours, t0))

        // Next delay calculation resets to full 3h after fresh fetch and shrinks as time elapses
        assertEquals(threeHours, PublicRateRefresher.computeNextDelayMs(t0, t0))
        assertEquals(60 * 60_000L, PublicRateRefresher.computeNextDelayMs(t0 - 2 * 60 * 60_000L, t0))
        assertEquals(0L, PublicRateRefresher.computeNextDelayMs(t0 - 4 * 60 * 60_000L, t0))
    }

    @Test
    fun `PublicRateRefresher refreshes on app open, coalesces duplicates, and preserves cache offline`() = runTest {
        var now = 1_760_000_000_000L
        var calls = 0
        var offline = false
        var price = 820_000L

        val fakeFetcher: suspend (Long) -> AppResult<List<MarketRateEntity>> = { ts ->
            calls++
            if (offline) AppResult.Err(AppError.NetworkOffline)
            else AppResult.Ok(
                listOf(MarketRateEntity(AssetCatalog.USD.key, price, fetchedAt = ts))
            )
        }

        // First open fetches immediately
        assertTrue(PublicRateRefresher.refresh(context, force = true, fetcher = fakeFetcher, clock = { now }))
        assertEquals(1, calls)
        assertEquals(820_000L, NotificationRateCache.loadRates(context)[AssetCatalog.USD.key]?.priceRial)

        // Rotation / quick re-entry 5s later is coalesced (zero extra call)
        now += 5_000L
        assertFalse(PublicRateRefresher.refresh(context, force = true, fetcher = fakeFetcher, clock = { now }))
        assertEquals(1, calls)

        // Re-opening after 2 min ALWAYS refreshes immediately (no 15-min wait)
        now += 120_000L
        price = 835_000L
        assertTrue(PublicRateRefresher.refresh(context, force = true, fetcher = fakeFetcher, clock = { now }))
        assertEquals(2, calls)
        assertEquals(835_000L, NotificationRateCache.loadRates(context)[AssetCatalog.USD.key]?.priceRial)

        // Offline error leaves cached price untouched
        now += 60_000L
        offline = true
        assertFalse(PublicRateRefresher.refresh(context, force = true, fetcher = fakeFetcher, clock = { now }))
        assertEquals(3, calls)
        assertEquals(835_000L, NotificationRateCache.loadRates(context)[AssetCatalog.USD.key]?.priceRial)
    }

    @Test
    fun `MarketRatesRefreshScheduler enqueues network-constrained unique work and cancels when disabled`() {
        MarketRatesRefreshScheduler.scheduleNext(context, replace = true)
        val wm = WorkManager.getInstance(context)
        val infos = wm.getWorkInfosForUniqueWork(MarketRatesRefreshScheduler.UNIQUE_WORK_NAME).get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.first().state)
        assertEquals(NetworkType.CONNECTED, infos.first().constraints.requiredNetworkType)

        // Disabling tracking cancels pending background refresh
        AppSettingsStore(context).update { it.copy(smsTrackingEnabled = false) }
        MarketRatesRefreshScheduler.scheduleNext(context, replace = true)
        val afterDisable = wm.getWorkInfosForUniqueWork(MarketRatesRefreshScheduler.UNIQUE_WORK_NAME).get()
        assertTrue(afterDisable.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun `MarketRatesRepository mergeExternalRates pulls newer background-cached prices into Room`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = MarketRatesRepository(db.assetsDao())
            val oldTime = 1_760_000_000_000L
            db.assetsDao().upsertMarketRates(
                listOf(MarketRateEntity(AssetCatalog.USD.key, 800_000L, fetchedAt = oldTime))
            )

            // Older external rate ignored
            repo.mergeExternalRates(
                listOf(MarketRateEntity(AssetCatalog.USD.key, 750_000L, fetchedAt = oldTime - 60_000L))
            )
            assertEquals(800_000L, db.assetsDao().getMarketRatesOnce().single().priceRial)

            // Newer external rate merged and updates status timestamp
            val newTime = oldTime + 3 * 60 * 60_000L
            repo.mergeExternalRates(
                listOf(MarketRateEntity(AssetCatalog.USD.key, 845_000L, fetchedAt = newTime))
            )
            assertEquals(845_000L, repo.observeRates().first().single().priceRial)
            assertEquals(newTime, repo.status.value.lastFetchedAt)
        } finally {
            db.close()
        }
    }
}
