package com.example

import android.app.Application
import com.example.core.di.AppContainer
import com.example.core.notifications.LocketNotifications

class LocketApplication : Application() {
    lateinit var container: AppContainer
        private set

    /** Test seam: swap in a container backed by the local mock backend. */
    fun overrideContainerForTests(testContainer: AppContainer) {
        container = testContainer
    }

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        LocketNotifications.ensureChannels(this)
        val settings = container.settingsStore.settings.value
        LocketNotifications.syncPersistentStatusNotification(
            this,
            settings.setupCompleted && settings.smsTrackingEnabled
        )
        com.example.modules.assets.MarketRatesRefreshScheduler.ensureScheduled(this)
    }
}
