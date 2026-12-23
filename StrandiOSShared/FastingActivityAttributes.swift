#if os(iOS)
import Foundation
import ActivityKit
import AppIntents

/// Live Activity attributes for a running fast (Forge wave 2): the Lock Screen banner and the Dynamic Island while
/// the fasting timer the wearer started counts.
///
/// Its own activity type, like the strap sync's: a different question with a different lifetime (from the start of
/// the fast to its end, hours long). Times are carried as dates and drawn with `Text(timerInterval:)`, which ticks on
/// its own, so a fast needs no pushes while it runs. Every word is localized APP-SIDE, as the sync activity's.
public struct FastingActivityAttributes: ActivityAttributes {
    public struct ContentState: Codable, Hashable {
        /// When the fast started; the elapsed time counts up from here.
        public var startedAt: Date
        public var fastID: String?
        /// When the chosen length is reached; nil for a fast without one.
        public var targetEnd: Date?
        /// "Left", localized app-side; shown before the countdown to `targetEnd`.
        public var leftLabel: String
        /// Labels localized by the app once the target has passed.
        public var reachedLabel: String?
        public var reachedAtLabel: String?

        public init(startedAt: Date, targetEnd: Date?, leftLabel: String, reachedLabel: String?, fastID: String? = nil, reachedAtLabel: String? = nil) {
            self.startedAt = startedAt
            self.fastID = fastID
            self.targetEnd = targetEnd
            self.leftLabel = leftLabel
            self.reachedLabel = reachedLabel
            self.reachedAtLabel = reachedAtLabel
        }
    }

    /// "Fasting", localized app-side.
    public var title: String

    public init(title: String) {
        self.title = title
    }
}
@MainActor
enum FastingActivityActions {
    static var end: ((String) async -> Void)?
}

struct EndFastIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "End now"
    static let isDiscoverable = false

    @Parameter(title: "Fasting") var fastID: String

    init() {}
    init(fastID: String) { self.fastID = fastID }

    @MainActor
    func perform() async throws -> some IntentResult {
        await FastingActivityActions.end?(fastID)
        return .result()
    }
}
#endif
