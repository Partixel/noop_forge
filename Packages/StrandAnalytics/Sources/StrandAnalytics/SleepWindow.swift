import Foundation

// SleepWindow.swift — the wearer's usual bedtime and wake time, one source for every reader (training plan phase 3,
// §9.3 Paket 7, Q64, Q65 and Q76): the evening food reminder, the quiet hours and the notification policy.
//
// Measured first: the median bedtime and wake time of the main nights of the last two weeks (`UsualSleepWindow`, the
// window the energy model already prices awake still time against). Without three such nights, the wake time the
// alarm settings know minus the sleep need; without that, 23:00 to 07:00. Read when asked, never stored: a stored
// window would be a second fact that can disagree with the nights.

public struct SleepWindow: Equatable, Sendable, Codable {

    public enum Source: String, Equatable, Sendable, Codable {
        /// From the wearer's own main nights.
        case measured
        /// From the alarm's wake time and the sleep need.
        case alarm
        /// Neither: 23:00 to 07:00.
        case standard
    }

    /// Minutes after local midnight.
    public let bedtimeMinute: Int
    public let wakeMinute: Int
    public let source: Source

    public init(bedtimeMinute: Int, wakeMinute: Int, source: Source) {
        self.bedtimeMinute = Self.wrap(bedtimeMinute)
        self.wakeMinute = Self.wrap(wakeMinute)
        self.source = source
    }

    public static let standard = SleepWindow(bedtimeMinute: 23 * 60, wakeMinute: 7 * 60, source: .standard)

    /// The quiet stretch before bedtime in which no training prompt and no food reminder goes out (Q64).
    public static let windDownMinutes = 120

    /// The window on the instant `now`: the main nights that ended by then (start and end, Unix seconds), else the
    /// alarm's wake time minus the sleep need, else the standard window.
    public static func resolve(nights: [(start: Int, end: Int)], now: Int,
                               alarmWakeMinute: Int? = nil, sleepNeedMinutes: Int? = nil,
                               calendar: Calendar = .current, zoneAt: ((Int) -> TimeZone)? = nil) -> SleepWindow {
        if let usual = UsualSleepWindow.measured(nights: nights, endingBy: now, calendar: calendar, zoneAt: zoneAt) {
            return SleepWindow(bedtimeMinute: usual.startMinute, wakeMinute: usual.endMinute, source: .measured)
        }
        if let wake = alarmWakeMinute {
            let need = max(4 * 60, min(sleepNeedMinutes ?? 8 * 60, 12 * 60))
            return SleepWindow(bedtimeMinute: wake - need, wakeMinute: wake, source: .alarm)
        }
        return standard
    }

    /// Whether `minute` (after local midnight) lies inside the sleep window.
    public func contains(minute: Int) -> Bool {
        Self.window(contains: Self.wrap(minute), start: bedtimeMinute, end: wakeMinute)
    }

    /// Whether `minute` lies in the `windDownMinutes` before bedtime.
    public func isWindingDown(minute: Int, windDown: Int = SleepWindow.windDownMinutes) -> Bool {
        Self.window(contains: Self.wrap(minute), start: bedtimeMinute - windDown, end: bedtimeMinute)
    }

    /// Whether `minute` lies in the wind-down or the sleep window: the hours a prompt must not reach.
    public func isRestTime(minute: Int) -> Bool {
        isWindingDown(minute: minute) || contains(minute: minute)
    }

    /// The minute of the day a held message goes: half an hour after waking.
    public var morningMinute: Int { min(wakeMinute + 30, 23 * 60) }

    /// Clock-face containment: `start == end` is empty, `start > end` spans midnight.
    public static func window(contains minute: Int, start: Int, end: Int) -> Bool {
        let s = wrap(start), e = wrap(end), m = wrap(minute)
        if s == e { return false }
        return s < e ? (m >= s && m < e) : (m >= s || m < e)
    }

    static func wrap(_ minute: Int) -> Int { ((minute % 1_440) + 1_440) % 1_440 }
}

// MARK: - Quiet hours

/// The quiet hours every notifier reads (Q65, Q76): the wearer's own switch, at the sleep window's times unless they
/// set their own. One resolver so the alerts, the strap's buzzes and the training prompts cannot keep different
/// nights.
public enum QuietHours {

    /// Where the times come from. Stored as a string under `timesKey`.
    public enum Times: String, Equatable, Sendable, Codable {
        /// The sleep window's bedtime to wake time.
        case sleep
        /// The start and end the wearer set.
        case custom
    }

    /// The existing switch and times (`NotificationSettingsStore`, Android `NotifPrefs`).
    public static let enabledKey = "notif.quietHoursEnabled"
    public static let startKey = "notif.quietStartMinutes"
    public static let endKey = "notif.quietEndMinutes"
    /// New in phase 3: "sleep" or "custom".
    public static let timesKey = "notif.quietTimes"

    public static let defaultStartMinute = 22 * 60
    public static let defaultEndMinute = 7 * 60

    /// Wrist alerts and NOOP's own notices only (PR #124): minutes the quiet hours start before bedtime, whether they
    /// end when the strap saw the wearer awake, and how long after the usual wake time they last at most then. Each
    /// applies to the sleep window's times only; the wearer's own times are kept as set.
    public static let leadKey = "notif.quietBedtimeLead"
    public static let endWhenAwakeKey = "notif.quietEndWhenAwake"
    public static let wakeExtensionKey = "notif.quietWakeExtension"
    /// Facts the hosts record, as unix seconds: the smart alarm fired inside the quiet hours; the strap's data showed
    /// the wearer awake (`confirmedWake`).
    public static let alarmWakeKey = "notif.quietAlarmWakeSec"
    public static let confirmedWakeKey = "notif.quietConfirmedWakeSec"

    /// The lead and the wake limit move in five-minute steps up to four hours.
    public static let stepMinutes = 5
    public static let maxLeadMinutes = 240
    public static let maxWakeExtensionMinutes = 240
    public static let defaultWakeExtensionMinutes = 60
    /// How long the strap must keep seeing a pulse after the night's end before the wearer counts as awake.
    public static let wakeConfirmSeconds = 600

    public struct Settings: Equatable, Sendable {
        public var enabled: Bool
        public var times: Times
        public var startMinute: Int
        public var endMinute: Int
        /// Minutes before bedtime (sleep times only), in `stepMinutes`, at most `maxLeadMinutes`.
        public var leadMinutes: Int
        /// End at the confirmed wake instead of the usual wake time (sleep times only).
        public var endWhenAwake: Bool
        /// With `endWhenAwake`: the latest end, this long after the usual wake time.
        public var wakeExtensionMinutes: Int

        public init(enabled: Bool, times: Times, startMinute: Int = QuietHours.defaultStartMinute,
                    endMinute: Int = QuietHours.defaultEndMinute, leadMinutes: Int = 0, endWhenAwake: Bool = false,
                    wakeExtensionMinutes: Int = QuietHours.defaultWakeExtensionMinutes) {
            self.enabled = enabled
            self.times = times
            self.startMinute = startMinute
            self.endMinute = endMinute
            self.leadMinutes = QuietHours.steps(leadMinutes, max: QuietHours.maxLeadMinutes)
            self.endWhenAwake = endWhenAwake
            self.wakeExtensionMinutes = QuietHours.steps(wakeExtensionMinutes, max: QuietHours.maxWakeExtensionMinutes)
        }
    }

    /// A stored lead or limit, clamped to 0...max and rounded down to `stepMinutes`.
    public static func steps(_ minutes: Int, max limit: Int) -> Int {
        min(max(minutes, 0), limit) / stepMinutes * stepMinutes
    }

    /// Where the times come from when `timesKey` holds `stored`: the stored choice, else the wearer's own times when
    /// they set a start or end before this choice existed (never overwrite a choice made), else the sleep window.
    public static func times(stored: String?, customTimesSet: Bool) -> Times {
        if let stored, let times = Times(rawValue: stored) { return times }
        return customTimesSet ? .custom : .sleep
    }

    /// The window in force, nil while quiet hours are off.
    public static func window(_ settings: Settings, sleep: SleepWindow) -> (start: Int, end: Int)? {
        guard settings.enabled else { return nil }
        switch settings.times {
        case .sleep: return (sleep.bedtimeMinute, sleep.wakeMinute)
        case .custom: return (SleepWindow.wrap(settings.startMinute), SleepWindow.wrap(settings.endMinute))
        }
    }

    /// Whether `minute` falls in the quiet hours.
    public static func isQuiet(minute: Int, settings: Settings, sleep: SleepWindow) -> Bool {
        guard let window = window(settings, sleep: sleep) else { return false }
        return SleepWindow.window(contains: minute, start: window.start, end: window.end)
    }

    // MARK: Alerts (PR #124)

    /// What the hosts know happened tonight, as unix seconds: the smart alarm fired inside the quiet hours, and the
    /// strap's data showed the wearer awake.
    public struct WakeEvents: Equatable, Sendable {
        public var smartAlarmAt: Int?
        public var confirmedWakeAt: Int?
        public init(smartAlarmAt: Int? = nil, confirmedWakeAt: Int? = nil) {
            self.smartAlarmAt = smartAlarmAt
            self.confirmedWakeAt = confirmedWakeAt
        }
    }

    /// The window the wrist alerts and NOOP's own notices keep, nil while quiet hours are off: the sleep window with
    /// the lead before bedtime and, with `endWhenAwake`, the latest end (`wakeDeadline`). The wearer's own times are
    /// kept as set. The overnight readers (the continuous HRV window, the training prompts) keep `window`.
    public static func alertWindow(_ settings: Settings, sleep: SleepWindow) -> (start: Int, end: Int)? {
        guard let base = window(settings, sleep: sleep) else { return nil }
        guard settings.times == .sleep else { return base }
        let start = SleepWindow.wrap(base.start - settings.leadMinutes)
        let end = settings.endWhenAwake ? wakeDeadline(start: start, wake: base.end, extra: settings.wakeExtensionMinutes)
                                        : base.end
        return (start, end)
    }

    /// The latest end with `endWhenAwake`: `extra` minutes after the usual wake time, but always at least a minute
    /// before the next bedtime, so an unusually long window never swallows the next night's start.
    public static func wakeDeadline(start: Int, wake: Int, extra: Int) -> Int {
        let s = SleepWindow.wrap(start), w = SleepWindow.wrap(wake)
        if s == w { return w }
        let available = SleepWindow.wrap(s - w) - 1
        return SleepWindow.wrap(w + min(max(extra, 0), min(maxWakeExtensionMinutes, available)))
    }

    /// The instant (unix seconds) the quiet window that contains or last began before `at` started: today's start
    /// when the minute of the day has reached it, else yesterday's.
    public static func windowStart(at: Int, startMinute: Int, calendar: Calendar = .current) -> Int {
        let date = Date(timeIntervalSince1970: TimeInterval(at))
        let comps = calendar.dateComponents([.hour, .minute], from: date)
        let minute = (comps.hour ?? 0) * 60 + (comps.minute ?? 0)
        let start = SleepWindow.wrap(startMinute)
        var day = calendar.startOfDay(for: date)
        if minute < start, let yesterday = calendar.date(byAdding: .day, value: -1, to: day) { day = yesterday }
        let begin = calendar.date(bySettingHour: start / 60, minute: start % 60, second: 0, of: day)
            ?? day.addingTimeInterval(TimeInterval(start * 60))
        return Int(begin.timeIntervalSince1970)
    }

    /// Whether the wrist alerts and NOOP's own notices keep quiet at `at` (unix seconds): inside `alertWindow`, unless
    /// the smart alarm fired since this window began, or (with `endWhenAwake`) the wearer was seen awake since then.
    /// A new window, the next evening, starts quiet again.
    public static func isAlertQuiet(at: Int, settings: Settings, sleep: SleepWindow, wake: WakeEvents = WakeEvents(),
                                    calendar: Calendar = .current) -> Bool {
        guard let window = alertWindow(settings, sleep: sleep) else { return false }
        let date = Date(timeIntervalSince1970: TimeInterval(at))
        let comps = calendar.dateComponents([.hour, .minute], from: date)
        let minute = (comps.hour ?? 0) * 60 + (comps.minute ?? 0)
        guard SleepWindow.window(contains: minute, start: window.start, end: window.end) else { return false }
        let began = windowStart(at: at, startMinute: window.start, calendar: calendar)
        let elapsed = began...at
        if let alarm = wake.smartAlarmAt, elapsed.contains(alarm) { return false }
        guard settings.times == .sleep, settings.endWhenAwake else { return true }
        if let awake = wake.confirmedWakeAt, elapsed.contains(awake) { return false }
        return true
    }

    /// The wake the strap's data confirms for a quiet window that began at `windowStart`, as unix seconds: the end of
    /// the latest main night, once it lies inside the window, at least `wakeConfirmSeconds` ago, with a pulse both in
    /// the first five minutes after it and from `wakeConfirmSeconds` after it on. A sync can stop at the last sleeping
    /// sample, so the time alone proves nothing; nil until the data shows the wearer kept the strap on awake.
    public static func confirmedWake(windowStart: Int, now: Int, nights: [(start: Int, end: Int)],
                                     heartRate: [(ts: Int, bpm: Int)]) -> Int? {
        guard let night = nights.max(by: { $0.end < $1.end }) else { return nil }
        let end = night.end
        guard end > windowStart, end > night.start, now - end >= wakeConfirmSeconds else { return nil }
        let samples = heartRate.filter { $0.bpm > 0 }
        let early = samples.contains { $0.ts >= end && $0.ts <= end + wakeConfirmSeconds / 2 }
        let later = samples.contains { $0.ts >= end + wakeConfirmSeconds && $0.ts <= now }
        return early && later ? end : nil
    }

    /// The next instant after `after` at which the quiet hours can change: the window's start or end in local wall
    /// time, or a clock change (summer time) before either. Nil for an empty window.
    public static func nextBoundary(after: Date, start: Int, end: Int, calendar: Calendar = .current) -> Date? {
        let s = SleepWindow.wrap(start), e = SleepWindow.wrap(end)
        guard s != e else { return nil }
        let today = calendar.startOfDay(for: after)
        var candidates: [Date] = []
        for dayOffset in 0...1 {
            guard let day = calendar.date(byAdding: .day, value: dayOffset, to: today) else { continue }
            for minute in [s, e] {
                // A wall time the clock skips (the summer-time gap) does not happen that day.
                if let date = calendar.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: day),
                   calendar.component(.hour, from: date) * 60 + calendar.component(.minute, from: date) == minute,
                   date > after {
                    candidates.append(date)
                }
            }
        }
        if let change = calendar.timeZone.nextDaylightSavingTimeTransition(after: after) { candidates.append(change) }
        return candidates.min()
    }
}
