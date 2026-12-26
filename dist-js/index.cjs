'use strict';

var core = require('@tauri-apps/api/core');

// ---------------------------------------------------------------------------
// Commands
// ---------------------------------------------------------------------------
/** Whether notification permission is currently granted. Windows, Linux and
 *  unbundled macOS (`tauri dev`): `false`. */
async function isPermissionGranted() {
    const status = await core.invoke('plugin:push-notifications|is_permission_granted');
    return status.granted;
}
/**
 * Ensure notification permission, prompting if the OS still allows a prompt.
 * A denial is an answer (`false`), not an error. Windows, Linux and unbundled
 * macOS (`tauri dev`): `false`.
 */
async function requestPermission() {
    const status = await core.invoke('plugin:push-notifications|request_permission');
    return status.granted;
}
/**
 * Register this device for push and return its token — the APNs hex device
 * token on iOS and macOS, the FCM registration token on Android. Hand it to your
 * server; it is the address notifications are sent to.
 *
 * Rejects when permission is not granted (Android still returns the token,
 * but nothing shows until it is), when the app lacks the platform
 * prerequisites (iOS: the `aps-environment` entitlement; Android: Firebase
 * configuration), or on Windows, Linux and unbundled macOS.
 *
 * Tokens can rotate: call this on every launch/login and re-register the
 * result server-side rather than caching it.
 */
async function registerForPush() {
    const registration = await core.invoke('plugin:push-notifications|register_for_push');
    return registration.token;
}
/**
 * Schedule an OS-local notification. Survives restarts of the app and the
 * device. Android fires inexactly (minute-ish), and shows reminders missed
 * while the device was off once it is back. Windows and Linux: rejects.
 */
async function scheduleLocalNotification(notification) {
    await core.invoke('plugin:push-notifications|schedule_local', { notification });
}
/** Cancel pending (and dismiss delivered) local notifications by id. */
async function cancelLocalNotifications(ids) {
    await core.invoke('plugin:push-notifications|cancel_local', { ids });
}
/** Ids of scheduled-but-not-yet-fired local notifications. */
async function getPendingLocalNotifications() {
    const pending = await core.invoke('plugin:push-notifications|get_pending_local');
    return pending.ids;
}
// ---------------------------------------------------------------------------
// Events
// ---------------------------------------------------------------------------
/**
 * Arm native delivery of one event; the others stay queued for their own
 * listener. `trigger()` only reaches registered channels,
 * so anything that fired before the first listener existed (most importantly
 * the cold-start tap that launched the app) is queued natively and replayed
 * the moment this runs. Idempotent; failures are swallowed (Windows and
 * Linux have nothing to arm).
 */
async function armDelivery(event) {
    await core.invoke('plugin:push-notifications|start_notification_events', {
        event,
    }).catch(() => {
        /* arming is best-effort */
    });
}
/** This page's listeners, and how to register each of them again. */
const restores = new Map();
/**
 * Going back can restore a page from the browser's cache without running its
 * scripts again, after native forgot its listeners. Their channels may have
 * missed messages, which stalls a Tauri channel, so register new ones.
 */
function restoreListeners(event) {
    if (!event.persisted)
        return;
    for (const restore of restores.values())
        void restore();
}
async function listen(event, handler) {
    const register = () => core.addPluginListener('push-notifications', event, handler);
    const listener = await register();
    const unregister = listener.unregister.bind(listener);
    restores.set(listener, async () => {
        await unregister().catch(() => { });
        const renewed = await register();
        // Unregistered in the meantime.
        if (!restores.has(listener))
            return renewed.unregister();
        listener.channelId = renewed.channelId;
        await armDelivery(event);
    });
    listener.unregister = () => {
        restores.delete(listener);
        return unregister();
    };
    // Adding the same function again is a no-op.
    window.addEventListener('pageshow', restoreListeners);
    await armDelivery(event);
    return listener;
}
/**
 * A push arrived while the app is in the FOREGROUND. The system shows
 * nothing for these (the app owns its in-app surface — show your own
 * toast/banner); background pushes go to the system tray instead and arrive
 * only as {@link onNotificationTapped} if the user taps them.
 */
async function onNotificationReceived(handler) {
    return listen('notificationReceived', handler);
}
/**
 * The user tapped a notification — from the tray, or the tap that launched
 * the app cold (replayed on registration, never lost). Route `data`'s
 * deep-link fields here.
 */
async function onNotificationTapped(handler) {
    return listen('notificationTapped', handler);
}
/**
 * The OS replaced this device's push token while the app was running. Send
 * the new one to your server. Still call {@link registerForPush} on launch.
 */
async function onPushTokenRefreshed(handler) {
    return listen('pushTokenRefreshed', handler);
}
/** Detailed notification permission. Windows, Linux and unbundled macOS:
 *  `denied`. */
async function getPermissionStatus() {
    const details = await core.invoke('plugin:push-notifications|permission_status');
    return details.status;
}
/** Open this app's notification settings in the OS settings app. */
async function openNotificationSettings() {
    await core.invoke('plugin:push-notifications|open_notification_settings');
}
/** Set the app icon badge; `0` clears it. Rejects on Android, Windows and
 *  Linux, which have no portable badge API. */
async function setBadgeCount(count) {
    await core.invoke('plugin:push-notifications|set_badge_count', { count });
}
/**
 * Start a live activity: ActivityKit on iOS 16.2+ (the app must include the
 * widget extension, see the README), an ongoing progress notification on
 * Android (a Live Update on Android 16+). Rejects on desktop.
 */
async function startLiveActivity(activity) {
    await core.invoke('plugin:push-notifications|start_live_activity', { activity });
}
/** Replace the activity's whole state; omitted fields are cleared. Rejects if
 *  the id is not live. */
async function updateLiveActivity(id, state) {
    await core.invoke('plugin:push-notifications|update_live_activity', {
        update: { id, state },
    });
}
/** End an activity. Without `dismissAtMs` it disappears immediately;
 *  the OS keeps it for at most 4 hours. An
 *  unknown id is a no-op. */
async function endLiveActivity(id, options = {}) {
    await core.invoke('plugin:push-notifications|end_live_activity', {
        end: { id, ...options },
    });
}
/** Ids of live activities, including ones started before an app restart. */
async function getLiveActivities() {
    const active = await core.invoke('plugin:push-notifications|get_live_activities');
    return active.ids;
}
/** iOS: an activity's push token was issued or rotated. Send it to your
 *  server, which uses it to update that activity remotely. */
async function onLiveActivityPushToken(handler) {
    return listen('liveActivityPushToken', handler);
}

exports.cancelLocalNotifications = cancelLocalNotifications;
exports.endLiveActivity = endLiveActivity;
exports.getLiveActivities = getLiveActivities;
exports.getPendingLocalNotifications = getPendingLocalNotifications;
exports.getPermissionStatus = getPermissionStatus;
exports.isPermissionGranted = isPermissionGranted;
exports.onLiveActivityPushToken = onLiveActivityPushToken;
exports.onNotificationReceived = onNotificationReceived;
exports.onNotificationTapped = onNotificationTapped;
exports.onPushTokenRefreshed = onPushTokenRefreshed;
exports.openNotificationSettings = openNotificationSettings;
exports.registerForPush = registerForPush;
exports.requestPermission = requestPermission;
exports.scheduleLocalNotification = scheduleLocalNotification;
exports.setBadgeCount = setBadgeCount;
exports.startLiveActivity = startLiveActivity;
exports.updateLiveActivity = updateLiveActivity;
