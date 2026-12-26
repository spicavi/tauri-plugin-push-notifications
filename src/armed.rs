//! Which webview armed which events. The native mobile side only knows armed
//! or not, for the whole app.

use std::collections::{HashMap, HashSet};

/// `None` stands for all events, as in `start_notification_events`.
type Event = Option<String>;

#[derive(Default)]
pub struct Armed(HashMap<String, HashSet<Event>>);

impl Armed {
    pub fn add(&mut self, webview: String, event: Event) {
        self.0.entry(webview).or_default().insert(event);
    }

    /// The page in `webview` is gone. Returns what no other page has armed.
    pub fn forget(&mut self, webview: &str) -> Vec<Event> {
        let gone = self.0.remove(webview).unwrap_or_default();
        gone.into_iter()
            .filter(|event| !self.0.values().any(|others| others.contains(event)))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_page_only_disarms_what_no_other_page_listens_to() {
        let event = |name: &str| Some(name.to_owned());
        let mut armed = Armed::default();
        armed.add("main".into(), event("tapped"));
        armed.add("main".into(), event("received"));
        // A second window loads its first page.
        assert!(armed.forget("second").is_empty());

        armed.add("second".into(), event("received"));
        assert_eq!(armed.forget("main"), [event("tapped")]);
        assert_eq!(armed.forget("second"), [event("received")]);
    }
}
