//! Event queues and pending push registrations. Plain data, no AppKit: the
//! backend only touches it on the main thread, which is what orders events.

use std::collections::HashMap;

use serde_json::Value;
use tauri::{async_runtime::Sender, ipc::Channel};

use super::error;
use crate::models::PushRegistration;

pub const RECEIVED: &str = "notificationReceived";
pub const TAPPED: &str = "notificationTapped";
pub const TOKEN_REFRESHED: &str = "pushTokenRefreshed";

/// Where a command awaits its answer. Capacity 1 and `try_send`: the first
/// answer wins, later ones are dropped.
pub type Reply<T> = Sender<crate::Result<T>>;

#[derive(Default)]
struct Event {
    armed: bool,
    /// With the label of the webview each belongs to.
    listeners: Vec<(String, Channel<Value>)>,
    queue: Vec<Value>,
}

impl Event {
    /// Deliver only when armed AND somebody listens. So after the last
    /// listener is removed events queue again, for the next listener.
    fn flush(&mut self) {
        if !self.armed || self.listeners.is_empty() {
            return;
        }
        for payload in self.queue.drain(..) {
            for (_, listener) in &self.listeners {
                let _ = listener.send(payload.clone());
            }
        }
    }
}

/// Listeners, armed flag and queue of each event.
#[derive(Default)]
pub struct Events(HashMap<String, Event>);

impl Events {
    fn event(&mut self, name: &str) -> &mut Event {
        self.0.entry(name.to_owned()).or_default()
    }

    pub fn emit(&mut self, name: &str, payload: Value) {
        let event = self.event(name);
        event.queue.push(payload);
        event.flush();
    }

    /// `None` arms every event this backend emits.
    pub fn arm(&mut self, name: Option<&str>) {
        let all = [RECEIVED, TAPPED, TOKEN_REFRESHED];
        for name in name.as_ref().map_or(&all[..], std::slice::from_ref) {
            let event = self.event(name);
            event.armed = true;
            event.flush();
        }
    }

    pub fn add_listener(&mut self, name: &str, webview: String, listener: Channel<Value>) {
        let event = self.event(name);
        event.listeners.push((webview, listener));
        event.flush();
    }

    pub fn remove_listener(&mut self, name: &str, channel_id: u32) {
        self.event(name)
            .listeners
            .retain(|(_, l)| l.id() != channel_id);
    }

    pub fn forget_webview(&mut self, webview: &str) {
        for event in self.0.values_mut() {
            event.listeners.retain(|(label, _)| label != webview);
        }
    }
}

/// `register_for_push` calls awaiting APNs, and the last token it gave us.
#[derive(Default)]
pub struct Registrations {
    waiting: Vec<Reply<PushRegistration>>,
    last_token: Option<String>,
}

impl Registrations {
    pub fn wait(&mut self, reply: Reply<PushRegistration>) {
        self.waiting.push(reply);
    }

    /// Answers everyone waiting. Returns whether the token is news nobody
    /// was waiting for, i.e. a refresh to emit.
    pub fn received(&mut self, token: &str) -> bool {
        let mut answered = false;
        for reply in self.waiting.drain(..) {
            let registration = PushRegistration {
                token: token.to_owned(),
            };
            answered |= reply.try_send(Ok(registration)).is_ok();
        }
        let changed = self.last_token.as_deref() != Some(token);
        self.last_token = Some(token.to_owned());
        changed && !answered
    }

    pub fn failed(&mut self, message: &str) {
        for reply in self.waiting.drain(..) {
            let _ = reply.try_send(Err(error(message)));
        }
    }

    /// Give up on one call, if it is still unanswered.
    pub fn expire(&mut self, reply: &Reply<PushRegistration>) {
        self.waiting.retain(|r| !r.same_channel(reply));
        let _ = reply.try_send(Err(error("push registration timed out waiting for APNs")));
    }
}

#[cfg(test)]
mod tests {
    use std::sync::{Arc, Mutex};

    use serde_json::json;
    use tauri::{async_runtime::channel, ipc::InvokeResponseBody};

    use super::*;

    type Log = Arc<Mutex<Vec<String>>>;

    fn listener() -> (Channel<Value>, Log) {
        let log = Log::default();
        let sink = log.clone();
        let channel = Channel::new(move |body| {
            if let InvokeResponseBody::Json(json) = body {
                sink.lock().unwrap().push(json);
            }
            Ok(())
        });
        (channel, log)
    }

    fn drain(log: &Log) -> Vec<String> {
        std::mem::take(&mut log.lock().unwrap())
    }

    #[test]
    fn arming_replays_only_that_event_in_order() {
        let mut events = Events::default();
        events.emit(TAPPED, json!(1));
        events.emit(TAPPED, json!(2));
        events.emit(RECEIVED, json!(3));
        let (tapped, tapped_log) = listener();
        let (received, received_log) = listener();
        events.add_listener(TAPPED, "main".into(), tapped);
        events.add_listener(RECEIVED, "main".into(), received);
        assert!(drain(&tapped_log).is_empty());

        events.arm(Some(TAPPED));
        events.emit(TAPPED, json!(4));
        events.arm(Some(TAPPED));
        assert_eq!(drain(&tapped_log), ["1", "2", "4"]);
        assert!(drain(&received_log).is_empty());

        events.arm(None);
        assert_eq!(drain(&received_log), ["3"]);
        assert!(drain(&tapped_log).is_empty());
    }

    #[test]
    fn arming_all_keeps_events_nobody_listens_to_yet() {
        let mut events = Events::default();
        events.emit(TAPPED, json!(1));
        events.arm(None);
        let (tapped, log) = listener();
        events.add_listener(TAPPED, "main".into(), tapped);
        assert_eq!(drain(&log), ["1"]);
    }

    #[test]
    fn events_queue_again_after_the_last_listener_is_removed() {
        let mut events = Events::default();
        let (first, first_log) = listener();
        let (second, second_log) = listener();
        let first_id = first.id();
        events.add_listener(TAPPED, "main".into(), first);
        events.arm(Some(TAPPED));
        events.remove_listener(TAPPED, first_id);
        events.emit(TAPPED, json!(1));
        events.add_listener(TAPPED, "main".into(), second);
        assert!(drain(&first_log).is_empty());
        assert_eq!(drain(&second_log), ["1"]);
    }

    #[test]
    fn a_reloaded_page_gets_what_arrived_while_it_loaded() {
        let mut events = Events::default();
        let (old, old_log) = listener();
        let (other, other_log) = listener();
        let (new, new_log) = listener();
        events.arm(None);
        events.add_listener(TAPPED, "main".into(), old);
        events.add_listener(RECEIVED, "other".into(), other);
        events.forget_webview("main");
        events.emit(TAPPED, json!(1));
        events.emit(RECEIVED, json!(2));
        events.add_listener(TAPPED, "main".into(), new);
        assert!(drain(&old_log).is_empty());
        assert_eq!(drain(&new_log), ["1"]);
        assert_eq!(drain(&other_log), ["2"]);
    }

    #[test]
    fn a_token_answers_waiting_calls_or_is_a_refresh() {
        let mut registrations = Registrations::default();
        let (tx, mut rx) = channel(1);
        registrations.wait(tx);
        assert!(!registrations.received("a"));
        assert_eq!(rx.try_recv().unwrap().unwrap().token, "a");

        assert!(!registrations.received("a"));
        assert!(registrations.received("b"));
        assert!(!registrations.received("b"));
    }

    #[test]
    fn failures_and_timeouts_reject_and_a_late_token_is_a_refresh() {
        let mut registrations = Registrations::default();
        let (failed, mut failed_rx) = channel(1);
        registrations.wait(failed);
        registrations.failed("no entitlement");
        assert!(failed_rx.try_recv().unwrap().is_err());

        let (expired, mut expired_rx) = channel(1);
        registrations.wait(expired.clone());
        registrations.expire(&expired);
        assert!(expired_rx.try_recv().unwrap().is_err());
        assert!(registrations.received("late"));

        // An answered call is not overwritten by its timeout.
        let (answered, mut answered_rx) = channel(1);
        registrations.wait(answered.clone());
        registrations.received("late");
        registrations.expire(&answered);
        assert!(answered_rx.try_recv().unwrap().is_ok());
    }
}
