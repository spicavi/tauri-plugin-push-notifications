// Turns notification taps into `notificationTapped` events.
//
// Taps are read from the activity itself rather than from the plugin's
// `load`/`onNewIntent`, for two reasons:
//
//   - When the system killed the app but kept its task, Android restores the
//     activity with its ORIGINAL intent and hands over the tap through
//     `onNewIntent` straight away, before Tauri has registered any plugin.
//   - `savedInstanceState` tells a fresh launch from a recreated activity,
//     whose intent still holds a tap that was already delivered.

package app.tauri.pushnotifications

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.tauri.plugin.JSObject
import org.json.JSONException
import org.json.JSONObject

/** Holds the event payload, as JSON, of a notification this plugin posted. */
private const val EXTRA_TAP = "app.tauri.pushnotifications.tap"

/** Marks an intent whose tap has been delivered. */
private const val EXTRA_READ = "app.tauri.pushnotifications.read"

/** Opens the app and delivers a tap. [key] must be unique per notification. */
internal fun tapIntent(
    context: Context,
    key: String,
    title: String,
    body: String?,
    data: JSONObject?,
): PendingIntent? {
    val launch =
        context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    // Extras do not tell PendingIntents apart, a category does. Without it
    // notifications would overwrite each other's payload.
    launch.addCategory("app.tauri.pushnotifications.$key")
    val payload =
        JSObject().put("title", title).put("body", body).put("data", data ?: JSONObject())
    launch.putExtra(EXTRA_TAP, payload.toString())
    return PendingIntent.getActivity(
        context,
        0,
        launch,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** The tap [intent] carries, or null for a plain launch or deep link. */
internal fun readTap(intent: Intent): JSObject? {
    val extras = intent.extras ?: return null
    extras.getString(EXTRA_TAP)?.let {
        // The launcher activity is exported: anyone can send this extra.
        return try { JSObject(it) } catch (_: JSONException) { null }
    }
    if (extras.getString("google.message_id") == null) return null
    // A tray notification posted by FCM. Its SDK strips the notification's
    // own fields from this intent, so there is no title or body to report.
    // The keys skipped here are the ones `RemoteMessage.getData` skips.
    val data = JSObject()
    for (key in extras.keySet()) {
        if (key.startsWith("google.") || key.startsWith("gcm.") ||
            key == "from" || key == "message_type" || key == "collapse_key"
        ) {
            continue
        }
        extras.getString(key)?.let { data.put(key, it) }
    }
    return JSObject().put("data", data)
}

/** Watches activities from process start. A provider because the system
 *  creates it before any activity, with no setup in the consumer app. */
class NotificationTapObserver : ContentProvider(), Application.ActivityLifecycleCallbacks {
    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application)?.registerActivityLifecycleCallbacks(this)
        return true
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        activity.intent?.let {
            // Reopening from Recents can replay the intent of an old launch.
            val replayed = it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
            if (savedInstanceState == null && !replayed) deliver(it)
        }
        Events.pageCreated(activity)
        (activity as? ComponentActivity)?.addOnNewIntentListener { deliver(it) }
    }

    private fun deliver(intent: Intent) {
        if (intent.hasExtra(EXTRA_READ)) return
        val tap = readTap(intent) ?: return
        // A splash activity may forward its extras to the next one. FCM's own
        // are left in place: its SDK reads them to count opens once.
        intent.putExtra(EXTRA_READ, true)
        Events.emit(EVENT_TAPPED, tap)
    }

    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {
        if (activity.isChangingConfigurations) Events.pageReplaced(activity)
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ) = 0
}
