// Live activities: an ongoing notification, shown as a Live Update on
// Android 16+.
//
// The notification itself is the only record of an activity. Asking the OS
// which ones are showing stays right across restarts, user dismissals and
// system removals, which a list of our own would not.

package app.tauri.pushnotifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import kotlin.math.roundToInt

private const val LIVE_CHANNEL_ID = "live_activities"

/** The tag keeps these apart from reminders, which post untagged ids. */
private const val TAG_PREFIX = "app.tauri.pushnotifications.live:"

private const val EXTRA_STATE = "app.tauri.pushnotifications.state"
private const val EXTRA_ENDED = "app.tauri.pushnotifications.ended"

// Notification.EXTRA_REQUEST_PROMOTED_ONGOING, which needs compileSdk 36.1.
private const val EXTRA_PROMOTE = "android.requestPromotedOngoing"

internal class LiveActivities(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** Last states posted: the OS may still be applying the latest one. */
    private val posted = mutableMapOf<String, JSONObject>()

    fun ids(): Set<String> = active().keys

    fun start(id: String, title: String, state: JSONObject) {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(
                LIVE_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            ).setName("Live activities").setSound(null, null).build()
        )
        post(id, title, state)
    }

    /** False if [id] is not live. */
    fun update(id: String, state: JSONObject): Boolean {
        val title = active()[id]?.title() ?: return false
        post(id, title, state)
        return true
    }

    /** Remove at [dismissAtMs], showing [state] (default: the last one) until
     *  then. Android 7 has no notification timeout, so it removes at once. */
    fun end(id: String, state: JSONObject?, dismissAtMs: Long) {
        val notification = active()[id] ?: return
        if (dismissAtMs <= System.currentTimeMillis() || Build.VERSION.SDK_INT < 26) {
            manager.cancel(TAG_PREFIX + id, 0)
            return
        }
        val last =
            state ?: posted[id] ?: JSONObject(notification.extras.getString(EXTRA_STATE)!!)
        post(id, notification.title(), last, dismissAtMs)
    }

    private fun active(): Map<String, Notification> =
        manager.activeNotifications
            .filter { it.tag?.startsWith(TAG_PREFIX) == true }
            .filterNot { it.notification.extras.getBoolean(EXTRA_ENDED) }
            .associate { it.tag.removePrefix(TAG_PREFIX) to it.notification }

    private fun Notification.title() =
        extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString()

    /** [dismissAtMs] marks the activity as ended. */
    private fun post(id: String, title: String, state: JSONObject, dismissAtMs: Long? = null) {
        posted[id] = state
        val status = if (state.has("status")) state.getString("status") else null
        val percent =
            if (state.has("progress"))
                (state.getDouble("progress") * 100).roundToInt().coerceIn(0, 100)
            else null
        val now = System.currentTimeMillis()

        val builder =
            NotificationCompat.Builder(context, LIVE_CHANNEL_ID)
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle(title)
                .setContentText(status)
                .setContentIntent(
                    tapIntent(context, "live:$id", title, status, state.optJSONObject("data"))
                )
                .setOngoing(dismissAtMs == null)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addExtras(
                    Bundle().apply {
                        putString(EXTRA_STATE, state.toString())
                        putBoolean(EXTRA_ENDED, dismissAtMs != null)
                        putBoolean(EXTRA_PROMOTE, dismissAtMs == null)
                    }
                )
        percent?.let { builder.setProgress(100, it, false) }
        // A finished countdown would run on into negative time.
        state.optLong("endsAtMs").takeIf { it > now }?.let {
            builder.setWhen(it)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        }
        // The system enforces this, so it works without our process.
        dismissAtMs?.let { builder.setTimeoutAfter(it - now) }

        var notification = builder.build()
        if (Build.VERSION.SDK_INT >= 36 && percent != null) {
            notification =
                Notification.Builder.recoverBuilder(context, notification)
                    .setStyle(Notification.ProgressStyle().setProgress(percent))
                    .build()
        }
        manager.notify(TAG_PREFIX + id, 0, notification)
    }
}
