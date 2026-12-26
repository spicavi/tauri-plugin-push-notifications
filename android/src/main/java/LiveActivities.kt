// Live activities: an ongoing notification, shown as a Live Update on
// Android 16+.
//
// The notification itself is the only lasting record of an activity. Asking
// the OS which ones are showing stays right across restarts, user dismissals
// and system removals, which a list of our own would not.
//
// Android applies changes asynchronously. It silently drops all of them while
// notifications are off, and updates while the app posts more than about 5
// per second. So each change carries a revision and is only done once the OS
// shows that revision; until then it is posted again now and then.

package app.tauri.pushnotifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
private const val EXTRA_REVISION = "app.tauri.pushnotifications.revision"

// Notification.EXTRA_REQUEST_PROMOTED_ONGOING, which needs compileSdk 36.1.
private const val EXTRA_PROMOTE = "android.requestPromotedOngoing"

private const val POLL_MS = 50L
private const val REPOST_MS = 1000L
private const val GIVE_UP_MS = 4000L

/** Ten years. The system adds a timeout to its clock without an overflow
 *  check, so `Long.MAX_VALUE` would remove the notification at once. */
private const val MAX_TIMEOUT_MS = 3650 * 24 * 3600 * 1000L

/** Main thread only. Each change ends in `done(error)`, null for success. */
internal class LiveActivities(private val context: Context) {
    private class Change(
        val title: String,
        val state: JSONObject,
        val revision: Long,
        /** When an ended activity goes away; null while it is live. */
        val dismissAtMs: Long? = null,
        /** The revision that started the activity, if this process did. */
        val origin: Long = 0,
        /** The activity has been on screen, so its absence is a dismissal. */
        var seen: Boolean = false,
    ) {
        val live get() = dismissAtMs == null
    }

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    /** The latest change to each activity, until the OS shows it. */
    private val pending = mutableMapOf<String, Change>()

    // Starts at the clock so that a new process never repeats one.
    private var revision = System.currentTimeMillis()

    fun ids(): Set<String> = shown().filterValues { it.live }.keys

    fun start(id: String, title: String, state: JSONObject, done: (String?) -> Unit) {
        if (live(id) != null) return done("live activity already started: $id")
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(
                LIVE_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            ).setName("Live activities").setSound(null, null).build()
        )
        val origin = ++revision
        apply(id, Change(title, state, origin, origin = origin), done)
    }

    fun update(id: String, state: JSONObject, done: (String?) -> Unit) {
        val current = live(id) ?: return done("no live activity with id: $id")
        val change =
            Change(current.title, state, ++revision, null, current.origin, current.seen)
        apply(id, change, done)
    }

    /** Remove at [dismissAtMs], showing [state] (default: the last one) until
     *  then. Android 7 has no notification timeout, so it removes at once. */
    fun end(id: String, state: JSONObject?, dismissAtMs: Long, done: (String?) -> Unit) {
        val current = live(id) ?: return done(null)
        val last = state ?: current.state
        val change =
            Change(current.title, last, ++revision, dismissAtMs, current.origin, current.seen)
        apply(id, change, done)
    }

    private fun live(id: String) = (pending[id] ?: shown()[id])?.takeIf { it.live }

    private fun shown(): Map<String, Change> =
        manager.activeNotifications
            .filter { it.tag?.startsWith(TAG_PREFIX) == true }
            .associate {
                val extras = it.notification.extras
                it.tag.removePrefix(TAG_PREFIX) to
                    Change(
                        extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString(),
                        JSONObject(extras.getString(EXTRA_STATE)!!),
                        extras.getLong(EXTRA_REVISION),
                        if (extras.getBoolean(EXTRA_ENDED)) 0 else null,
                        seen = true,
                    )
            }

    private fun apply(id: String, change: Change, done: (String?) -> Unit) {
        pending[id] = change
        post(id, change)
        settle(id, change, 0, done)
    }

    private fun settle(id: String, change: Change, waited: Long, done: (String?) -> Unit) {
        // A later call replaced this change, which is not a failure.
        if (pending[id] !== change) return done(null)
        val shown = shown()[id]
        if (shown != null && shown.live && shown.revision >= change.origin) change.seen = true
        val error =
            when {
                shown?.revision == change.revision -> null
                shown == null && !change.live -> null
                // Posting it again would undo what the user did.
                shown == null && change.seen -> "live activity was dismissed: $id"
                waited >= GIVE_UP_MS ->
                    "Android ignored the change to live activity $id: " +
                        "notifications are turned off, or the app posts too many"
                else -> {
                    if (waited > 0 && waited % REPOST_MS == 0L) post(id, change)
                    handler.postDelayed({ settle(id, change, waited + POLL_MS, done) }, POLL_MS)
                    return
                }
            }
        pending.remove(id)
        done(error)
    }

    private fun post(id: String, change: Change) {
        val now = System.currentTimeMillis()
        val timeout = change.dismissAtMs?.minus(now) ?: MAX_TIMEOUT_MS
        if (timeout <= 0 || (!change.live && Build.VERSION.SDK_INT < 26)) {
            manager.cancel(TAG_PREFIX + id, 0)
            return
        }
        val state = change.state
        val status = if (state.has("status")) state.getString("status") else null
        val percent =
            if (state.has("progress"))
                (state.getDouble("progress") * 100).roundToInt().coerceIn(0, 100)
            else null

        val builder =
            NotificationCompat.Builder(context, LIVE_CHANNEL_ID)
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle(change.title)
                .setContentText(status)
                .setContentIntent(
                    tapIntent(
                        context, "live:$id", change.title, status, state.optJSONObject("data")
                    )
                )
                .setOngoing(change.live)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                // The system enforces this, so it works without our process.
                // A live activity needs one as well: before Android 16 the
                // timeout of an ended activity outlives its notification and
                // would remove one started again under the same id.
                .setTimeoutAfter(timeout.coerceAtMost(MAX_TIMEOUT_MS))
                .addExtras(
                    Bundle().apply {
                        putString(EXTRA_STATE, state.toString())
                        putLong(EXTRA_REVISION, change.revision)
                        putBoolean(EXTRA_ENDED, !change.live)
                        putBoolean(EXTRA_PROMOTE, change.live)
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
