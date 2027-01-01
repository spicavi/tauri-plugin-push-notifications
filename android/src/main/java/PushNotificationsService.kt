// The FCM entry point.
//
//   - notification messages with the app in BACKGROUND go to the system
//     tray (FCM's default) and never reach this service; the tap arrives as
//     an activity intent (`NotificationTaps.kt`).
//   - messages with the app in FOREGROUND become `notificationReceived`.
//   - data-only messages with the app in BACKGROUND are dropped. They reach
//     this service in any state, even in a process started just for them, but
//     the event means "arrived while the app was in front", and queueing one
//     for the next launch would report it as that. Send a notification
//     message for anything the user must see.

package app.tauri.pushnotifications

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import app.tauri.Logger
import app.tauri.plugin.JSObject
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class PushNotificationsService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        // FCM has already checked this for a notification message.
        if (message.notification == null && !inForeground()) {
            Logger.debug("push-notifications: dropped a data-only message (app in background)")
            return
        }
        val payload = JSObject()
        message.notification?.title?.let { payload.put("title", it) }
        message.notification?.body?.let { payload.put("body", it) }
        val data = JSObject()
        for ((key, value) in message.data) data.put(key, value)
        payload.put("data", data)
        Events.emit(EVENT_RECEIVED, payload)
    }

    override fun onNewToken(token: String) = PushToken.refreshed(token)

    /** The check FCM uses to choose between the tray and the app. */
    private fun inForeground(): Boolean {
        val process = RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(process)
        return process.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}
