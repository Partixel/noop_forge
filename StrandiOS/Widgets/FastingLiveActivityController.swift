#if os(iOS)
import ActivityKit
import Foundation
import StrandCore
import WhoopStore

/// Starts, updates and ends the fasting Live Activity (`FastingActivityAttributes`), following the fast the core
/// stores (`FastingTimer`). The wearer starts and stops a fast in the app, in the foreground, which is where iOS lets
/// an app start a Live Activity; a fast that is already running keeps its activity across launches (re-adopted).
///
/// No pushes while the fast runs: the elapsed time and the countdown tick on their own from dates. A push goes out
/// only when the fast changes (its length) or its length was reached while the app was looked at.
@MainActor
final class FastingLiveActivityController {
    static let shared = FastingLiveActivityController()
    nonisolated static let enabledKey = "fasting.ongoingNotification"

    private var activity: Activity<FastingActivityAttributes>?
    private let authInfo = ActivityAuthorizationInfo()

    private init() {}

    /// Brings the activity in line with `running`: started for a fast, updated when its length moved or was
    /// reached, ended when no fast runs.
    func follow(_ running: FastingWindow?, now: Date = Date()) -> Bool {
        // iOS ends an activity on its own after about eight hours; an ended one takes no update, so a long fast
        // follows it with a fresh one instead of holding on to it.
        if let held = activity, !Self.isLive(held) { activity = nil }
        if activity == nil { activity = Activity<FastingActivityAttributes>.activities.first(where: Self.isLive) }
        guard let running, (UserDefaults.standard.object(forKey: Self.enabledKey) as? Bool ?? true) else {
            if let activity { end(activity) }
            dismissEnded()
            return false
        }
        let state = Self.state(running, now: now)
        if let activity {
            // Another fast than the one shown (a restart in between): end the old one and start afresh.
            if activity.content.state.startedAt != state.startedAt {
                end(activity)
            } else {
                if activity.content.state != state {
                    Task { await activity.update(ActivityContent(state: state, staleDate: nil)) }
                }
                return true
            }
        }
        guard authInfo.areActivitiesEnabled else { return false }
        dismissEnded()
        activity = try? Activity.request(attributes: FastingActivityAttributes(title: String(localized: "Fasting")),
                                         content: ActivityContent(state: state, staleDate: nil), pushType: nil)
        return activity != nil
    }

    static func state(_ fast: FastingWindow, now: Date) -> FastingActivityAttributes.ContentState {
        let status = FastingTimer.status(fast, now: Int(now.timeIntervalSince1970))
        let end = status.targetEndTs.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        let reachedAt = status.targetReached ? end.map {
            $0.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale))
        } : nil
        return .init(startedAt: Date(timeIntervalSince1970: TimeInterval(fast.startTs)),
                     targetEnd: end, leftLabel: String(localized: "Left"),
                     reachedLabel: status.targetReached ? String(localized: "Target fast time reached") : nil,
                     fastID: fast.id,
                     reachedAtLabel: reachedAt.map { String(localized: "Reached at \($0)") })
    }

    /// Whether the activity still takes updates: running, or past its stale date but not ended.
    private static func isLive(_ activity: Activity<FastingActivityAttributes>) -> Bool {
        switch activity.activityState {
        case .active, .stale: true
        default: false
        }
    }

    /// An ended card iOS still shows on the Lock Screen goes: beside a fresh one, or once the fast is over.
    private func dismissEnded() {
        for ended in Activity<FastingActivityAttributes>.activities where !Self.isLive(ended) {
            Task { await ended.end(nil, dismissalPolicy: .immediate) }
        }
    }

    private func end(_ activity: Activity<FastingActivityAttributes>) {
        let last = activity.content.state
        Task { await activity.end(ActivityContent(state: last, staleDate: nil), dismissalPolicy: .immediate) }
        self.activity = nil
    }
}
#endif
