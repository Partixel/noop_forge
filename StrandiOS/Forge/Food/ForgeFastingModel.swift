#if os(iOS)
import Foundation
import SwiftUI
import StrandCore
import WhoopStore

/// The fasting timer on the iPhone (Forge wave 2): one shared model, so the Nutrition card, the Log sheet, the
/// timeline and the Live Activity show the one fast the core stores. Every rule is the core's (`FastingTimer`);
/// this holds what was read and runs the wearer's own taps.
@MainActor
final class ForgeFastingModel: ObservableObject {
    static let shared = ForgeFastingModel()

    /// The fast that runs now.
    @Published private(set) var running: FastingWindow?
    /// The store has been asked once in this run: before that no fast on screen means "not read yet", not "none".
    @Published private(set) var loaded = false
    @Published private(set) var defaultTargetMinutes = FastingTimer.Automation().targetMinutes
    @Published private(set) var reminder: Int?
    @Published private(set) var autoStart: Int?
    /// A meal was logged during the running fast and its one question waits.
    @Published var asksToEnd = false
    /// Ended fasts whose delete waits on the undo bar.
    @Published private(set) var hidden: Set<String> = []
    /// Moves on every change the wearer made, so Today reads its timeline again.
    @Published private(set) var revision = 0

    private var scheduledStart: Task<Void, Never>?

    private init() {}

    func load(repo: Repository) async {
        guard let store = await repo.storeHandle() else { return }
        await read(store)
    }

    private func read(_ store: WhoopStore) async {
        let now = Date()
        guard let state = try? await FastingTimer.state(store: store, now: Int(now.timeIntervalSince1970),
                                                  bedtime: { SleepWindowProvider.current.bedtimeMinute }) else { return }
        FoodReminders.scheduleFasts(FastingTimer.reminders(
            running: state.running, due: state.due, next: state.reminder, targetMinutes: state.targetMinutes,
            startLead: FoodReminders.fastLead(FoodReminders.fastStart), endLead: FoodReminders.fastLead(FoodReminders.fastEnd),
            now: Int(now.timeIntervalSince1970)))
        running = state.running
        defaultTargetMinutes = state.targetMinutes
        reminder = state.reminder
        asksToEnd = state.asksToEnd
        FastingLiveActivityController.shared.follow(running, now: now)
        if !loaded { loaded = true }
        guard autoStart != state.due || scheduledStart == nil else { return }
        scheduledStart?.cancel()
        scheduledStart = nil
        autoStart = state.due
        if let due = autoStart {
            scheduledStart = Task { [weak self] in
                try? await Task.sleep(for: .seconds(max(0, Double(due) - Date().timeIntervalSince1970)))
                guard !Task.isCancelled else { return }
                self?.scheduledStart = nil
                await self?.changed(store)
            }
        }
    }

    private func changed(_ store: WhoopStore) async {
        await read(store)
        revision += 1
    }

    /// Starts a fast now, with `targetMinutes` (nil: no length).
    func start(targetMinutes: Int?, repo: Repository) async {
        guard let store = await repo.storeHandle() else { return }
        _ = try? await FastingTimer.start(store: store, now: Int(Date().timeIntervalSince1970), targetMinutes: targetMinutes)
        await changed(store)
    }

    /// The Log sheet's one tap: starts a fast with the configured length, or ends the one that runs.
    func toggle(repo: Repository) async {
        if running == nil { await start(targetMinutes: defaultTargetMinutes, repo: repo) } else { await stop(repo: repo) }
    }

    func stop(repo: Repository) async {
        guard let store = await repo.storeHandle() else { return }
        _ = try? await FastingTimer.stop(store: store, at: Int(Date().timeIntervalSince1970))
        await changed(store)
    }

    func setTarget(_ minutes: Int?, repo: Repository) async {
        guard let store = await repo.storeHandle() else { return }
        _ = try? await FastingTimer.setTarget(store: store, minutes: minutes)
        await changed(store)
    }

    /// The answer to "Did this meal end your fast?".
    func answer(endFast: Bool, repo: Repository) async {
        guard let store = await repo.storeHandle() else { return }
        _ = try? await FastingTimer.answer(store: store, endFast: endFast, now: Int(Date().timeIntervalSince1970))
        await changed(store)
    }

    func edit(_ line: FastingTimer.Line, start: Date, end: Date, repo: Repository) async -> Bool {
        guard let store = await repo.storeHandle(),
              (try? await FastingTimer.edit(store: store, id: line.id, start: Int(start.timeIntervalSince1970),
                                            end: Int(end.timeIntervalSince1970), now: Int(Date().timeIntervalSince1970))) == true
        else { return false }
        await changed(store)
        return true
    }

    /// Hides an ended fast at once and deletes it when the undo bar goes (decision 7).
    func delete(_ line: FastingTimer.Line, undo: ForgeUndoQueue, repo: Repository) {
        hidden.insert(line.id)
        undo.offer(String(localized: "Deleted: fast of \(line.durationText)"),
                   failure: String(localized: "Not deleted. Your fast is still there."),
                   undo: { [weak self] in _ = self?.hidden.remove(line.id) },
                   commit: { [weak self] in
                       guard let store = await repo.storeHandle() else { return false }
                       let removed = await FastingTimer.delete(store: store, id: line.id)
                       if removed, let self {
                           await self.changed(store)
                           self.hidden.remove(line.id)
                       }
                       return removed
                   })
    }

    /// "Fasted 16 h 10", the timeline's and the card's one wording of an ended fast.
    static func endedTitle(_ line: FastingTimer.Line) -> String {
        String(localized: "Fasted \(line.durationText)")
    }

    /// A length as the picker names it: "16 h", or "No set length".
    static func targetName(_ minutes: Int?) -> String {
        guard let minutes, minutes > 0 else { return String(localized: "No set length") }
        return String(localized: "\(minutes / 60) h")
    }
}
#endif
