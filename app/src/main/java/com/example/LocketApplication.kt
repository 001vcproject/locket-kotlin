package com.example

import android.app.Application
import com.example.core.di.AppContainer
import com.example.core.notifications.LocketNotifications

class LocketApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        LocketNotifications.ensureChannels(this)
        val settings = container.settingsStore.settings.value
        LocketNotifications.syncPersistentStatusNotification(
            this,
            settings.setupCompleted && settings.smsTrackingEnabled
        )
    }
}
