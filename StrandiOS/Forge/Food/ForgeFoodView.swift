#if os(iOS)
import SwiftUI
import StrandDesign
import StrandCore
import StrandAnalytics
import WhoopStore

/// The redesign's Food page (decision 2026-11-08) in two views since 2026-12-03 (a tester had to scroll past every
/// reading to enter food). Day answers how the day stands and takes entries: the plate, the note as a line, the
/// favourites and the meals, with the add button always in reach. History holds the readings: the last seven days,
/// the note, the nutrients, the plan and the badges.
struct ForgeFoodView: View {
    var onAsk: (String) -> Void = { _ in }
    /// Opens the add sheet once on arrival: Today's Log sheet and the Health card's button.
    var opensAdd = false
    /// Set when the page is the Nutrition tab's root (owner, 2026-11-21): it then wears the tabs' header with the
    /// coach, search and profile, the shown day beside the title. Pushed from elsewhere it keeps its back bar.
    var onProfile: (() -> Void)? = nil

    @EnvironmentObject private var repo: Repository
    @EnvironmentObject private var profile: ProfileStore
    @EnvironmentObject private var coach: AICoachEngine
    /// The tab's page keeps one model for the app's life (`ForgeFoodModel.tabModel`), so built again it draws the
    /// day it already read at once; a page pushed from elsewhere reads its own.
    @State private var model: ForgeFoodModel
    @ObservedObject private var fasting = ForgeFastingModel.shared
    private struct FastScroll: Equatable {
        let running: Bool
        let offset: CGFloat
    }
    @State private var fastScroll: FastScroll?
    @State private var viewportHeight: CGFloat = 0
    @State private var fastDay = ""
    @State private var fasts: [FastingTimer.Line] = []

    init(onAsk: @escaping (String) -> Void = { _ in }, opensAdd: Bool = false, onProfile: (() -> Void)? = nil) {
        self.onAsk = onAsk
        self.opensAdd = opensAdd
        self.onProfile = onProfile
        _model = State(initialValue: onProfile != nil ? ForgeFoodModel.tabModel : ForgeFoodModel())
    }
    /// Set once the arrival sheet has been shown, so coming back from a subpage does not open it again.
    @State private var openedAdd = false
    @State private var scrolledPast = false
    /// Whether the page has scrolled under the status bar, which then gets the tabs' backdrop.
    @State private var underClock = false
    /// The day the page last knew as today: the logical day (04:00 roll), as Today's. As the Nutrition tab the page
    /// lives as long as the app, so past 04:00 it would still show yesterday; a page left on today moves on with the
    /// day (`followToday`).
    @State private var knownToday = Repository.logicalDayKey(.now)
    @Environment(\.scenePhase) private var scenePhase
    @State private var showAdd = false
    /// Food blocks handed over (`FoodBlockInbox`, a queue), opened in the preview one after another.
    @AppStorage(FoodBlockInbox.revisionKey, store: FoodBlockInbox.defaults) private var inboxRevision = 0
    @State private var inboxBlock: PastedText?
    /// The queued text the open inbox preview shows; it leaves the queue when that preview closes.
    @State private var inboxShown: String?
    /// The meal whose plus was tapped; its add sheet puts everything into that meal.
    @State private var addSlot: FoodAddSlot?
    /// The page always opens on the day; the shown date holds for both views.
    @State private var section = Part.day
    enum Part: Hashable { case day, history }
    @State private var showSettings = false
    /// The first-visit setup (owner, 2026-11-09), shown while `FoodProductDataPrefs.setupNeeded`.
    @State private var showSetup = false
    @State private var setupAfterSettings = false
    /// The one page pushed from Food. A single destination: two `isPresented` destinations on one view let
    /// SwiftUI open the wrong page (a tap on the score opened the nutrients).
    @State private var subpage: Subpage?

    enum Subpage: Hashable { case nutrients, score, plan, badges }
    /// A badge earned since the page last celebrated one.
    @State private var celebrating: FoodBadges.Earned?
    @AppStorage(FoodReminders.invitedKey) private var reminderInvited = false
    @AppStorage(FoodTargets.Keys.mealPictures) private var mealPictures = true
    @State private var planning = false
    @State private var editing: FoodLogEntry?
    @State private var copying: FoodEntryBatch?
    @State private var recipeFrom: FoodEntryBatch?
    /// The meal being kept as a favourite, while its name is asked for.
    @State private var keeping: FoodEntryBatch?
    @State private var askingKeepName = false
    @State private var keepName = ""
    /// A starred food tapped in the favourites bar: its amount sheet, logged straight from there.
    @State private var favouritePick: FoodItem?
    @State private var mealEditor: FoodMealEditor.Target?

    var body: some View {
        ScrollViewReader { proxy in
            nutritionScroll
                .task(id: fastScroll) {
                    guard let request = fastScroll else { return }
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    fastScroll = nil
                    guard model.isToday, section == .day, viewportHeight > 0 else { return }
                    let anchor = UnitPoint(x: 0.5, y: request.offset / viewportHeight)
                    proxy.scrollTo(request.running ? "fast.running" : "fast.idle", anchor: anchor)
                }
        }
    }

    private var nutritionScroll: some View {
        ScrollView {
            // Lazy: the page built every section at once, below the fold included, and its first opening was
            // the longest hang left in the iPhone trace of 2026-12-19 (1.1 s).
            LazyVStack(alignment: .leading, spacing: 16) {
                if let onProfile {
                    // No day beside the title: the day row right below already names it, and two readouts of one
                    // fact must not be able to disagree.
                    // The same header as every tab (decision 11); Food data is listed under "All in Nutrition".
                    ForgeLargeHeader(title: "Nutrition", subtitle: "", onProfile: onProfile) {
                        ForgeTabActions(tab: .nutrition, page: .nutrition, day: model.day)
                    }
                    .padding(.horizontal, -16)
                    // Once the page scrolls, the status bar gets the tabs' backdrop; at rest the picture keeps the
                    // top to itself (design critique 2026-11-28: text ran under the clock here only).
                    .onGeometryChange(for: Bool.self) { $0.frame(in: .scrollView).minY < 0 } action: { underClock = $0 }
                    // A tab hides its bar, so Food data is the row at the end of the Day view. As a second icon row
                    // here it made three header rows before the plate (design critique 2026-11-28).
                } else {
                    ForgeDetailHeader(overline: FoodDayPicker.title(model.day), title: String(localized: "Nutrition"),
                                      scrolledPast: $scrolledPast)
                }
                // The day's own row: arrows, the date with its calendar and a way back to today.
                FoodDayPicker(model: model)
                Picker("View", selection: $section) {
                    Text("Day").tag(Part.day)
                    Text("History").tag(Part.history)
                }
                .pickerStyle(.segmented).labelsHidden()
                switch section {
                case .day: daySection
                case .history: historySection
                }
                // As the tab's root only: pushed from elsewhere the page is one day's food, not the tab.
                if onProfile != nil {
                    ForgeAllInFooter(tab: .nutrition, groups: ForgeAllIn.groups(.nutrition, actions: [.foodData: openSettings]))
                }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 32)
            .animation(.smooth, value: model.summary?.entries.map(\.id))
            .animation(.smooth, value: model.habit)
            // Short enough to fade out before the compact plate, which must stay readable on the light canvas.
            // The picture scrolls with the page and runs up under the bar; as a background it never sets the width.
            .background(alignment: .top) { FoodHeroPicture(height: 320).padding(.top, -120) }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { viewportHeight = $0 }
        .background(ForgeBackground(tab: .nutrition))
        .overlay {
            if onProfile != nil && underClock {
                ForgeStatusBarScrim(tab: .nutrition).transition(.opacity)
            }
        }
        .animation(.easeOut(duration: 0.2), value: underClock)
        // Under the add button's inset, so the bar stands above the button instead of over it.
        .forgeUndoBar(model.undo)
        // The button's height and its gap become the page's bottom inset, so the last rows (the favourites on a short
        // day) scroll clear of it and end a gap above it instead of under it (unslop round 2026-12-18).
        .safeAreaInset(edge: .bottom, spacing: NoopMetrics.space3) { if section == .day { addButton } }
        // Leaving the tab ends on the day again; a pushed subpage comes back to the view it was opened from.
        .onDisappear { if subpage == nil { section = .day } }
        .forgeDetailBar(title: String(localized: "Nutrition"), showsTitle: scrolledPast)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Food data", systemImage: "gearshape", action: openSettings).labelStyle(.iconOnly)
            }
        }
        #if DEBUG
        .onAppear { if CommandLine.arguments.contains("--demo-planner") { planning = true } }
        .onAppear { if CommandLine.arguments.contains("--demo-plan-page") { subpage = .plan } }
        #endif
        .onAppear {
            if FoodProductDataPrefs.setupNeeded, !showSetup {
                showSetup = true
                return
            }
            openAddOnArrival()
        }
        .sensoryFeedback(.success, trigger: model.savedRevision)
        // A meal logged while a fast runs asks once whether it ended the fast; read again after a save or a sheet.
        .forgeFastingQuestion(trigger: "\(model.savedRevision)|\(showAdd)|\(addSlot == nil)|\(favouritePick == nil)|\(inboxBlock == nil)")
        .sensoryFeedback(.selection, trigger: model.day)
        .task(id: "\(model.day)|\(fasting.revision)|\(model.savedRevision)") {
            let day = model.day
            guard let store = await repo.storeHandle() else { return }
            let lines = try? await FastingTimer.history(store: store, day: day)
            guard !Task.isCancelled else { return }
            fastDay = day
            fasts = lines ?? []
        }
        .task {
            followToday()
            await model.load(repo: repo, profile: Repository.analyticsProfile(profile))
            // Foods kept before the coach classified products count once it has (`classifyKeptFoods`).
            await model.classifyKeptFoods(repo: repo, coach: coach)
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active { followToday() } }
        .onChange(of: model.day) { Task { await model.reload(repo: repo) } }
        .sheet(isPresented: $planning) { DietPlannerView(model: model).environmentObject(repo) }
        .sheet(isPresented: $showAdd) { FoodAddSheet(model: model).environmentObject(repo) }
        .sheet(item: $inboxBlock, onDismiss: openNextInboxSoon) {
            FoodBlockPreviewSheet(model: model, text: $0.text).environmentObject(repo)
        }
        .onChange(of: inboxRevision, initial: true) { _, _ in openNextInbox() }
        .sheet(item: $addSlot) { FoodAddSheet(model: model, slot: $0).environmentObject(repo) }
        .sheet(isPresented: $showSettings, onDismiss: settingsClosed) {
            FoodDataSettingsView(openSetup: askSetup).environmentObject(repo)
        }
        .sheet(isPresented: $showSetup, onDismiss: setupClosed) { FoodSetupSheet() }
        .sheet(item: $editing) { FoodEntrySheet(entry: $0, model: model).environmentObject(repo) }
        .sheet(item: $copying) { FoodCopySheet(batch: $0, model: model).environmentObject(repo) }
        .sheet(item: $recipeFrom) { FoodRecipeSheet(batch: $0, model: model).environmentObject(repo) }
        .sheet(item: $mealEditor) { FoodMealEditor(model: model, target: $0).environmentObject(repo) }
        .sheet(item: $celebrating, onDismiss: model.markBadgesSeen) { earned in
            FoodBadgeCelebration(earned: earned) { celebrating = nil }
        }
        .onChange(of: model.badges) { celebrateNewBadge() }
        .sheet(item: $favouritePick) { item in
            FoodPortionSheet(item: item, model: model, lastGrams: model.lastGrams[item.id], add: logFavourite)
        }
        .alert("Keep as favourite", isPresented: $askingKeepName) {
            TextField("Name", text: $keepName)
            Button("Cancel", role: .cancel) { keeping = nil }
            Button("Keep", action: saveKept)
        } message: {
            Text("Log the whole meal again with one tap from your favourites.")
        }
        .navigationDestination(item: $subpage) { page in
            switch page {
            case .score:
                FoodScoreView(day: try? model.dayNote?.get(), week: model.weekNote, month: model.monthNote,
                              trend: model.weekTrend, male: model.male == true)
            case .badges:
                if let badges = model.badges { FoodBadgesView(summary: badges) }
            case .plan:
                DietPlanView(model: model, onAsk: onAsk)
            case .nutrients:
                if let week = model.nutrients, let day = model.dayNutrients { FoodNutrientsView(week: week, day: day, model: model) }
            }
        }
    }

    /// How the day stands, then everything that is entered or changed.
    @ViewBuilder private func fastingCard(lines: [FastingTimer.Line], running: Bool) -> some View {
        // A zero-height target keeps the anchor independent of the new card's height.
        Color.clear.frame(height: 0).id(running ? "fast.running" : "fast.idle")
        FoodFastingCard(fasting: fasting, undo: model.undo, today: model.isToday, lines: lines) { active, offset in
            fastScroll = FastScroll(running: active, offset: offset)
        }
        .padding(.top, -16) // Cancel the extra LazyVStack spacing after the target.
    }

    @ViewBuilder private var daySection: some View {
        let active = model.isToday && fasting.running != nil
        let lines = fastDay == model.day ? fasts.filter { !fasting.hidden.contains($0.id) } : []
        if active {
            fastingCard(lines: lines, running: true)
        }
        hero
        if model.dayNote != nil { FoodNoteLine(day: model.dayNote, open: openScore) }
        // Without a plan its invitation stands in History alone.
        if model.plan != nil { DietPlanLine(model: model, open: openPlan) }
        DietBurnModelNote(model: model)
        // The day's burn and drinking belong to food (navigation round): one card with two rows, since the Today
        // tiles did not fit side by side at half width (unslop round, 2026-12-19).
        if model.isToday {
            FoodEnergyWaterCard()
                .padding(.top, 8)
        }
        if let other = model.otherIntake {
            FoodOtherIntakeNote(kcal: other.kcal, source: other.source)
        }
        if !model.savedMeals.isEmpty || !model.favouriteFoods.isEmpty {
            FoodSectionHeader(title: String(localized: "Favourites"))
                .padding(.top, 16)
            FoodFavouritesBar(meals: model.savedMeals, foods: model.favouriteFoods,
                              logMeal: logSavedMeal, pickFood: pickFavourite,
                              editMeal: { mealEditor = .edit($0) }, removeMeal: removeSavedMeal)
        }
        let ideas = model.ideas
        if !ideas.isEmpty {
            FoodSectionHeader(title: String(localized: "Ideas for today"))
                .padding(.top, 16)
            FoodIdeasCard(ideas: ideas) { await model.log($0, repo: repo) }
        }
        if !active && (model.isToday || !lines.isEmpty) {
            FoodSectionHeader(title: String(localized: "Fasting"))
                .padding(.top, 16)
            fastingCard(lines: lines, running: false)
        }
        FoodSectionHeader(title: String(localized: "Meals"))
            .padding(.top, 16)
        if let habit = model.habit {
            FoodHabitCard(habit: habit, picture: FoodGroupMotif.forMeal(habit.entries).map { .motif($0) },
                          add: logHabit, dismiss: model.dismissHabit)
                .transition(.opacity.combined(with: .scale(scale: 0.96)))
        }
        if let summary = model.summary {
            if summary.entries.isEmpty {
                Text("Search for a food, scan a barcode or just enter the calories.")
                    .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary).padding(.horizontal, 4)
            }
            ForEach(summary.meals) { meal in
                FoodMealCard(meal: meal, picture: mealPictures ? model.picture(for: meal) : nil, onEdit: { editing = $0 }, onCopy: { copying = FoodEntryBatch(entries: $0) },
                             onRecipe: { recipeFrom = FoodEntryBatch(entries: $0) }, onKeep: keep, onDelete: delete,
                             onAdd: { addSlot = .joining(meal) }, potNames: model.potNames,
                             keepableDishes: model.hiddenDishIds, onKeepDish: { recipeFrom = FoodEntryBatch(entries: $0) })
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
            let empty = FoodAddSlot.empties(meals: summary.meals, day: model.day)
            if !empty.isEmpty { FoodEmptyMealsCard(slots: empty) { addSlot = $0 } }
        } else {
            ForgePageLoading(cards: 2)
        }
        if model.catalogFailed {
            Text("The food list could not be prepared. Your own foods and quick entries still work.")
                .font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary).padding(.horizontal, 4)
        }
    }

    /// What the days add up to.
    @ViewBuilder private var historySection: some View {
        if !model.week.isEmpty {
            // The strip shows the seven days up to the one shown, not the calendar week Training's
            // "This week" means; one word for both read as one thing (design critique 2026-11-28).
            FoodSectionHeader(title: String(localized: "Last 7 days"))
            FoodWeekStrip(week: model.week, shownDay: model.day, calorieGoal: { model.calories(for: $0)?.kcal },
                          macroGoals: { model.macroGoals(for: $0) }, select: openDay)
        }
        if model.dayNote != nil {
            FoodNoteCard(day: model.dayNote, week: model.weekNote, month: model.monthNote, goal: model.goalDay,
                         isToday: model.isToday, streakDays: model.badges?.streakDays ?? 0, open: openScore)
        }
        // A day with nothing logged has no nutrients to show: the card was a column of zeros against
        // every limit (design review 2026-11-28). The Day view's plate already says what the day
        // allows, and its empty meals say how to start.
        if !(model.summary?.entries.isEmpty ?? true) {
            FoodSectionHeader(title: String(localized: "Nutrients"), action: openNutrients)
                .padding(.top, 16)
            FoodNutrientCard(day: model.dayNutrients, pinned: model.pinned, open: openNutrients)
                .id(model.pinRevision)
        }
        DietPlanLine(model: model, open: openPlan)
        if let badges = model.badges {
            FoodBadgesStrip(summary: badges, open: openBadges)
        }
        if !reminderInvited && !FoodReminders.morningOn && model.dayNote != nil {
            FoodReminderInvite(accept: acceptReminders, decline: declineReminders)
                .transition(.opacity)
        }
    }

    /// The plate standing free in the scene with the three macronutrients beside it and the day's energy under it;
    /// compact, so the meals start on the first screen.
    private var hero: some View {
        let plate = FoodPlate(eaten: model.eatenKcal, goal: model.calories?.kcal,
                              totals: model.summary?.totals ?? NutrientAmounts(), macroGoals: model.macroGoals, scale: 0.64)
        return VStack(spacing: 16) {
            // The day row above already pages the days; arrows here too made two pagers on one screen
            // (design critique 2026-11-28). A swipe over the plate still turns the day.
            HStack(spacing: 24) {
                if model.summary == nil {
                    // The day is still being read: an empty plate with "0 kcal" would say nothing was eaten.
                    ForgeLinesLoading(lines: 4).padding(.horizontal, 16).frame(minHeight: 140)
                } else {
                    plate
                    FoodPlateLegend(macros: plate.macros)
                }
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 30).onEnded(swipeDay))
            if model.summary != nil {
                FoodDayFigures(eaten: model.eatenKcal, calories: model.calories, burned: model.burned, isToday: model.isToday)
            }
            if model.plan != nil, model.phase(for: model.day) != .main {
                Label(FoodText.phase(model.phase(for: model.day)), systemImage: model.phase(for: model.day) == .dietBreak ? "pause.circle.fill" : "flag.checkered")
                    .font(.subheadline.weight(.semibold)).foregroundStyle(ForgeColor.chargeInk)
            }
            if let plan = model.plan, plan.effectiveDayShift > 0,
               (1...6).contains(DietTargets.weekTrainingCount(model.day, plan: plan, training: model.training)) {
                Label(model.isTrainingDay(model.day) ? String(localized: "Training day: more carbohydrate") : String(localized: "Rest day"),
                      systemImage: model.isTrainingDay(model.day) ? "dumbbell.fill" : "bed.double.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(model.isTrainingDay(model.day) ? ForgeColor.effortInk : ForgeColor.secondary)
            }
            if let bonus = model.calories?.activeBonusKcal, bonus >= DietActiveDay.shownFromKcal {
                Label("+\(FoodText.kcal(bonus)) kcal for your active day", systemImage: "flame.fill")
                    .font(.subheadline.weight(.semibold)).foregroundStyle(ForgeColor.effortInk)
                    .contentTransition(.numericText())
            }
            let sentence = [FoodText.sentence(model.sentence()), model.offPlanSentence() ?? ""]
                .filter { !$0.isEmpty }.joined(separator: " ")
            if !sentence.isEmpty {
                Text(sentence)
                    .font(ForgeFont.body).foregroundStyle(ForgeColor.text)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 16)
                    .transition(.opacity)
            }
        }
        .padding(.top, 8)
    }

    /// Adding, fixed over the end of the Day view, so nothing has to be scrolled to first (owner, 2026-12-03).
    private var addButton: some View {
        Button(action: openAdd) {
            Label("Add food", systemImage: "plus")
                .font(.system(.headline))
                .foregroundStyle(ForgeColor.onNutritionAccent)
                .padding(.horizontal, 24)
                .frame(minHeight: 48)
                .background(Capsule().fill(ForgeColor.nutritionAccent))
                .shadow(color: .black.opacity(0.25), radius: 12, y: 4)
        }
        .buttonStyle(.plain)
        .padding(.bottom, 8)
        .frame(maxWidth: .infinity)
    }

    private func swipeDay(_ value: DragGesture.Value) {
        guard abs(value.translation.width) > abs(value.translation.height) else { return }
        model.shiftDay(by: value.translation.width < 0 ? 1 : -1)
    }

    private func openAdd() { showAdd = true }
    /// The add sheet a route asked for, once: after the setup when that came first.
    private func openAddOnArrival() {
        guard opensAdd, !openedAdd else { return }
        openedAdd = true
        showAdd = true
    }
    private func askSetup() { setupAfterSettings = true }
    private func settingsClosed() {
        reloadGoals()
        if setupAfterSettings {
            setupAfterSettings = false
            showSetup = true
        }
    }
    private func setupClosed() {
        UserDefaults.standard.set(true, forKey: FoodProductDataPrefs.setupDoneKey)
        reloadGoals()
        openAddOnArrival()
    }
    private func logHabit() { Task { await model.logHabit(repo: repo) } }
    /// The next handed-over block, when none is open.
    private func openNextInbox() {
        guard inboxBlock == nil, let text = FoodBlockInbox.peek() else { return }
        inboxShown = text
        inboxBlock = PastedText(text: text)
    }
    /// After a preview closed, its block leaves the queue and the next waiting one opens once the sheet is gone.
    private func openNextInboxSoon() {
        if let shown = inboxShown { FoodBlockInbox.done(shown) }
        inboxShown = nil
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(400))
            openNextInbox()
        }
    }
    private func reloadGoals() { Task { await model.reloadGoals(repo: repo, profile: Repository.analyticsProfile(profile)) } }
    private func openSettings() { showSettings = true }

    /// A page showing today moves to the new today once the date has changed; another day stays where it was put.
    private func followToday() {
        let today = Repository.logicalDayKey(.now)
        guard today != knownToday else { return }
        if model.day == knownToday { model.day = today }
        knownToday = today
    }
    private func openNutrients() { subpage = .nutrients }
    private func openScore() { subpage = .score }
    private func openBadges() { subpage = .badges }
    private func acceptReminders() {
        reminderInvited = true
        Task {
            _ = await FoodReminders.set(FoodReminders.morningKey, on: true)
            _ = await FoodReminders.set(FoodReminders.eveningKey, on: true)
            FoodReminders.refresh(model: model)
        }
    }
    private func declineReminders() { reminderInvited = true }
    /// The newest badge not celebrated yet. The first time the page sees badges at all (a long log from before
    /// badges existed), they are taken as seen without a celebration, so nobody gets a pile of them at once.
    private func celebrateNewBadge() {
        guard celebrating == nil, let newest = model.unseenBadges.last else { return }
        if UserDefaults.standard.object(forKey: ForgeFoodModel.seenBadgesKey) == nil {
            model.markBadgesSeen()
            return
        }
        celebrating = newest
    }
    /// The plan page when there is a plan, else straight into the planner.
    private func openPlan() { if model.plan == nil { planning = true } else { subpage = .plan } }
    /// A day tapped in the week strip opens in the Day view.
    private func openDay(_ day: String) {
        model.day = day
        section = .day
    }
    /// Every delete on the page goes through the undo bar (decision 7, 2026-12-17); a whole meal was confirmed first.
    private func delete(_ entries: [FoodLogEntry]) { model.deleteWithUndo(entries, repo: repo) }

    private func keep(_ entries: [FoodLogEntry]) {
        keepName = model.suggestedName(for: entries)
        keeping = FoodEntryBatch(entries: entries)
        askingKeepName = true
    }
    private func saveKept() {
        guard let batch = keeping else { return }
        keeping = nil
        let name = keepName
        Task { _ = await model.saveMeal(name: name, from: batch.entries, repo: repo) }
    }
    private func logSavedMeal(_ meal: FoodSavedMeal) { Task { await model.logSavedMeal(meal, repo: repo) } }
    private func pickFavourite(_ item: FoodItem) { favouritePick = item }
    private func removeSavedMeal(_ meal: FoodSavedMeal) { Task { await model.deleteMeal(meal, repo: repo) } }
    private func logFavourite(_ line: FoodCartLine) {
        Task { _ = await model.log([line], at: model.defaultTime(), meal: nil, repo: repo, coach: nil) }
    }
}
#endif
