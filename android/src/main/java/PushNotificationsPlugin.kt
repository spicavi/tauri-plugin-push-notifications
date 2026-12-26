// FCM push registration and local reminders.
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
import android.os.Build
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

@TauriPlugin(
    permissions = [
        Permission(strings = [Manifest.permission.POST_NOTIFICATIONS], alias = PERMISSION_ALIAS)
    ]
)
class PushNotificationsPlugin(private val activity: Activity) : Plugin(activity) {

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
        if (notificationsAllowed()) {
            invoke.resolve(JSObject().put("granted", true))
            return
        }
        requestPermissionForAlias(PERMISSION_ALIAS, invoke, "permissionCallback")
    }

    @PermissionCallback
    fun permissionCallback(invoke: Invoke) {
        invoke.resolve(JSObject().put("granted", notificationsAllowed()))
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

    // MARK: Internals

    private fun notifications() = activity.getSystemService(NotificationManager::class.java)

    private fun notificationsAllowed(): Boolean {
        // Below 13 notifications need no runtime permission.
        if (Build.VERSION.SDK_INT < 33) return true
        return getPermissionState(PERMISSION_ALIAS) == PermissionState.GRANTED
    }
}
