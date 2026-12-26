// Delivery of plugin events to JS.
//
// `trigger()` drops an event that has no registered listener, so each event is
// held in its own queue until `startNotificationEvents` arms it. Arming one
// event leaves the others queued for their own listener.
//
// Static, because taps, messages and tokens can arrive before the plugin
// loads. All state is confined to the main thread.

package app.tauri.pushnotifications

import android.os.Handler
import android.os.Looper
import app.tauri.plugin.JSObject

internal const val EVENT_RECEIVED = "notificationReceived"
internal const val EVENT_TAPPED = "notificationTapped"
internal const val EVENT_TOKEN = "pushTokenRefreshed"

/** Never emitted on Android; listed so the event can still be armed. */
internal const val EVENT_LIVE_TOKEN = "liveActivityPushToken"

internal object Events {
    private val all = listOf(EVENT_RECEIVED, EVENT_TAPPED, EVENT_TOKEN, EVENT_LIVE_TOKEN)
    private val handler = Handler(Looper.getMainLooper())
    private val armed = mutableSetOf<String>()
    private val queued = mutableMapOf<String, MutableList<JSObject>>()

    /** The loaded plugin's `trigger`. */
    var trigger: ((String, JSObject) -> Unit)? = null

    fun emit(event: String, payload: JSObject) {
        handler.post {
            val send = trigger
            if (send != null && event in armed) send(event, payload)
            else queued.getOrPut(event) { mutableListOf() }.add(payload)
        }
    }

    /** Arm [event] (all of them if null) and flush what it queued. */
    fun arm(event: String?, done: () -> Unit) {
        handler.post {
            for (name in if (event == null) all else listOf(event)) {
                armed.add(name)
                queued.remove(name)?.forEach { trigger?.invoke(name, it) }
            }
            done()
        }
    }

    fun discardQueued(event: String) {
        handler.post { queued.remove(event) }
    }
}
