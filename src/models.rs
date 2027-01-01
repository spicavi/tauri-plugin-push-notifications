use serde::{Deserialize, Serialize};

/// Whether notification permission is currently granted.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PermissionStatus {
    pub granted: bool,
}

/// A successful push registration.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PushRegistration {
    /// The device push token: APNs hex token on iOS, FCM registration token
    /// on Android. Hand it to your server; it is the address notifications
    /// are sent to.
    pub token: String,
}

/// An OS-local notification to schedule (a reminder — no server involved).
/// Taps arrive through the same `notificationTapped` event as push taps,
/// carrying `data`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalNotification {
    /// Stable i32 identifier — scheduling the same id again REPLACES the
    /// pending notification (the resync primitive).
    pub id: i32,
    pub title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub body: Option<String>,
    /// Epoch milliseconds to fire at. Past instants fire immediately.
    pub at_ms: f64,
    /// Custom key/value bag delivered back on tap (deep-link routing data).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub data: Option<std::collections::HashMap<String, String>>,
}

/// Ids of local notifications to cancel.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CancelLocalArgs {
    pub ids: Vec<i32>,
}

/// The ids of still-pending (scheduled, not yet fired) local notifications.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PendingLocal {
    pub ids: Vec<i32>,
}

/// Detailed notification permission.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PermissionState {
    /// Never asked: `request_permission` will show the OS prompt.
    Prompt,
    /// Refused or switched off: only the OS settings can change it.
    Denied,
    Granted,
    /// Apple platforms: delivered quietly, without having prompted.
    Provisional,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PermissionDetails {
    pub status: PermissionState,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BadgeCountArgs {
    /// `0` clears the badge.
    pub count: u32,
}

/// The one event to arm; `None` arms all of them.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StartEventsArgs {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub event: Option<String>,
}

/// The changing part of a live activity. An update REPLACES the whole state;
/// omitted fields are cleared. Also the APNs `content-state` JSON shape.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LiveActivityState {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub status: Option<String>,
    /// 0.0 to 1.0.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub progress: Option<f64>,
    /// Epoch milliseconds the activity counts down to.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ends_at_ms: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub data: Option<std::collections::HashMap<String, String>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LiveActivity {
    /// App-chosen id. Starting an id that is already live rejects.
    pub id: String,
    /// Fixed for the activity's lifetime.
    pub title: String,
    #[serde(default)]
    pub state: LiveActivityState,
    /// iOS: request a per-activity push token, delivered as the
    /// `liveActivityPushToken` event. Ignored on Android.
    #[serde(default)]
    pub enable_push: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LiveActivityUpdate {
    pub id: String,
    pub state: LiveActivityState,
}

/// Ending an unknown id is a no-op.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LiveActivityEnd {
    pub id: String,
    /// Final state to leave on screen until dismissal.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub state: Option<LiveActivityState>,
    /// Epoch milliseconds to remove it at. Omitted: remove immediately.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub dismiss_at_ms: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ActiveLiveActivities {
    pub ids: Vec<String>,
}
