//! The Objective-C side: notification center delegate, APNs callbacks on the
//! app delegate, and conversions.

use std::collections::HashMap;

use block2::{DynBlock, RcBlock};
use objc2::{
    define_class, ffi, msg_send,
    rc::Retained,
    runtime::{AnyClass, AnyObject, NSObject, NSObjectProtocol, ProtocolObject, Sel},
    sel, AnyThread, ClassType, DefinedClass, MainThreadMarker,
};
use objc2_app_kit::NSApplication;
use objc2_foundation::{NSBundle, NSData, NSDictionary, NSError, NSNumber, NSString};
use objc2_user_notifications::{
    UNNotification, UNNotificationContent, UNNotificationDefaultActionIdentifier,
    UNNotificationPresentationOptions, UNNotificationResponse, UNPushNotificationTrigger,
    UNUserNotificationCenter, UNUserNotificationCenterDelegate,
};
use serde_json::{json, Value};

use super::state::{RECEIVED, TAPPED};

/// The bundle id, if this process runs from an app bundle.
///
/// `UNUserNotificationCenter` aborts the process when it finds no bundle, and
/// that exception cannot be caught (it is thrown inside a `dispatch_once`).
/// An id alone is not enough: `tauri dev` embeds an Info.plist in the bare
/// binary, so it can have an id without being an app macOS can notify for.
pub fn app_bundle_id() -> Option<String> {
    let bundle = NSBundle::mainBundle();
    if !bundle.bundlePath().to_string().ends_with(".app") {
        return None;
    }
    bundle.bundleIdentifier().map(|id| id.to_string())
}

// Send + Sync: nothing promises which queue the delegate is called on.
type Emit = Box<dyn Fn(&'static str, Value) + Send + Sync>;

define_class!(
    // SAFETY: NSObject has no subclassing requirements, and there is no Drop.
    #[unsafe(super(NSObject))]
    #[ivars = Emit]
    struct Delegate;

    unsafe impl NSObjectProtocol for Delegate {}

    unsafe impl UNUserNotificationCenterDelegate for Delegate {
        /// Called while the app is frontmost. Pushes go to JS and show
        /// nothing, since the app owns its in-app surface; local
        /// notifications keep the system banner.
        #[unsafe(method(userNotificationCenter:willPresentNotification:withCompletionHandler:))]
        fn will_present(
            &self,
            _center: &UNUserNotificationCenter,
            notification: &UNNotification,
            completion: &DynBlock<dyn Fn(UNNotificationPresentationOptions)>,
        ) {
            let request = notification.request();
            let is_push = request
                .trigger()
                .is_some_and(|t| t.isKindOfClass(UNPushNotificationTrigger::class()));
            if is_push {
                (self.ivars())(RECEIVED, payload(&request.content()));
                completion.call((UNNotificationPresentationOptions::empty(),));
            } else {
                completion.call((UNNotificationPresentationOptions::Banner
                    | UNNotificationPresentationOptions::List
                    | UNNotificationPresentationOptions::Sound,));
            }
        }

        /// A tap, including the one that launched the app.
        #[unsafe(method(userNotificationCenter:didReceiveNotificationResponse:withCompletionHandler:))]
        fn did_receive(
            &self,
            _center: &UNUserNotificationCenter,
            response: &UNNotificationResponse,
            completion: &DynBlock<dyn Fn()>,
        ) {
            // SAFETY: a constant string exported by the framework.
            let default_action = unsafe { UNNotificationDefaultActionIdentifier };
            if *response.actionIdentifier() == *default_action {
                let content = response.notification().request().content();
                (self.ivars())(TAPPED, payload(&content));
            }
            completion.call(());
        }
    }
);

/// Become the notification center's delegate for the life of the process.
pub fn install_center_delegate(emit: impl Fn(&'static str, Value) + Send + Sync + 'static) {
    let delegate = Delegate::alloc().set_ivars(Box::new(emit) as Emit);
    // SAFETY: NSObject's `init` has this signature.
    let delegate: Retained<Delegate> = unsafe { msg_send![super(delegate), init] };
    UNUserNotificationCenter::currentNotificationCenter()
        .setDelegate(Some(ProtocolObject::from_ref(&*delegate)));
    // The center only holds it weakly.
    std::mem::forget(delegate);
}

/// APNs answers through `NSApplicationDelegate` methods. tao owns that
/// delegate and does not implement them, so add them to its class.
pub fn install_apns_callbacks(
    mtm: MainThreadMarker,
    on_token: impl Fn(String) + 'static,
    on_failure: impl Fn(String) + 'static,
) {
    let Some(delegate) = NSApplication::sharedApplication(mtm).delegate() else {
        return;
    };
    let delegate: &AnyObject = (*delegate).as_ref();
    let class = delegate.class();
    // SAFETY: both selectors are `- (void)application:(NSApplication *)app
    // did...:(Arg *)arg`, with NSData and NSError as the respective `Arg`.
    unsafe {
        add_callback(
            class,
            sel!(application:didRegisterForRemoteNotificationsWithDeviceToken:),
            move |token: &NSData| {
                on_token(token.to_vec().iter().map(|b| format!("{b:02x}")).collect());
            },
        );
        add_callback(
            class,
            sel!(application:didFailToRegisterForRemoteNotificationsWithError:),
            move |error: &NSError| on_failure(error.localizedDescription().to_string()),
        );
    }
}

/// Run `handler` when `class` receives the two-argument message `selector`.
/// An existing implementation, own or inherited, still runs, first.
///
/// # Safety
/// `selector` must return void and take two objects, the second one an `A`.
unsafe fn add_callback<A: ClassType>(
    class: &AnyClass,
    selector: Sel,
    handler: impl Fn(&A) + 'static,
) {
    type Method = unsafe extern "C-unwind" fn(*mut AnyObject, Sel, *mut AnyObject, *mut AnyObject);

    let original = class.instance_method(selector).map(|m| {
        // SAFETY: the caller vouches for the signature.
        unsafe { std::mem::transmute::<objc2::runtime::Imp, Method>(m.implementation()) }
    });
    let block: RcBlock<dyn Fn(*mut AnyObject, *mut AnyObject, *mut AnyObject)> =
        RcBlock::new(move |this, app, arg: *mut AnyObject| {
            if let Some(original) = original {
                // SAFETY: called exactly as the runtime called us.
                unsafe { original(this, selector, app, arg) };
            }
            // SAFETY: the caller vouches for the type; nil is skipped.
            if let Some(arg) = unsafe { arg.cast::<A>().as_ref() } {
                handler(arg);
            }
        });
    // SAFETY: the runtime copies the block, whose signature (self first, no
    // selector) and type encoding match the method. The class is registered.
    unsafe {
        let imp = ffi::imp_implementationWithBlock(RcBlock::as_ptr(&block).cast());
        ffi::class_replaceMethod(
            (class as *const AnyClass).cast_mut(),
            selector,
            imp,
            c"v@:@@".as_ptr(),
        );
    }
}

/// `{ title?, body?, data }` as JS expects it.
fn payload(content: &UNNotificationContent) -> Value {
    let mut payload = json!({ "data": string_data(&content.userInfo()) });
    for (key, text) in [("title", content.title()), ("body", content.body())] {
        if !text.is_empty() {
            payload[key] = text.to_string().into();
        }
    }
    payload
}

/// The custom key/value bag: everything but `aps`, scalars stringified and
/// nested values skipped.
fn string_data(user_info: &NSDictionary) -> HashMap<String, String> {
    let (keys, values) = user_info.to_vecs();
    keys.iter()
        .zip(&values)
        .filter_map(|(key, value)| {
            let key = key.downcast_ref::<NSString>()?.to_string();
            let value = match value.downcast_ref::<NSString>() {
                Some(string) => string.to_string(),
                None => value.downcast_ref::<NSNumber>()?.stringValue().to_string(),
            };
            (key != "aps").then_some((key, value))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use objc2_foundation::NSArray;

    use super::*;

    #[test]
    fn data_is_flat_strings_without_aps() {
        let nested = NSArray::from_slice(&[&*ns("x")]);
        let info = NSDictionary::<NSString, AnyObject>::from_slices(
            &[
                &*ns("aps"),
                &*ns("url"),
                &*ns("count"),
                &*ns("ratio"),
                &*ns("nested"),
            ],
            &[
                ns("dropped").as_ref(),
                ns("/chat/1").as_ref(),
                NSNumber::new_i32(7).as_ref(),
                NSNumber::new_f64(0.5).as_ref(),
                nested.as_ref(),
            ],
        );
        // SAFETY: only forgets the generics.
        let info: Retained<NSDictionary> = unsafe { Retained::cast_unchecked(info) };
        let expected = [("url", "/chat/1"), ("count", "7"), ("ratio", "0.5")];
        assert_eq!(
            string_data(&info),
            expected.map(|(k, v)| (k.into(), v.into())).into()
        );
    }

    #[test]
    fn a_bare_binary_is_not_bundled() {
        assert_eq!(app_bundle_id(), None);
    }

    fn ns(s: &str) -> Retained<NSString> {
        NSString::from_str(s)
    }
}
