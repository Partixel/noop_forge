#if os(iOS)
import SwiftUI
import StrandCore
import StrandAnalytics

/// Food settings: where branded products come from (off, online search or country packs), the packs on this
/// iPhone, filling missing nutrients and the sources' credits. Nothing goes online before
/// the wearer picks a mode here (decision 2026-11-08).
struct FoodDataSettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @AppStorage(FoodProductDataPrefs.modeKey) private var modeRaw = FoodProductDataMode.none.rawValue
    @AppStorage(FoodProductDataPrefs.unknownBarcodesOnlineKey) private var unknownBarcodesOnline = false
    @AppStorage(FoodEstimate.enabledKey) private var estimateMissing = false
    @AppStorage(CoachFeaturePrefs.enabledKey) private var coachFeatureEnabled = false
    @State private var packs = FoodPacksModel()

    private var mode: FoodProductDataMode { FoodProductDataMode(rawValue: modeRaw) ?? .none }

    var body: some View {
        NavigationStack {
            Form {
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
                    Section {
                        Toggle("Look up unknown barcodes online", isOn: $unknownBarcodesOnline)
                    } footer: {
                        Text("Only the barcode number goes to Open Food Facts, and only for a product that is not on this iPhone.")
                    }
                    FoodPacksSection(packs: packs)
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
                Section("Sources") {
                    Text("German Nutrient Database (Bundeslebensmittelschlüssel) 4.0, Max Rubner-Institut, CC BY 4.0.")
                    Text("Open Food Facts, openfoodfacts.org, ODbL 1.0. Product values are entered by volunteers.")
                }
                .font(.footnote)
            }
            .navigationTitle("Food data")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: close) } }
            .task(id: modeRaw) { await packs.refresh(fetchManifest: mode != .none) }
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
}

struct ForgeNutritionSettingsView: View {
    @EnvironmentObject private var repo: Repository
    @AppStorage(FoodHealthSync.enabledKey) private var writeHealth = true
    @State private var morningOn = FoodReminders.morningOn
    @State private var eveningOn = FoodReminders.eveningOn
    @AppStorage(FoodReminders.warnKey) private var warnOn = true
    @AppStorage(FoodTargets.Keys.mealPictures) private var mealPictures = true
    @State private var remindersDenied = false
    /// With a diet plan the goals live in the plan, one place for them (decision 2026-11-09).
    @AppStorage(DietPlan.storageKey) private var planRaw = ""
    /// The fixed calorie goal lives in the core (`CalorieGoal`, D2), read when the page opens and written on change.
    @State private var fixedKcal = 0.0
    @State private var goalWrite: Task<Void, Never>?
    @State private var splitEdited = false
    @AppStorage(FoodTargets.Keys.proteinPercent) private var proteinPercent = FoodTargets.defaultSplit.protein
    @AppStorage(FoodTargets.Keys.carbsPercent) private var carbsPercent = FoodTargets.defaultSplit.carbs
    @AppStorage(FoodTargets.Keys.fatPercent) private var fatPercent = FoodTargets.defaultSplit.fat

    @EnvironmentObject private var profile: ProfileStore
    @State private var foodData = false
    @State private var planning = false
    @State private var setup = false
    private let model = ForgeFoodModel.tabModel

    var body: some View {
        Form {
            if !FoodGoalAuthority.planSetsGoals(planRaw: planRaw) {
                FoodGoalsSection(fixedKcal: Binding(get: { fixedKcal }, set: saveGoal),
                                 protein: $proteinPercent, carbs: $carbsPercent, fat: $fatPercent) {
                    goalLinks
                }
            } else {
                Section("Goals") {
                    Text("Your calories and macros come from your diet plan. Change them on the plan page at the top of Nutrition.")
                        .foregroundStyle(ForgeColor.secondary)
                    goalLinks
                }
            }
            Section {
                Button("Food data", systemImage: "slider.horizontal.3") { foodData = true }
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
            Section {
                Button("Show the setup again") { setup = true }
            }
        }
        .navigationTitle("Nutrition")
        .navigationBarTitleDisplayMode(.inline)
        .task { await loadGoal() }
        .onChange(of: [proteinPercent, carbsPercent, fatPercent]) { splitEdited = true }
        .onDisappear(perform: refreshEditedGoals)
        .sheet(isPresented: $foodData) { FoodDataSettingsView() }
        .sheet(isPresented: $planning) {
            if model.loaded {
                DietPlannerView(model: model, start: model.plan)
            } else {
                ProgressView().task {
                    await model.load(repo: repo, profile: Repository.analyticsProfile(profile))
                    if !Task.isCancelled && !model.loaded { planning = false }
                }
            }
        }
        .sheet(isPresented: $setup, onDismiss: {
            UserDefaults.standard.set(true, forKey: FoodProductDataPrefs.setupDoneKey)
        }) { FoodSetupSheet() }
        .alert("Notifications are off", isPresented: $remindersDenied) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Allow notifications for Forge in the iPhone's Settings to get the reminders.")
        }
    }

    @ViewBuilder
    private var goalLinks: some View {
        Button("Plan your diet", systemImage: "list.clipboard") { planning = true }
        NavigationLink("Energy") { ForgeEnergyView() }
    }

    private func loadGoal() async {
        guard let store = await repo.storeHandle() else { return }
        let legacy = UserDefaults.standard.double(forKey: FoodTargets.Keys.calories)
        let stored = await CalorieGoal.read(store: store, adopting: legacy)
        if goalWrite == nil { fixedKcal = stored ?? 0 }
    }

    private func saveGoal(_ kcal: Double) {
        fixedKcal = kcal
        let previous = goalWrite
        goalWrite = Task {
            await previous?.value
            guard let store = await repo.storeHandle(),
                  await CalorieGoal.set(store: store, kcal: kcal) else { return }
            UserDefaults.standard.set(kcal, forKey: FoodTargets.Keys.calories)
        }
    }

    private func refreshEditedGoals() {
        let pending = goalWrite
        guard pending != nil || splitEdited else { return }
        goalWrite = nil
        splitEdited = false
        Task {
            await pending?.value
            await model.refreshGoals(repo: repo, profile: Repository.analyticsProfile(profile))
        }
    }

    /// A reminder switch asks for permission when turned on and falls back when it is refused.
    private func apply(_ key: String, on: Bool) {
        Task {
            guard await !FoodReminders.set(key, on: on) else { return }
            if key == FoodReminders.morningKey { morningOn = false } else { eveningOn = false }
            remindersDenied = true
        }
    }
}
#endif
