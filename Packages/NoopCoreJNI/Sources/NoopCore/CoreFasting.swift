import Foundation
import StrandCore
import WhoopStore

/// The fasting timer on Android (Forge wave 2): every `fasting.*` operation over the shared `FastingTimer`, so the
/// Compose card, the Log sheet, the ongoing notification and the timeline read the same clock the iPhone reads.
enum CoreFasting {
    struct StateWire: Encodable {
        var due: Int?
        var reminders: [FastingTimer.Reminder]
        var transitionAt: Int?
        var lastTargetEnd: Int?
        var running: FastingTimer.Status?
        /// A meal was logged during the running fast and its question waits.
        var asksToEnd: Bool
        var defaultTargetMinutes: Int
        var reminder: Int?
        var choicesHours: [Int]
        /// Ended fasts of the last `days` days, newest first.
        var ended: [FastingTimer.Line]
    }
    struct OutcomeWire: Encodable { var outcome: String; var line: FastingTimer.Line? }

    static func run(_ op: String, _ args: [String: Any], store: WhoopStore, reader: StoreReader) async -> String {
        func int(_ key: String) -> Int? { (args[key] as? NSNumber)?.intValue }
        let now = int("now") ?? Int(Date().timeIntervalSince1970)
        func outcome(_ o: FastingTimer.StopOutcome) -> String {
            switch o {
            case .kept(let fast): return CoreRead.json(OutcomeWire(outcome: "kept", line: FastingTimer.line(fast)))
            case .dropped: return CoreRead.json(OutcomeWire(outcome: "dropped", line: nil))
            case .none: return CoreRead.json(OutcomeWire(outcome: "none", line: nil))
            }
        }
        do {
            switch op {
            case "fasting.automation":
                if let delay = int("delayMinutes"), let start = args["afterDinner"] as? Bool,
                   let end = args["endWithFood"] as? Bool {
                    var settings = try await FastingTimer.automation(store: store)
                    if let hours = int("targetHours") { settings.targetHours = hours }
                    if let enabled = args["beforeBed"] as? Bool { settings.beforeBed = enabled }
                    if let lead = int("leadMinutes") { settings.leadMinutes = lead }
                    if let enabled = args["autoEnd"] as? Bool { settings.autoEnd = enabled }
                    settings.afterDinner = start
                    settings.delayMinutes = delay
                    settings.endWithFood = end
                    try await FastingTimer.configure(settings, store: store)
                }
                return CoreRead.json(try await FastingTimer.automation(store: store))
            case "fasting.state":
                let calendar = CoreRhythm.localCalendar(args)
                let state = try await FastingTimer.state(store: store, now: now,
                    startLead: int("startLead"), endLead: int("endLead"), calendar: calendar) {
                    await SleepWindowRead.current(reader: reader, now: now, alarmWakeMinute: int("alarmWakeMinute"),
                                                  sleepNeedMinutes: int("sleepNeedMinutes"), calendar: calendar).bedtimeMinute
                }
                let ended: [FastingTimer.Line]
                if let day = args["day"] as? String {
                    ended = try await FastingTimer.history(store: store, day: day)
                } else if let days = int("days"), days > 0 {
                    ended = await FastingTimer.ended(store: store, now: now, days: days).compactMap(FastingTimer.line)
                } else {
                    ended = []
                }
                return CoreRead.json(StateWire(due: state.due, reminders: state.alerts, transitionAt: state.transitionAt,
                                               lastTargetEnd: state.lastTargetEnd, running: state.running.map { FastingTimer.status($0, now: now) },
                                               asksToEnd: state.asksToEnd,
                                               defaultTargetMinutes: state.targetMinutes, reminder: state.reminder,
                                               choicesHours: FastingTimer.targetHours(defaultMinutes: state.targetMinutes),
                                               ended: ended))
            case "fasting.start":
                let fast = try await FastingTimer.start(store: store, now: now, targetMinutes: int("targetMinutes"))
                return CoreRead.json(FastingTimer.status(fast, now: now))
            case "fasting.setTarget":
                guard let fast = try await FastingTimer.setTarget(store: store, minutes: int("minutes")) else { return "null" }
                return CoreRead.json(FastingTimer.status(fast, now: now))
            case "fasting.stop":
                return outcome(try await FastingTimer.stop(store: store, at: int("at") ?? now,
                                                         expectedID: args["id"] as? String))
            case "fasting.answer":
                return outcome(try await FastingTimer.answer(store: store, endFast: (args["end"] as? NSNumber)?.boolValue ?? false, now: now))
            case "fasting.edit":
                guard let id = args["id"] as? String, let start = int("start")
                else { return #"{"error":"args"}"# }
                return CoreRead.json(["ok": try await FastingTimer.edit(store: store, id: id, start: start, end: int("end"), now: now)])
            case "fasting.delete":
                guard let id = args["id"] as? String else { return #"{"error":"args"}"# }
                return CoreRead.json(["ok": await FastingTimer.delete(store: store, id: id)])
            default:
                return #"{"error":"unknownOp"}"#
            }
        } catch {
            return #"{"error":"write"}"#
        }
    }
}
