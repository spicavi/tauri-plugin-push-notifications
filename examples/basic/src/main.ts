import {
	cancelLocalNotifications,
	endLiveActivity,
	getLiveActivities,
	getPendingLocalNotifications,
	getPermissionStatus,
	isPermissionGranted,
	type LiveActivityState,
	onLiveActivityPushToken,
	onNotificationReceived,
	onNotificationTapped,
	onPushTokenRefreshed,
	openNotificationSettings,
	registerForPush,
	requestPermission,
	scheduleLocalNotification,
	setBadgeCount,
	startLiveActivity,
	updateLiveActivity,
} from '@spicavi/tauri-plugin-push-notifications';

function element<T extends HTMLElement>(id: string): T {
	const found = document.getElementById(id);
	if (!found) throw new Error(`missing #${id}`);
	return found as T;
}

function log(name: string, value?: unknown, error = false): void {
	const line = document.createElement('li');
	const detail = error ? String(value) : (JSON.stringify(value) ?? 'ok');
	line.textContent = `${new Date().toLocaleTimeString()} ${name}: ${detail}`;
	line.classList.toggle('error', error);
	element('log').prepend(line);
}

/** Run one plugin call and log its result or rejection. */
async function run<T>(
	name: string,
	call: () => Promise<T>,
): Promise<T | undefined> {
	try {
		const result = await call();
		log(name, result);
		return result;
	} catch (error) {
		log(name, error, true);
		return undefined;
	}
}

function onClick(id: string, name: string, call: () => Promise<unknown>): void {
	element(id).addEventListener('click', () => void run(name, call));
}

// Listeners first: events that fired before this point, such as the tap that
// launched the app, are replayed as each one registers.
void run('listen notificationReceived', async () => {
	await onNotificationReceived((n) => log('notificationReceived', n));
});
void run('listen notificationTapped', async () => {
	await onNotificationTapped((n) => log('notificationTapped', n));
});
void run('listen pushTokenRefreshed', async () => {
	await onPushTokenRefreshed((e) => log('pushTokenRefreshed', e));
});
void run('listen liveActivityPushToken', async () => {
	await onLiveActivityPushToken((e) => log('liveActivityPushToken', e));
});

async function showPermission(): Promise<void> {
	const status = await run('getPermissionStatus', getPermissionStatus);
	const granted = await run('isPermissionGranted', isPermissionGranted);
	element('permission').textContent = granted ? 'On' : `Off (${status})`;
	element('permission-request').hidden = granted ?? false;
}
element('permission-request').addEventListener('click', async () => {
	await run('requestPermission', requestPermission);
	await showPermission();
});
onClick('open-settings', 'openNotificationSettings', openNotificationSettings);
element('register').addEventListener('click', async () => {
	const token = await run('registerForPush', registerForPush);
	element('token').textContent = token ?? 'Could not register';
});

const REMINDER_ID = 1;
const reminder = element<HTMLFormElement>('reminder');
reminder.addEventListener('submit', (event) => {
	event.preventDefault();
	const seconds = Number(new FormData(reminder).get('seconds'));
	void run('scheduleLocalNotification', () =>
		scheduleLocalNotification({
			id: REMINDER_ID,
			title: 'Time for a coffee',
			body: 'Your usual is one tap away.',
			atMs: Date.now() + seconds * 1000,
			data: { path: '/orders/new' },
		}),
	);
});
onClick('reminder-cancel', 'cancelLocalNotifications', () =>
	cancelLocalNotifications([REMINDER_ID]),
);

let badge = 0;
async function showBadge(count: number): Promise<void> {
	badge = count;
	element('badge').textContent = String(count);
	await run('setBadgeCount', () => setBadgeCount(count));
}
element('badge-add').addEventListener('click', () => void showBadge(badge + 1));
element('badge-clear').addEventListener('click', () => void showBadge(0));

const ORDER_ID = 'order-42';
const STEPS = [
	{ status: 'Preparing', progress: 0.25, headline: 'Flat white, coming up' },
	{ status: 'Almost ready', progress: 0.7, headline: 'Just adding the milk' },
	{ status: 'Ready to collect', progress: 1, headline: 'Your flat white is ready' },
];
const readyAtMs = Date.now() + 5 * 60_000;
/** Index into STEPS, or -1 while the order is not being followed. */
let step = -1;

function activityState(index: number): LiveActivityState {
	const { status, progress } = STEPS[index];
	const ready = index === STEPS.length - 1;
	return { status, progress, endsAtMs: ready ? undefined : readyAtMs };
}

function showStep(index: number): void {
	step = index;
	element('headline').textContent = STEPS[Math.max(index, 0)].headline;
	document.documentElement.style.setProperty(
		'--progress',
		String(STEPS[index]?.progress ?? 0.1),
	);
	[...element('steps').children].forEach((item, i) =>
		item.classList.toggle('done', i <= index),
	);
	element('activity-next').textContent =
		index < 0
			? 'Follow this order'
			: index < STEPS.length - 1
				? 'Move it along'
				: 'Collected';
}

async function endActivity(keep = false): Promise<void> {
	await run('endLiveActivity', () =>
		endLiveActivity(
			ORDER_ID,
			keep
				? {
						state: { status: 'Collected', progress: 1 },
						dismissAtMs: Date.now() + 30_000,
					}
				: undefined,
		),
	);
	showStep(-1);
}

element('activity-next').addEventListener('click', async () => {
	const next = step + 1;
	if (next === STEPS.length) return endActivity();
	showStep(next);
	if (next > 0) {
		await run('updateLiveActivity', () =>
			updateLiveActivity(ORDER_ID, activityState(next)),
		);
		return;
	}
	// Android draws the activity as a notification, so it needs permission.
	await run('requestPermission', requestPermission);
	await showPermission();
	await run('startLiveActivity', () =>
		startLiveActivity({
			id: ORDER_ID,
			title: 'Flat white',
			state: activityState(next),
			enablePush: element<HTMLInputElement>('enable-push').checked,
		}),
	);
});
element('activity-end').addEventListener('click', () => void endActivity());
element('activity-end-later').addEventListener(
	'click',
	() => void endActivity(true),
);

element('list').addEventListener('click', async () => {
	await run('getPendingLocalNotifications', getPendingLocalNotifications);
	await run('getLiveActivities', getLiveActivities);
});

void showPermission();
// A live activity outlives the app, so pick it up again after a restart.
void run('getLiveActivities', getLiveActivities).then((ids) =>
	showStep(ids?.includes(ORDER_ID) ? 0 : -1),
);
