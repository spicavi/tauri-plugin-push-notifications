# 0.3 scope

## Goal
One JS API for push, reminders and live activities on iOS, Android and macOS.

## Shared contract (already on the base commit)
`src/models.rs` and `guest-js/index.ts` define every payload. Platform code
implements it and does not change it.

- `startNotificationEvents { event? }` arms ONE event; `null` arms all.
  Before this, the first listener armed everything, so registering
  `notificationReceived` first dropped a queued cold-start tap.
  Each event has its own queue and its own armed flag.
- Events: `notificationReceived`, `notificationTapped`,
  `pushTokenRefreshed { token }`, `liveActivityPushToken { id, token }`.
- `permissionStatus` -> `{ status: prompt | denied | granted | provisional }`
- `openNotificationSettings`, `setBadgeCount { count }` (0 clears)
- `startLiveActivity { id, title, state, enablePush }`: a live id rejects
- `updateLiveActivity { id, state }`: replaces the state; unknown id rejects
- `endLiveActivity { id, state?, dismissAtMs? }`: unknown id is a no-op
- `getLiveActivities` -> `{ ids }`, including those from before a restart
- State: `{ status?, progress? (0..1), endsAtMs?, data? }`

## Work packages
| Package | Owns |
|---|---|
| Android | `android/**` |
| iOS | `ios/**`, `templates/ios-live-activity/**` |
| macOS | `src/macos/**`, the macOS section of `Cargo.toml` |
| Tooling | `examples/**`, `.github/**`, `README.md`, `Cargo.toml` `exclude` |

**Android:** reminders survive reboot and app update; the pending list is
accurate; permission honours the OS toggle on every API level; taps carry
`title`/`body`; data-only background messages are not reported as foreground;
per-event arming; token refresh; permission status; settings; live activities
as an ongoing progress notification, promoted to a Live Update on Android 16+.
Badge rejects as unsupported.

**iOS:** per-event arming; token refresh; permission status; settings; badge;
ActivityKit start/update/end/list with push tokens (iOS 16.2+, the plugin
still loads on 15); a copy-in SwiftUI widget extension template.

**macOS:** native `UNUserNotificationCenter` and APNs backend: permission,
settings, reminders, badge, token, foreground and tap events. Unbundled
processes (`tauri dev`) get a clear error, never a crash. Live activities
return `Unsupported`.

**Tooling:** example app, PR CI for all platforms, accurate README.

## Not in 0.3
macOS Live Activities (need macOS 27.3), starting activities by push,
repeating reminders, action buttons, custom channels/sounds/images, topics,
unregister, Windows and Linux.
