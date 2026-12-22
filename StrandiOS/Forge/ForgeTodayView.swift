#if os(iOS)
import SwiftUI
import StrandDesign
import StrandAnalytics
import StrandCore
import WhoopStore
import StrandTraining

/// The redesigned Today (2026-11, "New design (preview)"): the three organic rings, a plus for Start and Log, the
/// wearer's tiles, then one sheet over the motif with what happened, newest first.
///
/// Every number is read through the same resolvers the shipped Today uses (`ChargeDisplay`,
/// `DashboardRestScore`/`freshRestScore`, `LiveEffort` floored by `effectiveEffort`), so the two designs can
/// never disagree about a score. The timeline is assembled by `ForgeTimeline` from stored rows and works
/// fully with the coach off; coach notes only join it when the coach is on.
struct ForgeTodayView: View {
    @ObservedObject var coach: AICoachEngine
    /// Live inputs for the Momentum feed: the raised alert, the strap battery, the cycle phase.
    var model: AppModel?
    let onProfile: () -> Void
    let onLog: () -> Void
    let onWorkout: () -> Void
    let onCoach: () -> Void
    let onSleep: () -> Void
    /// Opens Coach settings (memory, usage, data access) on the Today stack.
    var onCoachSettings: () -> Void = {}
    /// Sends a quick reply or question to the coach (inline consent handled by the shell).
    var onAsk: (String) -> Void = { _ in }

    @EnvironmentObject private var repo: Repository
    @EnvironmentObject private var profile: ProfileStore
    @EnvironmentObject private var router: NavRouter
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.scrollToTopSignal) private var scrollToTopSignal
    @AppStorage(UnitPrefs.effortScaleKey) private var effortScaleRaw = EffortScale.hundred.rawValue
    /// The ring style, so the pinned bar's dots take the coloured rings' colours when those are drawn.
    @AppStorage(ScoreRingStyle.storageKey) private var ringStyleRaw = ScoreRingStyle.defaultStyle.rawValue
    private var effortScale: EffortScale { UnitPrefs.resolveEffortScale(effortScaleRaw) }
    @AppStorage(UnitPrefs.systemKey) private var unitSystemRaw = UnitSystem.metric.rawValue
    @AppStorage(UnitPrefs.distanceSystemKey) private var distanceSystemRaw = ""
    private var distanceSystem: UnitSystem {
        UnitPrefs.resolveDistance(system: UnitSystem(rawValue: unitSystemRaw) ?? .metric, override: distanceSystemRaw)
    }
    @AppStorage(CoachFeaturePrefs.enabledKey) private var coachFeatureEnabled = false
    // The dwell and snooze bookkeeping every Today shares.
    @AppStorage(DashboardMomentum.Keys.lastKind) private var momentumLastKind = ""
    @AppStorage(DashboardMomentum.Keys.lastAt) private var momentumLastAt: Double = 0
    @AppStorage(DashboardMomentum.Keys.snoozed) private var momentumSnoozedRaw = ""
    @AppStorage(DashboardMomentum.Keys.stepGoal) private var momentumStepGoal = 0
    /// The ranked Momentum feed this page publishes (`DashboardMomentum.publish`); its top row leads the day's card.
    @ObservedObject private var momentumStore = MomentumStore.shared
    /// The fasting timer: an ended fast joins the timeline as one line, read again when the wearer changed one.
    @ObservedObject private var fasting = ForgeFastingModel.shared


    /// Today's last full read from memory when the page is built again (a tab switch, the shell rebuilt), so it draws
    /// at once instead of after the reads; empty on a cold start and on a new day (`ForgeTodayMemory`).
    @State private var snapshot = ForgeTodayMemory.snapshot(day: Repository.logicalDayKey(Date())) ?? Snapshot()
    /// What the last full read gathered, so the coach's Momentum words can be laid over it without reading again.
    /// Shared with the next build of the page, as the snapshot is.
    @State private var lastRead = ForgeTodayMemory.lastRead
    /// The last full read's inputs to the line under the rings, read again on each strap tick.
    @State private var lastStateInputs = StateLineBox()
    /// Counts returns to the foreground; part of `reloadKey`, so a return reads through the same wait as a change.
    @State private var foregroundReturns = 0
    @State private var showPlan = false
    @State private var showCoachSheet = false
    @State private var rowWidth: CGFloat = 0
    @State private var whyEntry: ForgeTimeline.Entry?
    /// True once the rings have scrolled out of view; a compact glass bar then keeps the three scores.
    @State private var heroHidden = false
    /// The rings card has reached the clock: the top edge fades in from then on, not only once the card is
    /// gone, so the card never runs through the status bar on its way out.
    @State private var cardUnderClock = false
    /// Card transparency, which Today follows like every other page (one slider since 2026-12-12).
    @AppStorage(CardAppearancePrefs.opacityKey) private var surfacePercent = ForgeCardModifier.defaultGlassPercent
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @State private var editingWidgets = false
    // The tour (`HelpTour`), onboarding round 7. Observed through the stored keys so a step done in the bell or the
    // coach button moves the card on at once. Tips go to the inbox since 2026-12-12 (`HelpTips.inboxTip`).
    @AppStorage(HelpTour.activeKey) private var tourActive = false
    @AppStorage(HelpTour.doneKey) private var tourDone = ""
    @ObservedObject private var widgetStore = ForgeTodayWidgetStore.shared
    /// Today's session the morning note proposed, opened from the note itself.
    @ObservedObject private var planStore = CoachPlanStore.shared
    @AppStorage(ForgeTodayWidgetStore.belowTimelineKey) private var tilesBelowTimeline = false
    /// Off: Today is the rings and the wearer's tiles only.
    @AppStorage(ForgeTodayWidgetStore.showsTimelineKey) private var showsTimeline = true
    /// Bumped by a tap on the pinned bar: back to the rings.
    @State private var backToTop = 0
    /// Long notes opened in place: figures and a few lines first, the rest on request.
    @State private var openedNotes: Set<String> = []
    /// When the reader last left Today; entries after it carry a dot until they leave again.
    @AppStorage("forge.timeline.seenAt") private var seenAt: Double = 0
    @State private var seenBefore: Double = 0
    /// Entries the reader hid, newline-separated ids.
    @AppStorage("forge.timeline.hidden") private var hiddenRaw = ""
    /// Hints put away for the day, as "day|id" lines of today only.
    @AppStorage("forge.today.hintDismissed") private var hintDismissedRaw = ""
    @AppStorage(TodayCardHidden.key) private var todayCardHiddenRaw = ""
    @AppStorage(MomentumDoneToday.key) private var momentumDoneRaw = ""
    /// The card was swiped away in this visit: the undo line shows for a few seconds.
    @State private var todayCardJustHidden = false
    /// The other candidates under the hint are open.
    /// The why sheet asked for the coach settings: they open when the sheet has closed.
    @State private var openCoachSettingsAfterWhy = false
    /// The hint's coach note is shown whole.
    @State private var hintNoteOpen = false
    /// The day widget shows every entry and the days before, not only today's latest three.
    @State private var dayOpen = false
    /// Ratings the reader gave coach notes: "messageId:origin:+1" lines.
    @AppStorage("forge.coach.ratings") private var ratingsRaw = ""
    /// The note under which "less often?" is asked after a second thumbs down for its kind.
    @State private var askLessOften: String?
    /// Entries whose "explain this" or inline answer is being written.
    @State private var asking: Set<String> = []
    @ObservedObject private var goalStore = CoachGoalStore.shared
    /// Today's goals for the one quiet goals line (decision 2 of 2026-12-17), as every small goal surface reads them.
    @ObservedObject private var goalTracking = GoalTrackingStore.shared
    /// The strap's reading on the warning card's clock: the line under the rings is read again on each of its ticks.
    @ObservedObject private var strapClock = ForgeStrapClock.shared
    /// The nightly vitals as the Health tab and Today's tiles read them; "a calm day so far" asks it.
    @ObservedObject private var vitals = ForgeVitalsReadout.shared

    /// A driver's night placed on the wearer's usual range (`ForgeChargeDetailView.usualRange`).
    struct DriverRange: Equatable {
        let text: String
        let position: Double
        let band: ClosedRange<Double>
    }

    struct Snapshot: Equatable {
        var loaded = false
        var charge: ChargeDisplay = .noData
        /// The first-week line (`FirstWeekLine`), or nil after the first seven days.
        var firstWeek: String?
        /// The week's look back, which the wearer can put away.
        var firstWeekDismissible = false
        var rest: Double?
        var effortStored: Double?
        var effortDay = ""
        var timeline: [ForgeTimeline.Day] = []
        /// Whether the strap has stored any heart rate today, asked only while today's timeline is empty, so
        /// its empty line can say why. nil when it was not asked.
        var todayHasHeartRate: Bool?
        var workouts: [String: WorkoutRow] = [:]
        /// Nights by their wake moment, as the Sleep tab resolves them.
        var nights: [Int: ForgeRecentSleep.Night] = [:]
        var restByDay: [String: Double] = [:]
        var notes: [String: ChatMessage] = [:]
        /// The Charge drivers for the row the ring shows, bound under the morning note.
        var drivers: [ChargeDriver] = []
        /// The weight trend's 30-day change, shown under a weigh-in.
        var weightChange30d: Double?
        /// What today's notes are measured against (`ForgeNoteBasis`).
        var basis: String?
        /// Each driver's night on the usual range, by the driver's label.
        var driverRanges: [String: DriverRange] = [:]
        /// The median Effort of a sport over the last four months, stored scale, for sports with 3 sessions.
        var usualEffort: [String: Double] = [:]
        /// The day of the last weigh-in.
        var lastWeighDay: String?
        /// Answers to "explain this", by entry key, written today.
        var explanations: [String: String] = [:]
        /// The one line under the rings (`TodayStateLine`): what state today is in, or nil on an ordinary day.
        var stateLine: String?
        /// The rings hold figures to draw: read in this visit, or the last known ones from the cache while the first
        /// read runs (Forge round 2026-12-17, item 5). `loaded` still says the whole page was read.
        var ringsReady = false
        /// Today's own Charge, nil when the ring carries, calibrates or is empty: the one an Effort target is read from.
        var ownCharge: Double?
        /// Whose night a carried Rest is ("Last night · 16 Dec"), nil for last night's own (item 1).
        var restCaption: String?
        /// The line under the day's advice: how many nights it stands on (item 9).
        var basisLine: String?
    }

    @ViewBuilder var body: some View {
        if ForgeProto.fullPage { protoPage } else { shippedBody }
    }

    /// Design prototypes A, B and C: a whole page of their own, fed the same rings and day as the shipped one.
    private var protoPage: some View {
        let guidance = repo.trainingGuidance
        let todayKey = Repository.logicalDayKey(Date())
        let input = ProtoTodayInput(rings: AnyView(hero), charge: chargeScore, effort: effortScore,
                                    rest: snapshot.loaded ? snapshot.rest : nil, loaded: snapshot.loaded,
                                    adviceTitle: guidance.map { TrainingGuidanceText.headline($0.advice) },
                                    adviceReason: guidance.map { TrainingGuidanceText.reason($0.advice) },
                                    add: AnyView(addMenu), onProfile: onProfile, onCoach: onCoach,
                                    workouts: (lastRead.read?.input.workouts ?? []).filter { Repository.logicalDayKey($0.end) == todayKey },
                                    sleeps: (lastRead.read?.input.sleeps ?? []).sorted { $0.end < $1.end }.suffix(1).map { $0 },
                                    effortTarget: effortTarget,
                                    allWorkouts: lastRead.read?.input.workouts ?? [], allSleeps: lastRead.read?.input.sleeps ?? [],
                                    effortStored: snapshot.effortStored, effortScale: effortScale,
                                    onAdd: { HelpTour.mark(.logEntry, coachAvailable: CoachFeaturePrefs.isEnabled); onLog() },
                                    dayInput: lastRead.read?.input, unitSystem: UnitSystem(rawValue: unitSystemRaw) ?? .metric)
        return Group {
            switch ForgeProto.variant {
            case "a": ProtoTodayMood(input: input)
            case "b": ProtoTodayData2(input: input)
            case "e": ProtoTodayWhoopLike(input: input)
            case "g": ProtoTodayForgeList(input: input)
            case "h": ProtoTodayForgeList(input: input, pal: .sand)
            case "i": ProtoTodayForgeList(input: input, pal: .white)
            case "j": ProtoTodayForgeList(input: input, pal: .onBlack)
            case "k": ProtoTodayForgeList(input: input, pal: .onNavy)
            case "l": ProtoTodayForgeList(input: input, pal: .onSand)
            default: ProtoTodayTheme(input: input)
            }
        }
        .task(id: reloadKey) { await load() }
    }

    private var shippedBody: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: 0) {
                        // The logical day, as the page's values and Liquid Today's header (#144): past midnight the
                        // evening's day is still "Today", not the new calendar date.
                        ForgeLargeHeader(title: "Today",
                                         subtitle: Repository.logicalDay(Date()).formatted(
                                             .dateTime.weekday(.abbreviated).day().month(.abbreviated).locale(AppLanguage.activeLocale)),
                                         showsStatus: true,
                                         onDate: {
                                             withAnimation(.snappy) { dayOpen = true }
                                             withAnimation(.smooth) { proxy.scrollTo("forge-today-timeline", anchor: .top) }
                                         },
                                         onProfile: onProfile) {
                            // Bell, add, coach, then the profile (owner 2026-11-28).
                            if ForgeProto.today {
                                // Design prototype: a calm head, the plus and the profile only.
                                addMenu
                            } else {
                                ForgeBellButton()
                                // Navigation prototype: search sits in the same place on every tab, Today included.
                                ForgeSearchButton()
                                addMenu
                                ForgeCoachButton(page: .today, day: Repository.logicalDayKey(Date()))
                            }
                        }
                            .id("forge-today-top")
                        VStack(alignment: .leading, spacing: 14) {
                            // The illness hint as an observation with the signals that moved and "Doesn't fit"
                            // (Forge round 2026-12-17, item 10), in place of the shared banner's diagnosis words.
                            ForgeIllnessHintCard()
                            // Says it where the wearer looks when the strap sends only live heart rate (2026-12-09).
                            StrapSyncWarningCard()
                            // Records from before the strap was paired: Keep or Delete, until it is answered.
                            OlderStrapRecordsCard(place: .today)
                            // A trip's plan while the phone's zone moved, through the conversation ledger (wave 2).
                            ForgeJetLagCard()
                            // The wearer's status stands under the title (`ForgeStatusChip`), not again here.
                            ActiveWorkoutIndicatorSection()
                            // The strap's first history download and how far it is (package E).
                            ForgeFirstSyncLine()
                            // What NOOP is doing in the first week, so a new wearer knows why Charge is still empty.
                            if let line = snapshot.firstWeek {
                                ForgeWhatIsComingLine(text: line, onClose: snapshot.firstWeekDismissible ? {
                                    FirstWeekLine.dismissRecap()
                                    withAnimation(.snappy) { snapshot.firstWeek = nil }
                                    ForgeTodayMemory.keep(snapshot, day: Repository.logicalDayKey(Date()), deviceId: repo.deviceId)
                                } : nil)
                            }
                            // The tour, while it runs, at the top where the next step is easy to see.
                            if tourActive, let step = HelpTour.current(coachAvailable: CoachFeaturePrefs.isEnabled) {
                                ForgeTourCard(topic: step,
                                              progress: HelpTour.progress(of: step, coachAvailable: CoachFeaturePrefs.isEnabled),
                                              onSkip: { HelpTour.skip() })
                                    .id(tourDone)
                                    .transition(.opacity)
                            }
                            // `repo.loaded`, not only the page's own snapshot: the snapshot can finish before the store's
                            // first refresh has published the days, and the card then showed "No biometric data yet"
                            // for a few seconds on every launch of a phone full of history.
                            if snapshot.loaded && repo.loaded && repo.days.isEmpty {
                                // First run: nothing recorded or imported yet. The same calm state Health and
                                // Live show, with the one next step. The card reads the link itself (in its
                                // own leaf, so this body does not tick with the live stream): a strap can be
                                // connected and streaming while no day has been scored yet, and the card used
                                // to say "Offline" through it. Above it a photograph of the first night still to
                                // come, decorative only, gone with the first scored day. It shows a strap on the
                                // nightstand, so a watch wearer does not get it.
                                StrapOnly {
                                    GoalHeroImage(name: "emptyFirstNight")
                                        .frame(height: 200)
                                        .clipShape(RoundedRectangle(cornerRadius: ForgeRadius.card, style: .continuous))
                                }
                                FirstRunConnectionCard()
                            }
                            // The rings and the day's answer share one card, as on Android and in the prototype:
                            // a frame holds them together and parts them from a photo behind.
                            if ForgeProto.today {
                                // Design prototype: the verdict in words, then the rings free on the picture.
                                ForgeProtoVerdict(charge: chargeScore, loaded: snapshot.loaded)
                                    .padding(.top, 8)
                                VStack(spacing: 8) {
                                    hero.scaleEffect(1.06).padding(.vertical, 10)
                                    dayAnswer
                                }
                                .padding(.bottom, 8)
                                protoTodayCard
                            } else {
                            VStack(spacing: 8) {
                                hero
                                    // Holding the rings starts the tile editor too, for a page with no tile to hold.
                                    .highPriorityGesture(LongPressGesture(minimumDuration: 0.5).onEnded { _ in startEditingWidgets() })
                                    .onGeometryChange(for: Bool.self) { $0.frame(in: .named("forge-today")).maxY < 40 } action: { hidden in
                                        withAnimation(.easeOut(duration: 0.2)) { heroHidden = hidden }
                                    }
                                dayAnswer
                                // Design prototype D: the measures on the ring card, each with a sentence.
                                if ForgeProto.variant == "d" { ProtoCardValues() }
                                if ForgeProto.variant == "f" { ProtoCardValuesMixed() }
                            }
                            .padding(.vertical, 14)
                            .padding(.horizontal, 8)
                            .modifier(ForgeHeroChamber())
                            .onGeometryChange(for: Bool.self) { $0.frame(in: .named("forge-today")).minY < 8 } action: { under in
                                withAnimation(.easeOut(duration: 0.15)) { cardUnderClock = under }
                            }
                            .padding(.bottom, NoopMetrics.gap)
                            // One card for today (owner 2026-11-28): the advice and why, the week against the
                            // goal, the suggestion waiting for an answer and every hint of the day, open. It
                            // replaces the advice card and the hint card that stood here and said the same day
                            // twice. A detected activity waiting for an answer follows with its own room.
                            todayCard
                            goalsLine
                            }
                            ActivitySuggestionPrompt(compact: true)
                        }
                        .padding(.horizontal, NoopMetrics.todayMargin)
                    }
                    VStack(alignment: .leading, spacing: 16) {
                        if ForgeProto.today {
                            ForgeProtoMeasures()
                        } else if ForgeProto.variant == "d" || ForgeProto.variant == "f" {
                            // Design prototype D: no tile grid; the measures stand on the ring card above.
                            EmptyView()
                        } else if !tilesBelowTimeline || !showsTimeline || editingWidgets {
                            ForgeTodayWidgetArea(editing: $editingWidgets)
                        }
                    }
                    .padding(.horizontal, NoopMetrics.todayMargin)
                    .padding(.top, NoopMetrics.gap)
                    .padding(.bottom, 16)
                    dayList
                    // "All in Today" (package F): everything the tab holds, one tap each, at the foot of the page.
                    // The room for the tab bar's fade (`ForgeTodayEdges`) ends the page here, under the list, not
                    // between the day and the list, where an empty day left a third of a screen blank.
                    ForgeTodayAllIn().padding(.horizontal, NoopMetrics.todayMargin).padding(.bottom, 130)
                }
                .padding(.top, 6)
                .environment(\.forgeSurfaceOpacity, surfaceOpacity)
                .background(alignment: .top) { ForgeScrollingMotif() }
            }
            .scrollIndicators(.hidden)
            .forgeDemoScrollAnchor()
            // Cards dissolve before they reach the clock and the tab bar, leaving the picture there, with nothing
            // painted over it. The picture lies over the two edges instead of a mask on the scroll view, which
            // drew every card and the rings off screen on each frame.
            .overlay { ForgeTodayEdges(heroHidden: heroHidden || cardUnderClock) }
            .coordinateSpace(name: "forge-today")
            .overlay(alignment: .top) {
                if heroHidden {
                    pinnedBar
                        .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .onChange(of: scrollToTopSignal) { _, _ in
                withAnimation(.smooth) { proxy.scrollTo("forge-today-top", anchor: .top) }
            }
            .onChange(of: backToTop) { _, _ in
                withAnimation(.smooth) { proxy.scrollTo("forge-today-top", anchor: .top) }
            }
        }
        .background(ForgeBackground(tab: .today, showsMotif: true))
        // Reads the strap for the warning card and the line under the rings while Today is on screen.
        .background { ForgeStrapClockTicker() }
        .background { OlderStrapRecordsTicker() }
        .refreshable { await ForgeConnectedRefresh.shared.pull(); await repo.refresh(); await load() }
        .overlay(alignment: .top) { ForgeRefreshStrips() }
        // `task` also starts over each time Today comes back into view, so what was just logged on another page
        // is read then. A reload waits for the page's transition and for the rest of a burst of changes.
        // A return to the foreground moves `reloadKey` too, so it waits the same way and a return that also brings
        // new data reads once (`ForgeTodayReload`).
        .task(id: reloadKey) {
            // A kept read of another strap is never shown: the page starts over as on a cold start.
            if !ForgeTodayMemory.matches(deviceId: repo.deviceId) {
                ForgeTodayMemory.forget()
                if snapshot.loaded || snapshot.ringsReady { snapshot = Snapshot() }
            }
            // The last known rings at once on a cold start, while the first read runs (item 5).
            if !snapshot.ringsReady, let cached = ForgeTodayRingsCache.load(day: Repository.logicalDayKey(Date())) {
                snapshot = cached
            }
            if let wait = ForgeTodayReload.wait(before: .dataChanged, loaded: snapshot.loaded) {
                try? await Task.sleep(for: wait)
                guard !Task.isCancelled else { return }
            }
            await load()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                seenBefore = seenAt
                foregroundReturns += 1
            } else {
                seenAt = Date().timeIntervalSince1970
            }
        }
        .onAppear {
            seenBefore = seenAt
            NoopSignposts.todayAppeared()
        }
        // The line under the rings follows the strap's clock: each tick (`ForgeStrapClockTicker`) and each change of the
        // link reads it again, so "Strap quiet" and the card never disagree (item 4).
        .onChange(of: strapClock.reading) { _, _ in Task { await refreshStateLine() } }
        .onDisappear { seenAt = Date().timeIntervalSince1970 }
        // "Change your Today tiles" from the guide, the coach or the tour: the same editing a held tile starts.
        .onChange(of: router.presentTodayCustomization, initial: true) { _, asked in
            guard asked else { return }
            router.presentTodayCustomization = false
            startEditingWidgets()
        }
        .coachDashboardPresentations(showCoach: $showCoachSheet, showPlan: $showPlan)
        // Coach settings open once the sheet has gone, from its dismissal rather than a guessed delay.
        .sheet(item: $whyEntry, onDismiss: {
            if openCoachSettingsAfterWhy {
                openCoachSettingsAfterWhy = false
                onCoachSettings()
            }
        }) { entry in
            ForgeCoachWhySheet(entry: entry, message: entry.sourceId.flatMap { snapshot.notes[$0] },
                               onCoachSettings: {
                                   openCoachSettingsAfterWhy = true
                                   whyEntry = nil
                               })
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    /// Re-read when the day list, today's stored row or the coach transcript moves, or the app comes back.
    private var reloadKey: String {
        let lastNote = coach.conversations.last?.messages.last?.id.uuidString ?? ""
        return "\(foregroundReturns)|\(repo.days.count)|\(repo.today?.day ?? "")|\(repo.today?.strain ?? -1)|\(repo.today?.recovery ?? -1)|\(lastNote)|\(coachFeatureEnabled)|\(repo.refreshSeq)|\(repo.hydrationSeq)|\(repo.sleepPresentationRevision)|\(repo.workoutAnnotationRevision)|\(fasting.revision)"
    }

    /// How solid every surface on this page is over the picture. The one reading of the setting here.
    private var surfaceOpacity: Double { reduceTransparency ? 1 : Double(surfacePercent) / 100 }

    private func startEditingWidgets() {
        HelpTour.mark(.editTiles, coachAvailable: CoachFeaturePrefs.isEnabled)
        withAnimation(.snappy) { editingWidgets = true }
        backToTop += 1
    }

    /// The plus opens the Add entry sheet at once (owner 2026-12-06). Starting a workout is its first entry; Today's
    /// tiles are changed by holding one, from the guide or from the tour.
    private var addMenu: some View {
        Button(action: { HelpTour.mark(.logEntry, coachAvailable: CoachFeaturePrefs.isEnabled); onLog() }) {
            ForgeHeaderIcon(symbol: "plus", prominent: true)
        }
        .accessibilityLabel(Text("Add entry"))
    }

    // MARK: - Hero

    private var chargeScore: Double? { snapshot.ringsReady ? snapshot.charge.pct : nil }
    private var restScore: Double? { snapshot.ringsReady ? snapshot.rest : nil }
    private var effortScore: Double? { snapshot.effortStored.map { UnitFormatter.effortValue($0, scale: effortScale) } }
    /// Today's Effort target, the one the Effort and Charge pages show (`TodaySnapshot.effortTarget`): the advice's
    /// capped target, else Charge's band, and none from a carried Charge.
    private var effortTarget: ClosedRange<Double>? {
        TodaySnapshot.effortTarget(advice: repo.trainingGuidance?.advice.effortTarget,
                                   ownCharge: snapshot.ringsReady ? snapshot.ownCharge : nil)
    }

    /// How much of the shared ring layout's size Today draws (owner, 2026-12-18).
    static let ringScale: CGFloat = 0.88

    /// The three equal rings with their names; the card around them and the sentence are the caller's.
    private var hero: some View {
        // A little smaller than the shared layout (owner, 2026-12-18): the rings lead, but leave the page room.
        let diameter = LiquidHeroRingLayout.diameter(rowWidth: rowWidth) * Self.ringScale
        let hit = LiquidHeroRingLayout.hitDiameter(rowWidth: rowWidth) * Self.ringScale
        // Worked out here, once per change of the page: the clock's closure runs 60 times a second.
        // Charge takes the colour of its band, as Liquid Today and the widgets draw it: the colour says how
        // recovered, not only which score.
        let charge = ringFace(metric: .charge, label: DomainTheme.charge.productName, score: chargeScore,
                              tint: livingRingTint(.charge, score: chargeScore),
                              band: chargeScore.map { ChargeBand.of(score: $0).word.lowercased(with: AppLanguage.activeLocale) },
                              night: snapshot.charge.carriedCaption)
        let effort = ringFace(metric: .effort, label: DomainTheme.effort.productName, score: effortScore,
                              tint: livingRingTint(.effort, score: effortScore),
                              maxValue: effortScale == .whoop ? 21 : 100, decimals: effortScale == .whoop ? 1 : 0,
                              band: effortTarget.flatMap { target in snapshot.effortStored.map { Self.effortWord($0, target: target) } })
        let rest = ringFace(metric: .rest, label: DomainTheme.rest.productName, score: restScore,
                            tint: livingRingTint(.rest, score: restScore),
                            band: restScore.map { ForgeToday.restWord($0).lowercased(with: AppLanguage.activeLocale) },
                            night: snapshot.restCaption)
        // The Effort page gets today's own Charge only: a carried night sets no target there either.
        let effortRoute = ForgeRoute.effort(stored: snapshot.effortStored, charge: snapshot.ringsReady ? snapshot.ownCharge : nil)
        let restRoute = ForgeRoute.rest(restScore, carriedCaption: snapshot.restCaption)
        return OrganicScoreHeroClock(dataReady: snapshot.ringsReady || effortScore != nil) { frame in
            HStack(alignment: .top, spacing: 0) {
                ringCell(charge, frame: frame, diameter: diameter, hit: hit, route: ForgeRoute.charge)
                ringCell(effort, frame: frame, diameter: diameter, hit: hit, route: effortRoute)
                ringCell(rest, frame: frame, diameter: diameter, hit: hit, route: restRoute)
            }
        }
        .frame(maxWidth: .infinity)
        .background(GeometryReader { geo in
            Color.clear
                .onAppear { rowWidth = geo.size.width }
                .onChange(of: geo.size.width) { _, w in rowWidth = w }
        })
        .padding(.vertical, 4)
    }

    /// Under the rings, the one line that says what state today is in (`TodayStateLine`, plan "lebendig"): ill or
    /// injured, last night still being scored, the strap silent, back after days away, or whose night a carried
    /// Charge is, as `ChargeDisplay` requires of every screen that draws a carried score. Android asks the same
    /// words through `today.stateLine`.
    @ViewBuilder private var dayAnswer: some View {
        if let line = snapshot.ringsReady ? snapshot.stateLine : nil {
            Text(verbatim: line).font(ForgeFont.caption)
                .foregroundStyle(ForgeColor.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.bottom, 4)
        }
    }

    /// The three scores in one glass bar while the rings are scrolled away. Tapping returns to the top. Its dots
    /// are in the rings' colours: the page's own, or the fixed ones of the coloured rings.
    private var pinnedBar: some View {
        let rest = restScore
        return HStack(spacing: 16) {
            pinnedValue(DomainTheme.charge.productName, chargeScore.map { "\(Int($0.rounded()))" },
                        ringDotTint(.charge, score: chargeScore))
            pinnedValue(DomainTheme.effort.productName,
                        snapshot.effortStored.map { ForgeToday.effortText($0, scale: effortScale) },
                        ringDotTint(.effort, score: effortScore))
            pinnedValue(DomainTheme.rest.productName, rest.map { "\(Int($0.rounded()))" },
                        ringDotTint(.rest, score: rest))
        }
        .padding(.horizontal, 16)
        .frame(height: 44)
        // Backed, so the timeline scrolling under the bar never reads through its figures.
        .background(Capsule().fill(ForgeColor.card.opacity(0.88)))
        .liquidGlass(in: Capsule())
        .contentShape(Capsule())
        .onTapGesture { backToTop += 1 }
        .padding(.top, 4)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint(Text("Back to the rings"))
    }

    /// The colour a ring is drawn in by the living style: Charge in the colour of its band, Effort and Rest in their
    /// own. The rings and the pinned bar both read it here, so a dot can never name a score in another colour than
    /// its ring (the bar used the fixed Charge green beside an orange ring at 27).
    /// The one resolver the Charge page reads too (`ForgeScoreTint`), so a Charge has one colour everywhere.
    private func livingRingTint(_ metric: OrganicScoreMetric, score: Double?) -> Color {
        ForgeScoreTint.living(metric, score: score)
    }

    /// The pinned bar's dot: the colour the ring above is drawn in, in either ring style.
    private func ringDotTint(_ metric: OrganicScoreMetric, score: Double?) -> Color {
        ForgeScoreTint.shown(metric, score: score, style: ScoreRingStyle.resolve(ringStyleRaw))
    }

    /// Effort against today's target in one word, for VoiceOver beside the figure (item 6).
    static func effortWord(_ effortStored: Double, target: ClosedRange<Double>) -> String {
        switch ForgeToday.position(effortStored: effortStored, target: target) {
        case .below: return String(localized: "below target")
        case .inside: return String(localized: "within target")
        case .above: return String(localized: "above target")
        }
    }

    private func pinnedValue(_ label: String, _ value: String?, _ tint: Color) -> some View {
        HStack(spacing: 4) {
            Circle().fill(tint).frame(width: 8, height: 8)
            Text(value ?? "–").font(ForgeFont.figure(16)).foregroundStyle(ForgeColor.text)
            Text(label).font(.system(.caption)).foregroundStyle(ForgeColor.secondary)
        }
    }

    /// What one ring shows, apart from the frame it is drawn at.
    private struct RingFace {
        let metric: OrganicScoreMetric
        let label: String
        let score: Double?
        let tint: Color
        let decimals: Int
        let model: OrganicScoreVisualModel
        let spokenValue: String
        let band: String?
        /// Before the first read (`LoadPhase.loading`): the ring draws its quiet track, no dash (wave 3).
        let loading: Bool
    }

    private func ringFace(metric: OrganicScoreMetric, label: String, score: Double?, tint: Color,
                          maxValue: Double = 100, decimals: Int = 0, band: String? = nil,
                          night: String? = nil) -> RingFace {
        // The figure, its band word ("27 percent, low") and, for a carried figure, whose night it is.
        let parts = [spoken(score: score, maxValue: maxValue, decimals: decimals), score == nil ? nil : band,
                     score == nil ? nil : night].compactMap { $0 }
        return RingFace(metric: metric, label: label, score: score, tint: tint, decimals: decimals,
                        model: OrganicScoreVisualModel.resolve(metric: metric, value: score, scaleMaximum: maxValue),
                        spokenValue: parts.joined(separator: ", "),
                        band: score == nil ? nil : band,
                        loading: LoadPhase.of(read: snapshot.ringsReady, hasValue: score != nil) == .loading)
    }

    private func ringCell<Route: Hashable>(_ face: RingFace, frame: OrganicScoreFrame, diameter: CGFloat, hit: CGFloat,
                                           route: Route) -> some View {
        NavigationLink(value: route) {
            VStack(spacing: 2) {
                ScoreRing(model: face.model, tint: face.tint, score: face.score, decimals: face.decimals, frame: frame,
                          diameter: diameter, hitDiameter: hit, loading: face.loading)
                    .frame(width: hit, height: diameter)
                // The ring's name in sentence case, grey, with a chevron: quiet beside the rings, and it says the
                // ring opens its page. Tracked capitals went in the calm-chrome round (2026-12-14).
                HStack(spacing: 4) {
                    Text(face.label)
                        .font(.system(.subheadline, weight: .medium))
                    Image(systemName: "chevron.right").font(.system(size: 11, weight: .semibold))
                }
                // Over the page's photo: the picture-safe grey (Forge round 2026-12-17).
                .foregroundStyle(ForgeColor.secondaryOnPicture)
                .lineLimit(1).minimumScaleFactor(0.8)
                .padding(.top, 8)
                if let band = face.band {
                    Text(verbatim: band)
                        .font(ForgeFont.caption)
                        .foregroundStyle(ForgeColor.secondaryOnPicture)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, NoopMetrics.space1)
                }
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(LiquidPressStyle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(face.label))
        .accessibilityValue(Text(face.spokenValue))
        .accessibilityHint(Text("Opens the trend and readings"))
        .accessibilityAddTraits(.isButton)
    }

    private func spoken(score: Double?, maxValue: Double, decimals: Int) -> String {
        // Before the first read the rings are loading, not empty (item 5).
        guard let score else {
            return snapshot.ringsReady ? String(localized: "no data yet") : String(localized: "loading")
        }
        if maxValue == 100 {
            return String(localized: "\(Int(score.rounded())) percent")
        }
        let number = String(format: "%.\(decimals)f", locale: AppLanguage.activeLocale, score)
        return String(localized: "\(number) out of \(Int(maxValue))")
    }

    // MARK: - Timeline

    /// The day directly on the picture: only what carries text has a surface, each entry its own.
    private var dayList: some View {
        VStack(alignment: .leading, spacing: 14) {
            Color.clear.frame(height: 0).id("forge-today-timeline")
            if showsTimeline {
                ForgeSectionTitle(title: "Timeline", action: (label: dayOpen ? "Show less" : "Show all", run: {
                    withAnimation(.snappy) { dayOpen.toggle() }
                }))
                timeline
            }
            if tilesBelowTimeline && showsTimeline && !editingWidgets {
                ForgeTodayWidgetArea(editing: $editingWidgets)
            }
        }
        .padding(.horizontal, NoopMetrics.todayMargin)
        .padding(.bottom, 24)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var timeline: some View {
        VStack(alignment: .leading, spacing: 12) {
            // One `now`, calendar-day steps: "now minus 86,400 s" is the wrong logical day around a DST change.
            let recentKeys = LogicalDay.keys(endingAt: Date(), count: 2, rolloverHour: Repository.logicalDayRolloverHour)
            let todayKey = recentKeys[1], yesterdayKey = recentKeys[0]
            let hidden = Set(hiddenRaw.split(separator: "\n").map(String.init))
            // Today with nothing to show is never a blank stretch of page: one line says why, in the words of the
            // other empty states here. Not while the calm-day line already speaks for the day.
            let todayDay = snapshot.timeline.first(where: { $0.id == todayKey })
            let todayEmpty = !(todayDay?.entries.contains(where: { !hidden.contains($0.id) && $0.id != currentHints.first?.id }) ?? false)
            if snapshot.loaded && todayEmpty && !(todayDay.map(calmSoFar) ?? false) {
                Text(snapshot.todayHasHeartRate == false
                     ? String(localized: "No heart rate from the strap yet today. The day fills in here once it syncs.")
                     : String(localized: "Nothing logged yet today. Workouts, meals and notes from the coach appear here as the day goes on."))
                    .font(ForgeFont.body)
                    .foregroundStyle(ForgeColor.secondaryOnPicture)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .forgeCard(radius: ForgeRadius.card, padding: 16)
            }
            // The day widget: today's latest three blocks; the whole day and the day before once opened.
            let shown = snapshot.timeline.filter {
                TimelineFeed.isShown(day: $0.id, today: todayKey, yesterday: yesterdayKey) && (dayOpen || $0.id == todayKey)
            }
            // The hint under the rings shows its entry; the day leaves it out rather than say it twice.
            let hintId = currentHints.first?.id
            ForEach(Array(shown.enumerated()), id: \.element.id) { index, day in
                if index > 0 || day.id != todayKey {
                    dayDivider(day.date)
                }
                if day.id == todayKey {
                    if calmSoFar(day) {
                        Text("A calm day so far: your values are within your range.")
                            .font(ForgeFont.body)
                            .foregroundStyle(ForgeColor.secondaryOnPicture)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .forgeCard(radius: ForgeRadius.card, padding: 16)
                    }
                }
                if day.id == todayKey { nowMark }
                let blocks = ForgeTimeline.blocks(day.entries.filter { !hidden.contains($0.id) && $0.id != hintId })
                ForEach(dayOpen || day.id != todayKey ? blocks : Array(blocks.prefix(3))) { block in
                    switch block {
                    case .card(let entry):
                        railed(time: entry.timed ? Self.railTimeText(entry.date) : nil, tint: railTint(entry.kind)) {
                            timelineEntry(entry)
                        }
                        .id(entry.id)
                    case .rows(let entries):
                        // Several small events keep their own times in their rows; the rail marks the block.
                        railed(time: nil, tint: ForgeColor.tertiary) { rowsCard(entries) }
                    }
                }
            }
        }
    }

    /// A new day on the rail: a solid dot, the day's name in bold and its date in grey.
    private func dayDivider(_ date: Date) -> some View {
        HStack(alignment: .center, spacing: 0) {
            Color.clear.frame(width: Self.railTimeWidth)
            Circle().fill(ForgeColor.text).frame(width: 10, height: 10)
                .frame(width: Self.railLineWidth)
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(dayTitle(date)).font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
                Text(date, format: Self.isNamedDay(date)
                    ? .dateTime.weekday(.abbreviated).day().month(.abbreviated).locale(AppLanguage.activeLocale)
                    : .dateTime.day().month(.abbreviated).locale(AppLanguage.activeLocale))
                    .font(.system(.subheadline)).foregroundStyle(ForgeColor.secondaryOnPicture)
            }
            .lineLimit(1).minimumScaleFactor(0.8)
            .legibleOnPhoto()
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .background(alignment: .leading) { railLine }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    // MARK: Rail

    /// The column the times stand in, wide enough for "23:59" and "11:59 p" at the default text size.
    private static let railTimeWidth: CGFloat = 44
    /// The column the line and its dots run in.
    private static let railLineWidth: CGFloat = 20

    /// The thin line the day hangs on, drawn through the dot column of every row.
    private var railLine: some View {
        // Reaches half the gap above and below, so the rows' lines join into one.
        Rectangle().fill(ForgeColor.separator).frame(width: 1)
            .padding(.vertical, -6)
            .padding(.leading, Self.railTimeWidth + Self.railLineWidth / 2 - 0.5)
            .accessibilityHidden(true)
    }

    /// One block of the day on the rail: its time on the left, a dot in its colour on the line, the card.
    private func railed<Content: View>(time: String?, tint: Color, @ViewBuilder content: () -> Content) -> some View {
        HStack(alignment: .top, spacing: 0) {
            Text(verbatim: time ?? "")
                .font(.system(.footnote).monospacedDigit())
                .foregroundStyle(ForgeColor.secondaryOnPicture)
                .lineLimit(1).minimumScaleFactor(0.7)
                .frame(width: Self.railTimeWidth - 6, alignment: .trailing)
                .padding(.trailing, 6)
                .padding(.top, 14)
                .legibleOnPhoto()
            Circle().fill(tint).frame(width: 8, height: 8)
                .overlay(Circle().stroke(ForgeColor.canvas, lineWidth: 2))
                .frame(width: Self.railLineWidth)
                .padding(.top, 18)
                .accessibilityHidden(true)
            content()
        }
        .background(alignment: .leading) { railLine }
    }

    /// The dot's colour says what kind of moment it is, in the colours the rest of the app uses for it.
    private func railTint(_ kind: ForgeTimeline.Entry.Kind) -> Color {
        switch kind {
        case .coach: ForgeColor.accent
        case .workout, .walks: ForgeColor.effort
        case .wake, .nap, .dayEnd: ForgeColor.rest
        case .meal, .fast: ForgeColor.food
        case .weight, .dayLog, .ecg, .notice: ForgeColor.tertiary
        }
    }

    /// Where the reader stands in the day: the time now on a small capsule, at the top of today.
    private var nowMark: some View {
        HStack(alignment: .center, spacing: 0) {
            Text(Self.railTimeText(Date()))
                .font(.system(.footnote, weight: .semibold).monospacedDigit())
                .foregroundStyle(ForgeColor.effortInk)
                .lineLimit(1).minimumScaleFactor(0.7)
                .frame(width: Self.railTimeWidth - 6, alignment: .trailing)
                .padding(.trailing, 6)
                .legibleOnPhoto()
            Circle().fill(ForgeColor.effort).frame(width: 10, height: 10)
                .frame(width: Self.railLineWidth)
            Text("Now")
                .font(.system(.caption, weight: .bold))
                .foregroundStyle(.white)
                .padding(.horizontal, 8).padding(.vertical, 3)
                .background(Capsule().fill(ForgeColor.effort))
            Spacer(minLength: 0)
        }
        .background(alignment: .leading) { railLine }
        .accessibilityElement(children: .combine)
    }

    /// Today and yesterday are named by word, so their divider adds the weekday; any other day's title is
    /// the weekday already.
    private static func isNamedDay(_ date: Date) -> Bool {
        Calendar.current.isDateInToday(date) || Calendar.current.isDateInYesterday(date)
    }

    private func dayTitle(_ date: Date) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(date) { return String(localized: "Today") }
        if cal.isDateInYesterday(date) { return String(localized: "Yesterday") }
        return date.formatted(.dateTime.weekday(.wide).locale(AppLanguage.activeLocale))
    }

    private static func timeText(_ date: Date) -> String {
        date.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale))
    }

    /// The rail's own short time: "9:00 PM" becomes "9:00 p" where the clock has twelve hours, so the
    /// column stays narrow and the cards beside it keep their width. A 24-hour clock is unchanged.
    private static func railTimeText(_ date: Date) -> String {
        date.formatted(.dateTime.hour(.defaultDigits(amPM: .narrow)).minute().locale(AppLanguage.activeLocale))
    }

    /// One of the day's large entries on its own card: the morning, the evening, a coach note, a notice.
    /// Its time stands on the rail beside it.
    private func timelineEntry(_ entry: ForgeTimeline.Entry) -> some View {
        entryCard(entry)
            .forgeCard(radius: ForgeRadius.card, padding: 16)
            // New since the reader last left Today, like an unread mail.
            .overlay(alignment: .topTrailing) {
                if isNew(entry) { newDot.padding(5) }
            }
            .contextMenu { entryMenu(entry) }
    }

    /// Neighbouring small events (a session, walks, a weigh-in, drinks, an ECG, a nap) as rows of one card,
    /// divided by a hairline, so a busy day reads as a few blocks rather than a dozen equal cards.
    private func rowsCard(_ entries: [ForgeTimeline.Entry]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
                if index > 0 {
                    Rectangle().fill(ForgeColor.separator).frame(height: 0.5).padding(.leading, 60)
                }
                entryCard(entry)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .id(entry.id)
                    .overlay(alignment: .topLeading) {
                        if isNew(entry) { newDot.padding(.leading, 8).padding(.top, 10) }
                    }
                    .contentShape(Rectangle())
                    .contextMenu { entryMenu(entry) }
            }
        }
        .forgeCard(radius: ForgeRadius.card, padding: 0)
    }

    private func isNew(_ entry: ForgeTimeline.Entry) -> Bool {
        seenBefore > 0 && entry.date.timeIntervalSince1970 > seenBefore
    }

    private var newDot: some View {
        Circle().fill(ForgeColor.accent).frame(width: 8, height: 8)
            .accessibilityLabel(Text("New"))
    }

    /// The time an entry shows in its own line, nil for a figure that only knows its day. A large entry
    /// has its time on the rail beside it, so only a row in a card of several carries its own.
    private func time(_ entry: ForgeTimeline.Entry) -> String? {
        entry.timed && ForgeTimeline.isRow(entry.kind) ? Self.timeText(entry.date) : nil
    }

    /// Holding an entry: hide it, ask why, hear its kind less often or not at all, or correct what it shows.
    @ViewBuilder private func entryMenu(_ entry: ForgeTimeline.Entry) -> some View {
        Button { hide(entry.id) } label: { Label("Hide", systemImage: "eye.slash") }
        switch entry.kind {
        case .coach(let origin):
            Button { whyEntry = entry } label: { Label("Why am I seeing this?", systemImage: "info.circle") }
            if let kind = Self.noteKind(origin) {
                Button { ForgeNotices.add(kind.rawValue, to: ForgeNotices.lessOftenKey) } label: {
                    Label("Less often", systemImage: "tortoise")
                }
                Button(role: .destructive) { UserDefaults.standard.set(false, forKey: kind.enabledKey) } label: {
                    Label("Turn this kind off", systemImage: "bell.slash")
                }
            }
        case .notice:
            if let topic = entry.notice?.topic, entry.notice?.key != ForgeNotices.nightPendingKey {
                Button { ForgeNotices.add(topic, to: ForgeNotices.lessOftenKey) } label: {
                    Label("Less often", systemImage: "tortoise")
                }
                Button(role: .destructive) { ForgeNotices.add(topic, to: ForgeNotices.mutedKey); Task { await load() } } label: {
                    Label("Turn this kind off", systemImage: "bell.slash")
                }
            }
        case .wake, .nap:
            Button(action: onSleep) { Label("Correct the night", systemImage: "pencil") }
        default:
            EmptyView()
        }
    }

    private func hide(_ id: String) {
        var ids = hiddenRaw.split(separator: "\n").map(String.init)
        ids.append(id)
        hiddenRaw = ids.suffix(200).joined(separator: "\n")
    }

    static func noteKind(_ origin: ForgeTimeline.CoachNote.Origin) -> ForgeCoachNotes.Kind? {
        switch origin {
        case .brief: return .morning
        case .afterWorkout: return .afterWorkout
        case .evening: return .evening
        default: return nil
        }
    }

    // MARK: Ratings

    private func rating(_ id: String) -> Int {
        ratingsRaw.split(separator: "\n").first { $0.hasPrefix(id + ":") }
            .flatMap { $0.split(separator: ":").last.flatMap { Int($0) } } ?? 0
    }

    private func rate(_ entry: ForgeTimeline.Entry, origin: ForgeTimeline.CoachNote.Origin, _ value: Int) {
        guard let id = entry.sourceId else { return }
        var lines = ratingsRaw.split(separator: "\n").map(String.init).filter { !$0.hasPrefix(id + ":") }
        if rating(id) != value { lines.append("\(id):\(origin.rawValue):\(value)") }
        ratingsRaw = lines.suffix(300).joined(separator: "\n")
        // A second thumbs down for a kind asks, once, whether to hear it less often. Nothing changes by itself.
        let downs = lines.filter { $0.hasSuffix(":\(origin.rawValue):-1") }.count
        if value < 0, downs >= 2, let kind = Self.noteKind(origin),
           !ForgeNotices.list(ForgeNotices.lessOftenKey).contains(kind.rawValue) {
            askLessOften = entry.id
        }
    }

    @ViewBuilder private func entryCard(_ entry: ForgeTimeline.Entry) -> some View {
        switch entry.kind {
        case .coach(let origin): coachCard(entry, origin: origin)
        case .workout: workoutCard(entry)
        case .wake: wakeCard(entry)
        case .nap: napCard(entry)
        case .weight: weightCard(entry)
        case .dayLog(let kind): dayLogCard(entry, kind: kind)
        case .meal: mealCard(entry)
        case .ecg: ecgCard(entry)
        case .fast: fastCard(entry)
        case .notice: if let notice = entry.notice { noticeCard(notice) }
        case .dayEnd: if let end = entry.dayEnd { dayEndCard(end) }
        case .walks: walksCard(entry)
        }
    }

    /// A notice's symbol from its topic and its colour from its tone, for its card and for the hint.
    static func noticeLook(_ notice: ForgeTimeline.Notice) -> (symbol: String, tint: Color) {
        let tint: Color = switch notice.tone {
        case .positive: ForgeColor.charge
        case .neutral: ForgeColor.accent
        case .caution: ForgeColor.effort
        // Red only for the raised body-signal warning; anything else that needs care is amber.
        case .critical: notice.key == MomentumKind.healthAlert.rawValue ? StrandPalette.statusCritical : ForgeColor.effort
        }
        // A notice made from a Momentum row wears that row's own symbol (`MomentumSymbol`), the same as on the
        // Momentum page; only the night still on the strap and other non-Momentum notices fall back to the topic.
        if let kind = MomentumSymbol.kind(forNoticeKey: notice.key) {
            return (MomentumSymbol.name(for: kind), tint)
        }
        let symbol: String = switch TimelineFeed.Topic(rawValue: notice.topic) {
        case .sleep: "moon.zzz.fill"
        case .load: "flame.fill"
        case .bodySignals: "waveform.path.ecg"
        case .movement: "figure.walk"
        case .goals: "flag.checkered"
        case .device: "dot.radiowaves.left.and.right"
        case nil: "info.circle.fill"
        }
        return (symbol, tint)
    }

    /// A notice from the data: what it is about, one line of why, and the one thing to do about it.
    private func noticeCard(_ notice: ForgeTimeline.Notice) -> some View {
        let (symbol, tint) = Self.noticeLook(notice)
        return VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: symbol)
                    .font(.system(.body, weight: .semibold))
                    .foregroundStyle(tint)
                    // A reached goal greets the reader once, the first time it shows.
                    .symbolEffect(.pulse, options: .repeat(2),
                                  isActive: notice.tone == .positive && seenBefore > 0 && notice.date.timeIntervalSince1970 > seenBefore)
                    .frame(width: 40, height: 40)
                    .background(Circle().fill(tint.opacity(ForgeOpacity.wash)))
                VStack(alignment: .leading, spacing: 3) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(notice.headline)
                            .font(.system(.body, weight: .semibold)).foregroundStyle(ForgeColor.text)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 6)
                    }
                    if !notice.detail.isEmpty {
                        Text(notice.detail)
                            .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondaryOnPicture)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            // The signals themselves stand on the morning entry and the Charge page; here only the question
            // that can calm the warning, so one fact is not drawn twice on the same page. Whether this
            // notice may ask at all is the notice's own answer (`asksForCause`), never a second reading of
            // its topic here.
            if notice.asksForCause {
                causeChips.padding(.leading, 52)
            }
            explainBlock(key: notice.key, title: notice.headline, figures: notice.detail)
            if let title = notice.actionTitle, notice.action != .none {
                HStack(spacing: 8) {
                    if notice.action == .charge {
                        NavigationLink(value: ForgeRoute.charge) {
                            Text(title).font(.system(.subheadline, weight: .medium)).foregroundStyle(ForgeColor.accent)
                                .padding(.horizontal, 14).frame(minHeight: 36)
                                .background(Capsule().fill(ForgeColor.fill))
                                .tapArea(4)
                        }
                        .buttonStyle(.plain)
                    } else {
                        ForgeChip(title: title, prominent: true) { perform(notice.action) }
                    }
                    // The second answer, where the notice has one: not prominent, because the first is the
                    // one that needs no screen change.
                    if let second = notice.secondaryActionTitle, notice.secondaryAction != .none {
                        ForgeChip(title: second) { perform(notice.secondaryAction) }
                    }
                }
                .padding(.leading, 52)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    /// What may explain raised signals, one tap each: a journal entry for today with a fixed key, which the
    /// warning reads in every language, so it calms down when the cause is known.
    private var causeChips: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Something that explains it?").font(.system(.footnote, weight: .medium))
                .foregroundStyle(ForgeColor.secondaryOnPicture)
            FlowRows(spacing: 8) {
                ForEach(JournalCause.chips, id: \.self) { cause in
                    ForgeChip(title: cause.chipTitle) { log(cause) }
                }
            }
        }
    }

    private func log(_ cause: JournalCause) {
        Task {
            await repo.saveJournalAnswer(day: Repository.logicalDayKey(Date()), question: cause.behaviourKey,
                                         answeredYes: true, notes: cause.key)
            // "Unwell" and the status "Sick" are the same statement about the same day. Keeping them apart
            // let the wearer answer the warning while the app went on proposing training, so the chip sets
            // the status too. `settingSick` owns both bounds: it never shortens a status the wearer set
            // themselves, and one tap lasts only for today.
            if cause == .sick, let sick = ActivityStatus.settingSick(from: ActivityStatusStore.load()) {
                ActivityStatusStore.save(sick)
            }
            model?.reevaluateIllness()
            await load()
        }
    }

    private func perform(_ action: ForgeTimeline.Notice.Action) {
        switch action {
        case .none: break
        case .charge: break
        case .plan: showPlan = true
        case .goals: router.openGoals()
        case .sleep: onSleep()
        case .confirmWake:
            CoachBriefStamp.confirmWake(day: Repository.logicalDayKey(Date()))
            Task { await load() }
        }
    }

    /// Up to here a note shows whole: about four lines of body text.
    private static let shortNoteLength = 180

    private func coachLabel(_ entry: ForgeTimeline.Entry, origin: ForgeTimeline.CoachNote.Origin) -> String {
        // The label says what kind of note it is, in the app's language, whatever first line the stored
        // text carries (older notes start with an English label).
        let label: String
        switch origin {
        case .brief: label = String(localized: "Coach · morning")
        case .checkIn: label = String(localized: "Coach · check-in")
        case .nudge: label = String(localized: "Coach")
        case .weeklyReview: label = String(localized: "Coach · weekly review")
        case .afterWorkout: label = String(localized: "Coach · after your workout")
        case .evening: label = String(localized: "Coach · evening")
        }
        return label
    }

    private func coachCard(_ entry: ForgeTimeline.Entry, origin: ForgeTimeline.CoachNote.Origin) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Label(coachLabel(entry, origin: origin), systemImage: "waveform.path.ecg")
                    .font(.system(.footnote, weight: .semibold))
                    .foregroundStyle(ForgeColor.accent)
                    .lineLimit(1).minimumScaleFactor(0.8)
                Spacer()
                Button { whyEntry = entry } label: {
                    Image(systemName: "info.circle")
                        .font(.system(.subheadline))
                        .foregroundStyle(ForgeColor.tertiary)
                        .frame(width: 32, height: 28)
                        // A 44 pt hit area around the same look (item 7).
                        .frame(minWidth: NoopButtonMetrics.minHitTarget, minHeight: NoopButtonMetrics.minHitTarget)
                        .contentShape(Rectangle())
                }
                .padding(.vertical, -8)
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Why am I seeing this?"))
            }
            Text(entry.title)
                .font(.system(.title3, weight: .bold))
                .foregroundStyle(ForgeColor.text)
                .fixedSize(horizontal: false, vertical: true)
            if ForgeNoteBasis.isOutdated(stored: entry.basis, current: snapshot.basis) {
                outdatedLine(origin: origin)
            }
            if askLessOften == entry.id, let kind = Self.noteKind(origin) {
                HStack(spacing: 8) {
                    Text("Hear notes like this less often?").font(.system(.subheadline, weight: .semibold))
                        .foregroundStyle(ForgeColor.text)
                    Spacer(minLength: 4)
                    ForgeChip(title: String(localized: "Yes"), prominent: true) {
                        ForgeNotices.add(kind.rawValue, to: ForgeNotices.lessOftenKey); askLessOften = nil
                    }
                    ForgeChip(title: String(localized: "No")) { askLessOften = nil }
                }
            }
            // The figures first, then the words about them.
            noteFigures(entry, origin: origin)
            if usedMemory(entry) {
                Button { onCoachSettings() } label: {
                    Label("From your memory", systemImage: "brain")
                        .font(.system(.footnote, weight: .medium))
                        .foregroundStyle(ForgeColor.secondaryOnPicture)
                        .frame(minHeight: 32).tapArea(6)
                }
                .buttonStyle(.plain)
            }
            if !entry.detail.isEmpty {
                let opened = openedNotes.contains(entry.id) || entry.detail.count <= Self.shortNoteLength
                Text(Self.markdown(entry.detail))
                    .font(ForgeFont.body)
                    .foregroundStyle(ForgeColor.secondaryOnPicture)
                    .lineLimit(opened ? nil : 4)
                    .fixedSize(horizontal: false, vertical: true)
                if !opened {
                    Button("Read more") { withAnimation(.snappy) { _ = openedNotes.insert(entry.id) } }
                        .font(.system(.subheadline, weight: .semibold))
                        .foregroundStyle(ForgeColor.accent)
                        .buttonStyle(.plain)
                        .frame(minHeight: 44, alignment: .leading)
                }
            }
            followUps(entry)
            FlowRows(spacing: 8) {
                if origin == .brief, Calendar.current.isDateInToday(entry.date), hasTodaysProposal {
                    ForgeChip(title: String(localized: "See the suggestion"), systemImage: "calendar.badge.plus",
                              prominent: true) { showPlan = true }
                }
                if coachFeatureEnabled {
                    // Only what the coach offered with this note: a note that asks nothing offers nothing.
                    // The answer comes under the note, not in a chat the reader has to open.
                    ForEach(entry.replies, id: \.self) { reply in
                        ForgeChip(title: reply) { answer(entry, reply) }
                    }
                }
                ForgeChip(title: String(localized: "Reply"), systemImage: "square.and.pencil", prominent: true) {
                    focusNote(entry); onCoach()
                }
                thumbs(entry, origin: origin)
            }
            .padding(.top, 2)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .onTapGesture { focusNote(entry); onCoach() }
        .accessibilityElement(children: .contain)
    }

    /// A reply to a note goes to the thread the note is in, so the coach reads it with the note in view
    /// rather than in whatever chat happened to be open.
    private func focusNote(_ entry: ForgeTimeline.Entry) {
        guard let id = entry.sourceId.flatMap(UUID.init(uuidString:)) else { return }
        coach.focusConversation(containing: id)
    }

    /// The night or Charge moved after the note was written: the figures under it are current, the words
    /// may not be. The morning note can be written again on request, never by itself.
    private func outdatedLine(origin: ForgeTimeline.CoachNote.Origin) -> some View {
        HStack(spacing: 8) {
            Label("Figures updated since this note", systemImage: "arrow.triangle.2.circlepath")
                .font(.system(.footnote, weight: .medium))
                .foregroundStyle(ForgeColor.secondaryOnPicture)
            if origin == .brief, coachFeatureEnabled {
                Spacer(minLength: 4)
                Button("Write again") {
                    CoachBriefStamp.invalidateForNewFigures()
                    Task { _ = await coach.startBriefIfNeeded() }
                }
                .font(.system(.footnote, weight: .semibold))
                .foregroundStyle(ForgeColor.accent)
                .buttonStyle(.plain)
                .frame(minHeight: 44)
            }
        }
    }

    // MARK: Coach under an entry (2026-11-07)

    private func thumbs(_ entry: ForgeTimeline.Entry, origin: ForgeTimeline.CoachNote.Origin) -> some View {
        let rated = entry.sourceId.map(rating) ?? 0
        return HStack(spacing: 0) {
            Button { rate(entry, origin: origin, 1) } label: {
                Image(systemName: rated > 0 ? "hand.thumbsup.fill" : "hand.thumbsup")
                    .font(.system(.subheadline)).foregroundStyle(rated > 0 ? ForgeColor.accent : ForgeColor.tertiary)
                    .frame(width: 36, height: 36)
                    .frame(minWidth: NoopButtonMetrics.minHitTarget, minHeight: NoopButtonMetrics.minHitTarget)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // Laid out at the 36 pt it was drawn at; the 44 pt hit area overlaps its neighbours (item 7).
            .padding(-4)
            .accessibilityLabel(Text("Helpful"))
            Button { rate(entry, origin: origin, -1) } label: {
                Image(systemName: rated < 0 ? "hand.thumbsdown.fill" : "hand.thumbsdown")
                    .font(.system(.subheadline)).foregroundStyle(rated < 0 ? ForgeColor.accent : ForgeColor.tertiary)
                    .frame(width: 36, height: 36)
                    .frame(minWidth: NoopButtonMetrics.minHitTarget, minHeight: NoopButtonMetrics.minHitTarget)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // Laid out at the 36 pt it was drawn at; the 44 pt hit area overlaps its neighbours (item 7).
            .padding(-4)
            .accessibilityLabel(Text("Not helpful"))
        }
    }

    /// A reply chip: answered under the note when the coach can, else in the chat with the note in view.
    private func answer(_ entry: ForgeTimeline.Entry, _ reply: String) {
        guard let id = entry.sourceId.flatMap(UUID.init(uuidString:)), coach.isConfigured, coach.dataConsent else {
            focusNote(entry); onAsk(reply); return
        }
        asking.insert(entry.id)
        Task {
            await coach.answerInline(to: id, question: reply)
            asking.remove(entry.id)
            await load()
        }
    }

    /// Questions asked under a note and the coach's answers, two sentences each; the chat has the rest.
    @ViewBuilder private func followUps(_ entry: ForgeTimeline.Entry) -> some View {
        if !entry.followUps.isEmpty || asking.contains(entry.id) {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(Array(entry.followUps.suffix(2).enumerated()), id: \.offset) { _, item in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.question).font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
                        Text(Self.markdown(Self.firstSentences(item.answer, 2)))
                            .font(ForgeFont.body).foregroundStyle(ForgeColor.secondaryOnPicture)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                if asking.contains(entry.id) {
                    ProgressView().controlSize(.small)
                } else {
                    Button { focusNote(entry); onCoach() } label: {
                        Text("More in the chat").font(.system(.footnote, weight: .semibold)).foregroundStyle(ForgeColor.accent)
                            .frame(minHeight: 36, alignment: .leading).tapArea(4)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: ForgeRadius.inner, style: .continuous).fill(ForgeColor.fill))
        }
    }

    /// The first sentences of an answer on one line: the rest is in the chat.
    static func firstSentences(_ text: String, _ count: Int) -> String {
        ForgeNoteFigures.sentences(text.split(whereSeparator: \.isNewline).joined(separator: " "))
            .prefix(count).joined(separator: " ")
    }

    /// Whether the coach drew on what it remembers about the reader for this note.
    private func usedMemory(_ entry: ForgeTimeline.Entry) -> Bool {
        guard let message = entry.sourceId.flatMap({ snapshot.notes[$0] }) else { return false }
        let memory: Set<ChatMessage.LocalContextCategory> = [.conversationMemory, .semanticMemory, .keywordMemory]
        return !message.memoryWrites.isEmpty || message.localContextUsed.contains(where: memory.contains)
            || message.toolsUsed.contains { $0.contains("fact") || $0.contains("memory") }
    }

    /// "Explain this" on an entry, and the coach's two sentences once written. Nothing without a coach.
    @ViewBuilder private func explainBlock(key: String, title: String, figures: String) -> some View {
        if let text = snapshot.explanations[key] {
            Text(Self.markdown(text))
                .font(ForgeFont.body).foregroundStyle(ForgeColor.secondaryOnPicture)
                .fixedSize(horizontal: false, vertical: true)
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(RoundedRectangle(cornerRadius: ForgeRadius.inner, style: .continuous).fill(ForgeColor.fill))
        } else if coachFeatureEnabled, coach.isConfigured {
            if asking.contains(key) {
                ProgressView().controlSize(.small)
            } else {
                ForgeChip(title: String(localized: "Explain this"), systemImage: "sparkles") {
                    asking.insert(key)
                    Task {
                        await coach.explainInline(key: key, title: title, figures: figures)
                        asking.remove(key)
                        await load()
                    }
                }
            }
        }
    }

    // MARK: Without a coach (2026-11-07)

    /// A session's Effort against the median of that sport's sessions over four months, when there are
    /// three to compare with; close to usual says so instead of a small number.
    private func versusUsual(_ row: WorkoutRow) -> String? {
        guard let strain = row.strain, let usual = snapshot.usualEffort[row.sport] else { return nil }
        let delta = UnitFormatter.effortValue(strain, scale: effortScale) - UnitFormatter.effortValue(usual, scale: effortScale)
        let step = effortScale == .whoop ? 0.6 : 3
        guard abs(delta) >= step else { return String(localized: "as usual") }
        let amount = effortScale == .whoop
            ? String(format: "%.1f", locale: AppLanguage.activeLocale, abs(delta)) : String(Int(abs(delta).rounded()))
        return delta > 0 ? String(localized: "\(amount) above usual") : String(localized: "\(amount) below usual")
    }

    /// What tomorrow needs most, from the same rules as the rest of the report: a growing sleep debt first,
    /// then a day above its Effort target. Nothing when neither holds.
    private func tomorrowHelp(_ end: ForgeTimeline.DayEnd) -> String? {
        if end.bedtime != nil { return String(localized: "What helps most tomorrow: an early night tonight.") }
        if let effort = snapshot.effortStored, let target = effortTarget,
           ForgeToday.position(effortStored: effort, target: target) == .above {
            return String(localized: "What helps most tomorrow: an easy day after today's load.")
        }
        return nil
    }

    /// What waits for the reader today, in one place: a proposed session and a weigh-in a weight goal misses.
    /// A weight goal with no weigh-in for a week.
    private var weighInDue: Bool {
        goalStore.activeGoals.contains { $0.kind == .weight }
            && (snapshot.lastWeighDay.map { $0 < Repository.localDayKey(Date().addingTimeInterval(-7 * 86_400)) } ?? true)
    }

    // MARK: Today card

    /// Today's suggestion from the coach still waiting for an answer, the card's own row: it cannot be put away, only
    /// answered (until 2026-11-28 a cross on the hint card hid it for the day, often without meaning to).
    private var todaysProposal: PlanProposal? {
        planStore.pending.first { $0.day == Repository.localDayKey(Date()) }
    }

    /// The coach's words for the advice that holds now (`TodayAdviceWords`), nil without them.
    private var adviceWords: TodayAdviceWords.Stored? {
        guard let advice = repo.trainingGuidance?.advice else { return nil }
        return TodayAdviceWords.load(day: Repository.localDayKey(Date()), adviceKey: TrainingGuidanceText.adviceKey(advice))
    }

    @ViewBuilder private var todayCard: some View {
        let guidance = repo.trainingGuidance
        // The suggestion has its own row and the coach speaks under the advice and in the timeline, so neither is
        // listed again among the hints.
        let feed = MomentumDoneToday.open(momentumStore.messages, raw: momentumDoneRaw, day: Repository.logicalDayKey(Date()))
        // With the Momentum tile on the board, the tile is Momentum's one place and this card keeps to the advice and
        // the hints (owner 2026-12-07); without it, the card carries the first message as before.
        let top = widgetStore.widgets.contains { $0.kind == .momentum } ? nil : feed.first
        let hints = currentHints.filter { hint in
            switch hint.source {
            case .proposal, .coach: return false
            case .notice(let notice): return notice.key != top?.kind.rawValue && hint.title != top?.headline
            case .weighIn: return true
            }
        }
        let proposal = todaysProposal
        // Swiped away for today (owner 2026-11-28): the card stays away until something in it changes, a new
        // advice, suggestion or hint. The Training tab keeps the advice in its own card.
        let fingerprint = TodayCardHidden.fingerprint(
            advice: guidance.map { TrainingGuidanceText.adviceKey($0.advice) },
            proposal: proposal?.id.uuidString, hints: hints.map(\.id) + (top.map { [$0.kind.rawValue] } ?? []))
        let hiddenToday = TodayCardHidden.isHidden(raw: todayCardHiddenRaw, day: Repository.logicalDayKey(Date()),
                                                   fingerprint: fingerprint)
        let hide = {
            withAnimation(.snappy) {
                todayCardHiddenRaw = TodayCardHidden.raw(day: Repository.logicalDayKey(Date()), fingerprint: fingerprint)
                todayCardJustHidden = true
            }
        }
        if (guidance != nil || proposal != nil || top != nil || !hints.isEmpty) && hiddenToday && todayCardJustHidden {
            // Right after a swipe: one line to take it back, as a removed row offers its undo. It leaves on its own.
            HStack(spacing: 10) {
                Image(systemName: "eye.slash").foregroundStyle(ForgeColor.secondary)
                Text("Today's advice is hidden until something changes.")
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 8)
                ForgeChip(title: String(localized: "Undo"), prominent: true) {
                    withAnimation(.snappy) { todayCardHiddenRaw = ""; todayCardJustHidden = false }
                }
            }
            .forgeCard(radius: ForgeRadius.card, padding: 12)
            .padding(.top, 4)
            .transition(.opacity)
            .task {
                try? await Task.sleep(for: .seconds(8))
                withAnimation(.easeOut) { todayCardJustHidden = false }
            }
        }
        if (guidance != nil || proposal != nil || top != nil || !hints.isEmpty) && !hiddenToday {
            let tint = top.map { $0.tone == .neutral ? ForgeColor.accent : MomentumTint.color(for: $0.tone) }
                ?? guidance.map { adviceTint($0.advice.stance) } ?? ForgeColor.accent
            MomentumSwipeToHide(onHide: hide) {
            VStack(alignment: .leading, spacing: NoopMetrics.space4) {
                if let top { momentumSection(top, waiting: feed.count - 1, target: guidance?.advice.effortTarget) }
                // The training advice speaks when it decides something (push, easy, rest); a plain "steady" day is
                // already said by the message above, so it is not repeated there.
                if let guidance, top == nil || guidance.advice.stance != .steady {
                    if top != nil { Rectangle().fill(ForgeColor.separator).frame(height: 0.5) }
                    adviceSection(guidance)
                }
                if let proposal { proposalRow(proposal) }
                if let guidance { advicePlanRows(guidance) }
                if !hints.isEmpty {
                    if guidance != nil || proposal != nil || top != nil {
                        Rectangle().fill(ForgeColor.separator).frame(height: 0.5)
                    }
                    VStack(alignment: .leading, spacing: 12) {
                        ForEach(hints) { hint in todayHintRow(hint) }
                    }
                }
                MomentumSwipeHint()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            // The advice's colour is passed as the wash; cards draw none since the calm-chrome round (2026-12-14).
            .forgeCard(radius: ForgeRadius.card, padding: 16, wash: tint)
            .padding(.top, 4)
            .environment(\.forgeAdviceTint, tint)
            // The swipe has a visible twin: a long press offers the same, so it can be found without knowing it.
            .contextMenu {
                Button { hide() } label: { Label("Hide this message for today", systemImage: "eye.slash") }
            }
            }
        }
    }

    /// Design prototype: today's message and advice as two short lines; the full words open on a tap.
    @ViewBuilder private var protoTodayCard: some View {
        let guidance = repo.trainingGuidance
        let feed = MomentumDoneToday.open(momentumStore.messages, raw: momentumDoneRaw, day: Repository.logicalDayKey(Date()))
        if guidance != nil || !feed.isEmpty {
            VStack(spacing: 0) {
                if let m = feed.first {
                    NavigationLink(value: MoreDestination.momentum) {
                        protoLine(symbol: MomentumSymbol.name(for: m.kind),
                                  tint: m.tone == .neutral ? StrandPalette.metricAmber : MomentumTint.color(for: m.tone),
                                  title: m.headline, line: Self.momentumTopic(m.kind))
                    }
                    .buttonStyle(.plain)
                }
                if let g = guidance {
                    if !feed.isEmpty { Rectangle().fill(ForgeColor.separator).frame(height: 0.5).padding(.leading, 64) }
                    Button { onCoach() } label: {
                        protoLine(symbol: TrainingGuidanceText.symbol(g.advice.stance), tint: adviceTint(g.advice.stance),
                                  title: TrainingGuidanceText.headline(g.advice), line: TrainingGuidanceText.overline)
                    }
                    .buttonStyle(.plain)
                }
            }
            .forgeCard(radius: ForgeRadius.card, padding: 4)
        }
    }

    private func protoLine(symbol: String, tint: Color, title: String, line: String) -> some View {
        HStack(alignment: .center, spacing: 12) {
            Image(systemName: symbol).font(.system(size: 20, weight: .semibold)).foregroundStyle(tint)
                .frame(width: 40, height: 40).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.system(.body, design: .rounded, weight: .semibold)).foregroundStyle(ForgeColor.text)
                    .lineLimit(2).fixedSize(horizontal: false, vertical: true)
                Text(line).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary).lineLimit(2)
            }
            Spacer(minLength: 8)
            Image(systemName: "chevron.right").font(.system(.footnote, weight: .semibold)).foregroundStyle(ForgeColor.tertiary)
        }
        .padding(.vertical, 12).padding(.horizontal, 12)
        .contentShape(Rectangle())
    }

    /// The advice: its symbol, what to do today as a sentence, why (the coach's words when they belong to this
    /// advice, the fixed reason otherwise) and the week against the goal.
    @ViewBuilder private func adviceSection(_ guidance: TrainingGuidanceReader.Snapshot) -> some View {
        let advice = guidance.advice
        let words = adviceWords
        HStack(alignment: .center, spacing: 12) {
            TrendsChangeSummary.categoryMark(TrainingGuidanceText.symbol(advice.stance), tint: adviceTint(advice.stance), size: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(TrainingGuidanceText.overline).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                Text(TrainingGuidanceText.headline(advice)).font(.system(.headline, design: .rounded, weight: .medium)).foregroundStyle(ForgeColor.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
            // The advice leads to its "why": a tap on it opens the coach, where it can be asked.
            if CoachFeaturePrefs.isEnabled {
                Image(systemName: "chevron.right").font(.system(.footnote, weight: .semibold)).foregroundStyle(ForgeColor.tertiary)
                    .accessibilityHidden(true)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { if CoachFeaturePrefs.isEnabled { onCoach() } }
        .accessibilityAddTraits(CoachFeaturePrefs.isEnabled ? .isButton : [])
        Group {
            if let words {
                // The coach's explanation opens its note in the chat, where it can be answered.
                Button {
                    if let id = UUID(uuidString: words.messageId) { coach.focusConversation(containing: id) }
                    onCoach()
                } label: {
                    Self.advicePreview(words.text)
                }
                .buttonStyle(.plain)
            } else {
                Text(TrainingGuidanceText.reason(advice)).lineLimit(2)
            }
        }
        .font(.system(.subheadline)).foregroundStyle(ForgeColor.secondary)
        .fixedSize(horizontal: false, vertical: true)
        if advice.state == .done {
            Text(TrainingGuidanceText.doneLine).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
        }
        if advice.ateTooLittle {
            Text(TrainingGuidanceText.ateTooLittle).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        // What the advice stands on: the nights behind it and whether last night was measured (item 9).
        if let basis = snapshot.basisLine {
            Text(basis).font(ForgeFont.caption).foregroundStyle(ForgeColor.tertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private static func advicePreview(_ text: String) -> some View {
        let bullets = text.split(whereSeparator: \.isNewline).compactMap { line -> String? in
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            guard let marker = trimmed.range(of: #"^(?:[-*+]|\d+[.)])\s+"#, options: .regularExpression),
                  marker.upperBound < trimmed.endIndex else { return nil }
            return String(trimmed[marker.upperBound...])
        }.prefix(3)

        return VStack(alignment: .leading, spacing: NoopMetrics.space2) {
            if bullets.isEmpty {
                Text(markdown(firstSentences(text, 1))).lineLimit(2)
            } else {
                ForEach(Array(bullets.enumerated()), id: \.offset) { _, item in
                    HStack(alignment: .firstTextBaseline, spacing: NoopMetrics.space1) {
                        Text(verbatim: "•")
                            .foregroundStyle(ForgeColor.secondary)
                            .frame(width: NoopMetrics.space2, alignment: .leading)
                            .accessibilityHidden(true)
                        Text(markdown(item)).lineLimit(2)
                    }
                }
            }
            Text("Read more")
                .font(ForgeFont.caption.weight(.semibold))
                .foregroundStyle(ForgeColor.accent)
        }
        .foregroundStyle(ForgeColor.text)
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }

    /// The day's message from Momentum: its headline, then a short paragraph in plain sentences: what the read says,
    /// what to do about it, and today's Effort range where Charge allows one. A tap opens the Momentum page, which
    /// keeps every row. The Effort range comes from the morning advice when there is one (`effortTarget`), else from
    /// Charge's own band, the same pair the Effort page uses, so two places never name two ranges.
    @ViewBuilder private func momentumSection(_ m: MomentumMessage, waiting: Int, target adviceTarget: ClosedRange<Double>?) -> some View {
        // The one target (`TodaySnapshot.effortTarget`): the advice's first, none from a carried Charge.
        let range = TodaySnapshot.effortTarget(advice: adviceTarget, ownCharge: snapshot.ringsReady ? snapshot.ownCharge : nil)
        let tint = m.tone == .neutral ? StrandPalette.metricAmber : MomentumTint.color(for: m.tone)
        HStack(alignment: .center, spacing: 12) {
            NavigationLink(value: MoreDestination.momentum) {
                HStack(spacing: 12) {
                    TrendsChangeSummary.categoryMark(MomentumSymbol.name(for: m.kind), tint: tint, size: 40)
                    // The card is Momentum by where it stands, so its title names the subject, as WHOOP's
                    // names a state; the sentence that says what to do leads the paragraph below.
                    Text(Self.momentumTopic(m.kind)).font(.system(.headline, design: .rounded, weight: .medium))
                        .foregroundStyle(ForgeColor.text)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if waiting > 0 {
                Text(verbatim: String(waiting).prependingPlus)
                    .font(ForgeFont.caption.monospacedDigit())
                    .foregroundStyle(ForgeColor.secondary)
            }
            Button {
                withAnimation(.snappy) {
                    momentumDoneRaw = MomentumDoneToday.raw(adding: m.kind, to: momentumDoneRaw, day: Repository.logicalDayKey(Date()))
                }
            } label: {
                Image(systemName: "checkmark").font(.system(.footnote, weight: .semibold)).foregroundStyle(ForgeColor.secondary)
                    .frame(width: NoopMetrics.compactControlSize, height: NoopMetrics.compactControlSize)
                    .background(Circle().strokeBorder(ForgeColor.separator))
                    .frame(width: NoopButtonMetrics.minHitTarget, height: NoopButtonMetrics.minHitTarget)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .sensoryFeedback(.success, trigger: momentumDoneRaw)
            .accessibilityLabel(Text("Done"))
        }
        // What to do leads, set apart; the reasons run on as one paragraph; the Effort range closes the card on a
        // line of its own, so it reads as the number to take away.
        VStack(alignment: .leading, spacing: 10) {
            Text(m.headline).font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
            let paragraph = [m.detail, m.actionLine].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " ")
            if !paragraph.isEmpty {
                // Two lines on Today (owner, 2026-12-18); the whole message stands on the Momentum page.
                Text(paragraph).font(.subheadline).foregroundStyle(ForgeColor.secondary).lineSpacing(3)
                    .lineLimit(2).truncationMode(.tail)
                NavigationLink(value: MoreDestination.momentum) {
                    Text("Read more").font(.system(.subheadline, weight: .medium)).foregroundStyle(ForgeColor.accent)
                }
                .buttonStyle(.plain)
            }
            if let range {
                let t = ForgeToday.targetText(range, scale: effortScale)
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Image(systemName: "bolt.fill").font(.system(.footnote, weight: .semibold)).foregroundStyle(ForgeColor.effort)
                        .accessibilityHidden(true)
                    Text("An Effort of \(t.low) to \(t.high) fits today.")
                        .font(.system(.subheadline, weight: .medium)).foregroundStyle(ForgeColor.text)
                }
            }
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    /// The subject of a Momentum message in one word the app already uses elsewhere.
    static func momentumTopic(_ kind: MomentumKind) -> String {
        switch kind {
        case .statusOverride: return String(localized: "Status")
        case .calibrating: return String(localized: "Calibrating")
        case .planDeviation: return String(localized: "Plan")
        case .weeklyTrainingGoal: return String(localized: "Weekly goal")
        case .milestone: return String(localized: "Goal")
        case .weightMilestone: return String(localized: "Weight")
        case .restDayNeeded: return String(localized: "Rest day")
        case .recoveryRead: return DomainTheme.charge.productName
        case .trainingSuggestion, .trainingAdvice, .trainingNote, .workoutMoment: return String(localized: "Training")
        case .morningTalk: return String(localized: "Good morning")
        case .experimentReminder: return String(localized: "Experiment")
        case .backOnFeet: return String(localized: "Status")
        case .caughtUp: return String(localized: "Strap")
        case .firstCharge: return DomainTheme.charge.productName
        case .learnedNew: return String(localized: "Learned")
        case .stepGoal, .stepsBelowUsual: return String(localized: "Steps")
        case .sleepCatchUp, .bedtimeTarget: return String(localized: "Sleep")
        case .streak: return String(localized: "Streak")
        case .hrvTrend: return String(localized: "HRV")
        case .healthAlert: return String(localized: "Alert")
        case .strapBattery: return String(localized: "Battery")
        case .cyclePhase: return String(localized: "Cycle")
        case .goalCheckIn: return String(localized: "Goals")
        }
    }

    /// The coach's suggestion for today, answered right here or changed in the plan.
    private func proposalRow(_ p: PlanProposal) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                TrendsChangeSummary.categoryMark("calendar.badge.plus", tint: ForgeColor.accent, size: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text(p.sport).font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
                    Text("A suggestion waits for your answer").font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                }
                Spacer(minLength: 0)
            }
            HStack(spacing: 8) {
                ForgeChip(title: String(localized: "Accept"), prominent: true) { planStore.accept(p.id) }
                ForgeChip(title: String(localized: "Change")) { showPlan = true }
                ForgeChip(title: String(localized: "Not this one")) { planStore.decline(p.id) }
            }
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: ForgeRadius.inner, style: .continuous).fill(ForgeColor.fill))
    }

    /// A planned session against the advice, moved only on a tap, and the session waiting for a rating (Q12, Q17).
    @ViewBuilder private func advicePlanRows(_ guidance: TrainingGuidanceReader.Snapshot) -> some View {
        if let move = guidance.movablePlan {
            VStack(alignment: .leading, spacing: 8) {
                Text(TrainingGuidanceText.easierFits(move.title)).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                ForgeChip(title: TrainingGuidanceText.moveToTomorrow) {
                    CoachPlanStore.shared.reschedule(move.id, toDay: move.tomorrow)
                    Task { await repo.refreshTrainingGuidance() }
                }
            }
        }
        // "How was yesterday?" (Q72) is a sheet, opened from its notification or the inbox row; a card inside this
        // card repeated the inbox (design round 2026-12-05).
    }

    /// One hint of the day, open: its own symbol, its headline, and the answers a notice carries.
    @ViewBuilder private func todayHintRow(_ hint: ForgeTodayHint) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            hintAction(hint) {
                HStack(spacing: 12) {
                    hintIcon(hint, size: 32)
                    Text(hint.title).font(.system(.subheadline, weight: .medium)).foregroundStyle(ForgeColor.text)
                        .lineLimit(2).multilineTextAlignment(.leading)
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right").font(.system(.caption, weight: .semibold))
                        .foregroundStyle(ForgeColor.tertiary)
                }
                .contentShape(Rectangle())
            }
            if case .notice(let notice) = hint.source, let title = notice.actionTitle,
               notice.action != .none, notice.action != .charge {
                HStack(spacing: 8) {
                    ForgeChip(title: title, prominent: true) { perform(notice.action) }
                    if let second = notice.secondaryActionTitle, notice.secondaryAction != .none {
                        ForgeChip(title: second) { perform(notice.secondaryAction) }
                    }
                }
                .padding(.leading, 44)
            }
        }
    }

    private func adviceTint(_ stance: AdviceStance) -> Color {
        switch stance {
        case .push: return ForgeColor.charge
        case .steady: return ForgeColor.accent
        case .easy: return ForgeColor.effort
        case .rest: return ForgeColor.rest
        }
    }

    /// Today's hint candidates, most pressing first, from the one place that chooses them.
    private var currentHints: [ForgeTodayHint] {
        guard snapshot.loaded else { return [] }
        let todayKey = Repository.logicalDayKey(Date())
        let hidden = Set(hiddenRaw.split(separator: "\n").map(String.init))
        let entries = snapshot.timeline.first { $0.id == todayKey }?.entries.filter { !hidden.contains($0.id) } ?? []
        return ForgeTodayHint.candidates(today: entries, proposal: hasTodaysProposal, weighIn: weighInDue,
                                         dismissed: ForgeTodayHint.dismissed(hintDismissedRaw, day: todayKey))
    }

    private func hintIcon(_ hint: ForgeTodayHint, size: CGFloat) -> some View {
        let look: (symbol: String, tint: Color) = switch hint.source {
        case .notice(let notice): Self.noticeLook(notice)
        case .coach: ("waveform.path.ecg", ForgeColor.accent)
        case .proposal: ("calendar.badge.plus", ForgeColor.accent)
        case .weighIn: ("figure.stand", ForgeColor.rest)
        }
        // The widgets' mark: the symbol in the hint's colour, one icon style on the page.
        return TrendsChangeSummary.categoryMark(look.symbol, tint: look.tint, size: size)
    }

    /// Where a hint leads: its notice's action, the Charge page, the plan, the weight page; a coach note
    /// opens in place.
    @ViewBuilder private func hintAction<Label: View>(_ hint: ForgeTodayHint, @ViewBuilder label: () -> Label) -> some View {
        switch hint.source {
        case .notice(let notice) where notice.action == .charge:
            NavigationLink(value: ForgeRoute.charge) { label() }.buttonStyle(.plain)
        case .notice(let notice) where notice.action.commits:
            // Inert on purpose: the card does not say what the action would do, and a tap that commits
            // something unsaid is the defect. Its chips below carry the answers, in words.
            label()
        case .notice(let notice):
            Button { perform(notice.action) } label: { label() }.buttonStyle(.plain)
        case .coach:
            Button { withAnimation(.snappy) { hintNoteOpen.toggle() } } label: { label() }.buttonStyle(.plain)
        case .proposal:
            Button { showPlan = true } label: { label() }.buttonStyle(.plain)
        case .weighIn:
            NavigationLink(value: TabRoute.weight) { label() }.buttonStyle(.plain)
        }
    }


    /// True when today has no notice, last night's vitals were measured, and every vital sits in the wearer's
    /// usual range. Asked of the shared vitals snapshot, the one the Health tab's head counts from, so this line
    /// and that head cannot disagree about whether the values are within range.
    private func calmSoFar(_ day: ForgeTimeline.Day) -> Bool {
        guard snapshot.loaded, !day.entries.contains(where: { $0.kind == .notice }), let v = vitals.snapshot else {
            return false
        }
        let measuredLastNight = ForgeVitalsReadout.Snapshot.bandedKeys.contains { v.recency($0) == .lastNight }
        return measuredLastNight && VitalReadout.allInsideUsual(v.headline)
    }

    /// The coach's emphasis rendered (bold figures), never raw asterisks. A list item's leading dash becomes a
    /// bullet: the inline parser keeps "- " as text, and a brief written as a list showed its dashes raw.
    static func markdown(_ text: String) -> AttributedString {
        let bulleted = text.split(separator: "\n", omittingEmptySubsequences: false).map { line -> String in
            let trimmed = line.drop(while: { $0 == " " })
            guard trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") else { return String(line) }
            return "• " + trimmed.dropFirst(2)
        }.joined(separator: "\n")
        return (try? AttributedString(markdown: bulleted, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)))
            ?? AttributedString(bulleted)
    }

    // MARK: Figures under a coach note (read on the device, never written by the model)

    @ViewBuilder private func noteFigures(_ entry: ForgeTimeline.Entry, origin: ForgeTimeline.CoachNote.Origin) -> some View {
        if origin == .brief || origin == .checkIn, !snapshot.drivers.isEmpty,
           Calendar.current.isDateInToday(entry.date) {
            driverRows
        } else if let row = entry.workoutId.flatMap({ snapshot.workouts[$0] }) {
            NavigationLink(value: ForgeRoute.workout(startTs: row.startTs, sport: row.sport)) {
                HStack(spacing: 10) {
                    WorkoutTypeIcon(workoutType: row.sport, size: 15, weight: .semibold,
                                    color: AppleInspiredColors.role(forSport: row.sport).color)
                        .frame(width: 32, height: 32)
                        .background(Circle().fill(ForgeColor.fill))
                    VStack(alignment: .leading, spacing: 1) {
                        Text(Repository.sessionName(row, titles: repo.sessionTitles))
                            .font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
                        Text(workoutDetail(row)).font(.system(.caption)).foregroundStyle(ForgeColor.secondaryOnPicture)
                    }
                    Spacer()
                    if let strain = row.strain {
                        Text(ForgeToday.effortText(strain, scale: effortScale))
                            .font(ForgeFont.figure(20)).foregroundStyle(ForgeColor.text)
                    }
                }
                .padding(10)
                .background(RoundedRectangle(cornerRadius: ForgeRadius.inner, style: .continuous).fill(ForgeColor.fill))
            }
            .buttonStyle(.plain)
            if let zones = WorkoutZones.percents(row.zonesJSON) {
                ForgeZoneBar(percents: zones,
                             minutes: (row.durationS ?? Double(max(row.endTs - row.startTs, 0))) / 60)
            }
        } else if origin == .evening, let effort = snapshot.effortStored,
                  let target = effortTarget, Calendar.current.isDateInToday(entry.date) {
            ForgeEffortTargetBar(effort: effort, target: target, scale: effortScale)
        }
        // The night a morning note reads, inside the note instead of beside it.
        if let night = entry.wake.flatMap({ snapshot.nights[Int($0.timeIntervalSince1970)] }) {
            Button(action: onSleep) { nightSummary(night) }
                .buttonStyle(.plain)
                .padding(12)
                .background(RoundedRectangle(cornerRadius: ForgeRadius.inner, style: .continuous).fill(ForgeColor.fill))
        }
    }

    /// Today's two strongest Charge drivers, each night placed on the wearer's usual range, read through the
    /// Charge page's own function; the rest wait on the Charge page, one tap away. Three rows with tracks
    /// made the morning entry nearly a screen tall.
    private var driverRows: some View {
        VStack(alignment: .leading, spacing: 8) {
            rangeRows(Array(snapshot.drivers.prefix(2)))
            if snapshot.drivers.count > 2 {
                NavigationLink(value: ForgeRoute.charge) {
                    HStack(spacing: 4) {
                        Text("All factors")
                        Image(systemName: "chevron.right").font(.system(.caption, weight: .semibold))
                    }
                    .font(.system(.subheadline, weight: .medium))
                    .foregroundStyle(ForgeColor.accent)
                }
                .buttonStyle(.plain)
            }
        }
    }

    /// Driver rows with the usual range behind the night's figure, where there is one.
    private func rangeRows(_ drivers: [ChargeDriver]) -> some View {
        VStack(spacing: 0) {
            ForEach(Array(drivers.enumerated()), id: \.offset) { index, driver in
                if index > 0 { Rectangle().fill(ForgeColor.separator).frame(height: 0.5) }
                let range = snapshot.driverRanges[driver.label]
                ForgeWhyRow(label: driver.label, value: ForgeToday.driverValue(driver.valueText), delta: driver.deltaPoints,
                            usual: range?.text ?? (driver.baselineText.isEmpty ? nil : ForgeToday.driverUsual(driver.baselineText)),
                            track: range.map { ($0.position, nil) }, band: range?.band)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(ChargeBreakdownFormat.driverAccessibilityLabel(driver)))
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 2)
        // The warm inset of the surface, not the cool grey of a system fill, which sat on the sand as a stain. A fixed
        // light wash inside the card, not a second card fill: two card alphas compounded into a block more solid than
        // the card around it. Reduce Transparency still makes it solid.
        .background(ForgeCardSurface(radius: ForgeRadius.inner, tone: ForgeColor.raised)
            .environment(\.forgeSurfaceOpacity, 0.45))
    }

    private var hasTodaysProposal: Bool {
        planStore.pending.contains(where: { $0.day == Repository.localDayKey(Date()) })
    }

    @ViewBuilder private func workoutCard(_ entry: ForgeTimeline.Entry) -> some View {
        if let row = entry.sourceId.flatMap({ snapshot.workouts[$0] }) {
            let tint = AppleInspiredColors.role(forSport: row.sport).color
            NavigationLink(value: ForgeRoute.workout(startTs: row.startTs, sport: row.sport)) {
                factRow(icon: AnyView(WorkoutTypeIcon(workoutType: row.sport, size: 15, weight: .semibold, color: tint)),
                        tint: tint, title: Repository.sessionName(row, titles: repo.sessionTitles),
                        detail: [workoutDetail(row), versusUsual(row)].compactMap { $0 }.joined(separator: " · "),
                        time: time(entry), value: row.strain.map { ForgeToday.effortText($0, scale: effortScale) },
                        unit: DomainTheme.effort.productName)
                    .forgeEventTile()
            }
            .buttonStyle(LiquidPressStyle())
        }
    }

    /// A weigh-in with its time (only entries that record one reach the timeline).
    private func weightCard(_ entry: ForgeTimeline.Entry) -> some View {
        let system = UnitSystem(rawValue: unitSystemRaw) ?? .metric
        return NavigationLink(value: TabRoute.weight) {
            factRow(symbol: "figure.stand", tint: ForgeColor.rest, title: String(localized: "Weight logged"),
                    detail: snapshot.weightChange30d.map {
                        String(localized: "\(UnitFormatter.massFromKilograms($0, system: system).replacingOccurrences(of: "-", with: "−")) in 30 days")
                    },
                    time: time(entry), value: entry.value.map { UnitFormatter.massFromKilograms($0, system: system) }, unit: "")
                .forgeEventTile()
        }
        .buttonStyle(LiquidPressStyle())
    }

    private func workoutDetail(_ row: WorkoutRow) -> String {
        var parts: [String] = []
        let secs = row.durationS ?? Double(max(row.endTs - row.startTs, 0))
        parts.append(String(localized: "\(Int(secs / 60)) min"))
        if let dm = row.distanceM, dm > 0 { parts.append(UnitFormatter.distanceFromMeters(dm, system: distanceSystem)) }
        if parts.count < 2, let k = row.energyKcal, k > 0 { parts.append("\(Int(k.rounded())) kcal") }
        return parts.joined(separator: " · ")
    }

    private func wakeCard(_ entry: ForgeTimeline.Entry) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button(action: onSleep) {
                Group {
                    if let night = snapshot.nights[Int(entry.date.timeIntervalSince1970)] {
                        nightSummary(night)
                    } else {
                        factRow(symbol: "sun.horizon.fill", tint: ForgeColor.rest, title: String(localized: "Woke up"), detail: nil,
                                value: entry.value.map(Self.hoursMinutes), unit: String(localized: "h asleep"))
                    }
                }
                .frame(maxWidth: .infinity)
                .forgeEventTile()
            }
            .buttonStyle(LiquidPressStyle())
            // This morning's night with no coach note over it is the morning report: what moved the
            // Charge, and what it means for training, in the words Momentum uses for the same band.
            if Repository.logicalDayKey(entry.date.addingTimeInterval(4 * 3600)) == Repository.logicalDayKey(Date()) {
                if !snapshot.drivers.isEmpty { driverRows }
                if hasTodaysProposal {
                    ForgeChip(title: String(localized: "See the suggestion"), systemImage: "calendar.badge.plus",
                              prominent: true) { showPlan = true }
                } else if snapshot.charge.carriedCaption == nil, let charge = chargeScore,
                          let line = MomentumBuilder.recoveryActionLine(charge) {
                    // Once the morning advice is given, the Today card says what the day is for; the night card
                    // then keeps only the way into it, so it can neither repeat nor contradict the advice.
                    if repo.trainingGuidance == nil {
                        Text(line).font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.text)
                    }
                    // The line leads somewhere: a calm breath on a low day, a session on a good one.
                    if [ChargeBand.depleted, .low].contains(ChargeBand.of(score: charge)) {
                        ForgeChip(title: String(localized: "Breathe for two minutes"), systemImage: "wind", prominent: true) {
                            router.openBreathe()
                        }
                    } else {
                        ForgeChip(title: String(localized: "Start a session"), systemImage: "figure.run", prominent: true,
                                  action: onWorkout)
                    }
                }
                if snapshot.charge.carriedCaption == nil, let charge = chargeScore,
                   [ChargeBand.depleted, .low].contains(ChargeBand.of(score: charge)) {
                    causeChips
                }
                if let charge = chargeScore {
                    explainBlock(key: "morning", title: String(localized: "This morning's Charge"),
                                 figures: (["Charge \(Int(charge.rounded()))"]
                                           + snapshot.drivers.prefix(3).map { "\($0.label) \($0.valueText)" }).joined(separator: ", "))
                }
            }
        }
    }

    /// The day's detected and imported walks in one entry; opened, each one leads to its own page.
    @ViewBuilder private func walksCard(_ entry: ForgeTimeline.Entry) -> some View {
        let rows = entry.walkIds.compactMap { snapshot.workouts[$0] }
        let open = openedNotes.contains(entry.id)
        VStack(alignment: .leading, spacing: 10) {
            Button { withAnimation(.snappy) { toggle(entry.id) } } label: {
                factRow(symbol: "figure.walk", tint: AppleInspiredColors.role(forSport: "Walking").color,
                        title: String(localized: "\(rows.count) walks"),
                        detail: rows.compactMap(\.distanceM).reduce(0, +) > 0
                            ? UnitFormatter.distanceFromMeters(rows.compactMap(\.distanceM).reduce(0, +), system: distanceSystem) : nil,
                        time: time(entry), value: entry.value.map(Self.hoursMinutes), unit: String(localized: "h walked"))
            }
            .buttonStyle(.plain)
            .accessibilityHint(Text(open ? "Hides the walks" : "Shows each walk"))
            if open {
                ForEach(rows, id: \.startTs) { row in
                    NavigationLink(value: ForgeRoute.workout(startTs: row.startTs, sport: row.sport)) {
                        HStack {
                            Text(Self.timeText(Date(timeIntervalSince1970: TimeInterval(row.startTs))))
                                .font(.system(.subheadline).monospacedDigit()).foregroundStyle(ForgeColor.secondaryOnPicture)
                            Text(workoutDetail(row)).font(.system(.subheadline)).foregroundStyle(ForgeColor.text)
                            Spacer()
                            Image(systemName: "chevron.right").font(.caption).foregroundStyle(ForgeColor.tertiary)
                        }
                        .frame(minHeight: 36)
                        .tapArea(4)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func toggle(_ id: String) {
        if openedNotes.contains(id) { openedNotes.remove(id) } else { openedNotes.insert(id) }
    }

    /// The evening report: Effort against today's target, the sessions, tomorrow's plan, and the bedtime
    /// only while sleep debt grows.
    private func dayEndCard(_ end: ForgeTimeline.DayEnd) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Label("Your day", systemImage: "moon.stars.fill")
                    .font(.system(.footnote, weight: .semibold))
                    .foregroundStyle(ForgeColor.secondary)
                Spacer(minLength: 6)
            }
            if let effort = snapshot.effortStored, let target = effortTarget {
                ForgeEffortTargetBar(effort: effort, target: target, scale: effortScale)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(end.sessions == 0 ? String(localized: "No session recorded today.")
                     : end.sessions == 1 ? String(localized: "One session today.")
                     : String(localized: "\(end.sessions) sessions today."))
                if let tomorrow = end.tomorrow { Text(tomorrow) }
                if let bed = end.bedtime {
                    Text("For your sleep need, in bed by \(Self.timeText(bed)).")
                }
                if let help = tomorrowHelp(end) {
                    Text(help).font(.system(.body, weight: .semibold)).foregroundStyle(ForgeColor.text)
                }
            }
            .font(ForgeFont.body)
            .foregroundStyle(ForgeColor.secondaryOnPicture)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The night in one block: when it ran, its Rest, how long, its stages.
    private func nightSummary(_ night: ForgeRecentSleep.Night) -> some View {
        var parts = [String(localized: "\(night.start.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale))) to \(night.end.formatted(.dateTime.hour().minute().locale(AppLanguage.activeLocale)))")]
        if let rest = snapshot.restByDay[Repository.localDayKey(night.end)] {
            parts.append("\(DomainTheme.rest.productName) \(Int(rest.rounded()))")
        }
        return VStack(spacing: 10) {
            factRow(symbol: "sun.horizon.fill", tint: ForgeColor.rest, title: String(localized: "Woke up"),
                    detail: parts.joined(separator: " · "), value: Self.hoursMinutes(night.asleepMinutes),
                    unit: String(localized: "h asleep"))
            if night.deep + night.rem + night.light + night.awake > 0 {
                ForgeStageStrip(deep: night.deep, rem: night.rem, light: night.light, awake: night.awake)
            }
        }
    }

    private func napCard(_ entry: ForgeTimeline.Entry) -> some View {
        Button(action: onSleep) {
            factRow(symbol: "moon.zzz.fill", tint: ForgeColor.rest, title: String(localized: "Nap"), detail: nil,
                    time: time(entry), value: entry.value.map(Self.hoursMinutes), unit: String(localized: "h asleep"))
                .forgeEventTile()
        }
        .buttonStyle(LiquidPressStyle())
    }

    @ViewBuilder private func dayLogCard(_ entry: ForgeTimeline.Entry, kind: ForgeTimeline.DayLog.Kind) -> some View {
        let value = entry.value ?? 0
        switch kind {
        case .drink:
            NavigationLink(value: TabRoute.hydration) {
                factRow(symbol: "drop.fill", tint: StrandPalette.metricCyan, title: String(localized: "Drink"), detail: nil,
                        time: time(entry), value: UnitFormatter.localizedMark(String(format: "%.1f", HydrationGoal.litres(fromML: value))), unit: "L")
                    .forgeEventTile()
            }
            .buttonStyle(LiquidPressStyle())
        case .food:
            NavigationLink(value: TabRoute.energy) {
                factRow(symbol: "fork.knife", tint: ForgeColor.effort, title: String(localized: "Food"), detail: nil,
                        time: time(entry), value: "\(Int(value.rounded()))", unit: "kcal")
                    .forgeEventTile()
            }
            .buttonStyle(LiquidPressStyle())
        case .journal:
            NavigationLink(value: MoreDestination.insights) {
                factRow(symbol: "book.closed.fill", tint: ForgeColor.accent, title: String(localized: "Journal"), detail: nil,
                        time: time(entry), value: "\(Int(value))", unit: String(localized: "entries"))
                    .forgeEventTile()
            }
            .buttonStyle(LiquidPressStyle())
        }
    }

    /// A logged meal at the time it was eaten, with its photo or the still life of its main food group.
    private func mealCard(_ entry: ForgeTimeline.Entry) -> some View {
        let picture: FoodMealPicture.Source? = entry.sourceId.flatMap { raw in
            if raw.hasPrefix("photo:") { return .photo(String(raw.dropFirst("photo:".count))) }
            return FoodGroupMotif(rawValue: String(raw.dropFirst("motif:".count))).map { .motif($0) }
        }
        let icon = picture.map { AnyView(FoodMealPicture(source: $0, height: 34).frame(width: 34).clipShape(.circle)) }
            ?? AnyView(Image(systemName: "fork.knife").font(.system(.subheadline, weight: .semibold)).foregroundStyle(ForgeColor.food))
        return NavigationLink(value: ForgeRoute.food) {
            factRow(icon: icon, tint: ForgeColor.food, title: entry.title, detail: entry.detail, time: time(entry),
                    value: "\(Int((entry.value ?? 0).rounded()))", unit: "kcal")
                .forgeEventTile()
        }
        .buttonStyle(LiquidPressStyle())
    }

    /// Each endpoint opens Nutrition, where the underlying fast can be edited.
    private func fastCard(_ entry: ForgeTimeline.Entry) -> some View {
        let title = entry.value == nil ? String(localized: "Fast started") : String(localized: "Fasted \(entry.title)")
        return NavigationLink(value: ForgeRoute.food) {
            factRow(symbol: "timer", tint: ForgeColor.food, title: title, detail: "", time: time(entry),
                    value: nil, unit: "")
                .forgeEventTile()
        }
        .buttonStyle(LiquidPressStyle())
    }

    private func ecgCard(_ entry: ForgeTimeline.Entry) -> some View {
        NavigationLink(value: MoreDestination.ecg) {
            factRow(symbol: "waveform.path.ecg.rectangle", tint: ForgeColor.accent, title: String(localized: "ECG"), detail: nil,
                    time: time(entry), value: entry.value.map { "\(Int($0))" }, unit: "bpm")
                .forgeEventTile()
        }
        .buttonStyle(LiquidPressStyle())
    }

    /// The timeline's plain event, laid out like a mail: what happened and its time on the first line,
    /// the detail and its figure on the second, beside a round icon.
    private func factRow(symbol: String, tint: Color, title: String, detail: String?, time: String? = nil,
                         value: String?, unit: String) -> some View {
        factRow(icon: AnyView(Image(systemName: symbol).font(.system(.subheadline, weight: .semibold)).foregroundStyle(tint)),
                tint: tint, title: title, detail: detail, time: time, value: value, unit: unit)
    }

    private func factRow(icon: AnyView, tint: Color, title: String, detail: String?, time: String?,
                         value: String?, unit: String) -> some View {
        HStack(alignment: .center, spacing: 12) {
            icon
                .frame(width: 34, height: 34)
                .background(Circle().fill(tint.opacity(ForgeOpacity.wash)))
            VStack(alignment: .leading, spacing: 3) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(title).font(.system(.body, weight: .semibold)).foregroundStyle(ForgeColor.text).lineLimit(2)
                    Spacer(minLength: 6)
                    if let time {
                        Text(time).font(.system(.footnote).monospacedDigit()).foregroundStyle(ForgeColor.secondaryOnPicture)
                    }
                }
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    if let detail {
                        Text(detail).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondaryOnPicture).lineLimit(2)
                    }
                    Spacer(minLength: 6)
                    if let value {
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text(value).font(ForgeFont.figure(19)).foregroundStyle(ForgeColor.text)
                            if !unit.isEmpty {
                                Text(unit).font(.system(.caption)).foregroundStyle(ForgeColor.secondaryOnPicture)
                            }
                        }
                        .lineLimit(1)
                        // The figure is the row's point: the detail beside it wraps, the figure never cuts off.
                        .fixedSize()
                        .layoutPriority(1)
                    }
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// The moment the note policy judges against. DEBUG `--forge-notes-at HH:MM` pins it to that time of
    /// today, so the after-workout and evening notes can be exercised in the simulator outside their hours.
    private static func notesClock(_ now: Date) -> Date {
        #if DEBUG
        let args = CommandLine.arguments
        if let i = args.firstIndex(of: "--forge-notes-at"), i + 1 < args.count {
            let parts = args[i + 1].split(separator: ":").compactMap { Int($0) }
            if parts.count == 2,
               let pinned = Calendar.current.date(bySettingHour: parts[0], minute: parts[1], second: 0, of: now) {
                return pinned
            }
        }
        #endif
        return now
    }

    #if DEBUG
    private static func demoCoachNotes(now: Date) -> [ForgeTimeline.CoachNote] {
        let cal = Calendar.current
        func at(_ hour: Int, _ minute: Int, daysAgo: Int = 0) -> Date {
            let day = cal.date(byAdding: .day, value: -daysAgo, to: now) ?? now
            return cal.date(bySettingHour: hour, minute: minute, second: 0, of: day) ?? now
        }
        return [
            .init(id: "demo-evening", date: at(20, 55), text: String(localized: "Evening recap") + "\n\nStrong day, inside your Effort target. Strength took most of it; an early night keeps tomorrow's Charge up.", origin: .evening),
            .init(id: "demo-workout", date: at(11, 5), text: String(localized: "After your workout") + "\n\nSteady walk, heart rate stayed easy. Good recovery work after yesterday's strength session.", origin: .afterWorkout),
            .init(id: "demo-brief", date: at(7, 52), text: "Well recovered, push a bit today. HRV is above your usual range and resting heart rate is low. A harder session fits.", origin: .brief),
            .init(id: "demo-weekly", date: at(21, 30, daysAgo: 1), text: String(localized: "Weekly review") + "\n\nFive sessions this week, the plan is on track. Sleep held at about seven and a half hours.", origin: .weeklyReview),
        ].filter { $0.date <= now }
    }
    #endif

    /// A walk the wearer did not start: detected by the strap or the app, or imported. Those of a day share
    /// one entry; a walk started here, logged by hand or from a file stays an entry of its own.
    static func bundlesAsWalk(_ row: WorkoutRow) -> Bool {
        guard row.sport.localizedCaseInsensitiveContains("walk") else { return false }
        switch WorkoutSource.classify(row.source) {
        case .whoop, .apple, .detected, .confirmed, .oura: return true
        case .manual, .lifting, .activityFile, .hevy: return false
        }
    }

    static func hoursMinutes(_ minutes: Double) -> String {
        let total = Int(minutes.rounded())
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    // MARK: - Load

    /// How far back the timeline reaches: today and yesterday (`TimelineFeed.isShown`).
    private static let timelineDays = 2

    /// Where a figure that only knows its day sits: the start of that logical day, below what has a time.
    private static func endOfTimelineDay(_ day: String) -> Date? {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f.date(from: day).flatMap { Calendar.current.date(byAdding: .hour, value: 4, to: $0) }
    }

    /// The food log's meals of the shown days, each at the time it was eaten, and the days they cover.
    private static func meals(repo: Repository, now: Date) async -> (meals: [ForgeTimeline.Meal], days: Set<String>) {
        guard let store = await repo.storeHandle(),
              let first = Calendar.current.date(byAdding: .day, value: -(timelineDays - 1), to: now) else { return ([], []) }
        let entries = (try? await store.foodLogEntries(from: Repository.localDayKey(first), to: Repository.localDayKey(now))) ?? []
        var out: [ForgeTimeline.Meal] = []
        for (_, dayEntries) in Dictionary(grouping: entries, by: \.day) {
            for meal in FoodLog.meals(dayEntries) {
                let picture = meal.entries.lazy.compactMap(\.photoId).first.map { "photo:\($0)" }
                    ?? FoodGroupMotif.forMeal(meal.entries).map { "motif:\($0.rawValue)" }
                let foods = meal.entries.map { $0.name.components(separatedBy: ", ").first ?? $0.name }.joined(separator: ", ")
                out.append(.init(id: meal.id, date: meal.start, title: FoodText.meal(meal.kind), foods: foods,
                                 kcal: meal.totals[.energyKcal] ?? 0, picture: picture))
            }
        }
        return (out, Set(entries.map(\.day)))
    }

    /// Per day, one line each for drinks, food (on days without logged meals) and the journal, so a day of small entries stays one row.
    private static func dayLogs(repo: Repository, now: Date, foodLogDays: Set<String> = []) async -> [ForgeTimeline.DayLog] {
        var logs: [ForgeTimeline.DayLog] = []
        let cal = Calendar.current
        // Logical days (04:00 roll), the days drinks are stored under: at 01:00 the newest is the evening before.
        let keys = (0..<timelineDays).compactMap { cal.date(byAdding: .day, value: -$0, to: Repository.logicalDay(now)) }
            .map(Repository.localDayKey)
        for day in keys {
            let total = await repo.hydrationTotal(day: day)
            guard total > 0 else { continue }
            if let last = repo.hydrationEntries(day: day).map(\.loggedAt).max() {
                logs.append(.init(kind: .drink, date: last, value: total))
            } else if let at = endOfTimelineDay(day) {
                logs.append(.init(kind: .drink, date: at, value: total, timed: false))
            }
        }
        if let from = keys.last, let to = keys.first {
            // A day with logged meals shows the meals instead of one food line.
            for (day, nutrition) in await repo.nutritionByDay(from: from, to: to) where !foodLogDays.contains(day) {
                if let kcal = nutrition.calories, kcal > 0, let at = endOfTimelineDay(day) {
                    logs.append(.init(kind: .food, date: at, value: kcal, timed: false))
                }
            }
        }
        let journal = Dictionary(grouping: await repo.journalEntries(days: timelineDays + 1), by: \.day)
        for (day, entries) in journal where keys.contains(day) {
            if let at = endOfTimelineDay(day) {
                logs.append(.init(kind: .journal, date: at, value: Double(entries.count), timed: false))
            }
        }
        return logs
    }

    private func load() async {
        // The rings and the day stand on the store's first refresh: before it lands `repo.days` is empty, and a read
        // then drew three "no data" rings over a full history until the refresh caught up (W2-7). `reloadKey` moves
        // when it lands, which reads again; until then the rings keep their loading look or the cached ones.
        guard repo.loaded else { return }
        let now = Date()
        // The rings come from the one block the widget and the watch read too (`TodaySnapshot`), over the same
        // Rest series the nights below are labelled from, and the same days every later step reads.
        let restSeries = await repo.exploreSeries(key: "sleep_performance", source: Repository.whoopSource,
                                                  days: TodaySnapshot.restSeriesDays)
        let rings = TodaySnapshot.make(repo: repo, now: now, restSeries: restSeries)
        let allDays = repo.days
        let todayKey = rings.logicalKey
        let displayDay = rings.todayRow
        var next = Snapshot()
        next.charge = rings.chargeDisplay
        let firstWeek = FirstWeekLine.line(days: allDays, todayKey: todayKey)
        next.firstWeek = firstWeek?.text
        next.firstWeekDismissible = firstWeek?.dismissible ?? false
        let restByDay = Dictionary(restSeries.map { ($0.day, $0.value) }, uniquingKeysWith: { _, last in last })
        next.rest = rings.rest
        next.effortDay = todayKey
        // Keeps today's ring while the live figure is worked out below: a reload never blanks it to a dash. On the
        // first read the stored row stands in, so the Effort ring does not wait on the slowest read (item 5).
        next.effortStored = snapshot.effortDay == todayKey ? snapshot.effortStored : rings.effort(live: nil)
        next.ringsReady = true
        if case .scored(let pct) = rings.charge { next.ownCharge = pct }
        // Rest's night through the snapshot's one resolver (`restCarriedDay`), stamped like a carried Charge.
        next.restCaption = rings.restCarriedDay.map { CarriedRecovery.caption(priorDayKey: $0, todayKey: rings.anchorDay) }
        next.basisLine = TrainingGuidanceText.basisLine(nights: rings.basisNights, lastNight: rings.adviceLastNight)
        // The rings at once, before the timeline's reads: the page never shows empty rings while it reads (item 5).
        if !snapshot.ringsReady || snapshot.charge != next.charge || snapshot.rest != next.rest
            || snapshot.restCaption != next.restCaption {
            var early = snapshot
            early.charge = next.charge
            early.rest = next.rest
            early.ownCharge = next.ownCharge
            early.restCaption = next.restCaption
            early.basisLine = next.basisLine
            early.effortStored = next.effortStored
            early.effortDay = todayKey
            early.ringsReady = true
            snapshot = early
        }
        // The night the ring shows: the carried one when the snapshot carried, else today's own row.
        let chargeRow = rings.carriedRow(in: allDays) ?? displayDay
        next.drivers = ChargeBreakdownFormat.compute(row: chargeRow, baselines: repo.chargeBaselines(forDay: chargeRow?.day),
                                                     restScore: next.rest)?.drivers ?? []
        // Each driver's night on the usual range, through the Charge page's own function.
        if let chargeRow {
            for label in Set(next.drivers.map(\.label)) {
                if let r = ForgeChargeDetailView.usualRange(label, row: chargeRow, days: allDays) {
                    next.driverRanges[label] = DriverRange(text: r.text, position: r.position, band: r.band)
                }
            }
        }

        next.restByDay = restByDay
        // One read per kind, the timeline's days cut from it (`ForgeTodayReads`): four months of workouts for each
        // sport's usual Effort, two months of weigh-ins for the last weigh-in day.
        let longer = await repo.workoutRows(days: ForgeTodayReads.workoutDays, reconcileHrCap: 0)
        let workouts = ForgeTodayReads.workouts(longer, lastDays: Self.timelineDays + 1, now: now)
        let weighIns = await repo.weightEntries(days: ForgeTodayReads.weightDays)
        next.lastWeighDay = ForgeTodayReads.lastWeighDay(weighIns)
        var input = ForgeTimeline.Input()
        // Weigh-ins that carry their own time (NOOP's own entries; Apple's daily cells have none).
        for w in ForgeTodayReads.weights(weighIns, lastDays: Self.timelineDays + 1, now: now) {
            if let at = w.takenAt {
                input.weights.append(.init(date: at, kg: w.value))
            } else if let at = Self.endOfTimelineDay(w.day) {
                input.weights.append(.init(date: at, kg: w.value, timed: false))
            }
        }
        next.weightChange30d = await repo.weightTrendSummary(days: 91)?.change30dKg
        // Each sport's usual Effort: the median of its sessions over four months, from three sessions on.
        next.usualEffort = ForgeTodayReads.usualEffort(longer)
        for w in workouts {
            let id = "\(w.startTs)|\(w.sport)"
            next.workouts[id] = w
            input.workouts.append(.init(id: id, start: Date(timeIntervalSince1970: TimeInterval(w.startTs)),
                                        end: Date(timeIntervalSince1970: TimeInterval(w.endTs)), sport: w.sport,
                                        effort: w.strain, distanceM: w.distanceM, energyKcal: w.energyKcal,
                                        bundles: Self.bundlesAsWalk(w)))
        }
        // The same nights the Sleep tab shows, a short one included: a bad night is the one that matters.
        let recent = await ForgeRecentSleep.load(repo: repo, days: Self.timelineDays + 1)
        for night in recent.nights {
            next.nights[Int(night.end.timeIntervalSince1970)] = night
            input.sleeps.append(.init(start: night.start, end: night.end, minutesAsleep: night.asleepMinutes, rest: nil))
        }
        input.naps = recent.naps
        // What a note written now stands over, and what earlier notes of today are compared against.
        let lastNight = recent.nights.filter { Repository.logicalDayKey($0.end.addingTimeInterval(4 * 3600)) == todayKey }
            .max { $0.end < $1.end }
        next.basis = ForgeNoteBasis.make(day: todayKey, charge: next.charge.pct, asleepMinutes: lastNight?.asleepMinutes)
        ForgeNoteBasis.current = next.basis
        let meals = await Self.meals(repo: repo, now: now)
        input.meals = meals.meals
        input.dayLogs = await Self.dayLogs(repo: repo, now: now, foodLogDays: meals.days)
        // Only the readings of the timeline's days, bounded in the query rather than filtered after reading all.
        let ecgFrom = ForgeTodayReads.ecgEndLowerBound(lastDays: Self.timelineDays + 1, now: now)
        if let store = await repo.storeHandle(), let readings = try? await store.ecgReadings(endingFrom: ecgFrom) {
            input.ecgs = readings.map { .init(id: $0.id, date: Date(timeIntervalSince1970: TimeInterval($0.endTs)), averageHr: $0.averageHr) }
        }
        // Ended fasts of the timeline's days, worded by the core as the Nutrition card words them. Reading the shared
        // model here too keeps a running fast's Live Activity in step after a launch.
        await fasting.load(repo: repo)
        if let store = await repo.storeHandle() {
            let fasts = await FastingTimer.ended(store: store, now: Int(now.timeIntervalSince1970), days: Self.timelineDays + 1)
            input.fasts = fasts.compactMap(FastingTimer.line).map {
                .init(id: $0.id, start: Date(timeIntervalSince1970: TimeInterval($0.startTs)),
                      end: Date(timeIntervalSince1970: TimeInterval($0.endTs)), durationText: $0.durationText)
            }
        }
        // Answers to "explain this" written today, by entry key; they are not follow-ups of a note.
        let explainPrefix = ForgeCoachNotes.explanationKey("", day: todayKey)
        var explanationIds = Set<String>()
        for (key, value) in UserDefaults.standard.dictionaryRepresentation() where key.hasPrefix(explainPrefix) {
            if let id = value as? String { explanationIds.insert(id); next.explanations[String(key.dropFirst(explainPrefix.count))] = id }
        }
        if coachFeatureEnabled {
            let cutoff = now.addingTimeInterval(-Double(Self.timelineDays + 1) * 86_400)
            for conversation in coach.conversations {
                for m in conversation.messages where explanationIds.contains(m.id.uuidString) {
                    if let key = next.explanations.first(where: { $0.value == m.id.uuidString })?.key {
                        next.explanations[key] = m.text
                    }
                }
                for (index, m) in conversation.messages.enumerated() where m.role == .assistant && m.date >= cutoff {
                    let origin: ForgeTimeline.CoachNote.Origin
                    switch m.origin {
                    case .brief: origin = .brief
                    case .checkIn: origin = .checkIn
                    case .nudge: origin = ForgeTimeline.CoachNote.Origin.legacy(nudgeText: m.text)
                    case .afterWorkout: origin = .afterWorkout
                    case .evening: origin = .evening
                    case .weeklyReview: origin = .weeklyReview
                    case .reply: continue
                    }
                    // What the reader asked after this note and what the coach answered, until the coach
                    // speaks up on its own again.
                    var followUps: [ForgeTimeline.FollowUp] = []
                    var j = index + 1
                    let thread = conversation.messages
                    while j < thread.count, !(thread[j].role == .assistant && thread[j].origin.isCoachInitiated) {
                        if thread[j].role == .user, j + 1 < thread.count, thread[j + 1].role == .assistant,
                           !explanationIds.contains(thread[j + 1].id.uuidString) {
                            followUps.append(.init(question: thread[j].text, answer: thread[j + 1].text))
                            j += 2
                        } else {
                            j += 1
                        }
                    }
                    // Today's morning note stands in the Today card under the advice it explains; the timeline
                    // does not repeat it while it does.
                    if m.id.uuidString == adviceWords?.messageId { continue }
                    input.coach.append(.init(id: m.id.uuidString, date: m.date, text: m.text, origin: origin,
                                             workoutId: m.workoutId, replies: m.replies, basis: m.basis,
                                             followUps: followUps))
                    next.notes[m.id.uuidString] = m
                }
            }
        }
        #if DEBUG
        // `--demo-coach`: canned notes so screenshots show coach cards without a provider key. Shown only,
        // never written to the transcript.
        if CommandLine.arguments.contains("--demo-coach") {
            input.coach += Self.demoCoachNotes(now: now)
        }
        #endif
        next.explanations = next.explanations.filter { !explanationIds.contains($0.value) }
        // The data's own notices: the Momentum signals worth an entry and a night still on the strap, each
        // through the week-long cooldown of its topic.
        var momentumContext = DashboardMomentum.context(
            displayDay: displayDay, allDays: allDays, hrvBaseline: repo.chargeBaselines?.hrv, restTraits: repo.restTraits,
            dayKey: todayKey, isToday: true,
            steps: DailyStepsReading.resolve(strapSteps: displayDay?.steps, appleSteps: nil, estimatedSteps: nil),
            stepGoal: momentumStepGoal, live: DashboardMomentum.LiveInput(model: model),
            trainingGuidance: repo.trainingGuidance)
        // The morning talk and an honoured workout (memory coach plan, package 7), the same rows Android's feed builds.
        momentumContext.moments = await repo.livelyMoments(now: now)
        let momentum = MomentumResolver.feed(context: momentumContext, snoozedRaw: momentumSnoozedRaw,
                                             lastKind: momentumLastKind, lastAt: momentumLastAt, retrospective: false)
        // The wake of a night that is still being scored, if there is one, with whether an offload is
        // running right now: that decides which reason the card gives, and it is the one thing the
        // headline cannot carry (`UnsettledNightReadout`).
        let nightPending = await coach.unconfirmedWakeNeedingReview(now: now).map {
            UnsettledNightReadout.reading(wakeTs: $0, fetching: model?.live.backfilling ?? false)
        }
        // The line under the rings over the same night reading the timeline notice carries and the ring's own carried
        // night, on the strap clock the warning card reads (`TodayStateLineText`).
        let stateInputs = StateLineInputs(rings: rings, nightPending: nightPending,
                                          firstWeekShown: firstWeek != nil)
        lastStateInputs.value = stateInputs
        next.stateLine = await stateLine(stateInputs)
        input.notices = ForgeNotices.notices(momentum: momentum, nightPending: nightPending,
                                             coachNoteWaits: coachFeatureEnabled && CoachBriefStamp.lastBriefDay() != todayKey,
                                             day: todayKey, now: now)
        // The evening report, once the evening has begun: two hours before the planned bedtime, from 19:00.
        let bedtime = ForgeToday.plannedBedtime(now: now)
        let eveningStart = ForgeToday.eveningStart(now: now, bedtime: bedtime)
        if now >= eveningStart, !ForgeCoachNotes.isQuiet(eveningStart) {
            let tomorrowKey = Calendar.current.date(byAdding: .day, value: 1, to: now).map(Repository.localDayKey)
            let planned = planStore.proposals.first { $0.day == tomorrowKey && $0.status.isCommitment }
            let tomorrow = planned.map { p in
                p.durationMin.map { String(localized: "Tomorrow: \(WorkoutSource.localizedDisplaySport(p.sport)), \($0) min.") }
                    ?? String(localized: "Tomorrow: \(WorkoutSource.localizedDisplaySport(p.sport)).")
            }
            let sessions = workouts.filter { Repository.logicalDayKey(Date(timeIntervalSince1970: TimeInterval($0.endTs))) == todayKey }.count
            input.dayEnd = .init(date: eveningStart, sessions: sessions, tomorrow: tomorrow,
                                 bedtime: momentum.contains { $0.kind == .sleepCatchUp } ? bedtime : nil)
        }
        next.timeline = ForgeTimeline.build(input, now: now, days: Self.timelineDays, dayKey: { Repository.logicalDayKey($0) })
        // Today's empty line says whether the strap has sent anything yet. Hourly buckets of today only, and only
        // asked while today has nothing to show.
        let hiddenIds = Set(hiddenRaw.split(separator: "\n").map(String.init))
        let todayShows = next.timeline.first(where: { $0.id == todayKey })?.entries.contains(where: { !hiddenIds.contains($0.id) }) ?? false
        if !todayShows {
            let start = Calendar.current.startOfDay(for: now)
            next.todayHasHeartRate = !(await repo.hrBuckets(from: Int(start.timeIntervalSince1970),
                                                             to: Int(now.timeIntervalSince1970),
                                                             bucketSeconds: 3_600)).isEmpty
        }
        // The vitals snapshot every Forge screen shares, for the calm-day line; already resolved when a vital tile
        // or the Health tab asked first.
        await vitals.resolve(repo: repo, now: now)
        next.loaded = true

        // The heaviest read last, as on the shipped Today: Effort floors at the stored row, so the live
        // refinement can only raise the ring, never pull it back. A read that changed nothing redraws nothing.
        guard !Task.isCancelled else { return }
        if next != snapshot { snapshot = next }
        // Cold start to the first full Today, for Instruments (`NoopSignposts`); a no-op after the first time.
        NoopSignposts.todayValuesShown()
        ForgeTodayRingsCache.save(next, day: todayKey)
        ForgeTodayMemory.keep(next, day: todayKey, deviceId: repo.deviceId)
        lastRead.read = .init(input: input, context: momentumContext, nightPending: nightPending, allDays: allDays,
                              todayKey: todayKey, now: now)
        let live = await LiveEffort.today(repo: repo, profile: profile)
        let effort = rings.effort(live: live)
        guard !Task.isCancelled else { return }
        if effort != snapshot.effortStored {
            snapshot.effortStored = effort
            ForgeTodayRingsCache.save(snapshot, day: todayKey)
            ForgeTodayMemory.keep(snapshot, day: todayKey, deviceId: repo.deviceId)
        }
        // This Today feeds the Momentum page and widget, as the shipped ones do.
        DashboardMomentum.publish(
            context: momentumContext,
            allDays: allDays,
            snoozedRaw: momentumSnoozedRaw, lastKind: momentumLastKind, lastAt: momentumLastAt,
            retrospective: false)
        // A due note (after a workout, in the evening) is written now, the same moment the brief uses.
        // When it lands, the transcript changes and `reloadKey` brings it into the timeline.
        if coachFeatureEnabled {
            Task {
                await coach.runForgeNotesIfDue(workouts: workouts, now: Self.notesClock(now))
                // Then the day's Momentum rows in the coach's words, after the morning note so they agree with
                // it (`MomentumWords`); once they are stored, only the feed is laid over the rows already read.
                if await coach.wordMomentumIfNeeded(now: Self.notesClock(now)) {
                    switch ForgeTodayReload.scope(for: .momentumWordsStored) {
                    case .momentumFeed: refreshMomentumFeed()
                    case .everything: await load()
                    }
                }
            }
        }
    }

    /// What the line under the rings is read from, kept from the last full read so a strap tick can read it again
    /// without reading the page.
    struct StateLineInputs {
        let rings: TodaySnapshot
        let nightPending: UnsettledNightReadout.Reading?
        let firstWeekShown: Bool
    }

    /// A reference, so keeping the last inputs redraws nothing.
    final class StateLineBox { var value: StateLineInputs? }

    /// The line under the rings (`TodayStateLineText`): the carried Charge and Rest with their nights, an empty
    /// ring's reason, a pause of Forge's voice and the strap's silence on the warning card's reading.
    private func stateLine(_ i: StateLineInputs) async -> String? {
        guard let store = await repo.storeHandle() else { return nil }
        var carried: (day: String, anchorDay: String)?
        if case .carried(_, let day, let anchor) = i.rings.charge { carried = (day, anchor) }
        let facts = model?.ble.strapLinkFacts
            ?? StrapLinkFacts(hasStrap: false, connected: false, connectedSince: nil, handshakeOff: false,
                              pairingRefused: false)
        return await TodayStateLineText.line(reader: repo.storeReader(store), deviceId: repo.deviceId, facts: facts,
                                             nightPending: i.nightPending, carried: carried,
                                             restCarried: i.rings.restCarriedDay,
                                             ringsEmpty: i.rings.emptyRings(firstWeekShown: i.firstWeekShown),
                                             strap: strapClock.reading,
                                             chargeName: DomainTheme.charge.productName,
                                             restName: DomainTheme.rest.productName)
    }

    /// Reads the line again on the strap clock's tick, over the last full read's rings.
    private func refreshStateLine() async {
        guard snapshot.loaded, let inputs = lastStateInputs.value else { return }
        let line = await stateLine(inputs)
        if line != snapshot.stateLine {
            snapshot.stateLine = line
            ForgeTodayMemory.keep(snapshot, day: snapshot.effortDay, deviceId: repo.deviceId)
        }
    }

    /// Today's one quiet goals line (decision 2 of 2026-12-17): the goal that needs a look first and how far it got,
    /// or today's daily goals; a tap opens Goals. Android shows the same words (`CoreGoals.Output.todayLine`).
    @ViewBuilder private var goalsLine: some View {
        let spotlight = GoalSpotlight.make(todayActions: goalTracking.todayActions,
                                           periodSnapshots: goalTracking.periodSnapshots,
                                           longTerm: goalTracking.snapshots, pinnedLongTerm: GoalPrefs.pinnedLongTermIds,
                                           maxRows: 3, fillsWithLongTerm: true)
        if let line = GoalTodayLine.text(spotlight) {
            Button { router.openGoals() } label: {
                HStack(spacing: 8) {
                    Image(systemName: "flag.checkered").font(.system(.footnote, weight: .semibold))
                        .foregroundStyle(ForgeColor.secondary)
                        .accessibilityHidden(true)
                    Text(verbatim: line).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondaryOnPicture)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.vertical, NoopMetrics.space2)
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(ForgeColor.tertiary)
                        .accessibilityHidden(true)
                }
                .padding(.horizontal, 4)
                .frame(minHeight: NoopButtonMetrics.minHitTarget)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(verbatim: line))
            .accessibilityHint(Text("Opens Goals"))
        }
    }

    /// The rows of the last full read that the Momentum feed is laid over. A reference, so keeping it redraws nothing.
    final class LastRead {
        struct Read {
            var input: ForgeTimeline.Input
            let context: MomentumBuilder.Context
            let nightPending: UnsettledNightReadout.Reading?
            let allDays: [DailyMetric]
            let todayKey: String
            let now: Date
        }
        var read: Read?
    }

    /// The Momentum feed again, now in the coach's words, over the last full read: the timeline's notices and the
    /// published feed the Today card, the Momentum page and the widget read. The words change a row's text, never
    /// which rows there are, so the evening close and the rest of the timeline stay as read.
    private func refreshMomentumFeed() {
        guard var read = lastRead.read else { return }
        let momentum = MomentumResolver.feed(context: read.context, snoozedRaw: momentumSnoozedRaw,
                                             lastKind: momentumLastKind, lastAt: momentumLastAt, retrospective: false)
        read.input.notices = ForgeNotices.notices(momentum: momentum, nightPending: read.nightPending,
                                                  coachNoteWaits: coachFeatureEnabled && CoachBriefStamp.lastBriefDay() != read.todayKey,
                                                  day: read.todayKey, now: read.now)
        lastRead.read = read
        let timeline = ForgeTimeline.build(read.input, now: read.now, days: Self.timelineDays,
                                           dayKey: { Repository.logicalDayKey($0) })
        if timeline != snapshot.timeline {
            snapshot.timeline = timeline
            ForgeTodayMemory.keep(snapshot, day: read.todayKey, deviceId: repo.deviceId)
        }
        DashboardMomentum.publish(context: read.context, allDays: read.allDays,
                                  snoozedRaw: momentumSnoozedRaw, lastKind: momentumLastKind, lastAt: momentumLastAt,
                                  retrospective: false)
    }
}


private extension View {
    /// An event in its entry, which carries the surface.
    func forgeEventTile() -> some View {
        frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// The recent nights and naps as the Sleep tab resolves them: every source, one night per wake day. The
/// on-device nights a strap produces live under the computed source, which the imported-only read misses.
enum ForgeRecentSleep {
    /// Time asleep with its latest night taken from this resolver, the one the Sleep tab, the timeline and the
    /// Last night card read, so neither the time-asleep tile nor the page it opens can print another figure for
    /// that night. The daily row can hold a different total (another source, a nap folded in); older days keep
    /// the series.
    static func withLatestNight(_ series: [(day: String, value: Double)],
                                repo: Repository) async -> [(day: String, value: Double)] {
        guard let night = await load(repo: repo, days: 3).nights.max(by: { $0.end < $1.end })
        else { return series }
        let wakeDay = Repository.localDayKey(night.end)
        var out = series.filter { $0.day != wakeDay && $0.day < wakeDay }
        out.append((day: wakeDay, value: night.asleepMinutes))
        return out + series.filter { $0.day > wakeDay }
    }

    struct Night: Equatable {
        let start: Date
        let end: Date
        let asleepMinutes: Double
        let deep: Double
        let rem: Double
        let light: Double
        let awake: Double
        /// The night's stretches in epoch seconds, oldest first; empty for a night that stores totals only.
        var runs: [StageRunSmoothing.Run] = []
    }

    static func load(repo: Repository, days: Int) async -> (nights: [Night], naps: [ForgeTimeline.Nap]) {
        let sessions = await repo.allSleepSessions(days: days)
        let habitual = await repo.habitualMidsleepSec()
        var nights: [Night] = []
        var naps: [ForgeTimeline.Nap] = []
        for group in SleepModel.navDays(navSessions: sessions) {
            let main = SleepView.mainNightGroup(group, habitualMidsleepSec: habitual)
            let asleep = main.reduce(0) { $0 + SleepNight.asleepMinutes($1.stagesJSON, effectiveStartTs: $1.effectiveStartTs) }
            guard let end = main.map(\.endTs).max(), asleep > 0 else { continue }
            // A computed night stores timed segments, an imported one totals; both reach the strip.
            let stages = main.compactMap {
                SleepNight.segments($0.stagesJSON, sessionStart: $0.effectiveStartTs)?.minutes ?? SleepNight.minutes($0.stagesJSON)
            }
            nights.append(Night(start: Date(timeIntervalSince1970: TimeInterval(SleepNight.onsetTs(main))),
                                end: Date(timeIntervalSince1970: TimeInterval(end)),
                                asleepMinutes: asleep,
                                deep: stages.reduce(0) { $0 + $1.deep }, rem: stages.reduce(0) { $0 + $1.rem },
                                light: stages.reduce(0) { $0 + $1.light }, awake: stages.reduce(0) { $0 + $1.awake },
                                runs: main.flatMap { block -> [StageRunSmoothing.Run] in
                                    let onset = Double(block.effectiveStartTs)
                                    return (SleepNight.segments(block.stagesJSON, sessionStart: block.effectiveStartTs)?.intervals ?? [])
                                        .map { .init(stage: $0.stage, start: onset + $0.start, end: onset + $0.end) }
                                }.sorted { $0.start < $1.start }))
            for block in SleepNight.naps(group, mainGroup: main) {
                naps.append(.init(start: Date(timeIntervalSince1970: TimeInterval(block.effectiveStartTs)),
                                  end: Date(timeIntervalSince1970: TimeInterval(block.endTs)),
                                  minutesAsleep: SleepNight.asleepMinutes(block.stagesJSON, effectiveStartTs: block.effectiveStartTs)))
            }
        }
        return (nights, naps)
    }
}

/// Today's picture again, over the top and bottom edges of the page, opaque where cards are gone and clear where
/// they show fully. The top edge joins in once the rings have scrolled away.
private struct ForgeTodayEdges: View {
    let heroHidden: Bool
    /// The pinned score bar's foot under the safe area: its 4 pt gap and 44 pt height (`pinnedBar`), and 4 pt of air.
    static let pinnedBarFoot: CGFloat = 52
    /// How far under the bar the cards fade back in.
    static let topFade: CGFloat = 44

    var body: some View {
        GeometryReader { proxy in
            // Opaque down to the bar's foot, measured from the top of the screen, so the bar sits on the page's own
            // picture and never over the top edge of a tile row (unslop round 2026-12-18). A fixed 90 pt stopped
            // above the bar's foot on a phone with a Dynamic Island.
            let solid = proxy.safeAreaInsets.top + Self.pinnedBarFoot
            let depth = solid + Self.topFade
            Color.clear
                .overlay { ForgeBackground(tab: .today, showsMotif: true) }
                .mask {
                    VStack(spacing: 0) {
                        LinearGradient(stops: heroHidden
                                       ? [.init(color: .black, location: 0), .init(color: .black, location: solid / depth),
                                          .init(color: .clear, location: 1)]
                                       : [.init(color: .clear, location: 0), .init(color: .clear, location: 1)],
                                       startPoint: .top, endPoint: .bottom)
                            .frame(height: depth)
                        Color.clear
                        LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.6)],
                                       startPoint: .top, endPoint: .bottom)
                            .frame(height: 120)
                    }
                }
                // One flat image, so scrolling under it only blends it instead of masking it again on each frame.
                .drawingGroup()
                .ignoresSafeArea()
        }
        // The reader itself stays inside the safe area, so `proxy.safeAreaInsets.top` is the clock's real height; a
        // reader that ignored the safe area reported 0 there and the bar's foot fell 60 pt short. Only the picture
        // above extends to the screen's edges.
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The rings' own card, as Liquid Today draws it: a light raised card in light appearance (never thinner than
/// a readable floor over a photo), a dark chamber in dark appearance so the glowing rings have darkness
/// behind them, with large rounded corners and a soft shadow that set it apart from the tiles under it.
private struct ForgeHeroChamber: ViewModifier {
    @AppStorage(CardAppearancePrefs.opacityKey) private var opacityPercent = ForgeCardModifier.defaultGlassPercent
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.forgeSurfaceOpacity) private var surfaceOpacity
    @Environment(\.colorScheme) private var colorScheme

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        let opacity = reduceTransparency ? 1 : surfaceOpacity ?? Double(opacityPercent) / 100
        // Down to a third the chamber keeps its readable floor; below that it fades out with the setting, so a
        // fully clear Today leaves the rings on the page itself.
        let presence = reduceTransparency ? 1 : min(1, max(0, opacity) / 0.35)
        content
            .frame(maxWidth: .infinity)
            .background {
                if colorScheme == .light {
                    shape.fill(StrandPalette.surfaceRaised.opacity(reduceTransparency ? 1 : max(0.72, min(1, opacity))))
                        .overlay {
                            shape.strokeBorder(LinearGradient(colors: [.white.opacity(0.9), .white.opacity(0)],
                                                              startPoint: .top, endPoint: UnitPoint(x: 0.5, y: 0.35)),
                                               lineWidth: 1)
                        }
                        .shadow(color: ForgeColor.shadowTint.opacity(0.10), radius: 3, y: 1)
                        .shadow(color: ForgeColor.shadowTint.opacity(0.12), radius: 18, y: 8)
                        .opacity(presence)
                } else {
                    ZStack {
                        shape.fill(StrandPalette.organicHeroChamber.opacity(0.78 + opacity * 0.22))
                        if opacity < 0.99 && !reduceTransparency {
                            shape.fill(StrandPalette.organicHeroChamberLift.opacity(0.16 + opacity * 0.12))
                                .liquidGlass(in: shape)
                                .opacity(opacity)
                        }
                    }
                    .shadow(color: .black.opacity(0.34), radius: 18, y: 8)
                    .opacity(presence)
                }
            }
    }
}

/// The first-week line under Today's header: a quiet row with a calendar symbol, no card of its own.
struct ForgeFirstWeekLine: View {
    let text: String
    var onClose: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: "calendar.badge.clock")
                .font(.system(.footnote, weight: .semibold))
                .foregroundStyle(ForgeColor.accent)
                .accessibilityHidden(true)
            Text(text)
                .font(ForgeFont.caption)
                .foregroundStyle(ForgeColor.secondaryOnPicture)
                .fixedSize(horizontal: false, vertical: true)
            if let onClose {
                Spacer(minLength: 0)
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .frame(minWidth: NoopButtonMetrics.minHitTarget, minHeight: NoopButtonMetrics.minHitTarget)
                        .contentShape(Rectangle())
                }
                    .font(.system(.caption, weight: .semibold))
                    .foregroundStyle(ForgeColor.tertiary)
                    .buttonStyle(.plain)
                    .padding(.vertical, -14)
                    .accessibilityLabel(Text("Hide tip"))
            }
        }
        .padding(.horizontal, 4)
        .accessibilityElement(children: .combine)
    }
}
/// One step of the tour (`HelpTour`): what to do, in the guide's words, and a way out. It moves on by itself once the
/// wearer has done the step.
private struct ForgeTourCard: View {
    let topic: HelpTopic
    let progress: String
    let onSkip: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(progress)
                    .font(.system(.caption, weight: .semibold))
                    .foregroundStyle(ForgeColor.accent)
                Spacer()
                Button(action: onSkip) {
                    Text("Skip the tour")
                        .frame(minHeight: NoopButtonMetrics.minHitTarget)
                        .contentShape(Rectangle())
                }
                    .font(.system(.caption, weight: .semibold))
                    .foregroundStyle(ForgeColor.secondary)
                    .padding(.vertical, -12)
            }
            Text(topic.title)
                .font(.system(.headline))
                .foregroundStyle(ForgeColor.text)
            Text(topic.body)
                .font(ForgeFont.caption)
                .foregroundStyle(ForgeColor.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(16)
        .forgeCard(radius: ForgeRadius.card, padding: 0)
        .accessibilityElement(children: .contain)
    }
}

/// The colour of today's advice, for the parts of the card drawn inside it.
private struct ForgeAdviceTintKey: EnvironmentKey { static let defaultValue: Color = .gray }
extension EnvironmentValues {
    var forgeAdviceTint: Color {
        get { self[ForgeAdviceTintKey.self] }
        set { self[ForgeAdviceTintKey.self] = newValue }
    }
}

private extension String {
    /// "2" as "+2", for a count that waits.
    var prependingPlus: String { "+" + self }
}

/// Momentum messages ticked off today with the check mark: the next one in the feed takes the card. Kept with
/// the day, so tomorrow starts with the whole feed again; the Momentum page always lists every message.
enum MomentumDoneToday {
    static let key = "forge.today.momentumDone"

    private static func kinds(_ raw: String, day: String) -> [String] {
        let parts = raw.split(separator: "\n", maxSplits: 1, omittingEmptySubsequences: false)
        guard parts.count == 2, parts[0] == day else { return [] }
        return parts[1].split(separator: ",").map(String.init)
    }

    static func isDone(_ kind: MomentumKind, raw: String, day: String) -> Bool { kinds(raw, day: day).contains(kind.rawValue) }

    /// The feed without what was ticked off today, in rank order. Today's card shows its first message when the
    /// Momentum tile is not on the board; with the tile there, the tile holds them all. Both read this one list.
    static func open(_ messages: [MomentumMessage], raw: String, day: String) -> [MomentumMessage] {
        messages.filter { !isDone($0.kind, raw: raw, day: day) }
    }

    static func raw(adding kind: MomentumKind, to raw: String, day: String) -> String {
        day + "\n" + (kinds(raw, day: day) + [kind.rawValue]).joined(separator: ",")
    }
}

/// Today's card swiped away for the day (owner 2026-11-28), kept with what it said: it comes back the moment the
/// advice, the suggestion or a hint is new.
enum TodayCardHidden {
    static let key = "forge.today.cardHidden"

    static func fingerprint(advice: String?, proposal: String?, hints: [String]) -> String {
        ([advice ?? "-", proposal ?? "-"] + hints).joined(separator: "|")
    }

    static func raw(day: String, fingerprint: String) -> String { day + "\n" + fingerprint }

    static func isHidden(raw: String, day: String, fingerprint: String) -> Bool { raw == Self.raw(day: day, fingerprint: fingerprint) }
}
/// Today's last full read, held in memory for the app's life so a page built again (a tab switch, the shell rebuilt)
/// draws the rings, the tiles' day, the timeline and the notes on its first frame and reads again behind them. Only
/// today's, and only the strap it was read for; a cold start has none and keeps `ForgeTodayRingsCache`'s rings.
@MainActor enum ForgeTodayMemory {
    private static var kept: (day: String, deviceId: String, snapshot: ForgeTodayView.Snapshot)?
    /// The rows the Momentum feed is laid over, shared by every build of the page.
    static let lastRead = ForgeTodayView.LastRead()

    static func keep(_ snapshot: ForgeTodayView.Snapshot, day: String, deviceId: String) {
        kept = (day, deviceId, snapshot)
    }

    /// The kept read of `day`, nil when none or when it belongs to another day.
    static func snapshot(day: String) -> ForgeTodayView.Snapshot? {
        guard let kept, kept.day == day else { return nil }
        return kept.snapshot
    }

    /// Whether what is kept (if anything) was read for this strap.
    static func matches(deviceId: String) -> Bool { kept.map { $0.deviceId == deviceId } ?? true }

    static func forget() {
        kept = nil
        lastRead.read = nil
    }
}

/// The last rings Today drew, kept so a cold start shows them at once while the first read runs (Forge round
/// 2026-12-17, item 5). Only today's: a cache from another day is never shown, so a new morning starts empty
/// rather than with yesterday's figures. The next read replaces every field.
enum ForgeTodayRingsCache {
    static let key = "forge.today.ringsCache"

    private struct Stored: Codable {
        var day: String
        var chargeKind: String
        var chargePct: Double?
        var chargeCaption: String?
        var calibratingNights: Int?
        var ownCharge: Double?
        var rest: Double?
        var restCaption: String?
        var effortStored: Double?
        var stateLine: String?
        var basisLine: String?
    }

    static func save(_ s: ForgeTodayView.Snapshot, day: String, defaults: UserDefaults = .standard) {
        var stored = Stored(day: day, chargeKind: "noData", chargePct: s.charge.pct, ownCharge: s.ownCharge, rest: s.rest,
                            restCaption: s.restCaption, effortStored: s.effortStored, stateLine: s.stateLine,
                            basisLine: s.basisLine)
        switch s.charge {
        case .scored: stored.chargeKind = "scored"
        case .carried(_, let caption): stored.chargeKind = "carried"; stored.chargeCaption = caption
        case .calibrating(let nights): stored.chargeKind = "calibrating"; stored.calibratingNights = nights
        case .noData: stored.chargeKind = "noData"
        }
        if let data = try? JSONEncoder().encode(stored) { defaults.set(data, forKey: key) }
    }

    /// The cached rings for `day`, nil when none were kept for it.
    static func load(day: String, defaults: UserDefaults = .standard) -> ForgeTodayView.Snapshot? {
        guard let data = defaults.data(forKey: key), let c = try? JSONDecoder().decode(Stored.self, from: data),
              c.day == day else { return nil }
        var s = ForgeTodayView.Snapshot()
        switch c.chargeKind {
        case "scored": s.charge = c.chargePct.map { .scored(pct: $0) } ?? .noData
        case "carried": s.charge = c.chargePct.map { .carried(pct: $0, caption: c.chargeCaption ?? "") } ?? .noData
        case "calibrating": s.charge = .calibrating(nights: c.calibratingNights ?? 0)
        default: s.charge = .noData
        }
        s.ownCharge = c.ownCharge
        s.rest = c.rest
        s.restCaption = c.restCaption
        s.effortStored = c.effortStored
        s.effortDay = day
        s.stateLine = c.stateLine
        s.basisLine = c.basisLine
        s.ringsReady = true
        return s
    }
}

/// Today's illness hint (Forge round 2026-12-17, item 10): what moved in the night, worded as an observation, with
/// "Doesn't fit". Its own leaf observing the app model, so the live stream does not re-render Today. The words and
/// the signals are shared with Android (`IllnessHintText`, `TodayIllnessHint`); the old banner's look is not kept.
private struct ForgeIllnessHintCard: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var repo: Repository
    @AppStorage(TodayIllnessHint.dismissedDayKey) private var dismissedDay = ""

    var body: some View {
        let today = Repository.logicalDayKey(Date())
        if let alert = model.healthAlert, !TodayIllnessHint.isDismissed(storedDay: dismissedDay, today: today) {
            let hint = IllnessHintText.hint(days: repo.days, message: alert.message.rawValue)
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Image(systemName: "waveform.path.ecg").font(.system(.footnote, weight: .semibold))
                        .foregroundStyle(StrandPalette.statusWarningForeground)
                        .accessibilityHidden(true)
                    Text(hint.title).font(.system(.headline, design: .rounded, weight: .medium))
                        .foregroundStyle(ForgeColor.text)
                }
                ForEach(hint.signals, id: \.self) { line in
                    Text(verbatim: line).font(.system(.subheadline)).foregroundStyle(ForgeColor.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Text(hint.note).font(.system(.subheadline)).foregroundStyle(ForgeColor.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                HStack {
                    Text(hint.notDiagnosis).font(ForgeFont.caption).foregroundStyle(ForgeColor.tertiary)
                    Spacer(minLength: 8)
                    Button { doesntFit(today) } label: {
                        Text(hint.doesntFit).font(.system(.subheadline, weight: .semibold))
                            .frame(minHeight: NoopButtonMetrics.minHitTarget)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(ForgeColor.accent)
                    .accessibilityHint(Text("Hides this hint for today"))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .forgeCard(radius: ForgeRadius.card, padding: 16)
            .transition(.opacity)
        }
    }

    /// Puts the hint away for the day and keeps the answer in the conversation ledger.
    private func doesntFit(_ today: String) {
        withAnimation(.snappy) { dismissedDay = today }
        Task {
            guard let store = await repo.storeHandle() else { return }
            await TodayIllnessHint.recordDoesntFit(book: ConversationLedger.Book(store: store), day: today)
        }
    }
}
#endif

