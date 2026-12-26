#if os(iOS)
import SwiftUI
import Charts
import StrandDesign
import StrandAnalytics
import StrandCore
import WhoopStore

/// The redesign's Sleep tab (2026-11), told as one story (owner, 2026-11-28): last night with arrows to the nights
/// before (Rest and time asleep), the night in detail (its curve, stages and what shaped it), tonight (bedtime,
/// sleep balance, alarm, marks) and the weeks (history, body clock, the week's sleep goal). Each figure appears
/// once. The full Sleep screen (edits, naps, marks, customisation) stays one tap away so nothing is lost.
///
/// Reads the SAME `SleepPresentationStore` model the shipped Sleep screen draws, so both agree.
struct ForgeSleepView: View {
    let onProfile: () -> Void

    @EnvironmentObject private var repo: Repository
    @EnvironmentObject private var router: NavRouter
    /// Only handed on: watching it redrew this whole page with every heart rate.
    @UnobservedAppModel private var appModel: AppModel
    @Environment(\.sleepPresentationStore) private var sceneSleepStore
    @Environment(\.scrollToTopSignal) private var scrollToTopSignal
    private var sleepStore: SleepPresentationStore { sceneSleepStore ?? repo.sleepPresentation }
    @AppStorage(UnitPrefs.systemKey) private var unitSystemRaw = UnitSystem.metric.rawValue

    /// The presentation this page read for the current revision. Until it lands the page draws the one the store
    /// already holds (`peekPresentation`), so a re-open shows the night on its first frame instead of a blank page.
    @State private var readPresentation: SleepPresentation?
    private var presentation: SleepPresentation? { readPresentation ?? sleepStore.peekPresentation(repo: repo) }
    private var model: SleepModel? { presentation?.model }
    /// 0 = the latest night; 1 the one before, and so on (the arrows above the tiles).
    @State private var nightOffset = 0
    @State private var pickingNight = false
    /// The night offset whose editor should open once that night is on screen (an add refused for lying on
    /// top of it).
    @State private var pendingEdit: Int?
    @State private var shownNight: Night?
    /// Rest by wake day as the stored series gives it. A night it has not reached yet reads the figure memory
    /// already holds (`restValue`), so the head never waits on this read.
    @State private var restSeries: [(day: String, value: Double)] = []
    @State private var historyRange: HistoryRange = .month
    @ObservedObject private var layoutStore = ForgePageLayoutStore.sleep
    @State private var historyMetric: SleepTrendMetric = .hours
    /// Regularity by wake day: seeded from memory on appear (`memoryConsistencyByDay`), then the 400-day series.
    @State private var consistencyByDay: [String: Double] = [:]
    @State private var readDone = false
    /// The page has read its nights, or holds the ones it read before. A read over the store before its first refresh
    /// finds no nights, which is not yet "No night recorded".
    private var loaded: Bool { (readDone && repo.loaded) || presentation?.model != nil }
    /// The felt nights against the measured ones with "With your answer from yesterday", only on the day after a
    /// morning answer fed that comparison (wave 3, `AnswerEchoText.sleepFelt`; Android asks `learned.answerNote`).
    @State private var feltLine: AnswerEchoText.FeltLine?
    /// "After your correction: Rest 78 instead of 71" for the night that woke on `day`, said once after the corrected
    /// night was scored again (`SleepCorrectionEcho`; Android asks `sleep.correctionEcho`).
    @State private var correctionNote: CorrectionNote?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    struct CorrectionNote: Equatable {
        let day: String
        let line: String
    }

    enum HistoryRange: String, CaseIterable, Identifiable {
        case week, month, year
        var id: String { rawValue }
        var days: Int { switch self { case .week: 7; case .month: 30; case .year: 365 } }
        var label: LocalizedStringKey { switch self { case .week: "Week"; case .month: "Month"; case .year: "Year" } }
    }

    private var revision: SleepPresentationRevision { SleepPresentationRevision(repo: repo) }
    private var night: Night? { shownNight ?? model?.night }
    private var wakeKey: String? { night.map { Repository.localDayKey(Date(timeIntervalSince1970: TimeInterval($0.session.endTs))) } }
    private var nightRow: DailyMetric? { wakeKey.flatMap { key in repo.days.last(where: { $0.day == key }) } }
    /// The need every sleep card names: the one the Rest score and the debt ledger use.
    private var need: Double { SleepModel.currentNeedMin(days: repo.days, restTraits: repo.restTraits) }
    /// The night editor, its undo and the nap delete confirmation, shared with the full Sleep screen.
    @StateObject private var editor = SleepNightEditor()

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    ForgeLargeHeader(title: "Sleep", onProfile: onProfile) {
                        ForgeTabActions(tab: .sleep, page: .sleep, day: wakeKey)
                    }.id("forge-sleep-top")
                    VStack(alignment: .leading, spacing: 14) {
                        let now = Date()
                        let isLastNight = night.map { Repository.isLastNight(endTs: $0.session.endTs, now: now) } ?? false
                        if let night {
                            nightNavigator(night, isLastNight: isLastNight, now: now)
                        }
                        if !repo.activeDeviceIsAppleWatch { PendingNapReviews() }
                        // The page as one story (owner, 2026-11-28): last night, the night in detail, tonight, the
                        // weeks. The coach is the header's button; a second one under the tiles said the same.
                        // It leads with the night in words (time asleep against the need, Rest beside it). While
                        // last night is not in yet (syncing, being worked out, a failed sync, no sync yet, or no
                        // night found, decided by the shared `SleepFreshness` as on Android and the classic page)
                        // the head says so on its first line and keeps the night it has.
                        if let model, let night {
                            ForgeSleepHead(night: night,
                                           overline: isLastNight ? String(localized: "Asleep last night") : String(localized: "Sleep duration"),
                                           rest: restValue(), gap: ForgeNightNeed.gap(night, repo: repo),
                                           typicalAsleepMin: summaryFacts(night).typicalAsleepMin,
                                           typicalNights: summaryFacts(night).typicalAsleepNights,
                                           latestWakeTs: model.night.session.endTs, showsStatus: loaded)
                            // The week strip and the night in lanes are sections of their own below, arranged
                            // like the others (owner, 2026-12-18).
                            if let saved = editor.saved, saved.isMissing(from: night) {
                                Text(saved.line).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondaryOnPicture)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            if let note = correctionNote, note.day == wakeKey {
                                Text(note.line).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondaryOnPicture)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            if nightOffset == 0, let feltLine { feltCard(feltLine) }
                        } else if loaded {
                            // Held until the page has read its nights, so it never flashes.
                            SleepFreshnessNote(latestWakeTs: model?.night.session.endTs) { words in
                                HStack(alignment: .top, spacing: 12) {
                                    Image(systemName: words.symbol).font(.headline).foregroundStyle(ForgeColor.accent)
                                        .accessibilityHidden(true)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(words.title).font(.headline).foregroundStyle(ForgeColor.text)
                                        if let message = words.message {
                                            Text(message).font(ForgeFont.body).foregroundStyle(ForgeColor.secondary)
                                                .fixedSize(horizontal: false, vertical: true)
                                        }
                                    }
                                    Spacer(minLength: 0)
                                }
                                .forgeCard()
                                .accessibilityElement(children: .combine)
                            }
                            ForgeTabHero(overline: String(localized: "Last night"),
                                         headline: String(localized: "No night recorded yet"))
                            // A night the strap missed entirely is exactly when someone needs this, and
                            // there is no night card below to hang it on.
                            addSleepRow(endTs: Int(Date().timeIntervalSince1970))
                        } else {
                            ForgePageLoading(cards: 2)
                        }
                        SleepUndoStrip(editor: editor)
                        // The sections under the head in the wearer's order, arranged by holding one (package 9).
                        if layoutStore.arranging {
                            ForgeArrangeBoard(store: layoutStore, tint: ForgeColor.rest)
                        } else {
                            if night != nil {
                                ViewThatFits(in: .horizontal) {
                                    HStack(spacing: NoopMetrics.gap) {
                                        sleepShortcuts(proxy)
                                    }
                                    .fixedSize(horizontal: true, vertical: false)
                                    VStack(alignment: .leading, spacing: NoopMetrics.space2) {
                                        sleepShortcuts(proxy)
                                    }
                                }
                            }
                            ForEach(layoutStore.layout.visible, id: \.self) { section in
                                sleepSection(section).forgeArrangeHold(layoutStore)
                                    .id(section)
                            }
                            if !layoutStore.layout.visible.contains("tonight") {
                                NavigationLink {
                                    ForgeSleepSettingsView()
                                } label: {
                                    ForgeRow(systemImage: "bed.double", tint: ForgeColor.rest,
                                             title: String(localized: "Sleep"), plainMark: true)
                                }
                                .buttonStyle(.plain)
                                sleepSettingsShortcuts
                            }
                            ForgeArrangeHint()
                            ForgeArrangeFoot(store: layoutStore)
                        }
                        // Upkeep sits at the foot behind one quiet link, only while there is something to look after.
                        if !repo.dismissedSleepManagementWindows().isEmpty {
                            ForgeSleepPeriodsLink(appModel: appModel)
                        }
                        ForgeSleepAllIn()
                    }
                    .padding(.horizontal, 16)
                }
                .padding(.top, 6)
                .padding(.bottom, 32)
            }
            .scrollIndicators(.hidden)
            .forgeDemoScrollAnchor()
            .onChange(of: scrollToTopSignal) { _, _ in
                withAnimation(.smooth) { proxy.scrollTo("forge-sleep-top", anchor: .top) }
            }
        }
        .background(ForgeBackground(tab: .sleep))
        .overlay { ForgeStatusBarScrim(tab: .sleep) }
        .refreshable { await ForgeConnectedRefresh.shared.pull(); await repo.refresh() }
        .overlay(alignment: .top) { ForgeRefreshStrips() }
        .sleepNightEditing(editor)
        .forgeSleepAddRequest(editor)
        // An add refused for lying on top of a stored sleep offers that sleep. This page browses one night
        // at a time, so it moves to the night that holds the onset and opens the editor there.
        .onChange(of: editor.jumpToSleepStart) { target in
            guard let target else { return }
            // Cleared FIRST, whatever happens next: a jump dropped because the page had not loaded used to
            // leave the value set, and `onChange` then never fired again for the same sleep.
            editor.jumpToSleepStart = nil
            guard let groups = presentation?.groups,
                  let index = groups.firstIndex(where: { $0.contains { $0.effectiveStartTs == target } })
            else { return }
            // The night in the way is often the one already on screen. Setting the offset it already holds
            // restarts nothing, so the editor has to be opened here rather than waited for.
            if index == nightOffset {
                if let night = shownNight ?? model?.night { editor.edit(night) }
            } else {
                pendingEdit = index
                nightOffset = index
            }
        }
        .onAppear {
            // The history's regularity from memory, on the first frame; the series below tops it up.
            if consistencyByDay.isEmpty { consistencyByDay = memoryConsistencyByDay }
        }
        .task(id: revision) {
            let key = revision
            // The 400-day series reach further back than memory; they top the in-memory figures up and are read
            // beside the presentation, not after it.
            async let series = repo.exploreSeries(keys: ["sleep_performance", "sleep_consistency"],
                                                  source: Repository.whoopSource, days: 400)
            if let p = try? await sleepStore.presentation(repo: repo, revision: key), key == revision {
                readPresentation = p
            }
            readDone = true
            let read = await series
            guard !Task.isCancelled else { return }
            restSeries = read["sleep_performance"] ?? []
            consistencyByDay = memoryConsistencyByDay.merging(Self.byDay(read["sleep_consistency"] ?? [])) { _, series in series }
        }
        .task(id: "\(wakeKey ?? "")|\(repo.refreshSeq)") {
            // Yesterday's morning answer beside the comparison it fed, and a corrected night's before and after.
            guard let store = await repo.storeHandle() else { return }
            let reader = repo.storeReader(store)
            feltLine = await AnswerEchoText.sleepFelt(reader: reader)
            if let day = wakeKey, let line = await AnswerEchoText.takeCorrectionLine(reader: reader, day: day) {
                correctionNote = CorrectionNote(day: day, line: line)
            }
        }
        .task(id: nightOffset) {
            defer {
                // The night asked for is on screen now, so the editor can open on it.
                if pendingEdit == nightOffset, let night = shownNight ?? model?.night {
                    pendingEdit = nil
                    editor.edit(night)
                }
            }
            guard nightOffset > 0, let presentation else { shownNight = nil; return }
            shownNight = try? await sleepStore.night(offset: nightOffset, presentation: presentation, repo: repo,
                                                     revision: revision)
        }
    }

    // MARK: Figures in memory

    private static func byDay(_ series: [(day: String, value: Double)]) -> [String: Double] {
        Dictionary(series.map { ($0.day, $0.value) }, uniquingKeysWith: { _, last in last })
    }

    /// Each night's regularity from memory in the series' own order: the computed figure, an imported one over it.
    private var memoryConsistencyByDay: [String: Double] {
        // The stored traits still carry a night the wearer deleted; the series hides it, so this does too.
        let hidden = Set(UserDefaults.standard.stringArray(forKey: Repository.suppressedSleepWakeDaysDefaultsKey) ?? [])
        var out = repo.restTraits.consistencyPctByDay
        for (day, figures) in repo.importedSleep { if let v = figures.consistencyPct { out[day] = v } }
        return out.filter { !hidden.contains($0.key) }
    }

    // MARK: Answers

    /// The felt nights against the measured ones, with the answer that fed them named under it.
    private func feltCard(_ line: AnswerEchoText.FeltLine) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(verbatim: line.text).font(ForgeFont.body).foregroundStyle(ForgeColor.text)
                .fixedSize(horizontal: false, vertical: true)
            Text(verbatim: line.note).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .forgeCard()
        .accessibilityElement(children: .combine)
    }

    // MARK: Night navigation

    /// The wake day of every night the arrows page through, newest first, in the order `nightOffset` counts them.
    private var nightWakeDays: [String] {
        (presentation?.groups ?? []).map { group in
            Repository.localDayKey(Date(timeIntervalSince1970: TimeInterval(group.map(\.endTs).max() ?? 0)))
        }
    }

    private func nightNavigator(_ night: Night, isLastNight: Bool, now: Date) -> some View {
        HStack {
            Button { nightOffset += 1 } label: {
                Image(systemName: "chevron.left").font(.system(.body, weight: .semibold))
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel(Text("Previous night"))
            Spacer()
            VStack(spacing: NoopMetrics.space1) {
                if isLastNight {
                    ViewThatFits(in: .horizontal) {
                        Text("\(nightDays(night)) · \(night.onsetText) to \(night.wakeText)")
                            .fixedSize(horizontal: true, vertical: false)
                        VStack(spacing: NoopMetrics.space1) {
                            Text(nightDays(night))
                            Text("\(night.onsetText) to \(night.wakeText)")
                                .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                    }
                    .font(StrandFont.subhead.weight(.semibold))
                } else {
                    Text(verbatim: nightDate(night, now: now))
                        .font(.system(.callout, weight: .semibold))
                    Text("\(night.onsetText) to \(night.wakeText)")
                        .font(ForgeFont.caption)
                        .foregroundStyle(ForgeColor.secondary)
                }
            }
            .multilineTextAlignment(.center)
            .foregroundStyle(ForgeColor.text)
            .contentShape(Rectangle())
            .onTapGesture { pickingNight = true }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            .accessibilityHint(Text(verbatim: ScoreDayText.pick))
            Spacer()
            Button { if nightOffset > 0 { nightOffset -= 1 } } label: {
                Image(systemName: "chevron.right").font(.system(.body, weight: .semibold))
                    .frame(width: 44, height: 44)
            }
            .disabled(nightOffset == 0)
            .accessibilityLabel(Text("Next night"))
        }
        .foregroundStyle(ForgeColor.text)
        .sheet(isPresented: $pickingNight) {
            ForgeDayPickerSheet(day: Repository.localDayKey(Date(timeIntervalSince1970: TimeInterval(night.session.endTs))),
                                firstDay: nightWakeDays.last, onPick: { day in
                // The night of that morning, else the last one before it, else the first.
                if let index = nightWakeDays.firstIndex(where: { $0 <= day }) ?? nightWakeDays.indices.last { nightOffset = index }
            })
        }
    }

    // MARK: Head

    /// Use the same dated calculation as Today's ring. A series point can lag a correction,
    /// and a carried score for a different wake date belongs only on Today.
    private func restValue() -> Double? {
        guard let day = wakeKey else { return nil }
        let current = TodaySnapshot.make(repo: repo, now: Date(), restSeries: restSeries)
        if current.restDay == day { return current.rest }
        return TodaySnapshot.restValue(day: day, days: repo.days,
                                       importedPct: repo.importedSleep[day]?.performancePct,
                                       restTraits: repo.restTraits) ?? restSeries.last(where: { $0.day == day })?.value
    }

    /// The wake date of a historical night, including the year when browsing across New Year.
    private func nightDate(_ night: Night, now: Date) -> String {
        let wake = Date(timeIntervalSince1970: TimeInterval(night.session.endTs))
        let style = Date.FormatStyle.dateTime.weekday(.abbreviated).day().month(.abbreviated)
            .locale(AppLanguage.activeLocale)
        return wake.formatted(Calendar.current.isDate(wake, equalTo: now, toGranularity: .year) ? style : style.year())
    }

    /// The night's figures through `NightSummaryFacts`, the resolver the old screen's "Stage breakdown" header
    /// reads; the head and the night card both take theirs from here.
    private func summaryFacts(_ night: Night) -> NightSummaryFacts.Facts {
        NightSummaryFacts.read(
            night: NightSummaryFacts.Night(inBedMin: night.timeInBed, asleepMin: night.stages.asleep,
                                           deepMin: night.stages.deep, remMin: night.stages.rem,
                                           storedEfficiency: night.session.efficiency),
            days: repo.days)
    }

    // MARK: Tonight

    /// The night ahead is planned from the LOGICAL day (rolling at 04:00), as Today's tile reads it: at 01:00 the
    /// alarm that rings next is this morning's (review 2026-12-17). `ForgeToday.plannedBedtime` applies the rollover
    /// itself, so the card hands it the plain time; shifting it here as well moved the night a day back between 04:00
    /// and 08:00 (review 2026-12-18). The alarm is the one that will ring (`NextStrapAlarm`), not the planned wake.
    private var tonightCard: some View {
        let now = Date()
        let bed = ForgeToday.plannedBedtime(now: now)
        return VStack(alignment: .leading, spacing: 12) {
            NavigationLink {
                ForgeSleepSettingsView()
            } label: {
                HStack(alignment: .center, spacing: 12) {
                    Image(systemName: "moon.fill")
                        .font(.system(.body, weight: .semibold))
                        .foregroundStyle(ForgeColor.rest)
                        .frame(width: 40, height: 40)
                        .background(Circle().fill(ForgeColor.rest.opacity(ForgeOpacity.wash)))
                    VStack(alignment: .leading, spacing: 1) {
                        Text("Bedtime").font(.system(.body, weight: .semibold)).foregroundStyle(ForgeColor.text)
                        Text("for full recovery").font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                    }
                    Spacer()
                    if let bed {
                        Text(bed, format: .dateTime.hour().minute().locale(AppLanguage.activeLocale))
                            .font(ForgeFont.figure(26))
                            .foregroundStyle(ForgeColor.restInk)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(LiquidPressStyle())
            Rectangle().fill(ForgeColor.separator).frame(height: 0.5)
            Text("Need \(ForgeTodayView.hoursMinutes(need)) h")
                .font(.system(.subheadline)).foregroundStyle(ForgeColor.secondary)
            Rectangle().fill(ForgeColor.separator).frame(height: 0.5)
            NavigationLink {
                SmartAlarmView()
            } label: {
                NextAlarmMoment { fire, now in
                    if let fire {
                        Text("Next alarm \(NextStrapAlarm.shortLabel(for: fire, now: now))")
                    } else {
                        Text("No alarm set")
                    }
                }
                .font(.system(.body, weight: .semibold))
                .foregroundStyle(ForgeColor.text)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(LiquidPressStyle())
        }
        .forgeCard(radius: ForgeRadius.card, padding: 16)
    }

    /// "Sat to Sun": the two weekdays the night spans.
    private func nightDays(_ night: Night) -> String {
        let start = night.onsetDate
        let end = Date(timeIntervalSince1970: TimeInterval(night.session.endTs))
        let style = Date.FormatStyle.dateTime.weekday(.abbreviated).locale(AppLanguage.activeLocale)
        return String(localized: "\(start.formatted(style)) to \(end.formatted(style))")
    }

    // MARK: Night

    private func nightCard(_ night: Night) -> some View {
        let edited = night.editGroup.contains(where: \.userEdited)
        return VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center) {
                Text(Repository.isLastNight(endTs: night.session.endTs, now: Date()) ? "Last night" : "This night")
                    .font(ForgeFont.cardTitle).foregroundStyle(ForgeColor.text)
                Spacer()
                Text("\(night.onsetText) to \(night.wakeText)")
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                // The same editor the full Sleep screen opens, here in place.
                Button { editor.edit(night) } label: {
                    // The plain pencil, as Android draws it: the outlined circle at this size read as a no-entry
                    // sign (design critique 2026-11-28). An edited night keeps the filled badge.
                    Image(systemName: edited ? "pencil.circle.fill" : "pencil")
                        .font(edited ? .title3 : .system(.body, weight: .semibold))
                        .foregroundStyle(ForgeColor.restInk)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                        .contentTransition(.symbolEffect(.replace))
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Edit sleep times"))
            }
            if night.stages.total > 0 {
                // The stages themselves are drawn once, in the lanes above (`ForgeStageLanes`); this card keeps the
                // night's figures.
                nightFigures(night)
            } else {
                Text("No sleep stages for this night.")
                    .font(ForgeFont.body).foregroundStyle(ForgeColor.secondary)
            }
            recordNotes(night)
        }
        .forgeCard(radius: ForgeRadius.card, padding: 16)
    }

    /// Where the night came from and how much of it was measured (`NightRecord`, which Android reads through the core's
    /// night): the old Sleep screen said both, and without them a night seen in part read as a whole one and an
    /// imported night as one the strap measured (review 2026-12-17). Nothing here changes a figure.
    @ViewBuilder private func recordNotes(_ night: Night) -> some View {
        let group = SleepView.mainNightGroup(night.sourceBlocks, habitualMidsleepSec: night.habitualMidsleepSec)
        let rows = group.isEmpty ? night.sourceBlocks : group
        let record = NightRecord.completeness(group: rows, asleepMin: night.stages.asleep,
                                              typicalAsleepMin: summaryFacts(night).typicalAsleepMin)
        let source = NightRecord.source(deviceIds: rows.map(\.deviceId))
        VStack(alignment: .leading, spacing: 8) {
            if let pct = record.partialPercent {
                recordNote(chip: String(localized: "Partly measured"), symbol: "circle.lefthalf.filled",
                           text: String(localized: "Only \(pct)% of this night has stage data. The stage totals cover only that part of the night."))
            }
            switch record.sparse {
            case .prominent:
                recordNote(chip: String(localized: "May be incomplete"), symbol: "exclamationmark.circle",
                           text: String(localized: "Your strap recorded little movement overnight, so this night may read short. Make sure the strap fully synced; the figures are kept as they are."))
            case .subtle:
                Text("Movement was patchy this night, so the stages are a rough estimate.")
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            case .none:
                EmptyView()
            }
            if let source {
                Label(Self.sourceText(source), systemImage: Self.sourceSymbol(source))
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func recordNote(chip: String, symbol: String, text: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            ForgeStateChip(text: chip, symbol: symbol, tint: ForgeColor.effortInk)
            Text(text).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }

    /// The heart rate around this night, over the same group of blocks the card above draws.
    private func nightHeartRate(_ night: Night) -> some View {
        let group = SleepView.mainNightGroup(night.sourceBlocks, habitualMidsleepSec: night.habitualMidsleepSec)
        let onset = group.isEmpty ? night.session.effectiveStartTs : SleepNight.onsetTs(group)
        let wake = group.last?.endTs ?? night.session.endTs
        return ForgeNightHeartRateCard(onset: onset, wake: wake)
    }

    /// The night's source in the wearer's words.
    static func sourceText(_ source: NightRecord.Source) -> String {
        switch source {
        case .whoopImport: return String(localized: "From your WHOOP export")
        case .deviceStages: return String(localized: "Stages as your Oura ring recorded them")
        case .onDevice: return String(localized: "Worked out on this phone from your strap's data")
        }
    }

    static func sourceSymbol(_ source: NightRecord.Source) -> String {
        switch source {
        case .whoopImport: return "square.and.arrow.down"
        case .deviceStages: return "circle.circle"
        case .onDevice: return "iphone"
        }
    }

    /// Time in bed, efficiency, and how much of the night was restorative against the wearer's usual. Time
    /// asleep and its usual lead the page in the head (`ForgeSleepHead`), from the same facts.
    ///
    /// The page had the last two only as percentage rings, and the hours only in the Highlights carousel
    /// and only when a stage was ten minutes off the usual. A tester asked for them back (2026-11-19):
    /// the figures were reachable only through Health, Sleep, Sleep details, which is three taps away
    /// from the page that is about last night. The numbers are `NightSummaryFacts`', the same resolver
    /// the old screen's "Stage breakdown" header reads, so the two cards cannot state different hours
    /// for one night.
    @ViewBuilder private func nightFigures(_ night: Night) -> some View {
        let facts = summaryFacts(night)
        // An Oura night's stages are the ring's own classification, not NOOP's approximation, and the
        // old screen says so in its own words; a night without the stager's segments gets neither line.
        let caption = (night.realSegments?.count ?? 0) >= 2
            ? (repo.activeDeviceIsOura ? String(localized: "raw on-device stages")
               : repo.activeDeviceIsAppleWatch ? String(localized: "stages from your Apple Watch")
               : String(localized: "stages approximate (on-device)"))
            : nil
        VStack(alignment: .leading, spacing: 10) {
            Text(caption.map {
                String(localized: "\(Self.durationText(facts.inBedMin)) in bed · \(Self.percentText(facts.efficiencyPct)) efficiency · \($0)")
            } ?? String(localized: "\(Self.durationText(facts.inBedMin)) in bed · \(Self.percentText(facts.efficiencyPct)) efficiency"))
                .font(ForgeFont.caption)
                .foregroundStyle(ForgeColor.secondary)
            HStack(alignment: .top, spacing: 16) {
                figure(String(localized: "Restorative sleep"), minutes: facts.restorativeMin,
                       typical: facts.typicalRestorativeMin, typicalNights: facts.typicalRestorativeNights,
                       tint: StrandPalette.sleepStageColor(.rem))
                Spacer(minLength: 0)
            }
        }
    }

    private func figure(_ label: String, minutes: Double, typical: Double?, typicalNights: Int,
                        tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(Self.durationText(minutes)).font(ForgeFont.figure(26)).foregroundStyle(tint)
                .lineLimit(1).minimumScaleFactor(0.7)
            Text(label).font(.system(.caption, weight: .semibold)).foregroundStyle(ForgeColor.text)
            if let typical {
                Text(Self.usualText(typical, nights: typicalNights))
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// "8:13 h": every length on the page in one form, as the summary tiles and the stage rows write it
    /// (owner, 2026-11-28; "8h 13m" beside "8:00 h" read as two different measures).
    static func durationText(_ minutes: Double) -> String {
        // Through the catalogue's "%@ h", so Russian reads "ч" and Chinese "小时", as the old "7ч 47м" did.
        String(localized: "\(ForgeTodayView.hoursMinutes(minutes)) h")
    }

    /// "usually 7:40 h, from 12 nights": a usual says how many nights it stands on, so one of five nights is not
    /// stated as firmly as one of thirty (`NightSummaryFacts` counts them with the same floor as the mean).
    static func usualText(_ minutes: Double, nights: Int) -> String {
        guard nights > 0 else { return String(localized: "usually \(durationText(minutes))") }
        return String(localized: "usually \(durationText(minutes)), from \(nights) nights")
    }

    static func percentText(_ value: Double?) -> String {
        value.map { "\(Int($0.rounded()))%" } ?? "—"
    }

    /// Adding a sleep NOOP never recorded: a night it missed, or a nap. It sits under the night it would
    /// join, because that is where someone is standing when they notice the gap.
    private func addSleepRow(endTs: Int) -> some View {
        Button {
            let anchor = Date(timeIntervalSince1970: TimeInterval(endTs))
            let day = Repository.localDayKey(anchor)
            let hasMain = repo.sleeps.contains {
                Repository.localDayKey(Date(timeIntervalSince1970: TimeInterval($0.endTs))) == day
            }
            editor.startAdding(dayStart: anchor, hasMainSleep: hasMain)
        } label: {
            Label("Add a sleep", systemImage: "plus")
                .font(.system(.subheadline, weight: .medium))
                .foregroundStyle(ForgeColor.restInk)
                .padding(.horizontal, 14)
                .frame(minHeight: 40)
                .background(Capsule().fill(ForgeColor.fill))
        }
        .buttonStyle(.plain)
    }

    // MARK: Naps

    /// The day's blocks outside the main night, each removable when it was detected wrongly. The delete, its
    /// confirmation and its undo are the shared night editor's, as on the full Sleep screen.
    @ViewBuilder private func naps(_ night: Night) -> some View {
        // One nap rule with the Today timeline, the Coach's context and Android (owner, 2026-11-11):
        // `SleepNight.naps` — a block off the main night that the wearer entered, or that has ten minutes
        // of sleep in it (an unstaged block: ten minutes of span).
        let main = SleepView.mainNightGroup(night.sourceBlocks, habitualMidsleepSec: presentation?.habitualMidsleepSec)
        let blocks = SleepNight.naps(night.sourceBlocks, mainGroup: main)
        if !blocks.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                ForgeSectionTitle(title: "Naps")
                VStack(spacing: 0) {
                    ForEach(Array(blocks.enumerated()), id: \.element.startTs) { index, nap in
                        if index > 0 { Rectangle().fill(ForgeColor.separator).frame(height: 0.5) }
                        napRow(nap)
                    }
                }
                .forgeCard(radius: ForgeRadius.card, padding: 16)
            }
        }
    }

    private func napRow(_ nap: CachedSleepSession) -> some View {
        HStack(spacing: 12) {
            Image(systemName: "powersleep")
                .font(.system(.body, weight: .semibold))
                .foregroundStyle(ForgeColor.rest)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: "\(Night.clockString(nap.effectiveStartTs)) – \(Night.clockString(nap.endTs))")
                    .font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
                Text(ForgeTodayView.hoursMinutes(Double(nap.endTs - nap.effectiveStartTs) / 60))
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
            }
            Spacer(minLength: 8)
            Button { editor.napPendingDelete = nap } label: {
                Image(systemName: "trash")
                    .font(.system(.body))
                    .foregroundStyle(ForgeColor.secondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("Delete nap"))
        }
    }

    // MARK: Sections

    @ViewBuilder private func sleepShortcuts(_ proxy: ScrollViewProxy) -> some View {
        if layoutStore.layout.visible.contains("tonight") {
            sleepShortcut("Tonight", symbol: "moon.fill", section: "tonight", proxy: proxy)
        }
        if layoutStore.layout.visible.contains("history") {
            sleepShortcut("History", symbol: "clock.arrow.circlepath", section: "history", proxy: proxy)
        }
    }

    private func sleepShortcut(_ title: LocalizedStringKey, symbol: String, section: String,
                               proxy: ScrollViewProxy) -> some View {
        Button {
            withAnimation(reduceMotion ? nil : .smooth) { proxy.scrollTo(section, anchor: .top) }
        } label: {
            Label(title, systemImage: symbol)
                .font(ForgeFont.caption.weight(.semibold))
                .foregroundStyle(ForgeColor.restInk)
                .padding(.horizontal, NoopMetrics.space3)
                .frame(minHeight: NoopButtonMetrics.minHitTarget)
                .background(Capsule().fill(ForgeColor.fill))
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    /// One arrangeable section of the page, by the name `PageSectionLayout` stores.
    @ViewBuilder private func sleepSection(_ section: String) -> some View {
        switch section {
        case "week":
            if let wakeKey, let night {
                // The shown night's own need, so the line and the head's "short of your need" name one figure.
                ForgeSleepWeekStrip(wakeDay: wakeKey, days: repo.days, needMin: ForgeNightNeed.needMin(night, repo: repo))
            }
        case "stages":
            if let night, night.stages.total > 0 { ForgeStageLanes(night: night) }
        case "night":
            if let night {
                VStack(alignment: .leading, spacing: 14) {
                    nightCard(night)
                    naps(night)
                    addSleepRow(endTs: night.session.endTs)
                }
            }
        case "details":
            if let model, let night {
                VStack(alignment: .leading, spacing: 14) {
                    if night.stages.total > 0 { ForgeNightBreakdown(model: model, night: night) }
                    nightFacts(model)
                    nightHeartRate(night)
                }
            }
        case "tonight": tonight
        case "history": history
        default: EmptyView()
        }
    }

    // MARK: This night

    /// The body through the night, each figure with its last fourteen nights as bars, this night drawn
    /// full. Efficiency and breathing rate lead "What shaped the night" above, so they are not repeated
    /// here; breathing stays when that card is absent (a night without stages).
    private func nightFacts(_ m: SleepModel) -> some View {
        let row = nightRow
        let key = wakeKey ?? ""
        let recent = Array(repo.days.filter { $0.day <= key }.suffix(14))
        func series(_ f: (DailyMetric) -> Double?) -> [Double?] { recent.map(f) }
        // The same phrase the alert banner and the Health tiles use: the reader's unit and the decimals of the
        // app's language ("+0,1 °C"), where a bare `%+.1f` printed "+0.1" in every language.
        let skinTemp: (number: String, unit: String)? = row?.skinTempDevC.map { value in
            let defaults = UserDefaults.standard
            let system = UnitSystem(rawValue: defaults.string(forKey: UnitPrefs.systemKey) ?? "") ?? .metric
            let unit = UnitPrefs.resolveTemperature(system: system, override: defaults.string(forKey: UnitPrefs.temperatureKey) ?? "")
            let phrase = UnitFormatter.skinTempSignalPhrase(value, fahrenheit: unit == .fahrenheit, locale: AppLanguage.activeLocale)
            let parts = phrase.split(separator: " ", maxSplits: 1).map(String.init)
            return (parts.first ?? phrase, parts.count > 1 ? parts[1] : "")
        }
        var facts: [NightSignal] = [
            NightSignal(label: String(localized: "Wake-ups"), value: row?.disturbances.map(String.init), unit: "",
                        symbol: "eye.fill", series: series { $0.disturbances.map(Double.init) }),
            NightSignal(label: String(localized: "Resting HR at night"), value: row?.restingHr.map(String.init), unit: "bpm",
                        symbol: "heart.fill", series: series { $0.restingHr.map(Double.init) }),
            NightSignal(label: String(localized: "HRV"), value: row?.avgHrv.map { "\(Int($0.rounded()))" }, unit: "ms",
                        symbol: "waveform.path.ecg", series: series { $0.avgHrv }),
            NightSignal(label: String(localized: "Skin temperature"), value: skinTemp?.number,
                        unit: skinTemp?.unit ?? "°C", symbol: "thermometer.medium", series: series { $0.skinTempDevC }),
        ]
        if (night?.stages.total ?? 0) <= 0 {
            facts.insert(NightSignal(label: String(localized: "Breaths/min"), value: row?.respRateBpm.map { UnitFormatter.localizedMark(String(format: "%.1f", $0)) },
                                     unit: "", symbol: "lungs.fill", series: series { $0.respRateBpm }), at: 3)
        }
        // It continues "What shaped the night" right above it, so it carries no title of its own; "This night"
        // beside "Last night" and "Tonight" named three nights for one (owner, 2026-11-28).
        return VStack(alignment: .leading, spacing: 8) {
            if (night?.stages.total ?? 0) <= 0 { ForgeSectionTitle(title: "What shaped the night") }
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 12) {
                ForEach(facts) { ForgeNightSignalTile(signal: $0, highlightLast: recent.last?.day == key) }
            }
        }
    }

    // MARK: History

    /// Hours asleep night by night with the sleep need as a dotted line, as in the prototype.
    private var history: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForgeSectionTitle(title: "History")
            Picker("Range", selection: $historyRange) {
                ForEach(HistoryRange.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            SleepTrendMetricPicker(selection: $historyMetric)
            if repo.days.count > 1 {
                SleepTrendChart(metric: historyMetric, days: repo.days, consistency: consistencyByDay,
                                needHours: need / 60, rangeDays: historyRange.days)
                    .forgeCard(radius: ForgeRadius.card, padding: 16)
            }
            if let night {
                ForgeSleepBodyClock(night: night)
                ForgeSimilarNightsCard(day: Repository.localDayKey(Date(timeIntervalSince1970: TimeInterval(night.session.endTs))))
            }
            ForgeBedtimeRegularityCard()
            ForgeFreeDaySleepCard()
            GoalsContextCard(context: .sleep)
        }
    }

    // MARK: Alarm and naps

    private var reminderText: String {
        guard WindDownNudge.isEnabled, let bed = ForgeToday.plannedBedtime(now: Date()) else {
            return String(localized: "Off")
        }
        let at = bed.addingTimeInterval(TimeInterval(-WindDownNudge.leadMinutes * 60))
        return String(localized: "Reminder at \(at.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale)))")
    }

    private var sleepSettingsShortcuts: some View {
        SettingsList {
            if !repo.activeDeviceIsAppleWatch {
                NavigationLink {
                    ForgeSleepSettingsView()
                } label: {
                    AboutRowLabel(symbol: "powersleep", topic: .sleep, title: Text("Nap check"), trailing: .external)
                }
                .buttonStyle(.plain)
            }
            NavigationLink {
                SmartAlarmView()
            } label: {
                AboutRowLabel(symbol: "alarm", topic: .sleep, title: Text("Smart alarm"), trailing: .external)
            }
            .buttonStyle(.plain)
        }
    }

    /// Tonight as one block: when to go to bed, the balance behind it, the alarm and the night's marks.
    private var tonight: some View {
        VStack(alignment: .leading, spacing: 14) {
            ForgeSectionTitle(title: "Tonight")
            tonightCard
            // Navigation prototype: tomorrow's Charge where the evening decision is made.
            ForgeTomorrowChargeCard()
            if let model, let presentation {
                // The balance opens its own page: the running estimate over a chosen span and what it says.
                NavigationLink {
                    ForgeSleepDebtView(groups: presentation.groups, habitualMidsleepSec: presentation.habitualMidsleepSec,
                                       napMinByDay: model.napSleepMinByDay)
                } label: {
                    SleepDebtLedgerCard(model: model, bare: true)
                        .overlay(alignment: .topTrailing) {
                            Image(systemName: "chevron.right")
                                .font(.system(.footnote, weight: .semibold))
                                .foregroundStyle(ForgeColor.tertiary)
                                .accessibilityHidden(true)
                        }
                        .forgeCard(radius: ForgeRadius.card, padding: 16)
                        .contentShape(Rectangle())
                }
                .buttonStyle(LiquidPressStyle())
                .accessibilityHint(Text("Opens your sleep debt over time"))
            }
            ForgeGroup {
                NavigationLink {
                    ForgeSleepSettingsView()
                } label: {
                    ForgeRow(systemImage: "moon.fill", tint: ForgeColor.rest, title: String(localized: "Wind down"),
                             subtitle: reminderText, plainMark: true)
                }
            }
            .buttonStyle(.plain)
            sleepSettingsShortcuts
            SleepMarkCard()
        }
    }
}

/// One body signal of the night for the "This night" grid.
struct NightSignal: Identifiable {
    let label: String
    let value: String?
    let unit: String
    let symbol: String
    /// Oldest first; the last entry is the night on screen.
    let series: [Double?]
    var id: String { label }
}

/// A night's figure large, with the nights before it as small bars: the one on screen drawn full, the
/// others faint, a missing night a dot on the baseline. The bars rise once when the tile appears.
struct ForgeNightSignalTile: View {
    let signal: NightSignal
    let highlightLast: Bool
    @State private var grown = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let present = signal.series.compactMap { $0 }
        let lo = present.min() ?? 0, hi = present.max() ?? 1
        let span = max(hi - lo, 0.0001)
        VStack(alignment: .leading, spacing: 8) {
            Label(signal.label, systemImage: signal.symbol)
                .font(.system(.footnote, weight: .semibold)).foregroundStyle(ForgeColor.secondary)
                .labelStyle(.titleAndIcon).lineLimit(1).minimumScaleFactor(0.8)
            HStack(alignment: .firstTextBaseline, spacing: 3) {
                Text(signal.value ?? "–").font(ForgeFont.figure(26)).foregroundStyle(ForgeColor.text)
                    .lineLimit(1).minimumScaleFactor(0.7)
                if signal.value != nil, !signal.unit.isEmpty {
                    Text(signal.unit).font(.system(.footnote, weight: .medium)).foregroundStyle(ForgeColor.secondary)
                }
            }
            if present.count > 1 {
                HStack(alignment: .bottom, spacing: 3) {
                    ForEach(Array(signal.series.enumerated()), id: \.offset) { i, v in
                        let isLast = highlightLast && i == signal.series.count - 1
                        if let v {
                            // Scaled within the fortnight, with a floor so the lowest night still shows.
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .fill(ForgeColor.rest.opacity(isLast ? 1 : 0.35))
                                .frame(height: (6 + 22 * (v - lo) / span) * (grown ? 1 : 0.15))
                                .frame(maxWidth: .infinity)
                        } else {
                            Circle().fill(ForgeColor.separator).frame(width: 3, height: 3).frame(maxWidth: .infinity)
                        }
                    }
                }
                .frame(height: 28, alignment: .bottom)
                .accessibilityHidden(true)
            } else {
                Color.clear.frame(height: 28)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .forgeCard(radius: ForgeRadius.card, padding: 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(signal.label))
        .accessibilityValue(Text(verbatim: spokenValue(present: present)))
        .revealWhenVisible {
            if reduceMotion { grown = true; return }
            withAnimation(.spring(response: 0.7, dampingFraction: 0.88).delay(0.05)) { grown = true }
        }
    }

    /// The figure and, for VoiceOver, what the bars under it draw: how many nights and where this one sits among
    /// them, since the bars themselves are hidden.
    private func spokenValue(present: [Double]) -> String {
        let figure = [signal.value ?? "–", signal.unit].filter { !$0.isEmpty }.joined(separator: " ")
        guard highlightLast, present.count > 1, let last = signal.series.last ?? nil,
              let lo = present.min(), let hi = present.max(), hi > lo else { return figure }
        let place = last >= hi ? String(localized: "the highest of the last \(present.count) nights")
            : last <= lo ? String(localized: "the lowest of the last \(present.count) nights")
            : String(localized: "within the last \(present.count) nights")
        return figure + ", " + place
    }
}

/// The body clock on the Sleep page, a view of its own because it shows a value the model publishes: only this card
/// follows the model, not the page around it.
private struct ForgeSleepBodyClock: View {
    let night: Night
    @EnvironmentObject private var appModel: AppModel

    var body: some View {
        if let phase = appModel.circadianPhase, phase.confidence != .unreadable {
            let clock = BodyClockDialCard(estimate: phase,
                                          actualBedHour: SleepView.localClockHour(night.session.effectiveStartTs),
                                          actualWakeHour: SleepView.localClockHour(night.session.endTs), bare: true)
            if clock.drawsDial { clock.forgeCard(radius: ForgeRadius.card, padding: 16) }
        }
    }
}
#endif
