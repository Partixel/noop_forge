import Foundation
import WhoopStore

/// The fasting timer (Forge wave 2, 2026-12-18): a plain clock the wearer starts and stops. No streaks, no badges, no
/// phases and nothing said about what a fast does to the body; it counts the time and, when the wearer picked a
/// length, the time left. One rule for both phones: the iPhone calls it directly, Android through `fasting.*`.
///
/// By default a meal prompts once per fast. Automatic starts and stops require explicit opt-in.
public enum FastingTimer {
    /// The lengths offered, in hours. Plain choices: none is recommended over another.
    public static func targetHours(defaultMinutes: Int) -> [Int] {
        let choices = [12, 14, 16, 18, 20, 24]
        let hours = defaultMinutes / 60
        return choices.contains(hours) ? choices : (choices + [hours]).sorted()
    }

    /// A fast stopped within this many seconds of its start was a slip of the finger and is not kept.
    public static let minimumSeconds = 60

    /// A meal logged up to this long after "now" still counts as eaten now (a clock a little ahead on the entry).
    static let mealSlackSeconds = 300

    /// Where a running fast stands at `now`.
    public struct Status: Equatable, Codable, Sendable {
        public let id: String
        public let startTs: Int
        public let targetMinutes: Int?
        public let elapsedSeconds: Int
        /// The moment the chosen length is reached; nil without a length.
        public let targetEndTs: Int?
        /// Time left to the chosen length, 0 once reached; nil without a length.
        public let remainingSeconds: Int?
        public let targetReached: Bool
        /// "16 h 05", for the elapsed time.
        public let elapsedText: String
        /// "3 h 55" left, nil without a length or once reached.
        public let remainingText: String?
    }

    public static func status(_ fast: FastingWindow, now: Int) -> Status {
        let elapsed = max(0, now - fast.startTs)
        let targetEnd = fast.targetMinutes.map { fast.startTs + $0 * 60 }
        let remaining = targetEnd.map { max(0, $0 - now) }
        let reached = remaining == 0
        return Status(id: fast.id, startTs: fast.startTs, targetMinutes: fast.targetMinutes, elapsedSeconds: elapsed,
                      targetEndTs: targetEnd, remainingSeconds: remaining, targetReached: reached,
                      elapsedText: durationText(seconds: elapsed),
                      remainingText: remaining.flatMap { $0 > 0 ? durationText(seconds: $0) : nil })
    }

    /// A length as hours and two-digit minutes, "16 h 05". The same figure on both phones and in the timeline.
    public static func durationText(seconds: Int) -> String {
        let total = max(0, seconds) / 60
        return "\(total / 60) h " + String(format: "%02d", total % 60)
    }

    /// One ended fast as the day's timeline shows it: "Fasted 16 h 10", at the moment it ended.
    public struct Line: Equatable, Codable, Sendable, Identifiable {
        public let id: String
        public let startTs: Int
        public let endTs: Int
        public let seconds: Int
        /// "16 h 10".
        public let durationText: String
    }

    /// The timeline line for `fast`; nil while it runs.
    public static func line(_ fast: FastingWindow) -> Line? {
        guard let end = fast.endTs else { return nil }
        let seconds = max(0, end - fast.startTs)
        return Line(id: fast.id, startTs: fast.startTs, endTs: end, seconds: seconds,
                    durationText: durationText(seconds: seconds))
    }

    // MARK: - Starting and stopping

    public struct Reminder: Codable, Equatable, Sendable {
        public let start: Bool
        public let event: Int
        public let fire: Int
    }

    /// Keep the end reminder scheduled even if the phone sleeps through an automatic start.
    public static func reminders(running: FastingWindow?, due: Int?, next: Int?, targetMinutes: Int,
                                 startLead: Int?, endLead: Int?, now: Int) -> [Reminder] {
        var result: [Reminder] = []
        func add(start: Bool, event: Int?, lead: Int?) {
            guard let event, let lead, lead >= 0 else { return }
            // The delivery worker may run just after the event when there is no advance notice.
            guard event > now || (lead == 0 && now - event <= 30) else { return }
            let fire = event - lead * 60
            if !start, let due, fire <= due { return }
            result.append(Reminder(start: start, event: event, fire: fire))
        }
        if let running {
            add(start: false, event: running.targetMinutes.map { running.startTs + $0 * 60 }, lead: endLead)
        } else {
            add(start: true, event: due ?? next, lead: startLead)
            add(start: false, event: due.map { $0 + targetMinutes * 60 }, lead: endLead)
        }
        return result
    }

    /// Both phones resolve scheduled starts before reading the timer and its meal prompt.
    public static func state(store: WhoopStore, now: Int, startLead: Int? = nil, endLead: Int? = nil,
                             bedtime: () async -> Int? = { nil }) async throws
        -> (running: FastingWindow?, due: Int?, transitionAt: Int?, lastTargetEnd: Int?, targetMinutes: Int,
            reminder: Int?, asksToEnd: Bool, alerts: [Reminder]) {
        let (running, settings, due) = try await resolve(store: store, now: now, bedtime: bedtime)
        let latest = running == nil ? try await store.latestFast() : nil
        let lastTargetEnd = latest.flatMap { fast in
            fast.targetMinutes.flatMap { fast.endTs == fast.startTs + $0 * 60 ? fast.endTs : nil }
        }
        let reminder = latest?.endTs.map { $0 + (24 - settings.targetHours) * 3600 }
        let transitionAt = running.flatMap { fast in
            fast.targetMinutes.map { fast.startTs + $0 * 60 }.flatMap { $0 > now ? $0 : nil }
        } ?? due
        var alerts = reminders(running: running, due: due, next: reminder, targetMinutes: settings.targetMinutes,
                               startLead: startLead, endLead: endLead, now: now)
        // A zero-minute reminder worker can arrive just after the timer closes the fast.
        if settings.autoEnd, endLead == 0, let end = lastTargetEnd, (0...30).contains(now - end) {
            alerts.removeAll { !$0.start }
            alerts.append(Reminder(start: false, event: end, fire: end))
        }
        return (running, due, transitionAt, lastTargetEnd, settings.targetMinutes, reminder,
                running?.mealAt != nil && running?.endAsked == false, alerts)
    }

    /// Starts a fast at `now` aiming for `targetMinutes` (nil: no length). A fast that already runs is returned as
    /// it is: there is one clock, never two.
    @discardableResult
    public static func start(store: WhoopStore, now: Int, targetMinutes: Int?) async throws -> FastingWindow {
        let fast = FastingWindow(startTs: now, targetMinutes: targetMinutes.flatMap { $0 > 0 ? $0 : nil },
                                 createdTs: now)
        return try await store.beginFast(fast) ?? fast
    }

    /// Changes the length of the running fast. Nil when no fast runs.
    @discardableResult
    public static func setTarget(store: WhoopStore, minutes: Int?) async throws -> FastingWindow? {
        guard var running = try await store.runningFast() else { return nil }
        running.targetMinutes = minutes.flatMap { $0 > 0 ? $0 : nil }
        try await store.saveFastingWindow(running)
        return running
    }

    /// How stopping went.
    public enum StopOutcome: Equatable, Sendable {
        /// The fast is kept, with its end.
        case kept(FastingWindow)
        /// Stopped within `minimumSeconds` of its start: removed, as if it never began.
        case dropped
        /// No fast ran.
        case none
    }

    /// Ends the running fast at `at` (never before its start).
    @discardableResult
    public static func stop(store: WhoopStore, at: Int, expectedID: String? = nil) async throws -> StopOutcome {
        guard let running = try await store.runningFast(), expectedID == nil || running.id == expectedID else { return .none }
        return try await finish(running, store: store, at: at)
    }

    private static func finish(_ fast: FastingWindow, store: WhoopStore, at: Int) async throws -> StopOutcome {
        var running = fast
        let end = max(at, running.startTs)
        guard end - running.startTs >= minimumSeconds else {
            try await store.deleteFastingWindow(id: running.id)
            return .dropped
        }
        running.endTs = end
        running.mealAt = nil
        try await store.saveFastingWindow(running)
        return .kept(running)
    }

    // MARK: - A meal during a fast

    public struct Automation: Codable, Equatable, Sendable {
        public var targetHours = 16
        public var targetMinutes: Int { targetHours * 60 }
        public var afterDinner = false
        public var delayMinutes = 15
        public var beforeBed = false
        public var leadMinutes = 240
        public var endWithFood = false
        public var autoEnd = true

        public init() {}

        fileprivate init(_ values: [String: Double]) {
            if let hours = values["fasting.targetHours"], (1...24).contains(hours) { targetHours = Int(hours) }
            afterDinner = values["fasting.afterDinner"] == 1
            beforeBed = values["fasting.beforeBed"] == 1
            if let lead = values["fasting.lead"] { leadMinutes = Int(lead) }
            endWithFood = values["fasting.endWithFood"] == 1
            autoEnd = values["fasting.autoEnd"] != 0
            if let delay = values["fasting.delay"] { delayMinutes = Int(delay) }
        }
    }

    public static func automation(store: WhoopStore) async throws -> Automation {
        Automation(try await store.fastingSettings())
    }

    public static func configure(_ settings: Automation, store: WhoopStore) async throws {
        let values = try await store.fastingSettings()
        let previous = Automation(values)
        let delay = min(720, max(0, settings.delayMinutes)) / 5 * 5
        var changes: [String: Double] = ["fasting.delay": Double(delay),
                                         "fasting.afterDinner": settings.afterDinner ? 1 : 0,
                                         "fasting.endWithFood": settings.endWithFood ? 1 : 0,
                                         "fasting.autoEnd": settings.autoEnd ? 1 : 0]
        let lead = min(720, max(15, settings.leadMinutes)) / 15 * 15
        changes["fasting.beforeBed"] = settings.beforeBed ? 1 : 0
        changes["fasting.lead"] = Double(lead)
        if !settings.beforeBed || lead != previous.leadMinutes { changes["fasting.bedDue"] = 0 }
        changes["fasting.targetHours"] = Double(min(24, max(1, settings.targetHours)))
        if let due = values["fasting.due"], due > 0 {
            let revised = due + Double((delay - previous.delayMinutes) * 60)
            changes["fasting.due"] = settings.afterDinner ? revised : 0
        }
        try await store.setFastingSettings(changes)
    }

    /// A suspended app may refresh late. Count from the scheduled start, never from the refresh.
    @discardableResult
    public static func refresh(store: WhoopStore, now: Int,
                               bedtime: () async -> Int? = { nil }) async throws -> Int? {
        try await resolve(store: store, now: now, bedtime: bedtime).due
    }

    private static func resolve(store: WhoopStore, now: Int, bedtime: () async -> Int? = { nil }) async throws
        -> (running: FastingWindow?, settings: Automation, due: Int?) {
        let values = try await store.fastingSettings()
        let settings = Automation(values)
        if let running = try await store.runningFast(),
           let active = try await resolveTarget(running, autoEnd: settings.autoEnd, store: store, now: now) {
            return (active, settings, nil)
        }
        var bed = settings.beforeBed ? Int(values["fasting.bedDue"] ?? 0) : 0
        if settings.beforeBed, bed == 0,
           let minute = await bedtime(),
           let next = bedtimeStart(now: now, minute: minute, lead: settings.leadMinutes) {
            bed = next
            try await store.setCoreSetting("fasting.bedDue", Double(next))
        }
        let dinner = settings.afterDinner ? Int(values["fasting.due"] ?? 0) : 0
        for due in [dinner, bed].sorted() where due > 0 {
            guard due <= now else { return (nil, settings, due) }
            if due != bed, try await !hasDinner(store: store, saved: dinner - settings.delayMinutes * 60) {
                try await store.setCoreSetting("fasting.due", 0)
                continue
            }
            let fast = FastingWindow(startTs: due, targetMinutes: settings.targetMinutes, createdTs: now)
            let started = try await store.beginFast(fast, scheduled: due, bedtime: due == bed)
            if let started {
                let active = try await resolveTarget(started, autoEnd: settings.autoEnd, store: store, now: now)
                if let active { return (active, settings, nil) }
                return try await resolve(store: store, now: now, bedtime: bedtime)
            }
            return (try await store.runningFast(), settings, nil)
        }
        return (nil, settings, nil)
    }

    private static func resolveTarget(_ fast: FastingWindow, autoEnd: Bool, store: WhoopStore,
                                      now: Int) async throws -> FastingWindow? {
        guard autoEnd, let target = fast.targetMinutes, target > 0, fast.startTs + target * 60 <= now else {
            return fast
        }
        try await store.finishFastAtTarget(now: now)
        return try await store.runningFast()
    }

    static func bedtimeStart(now: Int, minute: Int, lead: Int, calendar: Calendar = .current) -> Int? {
        let offset = TimeInterval(lead * 60)
        let after = Date(timeIntervalSince1970: TimeInterval(now) + offset)
        let clock = DateComponents(hour: minute / 60, minute: minute % 60, second: 0)
        return calendar.nextDate(after: after, matching: clock, matchingPolicy: .nextTime)
            .map { Int($0.timeIntervalSince1970 - offset) }
    }

    private static func hasDinner(store: WhoopStore, saved: Int) async throws -> Bool {
        let day = FoodLog.day(of: Date(timeIntervalSince1970: TimeInterval(saved)))
        let entries = try await store.foodLogEntries(from: day, to: day)
        return FoodLog.meals(entries).contains { $0.kind == .dinner }
    }

    static func foodLogged(store: WhoopStore, entries: [FoodLogEntry], now: Int) async throws {
        let (running, settings, _) = try await resolve(store: store, now: now)
        if let running {
            let times = entries.map(\.loggedAt)
            guard let first = mealTime(times, during: running, now: now) else { return }
            if settings.endWithFood {
                _ = try await finish(running, store: store, at: first)
            } else {
                try await recordMeal(first, during: running, store: store)
                return
            }
        }
        guard settings.afterDinner else { return }
        let day = FoodLog.day(of: Date(timeIntervalSince1970: TimeInterval(now)))
        guard let latestFood = entries.lazy.filter({ $0.day == day && $0.loggedAt <= now + mealSlackSeconds })
            .map(\.loggedAt).max() else { return }
        let meals = FoodLog.meals(try await store.foodLogEntries(from: day, to: day))
        guard meals.contains(where: { $0.kind == .dinner && $0.start.timeIntervalSince1970 <= Double(latestFood) })
        else { return }
        let delay = settings.delayMinutes
        try await store.setCoreSetting("fasting.due", Double(now + delay * 60))
        if delay == 0 { try await refresh(store: store, now: now) }
    }

    private static func mealTime(_ times: [Int], during fast: FastingWindow, now: Int) -> Int? {
        times.filter { $0 >= fast.startTs && $0 <= now + mealSlackSeconds }.min().map { min($0, now) }
    }

    /// Called after meals were saved (`FoodLog.save`): the first one eaten during a running fast whose question was
    /// not asked yet is kept, so the next screen asks once whether it ended the fast. A meal from before the fast
    /// started, or a fast already asked about, changes nothing.
    public static func noteMeal(store: WhoopStore, loggedAt: [Int], now: Int) async {
        guard let running = try? await store.runningFast() else { return }
        guard let first = mealTime(loggedAt, during: running, now: now) else { return }
        try? await recordMeal(first, during: running, store: store)
    }

    private static func recordMeal(_ first: Int, during running: FastingWindow, store: WhoopStore) async throws {
        guard !running.endAsked, running.mealAt == nil else { return }
        var next = running
        next.mealAt = first
        try await store.saveFastingWindow(next)
    }

    /// The running fast whose meal question waits to be asked, if any.
    public static func pendingQuestion(store: WhoopStore) async -> FastingWindow? {
        guard let running = try? await store.runningFast(), !running.endAsked, running.mealAt != nil else { return nil }
        return running
    }

    /// The wearer's answer: `endFast` ends the fast when the meal was eaten; either way the fast is not asked again.
    @discardableResult
    public static func answer(store: WhoopStore, endFast: Bool, now: Int) async throws -> StopOutcome {
        guard var running = try await store.runningFast() else { return .none }
        running.endAsked = true
        if endFast { return try await finish(running, store: store, at: min(running.mealAt ?? now, now)) }
        running.mealAt = nil
        try await store.saveFastingWindow(running)
        return .kept(running)
    }

    // MARK: - Reading back

    /// Match the timeline's local dates for both endpoints, including ends before the food day rolls over.
    public static func history(store: WhoopStore, day: String) async throws -> [Line] {
        let calendar = Calendar.current
        guard let date = StoreReader.localDay(fromKey: day),
              let bounds = calendar.dateInterval(of: .day, for: date) else { return [] }
        let (from, until) = (bounds.start, bounds.end)
        return try await store.endedFasts(from: Int(from.timeIntervalSince1970), to: Int(until.timeIntervalSince1970) - 1, includeStarts: true)
            .compactMap(line)
    }

    public static func edit(store: WhoopStore, id: String, start: Int, end: Int?, now: Int) async throws -> Bool {
        guard start > 0, start <= now else { return false }
        guard let end else { return try await store.editRunningFastStart(id: id, start: start, now: now) }
        guard end <= now, end - start >= minimumSeconds else { return false }
        return try await store.editEndedFast(id: id, start: start, end: end)
    }

    /// Fasts that ended in the last `days` days up to `now`, newest first.
    public static func ended(store: WhoopStore, now: Int, days: Int) async -> [FastingWindow] {
        (try? await store.endedFasts(from: now - max(1, days) * 86_400, to: now)) ?? []
    }

    /// Removes a fast; the undo bar calls this once it has gone. True when it was removed.
    public static func delete(store: WhoopStore, id: String) async -> Bool {
        (try? await store.deleteFastingWindow(id: id)) ?? false
    }
}
