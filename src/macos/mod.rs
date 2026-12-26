//! macOS backend: `UNUserNotificationCenter` and APNs through AppKit.
//!
//! Commands run on async workers. Everything native, and all shared state,
//! is confined to the main thread by posting to it, never by blocking on it.
//! Completion handlers arrive on arbitrary queues and only send a reply.

use std::{
    ptr::NonNull,
    sync::{Arc, Mutex},
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use block2::RcBlock;
use objc2::{available, runtime::Bool, MainThreadMarker};
use objc2_app_kit::{
    NSApplication, NSRunningApplication, NSWorkspace, NSWorkspaceOpenConfiguration,
};
use objc2_foundation::{NSArray, NSDictionary, NSError, NSString, NSURL};
use objc2_user_notifications::{
    UNAuthorizationOptions, UNAuthorizationStatus, UNMutableNotificationContent,
    UNNotificationRequest, UNNotificationSettings, UNNotificationSound,
    UNTimeIntervalNotificationTrigger, UNUserNotificationCenter,
};
use serde::de::DeserializeOwned;
use serde_json::{json, Value};
use tauri::{async_runtime::channel, ipc::Channel, plugin::PluginApi, AppHandle, Runtime};

use crate::models::*;
use crate::Error;
use state::{Events, Registrations, Reply, TOKEN_REFRESHED};

mod native;
mod state;

const UNBUNDLED: &str =
    "macOS notifications need an app bundle; run the .app from `tauri build --debug`, not `tauri dev`";
const LIVE_ACTIVITIES: &str = "live activities are not available on macOS";

/// APNs never answers while it is unreachable (offline, blocked port).
const APNS_TIMEOUT: Duration = Duration::from_secs(30);

fn error(message: impl Into<String>) -> Error {
    Error::Native(message.into())
}

/// The result a completion handler reports.
fn completed(err: *mut NSError) -> crate::Result<()> {
    // SAFETY: the system passes nil or an error valid during the callback.
    match unsafe { err.as_ref() } {
        None => Ok(()),
        Some(err) => Err(error(err.localizedDescription().to_string())),
    }
}

/// Tauri initializes plugins before the event loop runs (or, for plugins
/// added in the app's `setup`, inside `applicationDidFinishLaunching`). The
/// tap that launched the app is delivered after that, so to our delegate.
pub fn init<R: Runtime, C: DeserializeOwned>(
    app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> crate::Result<PushNotifications<R>> {
    let backend = Arc::new(Backend {
        app: app.clone(),
        events: Mutex::default(),
        registrations: Mutex::default(),
    });
    let bundle_id = native::app_bundle_id();
    if bundle_id.is_some() {
        backend.on_main(Backend::install)?;
    }
    Ok(PushNotifications { backend, bundle_id })
}

/// Shared by the commands and the native callbacks. The mutexes are never
/// contended, see the module docs.
struct Backend<R: Runtime> {
    app: AppHandle<R>,
    events: Mutex<Events>,
    registrations: Mutex<Registrations>,
}

impl<R: Runtime> Backend<R> {
    /// Post to the main thread, in order. Runs inline when already there.
    fn on_main(
        self: &Arc<Self>,
        f: impl FnOnce(&Arc<Self>, MainThreadMarker) + Send + 'static,
    ) -> crate::Result<()> {
        let this = self.clone();
        self.app
            .run_on_main_thread(move || {
                if let Some(mtm) = MainThreadMarker::new() {
                    f(&this, mtm);
                }
            })
            .map_err(|e| error(e.to_string()))
    }

    fn with_events(
        self: &Arc<Self>,
        f: impl FnOnce(&mut Events) + Send + 'static,
    ) -> crate::Result<()> {
        self.on_main(|this, _| f(&mut this.events.lock().unwrap()))
    }

    fn emit(self: &Arc<Self>, event: &'static str, payload: Value) {
        let _ = self.with_events(move |events| events.emit(event, payload));
    }

    fn install(self: &Arc<Self>, mtm: MainThreadMarker) {
        let this = self.clone();
        native::install_center_delegate(move |event, payload| this.emit(event, payload));
        let (on_token, on_failure) = (self.clone(), self.clone());
        native::install_apns_callbacks(
            mtm,
            move |token| {
                let refreshed = on_token.registrations.lock().unwrap().received(&token);
                if refreshed {
                    on_token.emit(TOKEN_REFRESHED, json!({ "token": token }));
                }
            },
            move |message| {
                let message = format!("push registration failed: {message}");
                on_failure.registrations.lock().unwrap().failed(&message);
            },
        );
    }
}

/// Access to the push-notifications APIs on macOS.
pub struct PushNotifications<R: Runtime> {
    backend: Arc<Backend<R>>,
    /// `None` outside an app bundle, where the native API must not be used.
    bundle_id: Option<String>,
}

impl<R: Runtime> PushNotifications<R> {
    /// Run `f` on the main thread and await its reply.
    async fn call<T: Send + 'static>(
        &self,
        f: impl FnOnce(&Arc<Backend<R>>, MainThreadMarker, Reply<T>) + Send + 'static,
    ) -> crate::Result<T> {
        if self.bundle_id.is_none() {
            return Err(Error::Unsupported(UNBUNDLED));
        }
        let (tx, mut rx) = channel(1);
        self.backend.on_main(move |this, mtm| f(this, mtm, tx))?;
        rx.recv()
            .await
            .unwrap_or_else(|| Err(error("the app is shutting down")))
    }

    pub async fn is_permission_granted(&self) -> crate::Result<PermissionStatus> {
        let status = self.permission_status().await?.status;
        Ok(PermissionStatus {
            granted: matches!(
                status,
                PermissionState::Granted | PermissionState::Provisional
            ),
        })
    }

    pub async fn permission_status(&self) -> crate::Result<PermissionDetails> {
        if self.bundle_id.is_none() {
            return Ok(PermissionDetails {
                status: PermissionState::Denied,
            });
        }
        self.call(|_, _, reply| {
            let done = RcBlock::new(move |settings: NonNull<UNNotificationSettings>| {
                // SAFETY: valid during the callback.
                let status = match unsafe { settings.as_ref() }.authorizationStatus() {
                    UNAuthorizationStatus::NotDetermined => PermissionState::Prompt,
                    UNAuthorizationStatus::Denied => PermissionState::Denied,
                    UNAuthorizationStatus::Provisional => PermissionState::Provisional,
                    _ => PermissionState::Granted,
                };
                let _ = reply.try_send(Ok(PermissionDetails { status }));
            });
            UNUserNotificationCenter::currentNotificationCenter()
                .getNotificationSettingsWithCompletionHandler(&done);
        })
        .await
    }

    pub async fn request_permission(&self) -> crate::Result<PermissionStatus> {
        if self.bundle_id.is_none() {
            // Not an error, so startup code keeps working in `tauri dev`.
            return Ok(PermissionStatus { granted: false });
        }
        self.call(|_, _, reply| {
            // The error only says why it was refused (denied before, or an
            // app macOS does not let notify). A refusal is an answer.
            let done = RcBlock::new(move |granted: Bool, _: *mut NSError| {
                let _ = reply.try_send(Ok(PermissionStatus {
                    granted: granted.as_bool(),
                }));
            });
            UNUserNotificationCenter::currentNotificationCenter()
                .requestAuthorizationWithOptions_completionHandler(
                    UNAuthorizationOptions::Alert
                        | UNAuthorizationOptions::Badge
                        | UNAuthorizationOptions::Sound,
                    &done,
                );
        })
        .await
    }

    /// Rejects when APNs refuses, and after [`APNS_TIMEOUT`] without an
    /// answer. A token arriving later still is a `pushTokenRefreshed` event.
    pub async fn register_for_push(&self) -> crate::Result<PushRegistration> {
        if self.bundle_id.is_none() {
            return Err(Error::Unsupported(UNBUNDLED));
        }
        if !self.is_permission_granted().await?.granted {
            return Err(error("notification permission not granted"));
        }
        self.call(|this, mtm, reply| {
            this.registrations.lock().unwrap().wait(reply.clone());
            NSApplication::sharedApplication(mtm).registerForRemoteNotifications();
            // Tauri re-exports no timer, and a sleeping thread is cheap.
            let this = this.clone();
            std::thread::spawn(move || {
                std::thread::sleep(APNS_TIMEOUT);
                let _ = this.on_main(move |this, _| {
                    this.registrations.lock().unwrap().expire(&reply);
                });
            });
        })
        .await
    }

    /// Arm `event`, or all of them, and replay what was queued. Events are
    /// delivered while armed and listened to, and queue otherwise.
    pub async fn start_notification_events(&self, event: Option<String>) -> crate::Result<()> {
        self.backend
            .with_events(move |events| events.arm(event.as_deref()))
    }

    pub async fn schedule_local(&self, notification: LocalNotification) -> crate::Result<()> {
        self.call(move |_, _, reply| {
            let content = UNMutableNotificationContent::new();
            content.setTitle(&NSString::from_str(&notification.title));
            if let Some(body) = &notification.body {
                content.setBody(&NSString::from_str(body));
            }
            if let Some(data) = &notification.data {
                let (keys, values): (Vec<_>, Vec<_>) = data
                    .iter()
                    .map(|(k, v)| (NSString::from_str(k), NSString::from_str(v)))
                    .unzip();
                let keys: Vec<&NSString> = keys.iter().map(|k| &**k).collect();
                let data = NSDictionary::from_retained_objects(&keys, &values);
                // SAFETY: strings are property-list types, as required.
                unsafe { content.setUserInfo(data.cast_unchecked()) };
            }
            content.setSound(Some(&UNNotificationSound::defaultSound()));

            let now = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default();
            // The trigger throws unless this is positive. `max` also turns a
            // NaN into 1.
            let seconds = (notification.at_ms / 1000.0 - now.as_secs_f64()).max(1.0);
            let trigger =
                UNTimeIntervalNotificationTrigger::triggerWithTimeInterval_repeats(seconds, false);
            // Adding a request replaces the one with the same identifier.
            let request = UNNotificationRequest::requestWithIdentifier_content_trigger(
                &NSString::from_str(&notification.id.to_string()),
                &content,
                Some(&trigger),
            );
            let done = RcBlock::new(move |err: *mut NSError| {
                let _ = reply.try_send(completed(err));
            });
            UNUserNotificationCenter::currentNotificationCenter()
                .addNotificationRequest_withCompletionHandler(&request, Some(&done));
        })
        .await
    }

    pub async fn cancel_local(&self, ids: Vec<i32>) -> crate::Result<()> {
        if self.bundle_id.is_none() {
            // Cancelling what could never be scheduled is a harmless no-op.
            return Ok(());
        }
        self.call(move |_, _, reply| {
            let ids: Vec<_> = ids
                .iter()
                .map(|id| NSString::from_str(&id.to_string()))
                .collect();
            let ids = NSArray::from_retained_slice(&ids);
            let center = UNUserNotificationCenter::currentNotificationCenter();
            center.removePendingNotificationRequestsWithIdentifiers(&ids);
            center.removeDeliveredNotificationsWithIdentifiers(&ids);
            let _ = reply.try_send(Ok(()));
        })
        .await
    }

    pub async fn get_pending_local(&self) -> crate::Result<PendingLocal> {
        if self.bundle_id.is_none() {
            return Ok(PendingLocal { ids: Vec::new() });
        }
        self.call(|_, _, reply| {
            let done = RcBlock::new(move |requests: NonNull<NSArray<UNNotificationRequest>>| {
                // SAFETY: valid during the callback.
                let requests = unsafe { requests.as_ref() };
                // Only numeric identifiers are ours.
                let ids = requests
                    .iter()
                    .filter_map(|r| r.identifier().to_string().parse().ok())
                    .collect();
                let _ = reply.try_send(Ok(PendingLocal { ids }));
            });
            UNUserNotificationCenter::currentNotificationCenter()
                .getPendingNotificationRequestsWithCompletionHandler(&done);
        })
        .await
    }

    pub async fn open_notification_settings(&self) -> crate::Result<()> {
        let Some(bundle_id) = self.bundle_id.clone() else {
            return Err(Error::Unsupported(UNBUNDLED));
        };
        self.call(move |_, _, reply| {
            let pane = if available!(macos = 13.0) {
                "com.apple.Notifications-Settings.extension"
            } else {
                "com.apple.preference.notifications"
            };
            let url = format!("x-apple.systempreferences:{pane}?id={bundle_id}");
            let Some(url) = NSURL::URLWithString(&NSString::from_str(&url)) else {
                let _ = reply.try_send(Err(error(format!("invalid settings url: {url}"))));
                return;
            };
            let done = RcBlock::new(move |_: *mut NSRunningApplication, err: *mut NSError| {
                let _ = reply.try_send(completed(err));
            });
            NSWorkspace::sharedWorkspace().openURL_configuration_completionHandler(
                &url,
                &NSWorkspaceOpenConfiguration::configuration(),
                Some(&done),
            );
        })
        .await
    }

    pub async fn set_badge_count(&self, count: u32) -> crate::Result<()> {
        self.call(move |_, mtm, reply| {
            if available!(macos = 13.0) {
                // Unlike the dock tile label, this also clears a badge set
                // by a push.
                let done = RcBlock::new(move |err: *mut NSError| {
                    let _ = reply.try_send(completed(err));
                });
                UNUserNotificationCenter::currentNotificationCenter()
                    .setBadgeCount_withCompletionHandler(count as isize, Some(&done));
            } else {
                let label = (count > 0).then(|| NSString::from_str(&count.to_string()));
                NSApplication::sharedApplication(mtm)
                    .dockTile()
                    .setBadgeLabel(label.as_deref());
                let _ = reply.try_send(Ok(()));
            }
        })
        .await
    }

    pub async fn start_live_activity(&self, _activity: LiveActivity) -> crate::Result<()> {
        Err(Error::Unsupported(LIVE_ACTIVITIES))
    }

    pub async fn update_live_activity(&self, _update: LiveActivityUpdate) -> crate::Result<()> {
        Err(Error::Unsupported(LIVE_ACTIVITIES))
    }

    pub async fn end_live_activity(&self, _end: LiveActivityEnd) -> crate::Result<()> {
        Ok(())
    }

    pub async fn get_live_activities(&self) -> crate::Result<ActiveLiveActivities> {
        Ok(ActiveLiveActivities { ids: Vec::new() })
    }

    pub fn register_listener(
        &self,
        webview: String,
        event: String,
        handler: Channel<Value>,
    ) -> crate::Result<()> {
        self.backend
            .with_events(move |events| events.add_listener(&event, webview, handler))
    }

    /// The page in `webview` is gone (reloaded or closed), and JS never got
    /// to remove its listeners. Events queue until the next page listens.
    pub(crate) fn forget_webview(&self, webview: String) {
        let _ = self
            .backend
            .with_events(move |events| events.forget_webview(&webview));
    }

    pub fn remove_listener(&self, event: String, channel_id: u32) -> crate::Result<()> {
        self.backend
            .with_events(move |events| events.remove_listener(&event, channel_id))
    }
}
