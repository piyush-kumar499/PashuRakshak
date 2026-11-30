package com.pashurakshak.app

import android.app.Application
import com.pashurakshak.app.data.SessionManager
import com.pashurakshak.app.data.sync.NetworkReconnectObserver
import com.pashurakshak.app.data.sync.SyncEngine
import com.pashurakshak.app.data.sync.SyncScheduler
import com.pashurakshak.app.di.ServiceLocator
import com.pashurakshak.app.notifications.AppNotifications

class PashuRakshakApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        SessionManager.initialize(this)
        ServiceLocator.initialize(this)
        AppNotifications.ensureChannel(this)
        // Offline sync engine: a 15-minute WorkManager safety net for when the
        // process dies, plus an immediate in-process flush/refresh on start.
        SyncScheduler.schedulePeriodic(this)
        SyncEngine.onAppStarted()
        NetworkReconnectObserver.register(this)
    }
}
