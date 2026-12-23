#if os(iOS)
import SwiftUI
import StrandDesign
import StrandCore
import WhoopStore

/// The fasting timer on the Nutrition page (Forge wave 2): a plain clock beside the meals. Idle it offers a length
/// and Start; running it shows how long the fast has lasted, the time left when a length was chosen, and End. The
/// fasts that ended on the selected day stand under it, each deletable through the page's undo bar. No streaks, no
/// badges, no phases: it says how long, nothing about what a fast does.
struct FoodFastingCard: View {
    @ObservedObject var fasting: ForgeFastingModel
    let undo: ForgeUndoQueue
    let today: Bool
    let lines: [FastingTimer.Line]
    let onManualChange: (Bool, CGFloat) -> Void
    @State private var cardTop: CGFloat = 0
    @State private var editing: FastEdit?
    @EnvironmentObject private var repo: Repository
    /// An override for one manual fast, including an explicit choice of no target.
    @State private var nextTarget: Int??

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if today, let running = fasting.running {
                runningView(running)
            } else if today && !fasting.loaded {
                ForgeLinesLoading()
            } else if today {
                if lines.isEmpty {
                    // A strip, not the page's largest picture: the timer is idle (unslop round, 2026-12-19).
                    GoalHeroImage(name: "fastingHero")
                        .frame(height: 96)
                        .clipShape(RoundedRectangle(cornerRadius: ForgeRadius.inner, style: .continuous))
                }
                idleView
                if let due = fasting.autoStart {
                    startRow("Fast auto-start", value: Text(verbatim: deadlineText(due)))
                } else if let reminder = fasting.reminder {
                    TimelineView(.periodic(from: .now, by: 1)) { tick in
                        let seconds = reminder - Int(tick.date.timeIntervalSince1970)
                        startRow("Next fast", value: seconds < 0 ? Text("Overdue") :
                            Text(verbatim: Duration.seconds(seconds).formatted(.time(pattern: .hourMinuteSecond))))
                    }
                }
            }
            ForEach(lines) { line in
                if today || line.id != lines.first?.id { Rectangle().fill(ForgeColor.separator).frame(height: 0.5) }
                endedRow(line)
            }
        }
        .forgeCard(padding: 16)
        .onGeometryChange(for: CGFloat.self) { $0.frame(in: .scrollView).minY } action: { cardTop = $0 }
        .sheet(item: $editing) { FastEditor(line: $0) }
        .onChange(of: fasting.running?.id) { _, _ in nextTarget = nil }
        .onChange(of: fasting.defaultTargetMinutes) { _, _ in nextTarget = nil }
    }

    private func startRow(_ label: LocalizedStringKey, value: Text) -> some View {
        HStack {
            Text(label)
            Spacer()
            value.monospacedDigit()
        }
        .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
    }

    private func deadlineText(_ epochSeconds: Int) -> String {
        let date = Date(timeIntervalSince1970: Double(epochSeconds))
        let time = Date.FormatStyle.dateTime.hour().minute().locale(AppLanguage.activeLocale)
        return date.formatted(Calendar.current.isDateInToday(date) ? time : time.month(.abbreviated).day())
    }

    private func targetEndText(_ epochSeconds: Int) -> String {
        let date = Date(timeIntervalSince1970: Double(epochSeconds))
        guard Calendar.current.isDateInTomorrow(date) else { return deadlineText(epochSeconds) }
        let time = date.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale))
        return "\(String(localized: "Tomorrow")), \(time)"
    }

    private var chosenTarget: Int? { nextTarget ?? fasting.defaultTargetMinutes }

    private var idleView: some View {
        HStack(spacing: 12) {
            icon
            VStack(alignment: .leading, spacing: 2) {
                Text("Fasting timer").font(ForgeFont.rowLabel).foregroundStyle(ForgeColor.text)
                lengthMenu(selected: chosenTarget) { nextTarget = .some($0) }
            }
            Spacer(minLength: 8)
            ForgeChip(title: String(localized: "Start"), systemImage: "play.fill", prominent: true,
                      tint: ForgeColor.nutritionInk) {
                let offset = cardTop
                Task {
                    await fasting.start(targetMinutes: chosenTarget, repo: repo)
                    if fasting.running != nil { onManualChange(true, offset) }
                }
            }
        }
    }

    private func runningView(_ fast: FastingWindow) -> some View {
        let start = Date(timeIntervalSince1970: TimeInterval(fast.startTs))
        let status = FastingTimer.status(fast, now: Int(Date().timeIntervalSince1970))
        let timer = TimelineView(.periodic(from: start, by: 1)) { context in
            Text(Duration.seconds(max(0, Int(context.date.timeIntervalSince(start)))),
                 format: .time(pattern: .hourMinuteSecond(padHourToLength: 2)))
                .font(ForgeFont.figure(28)).foregroundStyle(ForgeColor.text)
                .monospacedDigit()
                .lineLimit(1)
        }
        let endButton = ForgeChip(title: String(localized: "End fast"), systemImage: "stop.fill", prominent: true,
                                   tint: ForgeColor.nutritionInk) {
            let offset = cardTop
            Task {
                await fasting.stop(repo: repo)
                if fasting.running == nil { onManualChange(false, offset) }
            }
        }
        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 12) {
                icon
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 12) {
                        Text("Fasting since \(start.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale)))")
                            .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                        Button { editing = FastEdit(id: fast.id, startTs: fast.startTs, endTs: nil) } label: {
                            Image(systemName: "pencil")
                                .font(ForgeFont.caption)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 2)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Text("Edit"))
                    }
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 12) {
                            timer.fixedSize(horizontal: true, vertical: false)
                            endButton.fixedSize(horizontal: true, vertical: false)
                        }
                        VStack(alignment: .leading, spacing: 10) {
                            timer.minimumScaleFactor(0.75)
                            endButton
                        }
                    }
                }
            }
            let endLabel = fast.targetMinutes.flatMap { minutes in
                status.targetEndTs.map { String(localized: "\(minutes / 60)h fast until \(targetEndText($0))") }
            }
            lengthMenu(selected: fast.targetMinutes, label: endLabel) { minutes in
                Task { await fasting.setTarget(minutes, repo: repo) }
            }
        }
        .accessibilityElement(children: .contain)
    }

    private func endedRow(_ line: FastingTimer.Line) -> some View {
        let from = Date(timeIntervalSince1970: TimeInterval(line.startTs))
        let to = Date(timeIntervalSince1970: TimeInterval(line.endTs))
        let style = Date.FormatStyle.dateTime.hour().minute().locale(AppLanguage.activeLocale)
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(ForgeFastingModel.endedTitle(line)).font(ForgeFont.body).foregroundStyle(ForgeColor.text)
                Text(verbatim: "\(from.formatted(style)) – \(to.formatted(style))")
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
            }
            Spacer(minLength: 8)
            Button { editing = FastEdit(id: line.id, startTs: line.startTs, endTs: line.endTs) } label: {
                Image(systemName: "pencil").foregroundStyle(ForgeColor.secondary)
                    .frame(width: 44, height: 44)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("Edit"))
            Button(role: .destructive) {
                fasting.delete(line, undo: undo, repo: repo)
            } label: {
                Image(systemName: "trash").font(.subheadline).foregroundStyle(ForgeColor.secondary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("Delete"))
        }
        .accessibilityElement(children: .combine)
    }

    private var icon: some View {
        Image(systemName: "timer")
            .font(.system(.subheadline, weight: .semibold))
            .foregroundStyle(ForgeColor.nutritionInk)
            .frame(width: 34, height: 34)
            .background(Circle().fill(ForgeColor.nutritionAccent.opacity(0.35)))
    }

    /// The length picker: no set length, or one of the core's plain choices.
    private func lengthMenu(selected: Int?, label: String? = nil, pick: @escaping (Int?) -> Void) -> some View {
        Menu {
            Button(ForgeFastingModel.targetName(nil)) { pick(nil) }
            ForEach(FastingTimer.targetHours(defaultMinutes: fasting.defaultTargetMinutes), id: \.self) { hours in
                Button(ForgeFastingModel.targetName(hours * 60)) { pick(hours * 60) }
            }
        } label: {
            HStack(spacing: 4) {
                Text(label ?? selected.map { String(localized: "Length: \(ForgeFastingModel.targetName($0))") }
                     ?? ForgeFastingModel.targetName(nil))
                Image(systemName: "chevron.up.chevron.down").font(.caption2)
            }
            .font(ForgeFont.caption)
            .foregroundStyle(ForgeColor.nutritionInk)
        }
    }
}

private struct FastEdit: Identifiable {
    let id: String
    let startTs: Int
    let endTs: Int?
}

private struct FastEditor: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var repo: Repository
    let line: FastEdit
    @State private var start: Date
    @State private var end: Date
    @State private var saving = false
    @State private var failed = false

    init(line: FastEdit) {
        self.line = line
        _start = State(initialValue: Date(timeIntervalSince1970: TimeInterval(line.startTs)))
        _end = State(initialValue: Date(timeIntervalSince1970: TimeInterval(line.endTs ?? line.startTs)))
    }

    var body: some View {
        NavigationStack {
            Form {
                DatePicker("Start", selection: $start, in: ...Date.now)
                if line.endTs != nil { DatePicker("End", selection: $end, in: ...Date.now) }
                if failed { Text("Check the times. Fasts must last at least one minute, end by now and never overlap.") }
            }
            .navigationTitle("Fasting")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        saving = true
                        Task {
                            let saved = await ForgeFastingModel.shared.edit(id: line.id, start: start,
                                                                           end: line.endTs == nil ? nil : end, repo: repo)
                            saving = false
                            if saved { dismiss() } else { failed = true }
                        }
                    }
                }
            }
            .disabled(saving)
        }
    }
}

/// The one question a meal logged during a fast asks (Forge wave 2): did it end the fast? Asked once per fast; either
/// answer settles it (`FastingTimer.answer`). The core notes the meal whichever way it was logged (`FoodLog.save`);
/// the host reads again when `trigger` moves (a save, a sheet closing), because an alert cannot rise over a sheet.
struct ForgeFastingQuestion: ViewModifier {
    @ObservedObject var fasting: ForgeFastingModel
    let trigger: String
    @EnvironmentObject private var repo: Repository
    @State private var showing = false

    func body(content: Content) -> some View {
        content
            .alert("Did this meal end your fast?", isPresented: $showing) {
                Button("End fast") { Task { await fasting.answer(endFast: true, repo: repo) } }
                Button("Keep fasting", role: .cancel) { Task { await fasting.answer(endFast: false, repo: repo) } }
            } message: {
                Text("A meal was logged while your fast runs. Ending it counts the fast up to the meal.")
            }
            .onChange(of: trigger, initial: true) { _, _ in
                showing = false
                Task {
                    await fasting.load(repo: repo)
                    showing = fasting.asksToEnd
                }
            }
    }
}

extension View {
    /// Asks once whether a meal logged during a fast ended it (`ForgeFastingQuestion`).
    func forgeFastingQuestion(trigger: String, _ fasting: ForgeFastingModel = .shared) -> some View {
        modifier(ForgeFastingQuestion(fasting: fasting, trigger: trigger))
    }
}
#endif
