import Foundation
import StrandAnalytics
import StrandCore

/// The Apple side of the one sleep window, the one quiet-hours window and the one notification budget (training plan
/// phase 3, Q64, Q65, Q71, Q76). The decisions are the core's (`SleepWindow`, `QuietHours`,
/// `TrainingNotificationPolicy`); this file reads the stored settings, keeps the latest sleep window and the send
/// ledger, and answers the notifiers.
enum SleepWindowProvider {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var cached: (day: String, zone: TimeZone, window: SleepWindow)?

    /// The window resolved by the last `refresh`, while it is today's; else the alarm's wake time minus the sleep
    /// need, which is the window's own fallback.
    static var current: SleepWindow {
        let today = Repository.localDayKey(Date())
        lock.lock(); defer { lock.unlock() }
        if let cached, cached.day == today, cached.zone == .current { return cached.window }
        return fallback()
    }

    /// Reads the main nights from the store and keeps the window for the day.
    @MainActor @discardableResult
    static func refresh(repo: Repository, now: Date = Date(), calendar: Calendar = .current) async -> SleepWindow {
        guard let store = await repo.storeHandle() else { return current }
        return await refresh(reader: repo.storeReader(store), now: now, calendar: calendar)
    }

    @MainActor @discardableResult
    static func refresh(reader: StoreReader, now: Date, calendar: Calendar) async -> SleepWindow {
        let window = await SleepWindowRead.current(reader: reader, now: Int(now.timeIntervalSince1970),
                                                   alarmWakeMinute: alarmWakeMinute(on: now),
                                                   sleepNeedMinutes: WindDownNudge.sleepNeedMinutes, calendar: calendar)
        lock.lock(); cached = (Repository.localDayKey(now), calendar.timeZone, window); lock.unlock()
        // The quiet hours' "end when awake" reads the same nights (PR #124).
        await QuietHoursReader.refreshConfirmedWake(reader: reader, now: now)
        // The coach's notes keep to the same night (`ForgeCoachNotes.night`).
        ForgeCoachNotes.night = QuietHoursReader.times()
        return window
    }

    private static func fallback(now: Date = Date()) -> SleepWindow {
        SleepWindow.resolve(nights: [], now: Int(now.timeIntervalSince1970), alarmWakeMinute: alarmWakeMinute(on: now),
                            sleepNeedMinutes: WindDownNudge.sleepNeedMinutes)
    }

    /// Tomorrow's wake time as the alarm settings know it.
    private static func alarmWakeMinute(on now: Date) -> Int {
        let weekday = Calendar.current.component(.weekday, from: now)
        return WindDownNudge.wakeMinutes(forWeekday: weekday % 7 + 1)
    }
}

/// The quiet hours as every Apple reader resolves them (`QuietHours`).
enum QuietHoursReader {
    static func settings(_ d: UserDefaults = .standard) -> QuietHours.Settings {
        let start = d.object(forKey: QuietHours.startKey) as? Int
        let end = d.object(forKey: QuietHours.endKey) as? Int
        return QuietHours.Settings(
            enabled: d.object(forKey: QuietHours.enabledKey) as? Bool ?? false,
            times: QuietHours.times(stored: d.string(forKey: QuietHours.timesKey),
                                    customTimesSet: start != nil || end != nil),
            startMinute: start ?? QuietHours.defaultStartMinute,
            endMinute: end ?? QuietHours.defaultEndMinute,
            leadMinutes: d.object(forKey: QuietHours.leadKey) as? Int ?? 0,
            endWhenAwake: d.object(forKey: QuietHours.endWhenAwakeKey) as? Bool ?? false,
            wakeExtensionMinutes: d.object(forKey: QuietHours.wakeExtensionKey) as? Int
                ?? QuietHours.defaultWakeExtensionMinutes)
    }

    /// What happened tonight, as the app recorded it: the smart alarm rang, the strap's data showed the wearer awake.
    static func wakeEvents(_ d: UserDefaults = .standard) -> QuietHours.WakeEvents {
        func instant(_ key: String) -> Int? { (d.object(forKey: key) as? Int).flatMap { $0 > 0 ? $0 : nil } }
        return QuietHours.WakeEvents(smartAlarmAt: instant(QuietHours.alarmWakeKey),
                                     confirmedWakeAt: instant(QuietHours.confirmedWakeKey))
    }

    /// The smart alarm rang: the quiet hours it rang in end now (PR #124).
    static func recordSmartAlarm(at date: Date = Date(), defaults d: UserDefaults = .standard) {
        guard d.object(forKey: QuietHours.enabledKey) as? Bool ?? false else { return }
        d.set(Int(date.timeIntervalSince1970), forKey: QuietHours.alarmWakeKey)
    }

    /// With "end when awake", asks the store whether the strap's data confirms the wearer awake inside tonight's
    /// quiet hours and records it (`QuietWakeRead`, the read Android runs too).
    static func refreshConfirmedWake(reader: StoreReader, now: Date = Date(), defaults d: UserDefaults = .standard) async {
        let s = settings(d)
        let at = Int(now.timeIntervalSince1970)
        guard s.enabled, s.times == .sleep, s.endWhenAwake,
              QuietHours.isAlertQuiet(at: at, settings: s, sleep: SleepWindowProvider.current, wake: wakeEvents(d)),
              let window = QuietHours.alertWindow(s, sleep: SleepWindowProvider.current) else { return }
        let start = QuietHours.windowStart(at: at, startMinute: window.start)
        if let wake = await QuietWakeRead.confirmedWake(reader: reader, windowStart: start, now: at) {
            d.set(wake, forKey: QuietHours.confirmedWakeKey)
        }
    }

    /// The quiet hours' times whether or not they are on, for readers that borrow the night (the strap's overnight
    /// HRV window).
    static func times(_ d: UserDefaults = .standard) -> (start: Int, end: Int) {
        var s = settings(d)
        s.enabled = true
        return QuietHours.window(s, sleep: SleepWindowProvider.current)
            ?? (QuietHours.defaultStartMinute, QuietHours.defaultEndMinute)
    }

    /// The window the wrist alerts and NOOP's own notices keep (`QuietHours.alertWindow`: the lead before bedtime and
    /// the wake limit included), nil while quiet hours are off.
    static func window(_ d: UserDefaults = .standard) -> (start: Int, end: Int)? {
        QuietHours.alertWindow(settings(d), sleep: SleepWindowProvider.current)
    }

    /// Whether NOOP's own notices keep quiet at `date` (`QuietHours.isAlertQuiet`): the lead before bedtime, and the
    /// end at the smart alarm or, with "end when awake", at the wake the strap's data confirms. Android asks the same.
    static func isQuiet(_ date: Date, calendar: Calendar = .autoupdatingCurrent, defaults: UserDefaults = .standard) -> Bool {
        QuietHours.isAlertQuiet(at: Int(date.timeIntervalSince1970), settings: settings(defaults),
                                sleep: SleepWindowProvider.current, wake: wakeEvents(defaults), calendar: calendar)
    }
}

/// The training notifications' one budget: every notifier asks before it posts and notes what it sent.
enum TrainingNotificationGate {
    /// The identifier prefix the gate's notifications carry in `userInfo`, so an opened one is found again.
    static let userInfoKey = "noop.trainingNotificationId"

    private static let lock = NSLock()

    static var mode: TrainingNotificationMode {
        TrainingNotificationMode.stored(UserDefaults.standard.string(forKey: TrainingNotificationMode.key))
    }

    private static func ledger() -> TrainingNotificationLedger {
        TrainingNotificationLedger.decode(UserDefaults.standard.string(forKey: TrainingNotificationLedger.key))
    }

    private static func save(_ ledger: TrainingNotificationLedger) {
        UserDefaults.standard.set(ledger.encoded(), forKey: TrainingNotificationLedger.key)
    }

    /// Whether `kind` may go out at `at`, be held for the morning, or must be dropped.
    static func decide(_ kind: TrainingNotificationKind, id: String, at: Date = Date(), followUp: Bool = false,
                       urgent: Bool = false) -> TrainingNotificationPolicy.Decision {
        lock.lock(); defer { lock.unlock() }
        return TrainingNotificationPolicy.decide(
            .init(kind: kind, id: id, at: Int(at.timeIntervalSince1970), followUp: followUp, urgent: urgent),
            mode: mode, ledger: ledger(), sleep: SleepWindowProvider.current, quiet: QuietHoursReader.settings())
    }

    /// Notes a notification that went out (or was scheduled to).
    static func recordSent(_ kind: TrainingNotificationKind, id: String, at: Date = Date(), followUp: Bool = false) {
        lock.lock(); defer { lock.unlock() }
        var l = ledger()
        l.recordSent(id: id, kind: kind, at: Int(at.timeIntervalSince1970), followUp: followUp)
        save(l)
    }

    /// Notes that the wearer opened one of the gate's notifications.
    static func markOpened(userInfo: [AnyHashable: Any], at: Date = Date()) {
        guard let id = userInfo[userInfoKey] as? String else { return }
        lock.lock(); defer { lock.unlock() }
        var l = ledger()
        l.markOpened(id: id, at: Int(at.timeIntervalSince1970))
        save(l)
    }
}
