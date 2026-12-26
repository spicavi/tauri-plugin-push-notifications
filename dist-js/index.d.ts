import { type PluginListener } from '@tauri-apps/api/core';
/**
 * A push notification as delivered to JS. `data` is the push's custom
 * key/value bag (deep-link routing fields and the like) — everything the
 * sender attached outside the platform envelope, with non-string scalars
 * stringified.
 */
export interface PushNotification {
    title?: string;
    body?: string;
    data?: Record<string, string>;
}
/** Whether notification permission is currently granted. Windows, Linux and
 *  unbundled macOS (`tauri dev`): `false`. */
export declare function isPermissionGranted(): Promise<boolean>;
/**
 * Ensure notification permission, prompting if the OS still allows a prompt.
 * A denial is an answer (`false`), not an error. Windows and Linux: `false`.
 * Unbundled macOS (`tauri dev`) rejects: there is no app to ask for.
 */
export declare function requestPermission(): Promise<boolean>;
/**
 * Register this device for push and return its token — the APNs hex device
 * token on iOS and macOS, the FCM registration token on Android. Hand it to your
 * server; it is the address notifications are sent to.
 *
 * Rejects when permission is not granted, when the app lacks the platform
 * prerequisites (iOS: the `aps-environment` entitlement; Android: Firebase
 * configuration), or on Windows, Linux and unbundled macOS.
 *
 * Tokens can rotate: call this on every launch/login and re-register the
 * result server-side rather than caching it.
 */
export declare function registerForPush(): Promise<string>;
/**
 * An OS-local notification to schedule — a reminder, no server involved.
 * Taps arrive through {@link onNotificationTapped} exactly like push taps,
 * carrying `data`.
 */
export interface LocalNotification {
    /** Stable 32-bit integer id — scheduling the same id again REPLACES the
     *  pending notification (the resync primitive). */
    id: number;
    title: string;
    body?: string;
    /** Epoch milliseconds to fire at. Past instants fire immediately. */
    atMs: number;
    /** Custom key/value bag delivered back on tap (deep-link routing data). */
    data?: Record<string, string>;
}
/**
 * Schedule an OS-local notification. iOS: `UNTimeIntervalNotificationTrigger`
 * (survives app termination, not device restart-before-fire edge cases).
 * Android: inexact `AlarmManager` while-idle alarm (minute-ish precision; does
 * NOT survive reboot) — resync by re-scheduling on every launch.
 * macOS: as iOS. Windows and Linux: rejects with `Unsupported`.
 */
export declare function scheduleLocalNotification(notification: LocalNotification): Promise<void>;
/** Cancel pending (and dismiss delivered) local notifications by id. */
export declare function cancelLocalNotifications(ids: number[]): Promise<void>;
/** Ids of scheduled-but-not-yet-fired local notifications. Advisory on
 *  Android (a ledger — reboot drops alarms without updating it). */
export declare function getPendingLocalNotifications(): Promise<number[]>;
/**
 * A push arrived while the app is in the FOREGROUND. The system shows
 * nothing for these (the app owns its in-app surface — show your own
 * toast/banner); background pushes go to the system tray instead and arrive
 * only as {@link onNotificationTapped} if the user taps them.
 */
export declare function onNotificationReceived(handler: (notification: PushNotification) => void): Promise<PluginListener>;
/**
 * The user tapped a notification — from the tray, or the tap that launched
 * the app cold (replayed on registration, never lost). Route `data`'s
 * deep-link fields here.
 */
export declare function onNotificationTapped(handler: (notification: PushNotification) => void): Promise<PluginListener>;
/**
 * The OS replaced this device's push token while the app was running. Send
 * the new one to your server. Still call {@link registerForPush} on launch.
 */
export declare function onPushTokenRefreshed(handler: (event: {
    token: string;
}) => void): Promise<PluginListener>;
/** `prompt`: never asked. `denied`: only OS settings can change it.
 *  `provisional` (Apple): delivered quietly without having prompted. */
export type NotificationPermission = 'prompt' | 'denied' | 'granted' | 'provisional';
/** Detailed notification permission. Windows, Linux and unbundled macOS:
 *  `denied`. */
export declare function getPermissionStatus(): Promise<NotificationPermission>;
/** Open this app's notification settings in the OS settings app. */
export declare function openNotificationSettings(): Promise<void>;
/** Set the app icon badge; `0` clears it. Rejects on Android, Windows and
 *  Linux, which have no portable badge API. */
export declare function setBadgeCount(count: number): Promise<void>;
/** The changing part of a live activity. */
export interface LiveActivityState {
    status?: string;
    /** 0 to 1. */
    progress?: number;
    /** Epoch milliseconds the activity counts down to. */
    endsAtMs?: number;
    data?: Record<string, string>;
}
export interface LiveActivity {
    /** Your own id. Starting an id that is already live rejects. */
    id: string;
    /** Fixed for the activity's lifetime. */
    title: string;
    state?: LiveActivityState;
    /** iOS: request a push token for this activity, delivered through
     *  {@link onLiveActivityPushToken}. Ignored on Android. */
    enablePush?: boolean;
}
/**
 * Start a live activity: ActivityKit on iOS 16.2+ (the app must include the
 * widget extension, see the README), an ongoing progress notification on
 * Android (a Live Update on Android 16+). Rejects on desktop.
 */
export declare function startLiveActivity(activity: LiveActivity): Promise<void>;
/** Replace the activity's whole state; omitted fields are cleared. Rejects if
 *  the id is not live. */
export declare function updateLiveActivity(id: string, state: LiveActivityState): Promise<void>;
/** End an activity. Without `dismissAtMs` it disappears immediately. An
 *  unknown id is a no-op. */
export declare function endLiveActivity(id: string, options?: {
    state?: LiveActivityState;
    dismissAtMs?: number;
}): Promise<void>;
/** Ids of live activities, including ones started before an app restart. */
export declare function getLiveActivities(): Promise<string[]>;
/** iOS: an activity's push token was issued or rotated. Send it to your
 *  server, which uses it to update that activity remotely. */
export declare function onLiveActivityPushToken(handler: (event: {
    id: string;
    token: string;
}) => void): Promise<PluginListener>;
