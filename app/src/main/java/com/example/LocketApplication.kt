package com.example

import android.app.Application
import com.example.core.di.AppContainer
import com.example.core.notifications.LocketNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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
        // Defer non-critical disk/WorkManager startup work off the first-frame main thread.
        val appContext = applicationContext
        container.appScope.launch(Dispatchers.IO) {
            val settings = container.settingsStore.settings.value
            LocketNotifications.syncPersistentStatusNotification(
                appContext,
                settings.setupCompleted && settings.smsTrackingEnabled
            )
            com.example.modules.assets.MarketRatesRefreshScheduler.ensureScheduled(appContext)
        }
    }
}
