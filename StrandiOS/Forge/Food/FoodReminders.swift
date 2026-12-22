#if os(iOS)
import Foundation
@preconcurrency import UserNotifications
import StrandCore
import StrandAnalytics

/// The food notifications (owner, 2026-11-21): a look back each morning and, only when one meal can still close a
/// gap, a reminder in the evening. The content comes from the core (`FoodNotice`); this file words and delivers it.
///
/// Default off like every notification in the project, turned on in Food data or from the Food page's one-time
/// invitation. Following `BodyMeasurementReminder`, a denied permission is surfaced instead of arming reminders the
/// system will never deliver. A notification is planned with its words already in it, so both are planned again
/// whenever the food log changes or the page loads: the morning look back always reads the latest log of the day.
@MainActor
enum FoodReminders {
    static let fastStart = "fasting.remind.start"
    static let fastEnd = "fasting.remind.end"

    static func fastLead(_ key: String) -> Int? {
        let prefs = UserDefaults.standard
        guard prefs.bool(forKey: key) else { return nil }
        return prefs.object(forKey: key + ".minutes") as? Int ?? 15
    }

    private static var scheduled: [FastingTimer.Reminder]?

<<<<<<< HEAD
    private static var startCleared = false

    static func scheduleFasts(_ reminders: [FastingTimer.Reminder], clearStart: Bool) {
=======
    private static var scheduledZone = TimeZone.current

    static func scheduleFasts(_ alerts: [FastingTimer.Reminder], clearStart: Bool) {
        let zone = TimeZone.current
        let moved = scheduledZone != zone
        scheduledZone = zone
>>>>>>> b33497758 (Keep quiet hours and bedtime fasts on local clocks across travel)
        let center = UNUserNotificationCenter.current()
        if clearStart && !startCleared {
            center.removePendingNotificationRequests(withIdentifiers: [fastStart])
            center.removeDeliveredNotifications(withIdentifiers: [fastStart])
        }
<<<<<<< HEAD
        startCleared = clearStart
        let alerts = clearStart ? reminders.filter { !$0.start } : reminders
        guard alerts != scheduled else { return }
=======
        guard moved || alerts != scheduled else { return }
>>>>>>> b33497758 (Keep quiet hours and bedtime fasts on local clocks across travel)
        for key in [fastStart, fastEnd] {
            if clearStart && key == fastStart { continue }
            let alert = alerts.first { $0.start == (key == fastStart) }
            let previous = scheduled?.first { $0.start == (key == fastStart) }
            if !moved, scheduled != nil && previous == alert { continue }
            // The timer can start while the system is delivering its at-start notification.
            if !moved, alert == nil, let previous, previous.fire == previous.event,
               Double(previous.fire) <= Date().timeIntervalSince1970 { continue }
            center.removePendingNotificationRequests(withIdentifiers: [key])
            guard let alert else { continue }
            let delay = Double(alert.fire) - Date().timeIntervalSince1970
            guard delay >= (moved ? 0 : -30) else { continue }
            let content = UNMutableNotificationContent()
            if alert.fire == alert.event {
                content.title = alert.start ? String(localized: "Fast started") : String(localized: "Fast ended")
            } else {
                content.title = alert.start ? String(localized: "Fast starting soon") : String(localized: "Fast ending soon")
            }
            content.body = Date(timeIntervalSince1970: Double(alert.event)).formatted(date: .omitted, time: .shortened)
            content.sound = .default
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, delay), repeats: false)
            center.add(UNNotificationRequest(identifier: key, content: content, trigger: trigger)) { error in
                guard error != nil else { return }
                Task { @MainActor in
                    // Allow a later refresh to retry this request without rescheduling the other one.
                    if scheduledZone == zone { scheduled?.removeAll { $0 == alert } }
                }
            }
        }
        scheduled = alerts
    }

    static let morningKey = "food.remind.morning"
    static let eveningKey = "food.remind.evening"
    /// The warning while logging; on unless turned off, and only ever shown while losing weight.
    static let warnKey = "food.warn.enabled"
    /// The Food page's invitation to turn the reminders on, shown once.
    static let invitedKey = "food.remind.invited"

    private static let morningId = "food-morning"
    private static let eveningId = "food-evening"

    static var morningOn: Bool { UserDefaults.standard.bool(forKey: morningKey) }
    static var eveningOn: Bool { UserDefaults.standard.bool(forKey: eveningKey) }
    static var warnOn: Bool { UserDefaults.standard.object(forKey: warnKey) as? Bool ?? true }

    /// Turns a reminder on or off. On asks for permission first and stays off when it is refused.
    static func set(_ key: String, on: Bool) async -> Bool {
        guard on else {
            UserDefaults.standard.set(false, forKey: key)
            UNUserNotificationCenter.current().removePendingNotificationRequests(
                withIdentifiers: [key == morningKey ? morningId : eveningId])
            return true
        }
        let allowed = await requestPermission()
        UserDefaults.standard.set(allowed, forKey: key)
        return allowed
    }

    static func requestPermission() async -> Bool {
        let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        return granted || settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
    }

    /// Plans them again from the store, for the app becoming active: a reminder is a single notification, and the
    /// Food page (which also plans them when it loads) may not be opened for days. Nothing is read while both are off.
    static func replan(repo: Repository, profile: UserProfile, windowRefreshed: Bool) async {
        guard morningOn || eveningOn else { return }
        // Both times come from the measured sleep window (`SleepWindow`), read before the model plans them.
        if !windowRefreshed { await SleepWindowProvider.refresh(repo: repo) }
        // Loading the page's model plans them (`loadQuality` ends in `refresh`).
        await ForgeFoodModel().load(repo: repo, profile: profile)
    }

    /// Plans tomorrow morning's look back and tonight's reminder from the model's current log.
    static func refresh(model: ForgeFoodModel, now: Date = .now) {
        let center = UNUserNotificationCenter.current()
        let calendar = Calendar.current
        // The logical day (04:00 roll), the day the food log counts to: at 01:00 the look back that is planned is
        // the evening before's, for the morning ahead, and that evening's reminder is past.
        let logicalNow = Repository.logicalDay(now)
        let today = Repository.logicalDayKey(now)
        center.removePendingNotificationRequests(withIdentifiers: [morningId, eveningId])

        // The one sleep window (`SleepWindow`: measured nights, else the alarm's wake time minus the need).
        let window = SleepWindowProvider.current
        if morningOn, let recap = model.tomorrowRecap(today: today), let content = morningContent(recap),
           let tomorrow = calendar.date(byAdding: .day, value: 1, to: logicalNow) {
            // Half an hour after the usual wake time, so it waits for the morning.
            let minutes = window.morningMinute
            var when = calendar.dateComponents([.year, .month, .day], from: tomorrow)
            when.hour = minutes / 60
            when.minute = minutes % 60
            // The dial, a pause running then and the meal reminders' own switch (decision 3, `VoiceGate`).
            let fire = calendar.date(from: when) ?? tomorrow
            VoiceGate.dress(content, .food, id: "food.morning.\(Repository.localDayKey(fire))", planned: true)
            if VoiceGate.mayPlan(.food, at: fire) {
                center.add(UNNotificationRequest(identifier: morningId, content: content,
                                                 trigger: UNCalendarNotificationTrigger(dateMatching: when, repeats: false)))
            }
        }

        if eveningOn, let gap = model.eveningGap(today: today) {
            let bed = window.bedtimeMinute
            let time = FoodNotice.eveningTime(usualBedtime: DateComponents(hour: bed / 60, minute: bed % 60))
            var when = calendar.dateComponents([.year, .month, .day], from: logicalNow)
            when.hour = time.hour
            when.minute = time.minute
            // Never in the two hours before bed nor in quiet hours (`TrainingNotificationPolicy`): what one meal
            // could still do tonight is said in tomorrow morning's look back instead.
            if let fire = calendar.date(from: when), fire > now,
               TrainingNotificationGate.decide(.foodReminder, id: "\(eveningId)-\(today)", at: fire).sends,
               VoiceGate.mayPlan(.food, at: fire) {
                let content = eveningContent(gap)
                VoiceGate.dress(content, .food, id: "food.evening.\(today)", planned: true)
                center.add(UNNotificationRequest(identifier: eveningId, content: content,
                                                 trigger: UNCalendarNotificationTrigger(dateMatching: when, repeats: false)))
            }
        }
    }

    // MARK: Words

    static func morningContent(_ recap: FoodNotice.Recap) -> UNMutableNotificationContent? {
        guard recap.note != nil || !recap.badges.isEmpty else { return nil }
        let content = UNMutableNotificationContent()
        if let note = recap.note {
            let figure = FoodText.note(note.score)
            content.title = switch recap.kind {
            case .day: String(localized: "Yesterday's food: \(figure) of 10")
            case .week: String(localized: "Your week of food: \(figure) of 10")
            case .month: String(localized: "Your last four weeks of food: \(figure) of 10")
            }
        } else {
            content.title = String(localized: "New badge")
        }
        var lines: [String] = []
        if let note = recap.note, let previous = recap.previous {
            let change = note.score - previous.score
            if abs(change) >= 0.1 {
                lines.append(change > 0 ? String(localized: "Up \(FoodText.note(change)) on the one before.")
                                        : String(localized: "Down \(FoodText.note(-change)) on the one before."))
            }
        }
        if let strongest = recap.strongest {
            lines.append(String(localized: "Strong: \(FoodText.component(strongest))."))
        }
        if let weakest = recap.weakest {
            lines.append(String(localized: "Room to grow: \(FoodText.component(weakest))."))
        }
        switch recap.goal {
        case .over: lines.append(String(localized: "Above your energy goal; today is a new day."))
        case .belowFloor: lines.append(String(localized: "Less than your body needs; eat enough today."))
        case .inRange: lines.append(String(localized: "Energy on goal."))
        case .under, nil: break
        }
        for earned in recap.badges.suffix(2) {
            lines.append(String(localized: "New badge: \(FoodText.badgeTitle(earned.badge))."))
        }
        content.body = lines.joined(separator: " ")
        content.sound = .default
        content.threadIdentifier = "food"
        return content
    }

    static func eveningContent(_ gap: FoodNotice.Gap) -> UNMutableNotificationContent {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "One meal can still do it")
        var lines: [String] = []
        if let protein = gap.proteinG {
            lines.append(String(localized: "About \(FoodText.grams(protein)) g protein are still open today."))
        }
        if let portions = gap.vegetablePortions {
            lines.append(String(localized: "Some vegetables would help: \(FoodText.grams(portions)) more portions for two today."))
        }
        content.body = lines.joined(separator: " ")
        content.sound = .default
        content.threadIdentifier = "food"
        return content
    }
}
#endif
