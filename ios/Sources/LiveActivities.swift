//
//  LiveActivities.swift
//  tauri-plugin-push-notifications
//
//  ActivityKit backend of the live activity commands. ActivityKit itself is
//  the store: every call looks activities up in `Activity.activities`, which
//  also holds the ones started before an app restart.
//

import ActivityKit
import Foundation

/// The widget extension cannot import this module, so it declares its own
/// copy (templates/ios-live-activity). ActivityKit pairs the two by the
/// unqualified type NAME and moves values between them, and in from APNs, as
/// JSON: keep the name and the Codable shape of both copies identical.
/// Instants are epoch milliseconds because ActivityKit decodes `Date` as
/// seconds since 2001, which senders get wrong.
@available(iOS 16.2, *)
struct TauriLiveActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var status: String?
        var progress: Double?
        var endsAtMs: Double?
        var data: [String: String]?
    }

    let id: String
    let title: String
}

@available(iOS 16.2, *)
struct StartLiveActivityArgs: Decodable {
    let id: String
    let title: String
    let state: TauriLiveActivityAttributes.ContentState
    let enablePush: Bool
}

@available(iOS 16.2, *)
struct UpdateLiveActivityArgs: Decodable {
    let id: String
    let state: TauriLiveActivityAttributes.ContentState
}

@available(iOS 16.2, *)
struct EndLiveActivityArgs: Decodable {
    let id: String
    let state: TauriLiveActivityAttributes.ContentState?
    let dismissAtMs: Double?
}

struct LiveActivityError: LocalizedError {
    let errorDescription: String?
}

/// An actor, so that checking an id and starting it is one step, off the main
/// thread and the ipc queue.
@available(iOS 16.2, *)
actor LiveActivities {
    typealias LiveActivity = Activity<TauriLiveActivityAttributes>

    static let shared = LiveActivities()

    /// ActivityKit ids whose push token is already being observed.
    private var observed: Set<String> = []

    /// Ended activities stay in `Activity.activities` until they leave the
    /// screen, but their id is free again.
    private var live: [LiveActivity] {
        LiveActivity.activities.filter { $0.activityState == .active || $0.activityState == .stale }
    }

    var ids: [String] { live.map(\.attributes.id) }

    func start(_ args: StartLiveActivityArgs) throws {
        guard Bundle.main.object(forInfoDictionaryKey: "NSSupportsLiveActivities") != nil else {
            throw LiveActivityError(
                errorDescription: "NSSupportsLiveActivities is missing from the app's Info.plist")
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            throw LiveActivityError(
                errorDescription: "live activities are disabled for this app or unsupported here")
        }
        guard !ids.contains(args.id) else {
            throw LiveActivityError(errorDescription: "live activity \(args.id) is already live")
        }
        let activity: LiveActivity
        do {
            activity = try LiveActivity.request(
                attributes: TauriLiveActivityAttributes(id: args.id, title: args.title),
                content: ActivityContent(state: args.state, staleDate: nil),
                pushType: args.enablePush ? .token : nil)
        } catch {
            // ActivityKit's localized messages can say nothing at all; its
            // case names do.
            let hint =
                args.enablePush ? " (enablePush needs the aps-environment entitlement)" : ""
            throw LiveActivityError(
                errorDescription: "could not start the live activity\(hint): \(error)")
        }
        if args.enablePush { observePushToken(of: activity) }
    }

    func update(_ args: UpdateLiveActivityArgs) async throws {
        guard let activity = live.first(where: { $0.attributes.id == args.id }) else {
            throw LiveActivityError(errorDescription: "live activity \(args.id) is not live")
        }
        await activity.update(ActivityContent(state: args.state, staleDate: nil))
    }

    func end(_ args: EndLiveActivityArgs) async {
        guard let activity = live.first(where: { $0.attributes.id == args.id }) else { return }
        await activity.end(
            args.state.map { ActivityContent(state: $0, staleDate: nil) },
            dismissalPolicy: args.dismissAtMs.map {
                .after(Date(timeIntervalSince1970: $0 / 1000))
            } ?? .immediate)
    }

    /// Pick up the activities started before an app restart.
    func observePushTokens() {
        live.forEach(observePushToken)
    }

    private func observePushToken(of activity: LiveActivity) {
        guard observed.insert(activity.id).inserted else { return }
        Task {
            // The sequence reports changes; a token issued before this
            // process started is only in `pushToken`.
            var last: Data?
            func emit(_ token: Data) async {
                guard token != last else { return }
                last = token
                let payload = LiveActivityPushTokenPayload(
                    id: activity.attributes.id, token: token.hexString)
                await MainActor.run {
                    PushNotificationsPlugin.shared?.emit(.liveActivityPushToken, payload)
                }
            }
            if let token = activity.pushToken { await emit(token) }
            for await token in activity.pushTokenUpdates { await emit(token) }
        }
    }
}
