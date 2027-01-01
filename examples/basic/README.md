# Example app

A coffee order you can follow. It calls every plugin function and logs each
result and event at the bottom of the page.

```bash
pnpm install                 # in the repository root: the plugin's JS package
cd examples/basic
pnpm install
```

## macOS

Notifications need an app bundle, so build one instead of using `tauri dev`:

```bash
pnpm tauri build --debug
open "src-tauri/target/debug/bundle/macos/Push Example.app"
```

The bundle is signed ad hoc, which is not enough for push. For
`registerForPush`, set your own `identifier`, signing identity, entitlements
and provisioning profile as described in the
[plugin README](../../README.md#macos).

## iOS

```bash
pnpm tauri ios init
pnpm tauri ios dev --open
```

In Xcode, pick your team and add the **Push Notifications** capability to the
app target. `com.example.pushnotifications` cannot be registered with Apple,
so change `identifier` in `src-tauri/tauri.conf.json` to one of your own
before running `ios init`. Live activities also need the widget extension from
[`templates/ios-live-activity`](../../templates/ios-live-activity/README.md).

## Android

```bash
pnpm tauri android init
pnpm tauri android dev
```

Everything except `registerForPush` works without Firebase. For push, register
an Android app with the example's `identifier` in the Firebase console, then:

1. Save its `google-services.json` as
   `src-tauri/gen/android/app/google-services.json`.
2. In `src-tauri/gen/android/build.gradle.kts`, add
   `classpath("com.google.gms:google-services:4.6.0")` to the `buildscript`
   dependencies.
3. In `src-tauri/gen/android/app/build.gradle.kts`, add
   `id("com.google.gms.google-services")` to `plugins`.

## What is not committed

`src-tauri/gen` is generated, and Firebase config, APNs keys, provisioning
profiles and `src-tauri/Entitlements.plist` belong to your own accounts. All
of them are in `.gitignore`.
