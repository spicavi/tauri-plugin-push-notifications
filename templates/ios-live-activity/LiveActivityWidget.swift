// The Lock Screen and Dynamic Island UI of this app's live activities.
// Restyle the views freely; keep `TauriLiveActivityAttributes` as it is.

import ActivityKit
import SwiftUI
import WidgetKit

/// A copy of the plugin's own declaration, which this target cannot import.
/// ActivityKit pairs the two by type name and passes JSON between them, so
/// renaming the type or changing a field leaves the activity blank.
struct TauriLiveActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var status: String?
        /// 0 to 1.
        var progress: Double?
        /// Epoch milliseconds.
        var endsAtMs: Double?
        var data: [String: String]?
    }

    let id: String
    let title: String
}

@main
struct LiveActivityWidgets: WidgetBundle {
    var body: some Widget {
        LiveActivityWidget()
    }
}

struct LiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TauriLiveActivityAttributes.self) { context in
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(context.attributes.title).font(.headline)
                    Spacer()
                    Countdown(state: context.state).font(.headline)
                }
                Details(state: context.state)
            }
            .padding()
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(context.attributes.title).font(.headline).lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Countdown(state: context.state).font(.headline)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Details(state: context.state)
                }
            } compactLeading: {
                ProgressRing(state: context.state)
            } compactTrailing: {
                Countdown(state: context.state).frame(maxWidth: 56)
            } minimal: {
                ProgressRing(state: context.state)
            }
        }
    }
}

private struct Details: View {
    let state: TauriLiveActivityAttributes.ContentState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let status = state.status {
                Text(status).font(.subheadline).foregroundStyle(.secondary)
            }
            if let progress = state.progress {
                ProgressView(value: min(max(progress, 0), 1))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct ProgressRing: View {
    let state: TauriLiveActivityAttributes.ContentState

    var body: some View {
        if let progress = state.progress {
            ProgressView(value: min(max(progress, 0), 1)).progressViewStyle(.circular)
        } else {
            Image(systemName: "bell.fill")
        }
    }
}

/// Counts down by itself, without updates from the app, and stops at 0:00.
private struct Countdown: View {
    let state: TauriLiveActivityAttributes.ContentState

    var body: some View {
        if let endsAtMs = state.endsAtMs {
            let end = Date(timeIntervalSince1970: endsAtMs / 1000)
            Text(timerInterval: min(.now, end)...end, countsDown: true)
                .monospacedDigit()
                .multilineTextAlignment(.trailing)
        }
    }
}
