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

// An ended activity moves to its own notification id. Some Android versions
// keep a timeout after its notification is gone, matched by tag and id, so it
// would otherwise remove a new activity started under the same name.
private const val LIVE_ID = 0
private const val ENDED_ID = 1

private const val EXTRA_STATE = "app.tauri.pushnotifications.state"
private const val EXTRA_REVISION = "app.tauri.pushnotifications.revision"

// Notification.EXTRA_REQUEST_PROMOTED_ONGOING, which needs compileSdk 36.1.
private const val EXTRA_PROMOTE = "android.requestPromotedOngoing"

private const val POLL_MS = 50L
private const val REPOST_MS = 1000L
private const val GIVE_UP_MS = 4000L

/** A later dismissal is moved up to this, the most iOS allows as well. Each
 *  timeout holds a system alarm, and a huge one overflows and fires at once. */
private const val MAX_DISMISS_MS = 4 * 3600 * 1000L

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

        /** Time an ended activity stays; Android 7 has no timeouts. */
        fun remainingMs(): Long {
            if (Build.VERSION.SDK_INT < 26) return 0
            val dismissAt = (dismissAtMs ?: 0).coerceAtLeast(0) // cannot underflow
            return (dismissAt - System.currentTimeMillis()).coerceIn(0, MAX_DISMISS_MS)
        }
    }

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    /** The latest change to each activity, until the OS shows it. */
    private val pending = mutableMapOf<String, Change>()

    // Starts at the clock so that a new process never repeats one.
    private var revision = System.currentTimeMillis()

    fun ids(): Set<String> = shown(LIVE_ID).keys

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
     *  then. */
    fun end(id: String, state: JSONObject?, dismissAtMs: Long, done: (String?) -> Unit) {
        val current = live(id) ?: return done(null)
        val last = state ?: current.state
        val change =
            Change(current.title, last, ++revision, dismissAtMs, current.origin, current.seen)
        apply(id, change, done)
    }

    private fun live(id: String) = (pending[id] ?: shown(LIVE_ID)[id])?.takeIf { it.live }

    /** What the OS shows under [LIVE_ID] or [ENDED_ID], by activity. */
    private fun shown(slot: Int): Map<String, Change> =
        manager.activeNotifications
            .filter { it.id == slot && it.tag?.startsWith(TAG_PREFIX) == true }
            .associate {
                val extras = it.notification.extras
                it.tag.removePrefix(TAG_PREFIX) to
                    Change(
                        extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString(),
                        JSONObject(extras.getString(EXTRA_STATE)!!),
                        extras.getLong(EXTRA_REVISION),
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
        val live = shown(LIVE_ID)[id]
        if (live != null && live.revision >= change.origin) change.seen = true
        val result =
            if (change.live) settleLive(id, change, live) else settleEnded(id, change, live)
        val error =
            when {
                result != null -> result.exceptionOrNull()?.message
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

    /** Null while waiting. */
    private fun settleLive(id: String, change: Change, live: Change?): Result<Unit>? =
        when {
            live?.revision == change.revision -> {
                cancel(id, ENDED_ID)
                Result.success(Unit)
            }
            // Posting it again would undo what the user did.
            live == null && change.seen ->
                Result.failure(Exception("live activity was dismissed: $id"))
            else -> null
        }

    /** Null while waiting. The live notification stays until the ended one is
     *  shown, so nothing is lost if Android drops that one. */
    private fun settleEnded(id: String, change: Change, live: Change?): Result<Unit>? {
        val replaced =
            change.remainingMs() == 0L || shown(ENDED_ID)[id]?.revision == change.revision
        if (live != null) {
            if (replaced) cancel(id, LIVE_ID)
            return null
        }
        if (replaced) return Result.success(Unit)
        // Not on screen yet: both notifications are still on their way.
        if (!change.seen) return null
        cancel(id, ENDED_ID) // dismissed by the user meanwhile
        return Result.success(Unit)
    }

    private fun cancel(id: String, slot: Int) = manager.cancel(TAG_PREFIX + id, slot)

    private fun post(id: String, change: Change) {
        val timeout = change.remainingMs()
        if (!change.live && timeout == 0L) {
            cancel(id, LIVE_ID)
            cancel(id, ENDED_ID)
            return
        }
        val now = System.currentTimeMillis()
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
                .addExtras(
                    Bundle().apply {
                        putString(EXTRA_STATE, state.toString())
                        putLong(EXTRA_REVISION, change.revision)
                        putBoolean(EXTRA_PROMOTE, change.live)
                    }
                )
        percent?.let { builder.setProgress(100, it, false) }
        // The system enforces this, so it works without our process.
        if (!change.live) builder.setTimeoutAfter(timeout)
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
        val slot = if (change.live) LIVE_ID else ENDED_ID
        manager.notify(TAG_PREFIX + id, slot, notification)
    }
}
