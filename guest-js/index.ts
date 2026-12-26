import {
	addPluginListener,
	invoke,
	type PluginListener,
} from '@tauri-apps/api/core';

// ---------------------------------------------------------------------------
// Types (mirror src/models.rs)
// ---------------------------------------------------------------------------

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

interface PermissionPayload {
	granted: boolean;
}

interface RegistrationPayload {
	token: string;
}

// ---------------------------------------------------------------------------
// Commands
// ---------------------------------------------------------------------------

/** Whether notification permission is currently granted. Windows, Linux and
 *  unbundled macOS (`tauri dev`): `false`. */
export async function isPermissionGranted(): Promise<boolean> {
	const status = await invoke<PermissionPayload>(
		'plugin:push-notifications|is_permission_granted',
	);
	return status.granted;
}

/**
 * Ensure notification permission, prompting if the OS still allows a prompt.
 * A denial is an answer (`false`), not an error. Windows, Linux and unbundled
 * macOS (`tauri dev`): `false`.
 */
export async function requestPermission(): Promise<boolean> {
	const status = await invoke<PermissionPayload>(
		'plugin:push-notifications|request_permission',
	);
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
export async function registerForPush(): Promise<string> {
	const registration = await invoke<RegistrationPayload>(
		'plugin:push-notifications|register_for_push',
	);
	return registration.token;
}

// ---------------------------------------------------------------------------
// Local scheduled notifications (reminders)
// ---------------------------------------------------------------------------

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
 * Schedule an OS-local notification. Survives restarts of the app and the
 * device. Android fires inexactly (minute-ish), and shows reminders missed
 * while the device was off once it is back. Windows and Linux: rejects.
 */
export async function scheduleLocalNotification(
	notification: LocalNotification,
): Promise<void> {
	await invoke('plugin:push-notifications|schedule_local', { notification });
}

/** Cancel pending (and dismiss delivered) local notifications by id. */
export async function cancelLocalNotifications(ids: number[]): Promise<void> {
	await invoke('plugin:push-notifications|cancel_local', { ids });
}

/** Ids of scheduled-but-not-yet-fired local notifications. */
export async function getPendingLocalNotifications(): Promise<number[]> {
	const pending = await invoke<{ ids: number[] }>(
		'plugin:push-notifications|get_pending_local',
	);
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
async function armDelivery(event: string): Promise<void> {
	await invoke('plugin:push-notifications|start_notification_events', {
		event,
	}).catch(() => {
		/* arming is best-effort */
	});
}

/** This page's listeners, and how to register each of them again. */
const restores = new Map<PluginListener, () => Promise<void>>();

/**
 * Going back can restore a page from the browser's cache without running its
 * scripts again, after native forgot its listeners. Their channels may have
 * missed messages, which stalls a Tauri channel, so register new ones.
 */
function restoreListeners(event: PageTransitionEvent): void {
	if (!event.persisted) return;
	for (const restore of restores.values()) void restore();
}

async function listen<T>(
	event: string,
	handler: (payload: T) => void,
): Promise<PluginListener> {
	const register = () =>
		addPluginListener('push-notifications', event, handler);
	const listener = await register();
	const unregister = listener.unregister.bind(listener);
	restores.set(listener, async () => {
		await unregister().catch(() => {});
		const renewed = await register();
		// Unregistered in the meantime.
		if (!restores.has(listener)) return renewed.unregister();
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
export async function onNotificationReceived(
	handler: (notification: PushNotification) => void,
): Promise<PluginListener> {
	return listen('notificationReceived', handler);
}

/**
 * The user tapped a notification — from the tray, or the tap that launched
 * the app cold (replayed on registration, never lost). Route `data`'s
 * deep-link fields here.
 */
export async function onNotificationTapped(
	handler: (notification: PushNotification) => void,
): Promise<PluginListener> {
	return listen('notificationTapped', handler);
}

/**
 * The OS replaced this device's push token while the app was running. Send
 * the new one to your server. Still call {@link registerForPush} on launch.
 */
export async function onPushTokenRefreshed(
	handler: (event: { token: string }) => void,
): Promise<PluginListener> {
	return listen('pushTokenRefreshed', handler);
}

// ---------------------------------------------------------------------------
// Permission details, settings, badge
// ---------------------------------------------------------------------------

/** `prompt`: never asked. `denied`: only OS settings can change it.
 *  `provisional` (Apple): delivered quietly without having prompted. */
export type NotificationPermission =
	| 'prompt'
	| 'denied'
	| 'granted'
	| 'provisional';

/** Detailed notification permission. Windows, Linux and unbundled macOS:
 *  `denied`. */
export async function getPermissionStatus(): Promise<NotificationPermission> {
	const details = await invoke<{ status: NotificationPermission }>(
		'plugin:push-notifications|permission_status',
	);
	return details.status;
}

/** Open this app's notification settings in the OS settings app. */
export async function openNotificationSettings(): Promise<void> {
	await invoke('plugin:push-notifications|open_notification_settings');
}

/** Set the app icon badge; `0` clears it. Rejects on Android, Windows and
 *  Linux, which have no portable badge API. */
export async function setBadgeCount(count: number): Promise<void> {
	await invoke('plugin:push-notifications|set_badge_count', { count });
}

// ---------------------------------------------------------------------------
// Live activities
// ---------------------------------------------------------------------------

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
export async function startLiveActivity(activity: LiveActivity): Promise<void> {
	await invoke('plugin:push-notifications|start_live_activity', { activity });
}

/** Replace the activity's whole state; omitted fields are cleared. Rejects if
 *  the id is not live. */
export async function updateLiveActivity(
	id: string,
	state: LiveActivityState,
): Promise<void> {
	await invoke('plugin:push-notifications|update_live_activity', {
		update: { id, state },
	});
}

/** End an activity. Without `dismissAtMs` it disappears immediately;
 *  the OS keeps it for at most 4 hours. An
 *  unknown id is a no-op. */
export async function endLiveActivity(
	id: string,
	options: { state?: LiveActivityState; dismissAtMs?: number } = {},
): Promise<void> {
	await invoke('plugin:push-notifications|end_live_activity', {
		end: { id, ...options },
	});
}

/** Ids of live activities, including ones started before an app restart. */
export async function getLiveActivities(): Promise<string[]> {
	const active = await invoke<{ ids: string[] }>(
		'plugin:push-notifications|get_live_activities',
	);
	return active.ids;
}

/** iOS: an activity's push token was issued or rotated. Send it to your
 *  server, which uses it to update that activity remotely. */
export async function onLiveActivityPushToken(
	handler: (event: { id: string; token: string }) => void,
): Promise<PluginListener> {
	return listen('liveActivityPushToken', handler);
}
