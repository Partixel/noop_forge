import XCTest
import StrandAnalytics
@testable import StrandCore
import WhoopStore

final class SleepZoneTests: XCTestCase {
    private let day = 1_735_689_600 // 2025-01-01 00:00 UTC
    private let home = TimeZone(secondsFromGMT: 0)!
    private let west = TimeZone(identifier: "America/Los_Angeles")!

    func testLocalNightsAcrossTripsAndReturn() throws {
        var history = SleepZones()
        var nights: [(start: Int, end: Int)] = []
        for (index, zone) in [home, west, TimeZone(identifier: "Asia/Kolkata")!, home].enumerated() {
            let arrival = day + index * 5 * 86400
            XCTAssertTrue(history.observe(zone, now: arrival, previous: .init()))
            let raw = String(decoding: try JSONEncoder().encode(history), as: UTF8.self)
            let saved = SleepZones.read(raw)
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = zone
            let window = SleepWindow.resolve(nights: nights, now: arrival, calendar: calendar,
                                             zoneAt: { saved.zone(at: $0, fallback: zone) })
            let offset = zone.secondsFromGMT(for: Date(timeIntervalSince1970: Double(arrival)))
            let bedtime = arrival + 20 * 3600 - offset
            if index > 0 {
                XCTAssertEqual(window, SleepWindow(bedtimeMinute: 1200, wakeMinute: 360, source: .measured))
                let settings = QuietHours.Settings(enabled: true, times: .sleep)
                XCTAssertFalse(QuietHours.isAlertQuiet(at: bedtime - 1, settings: settings, sleep: window, calendar: calendar))
                XCTAssertTrue(QuietHours.isAlertQuiet(at: bedtime, settings: settings, sleep: window, calendar: calendar))
            }
            for i in 0..<3 {
                let start = bedtime + i * 86400
                nights.append((start, start + 10 * 3600))
            }
        }
    }

    func testSpringClockChangeKeepsBedtimeAndAfterMidnightLead() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let midnight = day + 88 * 86400 // March 30, clocks advance at 01:00 UTC.
        let next = FastingTimer.bedtimeStart(now: midnight, minute: 1200, lead: 240, calendar: calendar)
        XCTAssertEqual(next, midnight + 15 * 3600)
        let late = FastingTimer.bedtimeStart(now: midnight, minute: 25, lead: 240, calendar: calendar)
        XCTAssertEqual(late, midnight + 19 * 3600 + 25 * 60)
    }

    func testStaleBedtimeReadCannotRestoreDeadlineAfterTravel() async throws {
        let store = try await WhoopStore.inMemory()
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = home
        _ = try await SleepWindowRead.observeZone(store: store, zone: home, now: day)
        var settings = FastingTimer.Automation()
        settings.beforeBed = true
        try await FastingTimer.configure(settings, store: store)

        let stale = try await FastingTimer.state(store: store, now: day, calendar: calendar) {
            _ = try? await SleepWindowRead.observeZone(store: store, zone: self.west, now: self.day + 60)
            return 1200
        }
        XCTAssertNil(stale.due)
        let values = try await store.fastingSettings()
        XCTAssertNil(values["fasting.bedDue"])
        calendar.timeZone = west
        let refreshed = try await FastingTimer.state(store: store, now: day + 60, calendar: calendar) { 1200 }
        XCTAssertEqual(refreshed.due, day + 86400)

        let changed = try await SleepWindowRead.observeZone(store: store, zone: west, now: day + 120)
        XCTAssertFalse(changed)
        let unchanged = try await FastingTimer.state(store: store, now: day + 120, calendar: calendar) { 1300 }
        XCTAssertEqual(unchanged.due, refreshed.due)
    }

    func testZoneChangeLeavesDinnerDeadlineAlone() async throws {
        let store = try await WhoopStore.inMemory()
        _ = try await SleepWindowRead.observeZone(store: store, zone: home, now: day)
        try await store.setCoreSetting("fasting.due", Double(day + 600))
        try await store.setCoreSetting("fasting.bedDue", Double(day + 3600))
        _ = try await SleepWindowRead.observeZone(store: store, zone: west, now: day + 60)
        let values = try await store.fastingSettings()
        XCTAssertEqual(values["fasting.due"], Double(day + 600))
        XCTAssertNil(values["fasting.bedDue"])
    }

    func testDetectedTripSeedsOlderNights() {
        let trip = JetLag.Trip(id: "trip", homeOffsetMinutes: 0, destinationOffsetMinutes: -480,
                               startDay: "2025-01-01", createdAt: day, source: .detected)
        var history = SleepZones()
        XCTAssertTrue(history.observe(west, now: day + 3600, previous: .init(trip: trip)))
        XCTAssertEqual(history.zone(at: day - 1, fallback: west), home)
        XCTAssertEqual(history.zone(at: day, fallback: home), west)
    }

    func testZoneChangeMovesBedtimeStartAndAlertsButKeepsRunningFast() async throws {
        let store = try await WhoopStore.inMemory()
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = home
        _ = try await SleepWindowRead.observeZone(store: store, zone: home, now: day)
        var settings = FastingTimer.Automation()
        settings.beforeBed = true
        try await FastingTimer.configure(settings, store: store)
        let initial = try await FastingTimer.state(store: store, now: day, calendar: calendar) { 1200 }
        XCTAssertEqual(initial.due, day + 16 * 3600)
        let arrival = day + 12 * 3600
        calendar.timeZone = west
        _ = try await SleepWindowRead.observeZone(store: store, zone: west, now: arrival)
        let moved = try await FastingTimer.state(store: store, now: arrival, startLead: 15, endLead: 15,
                                                 calendar: calendar) { 1200 }
        let start = day + 24 * 3600
        XCTAssertEqual(moved.due, start)
        XCTAssertEqual(moved.alerts.map(\.fire), [start - 900, start + 16 * 3600 - 900])
        let active = try await FastingTimer.state(store: store, now: start, calendar: calendar) { 1200 }
        XCTAssertEqual(active.running?.startTs, start)
        _ = try await SleepWindowRead.observeZone(store: store, zone: home, now: start + 3600)
        let returned = try await FastingTimer.state(store: store, now: start + 3600, endLead: 15)
        XCTAssertEqual(returned.running?.id, active.running?.id)
        XCTAssertEqual(returned.alerts.first?.fire, start + 16 * 3600 - 900)
    }
}
