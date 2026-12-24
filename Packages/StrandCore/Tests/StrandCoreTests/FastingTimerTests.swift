import XCTest
@testable import StrandCore
import WhoopStore

/// The fasting timer (Forge wave 2): one clock at a time, the time left only with a chosen length, a slip of the
/// finger is not kept, a meal during a fast asks once, and the timeline line names the length as "16 h 10".
final class FastingTimerTests: XCTestCase {
    private let start = 1_766_000_000

    func testTheDurationReadsAsHoursAndTwoDigitMinutes() {
        XCTAssertEqual(FastingTimer.durationText(seconds: 16 * 3600 + 10 * 60 + 59), "16 h 10")
        XCTAssertEqual(FastingTimer.durationText(seconds: 45 * 60), "0 h 45")
        XCTAssertEqual(FastingTimer.durationText(seconds: 5 * 3600 + 5 * 60), "5 h 05")
        XCTAssertEqual(FastingTimer.durationText(seconds: -10), "0 h 00")
    }

    func testTimeLeftOnlyWithALengthAndZeroOnceReached() {
        let plain = FastingWindow(id: "a", startTs: start, createdTs: start)
        let s = FastingTimer.status(plain, now: start + 3600)
        XCTAssertEqual(s.elapsedSeconds, 3600)
        XCTAssertNil(s.remainingSeconds)
        XCTAssertNil(s.remainingText)
        XCTAssertFalse(s.targetReached)

        let aimed = FastingWindow(id: "b", startTs: start, targetMinutes: 16 * 60, createdTs: start)
        let early = FastingTimer.status(aimed, now: start + 12 * 3600)
        XCTAssertEqual(early.remainingSeconds, 4 * 3600)
        XCTAssertEqual(early.remainingText, "4 h 00")
        XCTAssertEqual(early.targetEndTs, start + 16 * 3600)
        let late = FastingTimer.status(aimed, now: start + 17 * 3600)
        XCTAssertEqual(late.remainingSeconds, 0)
        XCTAssertTrue(late.targetReached)
        XCTAssertNil(late.remainingText)
        XCTAssertEqual(late.elapsedText, "17 h 00")
    }

    func testOneClockAtATime() async throws {
        let store = try await WhoopStore.inMemory()
        let first = try await FastingTimer.start(store: store, now: start, targetMinutes: 960)
        let again = try await FastingTimer.start(store: store, now: start + 100, targetMinutes: nil)
        XCTAssertEqual(first, again)
        let changed = try await FastingTimer.setTarget(store: store, minutes: 18 * 60)
        XCTAssertEqual(changed?.targetMinutes, 1080)
        let next = try await FastingTimer.state(store: store, now: 1_766_000_000)
        XCTAssertEqual(next.targetMinutes, 960)
        XCTAssertNil(next.reminder)
    }

    func testStoppingKeepsTheFastAndASlipIsDropped() async throws {
        let store = try await WhoopStore.inMemory()
        try await FastingTimer.start(store: store, now: start, targetMinutes: nil)
        let slip = try await FastingTimer.stop(store: store, at: start + 30)
        XCTAssertEqual(slip, .dropped)
        let running = try await store.runningFast()
        let latest = try await store.latestFast()
        XCTAssertNil(running)
        XCTAssertNil(latest)
        let nothing = try await FastingTimer.stop(store: store, at: start + 30)
        XCTAssertEqual(nothing, .none)

        try await FastingTimer.start(store: store, now: start, targetMinutes: 960)
        guard case .kept(let kept) = try await FastingTimer.stop(store: store, at: start + 16 * 3600 + 600) else {
            return XCTFail("kept")
        }
        XCTAssertEqual(FastingTimer.line(kept)?.durationText, "16 h 10")
        let ended = await FastingTimer.ended(store: store, now: start + 17 * 3600, days: 2)
        XCTAssertEqual(ended.map(\.id), [kept.id])
        let deleted = await FastingTimer.delete(store: store, id: kept.id)
        XCTAssertTrue(deleted)
        let after = await FastingTimer.ended(store: store, now: start + 17 * 3600, days: 2)
        XCTAssertTrue(after.isEmpty)
    }

    private func logMeal(store: WhoopStore, loggedAt: [Int], now: Int) async throws {
        let entries = loggedAt.map { time in
            FoodLogEntry(id: UUID().uuidString, loggedAt: time,
                         day: FoodLog.day(of: Date(timeIntervalSince1970: Double(time))),
                         meal: "lunch", foodId: nil, name: "Lunch", grams: nil, per100g: nil,
                         totals: NutrientAmounts([.energyKcal: 100]).stored, origin: .quick,
                         createdAt: time, updatedAt: time)
        }
        try await FastingTimer.foodLogged(store: store, entries: entries, now: now)
    }

    private func pendingQuestion(store: WhoopStore) async throws -> FastingWindow? {
        let state = try await FastingTimer.state(store: store, now: start)
        return state.asksToEnd ? state.running : nil
    }

    func testAMealDuringAFastAsksOnceAndEndsItWhenEaten() async throws {
        let store = try await WhoopStore.inMemory()
        try await FastingTimer.start(store: store, now: start, targetMinutes: nil)
        // A meal from before the fast asks nothing.
        try await logMeal(store: store, loggedAt: [start - 600], now: start + 3600)
        let before = try await pendingQuestion(store: store)
        XCTAssertNil(before)
        // A meal during it asks.
        try await logMeal(store: store, loggedAt: [start + 14 * 3600, start + 14 * 3600 + 60],
                                    now: start + 14 * 3600 + 120)
        let pending = try await pendingQuestion(store: store)
        XCTAssertEqual(pending?.mealAt, start + 14 * 3600)
        // Ending it ends at the meal, not at the answer.
        guard case .kept(let ended) = try await FastingTimer.answer(store: store, endFast: true, now: start + 15 * 3600) else {
            return XCTFail("ended")
        }
        XCTAssertEqual(ended.endTs, start + 14 * 3600)
        let after = try await pendingQuestion(store: store)
        XCTAssertNil(after)
    }

    func testKeepingTheFastIsNotAskedAgain() async throws {
        let store = try await WhoopStore.inMemory()
        try await FastingTimer.start(store: store, now: start, targetMinutes: nil)
        try await logMeal(store: store, loggedAt: [start + 3600], now: start + 3600)
        guard case .kept(let kept) = try await FastingTimer.answer(store: store, endFast: false, now: start + 3700) else {
            return XCTFail("kept")
        }
        XCTAssertNil(kept.endTs)
        XCTAssertTrue(kept.endAsked)
        try await logMeal(store: store, loggedAt: [start + 7200], now: start + 7200)
        let pending = try await pendingQuestion(store: store)
        XCTAssertNil(pending)
        let running = try await store.runningFast()
        XCTAssertNotNil(running)
    }

    func testSavingFoodNotesTheMeal() async throws {
        let store = try await WhoopStore.inMemory()
        let now = Int(Date().timeIntervalSince1970)
        try await FastingTimer.start(store: store, now: now - 3600, targetMinutes: nil)
        let entry = FoodLogEntry(id: "e", loggedAt: now - 60, day: StoreReader.localDayKey(Date()), meal: "lunch",
                                 foodId: nil, name: "Soup", grams: nil, per100g: nil,
                                 totals: NutrientAmounts([.energyKcal: 200]).stored, origin: .quick,
                                 createdAt: now, updatedAt: now)
        let saved = await FoodLog.save(store: store, [entry])
        XCTAssertTrue(saved)
        let pending = try await pendingQuestion(store: store)
        XCTAssertEqual(pending?.mealAt, now - 60)
    }

    func testReminderUsesConfiguredLengthAndLastEndEvenAfterAManualOverride() async throws {
        let store = try await WhoopStore.inMemory()
        let empty = try await FastingTimer.state(store: store, now: 1_766_000_000)
        XCTAssertEqual(empty.targetMinutes, 16 * 60)
        XCTAssertNil(empty.reminder)
        let end = 1_766_000_000
        try await FastingTimer.start(store: store, now: end - 3600, targetMinutes: 720)
        try await FastingTimer.stop(store: store, at: end)
        let next = try await FastingTimer.state(store: store, now: 1_766_000_000)
        XCTAssertEqual(next.targetMinutes, 16 * 60)
        XCTAssertEqual(next.reminder, end + 8 * 3600)
        var settings = FastingTimer.Automation()
        settings.targetHours = 17
        try await FastingTimer.configure(settings, store: store)
        let revised = try await FastingTimer.state(store: store, now: 1_766_000_000)
        XCTAssertEqual(revised.targetMinutes, 17 * 60)
        XCTAssertEqual(revised.reminder, end + 7 * 3600)
        XCTAssertTrue(FastingTimer.targetHours(defaultMinutes: revised.targetMinutes).contains(17))
    }

    func testNotificationStopOnlyEndsTheFastItNames() async throws {
        let store = try await WhoopStore.inMemory()
        let now = 1_766_000_000
        let fast = try await FastingTimer.start(store: store, now: now - 600, targetMinutes: 960)
        let stale = try await FastingTimer.stop(store: store, at: now, expectedID: "different-fast")
        XCTAssertEqual(stale, .none)
        let running = try await store.runningFast()
        XCTAssertEqual(running?.id, fast.id)
        _ = try await FastingTimer.stop(store: store, at: now, expectedID: fast.id)
        let saved = try await store.latestFast()
        XCTAssertEqual(saved?.endTs, now)
    }

    func testEditingRunningStartPreservesTargetAndRejectsInvalidTimes() async throws {
        let now = 1_766_000_000
        let store = try await WhoopStore.inMemory()
        let prior = FastingWindow(startTs: now - 7200, endTs: now - 3600, createdTs: now - 7200)
        try await store.saveFastingWindow(prior)
        let fast = try await FastingTimer.start(store: store, now: now - 900, targetMinutes: 960)
        let future = try await FastingTimer.edit(store: store, id: fast.id, start: now + 1, end: nil, now: now)
        let overlap = try await FastingTimer.edit(store: store, id: fast.id, start: now - 3601, end: nil, now: now)
        let ended = try await FastingTimer.edit(store: store, id: prior.id, start: now - 8000, end: nil, now: now)
        XCTAssertFalse(future)
        XCTAssertFalse(overlap)
        XCTAssertFalse(ended)

        let edited = try await FastingTimer.edit(store: store, id: fast.id, start: now - 3600, end: nil, now: now)
        XCTAssertTrue(edited)
        let state = try await FastingTimer.state(store: store, now: now, endLead: 0)
        XCTAssertEqual(state.running?.id, fast.id)
        XCTAssertEqual(state.running?.startTs, now - 3600)
        XCTAssertEqual(state.running?.targetMinutes, 960)
        XCTAssertEqual(state.alerts.map(\.fire), [now - 3600 + 16 * 3600])
    }

    func testAutoEndRecordsTheTargetOnLateRefreshAndPreservesZeroLeadReminder() async throws {
        let now = 1_766_000_000
        let store = try await WhoopStore.inMemory()
        let defaults = try await FastingTimer.automation(store: store)
        XCTAssertTrue(defaults.autoEnd)
        let fast = try await FastingTimer.start(store: store, now: now, targetMinutes: 60)
        let early = try await FastingTimer.state(store: store, now: now + 1800, endLead: 0)
        XCTAssertEqual(early.transitionAt, now + 3600)

        let finished = try await FastingTimer.state(store: store, now: now + 3610, endLead: 0)
        XCTAssertNil(finished.running)
        XCTAssertNil(finished.transitionAt)
        XCTAssertEqual(finished.lastTargetEnd, now + 3600)
        XCTAssertEqual(finished.alerts.map(\.fire), [now + 3600])
        let saved = try await store.latestFast()
        XCTAssertEqual(saved?.id, fast.id)
        XCTAssertEqual(saved?.endTs, now + 3600)
    }

    func testLateAutoStartRecordsBothScheduledEndpoints() async throws {
        let store = try await WhoopStore.inMemory()
        let now = 1_766_000_000
        var settings = FastingTimer.Automation()
        settings.beforeBed = true
        settings.targetHours = 1
        try await FastingTimer.configure(settings, store: store)
        let due = now - 7200
        try await store.setCoreSetting("fasting.bedDue", Double(due))
        let state = try await FastingTimer.state(store: store, now: now)
        XCTAssertNil(state.running)
        let saved = try await store.latestFast()
        XCTAssertEqual(saved?.startTs, due)
        XCTAssertEqual(saved?.endTs, due + 3600)
    }

    func testAutoEndCanBeDisabledAndUntimedFastsStayOpen() async throws {
        let now = 1_766_000_000
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.autoEnd = false
        try await FastingTimer.configure(settings, store: store)
        let fast = try await FastingTimer.start(store: store, now: now - 900, targetMinutes: 60)
        let beforeTarget = try await FastingTimer.state(store: store, now: now)
        XCTAssertEqual(beforeTarget.transitionAt, now + 2700)
        let edited = try await FastingTimer.edit(store: store, id: fast.id, start: now - 7200, end: nil, now: now)
        XCTAssertTrue(edited)
        let open = try await FastingTimer.state(store: store, now: now)
        XCTAssertEqual(open.running?.id, fast.id)
        XCTAssertNil(open.transitionAt)

        settings.autoEnd = true
        try await FastingTimer.configure(settings, store: store)
        let finished = try await FastingTimer.state(store: store, now: now)
        XCTAssertNil(finished.running)
        let untimed = try await FastingTimer.start(store: store, now: now, targetMinutes: nil)
        let later = try await FastingTimer.state(store: store, now: now + 48 * 3600)
        XCTAssertEqual(later.running?.id, untimed.id)
        XCTAssertNil(later.transitionAt)
    }

    func testEditingStartFinishesAtTheRevisedTarget() async throws {
        let now = 1_766_000_000
        let store = try await WhoopStore.inMemory()
        let fast = try await FastingTimer.start(store: store, now: now - 900, targetMinutes: 60)
        let edited = try await FastingTimer.edit(store: store, id: fast.id, start: now - 7200, end: nil, now: now)
        XCTAssertTrue(edited)
        let latest = try await store.latestFast()
        XCTAssertEqual(latest?.id, fast.id)
        XCTAssertEqual(latest?.endTs, now - 3600)
    }

    func testZeroLeadRemindersFireAtTheStartAndTargetEnd() {
        let start = 1_766_000_000
        let due = start + 900
        let end = due + 16 * 3600
        let scheduled = FastingTimer.reminders(running: nil, due: due, next: nil, targetMinutes: 960,
                                               startLead: 0, endLead: 0, now: start)
        XCTAssertEqual(scheduled.map(\.fire), [due, end])
        let running = FastingWindow(startTs: due, targetMinutes: 960, createdTs: due)
        let delivered = FastingTimer.reminders(running: running, due: nil, next: nil, targetMinutes: 960,
                                               startLead: nil, endLead: 0, now: end + 1)
        XCTAssertEqual(delivered.map(\.fire), [end])
        let expired = FastingTimer.reminders(running: running, due: nil, next: nil, targetMinutes: 960,
                                             startLead: nil, endLead: 0, now: end + 31)
        XCTAssertTrue(expired.isEmpty)
    }

    func testRemindersFollowScheduledStartAndManualChanges() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.beforeBed = true
        try await FastingTimer.configure(settings, store: store)
        let now = 1_766_000_000
        let due = now + 900
        try await store.setCoreSetting("fasting.bedDue", Double(due))
        let pending = try await FastingTimer.state(store: store, now: now, startLead: 15, endLead: 10)
        XCTAssertEqual(pending.alerts.map(\.fire), [now, due + 16 * 3600 - 600])
        let active = try await FastingTimer.state(store: store, now: due, startLead: 15, endLead: 10)
        XCTAssertEqual(active.alerts, Array(pending.alerts.dropFirst()))
        let repeated = try await FastingTimer.state(store: store, now: due + 1, startLead: 15, endLead: 10)
        XCTAssertEqual(repeated.alerts, active.alerts)
        try await FastingTimer.setTarget(store: store, minutes: 720)
        let revised = try await FastingTimer.state(store: store, now: due + 2, endLead: 5)
        XCTAssertEqual(revised.alerts.map(\.fire), [due + 12 * 3600 - 300])
        try await FastingTimer.setTarget(store: store, minutes: nil)
        let untimed = try await FastingTimer.state(store: store, now: due + 3, endLead: 5)
        XCTAssertTrue(untimed.alerts.isEmpty)
        try await FastingTimer.stop(store: store, at: due + 120)
        let stopped = try await FastingTimer.state(store: store, now: due + 120, startLead: 15, endLead: 5)
        XCTAssertEqual(stopped.alerts.map(\.event), [due + 120 + 8 * 3600])
        let disabled = try await FastingTimer.state(store: store, now: due + 120)
        XCTAssertTrue(disabled.alerts.isEmpty)
    }

    func testBedtimeDeadlineWithoutDinnerStartsOnceEvenOnLateRefresh() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.beforeBed = true
        settings.leadMinutes = 47
        try await FastingTimer.configure(settings, store: store)
        let saved = try await FastingTimer.automation(store: store)
        XCTAssertEqual(saved.leadMinutes, 45)
        let pending = try await FastingTimer.refresh(store: store, now: 1_766_000_000) { 30 }
        let due = try XCTUnwrap(pending)
        let clock = Calendar.current.dateComponents([.hour, .minute], from: Date(timeIntervalSince1970: Double(due)))
        XCTAssertEqual(clock.hour, 23)
        XCTAssertEqual(clock.minute, 45)
        try await FastingTimer.refresh(store: store, now: due + 120)
        let running = try await store.runningFast()
        XCTAssertEqual(running?.startTs, due)
        try await FastingTimer.stop(store: store, at: due + 180)
        let next = try await FastingTimer.refresh(store: store, now: due + 180) { 30 }
        XCTAssertTrue(try XCTUnwrap(next) > due + 180)
        settings.beforeBed = false
        try await FastingTimer.configure(settings, store: store)
        let cancelled = try await FastingTimer.refresh(store: store, now: due + 181) { 30 }
        XCTAssertNil(cancelled)
    }

    func testEarlierDinnerWinsUnlessRemovedBeforeTheDeadline() async throws {
        for remove in [false, true] {
            let store = try await WhoopStore.inMemory()
            var settings = FastingTimer.Automation()
            settings.beforeBed = true
            settings.afterDinner = true
            try await FastingTimer.configure(settings, store: store)
            let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date(), meal: .dinner)
            await FoodLog.save(store: store, [dinner])
            let now = Int(Date().timeIntervalSince1970)
            let bed = now + 3600
            try await store.setCoreSetting("fasting.bedDue", Double(bed))
            let pending = try await FastingTimer.refresh(store: store, now: now)
            let due = try XCTUnwrap(pending)
            XCTAssertTrue(due < bed)
            if remove { _ = try await store.deleteFoodLogEntries(ids: [dinner.id]) }
            try await FastingTimer.refresh(store: store, now: bed + 10)
            let running = try await store.runningFast()
            XCTAssertEqual(running?.startTs, remove ? bed : due)
        }
    }

    func testDinnerDelaySurvivesLateRefreshAndDoesNotDuplicateTheFast() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        settings.delayMinutes = 10
        try await FastingTimer.configure(settings, store: store)
        let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date(), meal: .dinner)
        let saved = await FoodLog.save(store: store, [dinner])
        XCTAssertTrue(saved)
        let now = Int(Date().timeIntervalSince1970)
        let pending = try await FastingTimer.refresh(store: store, now: now)
        let due = try XCTUnwrap(pending)
        XCTAssertEqual(Double(due - now), 600, accuracy: 2)
        try await FastingTimer.refresh(store: store, now: due - 1)
        let early = try await store.runningFast()
        XCTAssertNil(early)
        try await FastingTimer.refresh(store: store, now: due + 120)
        let running = try await store.runningFast()
        XCTAssertEqual(running?.startTs, due)
        try await FastingTimer.stop(store: store, at: due + 180)
        try await FastingTimer.refresh(store: store, now: due + 240)
        let again = try await store.runningFast()
        XCTAssertNil(again)
    }

    func testAutomaticEndingIgnoresEditsAndUsesTheMealTime() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.endWithFood = true
        try await FastingTimer.configure(settings, store: store)
        let meal = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date().addingTimeInterval(-60), meal: .lunch)
        await FoodLog.save(store: store, [meal])
        let fast = try await FastingTimer.start(store: store, now: meal.loggedAt - 600, targetMinutes: nil)
        var edit = meal
        edit.name = "Pea soup"
        await FoodLog.save(store: store, [edit])
        let stillRunning = try await store.runningFast()
        XCTAssertEqual(stillRunning?.id, fast.id)
        edit.id = UUID().uuidString
        await FoodLog.save(store: store, [edit])
        let ended = try await store.latestFast()
        XCTAssertEqual(ended?.endTs, meal.loggedAt)
        XCTAssertNil(ended?.mealAt)
    }

    func testTurningOffDinnerStartCancelsThePendingFast() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        try await FastingTimer.configure(settings, store: store)
        let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date(), meal: .dinner)
        await FoodLog.save(store: store, [dinner])
        settings.afterDinner = false
        try await FastingTimer.configure(settings, store: store)
        try await FastingTimer.refresh(store: store, now: dinner.loggedAt + 3600)
        let running = try await store.runningFast()
        XCTAssertNil(running)
    }

    func testDinnerDelayChangesAndManualStartSupersedesPendingStart() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        try await FastingTimer.configure(settings, store: store)
        let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date(), meal: .dinner)
        await FoodLog.save(store: store, [dinner])
        let first = try await FastingTimer.refresh(store: store, now: dinner.loggedAt)
        settings.delayMinutes = 5
        try await FastingTimer.configure(settings, store: store)
        let revised = try await FastingTimer.refresh(store: store, now: dinner.loggedAt)
        XCTAssertEqual(try XCTUnwrap(first) - 600, revised)
        try await FastingTimer.start(store: store, now: dinner.loggedAt, targetMinutes: 720)
        try await FastingTimer.stop(store: store, at: dinner.loggedAt + 120)
        try await FastingTimer.refresh(store: store, now: dinner.loggedAt + 3600)
        let running = try await store.runningFast()
        XCTAssertNil(running)
    }

    func testImmediateDinnerStartExcludesPastDaysAndUsesConfiguredTarget() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        settings.delayMinutes = 0
        settings.targetHours = 18
        try await FastingTimer.configure(settings, store: store)
        let now = Int(Date().timeIntervalSince1970)
        try await FastingTimer.start(store: store, now: now - 3600, targetMinutes: 720)
        try await FastingTimer.stop(store: store, at: now - 600)
        let old = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date().addingTimeInterval(-172800), meal: .dinner)
        await FoodLog.save(store: store, [old])
        let early = try await store.runningFast()
        XCTAssertNil(early)
        let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: Date(), meal: .dinner)
        await FoodLog.save(store: store, [dinner])
        let running = try await store.runningFast()
        XCTAssertEqual(running?.targetMinutes, 1080)
        XCTAssertNil(running?.mealAt)
    }

    func testAfterDinnerSnackResetsTheStartDelay() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        try await FastingTimer.configure(settings, store: store)
        let date = try XCTUnwrap(StoreReader.localDay(fromKey: "2026-01-15")).addingTimeInterval(19 * 3600)
        let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: date, meal: .dinner)
        let snack = FoodLog.quickEntry(name: "Apple", kcal: 80, at: date.addingTimeInterval(600), meal: .snack)
        let lunch = FoodLog.quickEntry(name: "Soup", kcal: 200, at: date.addingTimeInterval(-3600), meal: .lunch)

        for entry in [dinner, snack] {
            _ = try await store.saveFoodLogChanges([entry])
            try await FastingTimer.foodLogged(store: store, entries: [entry], now: entry.loggedAt)
        }
        _ = try await store.saveFoodLogChanges([lunch])
        try await FastingTimer.foodLogged(store: store, entries: [lunch], now: snack.loggedAt + 60)
        let state = try await FastingTimer.state(store: store, now: dinner.loggedAt + 900)
        XCTAssertNil(state.running)
        XCTAssertEqual(state.due, snack.loggedAt + 900)
    }

    func testSnackThatAutoEndsTheFastSchedulesAnotherStart() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        settings.endWithFood = true
        try await FastingTimer.configure(settings, store: store)
        let date = try XCTUnwrap(StoreReader.localDay(fromKey: "2026-01-15")).addingTimeInterval(19 * 3600)
        let dinner = FoodLog.quickEntry(name: "Soup", kcal: 200, at: date, meal: .dinner)
        let snack = FoodLog.quickEntry(name: "Apple", kcal: 80, at: date.addingTimeInterval(1800), meal: .snack)
        for entry in [dinner, snack] {
            _ = try await store.saveFoodLogChanges([entry])
            try await FastingTimer.foodLogged(store: store, entries: [entry], now: entry.loggedAt)
        }
        let state = try await FastingTimer.state(store: store, now: snack.loggedAt)
        XCTAssertNil(state.running)
        XCTAssertEqual(state.due, snack.loggedAt + 900)
        let last = try await store.latestFast()
        XCTAssertEqual(last?.endTs, snack.loggedAt)
    }

    func testAdditionalDinnerItemsResetDelayAndFoodStillPromptsByDefault() async throws {
        let store = try await WhoopStore.inMemory()
        var settings = FastingTimer.Automation()
        settings.afterDinner = true
        try await FastingTimer.configure(settings, store: store)
        let date = Date(timeIntervalSince1970: 1_766_000_000)
        let first = FoodLog.quickEntry(name: "Soup", kcal: 200, at: date, meal: .dinner)
        let second = FoodLog.quickEntry(name: "Bread", kcal: 100, at: date.addingTimeInterval(60), meal: .dinner)
        _ = try await store.saveFoodLogChanges([first, second])
        try await FastingTimer.foodLogged(store: store, entries: [first], now: first.loggedAt)
        try await FastingTimer.foodLogged(store: store, entries: [second], now: second.loggedAt)
        let due = second.loggedAt + 900
        let pending = try await FastingTimer.refresh(store: store, now: due - 60)
        XCTAssertEqual(pending, due)
        let snack = FoodLog.quickEntry(name: "Apple", kcal: 80, at: date.addingTimeInterval(1200), meal: .snack)
        try await FastingTimer.foodLogged(store: store, entries: [snack], now: snack.loggedAt)
        let question = try await pendingQuestion(store: store)
        XCTAssertEqual(question?.startTs, due)
        XCTAssertEqual(question?.mealAt, snack.loggedAt)
    }

    func testHistoryShowsAnEditedFastThatEndedBeforeFoodDayRollover() async throws {
        let store = try await WhoopStore.inMemory()
        let today = try XCTUnwrap(StoreReader.localDay(fromKey: "2026-01-15"))
        let midnight = Int(today.timeIntervalSince1970)
        let now = midnight + 14 * 3600
        let fast = try await FastingTimer.start(store: store, now: midnight - 10 * 3600, targetMinutes: 720)
        let edited = try await FastingTimer.edit(store: store, id: fast.id, start: midnight - 10 * 3600,
                                                end: nil, now: now)
        XCTAssertTrue(edited)

        for day in ["2026-01-14", "2026-01-15"] {
            let history = try await FastingTimer.history(store: store, day: day)
            XCTAssertEqual(history.map(\.id), [fast.id])
            XCTAssertEqual(history.first?.endTs, midnight + 2 * 3600)
        }
        let deleted = await FastingTimer.delete(store: store, id: fast.id)
        XCTAssertTrue(deleted)
        let history = try await FastingTimer.history(store: store, day: "2026-01-15")
        XCTAssertTrue(history.isEmpty)
    }

    func testHistoryIncludesBothEndpointsAcrossMidnight() async throws {
        let store = try await WhoopStore.inMemory()
        let date = try XCTUnwrap(StoreReader.localDay(fromKey: "2026-01-15"))
        let boundary = Int(date.timeIntervalSince1970)
        let fast = try await FastingTimer.start(store: store, now: boundary - 3600, targetMinutes: 960)
        try await FastingTimer.stop(store: store, at: boundary - 1)
        let previous = try await FastingTimer.history(store: store, day: "2026-01-14")
        XCTAssertEqual(previous.map(\.id), [fast.id])
        let edited = try await FastingTimer.edit(store: store, id: fast.id, start: boundary - 7200,
                                                end: boundary, now: boundary + 600)
        XCTAssertTrue(edited)
        let old = try await FastingTimer.history(store: store, day: "2026-01-14")
        XCTAssertEqual(old.map(\.id), [fast.id])
        let current = try await FastingTimer.history(store: store, day: "2026-01-15")
        XCTAssertEqual(current.map(\.id), [fast.id])
        XCTAssertEqual(current.first?.seconds, 7200)
        let second = try await FastingTimer.start(store: store, now: boundary + 60, targetMinutes: nil)
        try await FastingTimer.stop(store: store, at: boundary + 300)
        let both = try await FastingTimer.history(store: store, day: "2026-01-15")
        XCTAssertEqual(both.map(\.id), [second.id, fast.id])
        let overlap = try await FastingTimer.edit(store: store, id: fast.id, start: boundary - 7200,
                                                 end: boundary + 120, now: boundary + 600)
        XCTAssertEqual(overlap, false)
        _ = await FastingTimer.delete(store: store, id: second.id)
        let remaining = try await FastingTimer.history(store: store, day: "2026-01-15")
        XCTAssertEqual(remaining, current)
    }

    func testAFastIsNotAVoiceTheDialSilences() {
        XCTAssertTrue(NotificationExemption.allCases.contains(.fastingTimer))
        XCTAssertFalse(UndoDelete.needsConfirmation(.fast, count: 1))
    }
}
