# tauri-plugin-push-notifications

Push notifications, scheduled reminders and live activities for
[Tauri 2](https://tauri.app) apps, behind one JavaScript API: **APNs** on iOS
and macOS, **FCM** on Android.

[![npm](https://img.shields.io/npm/v/@spicavi/tauri-plugin-push-notifications)](https://www.npmjs.com/package/@spicavi/tauri-plugin-push-notifications)
[![crates.io](https://img.shields.io/crates/v/tauri-plugin-push-notifications)](https://crates.io/crates/tauri-plugin-push-notifications)
[![CI](https://github.com/spicavi/tauri-plugin-push-notifications/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/spicavi/tauri-plugin-push-notifications/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](https://github.com/spicavi/tauri-plugin-push-notifications/blob/main/LICENSE)

![The example app on iOS, its live activity on the Lock Screen and in the Dynamic Island, and a push](https://raw.githubusercontent.com/spicavi/tauri-plugin-push-notifications/main/docs/images/ios.png)

*The [example app](https://github.com/spicavi/tauri-plugin-push-notifications/tree/main/examples/basic)
on iOS: following an order, its live activity on the Lock Screen and in the
Dynamic Island, and a push.*

- **Push tokens** for your server to send to, with an event when they change
- **Foreground and tap events**, including the tap that launched the app
- **Reminders** that need no server
- **Live activities** on the Lock Screen and Dynamic Island, and as a progress
  notification on Android
- **Permission, settings and badge** helpers

The plugin does not send pushes: that is your server's job, through APNs or
FCM. Showing a push that arrives while the app is open is your app's job.

## Platform support

| Feature                         | iOS             | Android                | macOS              | Windows, Linux |
| ------------------------------- | --------------- | ---------------------- | ------------------ | -------------- |
| Minimum version                 | 15              | 7 (API 24)             |                    |                |
| Push token (`registerForPush`)  | APNs, hex       | FCM                    | APNs, hex          | rejects        |
| Foreground and tap events       | yes             | yes                    | yes                | no             |
| Token refresh event             | yes             | yes                    | yes                | no             |
| Permission prompt and status    | yes             | yes                    | yes                | `denied`       |
| Open notification settings      | yes             | yes                    | yes                | rejects        |
| Scheduled reminders             | yes             | yes                    | yes                | rejects        |
| App icon badge                  | yes             | rejects                | yes                | rejects        |
| Live activities                 | 16.2+           | progress notification¹ | rejects            | rejects        |

¹ On Android 16+ it asks to be shown as a Live Update. The system and the user
decide; otherwise it stays a normal progress notification.

![The example app on Android, its live activity as a progress notification, and a reminder](https://raw.githubusercontent.com/spicavi/tauri-plugin-push-notifications/main/docs/images/android.png)

## Install

```bash
pnpm add @spicavi/tauri-plugin-push-notifications
# or: npm install, yarn add, bun add
```

```toml
# src-tauri/Cargo.toml
[dependencies]
tauri-plugin-push-notifications = "0.3"
```

```rust
// src-tauri/src/lib.rs
tauri::Builder::default()
    .plugin(tauri_plugin_push_notifications::init())
```

```jsonc
// src-tauri/capabilities/default.json
{ "permissions": ["push-notifications:default"] }
```

### iOS

- Set `bundle.iOS.minimumSystemVersion` to **15.0** or later in
  `tauri.conf.json`.
- For push, add the **Push Notifications** capability (the `aps-environment`
  entitlement) to the app. Registration rejects without it.
- If the build fails on Xcode 27 with `'OpenGLES/EAGL.h' file not found`, run
  `cargo update -p swift-rs` in `src-tauri` (1.0.9 fixes it).
- Apps built with the iOS 27 SDK need a recent Tauri (2.13.1 works). Older
  versions, such as 2.11.5, are killed at launch on iOS 27.
- For live activities, add the widget extension from
  [`templates/ios-live-activity`](https://github.com/spicavi/tauri-plugin-push-notifications/blob/main/templates/ios-live-activity/README.md).
  Without it, `startLiveActivity` resolves but nothing appears.

### Android

- For push, configure Firebase in your app: `google-services.json` plus the
  `com.google.gms.google-services` Gradle plugin. Registration rejects without
  it; everything else works.
- The plugin's manifest merges the FCM service and the permissions it needs:
  `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED` (reminders survive a reboot)
  and `POST_PROMOTED_NOTIFICATIONS` (Live Updates).
- Android draws the status bar icon in one colour, so the plugin shows a plain
  bell instead of your app icon. To use your own, add a white-on-transparent
  drawable inside `<application>` in your `AndroidManifest.xml`. Firebase uses
  the same setting for pushes:

  ```xml
  <meta-data
      android:name="com.google.firebase.messaging.default_notification_icon"
      android:resource="@drawable/ic_notification" />
  ```

- Tapping a push from the tray delivers only its `data`: FCM drops `title` and
  `body`. Put them in `data` too if you need them there.
- Data-only messages that arrive in the background are dropped. Send a
  notification message for anything the user must see.

### macOS

- Notifications need an app bundle. They do not work in `tauri dev`, which
  runs the bare binary; use `tauri build --debug` and open the `.app`. In an
  unbundled process both permission calls return `false`, and
  `registerForPush`, scheduling, the badge and opening the settings reject.
- macOS only allows notifications for a properly signed app. An ad-hoc
  signature is refused.
- Offline, `registerForPush` rejects after 30 seconds. Try again later.
- For push, sign the app with the `com.apple.developer.aps-environment`
  entitlement and a provisioning profile that allows it:

```jsonc
// src-tauri/tauri.conf.json
{
  "bundle": {
    "macOS": {
      "entitlements": "./Entitlements.plist",
      "files": { "embedded.provisionprofile": "./your.provisionprofile" }
    }
  }
}
```

## Usage

### Events

Register listeners once, early in your app's startup.

```ts
import {
  onLiveActivityPushToken,
  onNotificationReceived,
  onNotificationTapped,
  onPushTokenRefreshed,
} from '@spicavi/tauri-plugin-push-notifications';

// A push arrived while the app is in the foreground. The system shows NOTHING
// for these: surface your own toast or banner.
await onNotificationReceived((n) => showToast(n.title, n.body));

// The user tapped a push or a reminder, including the tap that launched the
// app. Route your deep-link fields from `data`.
await onNotificationTapped((n) => navigateTo(n.data?.path));

// The OS replaced the push token while the app was running.
await onPushTokenRefreshed(({ token }) => sendToServer(token));

// iOS: a live activity's own push token was issued or rotated.
await onLiveActivityPushToken(({ id, token }) => sendToServer(id, token));
```

Each returns a listener; call its `unregister()` to stop. On iOS and Android,
events that arrive after that are dropped, not queued.

Treat `data` as untrusted input and validate it before you navigate: on
Android, any installed app can open yours with a made-up tap.

#### Delivery contract

Native events only reach registered JS listeners, so anything that fires
before one exists, most importantly the tap that launched the app, is queued
natively. Each event has its own queue: registering a listener replays and
arms **that event only**, and the others stay queued for their own listener.
The order you register them in does not matter.

### Permission and push

```ts
import {
  getPermissionStatus,
  isPermissionGranted,
  openNotificationSettings,
  registerForPush,
  requestPermission,
} from '@spicavi/tauri-plugin-push-notifications';

if (await requestPermission()) {
  // Tokens rotate: register on every launch and login, don't cache.
  sendToServer(await registerForPush());
} else if ((await getPermissionStatus()) === 'denied') {
  // Only the OS settings can change it now.
  await openNotificationSettings();
}
```

`getPermissionStatus` returns `prompt`, `denied`, `granted` or `provisional`
(Apple: delivered quietly, without having prompted). `isPermissionGranted`
returns a boolean and never prompts.

### Reminders

Local notifications, no server involved. Taps arrive through
`onNotificationTapped` with your `data`.

```ts
import {
  cancelLocalNotifications,
  getPendingLocalNotifications,
  scheduleLocalNotification,
} from '@spicavi/tauri-plugin-push-notifications';

await scheduleLocalNotification({
  id: 42, // 32-bit integer; scheduling the same id again replaces it
  title: 'Stand-up',
  body: 'Starts in 5 minutes',
  atMs: Date.now() + 60_000, // a past time fires immediately
  data: { path: '/meetings/42' },
});

await getPendingLocalNotifications(); // [42]
await cancelLocalNotifications([42]); // also dismisses it if already shown
```

### Badge

```ts
import { setBadgeCount } from '@spicavi/tauri-plugin-push-notifications';

await setBadgeCount(3);
await setBadgeCount(0); // clears it
```

### Live activities

```ts
import {
  endLiveActivity,
  getLiveActivities,
  startLiveActivity,
  updateLiveActivity,
} from '@spicavi/tauri-plugin-push-notifications';

await startLiveActivity({
  id: 'order-1', // your own id; rejects if it is already live
  title: 'Order 1', // fixed for the activity's lifetime
  state: { status: 'Preparing', progress: 0.25, endsAtMs: Date.now() + 600_000 },
  enablePush: true, // iOS only
});

// Replaces the whole state: omitted fields are cleared. Rejects if not live.
await updateLiveActivity('order-1', { status: 'On its way', progress: 0.7 });

await getLiveActivities(); // ['order-1'], also after an app restart

// Without options it disappears immediately. An unknown id is a no-op.
await endLiveActivity('order-1', {
  state: { status: 'Delivered', progress: 1 },
  dismissAtMs: Date.now() + 60_000,
});
```

On iOS, `enablePush` requests a push token for that activity, delivered through
`onLiveActivityPushToken`. Your server can use it to update the activity with
an APNs live activity push whose `content-state` has the same shape as `state`
(`status`, `progress`, `endsAtMs`, `data`). The
[template README](https://github.com/spicavi/tauri-plugin-push-notifications/blob/main/templates/ios-live-activity/README.md) covers the widget.

On Android, don't update more than about once a second: the system drops
frequent updates. Users can swipe an activity away on Android 14+, after which
updating it rejects. An ended activity stays for at most 4 hours, whatever
`dismissAtMs` says.
Android 16 also removes an activity that has not been updated for 3 days.

## Why every command is async

A Tauri mobile command declared as a **sync** `fn` runs on the calling thread
— on iOS the **main thread** — and a blocking `run_mobile_plugin` there
deadlocks against WebKit work on Tauri's shared serial `ipc` dispatch queue
(the app freezes, then the watchdog kills it with `0x8BADF00D`). Every command
in this plugin is `async` end-to-end (`run_mobile_plugin_async`), so that
deadlock is impossible by construction.

## Example app

[`examples/basic`](https://github.com/spicavi/tauri-plugin-push-notifications/tree/main/examples/basic)
is the coffee order in the screenshots. It calls every function and logs each
result. Everything except `registerForPush` works without an Apple or Firebase
account.

## Known limits

- Windows and Linux are stubs, so an app can share its code across platforms:
  `isPermissionGranted` and `requestPermission` return `false`, cancelling a
  reminder or ending an activity is a no-op, lists are empty, listeners never
  fire, and everything else rejects.
- Live activities are not available on macOS, and cannot be started by a push.
- On iOS, a second window that registered a listener still counts as listening
  after it closes, so events that arrive while your main page reloads can be
  lost. Register listeners only in the main window.
- Reminders fire once. There are no repeating reminders.
- No action buttons, custom channels, sounds or images, topics, or
  unregistering from push.

## Contributing

Bug reports and pull requests are welcome in the
[issue tracker](https://github.com/spicavi/tauri-plugin-push-notifications/issues). Please include the platform, OS version and
Tauri version.

## License

[MIT](https://github.com/spicavi/tauri-plugin-push-notifications/blob/main/LICENSE)
