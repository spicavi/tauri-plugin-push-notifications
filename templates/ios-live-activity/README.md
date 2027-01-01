# Live Activity widget extension

iOS draws live activities from a widget extension inside your app.
`LiveActivityWidget.swift` is one you can copy: Lock Screen and Dynamic Island,
showing the title, status, progress and a countdown to `endsAtMs`. Without an
extension `startLiveActivity` still resolves, but nothing appears.

## Setup

1. Generate the iOS project if you have not: `tauri ios init`.
2. Copy `LiveActivityWidget.swift` to
   `src-tauri/gen/apple/LiveActivityWidget/LiveActivityWidget.swift`.
3. In `src-tauri/gen/apple/project.yml`, add this under `targets:`. The bundle
   id must start with your app's `identifier`, and Apple expects the versions
   to match the app's.

   ```yaml
     LiveActivityWidget:
       type: app-extension
       platform: iOS
       deploymentTarget: "16.2"
       sources:
         - path: LiveActivityWidget
       info:
         path: LiveActivityWidget/Info.plist
         properties:
           CFBundleDisplayName: My App
           CFBundleShortVersionString: 1.0.0
           CFBundleVersion: "1.0.0"
           NSExtension:
             NSExtensionPointIdentifier: com.apple.widgetkit-extension
       settings:
         base:
           PRODUCT_BUNDLE_IDENTIFIER: com.example.app.LiveActivityWidget
           DEVELOPMENT_TEAM: YOURTEAMID
           ARCHS: [arm64]
   ```

   and this to the `dependencies:` of your existing `<app>_iOS` target:

   ```yaml
         - target: LiveActivityWidget
   ```

4. Add the key to `src-tauri/Info.ios.plist`, which Tauri merges into the
   app's Info.plist:

   ```xml
   <?xml version="1.0" encoding="UTF-8"?>
   <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
   <plist version="1.0">
   <dict>
     <key>NSSupportsLiveActivities</key>
     <true/>
   </dict>
   </plist>
   ```

5. Regenerate the Xcode project: `cd src-tauri/gen/apple && xcodegen generate`.

Do not rename `TauriLiveActivityAttributes` or change its fields: ActivityKit
pairs the app and the extension by that name and passes JSON between them. Put
your own values in the state's `data`.

## Updating from your server

Start the activity with `enablePush: true`, which needs the Push Notifications
capability (`aps-environment`), and send the tokens from
`onLiveActivityPushToken` to your server. Each activity has its own token, and
it can change.

```
POST /3/device/<token>
apns-push-type: liveactivity
apns-topic: com.example.app.push-type.liveactivity
apns-priority: 10
```

```json
{
  "aps": {
    "timestamp": 1767225000,
    "event": "update",
    "content-state": {
      "status": "Out for delivery",
      "progress": 0.8,
      "endsAtMs": 1767225600000,
      "data": { "orderId": "42" }
    }
  }
}
```

`content-state` is the JS `LiveActivityState`: it replaces the whole state, and
omitted fields are cleared. `endsAtMs` is in milliseconds, but `timestamp` and
`dismissal-date` belong to APNs and are in seconds. Use `"event": "end"` to end
the activity. Attributes and state together must stay under 4 KB.
