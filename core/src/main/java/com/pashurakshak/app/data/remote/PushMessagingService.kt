package com.pashurakshak.app.data.remote

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.pashurakshak.app.data.sync.SyncEngine
import com.pashurakshak.app.notifications.AppNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/**
 * Receives FCM push messages and shows a local notification.
 *
 * Send data-only messages so this callback fires in both foreground and background:
 *   { "title": "...", "body": "..." }
 * Tapping the notification opens the app on the Alerts screen.
 *
 * Requires app/google-services.json (see google-services.json.example / README).
 */
class PushMessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val title = message.data["title"]
            ?: message.notification?.title
            ?: DEFAULT_TITLE
        val body = message.data["body"]
            ?: message.notification?.body

        if (body != null) {
            AppNotifications.show(applicationContext, title, body)
        }

        // Data push from the backend: a vet changed this case. Pull it now so
        // the farmer's screen does not wait for the next periodic sync.
        if (message.data["type"] == "report_updated") {
            SyncEngine.requestPull(force = true)
        }
    }

    override fun onNewToken(token: String) {
        Log.d(TAG, "FCM token refreshed — re-registering with backend")
        if (com.pashurakshak.app.data.SessionManager.role == null) return
        val role = com.pashurakshak.app.data.SessionManager.role ?: return
        // Best-effort re-registration so cluster pushes keep working after token rotation.
        GlobalScope.launch(Dispatchers.IO) {
            runCatching {
                com.pashurakshak.app.di.ServiceLocator.authRepository
                    .registerDeviceTokenPublic(role)
            }
        }
    }

    private companion object {
        const val TAG = "PushMessagingService"
        const val DEFAULT_TITLE = "PashuRakshak alert"
    }
}
