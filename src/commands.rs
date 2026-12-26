use tauri::{command, AppHandle, Runtime};

use crate::models::*;
use crate::PushNotificationsExt;
use crate::Result;

// Every command is async: Tauri runs async commands on the async runtime's
// worker pool, and the mobile calls below await `run_mobile_plugin_async` —
// nothing here can ever block the main thread (the sync-command +
// run_mobile_plugin combination deadlocks iOS against WebKit work on the
// shared serial `ipc` dispatch queue).

#[command]
pub(crate) async fn is_permission_granted<R: Runtime>(
    app: AppHandle<R>,
) -> Result<PermissionStatus> {
    app.push_notifications().is_permission_granted().await
}

#[command]
pub(crate) async fn request_permission<R: Runtime>(app: AppHandle<R>) -> Result<PermissionStatus> {
    app.push_notifications().request_permission().await
}

#[command]
pub(crate) async fn register_for_push<R: Runtime>(app: AppHandle<R>) -> Result<PushRegistration> {
    app.push_notifications().register_for_push().await
}

#[command]
pub(crate) async fn start_notification_events<R: Runtime>(
    app: AppHandle<R>,
    webview: tauri::Webview<R>,
    event: Option<String>,
) -> Result<()> {
    #[cfg(mobile)]
    app.push_notifications()
        .remember_armed(webview.label().to_owned(), event.clone());
    // Desktop ties each listener to its webview instead.
    #[cfg(desktop)]
    let _ = webview;
    app.push_notifications()
        .start_notification_events(event)
        .await
}

#[command]
pub(crate) async fn schedule_local<R: Runtime>(
    app: AppHandle<R>,
    notification: LocalNotification,
) -> Result<()> {
    app.push_notifications().schedule_local(notification).await
}

#[command]
pub(crate) async fn cancel_local<R: Runtime>(app: AppHandle<R>, ids: Vec<i32>) -> Result<()> {
    app.push_notifications().cancel_local(ids).await
}

#[command]
pub(crate) async fn get_pending_local<R: Runtime>(app: AppHandle<R>) -> Result<PendingLocal> {
    app.push_notifications().get_pending_local().await
}

#[command]
pub(crate) async fn permission_status<R: Runtime>(app: AppHandle<R>) -> Result<PermissionDetails> {
    app.push_notifications().permission_status().await
}

#[command]
pub(crate) async fn open_notification_settings<R: Runtime>(app: AppHandle<R>) -> Result<()> {
    app.push_notifications().open_notification_settings().await
}

#[command]
pub(crate) async fn set_badge_count<R: Runtime>(app: AppHandle<R>, count: u32) -> Result<()> {
    app.push_notifications().set_badge_count(count).await
}

#[command]
pub(crate) async fn start_live_activity<R: Runtime>(
    app: AppHandle<R>,
    activity: LiveActivity,
) -> Result<()> {
    app.push_notifications().start_live_activity(activity).await
}

#[command]
pub(crate) async fn update_live_activity<R: Runtime>(
    app: AppHandle<R>,
    update: LiveActivityUpdate,
) -> Result<()> {
    app.push_notifications().update_live_activity(update).await
}

#[command]
pub(crate) async fn end_live_activity<R: Runtime>(
    app: AppHandle<R>,
    end: LiveActivityEnd,
) -> Result<()> {
    app.push_notifications().end_live_activity(end).await
}

#[command]
pub(crate) async fn get_live_activities<R: Runtime>(
    app: AppHandle<R>,
) -> Result<ActiveLiveActivities> {
    app.push_notifications().get_live_activities().await
}

// Mobile routes listener registration to the native Plugin base class;
// desktop has no such layer, so the macOS backend keeps the channels itself.
#[cfg(desktop)]
#[command]
pub(crate) async fn register_listener<R: Runtime>(
    app: AppHandle<R>,
    webview: tauri::Webview<R>,
    event: String,
    handler: tauri::ipc::Channel<serde_json::Value>,
) -> Result<()> {
    app.push_notifications()
        .register_listener(webview.label().to_owned(), event, handler)
}

#[cfg(desktop)]
#[command]
pub(crate) async fn remove_listener<R: Runtime>(
    app: AppHandle<R>,
    event: String,
    channel_id: u32,
) -> Result<()> {
    app.push_notifications().remove_listener(event, channel_id)
}
