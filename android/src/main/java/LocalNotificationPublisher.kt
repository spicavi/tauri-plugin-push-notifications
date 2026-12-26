// Local scheduled notifications (reminders).
//
// Android drops alarms on reboot and force-stop and has no API to list them,
// so every reminder is stored in full until it fires or is cancelled. The
// store backs `getPendingLocal` and re-arms the alarms after a reboot, an app
// update, or on the next launch.
//
// A reminder whose time passed while the device was off fires as soon as it is
// re-armed: late beats never, and it matches `scheduleLocal`, where a past
// instant fires immediately.

package app.tauri.pushnotifications

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.tauri.Logger
import org.json.JSONException
import org.json.JSONObject

/** Channel local reminders post to (created lazily, user-visible name). */
internal const val LOCAL_CHANNEL_ID = "reminders"

internal const val EXTRA_ID = "app.tauri.pushnotifications.id"
private const val EXTRA_AT = "app.tauri.pushnotifications.at"

// Written by 0.2, which kept the content in the alarm intent and only the ids
// in the store. Its alarms can outlive the update to this version.
internal const val EXTRA_TITLE = "app.tauri.pushnotifications.title"
internal const val EXTRA_BODY = "app.tauri.pushnotifications.body"
internal const val EXTRA_DATA = "app.tauri.pushnotifications.data"
internal const val LEDGER_KEY = "pending_ids"

internal const val LEDGER_PREFS = "tauri_push_notifications_local"

/** Install time of the app that wrote the store. */
internal const val INSTALL_KEY = "installed_at"

/** Pending reminders, keyed by id: `{ title, body?, atMs, data? }` as JSON. */
internal object Reminders {
    /** Throws, changing nothing, at Android's limit of 500 alarms per app. */
    fun schedule(context: Context, id: Int, reminder: JSONObject) {
        try {
            arm(context, id, reminder)
        } catch (e: IllegalStateException) {
            // The previous alarm is still set but now carries the new time.
            stored(context, id)?.let {
                alarmIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT, it.getLong("atMs"))
            }
            throw e
        }
        prefs(context).edit().putString(id.toString(), reminder.toString()).apply()
    }

    fun cancel(context: Context, id: Int) {
        alarmIntent(context, id, PendingIntent.FLAG_NO_CREATE)?.let {
            alarms(context).cancel(it)
            it.cancel()
        }
        forget(context, id)
    }

    fun pendingIds(context: Context): Set<Int> {
        // A 0.2 id is only still pending if its alarm is: a reboot cleared
        // the alarm but not the id.
        val legacy = legacyIds(context).mapNotNull { it.toIntOrNull() }
            .filter { alarmIntent(context, it, PendingIntent.FLAG_NO_CREATE) != null }
        return prefs(context).all.keys.mapNotNull { it.toIntOrNull() }.toSet() + legacy
    }

    /** Set every stored alarm again. Harmless for those still set. */
    fun rearm(context: Context) {
        dropRestoredBackup(context)
        for (id in prefs(context).all.keys.mapNotNull { it.toIntOrNull() }) {
            val reminder = stored(context, id)
            if (reminder == null) {
                forget(context, id)
                continue
            }
            try {
                arm(context, id, reminder)
            } catch (e: IllegalStateException) {
                // At the alarm limit. This runs at launch, so never throw.
                Logger.error("push-notifications: could not set reminder $id", e)
            }
        }
    }

    /** Remove and return the reminder [alarm] fired for; null if it was
     *  cancelled, or replaced while the alarm was on its way. */
    fun take(context: Context, alarm: Intent): JSONObject? {
        val id = alarm.getIntExtra(EXTRA_ID, 0)
        val stored = stored(context, id)
        val atMs = stored?.getLong("atMs") ?: 0
        // Alarms set by earlier versions do not say when they were due.
        if (stored != null && alarm.getLongExtra(EXTRA_AT, atMs) != atMs) return null
        forget(context, id)
        if (stored != null) return stored
        val title = alarm.getStringExtra(EXTRA_TITLE) ?: return null
        @Suppress("DEPRECATION")
        val data = alarm.getSerializableExtra(EXTRA_DATA) as? Map<*, *>
        return JSONObject()
            .put("title", title)
            .put("body", alarm.getStringExtra(EXTRA_BODY))
            .put("data", data?.let { JSONObject(it) })
    }

    /** Null if there is none, or it is unreadable. */
    private fun stored(context: Context, id: Int): JSONObject? =
        try {
            prefs(context).getString(id.toString(), null)?.let { JSONObject(it) }
                ?.takeIf { it.has("title") && it.has("atMs") }
        } catch (_: JSONException) {
            null
        }

    // Inexact-while-idle: minute-ish precision without the
    // SCHEDULE_EXACT_ALARM policy surface.
    private fun arm(context: Context, id: Int, reminder: JSONObject) {
        val atMs = reminder.getLong("atMs")
        alarms(context).setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            atMs,
            alarmIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT, atMs)!!,
        )
    }

    /** Android backs the store up. On a new phone or a reinstall it would
     *  bring back reminders that fired long ago. */
    private fun dropRestoredBackup(context: Context) {
        val prefs = prefs(context)
        val installed =
            context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        val stored = prefs.getLong(INSTALL_KEY, installed)
        val edit = prefs.edit()
        if (stored != installed) edit.clear()
        edit.putLong(INSTALL_KEY, installed).apply()
    }

    private fun forget(context: Context, id: Int) {
        val key = id.toString()
        prefs(context).edit()
            .remove(key)
            .putStringSet(LEDGER_KEY, legacyIds(context) - key)
            .apply()
    }

    /** The id is the request code, so one id has one alarm. */
    private fun alarmIntent(
        context: Context,
        id: Int,
        flag: Int,
        atMs: Long = 0,
    ): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            id,
            Intent(context, LocalNotificationPublisher::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_AT, atMs),
            flag or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun legacyIds(context: Context) =
        prefs(context).getStringSet(LEDGER_KEY, emptySet())!!

    private fun prefs(context: Context) =
        context.getSharedPreferences(LEDGER_PREFS, Context.MODE_PRIVATE)

    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)
}

/** Posts a reminder when its alarm fires. */
class LocalNotificationPublisher : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        val reminder = Reminders.take(context, intent) ?: return
        val title = reminder.getString("title")
        val body = if (reminder.has("body")) reminder.getString("body") else null

        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(
                LOCAL_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_HIGH,
            ).setName("Reminders").build()
        )
        val notification =
            NotificationCompat.Builder(context, LOCAL_CHANNEL_ID)
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(
                    tapIntent(context, "local:$id", title, body, reminder.optJSONObject("data"))
                )
                .setAutoCancel(true)
                // Below Android 8 these stand in for the channel's importance.
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .build()
        context.getSystemService(NotificationManager::class.java).notify(id, notification)
    }
}

/** Runs after a reboot or an app update. */
class LocalNotificationRestorer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Reminders.rearm(context)
}
