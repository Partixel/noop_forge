import Foundation
import StrandAnalytics
import StrandCore
import WhoopStore

/// The sleep window, the quiet hours and the training notification budget for Android (training plan phase 3, Q64,
/// Q65, Q71, Q76), over the same core resolvers the iPhone asks (`SleepWindow`, `QuietHours`,
/// `TrainingNotificationPolicy`). Kotlin keeps the stored settings and the ledger string and posts; every decision
/// is made here. Analysis migration required: no.
enum CoreRhythm {

    static func localCalendar(_ args: [String: Any]) -> Calendar {
        var calendar = Calendar.current
        if let id = args["timeZone"] as? String, let zone = TimeZone(identifier: id) { calendar.timeZone = zone }
        return calendar
    }

    struct WindowWire: Encodable {
        let bedtime: Int, wake: Int, source: String, morning: Int
        init(_ w: SleepWindow) {
            bedtime = w.bedtimeMinute; wake = w.wakeMinute; source = w.source.rawValue; morning = w.morningMinute
        }
    }

    static func run(_ op: String, args: [String: Any], reader: StoreReader) async -> String? {
        func int(_ k: String) -> Int? { (args[k] as? NSNumber)?.intValue }
        func now() -> Int { int("at") ?? Int(Date().timeIntervalSince1970) }
        func window() async -> SleepWindow {
            await SleepWindowRead.current(reader: reader, now: now(), alarmWakeMinute: int("alarmWakeMinute"),
                                          sleepNeedMinutes: int("sleepNeedMinutes"), calendar: localCalendar(args))
        }
        func quiet() -> QuietHours.Settings {
            let start = int("quietStart"), end = int("quietEnd")
            return QuietHours.Settings(
                enabled: args["quietEnabled"] as? Bool ?? false,
                times: QuietHours.times(stored: args["quietTimes"] as? String,
                                        customTimesSet: args["quietCustomSet"] as? Bool ?? (start != nil || end != nil)),
                startMinute: start ?? QuietHours.defaultStartMinute, endMinute: end ?? QuietHours.defaultEndMinute)
        }
        func ledger() -> TrainingNotificationLedger { TrainingNotificationLedger.decode(args["ledger"] as? String) }
        let mode = TrainingNotificationMode.stored(args["mode"] as? String)

        switch op {
        case "notify.observeZone":
            guard let changed = try? await SleepWindowRead.observeZone(store: reader.store,
                zone: localCalendar(args).timeZone, now: now()) else { return nil }
            return CoreRead.json(["changed": changed])
        case "sleep.window":
            return CoreRead.json(WindowWire(await window()))
        case "messages.nightCheck":
            // Whether last night is missing (`MissingNightRead`, messages page plan B1), as the message to raise:
            // its kind, episode id and figures; `kind` null when nothing is missing.
            struct Wire: Encodable { let kind: String?; let id: String?; let numbers: [String: Double] }
            let at = now()
            guard let found = await MissingNightRead.check(reader: reader, now: at, window: await window()) else {
                return CoreRead.json(Wire(kind: nil, id: nil, numbers: [:]))
            }
            let m = AppMessageText.message(for: found.finding, reason: found.reason, now: at)
            return CoreRead.json(Wire(kind: m.kind.rawValue, id: m.id, numbers: m.numbers))
        case "messages.sleepDebtCheck":
            // Whether sleep debt is growing (`SleepDebtRead`, messages page plan B3), as the message to raise (`kind`
            // null when it is not), whether this one may notify (a week after `lastPushDay`), the evening it waits for
            // and the day Kotlin records once it went out.
            struct Wire: Encodable {
                let kind: String?; let id: String?; let numbers: [String: Double]
                let mayNotify: Bool; let notBefore: Int; let day: String
            }
            let at = Date(timeIntervalSince1970: TimeInterval(now()))
            let day = StoreReader.localDayKey(at)
            let evening = Int(Calendar.current.startOfDay(for: at).timeIntervalSince1970) + SleepDebtRule.eveningMinute * 60
            guard let finding = await SleepDebtRead.check(reader: reader, now: at) else {
                return CoreRead.json(Wire(kind: nil, id: nil, numbers: [:], mayNotify: false, notBefore: evening, day: day))
            }
            let m = AppMessageText.message(for: finding)
            return CoreRead.json(Wire(kind: m.kind.rawValue, id: m.id, numbers: m.numbers,
                                      mayNotify: SleepDebtRule.mayNotify(today: day,
                                                                         lastNotifiedDay: args["lastPushDay"] as? String),
                                      notBefore: evening, day: day))
        case "messages.weekRecap":
            // The weekly review on the first day of the week (`WeekRecapRead`, plan B5), with the morning minute it
            // may notify from; `kind` null on other days or a thin week.
            struct Wire: Encodable {
                let kind: String?; let id: String?; let numbers: [String: Double]; let notBefore: Int
            }
            let at = Date(timeIntervalSince1970: TimeInterval(now()))
            let morning = Int(Calendar.current.startOfDay(for: at).timeIntervalSince1970) + WeekRecapRule.morningMinute * 60
            guard let finding = await WeekRecapRead.check(reader: reader, now: at, firstWeekday: int("firstWeekday") ?? 2) else {
                return CoreRead.json(Wire(kind: nil, id: nil, numbers: [:], notBefore: morning))
            }
            let m = AppMessageText.message(for: finding)
            return CoreRead.json(Wire(kind: m.kind.rawValue, id: m.id, numbers: m.numbers, notBefore: morning))
        case "messages.streakCheck":
            // A run of recorded days reaching a round length (`DayStreakRead`, messages page plan B4), as the
            // message to note on the page; `kind` null when there is none.
            struct Wire: Encodable { let kind: String?; let id: String?; let numbers: [String: Double] }
            guard let finding = await DayStreakRead.check(reader: reader,
                                                          now: Date(timeIntervalSince1970: TimeInterval(now()))) else {
                return CoreRead.json(Wire(kind: nil, id: nil, numbers: [:]))
            }
            let m = AppMessageText.message(for: finding)
            return CoreRead.json(Wire(kind: m.kind.rawValue, id: m.id, numbers: m.numbers))
        case "notify.quiet":
            // The quiet hours in force (`enabled` false while they are off) and the times a reader that borrows
            // the night uses whether or not they are on.
            let w = await window()
            var always = quiet(); always.enabled = true
            let times = QuietHours.window(always, sleep: w) ?? (QuietHours.defaultStartMinute, QuietHours.defaultEndMinute)
            // The coach's notes keep to the same night (`ForgeCoachNotes.night`), as on the iPhone.
            ForgeCoachNotes.night = times
            struct Wire: Encodable { let enabled: Bool; let start: Int; let end: Int; let quiet: Bool?; let times: String }
            let minute = int("minute")
            return CoreRead.json(Wire(enabled: quiet().enabled, start: times.start, end: times.end,
                                      quiet: minute.map { QuietHours.isQuiet(minute: $0, settings: quiet(), sleep: w) },
                                      times: quiet().times.rawValue))
        case "notify.confirmedWake":
            // The wake the strap's data confirms for the quiet window that began at `windowStart` (`QuietWakeRead`,
            // PR #124); `wake` null until the data shows the wearer awake.
            struct Wire: Encodable { let wake: Int? }
            guard let start = int("windowStart") else { return #"{"error":"windowStart"}"# }
            return CoreRead.json(Wire(wake: await QuietWakeRead.confirmedWake(reader: reader, windowStart: start,
                now: now(), offsetSec: localCalendar(args).timeZone.secondsFromGMT())))
        case "notify.decide":
            // The decision for one notification and, with `record`, the ledger with it noted when it goes out or
            // is held.
            guard let kind = (args["kind"] as? String).flatMap(TrainingNotificationKind.init(rawValue:)) else {
                return #"{"error":"kind"}"#
            }
            let request = TrainingNotificationPolicy.Request(kind: kind, id: args["id"] as? String ?? "", at: now(),
                                                             followUp: args["followUp"] as? Bool ?? false,
                                                             urgent: args["urgent"] as? Bool ?? false)
            var l = ledger()
            let decision = TrainingNotificationPolicy.decide(request, mode: mode, ledger: l, sleep: await window(),
                                                             quiet: quiet(), calendar: localCalendar(args))
            // `settles`: whether a once-a-day notifier may mark the message done (`Decision.settles`).
            struct Wire: Encodable {
                let decision: String; let until: Int?; let reason: String?; let ledger: String; let settles: Bool
            }
            switch decision {
            case .send, .hold:
                // A held one is noted on the morning it goes out, so it counts on that day (`Decision.countsAt`).
                if args["record"] as? Bool ?? false {
                    l.recordSent(id: request.id, kind: kind, at: decision.countsAt(request.at), followUp: request.followUp)
                }
            case .drop: break
            }
            switch decision {
            case .send:
                return CoreRead.json(Wire(decision: "send", until: nil, reason: nil, ledger: l.encoded(), settles: true))
            case .hold(let until):
                return CoreRead.json(Wire(decision: "hold", until: until, reason: nil, ledger: l.encoded(), settles: false))
            case .drop(let reason):
                return CoreRead.json(Wire(decision: "drop", until: nil, reason: reason.rawValue, ledger: l.encoded(),
                                          settles: decision.settles))
            }
        case "notify.opened":
            var l = ledger()
            l.markOpened(id: args["id"] as? String ?? "", at: now())
            return CoreRead.json(["ledger": l.encoded()])
        case "notify.followUp":
            let candidate = TrainingNotificationPolicy.followUpCandidate(ledger: ledger(), mode: mode, now: now())
            return CoreRead.json(["id": candidate?.id, "kind": candidate?.kind.rawValue])
        case "food.reminderTimes":
            // Morning half an hour after the usual wake time, evening three hours before the usual bedtime and
            // never before 17:00, both from the one sleep window (`SleepWindow`).
            let w = await window()
            let evening = FoodNotice.eveningTime(usualBedtime: DateComponents(hour: w.bedtimeMinute / 60,
                                                                              minute: w.bedtimeMinute % 60))
            let eveningMinute = (evening.hour ?? 20) * 60 + (evening.minute ?? 0)
            struct Wire: Encodable { let morning: Int; let evening: Int; let eveningAllowed: Bool }
            // The evening one stays home in the two hours before bed (`TrainingNotificationPolicy`).
            return CoreRead.json(Wire(morning: w.morningMinute, evening: eveningMinute,
                                      eveningAllowed: !w.isRestTime(minute: eveningMinute)
                                          && !QuietHours.isQuiet(minute: eveningMinute, settings: quiet(), sleep: w)))
        default:
            return nil
        }
    }
}
