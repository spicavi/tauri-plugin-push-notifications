use std::sync::Mutex;

use serde::de::DeserializeOwned;
use tauri::{
    plugin::{PluginApi, PluginHandle},
    AppHandle, Runtime,
};

use crate::armed::Armed;
use crate::models::*;

#[cfg(target_os = "ios")]
tauri::ios_plugin_binding!(init_plugin_push_notifications);

/// Initializes the Kotlin or Swift plugin classes registered by the host app.
pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    api: PluginApi<R, C>,
) -> crate::Result<PushNotifications<R>> {
    #[cfg(target_os = "android")]
    let handle =
        api.register_android_plugin("app.tauri.pushnotifications", "PushNotificationsPlugin")?;
    #[cfg(target_os = "ios")]
    let handle = api.register_ios_plugin(init_plugin_push_notifications)?;
    Ok(PushNotifications(handle, Mutex::default()))
}

/// Access to the push-notifications APIs on mobile.
pub struct PushNotifications<R: Runtime>(PluginHandle<R>, Mutex<Armed>);

impl<R: Runtime> PushNotifications<R> {
    // Method names are camelCase to match the @objc / @Command methods on
    // the Swift / Kotlin sides. The async variant is REQUIRED, not a style
    // choice: the blocking `run_mobile_plugin` parks the calling thread on a
    // channel recv, and from a sync command that thread is iOS's main thread
    // — which WebKit work on the serial `ipc` queue may itself be waiting on
    // (an ABBA deadlock ending in a 0x8BADF00D watchdog kill).

    pub async fn is_permission_granted(&self) -> crate::Result<PermissionStatus> {
        self.0
            .run_mobile_plugin_async("isPermissionGranted", ())
            .await
            .map_err(Into::into)
    }

    pub async fn request_permission(&self) -> crate::Result<PermissionStatus> {
        self.0
            .run_mobile_plugin_async("requestPermission", ())
            .await
            .map_err(Into::into)
    }

    pub async fn register_for_push(&self) -> crate::Result<PushRegistration> {
        self.0
            .run_mobile_plugin_async("registerForPush", ())
            .await
            .map_err(Into::into)
    }

    /// Arm event delivery once the JS listener exists, replaying anything
    /// queued before it (foreground receives, and most importantly the
    /// cold-start tap that launched the app — `trigger()` only reaches
    /// registered channels, so firing it earlier would drop the event).
    /// Only `event` is armed, so other events stay queued for their own
    /// listener; `None` arms everything (guest bindings before 0.3).
    pub async fn start_notification_events(&self, event: Option<String>) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("startNotificationEvents", StartEventsArgs { event })
            .await
            .map_err(Into::into)
    }

    pub async fn schedule_local(&self, notification: LocalNotification) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("scheduleLocal", notification)
            .await
            .map_err(Into::into)
    }

    pub async fn cancel_local(&self, ids: Vec<i32>) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("cancelLocal", CancelLocalArgs { ids })
            .await
            .map_err(Into::into)
    }

    pub async fn get_pending_local(&self) -> crate::Result<PendingLocal> {
        self.0
            .run_mobile_plugin_async("getPendingLocal", ())
            .await
            .map_err(Into::into)
    }

    pub async fn permission_status(&self) -> crate::Result<PermissionDetails> {
        self.0
            .run_mobile_plugin_async("permissionStatus", ())
            .await
            .map_err(Into::into)
    }

    pub async fn open_notification_settings(&self) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("openNotificationSettings", ())
            .await
            .map_err(Into::into)
    }

    pub async fn set_badge_count(&self, count: u32) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("setBadgeCount", BadgeCountArgs { count })
            .await
            .map_err(Into::into)
    }

    pub async fn start_live_activity(&self, activity: LiveActivity) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("startLiveActivity", activity)
            .await
            .map_err(Into::into)
    }

    pub async fn update_live_activity(&self, update: LiveActivityUpdate) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("updateLiveActivity", update)
            .await
            .map_err(Into::into)
    }

    pub async fn end_live_activity(&self, end: LiveActivityEnd) -> crate::Result<()> {
        self.0
            .run_mobile_plugin_async("endLiveActivity", end)
            .await
            .map_err(Into::into)
    }

    pub async fn get_live_activities(&self) -> crate::Result<ActiveLiveActivities> {
        self.0
            .run_mobile_plugin_async("getLiveActivities", ())
            .await
            .map_err(Into::into)
    }

    pub(crate) fn remember_armed(&self, webview: String, event: Option<String>) {
        self.1.lock().unwrap().add(webview, event);
    }

    /// The page in `webview` is gone. Tauri keeps its channels, which no
    /// longer deliver, so disarm what only that page listened to.
    pub(crate) fn forget_webview(&self, webview: String) {
        let events = self.1.lock().unwrap().forget(&webview);
        let handle = self.0.clone();
        // Called on the main thread, which must not wait for the native side.
        tauri::async_runtime::spawn(async move {
            for event in events {
                let _ = handle
                    .run_mobile_plugin_async::<()>(
                        "stopNotificationEvents",
                        StartEventsArgs { event },
                    )
                    .await;
            }
        });
    }
}
