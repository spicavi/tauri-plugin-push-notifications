// FCM push registration, local reminders and live activities.
//
// Payloads match src/models.rs / guest-js, and the iOS implementation.
//
//   - `registerForPush` resolves the FCM registration token. The CONSUMER
//     app must be Firebase-configured (google-services.json + the
//     com.google.gms.google-services Gradle plugin) — without it the token
//     fetch rejects at runtime, never at build time.
//   - Events reach JS through `Events.kt`: foreground messages and tokens
//     from `PushNotificationsService.kt`, taps from `NotificationTaps.kt`.

package app.tauri.pushnotifications

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.WebView
import app.tauri.PermissionState
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.Permission
import app.tauri.annotation.PermissionCallback
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONArray
import org.json.JSONObject

private const val PERMISSION_ALIAS = "postNotification"

// Command payloads (mirror src/models.rs / guest-js).

@InvokeArg
class StartEventsArgs {
    var event: String? = null
}

@InvokeArg
class ScheduleLocalArgs {
    var id: Int = 0
    lateinit var title: String
    var body: String? = null
    var atMs: Double = 0.0
    var data: Map<String, String>? = null
}

@InvokeArg
class CancelLocalArgs {
    var ids: List<Int> = emptyList()
}

@InvokeArg
class LiveActivityStateArgs {
    var status: String? = null
    var progress: Double? = null
    var endsAtMs: Double? = null
    var data: Map<String, String>? = null

    fun toJson(): JSONObject =
        JSONObject()
            .put("status", status)
            .put("progress", progress)
            .put("endsAtMs", endsAtMs)
            .put("data", data?.let { JSONObject(it) })
}

/** `enablePush` is iOS-only and ignored. */
@InvokeArg
class LiveActivityArgs {
    lateinit var id: String
    lateinit var title: String
    var state = LiveActivityStateArgs()
}

@InvokeArg
class LiveActivityUpdateArgs {
    lateinit var id: String
    var state = LiveActivityStateArgs()
}

@InvokeArg
class LiveActivityEndArgs {
    lateinit var id: String
    var state: LiveActivityStateArgs? = null
    var dismissAtMs: Double? = null
}

@TauriPlugin(
    permissions = [
        Permission(strings = [Manifest.permission.POST_NOTIFICATIONS], alias = PERMISSION_ALIAS)
    ]
)
class PushNotificationsPlugin(private val activity: Activity) : Plugin(activity) {

    private val liveActivities = LiveActivities(activity.applicationContext)

    init {
        Events.host = activity
    }

    override fun load(webView: WebView) {
        super.load(webView)
        Events.trigger = ::trigger
        // A force-stop drops alarms too, and nothing runs until this launch.
        Reminders.rearm(activity)
    }

    // MARK: Commands

    @Command
    fun isPermissionGranted(invoke: Invoke) {
        invoke.resolve(JSObject().put("granted", notificationsAllowed()))
    }

    @Command
    fun requestPermission(invoke: Invoke) {
        // Below 13 there is no prompt, only the switch in the OS settings.
        if (notificationsAllowed() || Build.VERSION.SDK_INT < 33) {
            permissionCallback(invoke)
            return
        }
        requestPermissionForAlias(PERMISSION_ALIAS, invoke, "permissionCallback")
    }

    @PermissionCallback
    fun permissionCallback(invoke: Invoke) {
        invoke.resolve(JSObject().put("granted", notificationsAllowed()))
    }

    @Command
    fun permissionStatus(invoke: Invoke) {
        val status =
            when {
                notificationsAllowed() -> "granted"
                neverAsked() -> "prompt"
                else -> "denied"
            }
        invoke.resolve(JSObject().put("status", status))
    }

    @Command
    fun openNotificationSettings(invoke: Invoke) {
        val intent =
            if (Build.VERSION.SDK_INT >= 26)
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            else
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null),
                )
        activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        invoke.resolve()
    }

    @Command
    fun setBadgeCount(invoke: Invoke) {
        invoke.reject("unsupported: Android has no app icon badge API")
    }

    @Command
    fun registerForPush(invoke: Invoke) {
        val task = FirebaseMessaging.getInstance().token
        PushToken.registering(task)
        task
            .addOnSuccessListener { token -> invoke.resolve(JSObject().put("token", token)) }
            .addOnFailureListener { e ->
                invoke.reject("push registration failed: ${e.message ?: "unknown"}")
            }
    }

    @Command
    fun startNotificationEvents(invoke: Invoke) {
        val args = invoke.parseArgs(StartEventsArgs::class.java)
        Events.arm(args.event) { invoke.resolve() }
    }

    /** Called from Rust when the page goes away. */
    @Command
    fun stopNotificationEvents(invoke: Invoke) {
        val args = invoke.parseArgs(StartEventsArgs::class.java)
        Events.disarm(args.event) { invoke.resolve() }
    }

    // MARK: Local scheduled notifications (reminders)

    /** Scheduling a pending id replaces it — the resync primitive. */
    @Command
    fun scheduleLocal(invoke: Invoke) {
        val args = invoke.parseArgs(ScheduleLocalArgs::class.java)
        val reminder =
            JSONObject()
                .put("title", args.title)
                .put("body", args.body)
                .put("atMs", args.atMs.toLong())
                .put("data", args.data?.let { JSONObject(it) })
        Reminders.schedule(activity, args.id, reminder)
        invoke.resolve()
    }

    @Command
    fun cancelLocal(invoke: Invoke) {
        val args = invoke.parseArgs(CancelLocalArgs::class.java)
        for (id in args.ids) {
            Reminders.cancel(activity, id)
            notifications().cancel(id)
        }
        invoke.resolve()
    }

    @Command
    fun getPendingLocal(invoke: Invoke) {
        invoke.resolve(JSObject().put("ids", JSONArray(Reminders.pendingIds(activity))))
    }

    // MARK: Live activities

    @Command
    fun startLiveActivity(invoke: Invoke) {
        val args = invoke.parseArgs(LiveActivityArgs::class.java)
        liveActivities.start(args.id, args.title, args.state.toJson(), invoke::finish)
    }

    @Command
    fun updateLiveActivity(invoke: Invoke) {
        val args = invoke.parseArgs(LiveActivityUpdateArgs::class.java)
        liveActivities.update(args.id, args.state.toJson(), invoke::finish)
    }

    @Command
    fun endLiveActivity(invoke: Invoke) {
        val args = invoke.parseArgs(LiveActivityEndArgs::class.java)
        val dismissAtMs = args.dismissAtMs?.toLong() ?: 0
        liveActivities.end(args.id, args.state?.toJson(), dismissAtMs, invoke::finish)
    }

    @Command
    fun getLiveActivities(invoke: Invoke) {
        invoke.resolve(JSObject().put("ids", JSONArray(liveActivities.ids())))
    }

    // MARK: Internals

    private fun notifications() = activity.getSystemService(NotificationManager::class.java)

    /** The OS switch, on every version. On 13+ it is the runtime permission. */
    private fun notificationsAllowed() = notifications().areNotificationsEnabled()

    /** Tauri remembers a refused prompt. The rationale flag also covers a
     *  user who turned notifications off in the OS settings. */
    private fun neverAsked() =
        Build.VERSION.SDK_INT >= 33 &&
            getPermissionState(PERMISSION_ALIAS) == PermissionState.PROMPT &&
            !activity.shouldShowRequestPermissionRationale(
                Manifest.permission.POST_NOTIFICATIONS
            )
}

private fun Invoke.finish(error: String?) = if (error == null) resolve() else reject(error)
