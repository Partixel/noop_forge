#if os(iOS)
import SwiftUI
import StrandDesign
import StrandCore

// The redesign's grouped Settings pages (navigation proposal, 2026-11): one entry where there used to be
// several. Each row opens the page that already holds those controls, so no setting moves or disappears;
// only the index gets shorter.

/// Strap: the one entry for the strap (navigation round 2026-12-17): syncing its history, the connection,
/// recording and battery, what it does on a double-tap, the devices and heart-rate sharing. Before, these were
/// four rows in Settings, and "Sync now" stood only on the Health Monitor.
struct ForgeStrapSettingsView<DeviceRow: View>: View {
    @ViewBuilder var deviceRow: () -> DeviceRow

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                SyncStatusSection()
                SettingsView(embedded: [.strap])
                PowerSavingView(embedded: true)
                SettingsList {
                    link(.settingsPage(.strapActions), SettingsPage.strapActions.menuIcon, "Strap Actions",
                         subtitle: Text(SettingsPage.strapActions.subtitle))
                    link(.devices, SettingsIcon("sensor.tag.radiowaves.forward", topic: .device), "Devices",
                         subtitle: Text("Strap, chest strap, ring, Apple Watch"))
                }
                SettingsView(embedded: [.heartRateSharing])
            }
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 32)
        }
        .background(ForgeColor.canvas.ignoresSafeArea())
        .environment(\.settingsTint, .blue)
        .settingsHeader("Strap")
    }

    private func link(_ destination: MoreDestination, _ icon: SettingsIcon, _ title: LocalizedStringKey,
                      subtitle: Text) -> some View {
        NavigationLink(value: destination) {
            ForgeHubRowLabel(icon: icon, title: Text(title), subtitle: subtitle)
        }
        .buttonStyle(.plain)
    }
}

/// Data sources: the imports and readers that feed NOOP and where the steps come from. The devices themselves are
/// under Strap.
struct ForgeDevicesSourcesView: View {
    @EnvironmentObject private var repo: Repository
    @EnvironmentObject private var intelligence: IntelligenceEngine
    @AppStorage(StepsSource.defaultsKey) private var stepsSourceRaw = StepsSource.automatic.rawValue
    @AppStorage(HealthWearableSourceSettings.preferredKey) private var wearableRaw = HealthWearableSource.automatic
    @EnvironmentObject private var health: HealthKitBridge
    @UnobservedAppModel private var model: AppModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                // Devices are one tap from Strap, their one home (navigation round 2026-12-17).
                SettingsListGroup(title: "Bring in history") {
                    // Apple Health holds the water topic here, so the imports take indigo.
                    link(.dataSources, SettingsIcon("square.and.arrow.down.fill", hue: .indigo), Text("Imports"))
                    link(.appleHealth, SettingsIcon("heart.fill", topic: .water), Text(verbatim: "Apple Health"))
                    link(.miBand, SettingsIcon("figure.walk.motion", topic: .device), Text(verbatim: "Mi Band"))
                    link(.fusedRecord, SettingsIcon("square.stack.3d.up.fill", topic: .coach), Text("Values by source"))
                }
                wearablePicker
                stepsSourcePicker
                SettingsView(embedded: [.steps])
            }
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 32)
        }
        .background(ForgeColor.canvas.ignoresSafeArea())
        .environment(\.settingsTint, .teal)
        .settingsHeader("Data sources")
    }

    private func link(_ destination: MoreDestination, _ icon: SettingsIcon, _ title: Text,
                      info: Text? = nil) -> some View {
        NavigationLink(value: destination) {
            SettingsLinkLabel(icon: icon, title: title, info: info)
        }
        .buttonStyle(.plain)
    }

    /// Which wearable NOOP reads from Apple Health in place of a strap (`HealthWearableSource`): automatic or one
    /// the last sync found. Shown only when more than one wrote to Health. A pick reads that wearable's history
    /// again. The Android twin is `WearableFromCard`.
    @ViewBuilder private var wearablePicker: some View {
        let found = HealthWearableSourceSettings.candidates().filter { $0.kind != .phone }
        if found.count > 1 {
            SettingsListGroup(title: "Wearable",
                              info: Text("NOOP reads one wearable from Apple Health so two never mix. Automatic keeps the one that measured the most nights. A change reads that wearable's history again.")) {
                Picker(selection: $wearableRaw) {
                    Text("Automatic").tag(HealthWearableSource.automatic)
                    ForEach(found, id: \.key) { source in Text(verbatim: source.name).tag(source.key) }
                } label: {
                    Text("Wearable")
                }
                .pickerStyle(.menu)
                .padding(.vertical, NoopMetrics.space1)
            }
            .onChange(of: wearableRaw) { _, _ in
                Task {
                    await HealthSyncRefreshCoordinator.run(
                        sync: { await health.sync() },
                        refresh: { await model.refreshAfterAppleHealthSync(authorized: health.auth == .authorized) })
                }
            }
        }
    }

    /// The steps choices on offer. No strap, no strap count: that choice is left out while the Apple Watch is the
    /// active device.
    private var stepsSourceOptions: [(value: String, label: Text)] {
        var options: [(value: String, label: Text)] = [(StepsSource.automatic.rawValue, Text("Automatic"))]
        if !repo.activeDeviceIsAppleWatch { options.append((StepsSource.strap.rawValue, Text("Strap"))) }
        options.append((StepsSource.phone.rawValue, Text(verbatim: "Apple Health")))
        return options
    }

    /// Where the daily steps come from (`StepsSource`), read by the one steps resolver. A new choice rebuilds the
    /// AgeLess weeks, the only stored values that read steps, and refreshes the screens.
    private var stepsSourcePicker: some View {
        SettingsListGroup(title: "Steps from",
                          info: repo.activeDeviceIsAppleWatch ? Text("Automatic takes the count Apple Health holds.")
                                                              : Text("Automatic takes the strap's count first, then the phone's.")) {
            SettingsSegments(options: stepsSourceOptions, selection: $stepsSourceRaw)
            .padding(.vertical, NoopMetrics.space1)
            .accessibilityLabel(Text("Steps from"))
        }
        .onChange(of: stepsSourceRaw) { _, _ in
            Task {
                if let store = await repo.storeHandle() {
                    try? await DailyAnalysis.deleteHealthspanWeeks(store: store, deviceId: repo.deviceId)
                }
                await intelligence.analyzeRecent(allowDayReuse: false)
                await repo.refresh()
            }
        }
    }
}

/// How NOOP scores: the guide in words and the model working on this iPhone, as two tabs of one page.
/// Before, the guide was "How scores work" in Settings and the model "How Scoring Works" in More.
struct ForgeHowScoresView: View {
    let onClose: () -> Void
    @State private var part = 0

    var body: some View {
        VStack(spacing: 0) {
            Picker("Part", selection: $part) {
                Text("Explained").tag(0)
                Text("Your model").tag(1)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            if part == 0 {
                ScoringGuideView(onClose: onClose)
            } else {
                IntelligenceView()
            }
        }
        .background(ForgeColor.canvas.ignoresSafeArea())
        .navigationTitle(Text("How NOOP scores"))
        .navigationBarTitleDisplayMode(.inline)
    }
}
struct ForgeSleepSettingsView: View {
    var body: some View {
        ScreenScaffold(title: "Sleep") {
            SettingsList {
                NavigationLink {
                    SmartAlarmView()
                } label: {
                    SettingsLinkLabel(icon: SettingsIcon("alarm", topic: .sleep), title: Text("Alarms"))
                }
                .buttonStyle(.plain)
            }
            AutomationsView(scope: .naps)
        }
    }
}

struct ForgeNutritionSettingsView: View {
    @EnvironmentObject private var repo: Repository
    @EnvironmentObject private var profile: ProfileStore
    var model: ForgeFoodModel = .tabModel
    @State private var foodData = false
    @State private var planning = false
    @State private var setup = false
    @State private var setupAfterFoodData = false

    var body: some View {
        ScreenScaffold(title: "Nutrition") {
            SettingsList {
                Button { foodData = true } label: {
                    SettingsLinkLabel(icon: SettingsIcon("fork.knife", topic: .food), title: Text("Food data"))
                }
                .buttonStyle(.plain)
                Button { planning = true } label: {
                    SettingsLinkLabel(icon: SettingsIcon("list.clipboard", topic: .food), title: Text("Plan your diet"))
                }
                .buttonStyle(.plain)
                .disabled(!model.loaded)
            }
        }
        .task { if !model.loaded { await model.load(repo: repo, profile: Repository.analyticsProfile(profile)) } }
        .sheet(isPresented: $foodData, onDismiss: {
            if setupAfterFoodData {
                setupAfterFoodData = false
                setup = true
            }
        }) {
            FoodDataSettingsView { setupAfterFoodData = true }
        }
        .sheet(isPresented: $planning) { DietPlannerView(model: model, start: model.plan) }
        .sheet(isPresented: $setup, onDismiss: {
            UserDefaults.standard.set(true, forKey: FoodProductDataPrefs.setupDoneKey)
        }) { FoodSetupSheet() }
    }
}
#endif
