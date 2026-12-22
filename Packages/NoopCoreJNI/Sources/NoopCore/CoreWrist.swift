import Foundation
import StrandAnalytics
import WhoopProtocol

/// The wrist alerts for Android (PR #124 by @Partixel, moved into the core): the quiet hours the alerts keep, which
/// post or cue may buzz, the repeat rule and the buzz count each strap reads. Kotlin keeps the notification listener,
/// the timers, Do Not Disturb and the strap command and supplies facts; the rules are `QuietHours`, `WristAlertPolicy`,
/// `WristAlertRepeat` and `StrapBuzz`, the ones the iPhone calls. Pure: no store, so `CoreCall` answers these before
/// its settings snapshot, and they are cheap enough for the main thread. Analysis migration required: no.
enum CoreWrist {

    static func run(_ op: String, _ args: [String: Any]) -> String? {
        func int(_ k: String) -> Int? { (args[k] as? NSNumber)?.intValue }
        func bool(_ k: String) -> Bool { args[k] as? Bool ?? false }

        switch op {
        case "wrist.quiet":
            // The quiet hours the alerts keep at `at` (unix seconds): `base` is the plain window Kotlin already holds
            // (`notify.quiet`'s start and end: the sleep window's, or the wearer's own times), `times` which of the two
            // it is, from the stored choice and whether the wearer ever set their own times (`QuietHours.times`).
            // `dnd`: the phone's Do Not Disturb is on and the wearer chose to follow it.
            let times = QuietHours.times(stored: args["times"] as? String, customTimesSet: bool("customSet"))
            let start = int("baseStart") ?? QuietHours.defaultStartMinute
            let end = int("baseEnd") ?? QuietHours.defaultEndMinute
            let settings = QuietHours.Settings(enabled: bool("enabled"), times: times, startMinute: start, endMinute: end,
                                               leadMinutes: int("lead") ?? 0, endWhenAwake: bool("endWhenAwake"),
                                               wakeExtensionMinutes: int("extension")
                                                   ?? QuietHours.defaultWakeExtensionMinutes)
            let sleep = SleepWindow(bedtimeMinute: start, wakeMinute: end, source: .measured)
            let at = int("at") ?? Int(Date().timeIntervalSince1970)
            let wake = QuietHours.WakeEvents(smartAlarmAt: int("alarmAt"), confirmedWakeAt: int("awakeAt"))
            let calendar = CoreRhythm.localCalendar(args)
            let window = QuietHours.alertWindow(settings, sleep: sleep)
            let quiet = settings.enabled
                && (bool("dnd") || QuietHours.isAlertQuiet(at: at, settings: settings, sleep: sleep, wake: wake, calendar: calendar))
            let next = window.flatMap {
                QuietHours.nextBoundary(after: Date(timeIntervalSince1970: TimeInterval(at)), start: $0.start, end: $0.end, calendar: calendar)
            }
            struct Wire: Encodable {
                let quiet: Bool; let start: Int?; let end: Int?; let windowStart: Int?; let nextBoundaryMs: Int64?
                let endsWhenAwake: Bool; let times: String
            }
            return CoreRead.json(Wire(
                quiet: quiet, start: window?.start, end: window?.end,
                windowStart: window.map { QuietHours.windowStart(at: at, startMinute: $0.start, calendar: calendar) },
                nextBoundaryMs: next.map { Int64(($0.timeIntervalSince1970 * 1000).rounded()) },
                endsWhenAwake: settings.enabled && times == .sleep && settings.endWhenAwake, times: times.rawValue))
        case "wrist.decide":
            let post = (args["post"] as? [String: Any]).map {
                WristAlertPolicy.Post(update: $0["update"] as? Bool ?? false,
                                      groupSummary: $0["groupSummary"] as? Bool ?? false,
                                      ongoing: $0["ongoing"] as? Bool ?? false,
                                      onlyAlertOnce: $0["onlyAlertOnce"] as? Bool ?? false)
            }
            let facts = WristAlertPolicy.Facts(master: bool("master"), channelEnabled: bool("channelEnabled"),
                                               strapReady: bool("strapReady"), worn: bool("worn"),
                                               onlyWhenWorn: args["onlyWhenWorn"] as? Bool ?? true, quiet: bool("quiet"),
                                               cue: args["cue"] as? String, test: bool("test"), hidden: bool("hidden"),
                                               post: post)
            return CoreRead.json(["decision": WristAlertPolicy.decide(facts).rawValue])
        case "wrist.call":
            // Call before message: whether a call-style post waits for the phone's ringing state, and whether one that
            // waited may still buzz.
            struct Wire: Encodable { let waits: Bool; let mayBuzz: Bool }
            return CoreRead.json(Wire(
                waits: WristAlertPolicy.waitsForPhone(incomingCall: bool("incoming"), untypedCall: bool("untyped"),
                                                      phoneCallAlerts: bool("phoneCallAlerts")),
                mayBuzz: WristAlertPolicy.mayBuzzBesideCall(waitedForPhone: bool("waited"), ringing: bool("ringing"),
                                                            phoneCallAlerts: bool("phoneCallAlerts"))))
        case "wrist.plan":
            let kind = WristBuzzKind(rawValue: args["kind"] as? String ?? "") ?? .once
            let source = WristAlertSource(rawValue: args["source"] as? String ?? "") ?? .direct
            let plan = WristAlertRepeat.plan(kind: kind, loops: int("loops") ?? 1, delaySeconds: int("delay") ?? 4,
                                             timeoutSeconds: int("timeout") ?? 30, dismiss: bool("dismiss"),
                                             source: source)
            struct Wire: Encodable {
                let plan: WristAlertRepeat.Plan; let tap: WristAlertRepeat.Tap; let remembersSilence: Bool
            }
            return CoreRead.json(Wire(plan: plan, tap: WristAlertRepeat.tap(plan),
                                      remembersSilence: WristAlertRepeat.remembersSilence(source: source,
                                                                                          fresh: bool("fresh"))))
        case "wrist.step":
            let step = WristAlertRepeat.step(dueMs: int("dueMs") ?? 0, nowMs: int("nowMs") ?? 0,
                                             remainingMs: int("remainingMs") ?? 0, intervalMs: int("intervalMs") ?? 1000,
                                             valid: bool("valid"))
            struct Wire: Encodable { let step: String; let nextDueMs: Int? }
            switch step {
            case .buzz(let next): return CoreRead.json(Wire(step: "buzz", nextDueMs: next))
            case .timedOut: return CoreRead.json(Wire(step: "timedOut", nextDueMs: nil))
            case .gone: return CoreRead.json(Wire(step: "gone", nextDueMs: nil))
            }
        case "wrist.buzzPayload":
            // The RUN_HAPTICS_PATTERN payload for `pulses` whole patterns on the connected strap (`StrapBuzz`).
            let family = DeviceFamily(rawValue: args["family"] as? String ?? "") ?? .whoop4
            return CoreRead.json(["payload": StrapBuzz.presetPayload(pulses: int("pulses") ?? 1, family: family)
                .map(Int.init)])
        default:
            return nil
        }
    }
}
