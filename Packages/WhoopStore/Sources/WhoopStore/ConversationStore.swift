import Foundation
import GRDB

/// One thing the app said or asked on its own (`conversationEntry`, GRDB v125): which voice, about what, at which
/// moment of the day, whether the wearer saw it, answered it, acted on it or put it away. The conversation ledger of
/// the "lebendig" plan (2026-12-17) reads these rows to decide whether a voice may speak at all, so one morning has
/// one voice, a topic the wearer keeps putting away rests, and a fact is said once. No words are kept: the row says
/// THAT something was said, never what, so coach texts stay out of the backup the database travels in.
public struct ConversationEntryRow: Equatable, Codable, Sendable {
    /// Stable per utterance: the voice and the moment it belongs to (`morningTalk.2026-12-17`,
    /// `workoutMoment.1765980000`), so showing the same card again is the same row.
    public var id: String
    /// The voice (`morningTalk`, `morningLetter`, `coachCheckIn`, ...).
    public var kind: String
    /// What it is about, for fatigue: a topic the wearer puts away three times running rests.
    public var topic: String
    /// `morning`, `day`, `afterWorkout`, `evening` or `event`.
    public var moment: String
    /// `card`, `push`, `cover`, `sheet`, `inbox` or `timeline`.
    public var channel: String
    /// The logical day it was said on.
    public var day: String
    /// One fact said by several voices (`night.bad.2026-12-17`), so the second one stays silent.
    public var factKey: String?
    public var saidAt: Int
    public var seenAt: Int?
    public var answeredAt: Int?
    /// The wearer's answer in the voice's own terms (`2`, `hard`, `yes`).
    public var answer: String?
    public var actedAt: Int?
    public var dismissedAt: Int?

    public init(id: String, kind: String, topic: String, moment: String, channel: String, day: String,
                factKey: String? = nil, saidAt: Int, seenAt: Int? = nil, answeredAt: Int? = nil, answer: String? = nil,
                actedAt: Int? = nil, dismissedAt: Int? = nil) {
        self.id = id; self.kind = kind; self.topic = topic; self.moment = moment; self.channel = channel
        self.day = day; self.factKey = factKey; self.saidAt = saidAt; self.seenAt = seenAt
        self.answeredAt = answeredAt; self.answer = answer; self.actedAt = actedAt; self.dismissedAt = dismissedAt
    }
}

extension WhoopStore {
    /// The entries said on or after `fromDay` (a logical day key), oldest first.
    public func conversationEntries(fromDay: String) async throws -> [ConversationEntryRow] {
        try syncRead { db in
            try Row.fetchAll(db, sql: "SELECT * FROM conversationEntry WHERE day >= ? ORDER BY saidAt, id",
                             arguments: [fromDay]).map(Self.conversationRow)
        }
    }

    /// One entry by id.
    public func conversationEntry(id: String) async throws -> ConversationEntryRow? {
        try syncRead { db in
            try Row.fetchOne(db, sql: "SELECT * FROM conversationEntry WHERE id = ?", arguments: [id])
                .map(Self.conversationRow)
        }
    }

    /// Writes an entry that was said, keeping what an earlier write of the same id already recorded (seen, answered,
    /// acted, put away): saying the same card again never wipes the wearer's reaction to it.
    public func recordConversation(_ e: ConversationEntryRow) async throws {
        try syncWrite { db in try Self.insertConversation(db, e) }
    }

    /// Reads the entries said on or after `fromDay` and the wearer's choices, lets `decide` answer from them, and
    /// records the entry it returns, all in one write transaction: two voices asking at once cannot both read the
    /// moment free and both take it.
    public func decideConversation<T: Sendable>(
        fromDay: String,
        _ decide: @Sendable ([ConversationEntryRow], [String: String]) -> (T, ConversationEntryRow?)
    ) async throws -> T {
        try syncWrite { db in
            let entries = try Row.fetchAll(db, sql: "SELECT * FROM conversationEntry WHERE day >= ? ORDER BY saidAt, id",
                                           arguments: [fromDay]).map(Self.conversationRow)
            var prefs: [String: String] = [:]
            for r in try Row.fetchAll(db, sql: "SELECT key, value FROM conversationPreference") { prefs[r["key"]] = r["value"] }
            let (answer, record) = decide(entries, prefs)
            if let record { try Self.insertConversation(db, record) }
            return answer
        }
    }

    static func insertConversation(_ db: Database, _ e: ConversationEntryRow) throws {
        try db.execute(sql: """
            INSERT INTO conversationEntry
              (id, kind, topic, moment, channel, day, factKey, saidAt, seenAt, answeredAt, answer, actedAt, dismissedAt)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
              seenAt = COALESCE(conversationEntry.seenAt, excluded.seenAt),
              answeredAt = COALESCE(excluded.answeredAt, conversationEntry.answeredAt),
              answer = COALESCE(excluded.answer, conversationEntry.answer),
              actedAt = COALESCE(excluded.actedAt, conversationEntry.actedAt),
              dismissedAt = COALESCE(excluded.dismissedAt, conversationEntry.dismissedAt)
            """, arguments: [e.id, e.kind, e.topic, e.moment, e.channel, e.day, e.factKey, e.saidAt, e.seenAt,
                             e.answeredAt, e.answer, e.actedAt, e.dismissedAt])
    }

    /// Marks a reaction on an entry already said. `nil` arguments leave the stored value alone; a missing id is a
    /// no-op (the voice never spoke, so there is nothing to react to).
    public func markConversation(id: String, seenAt: Int? = nil, answeredAt: Int? = nil, answer: String? = nil,
                                 actedAt: Int? = nil, dismissedAt: Int? = nil) async throws {
        try syncWrite { db in
            try db.execute(sql: """
                UPDATE conversationEntry SET
                  seenAt = COALESCE(seenAt, ?),
                  answeredAt = COALESCE(?, answeredAt),
                  answer = COALESCE(?, answer),
                  actedAt = COALESCE(?, actedAt),
                  dismissedAt = COALESCE(?, dismissedAt)
                WHERE id = ?
                """, arguments: [seenAt, answeredAt, answer, actedAt, dismissedAt, id])
        }
    }

    /// Removes one entry: the wearer took a rating back. A missing id is a no-op.
    public func removeConversation(id: String) async throws {
        try syncWrite { db in
            try db.execute(sql: "DELETE FROM conversationEntry WHERE id = ?", arguments: [id])
        }
    }

    /// Drops entries said before `day`, keeping the ledger to the window its rules read.
    public func pruneConversation(beforeDay day: String) async throws {
        try syncWrite { db in
            try db.execute(sql: "DELETE FROM conversationEntry WHERE day < ?", arguments: [day])
        }
    }

    /// The wearer's standing choices about the voices (`conversationPreference`): the dial, a pause, a voice turned
    /// off or made rarer, something learned that the wearer called untrue or asked the app to forget.
    public func conversationPreferences() async throws -> [String: String] {
        try syncRead { db in
            var out: [String: String] = [:]
            for r in try Row.fetchAll(db, sql: "SELECT key, value FROM conversationPreference") {
                out[r["key"]] = r["value"]
            }
            return out
        }
    }

    public func sleepZones() throws -> String? {
        try syncRead { db in try Self.sleepZones(db) }
    }

    private static func sleepZones(_ db: Database) throws -> String? {
        try String.fetchOne(db, sql: "SELECT value FROM conversationPreference WHERE key = 'sleep.zones'")
    }

    /// Commit the zone observation and invalidate only the pending bedtime start in one transaction.
    public func updateSleepZones(previous: String?, value: String, now: Int) throws -> Bool {
        try syncWrite { db in
            guard try Self.sleepZones(db) == previous else { return false }
            try db.execute(sql: "INSERT OR REPLACE INTO conversationPreference (key, value) VALUES ('sleep.zones', ?)",
                           arguments: [value])
            try db.execute(sql: "DELETE FROM coreSetting WHERE key = 'fasting.bedDue' AND value > ?",
                           arguments: [previous == nil ? now : 0])
            return true
        }
    }

    /// Sets one preference; `nil` removes it.
    public func setConversationPreference(_ key: String, _ value: String?) async throws {
        try syncWrite { db in
            if let value {
                try db.execute(sql: "INSERT OR REPLACE INTO conversationPreference (key, value) VALUES (?, ?)",
                               arguments: [key, value])
            } else {
                try db.execute(sql: "DELETE FROM conversationPreference WHERE key = ?", arguments: [key])
            }
        }
    }

    static func conversationRow(_ r: Row) -> ConversationEntryRow {
        ConversationEntryRow(id: r["id"], kind: r["kind"], topic: r["topic"], moment: r["moment"],
                             channel: r["channel"], day: r["day"], factKey: r["factKey"], saidAt: r["saidAt"],
                             seenAt: r["seenAt"], answeredAt: r["answeredAt"], answer: r["answer"],
                             actedAt: r["actedAt"], dismissedAt: r["dismissedAt"])
    }
}
