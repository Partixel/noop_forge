import Foundation
import GRDB

// MARK: - Fasting timer (migration v126)
//
// One row per fast the wearer started. A fast that runs has no `endTs`; there is at most one. The store keeps rows
// only: when a fast may start, how it ends after a meal and what is shown are StrandCore's `FastingTimer`.
//
// Analysis migration required: no. The rows are the wearer's own input and nothing is derived from them.

/// One fast: when it started, when it ended (nil while it runs) and the length the wearer aimed for, if any.
public struct FastingWindow: Equatable, Codable, Sendable, Identifiable {
    public let id: String
    public var startTs: Int
    public var endTs: Int?
    /// The length aimed for, in minutes; nil for a fast without one.
    public var targetMinutes: Int?
    /// The first meal logged during the fast while its question is unanswered.
    public var mealAt: Int?
    /// Whether the wearer was asked if the meal ends the fast. Asked once per fast.
    public var endAsked: Bool
    public var createdTs: Int

    public init(id: String = UUID().uuidString, startTs: Int, endTs: Int? = nil, targetMinutes: Int? = nil,
                mealAt: Int? = nil, endAsked: Bool = false, createdTs: Int) {
        self.id = id
        self.startTs = startTs
        self.endTs = endTs
        self.targetMinutes = targetMinutes
        self.mealAt = mealAt
        self.endAsked = endAsked
        self.createdTs = createdTs
    }

    public var isRunning: Bool { endTs == nil }
}

extension WhoopStore {

    /// The fast that runs now, if any: the latest one without an end.
    public func runningFast() async throws -> FastingWindow? {
        try syncRead { db in
            try Row.fetchOne(db, sql: "SELECT * FROM fastingWindow WHERE endTs IS NULL ORDER BY startTs DESC LIMIT 1")
                .map(Self.fastingWindow)
        }
    }

    /// Completed fasts with an end (or optionally a start) in the inclusive range, newest end first.
    public func endedFasts(from: Int, to: Int, includeStarts: Bool = false) async throws -> [FastingWindow] {
        try syncRead { db in
            try Row.fetchAll(db, sql: """
                SELECT * FROM fastingWindow WHERE endTs IS NOT NULL
                    AND (endTs BETWEEN ? AND ? OR (? AND startTs BETWEEN ? AND ?))
                ORDER BY endTs DESC
                """, arguments: [from, to, includeStarts, from, to]).map(Self.fastingWindow)
        }
    }

    /// The fast most recently started, running or ended: what the next fast offers as its length.
    public func latestFast() async throws -> FastingWindow? {
        try syncRead { db in
            try Row.fetchOne(db, sql: "SELECT * FROM fastingWindow ORDER BY startTs DESC LIMIT 1").map(Self.fastingWindow)
        }
    }

    public func fastingWindow(id: String) async throws -> FastingWindow? {
        try syncRead { db in
            try Row.fetchOne(db, sql: "SELECT * FROM fastingWindow WHERE id = ?", arguments: [id]).map(Self.fastingWindow)
        }
    }

    /// Read the controls and pending start from a single snapshot.
    public func fastingSettings() throws -> [String: Double] {
        try syncRead { db in try Self.fastingSettings(db) }
    }

    /// The zone history and deadline must come from the same snapshot.
    public func fastingSchedule() throws -> (settings: [String: Double], zones: String?) {
        try syncRead { db in
            let settings = try Self.fastingSettings(db)
            let zones = settings["fasting.beforeBed"] == 1 ? try Self.sleepZones(db) : nil
            return (settings, zones)
        }
    }

    private static func fastingSettings(_ db: Database) throws -> [String: Double] {
        let rows = try Row.fetchAll(db, sql: "SELECT key, value FROM coreSetting WHERE key GLOB 'fasting.*'")
        return Dictionary(uniqueKeysWithValues: rows.map { ($0["key"] as String, $0["value"] as Double) })
    }

    /// Save a delay change and its revised deadline together.
    public func setFastingSettings(_ values: [String: Double]) throws {
        try syncWrite { db in
            for (key, value) in values where key.hasPrefix("fasting.") {
                try db.execute(sql: "INSERT OR REPLACE INTO coreSetting (key, value) VALUES (?, ?)", arguments: [key, value])
            }
        }
    }

    /// A clock or settings change can invalidate a deadline while the sleep window is being read.
    public func saveBedtimeDeadline(_ deadline: Int, zones: String?, settings: [String: Double]) throws -> Bool {
        try syncWrite { db in
            guard try Self.sleepZones(db) == zones else { return false }
            let keys = ["fasting.beforeBed", "fasting.lead", "fasting.bedDue"]
            for key in keys {
                let current = try Double.fetchOne(db, sql: "SELECT value FROM coreSetting WHERE key = ?", arguments: [key])
                guard current == settings[key] else { return false }
            }
            guard try Int.fetchOne(db, sql: "SELECT 1 FROM fastingWindow WHERE endTs IS NULL LIMIT 1") == nil else {
                return false
            }
            try db.execute(sql: "INSERT OR REPLACE INTO coreSetting (key, value) VALUES ('fasting.bedDue', ?)",
                           arguments: [deadline])
            return true
        }
    }

    /// Consume a scheduled start and insert the window together. A worker and a foreground
    /// refresh may both have read the same deadline.
    public func beginFast(_ window: FastingWindow, scheduled: Int? = nil, bedtime: Bool = false) throws -> FastingWindow? {
        try syncWrite { db in
            if let scheduled {
                let pending = try Double.fetchOne(db, sql: "SELECT value FROM coreSetting WHERE key = ?",
                                                  arguments: [bedtime ? "fasting.bedDue" : "fasting.due"])
                guard pending == Double(scheduled) else { return nil }
            }
            try db.execute(sql: "DELETE FROM coreSetting WHERE key IN ('fasting.due', 'fasting.bedDue')")
            if let row = try Row.fetchOne(db, sql: "SELECT * FROM fastingWindow WHERE endTs IS NULL LIMIT 1") {
                return Self.fastingWindow(row)
            }
            try db.execute(sql: """
                INSERT INTO fastingWindow (id, startTs, targetMinutes, endAsked, createdTs)
                VALUES (?, ?, ?, 0, ?)
                """, arguments: [window.id, window.startTs, window.targetMinutes, window.createdTs])
            return window
        }
    }

    /// Writes `window`, replacing the row with the same id.
    public func saveFastingWindow(_ window: FastingWindow) async throws {
        try syncWrite { db in
            try db.execute(sql: """
                INSERT OR REPLACE INTO fastingWindow (id, startTs, endTs, targetMinutes, mealAt, endAsked, createdTs)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, arguments: [window.id, window.startTs, window.endTs, window.targetMinutes, window.mealAt,
                                 window.endAsked ? 1 : 0, window.createdTs])
        }
    }

    /// Finish an overdue timed fast at its target. The write also checks the current setting and target.
    public func finishFastAtTarget(now: Int) throws {
        try syncWrite { db in
            try db.execute(sql: """
                UPDATE fastingWindow SET endTs = startTs + targetMinutes * 60, mealAt = NULL
                WHERE endTs IS NULL AND targetMinutes > 0 AND startTs + targetMinutes * 60 <= ?
                    AND NOT EXISTS (SELECT 1 FROM coreSetting WHERE key = 'fasting.autoEnd' AND value = 0)
                """, arguments: [now])
        }
    }

    /// Move a running fast's start and finish it at its target if the revised end has passed.
    // Bind the edited ID, proposed end (or Int.max), then proposed start.
    private static let noOverlappingFast = """
        NOT EXISTS (
            SELECT 1 FROM fastingWindow WHERE id != ? AND startTs < ? AND (endTs IS NULL OR endTs > ?)
        )
        """

    public func editRunningFastStart(id: String, start: Int, now: Int) throws -> Bool {
        try syncWrite { db in
            guard let row = try Row.fetchOne(db, sql: "SELECT targetMinutes FROM fastingWindow WHERE id = ? AND endTs IS NULL",
                                             arguments: [id]) else { return false }
            let target: Int? = row["targetMinutes"]
            let autoEnd = try Double.fetchOne(db, sql: "SELECT value FROM coreSetting WHERE key = 'fasting.autoEnd'") != 0
            let end = target.flatMap { minutes -> Int? in
                let targetEnd = start + minutes * 60
                return autoEnd && minutes > 0 && targetEnd <= now ? targetEnd : nil
            }
            try db.execute(sql: """
                UPDATE fastingWindow SET startTs = ?, endTs = ?,
                    mealAt = CASE WHEN ? IS NOT NULL OR mealAt < ? THEN NULL ELSE mealAt END
                WHERE id = ? AND \(Self.noOverlappingFast)
                """, arguments: [start, end, end, start, id, id, end ?? Int.max, start])
            return db.changesCount == 1
        }
    }

    /// Update only a completed fast. Check for overlap in the same transaction as the edit.
    public func editEndedFast(id: String, start: Int, end: Int) throws -> Bool {
        try syncWrite { db in
            try db.execute(sql: """
                UPDATE fastingWindow SET startTs = ?, endTs = ?
                WHERE id = ? AND endTs IS NOT NULL AND \(Self.noOverlappingFast)
                """, arguments: [start, end, id, id, end, start])
            return db.changesCount == 1
        }
    }

    /// Removes the fast with `id`. True when a row went.
    @discardableResult
    public func deleteFastingWindow(id: String) async throws -> Bool {
        try syncWrite { db in
            try db.execute(sql: "DELETE FROM fastingWindow WHERE id = ?", arguments: [id])
            return db.changesCount > 0
        }
    }

    static func fastingWindow(_ row: Row) -> FastingWindow {
        FastingWindow(id: row["id"], startTs: row["startTs"], endTs: row["endTs"], targetMinutes: row["targetMinutes"],
                      mealAt: row["mealAt"], endAsked: (row["endAsked"] as Int?) == 1, createdTs: row["createdTs"])
    }
}
