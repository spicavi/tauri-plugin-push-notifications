use serde::de::DeserializeOwned;
use tauri::{plugin::PluginApi, AppHandle, Runtime};

use crate::models::*;
use crate::Error;

const UNSUPPORTED: &str = "push notifications are not available on Windows or Linux";

pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> crate::Result<PushNotifications<R>> {
    Ok(PushNotifications(std::marker::PhantomData))
}

/// Desktop stub — permission reads answer honestly (`false`), registration
/// rejects with `Unsupported`, and arming events is a harmless no-op so the
/// guest bindings can call it unconditionally.
// fn() -> R keeps PushNotifications Send+Sync regardless of R's auto-traits.
pub struct PushNotifications<R: Runtime>(std::marker::PhantomData<fn() -> R>);

impl<R: Runtime> PushNotifications<R> {
    pub async fn is_permission_granted(&self) -> crate::Result<PermissionStatus> {
        Ok(PermissionStatus { granted: false })
    }

    pub async fn request_permission(&self) -> crate::Result<PermissionStatus> {
        Ok(PermissionStatus { granted: false })
    }

    pub async fn register_for_push(&self) -> crate::Result<PushRegistration> {
        Err(Error::Unsupported(UNSUPPORTED))
    }

    pub async fn start_notification_events(&self, _event: Option<String>) -> crate::Result<()> {
        Ok(())
    }

    pub async fn schedule_local(&self, _notification: LocalNotification) -> crate::Result<()> {
        Err(Error::Unsupported(UNSUPPORTED))
    }

    pub async fn cancel_local(&self, _ids: Vec<i32>) -> crate::Result<()> {
        // Cancelling what could never be scheduled is a harmless no-op.
        Ok(())
    }

    pub async fn get_pending_local(&self) -> crate::Result<PendingLocal> {
        Ok(PendingLocal { ids: Vec::new() })
    }

    pub async fn permission_status(&self) -> crate::Result<PermissionDetails> {
        Ok(PermissionDetails {
            status: PermissionState::Denied,
        })
    }

    pub async fn open_notification_settings(&self) -> crate::Result<()> {
        Err(Error::Unsupported(UNSUPPORTED))
    }

    pub async fn set_badge_count(&self, _count: u32) -> crate::Result<()> {
        Err(Error::Unsupported(UNSUPPORTED))
    }

    pub async fn start_live_activity(&self, _activity: LiveActivity) -> crate::Result<()> {
        Err(Error::Unsupported(UNSUPPORTED))
    }

    pub async fn update_live_activity(&self, _update: LiveActivityUpdate) -> crate::Result<()> {
        Err(Error::Unsupported(UNSUPPORTED))
    }

    pub async fn end_live_activity(&self, _end: LiveActivityEnd) -> crate::Result<()> {
        Ok(())
    }

    pub async fn get_live_activities(&self) -> crate::Result<ActiveLiveActivities> {
        Ok(ActiveLiveActivities { ids: Vec::new() })
    }

    // Nothing is ever emitted here, so listeners can be accepted and dropped.
    pub fn register_listener(
        &self,
        _webview: String,
        _event: String,
        _handler: tauri::ipc::Channel<serde_json::Value>,
    ) -> crate::Result<()> {
        Ok(())
    }

    pub fn remove_listener(&self, _event: String, _channel_id: u32) -> crate::Result<()> {
        Ok(())
    }
}
