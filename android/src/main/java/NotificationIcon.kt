package app.tauri.pushnotifications

import android.content.Context
import android.content.pm.PackageManager

/** The app's own status bar icon, under the name FCM already reads it by. */
private const val META_ICON = "com.google.firebase.messaging.default_notification_icon"

/**
 * Never the launcher icon: Android draws only the outline of a small icon, and
 * a launcher icon's is a filled square.
 */
internal fun notificationIcon(context: Context): Int {
    val info =
        context.packageManager.getApplicationInfo(
            context.packageName, PackageManager.GET_META_DATA
        )
    return info.metaData?.getInt(META_ICON)?.takeIf { it != 0 }
        ?: R.drawable.push_notifications_bell
}
