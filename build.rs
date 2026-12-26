const COMMANDS: &[&str] = &[
    "is_permission_granted",
    "request_permission",
    "register_for_push",
    // Foreground receives and taps are pushed as `notificationReceived` /
    // `notificationTapped` plugin events, so the listener commands are needed;
    // `start_notification_events` arms delivery once a JS listener exists
    // (and replays anything that arrived earlier — e.g. the cold-start tap).
    "start_notification_events",
    "register_listener",
    "remove_listener",
    // OS-local scheduled notifications (reminders): same tap pipeline as push.
    "schedule_local",
    "cancel_local",
    "get_pending_local",
    "permission_status",
    "open_notification_settings",
    "set_badge_count",
    // Live Activities (iOS) / Live Updates (Android).
    "start_live_activity",
    "update_live_activity",
    "end_live_activity",
    "get_live_activities",
];

fn main() {
    tauri_plugin::Builder::new(COMMANDS)
        .android_path("android")
        .ios_path("ios")
        .build();
}
