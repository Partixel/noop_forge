import Foundation
import StrandAnalytics
import WhoopStore

/// Clock zones observed during the sleep window lookback. The first entry covers older, undated history.
struct SleepZones: Codable, Sendable {
    struct Change: Codable, Sendable {
        let at: Int
        let zone: TimeZone
    }

    var changes: [Change] = []

    static func read(_ raw: String?) -> SleepZones {
        guard let raw, let history = try? JSONDecoder().decode(Self.self, from: Data(raw.utf8)) else { return Self() }
        return history
    }

    mutating func observe(_ zone: TimeZone, now: Int, previous: JetLag.State) -> Bool {
        guard changes.last?.zone != zone, now >= (changes.last?.at ?? 0) else { return false }
        var effectiveAt = now
        if changes.isEmpty {
            let offset = zone.secondsFromGMT(for: Date(timeIntervalSince1970: Double(now))) / 60
            if let trip = previous.trip, trip.source == .detected, trip.createdAt <= now,
               trip.destinationOffsetMinutes == offset, let home = TimeZone(secondsFromGMT: trip.homeOffsetMinutes * 60) {
                changes.append(Change(at: 0, zone: home))
                effectiveAt = trip.createdAt
            } else if let last = previous.settledOffsetMinutes, last != offset, let home = TimeZone(secondsFromGMT: last * 60) {
                changes.append(Change(at: 0, zone: home))
            }
        }
        changes.append(Change(at: effectiveAt, zone: zone))
        let cutoff = now - (UsualSleepWindow.nightsConsidered + 3) * 86400
        if let index = changes.lastIndex(where: { $0.at <= cutoff }) { changes.removeFirst(index) }
        return true
    }

    func zone(at instant: Int, fallback: TimeZone) -> TimeZone {
        changes.last(where: { $0.at <= instant })?.zone ?? changes.first?.zone ?? fallback
    }
}

/// The sleep window read from the store (`SleepWindow`): the main nights of the last two weeks and a little more,
/// resolved as of `now`, with the alarm's wake time and the sleep need as the fallback the caller knows. One read for
/// both phones (Apple: `Repository.sleepWindow`, Android: the core op `sleep.window`).
public enum SleepWindowRead {
    /// Called on foreground and when the phone announces a zone change.
    public static func observeZone(store: WhoopStore, zone: TimeZone, now: Int) async throws -> Bool {
        let raw = try await store.sleepZones()
        var history = SleepZones.read(raw)
        guard history.changes.last?.zone != zone else { return false }
        let previous = history.changes.isEmpty ? await JetLagBook(store: store).state() : JetLag.State()
        guard history.observe(zone, now: now, previous: previous) else { return false }
        let value = String(decoding: try JSONEncoder().encode(history), as: UTF8.self)
        return try await store.updateSleepZones(previous: raw, value: value, now: now)
    }

    public static func current(reader: StoreReader, now: Int = Int(Date().timeIntervalSince1970),
                               alarmWakeMinute: Int? = nil, sleepNeedMinutes: Int? = nil,
                               calendar: Calendar = .current) async -> SleepWindow {
        let from = now - (UsualSleepWindow.nightsConsidered + 2) * 86_400
        let nights = await EnergyModelRefresh.sleepIntervals(reader: reader, from: from, to: now)
        let history = SleepZones.read(try? await reader.store.sleepZones())
        let zoneAt: ((Int) -> TimeZone)? = history.changes.isEmpty ? nil
            : { history.zone(at: $0, fallback: calendar.timeZone) }
        return SleepWindow.resolve(nights: nights, now: now, alarmWakeMinute: alarmWakeMinute,
                                   sleepNeedMinutes: sleepNeedMinutes, calendar: calendar, zoneAt: zoneAt)
    }
}

/// The wake the strap's data confirms for the quiet hours' "end when awake" (`QuietHours.confirmedWake`, PR #124): the
/// main nights (split sleep grouped, naps left out) and the five-minute pulse buckets after the latest one, read from
/// the store. One read for both phones (Apple: `SleepWindowProvider.refresh`, Android: the core op
/// `notify.confirmedWake`).
public enum QuietWakeRead {
    public static func confirmedWake(reader: StoreReader, windowStart: Int, now: Int = Int(Date().timeIntervalSince1970),
                                     offsetSec: Int = TimeZone.current.secondsFromGMT()) async -> Int? {
        guard now - windowStart >= QuietHours.wakeConfirmSeconds else { return nil }
        let sessions = await reader.allSleepSessions(from: windowStart - 86_400, to: now)
        let habitual = await reader.habitualMidsleepSec(from: now - 4000 * 86_400, to: now + 86_400, offsetSec: offsetSec)
        let nights = SleepNight.days(sessions).compactMap { day -> (start: Int, end: Int)? in
            SleepNight.main(day, offsetSec: offsetSec, habitualMidsleepSec: habitual).map { (start: $0.onset, end: $0.wake) }
        }
        guard let latest = nights.max(by: { $0.end < $1.end }), latest.end > windowStart else { return nil }
        let to = min(now, latest.end + 2 * QuietHours.wakeConfirmSeconds)
        let pulse = await reader.hrBuckets(from: latest.end, to: to, bucketSeconds: 300).map { (ts: $0.ts, bpm: Int($0.bpm)) }
        return QuietHours.confirmedWake(windowStart: windowStart, now: now, nights: nights, heartRate: pulse)
    }
}
