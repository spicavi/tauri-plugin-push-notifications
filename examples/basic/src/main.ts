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
async function run(name: string, call: () => Promise<unknown>): Promise<void> {
	try {
		log(name, await call());
	} catch (error) {
		log(name, error, true);
	}
}

function onClick(id: string, name: string, call: () => Promise<unknown>): void {
	element(id).addEventListener('click', () => void run(name, call));
}

function onSubmit(
	form: HTMLFormElement,
	name: string,
	call: () => Promise<unknown>,
): void {
	form.addEventListener('submit', (event) => {
		event.preventDefault();
		void run(name, call);
	});
}

function text(form: HTMLFormElement, name: string): string {
	return String(new FormData(form).get(name) ?? '');
}

function number(form: HTMLFormElement, name: string): number {
	return Number(text(form, name));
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

onClick('permission-status', 'getPermissionStatus', getPermissionStatus);
onClick('permission-granted', 'isPermissionGranted', isPermissionGranted);
onClick('permission-request', 'requestPermission', requestPermission);
onClick('open-settings', 'openNotificationSettings', openNotificationSettings);

onClick('register', 'registerForPush', registerForPush);

const reminder = element<HTMLFormElement>('reminder');
onSubmit(reminder, 'scheduleLocalNotification', () =>
	scheduleLocalNotification({
		id: number(reminder, 'id'),
		title: text(reminder, 'title'),
		body: text(reminder, 'body') || undefined,
		atMs: Date.now() + number(reminder, 'seconds') * 1000,
		data: { path: `/reminders/${number(reminder, 'id')}` },
	}),
);
onClick('reminder-cancel', 'cancelLocalNotifications', () =>
	cancelLocalNotifications([number(reminder, 'id')]),
);
onClick(
	'reminder-pending',
	'getPendingLocalNotifications',
	getPendingLocalNotifications,
);

const badge = element<HTMLFormElement>('badge');
onSubmit(badge, 'setBadgeCount', () => setBadgeCount(number(badge, 'count')));
onClick('badge-clear', 'setBadgeCount', () => setBadgeCount(0));

const activity = element<HTMLFormElement>('activity');
function activityState(): LiveActivityState {
	const minutes = number(activity, 'minutes');
	return {
		status: text(activity, 'status') || undefined,
		progress: number(activity, 'progress'),
		endsAtMs: minutes > 0 ? Date.now() + minutes * 60_000 : undefined,
	};
}
onSubmit(activity, 'startLiveActivity', () =>
	startLiveActivity({
		id: text(activity, 'id'),
		title: text(activity, 'title'),
		state: activityState(),
		enablePush: new FormData(activity).has('enablePush'),
	}),
);
onClick('activity-update', 'updateLiveActivity', () =>
	updateLiveActivity(text(activity, 'id'), activityState()),
);
onClick('activity-end', 'endLiveActivity', () =>
	endLiveActivity(text(activity, 'id')),
);
onClick('activity-end-later', 'endLiveActivity', () =>
	endLiveActivity(text(activity, 'id'), {
		state: { status: 'Done', progress: 1 },
		dismissAtMs: Date.now() + 30_000,
	}),
);
onClick('activity-list', 'getLiveActivities', getLiveActivities);

element('log-clear').addEventListener('click', () =>
	element('log').replaceChildren(),
);
