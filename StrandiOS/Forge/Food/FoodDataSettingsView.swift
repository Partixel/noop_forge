#if os(iOS)
import SwiftUI
import StrandCore
import StrandAnalytics

/// Food settings: where branded products come from (off, online search or country packs), the packs on this
/// iPhone, filling missing nutrients, Apple Health writing and the sources' credits. Nothing goes online before
/// the wearer picks a mode here (decision 2026-11-08).
struct FoodDataSettingsView: View {
    /// Asks the food log to show its first-visit setup once these settings have closed.
    var openSetup: (() -> Void)?
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var repo: Repository
    @AppStorage(FoodProductDataPrefs.modeKey) private var modeRaw = FoodProductDataMode.none.rawValue
    @AppStorage(FoodProductDataPrefs.unknownBarcodesOnlineKey) private var unknownBarcodesOnline = false
    @AppStorage(FoodHealthSync.enabledKey) private var writeHealth = true
    @AppStorage(FoodEstimate.enabledKey) private var estimateMissing = false
    @State private var morningOn = FoodReminders.morningOn
    @State private var eveningOn = FoodReminders.eveningOn
    @AppStorage(FoodReminders.warnKey) private var warnOn = true
    @AppStorage(FoodTargets.Keys.mealPictures) private var mealPictures = true
    @State private var remindersDenied = false
    /// With a diet plan the goals live in the plan, one place for them (decision 2026-11-09).
    @AppStorage(DietPlan.storageKey) private var planRaw = ""
    @AppStorage(CoachFeaturePrefs.enabledKey) private var coachFeatureEnabled = false
    @State private var packs = FoodPacksModel()
    /// The fixed calorie goal lives in the core (`CalorieGoal`, D2), read when the page opens and written on change.
    @State private var fixedKcal = 0.0
    @State private var goalLoaded = false
    @AppStorage(FoodTargets.Keys.proteinPercent) private var proteinPercent = FoodTargets.defaultSplit.protein
    @AppStorage(FoodTargets.Keys.carbsPercent) private var carbsPercent = FoodTargets.defaultSplit.carbs
    @AppStorage(FoodTargets.Keys.fatPercent) private var fatPercent = FoodTargets.defaultSplit.fat

    private var mode: FoodProductDataMode { FoodProductDataMode(rawValue: modeRaw) ?? .none }

    var body: some View {
        NavigationStack {
            Form {
                if !FoodGoalAuthority.planSetsGoals(planRaw: planRaw) {
                    FoodGoalsSection(fixedKcal: $fixedKcal, protein: $proteinPercent, carbs: $carbsPercent, fat: $fatPercent)
                } else {
                    Section("Goals") {
                        Text("Your calories and macros come from your diet plan. Change them on the plan page at the top of Nutrition.")
                            .foregroundStyle(ForgeColor.secondary)
                    }
                }
                FastingSettingsSection(remindersDenied: $remindersDenied)
                Section {
                    Picker("Branded products", selection: $modeRaw) {
                        Text("Off").tag(FoodProductDataMode.none.rawValue)
                        Text("Search online").tag(FoodProductDataMode.online.rawValue)
                        Text("Download for offline").tag(FoodProductDataMode.packs.rawValue)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } header: {
                    Text("Branded products")
                } footer: {
                    Text(modeFooter)
                }
                if mode == .online {
                    FoodCountriesSection(offered: packs.manifest?.usable.map(\.country))
                }
                if mode == .packs {
                    FoodPacksSection(packs: packs)
                    Section {
                        Toggle("Look up unknown barcodes online", isOn: $unknownBarcodesOnline)
                    } footer: {
                        Text("Only the barcode number goes to Open Food Facts, and only for a product that is not on this iPhone.")
                    }
                }
                if coachFeatureEnabled {
                    Section {
                        Toggle(isOn: $estimateMissing) {
                            Text("Fill in missing nutrients")
                            Text("Recommended")
                        }
                    } footer: {
                        Text("When a product leaves out vitamins and minerals, your coach finds the most similar food in the German Nutrient Database and Forge takes the missing values from it. If none is close enough, your coach estimates them. Label values always stay, and every estimate is marked. The product's name and stated values go to your coach's provider, once per product.")
                    }
                }
                Section {
                    Toggle("Write meals to Apple Health", isOn: $writeHealth)
                } footer: {
                    Text("Each meal goes to Apple Health with its nutrients. Forge does not read its own meals back, so nothing is counted twice.")
                }
                Section {
                    Toggle("Meal pictures", isOn: $mealPictures)
                } footer: {
                    Text("A picture above each meal: your own photo, or a drawing of its main food.")
                }
                Section {
                    Toggle("Morning look back", isOn: $morningOn)
                        .onChange(of: morningOn) { _, on in apply(FoodReminders.morningKey, on: on) }
                    Toggle("Evening reminder", isOn: $eveningOn)
                        .onChange(of: eveningOn) { _, on in apply(FoodReminders.eveningKey, on: on) }
                    Toggle("Warn while logging", isOn: $warnOn)
                } header: {
                    Text("Reminders")
                } footer: {
                    Text("Each morning a look back on yesterday's note and goal, on Mondays on the week. In the evening only when one meal can still close a gap. The warning appears while you log, only when you are losing weight and an entry takes the day more than a fifth over your goal.")
                }
                if let openSetup {
                    Section {
                        Button("Show the setup again") { openSetup(); dismiss() }
                    }
                }
                Section("Sources") {
                    Text("German Nutrient Database (Bundeslebensmittelschlüssel) 4.0, Max Rubner-Institut, CC BY 4.0.")
                    Text("Open Food Facts, openfoodfacts.org, ODbL 1.0. Product values are entered by volunteers.")
                }
                .font(.footnote)
            }
            .alert("Notifications are off", isPresented: $remindersDenied) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Allow notifications for Forge in the iPhone's Settings to get the reminders.")
            }
            .navigationTitle("Food data")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: close) } }
            .task(id: modeRaw) { await packs.refresh(fetchManifest: mode != .none) }
            .task { await loadGoal() }
            .onChange(of: fixedKcal) { _, kcal in saveGoal(kcal) }
        }
    }

    private func loadGoal() async {
        guard let store = await repo.storeHandle() else { return }
        let legacy = UserDefaults.standard.double(forKey: FoodTargets.Keys.calories)
        fixedKcal = await CalorieGoal.read(store: store, adopting: legacy) ?? 0
        goalLoaded = true
    }

    private func saveGoal(_ kcal: Double) {
        guard goalLoaded else { return }
        Task {
            guard let store = await repo.storeHandle() else { return }
            await CalorieGoal.set(store: store, kcal: kcal)
            // Only the backup's echo: settings.json still carries the goal for older apps; nothing reads it here.
            UserDefaults.standard.set(kcal, forKey: FoodTargets.Keys.calories)
        }
    }

    private var modeFooter: String {
        switch mode {
        case .none: String(localized: "Forge searches the German Nutrient Database and your own foods on this iPhone. Nothing goes online.")
        case .online: String(localized: "Your search words and scanned barcodes go to Open Food Facts. No account, nothing else about you.")
        case .packs: String(localized: "Products of the countries you download are searched on this iPhone, without the internet.")
        }
    }

    private func close() { dismiss() }

    /// A reminder switch asks for permission when turned on and falls back when it is refused.
    private func apply(_ key: String, on: Bool) {
        Task {
            guard await !FoodReminders.set(key, on: on) else { return }
            if key == FoodReminders.morningKey { morningOn = false } else { eveningOn = false }
            remindersDenied = true
        }
    }
}

private struct FastReminderRows: View {
    @EnvironmentObject private var repo: Repository
    let start: Bool
    @Binding var denied: Bool
    @AppStorage private var enabled: Bool
    @AppStorage private var minutes: Int

    init(start: Bool, denied: Binding<Bool>) {
        self.start = start
        _denied = denied
        let key = start ? FoodReminders.fastStart : FoodReminders.fastEnd
        _enabled = AppStorage(wrappedValue: false, key)
        _minutes = AppStorage(wrappedValue: 15, key + ".minutes")
    }

    var body: some View {
        Toggle(isOn: Binding(get: { enabled }, set: { value in
            Task {
                if value {
                    guard await FoodReminders.requestPermission() else { denied = true; return }
                }
                enabled = value
                await ForgeFastingModel.shared.load(repo: repo)
            }
        })) {
            if start { Text("Upcoming fast start") } else { Text("Upcoming fast end") }
        }
        if enabled {
            Stepper(value: $minutes, in: 0...720, step: 5) {
                LabeledContent("Notify before") { Text("\(minutes) min") }
            }
            .onChange(of: minutes) { _, _ in Task { await ForgeFastingModel.shared.load(repo: repo) } }
        }
    }
}

private struct FastingSettingsSection: View {
    @EnvironmentObject private var repo: Repository
    @Binding var remindersDenied: Bool
    @AppStorage(FastingLiveActivityController.enabledKey) private var ongoingNotification = true
    @State private var settings = FastingTimer.Automation()
    @State private var stored: FastingTimer.Automation?
    @State private var saving = false

    var body: some View {
        Section("Fasting timer") {
            Stepper(value: $settings.targetHours, in: 1...24) {
                LabeledContent("Target fast length") { Text("\(settings.targetHours) h") }
            }
            Toggle("End at target length", isOn: $settings.autoEnd)
            Toggle("Ongoing fast notification", isOn: $ongoingNotification)
                .onChange(of: ongoingNotification) { _, _ in Task { await ForgeFastingModel.shared.load(repo: repo) } }
            Toggle("Start a fast after logging dinner", isOn: $settings.afterDinner)
            if settings.afterDinner {
                Stepper(value: $settings.delayMinutes, in: 0...720, step: 5) {
                    LabeledContent("Start delay") { Text("\(settings.delayMinutes) min") }
                }
            }
            Toggle("Start a fast before usual bedtime", isOn: $settings.beforeBed)
            if settings.beforeBed {
                Stepper(value: $settings.leadMinutes, in: 15...720, step: 15) {
                    LabeledContent("Time before bedtime") { Text("\(settings.leadMinutes) min") }
                }
            }
            FastReminderRows(start: true, denied: $remindersDenied)
            Toggle("End a fast when I log food", isOn: $settings.endWithFood)
            FastReminderRows(start: false, denied: $remindersDenied)
        }
        .disabled(stored == nil)
        .task {
            guard let store = await repo.storeHandle(),
                  let value = try? await FastingTimer.automation(store: store) else { return }
            settings = value
            stored = value
        }
        .onChange(of: settings) { _, value in
            guard let stored, stored != value, !saving else { return }
            saving = true
            Task {
                guard let store = await repo.storeHandle() else {
                    saving = false
                    settings = stored
                    return
                }
                while let previous = self.stored, settings != previous {
                    let desired = settings
                    do {
                        if desired.beforeBed && !previous.beforeBed { await SleepWindowProvider.refresh(repo: repo) }
                        try await FastingTimer.configure(desired, store: store)
                        self.stored = desired
                    } catch {
                        settings = previous
                        break
                    }
                }
                saving = false
                await ForgeFastingModel.shared.load(repo: repo)
            }
        }
    }
}
#endif
