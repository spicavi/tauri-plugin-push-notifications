// Token refresh events.
//
// FCM calls `onNewToken` for a device's first token too, in no fixed order
// with the `registerForPush` call that caused it. Only tokens that
// `registerForPush` does not itself return are worth an event.

package app.tauri.pushnotifications

import app.tauri.plugin.JSObject
import com.google.android.gms.tasks.Task

internal object PushToken {
    @Volatile private var registration: Task<String>? = null
    private var returned: String? = null // main thread only

    /** Note the token `registerForPush` is about to return. */
    fun registering(task: Task<String>) {
        registration = task
        task.addOnSuccessListener {
            returned = it
            // Whatever is still queued is no newer than this one.
            Events.discardQueued(EVENT_TOKEN)
        }
    }

    fun refreshed(token: String) {
        val payload = JSObject().put("token", token)
        val task = registration ?: return Events.emit(EVENT_TOKEN, payload)
        // Runs after the listener above, also when the task is long done.
        task.addOnCompleteListener { if (token != returned) Events.emit(EVENT_TOKEN, payload) }
    }
}
