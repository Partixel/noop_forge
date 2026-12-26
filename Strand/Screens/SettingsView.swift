import SwiftUI
import StrandCore
#if os(macOS)
import AppKit
#endif
#if os(iOS)
import UIKit
#endif
import UniformTypeIdentifiers
import PhotosUI
import StrandDesign
import StrandAnalytics
import WhoopStore
import StrandTraining
// #174: the R22 card reads the flag COUNT off `Whoop5Config.enableR22Sequence` rather than restating it —
// the hardcoded "15" outlived the sequence growing to 16 and declared success a flag early.
import WhoopProtocol

/// Settings — profile (powers zones / calories / recovery), strap connection, and about.
/// Grouped cards on surface.raised with a two-column form feel.
///
/// Only this shell watches `AppModel`, which publishes with every heart rate. Nothing on the page reads what
/// it publishes, so the page is compared by what it is handed and stays as it is. The comparison has to be
/// spelled out: its `StateObject` holds a closure, which SwiftUI always takes for a change.
struct SettingsView: View {
    @EnvironmentObject private var model: AppModel
    private let searchSeed: String
    private let initialPage: SettingsPage?
    private let declaresDestinations: Bool

    /// Set when single sections are drawn inside another screen's column instead of a page of their own.
    private var embedded: [SettingsSectionID]?

    init(embedded: [SettingsSectionID]) {
        self.init(searchSeed: "", initialPage: nil, declaresDestinations: true)
        self.embedded = embedded
    }

    init(searchSeed: String = "", initialPage: SettingsPage? = nil, declaresDestinations: Bool = true) {
        self.searchSeed = searchSeed
        self.initialPage = initialPage
        self.declaresDestinations = declaresDestinations
    }

    var body: some View {
        SettingsPageContent(model: model, searchSeed: searchSeed, initialPage: initialPage,
                            declaresDestinations: declaresDestinations, embedded: embedded)
            .equatable()
    }
}

struct SettingsPageContent: View, Equatable {
    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.model === rhs.model && lhs.searchSeed == rhs.searchSeed && lhs.initialPage == rhs.initialPage
            && lhs.declaresDestinations == rhs.declaresDestinations && lhs.embedded == rhs.embedded
    }

    let embedded: [SettingsSectionID]?

    let model: AppModel
    private let searchSeed: String
    /// Read, not watched: `liveFacts` runs the body again when something this page prints moves.
    var live: LiveState { model.live }
    @StateObject private var liveFacts: SettingsLiveGate
    @EnvironmentObject var profile: ProfileStore

    /// Filter text for the section search. Fifteen cards is more than anyone scans, and half of them
    /// rest inside the collapsed "Advanced" group — so the screen needs a way to be asked a question
    /// rather than read top to bottom.
    @State private var query: String
    private let initialPage: SettingsPage?
    /// Whether this screen declares the Settings page and subpage destinations. False for a page pushed
    /// from a screen that already declared them, so a stack holds one declaration per type, as SwiftUI
    /// expects. (Not the iOS 17/18 freeze; that was `openURL`, see `UpdateDownloadButton`.)
    private let declaresDestinations: Bool

    /// `searchSeed` pre-fills the field, so a Settings hit tapped in the More tab's index search
    /// arrives already filtered to what was typed there instead of dropping the reader back into the
    /// full wall of cards. Empty (the default) is the ordinary "opened Settings" case.
    init(model: AppModel, searchSeed: String, initialPage: SettingsPage?, declaresDestinations: Bool,
         embedded: [SettingsSectionID]? = nil) {
        self.embedded = embedded
        self.model = model
        self.searchSeed = searchSeed
        _liveFacts = StateObject(wrappedValue: SettingsLiveGate(live: model.live))
        _query = State(initialValue: searchSeed)
        self.initialPage = initialPage
        self.declaresDestinations = declaresDestinations
    }

    /// Whitespace alone is not a search — a stray space must not blank the screen.
    private var isSearching: Bool { !SearchMatch.tokens(query).isEmpty }

    /// Whether a section survives the current filter. Not searching = everything stays.
    func shows(_ id: SettingsSectionID) -> Bool {
        guard isSearching else { return true }
        return SettingsSearchCatalog.section(id, matches: query)
    }

    /// The card sections the macOS screen lists, in hub order. Standalone pages (Coach, Notifications,
    /// …) are their own sidebar items on macOS, so they are not listed here.
    private static let macSectionIDs: [SettingsSectionID] = SettingsHubLayout.allPages
        .filter { !$0.isStandaloneScreen }
        .flatMap(\.sectionIDs)

    /// False only when a search matched nothing at all — the cue for the empty-result note.
    private var anySectionMatches: Bool {
        Self.macSectionIDs.contains(where: shows)
    }

    /// Profile-photo picker selection (PhotosUI). Cleared back to nil once the bytes are loaded.
    @State var avatarPickerItem: PhotosPickerItem?

    /// Custom background image (#custom-background). The store owns the decoded image + toggles; the
    /// picker selection + the file-importer flag are local UI state.
    @ObservedObject var backgroundStore = BackgroundImageStore.shared
    @State var backgroundPickerItem: PhotosPickerItem?
    @State var showBackgroundFileImporter = false

    /// Backup & restore UI state.
    @State var backupBusy = false
    @State var backupAlertTitle = ""
    @State var backupAlertMessage = ""
    @State var showBackupAlert = false
    /// #1807: a restore refused ONLY for size is recoverable, so it gets its own two-button alert rather
    /// than the shared single-OK one every other backup outcome uses.
    @State var showOversizeRestoreConfirm = false
    @State var oversizeRestoreMessage = ""

    @AppStorage(AppModel.ouraAllDayLiveHRKey) var ouraAllDayLiveHREnabled = false   // item 27
    /// One preference for leading identity icons and primary controls. Data visualisations, functional
    /// glyphs, warnings, and destructive actions retain their own semantic colours.
    @AppStorage(AppleInspiredColorsPrefs.enabledKey) var appleInspiredColors = AppleInspiredColorsPrefs.defaultEnabled

    /// #463 opt-in: score the intraday stress timeline against a PERSONAL cross-day baseline
    /// (`.baselineRelative`) instead of the day's own calm hours. Default off — the r≈0.6 margin is
    /// single-subject so far. Display-only; never feeds recovery/illness. See
    /// [PuffinExperiment.stressPersonalBaselineKey].
    @AppStorage(PuffinExperiment.stressPersonalBaselineKey) private var stressPersonalBaselineEnabled = false
    #if os(iOS) && DEBUG
    /// The debug-only comparison board, presented from Lab.
    @State private var showsTileBoard = false
    #endif
    /// [PuffinExperiment.exerciseVO2maxKey].
    @AppStorage(PuffinExperiment.exerciseVO2maxKey) private var exerciseVO2maxEnabled = false
    /// [PuffinExperiment.effortStrengthBonusKey].
    @AppStorage(PuffinExperiment.effortStrengthBonusKey) private var effortStrengthBonusEnabled = false
    /// The add-device assistant's experimental brands (decision 13).
    @AppStorage(PuffinExperiment.experimentalDevicesKey) private var experimentalDevicesEnabled = false
    /// Lab: a WHOOP 4.0's unconfirmed blood oxygen on the tile (#2945). See
    /// [PuffinExperiment.whoop4Spo2CandidateKey].
    @AppStorage(PuffinExperiment.whoop4Spo2CandidateKey) private var whoop4Spo2CandidateEnabled = false
    /// [PuffinExperiment.watchParallelKey]: score the Apple Watch's own days beside the strap's.
    @AppStorage(PuffinExperiment.watchParallelKey) private var watchParallelEnabled = false
    /// [PuffinExperiment.watchEffortFillKey]: fill the gaps between a watch's readings for Effort.
    @AppStorage(PuffinExperiment.watchEffortFillKey) private var watchEffortFillEnabled = false
    @AppStorage(RhythmAgeFeature.defaultsKey) private var rhythmAgeEnabled = false

    // #477 Power saving moved OUT of this screen into `PowerSavingView` — a first-class More row on
    // iPhone (between Test Centre and Settings) and its own sidebar item on macOS. Its `@AppStorage`
    // keys live there now; nothing here reads them.

    /// Persist the complete pipeline; an absent new key resolves the legacy choice once read.
    @AppStorage(PuffinExperiment.sleepStagerMethodKey) private var sleepStagerMethodRaw = ""
    /// Lab "Sleep stages (test)": [PuffinExperiment.sleepStagingRecipeKey], empty is the standard recipe.
    @AppStorage(PuffinExperiment.sleepStagingRecipeKey) private var sleepStagingRecipeRaw = ""

    /// "Motion-aware wake refinement" (#364 follow-up, OFF by default). A post-pass over the already-staged
    /// hypnogram: reclassifies a scored WAKE segment to `light` when its per-minute step-tick cadence shows
    /// no locomotion and its per-minute gravity posture is stable outside a minority of isolated burst
    /// minutes. Self-gates on OBSERVED gravity + step density (#345) — a no-op on a sparse night (e.g.
    /// WHOOP 4.0) regardless of this switch. See [PuffinExperiment.motionAwareWakeKey].
    @AppStorage(PuffinExperiment.motionAwareWakeKey) private var motionAwareWakeEnabled = false

    // Display preferences. `units.system` remains the body-measurement choice for compatibility;
    // exercise distance/pace can override it independently. Stored data is always SI.
    /// #1821: Clock format. Defaults to `.system`, so upgrading changes nobody's displayed times.
    /// #1841: shared with Android by name and meaning; each platform keeps its own store. Default FALSE
    /// on Apple (Android defaults true) because the system behaviour may not fire on our
    /// `NavigationStack(path:)` tabs — see RootTabView.
    @AppStorage("noop.bottomBarAutoHide") var bottomBarAutoHide = false
    @AppStorage("noop.tabSwipe") var tabSwipeEnabled = false
    @AppStorage(ClockFormatPreference.defaultsKey)
    var clockFormatRaw = ClockFormatPreference.system.rawValue
    @AppStorage(UnitPrefs.systemKey) var unitSystemRaw = UnitSystem.metric.rawValue
    @AppStorage(UnitPrefs.distanceSystemKey) private var distanceSystemRaw = ""
    @AppStorage(UnitPrefs.temperatureKey) var temperatureRaw = ""
    @AppStorage(UnitPrefs.skinTempDisplayKey) var skinTempDisplayRaw = ""   // #1846
    // Effort display scale (#268). Display-only — Effort stays stored 0–100, this only chooses whether
    // it's shown on NOOP's 0–100 axis or WHOOP's 0–21 Day Strain axis.
    @AppStorage(UnitPrefs.effortScaleKey) var effortScaleRaw = EffortScale.hundred.rawValue
    @AppStorage(UnitPrefs.trendChartStyleKey) var trendChartStyleRaw = TrendChartStyle.line.rawValue
    @AppStorage(TrainingPreferences.effortKey) var trainingEffortRaw = TrainingEffortPreference.rpe.rawValue
    @AppStorage(TrainingPreferences.sessionRatingPromptKey) var sessionRatingPromptRaw =
        SessionRatingPrompt.whenUseful.rawValue
    @AppStorage(TrainingPreferences.defaultRestKey) var trainingRestSeconds = TrainingPreferences.defaultRestSeconds
    @AppStorage(TrainingPreferences.warmupRestKey) var trainingWarmupRestSeconds = TrainingPreferences.defaultWarmupRestSeconds
    @AppStorage(TrainingPreferences.restPauseKey) var trainingRestPauseSeconds = TrainingPreferences.defaultRestPauseSeconds
    @AppStorage(TrainingPreferences.weightIncrementKey) private var trainingWeightIncrement = TrainingPreferences.defaultWeightIncrementKg
    /// Redraws the per-equipment step rows after a change (they read through `TrainingPreferences`).
    @State var trainingWeightStepsRevision = 0
    @AppStorage(TrainingPreferences.imperialWeightIncrementKey) private var trainingImperialWeightIncrement = TrainingPreferences.defaultImperialWeightIncrementKg
    @AppStorage(TrainingPreferences.weightUnitKey) private var trainingWeightUnitRaw = ""
    @AppStorage(TrainingPreferences.mediaPresentationKey) var trainingMediaRaw = TrainingMediaPresentation.large.rawValue
    @AppStorage(TrainingPreferences.soundKey) var trainingSound = true
    @AppStorage(TrainingPreferences.hapticsKey) var trainingHaptics = true
    @AppStorage(TrainingPreferences.timerFeedbackKey) var trainingTimerFeedback = true
    @AppStorage(TrainingPreferences.strapDoubleTapKey) var trainingStrapDoubleTap = true
    @AppStorage(HapticPrefs.liftRest) var trainingStrapRestBuzz = true
    @AppStorage(TrainingPreferences.weekStartKey) var trainingWeekStartRaw = TrainingWeekStart.monday.rawValue
    // The logger's own default since all exercises became the starting layout; the two must agree.
    @AppStorage(TrainingPreferences.activeLayoutKey) var trainingLayoutRaw = "list"
    /// How much the logger and its summary show (`WorkoutDetail`); empty shows everything.
    @AppStorage(WorkoutDetail.key) var trainingDetailRaw = ""
    @AppStorage(TrainingPreferences.newExerciseSetsKey) var trainingNewExerciseSets =
        TrainingPreferences.defaultNewExerciseSets
    @AppStorage(UnitPrefs.hrvWindowKey) private var hrvWindowRaw = HrvWindow.whole.rawValue
    @AppStorage(DayCycleMode.storageKey) private var dayCycleModeRaw = DayCycleMode.sleepOnset.rawValue
    // Alternate app icon (iOS only) — false = Titanium (primary AppIcon), true = Blue Titanium
    // ("AppIcon-Navy"). Display-only preference; the live switch goes through setAlternateIconName.
    @AppStorage("appIcon.alt") var useNavyIcon = false
    // Light/Dark/System theme. Read by both app roots' .preferredColorScheme; default follows the OS.
    @AppStorage(AppearanceMode.storageKey) var appearanceRaw = AppearanceMode.system.rawValue
    // App-owned copy language. Apple binds a bundle localization at process launch, so this writes the
    // standard AppleLanguages override and takes effect after the user reopens NOOP.
    @AppStorage(AppLanguage.storageKey) var appLanguageRaw = AppLanguage.system.rawValue
    @AppStorage(ScoreNaming.inAppLanguageKey) var scoreNamesInAppLanguage = false
    // Chart colour style: Titanium (brand) or Classic (throwback red→green). Re-colours gauges + charts.
    @AppStorage(ChartStyle.storageKey) var chartStyleRaw = ChartStyle.health.rawValue
    // Sleep tab stage-CHART shape: Classic per-stage rows, or the WHOOP-style stepped hypnogram Filled/Ribbon.
    @AppStorage(SleepChartStyle.storageKey) var sleepChartStyleRaw = SleepChartStyle.classic.rawValue
    // Chrome accent colour (system blue / mint / WHOOP blue / custom). Chrome only — never data colours.
    @AppStorage(AccentColor.storageKey) var accentRaw = AccentColor.systemBlue.rawValue
    @AppStorage(NoopVisualStyle.ForgeColorProfile.storageKey) var forgeProfileRaw = NoopVisualStyle.ForgeColorProfile.colorful.rawValue
    @AppStorage(AccentColor.customHexKey) var accentCustomHex = AccentColor.defaultCustomHex
    // Day-cycle scene backdrop behind Today (#698). Default OFF. On adds the moving time-of-day scene;
    // off (the default) keeps the plain dark canvas. TodayView reads the same key to gate its
    // SceneScreenBackground.
    @AppStorage(SceneBackgroundPrefs.enabledKey) var showDayCycleBackground = SceneBackgroundPrefs.defaultEnabled
    // Which artwork the day-cycle scene draws: the Alps set (default), the Coast set or the painted meadow.
    @AppStorage(SceneMotif.storageKey) var sceneMotifRaw = SceneMotif.defaultMotif.rawValue
    // "Sky behind cards" (default OFF): extend the day-cycle sky behind the whole Today scroll so
    // Card transparency reveals it under every card. User-toggleable below. Mirrors Kotlin NoopPrefs.skyBehindCards.
    @AppStorage(SkyBehindCardsPrefs.enabledKey) var skyBehindCards = false
    // "Breathing coach tile" (default ON): the Today coach entry's gentle pulse. See CoachTilePrefs.
    @AppStorage(CoachTilePrefs.breathingKey) var coachTileBreathing = true
    // Card-surface opacity percent (100 = solid). Reactive — moving the slider live-updates every card.
    @AppStorage(CardAppearancePrefs.opacityKey) var cardOpacityPercent = CardAppearancePrefs.defaultPercent
    // "Reduce motion in NOOP" (default OFF): pose every looping animation still and stop the decorative
    // tilt sensor, without needing system Low Power Mode or system Reduce Motion. Apple-only so far —
    // Android has no such toggle yet and its gate reads two signals, not three (#941).
    @AppStorage(QuietMotionPrefs.enabledKey) var quietMotion = false
    @AppStorage(OrganicScoreMotionPrefs.reactsToMovementKey)
    var heroReactsToMovement = OrganicScoreMotionPrefs.reactsToMovementDefault
    @AppStorage(ScoreRingStyle.storageKey) var scoreRingStyleRaw = ScoreRingStyle.defaultStyle.rawValue
    // Hydration tracker (opt-in, MVP). Default OFF — when off the hydration dashboard card + detail are
    // hidden. Mirrors the Android pref so the toggle reads the same on both platforms.
    @AppStorage(HydrationStore.enabledKey) var hydrationEnabled = false

    /// Opt-in "Auto-detect workouts" (default OFF). When ON, Today scans the last day or two of HR for a
    /// sustained-elevated window and offers — via a single dismissible card — to save it as a workout.
    /// Nothing is ever created automatically. Mirrors the Android `NoopPrefs.KEY_AUTO_DETECT_WORKOUTS`.
    @AppStorage(PuffinExperiment.autoDetectWorkoutsKey) var autoDetectWorkoutsEnabled = false
    /// Activity detection's own choices (decision 2026-10-31): walks, how often to ask, notifications.
    @AppStorage(ActivitySuggestions.walksKey) var activityWalks = true
    @AppStorage(ActivitySuggestions.levelKey) var activityLevelRaw = ActivityCandidates.Level.balanced.rawValue
    @AppStorage(ActivitySuggestions.notificationsKey) var activityNotifications = true

    /// "Journal reminder" (#627, default ON). When ON, Today shows the persistent journal widget
    /// (last-7-days strip + tap-through). Mirrors the Android `NoopPrefs.KEY_JOURNAL_REMINDER_ENABLED`.
    @AppStorage(PuffinExperiment.journalReminderKey) var journalReminderEnabled = true

    /// Opt-in "Keep screen on during a workout" (default OFF, #703). When ON, the live-workout view
    /// holds the screen awake while a manual recording is running so you can glance at your live HR
    /// without the device dimming. The live-workout view reads this same key. The string is shared
    /// verbatim with the Android twin (SharedPreferences "workoutKeepScreenOn").
    @AppStorage("workoutKeepScreenOn") var workoutKeepScreenOn = false

    /// Opt-in "Keep screen on while syncing" (default OFF, iOS only). `SyncKeepAwake` holds the screen awake
    /// for as long as a strap history sync runs while this is on.
    @AppStorage(ScreenIdle.strapSyncKeepAwakeKey) var syncKeepScreenOn = false

    /// The strap model the user last picked (same key the scan pickers write). Gates the WHOOP 4.0-only
    /// rename control in the strap card — renaming uses the Harvard command set, which a 5/MG doesn't share.
    @AppStorage("selectedWhoopModel") var selectedWhoopModelRaw = WhoopModel.whoop4.rawValue
    /// Draft text for the strap-rename field (strap card). Empty placeholder; never pre-seeded so the
    /// current name stays visible separately above it.
    @State var strapNameDraft = ""

    /// Whether to surface the WHOOP 5/MG-only probes (puffin/R22/broadcast-HR/frame-capture). Gated so a
    /// confident 4.0 owner never sees 5/MG controls that can't touch their strap (#22). The model
    /// preference DEFAULTS to whoop4, so we deliberately do NOT hide on the raw default alone — the same
    /// `"selectedWhoopModel"` key is rewritten to the family that actually advertised when a strap
    /// connects (BLEManager, PR#195), so a real 5/MG owner who never opened the model picker still flips
    /// this true the moment their strap is discovered. We hide the 5/MG block only when the user is
    /// confidently on a 4.0 (pref says whoop4 AND nothing 5/MG is connected). The always-on raw-CSV
    /// diagnostic stays visible on every model regardless.
    private var showFiveMGControls: Bool {
        selectedWhoopModelRaw == WhoopModel.whoop5mg.rawValue
    }

    var unitSystem: UnitSystem { UnitSystem(rawValue: unitSystemRaw) ?? .metric }
    private var distanceUnitSystem: UnitSystem {
        UnitPrefs.resolveDistance(system: unitSystem, override: distanceSystemRaw)
    }
    var distanceSystemBinding: Binding<String> {
        Binding(get: { distanceUnitSystem.rawValue }, set: { distanceSystemRaw = $0 })
    }
    var trainingWeightUnit: TrainingWeightUnit {
        TrainingPreferences.resolveWeightUnit(storedRaw: trainingWeightUnitRaw, systemRaw: unitSystemRaw)
    }
    /// Shows the unit lifts are actually in (an unset choice follows the unit system) and stores a pick.
    var trainingWeightUnitBinding: Binding<String> {
        Binding(get: { trainingWeightUnit.rawValue }, set: { trainingWeightUnitRaw = $0 })
    }
    var trainingWeightIncrementBinding: Binding<Double> {
        trainingWeightUnit == .pounds ? $trainingImperialWeightIncrement : $trainingWeightIncrement
    }

    /// Raw-sensor CSV export (experimental diagnostic, #308/#276/#322). Holds the last-written file so
    /// macOS can "Reveal in Finder" after a share, mirroring the puffin-capture export.
    @State var rawCsvBusy = false
    @State var lastRawCsvURL: URL?


    /// Confirm gate for the "Recalibrate Charge baseline" action (it re-learns the HRV anchor from tonight).
    @State private var showRecalibrateConfirm = false

    /// One payload-backed presentation state for every modal task launched from Settings.
    @State var presentedSheet: SettingsSheet?
    /// The Profile card opens read-only: its values feed zones, calories and baselines, and a stray tap
    /// on a stepper while scrolling changed them silently. "Edit" unlocks the controls, "Done" locks them.
    @State var profileEditing = false
    /// Asks before the max heart rate is put over the last 21 days (`MaxHeartRateHistory`).
    @State var confirmingMaxHeartRateHistory = false
    /// True when the newest energy day priced workouts from the formula for a body it was not fitted
    /// on (`PeakMETResolver.measurementAdvised`), so the VO₂max field suggests a measurement.
    @State var vo2maxFormulaHint = false

    /// User-initiated GitHub release check behind the About "Check for updates" button.
    @StateObject var updateChecker = UpdateChecker()
    /// #1659. Default comes from `UpdateAvailability.defaultEnabled` so the toggle and the launch check
    /// cannot disagree about what "unset" means.
    @AppStorage(UpdateWatch.Keys.enabled) var autoCheckUpdates = UpdateAvailability.defaultEnabled

    /// Which Today dashboard renders (Classic/Liquid/Trends/Overview). Replaces the old
    /// `noop.liquidTodayEnabled` bool — migrated once at app launch, see `TodayDashboardStyle`.
    @AppStorage(TodayDashboardStyle.storageKey) var todayDashboardStyleRaw = TodayDashboardStyle.liquid.rawValue

    /// The Trends dashboard's four metric-strip slots. Deliberately configured ONLY here — never as an
    /// edit affordance on the dashboard itself, see `TrendsMetricSlotsPrefs`.
    @AppStorage(TrendsMetricSlotsPrefs.slot1Key) var trendsSlot1Raw = TrendsMetricSlotsPrefs.defaultSlots[0].rawValue
    @AppStorage(TrendsMetricSlotsPrefs.slot2Key) var trendsSlot2Raw = TrendsMetricSlotsPrefs.defaultSlots[1].rawValue
    @AppStorage(TrendsMetricSlotsPrefs.slot3Key) var trendsSlot3Raw = TrendsMetricSlotsPrefs.defaultSlots[2].rawValue
    @AppStorage(TrendsMetricSlotsPrefs.slot4Key) var trendsSlot4Raw = TrendsMetricSlotsPrefs.defaultSlots[3].rawValue

    /// Live Sessions (beta) — the silent-guardian in-workout coach. Default ON (the entry itself is
    /// BETA-labelled on the Liquid Today); off removes the Start-session control entirely. Same key the
    /// Today entry reads (`LiveSessionPrefs.betaKey`).
    @AppStorage(LiveSessionPrefs.betaKey) var liveSessionsBeta = true

    @ViewBuilder
    var body: some View {
        if let embedded {
            VStack(alignment: .leading, spacing: NoopMetrics.sectionSpacing) {
                ForEach(embedded, id: \.self) { sectionCard($0) }
            }
            .settingsDestinations(declaresDestinations) { route in
                settingsSubpageContent(route)
            }
            .sheet(item: $presentedSheet) { sheet in
                settingsSheetContent(sheet)
            }
        } else {
            fullPage
        }
    }

    private var fullPage: some View {
        ScreenScaffold(title: settingsScreenTitle,
                       // A page in the new design says it in its picture header instead.
                       subtitle: initialPage == nil ? settingsScreenSubtitle : classicOnlySubtitle(settingsScreenSubtitle),
                       // The day-of-sky liquid backdrop, matching Today / Health / Sleep / Trends / Devices:
                       // a fixed, full-bleed time-of-day sky behind the scroll content (it does not scroll).
                       // Settings' own frosted cards sit on the dark canvas below the sky band, unchanged.
                       topBackground: liquidScaffoldSky()) {
            VStack(alignment: .leading, spacing: NoopMetrics.sectionSpacing) {
                #if os(iOS)
                if let initialPage {
                    if NoopVisualStyle.skin == .forge {
                        // The profile opens on the wearer, not on a banner describing the page.
                        if initialPage == .profile { forgeProfileHead } else { SettingsPageBanner(page: initialPage) }
                    }
                    settingsPageContent(initialPage)
                } else {
                    SettingsHubView(query: $query)
                }
                #else
                NoopLiquidGlassSearchField(
                    text: $query,
                    prompt: String(localized: "Search settings"),
                    accessibilityLabel: String(localized: "Search settings")
                )

                // macOS keeps one scrolling column, in the same order as the iPhone pages. The pages
                // that are complete screens of their own (Coach, Notifications, …) are sidebar items.
                ForEach(Self.macSectionIDs.filter(shows), id: \.self) { id in
                    sectionCard(id)
                }

                if isSearching && !anySectionMatches {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("No setting matches “\(query)”.")
                            .font(StrandFont.headline)
                            .foregroundStyle(StrandPalette.textPrimary)
                        // No example words here on purpose: the keyword aliases are English-only
                        // (see SettingsSearchCatalog), so a translated hint would suggest terms that
                        // do not match in that language. A section's own NAME always works.
                        Text("Try a shorter word, or the name of the section you're after.")
                            .font(StrandFont.subhead)
                            .foregroundStyle(StrandPalette.textSecondary)
                    }
                    .padding(.vertical, 24)
                }
                #endif
            }
        }
        #if os(iOS)
        .noopCardKind(.navigation)
        #endif
        
        .settingsDestinations(declaresDestinations) { route in
            settingsSubpageContent(route)
        }
        .alert(backupAlertTitle, isPresented: $showBackupAlert) {
            Button("OK", role: .cancel) { }
        } message: {
            Text(backupAlertMessage)
        }
        // Title and buttons reuse catalogue strings that already carry all nine locales, rather than
        // minting new copy that would ship English everywhere until someone translated it. The message
        // below is where the specifics live. (#1807)
        .alert("Backup problem", isPresented: $showOversizeRestoreConfirm) {
            Button("Restore") { runImport(allowOversize: true) }
            Button("Cancel", role: .cancel) { }
        } message: {
            Text(oversizeRestoreMessage)
        }
        .confirmationDialog("Recalibrate your Charge baseline?",
                            isPresented: $showRecalibrateConfirm, titleVisibility: .visible) {
            Button("Recalibrate") { recalibrateHrvBaseline() }
            Button("Cancel", role: .cancel) { }
        } message: {
            Text("This restarts the roughly 4-night build-up for Charge and your HRV baseline. Your history stays. Use it if a bad first week, like wearing it while sick, set your baseline off.")
        }
        .sheet(item: $presentedSheet) { sheet in
            settingsSheetContent(sheet)
        }
    }

    private var settingsScreenTitle: LocalizedStringKey {
        initialPage.map { LocalizedStringKey(String(localized: $0.title)) } ?? "Settings"
    }

    private var settingsScreenSubtitle: LocalizedStringKey {
        initialPage.map { LocalizedStringKey(String(localized: $0.subtitle)) }
            ?? LocalizedStringKey("Your numbers, your strap, and how NOOP works. All on \(Platform.deviceNounPhrase).")
    }

    // Analysis migration required: no. This redesign changes hierarchy, presentation and copy only;
    // every control still writes the same preference and no derived health value changes meaning.

    @ViewBuilder
    private func settingsSubpageContent(_ route: SettingsSubpage) -> some View {
        switch route {
        case .bodyMeasurements:
            BodyView()
        case .exerciseMedia:
            ExerciseMediaManagementView()
        case .equipment:
            TrainingEquipmentSettingsView()
        case .warmupSteps:
            WarmupStepsSettingsView()
        case .restRules:
            RestRulesSettingsView()
        case .ownedWeights:
            OwnedWeightsSettingsView()
        case .testCentre:
            TestCentreView()
        case .dashboard(let dashboard):
            DashboardLayoutEditor(dashboard: dashboard)
        case .backupSync:
            BackupSyncView()
        case .appleWatchData:
            AppleWatchAboutView(onStartSetup: { presentedSheet = .appleWatchSetup })
        case .storage:
            StorageView()
        case .heartRateSharing:
            HeartRateSharingView()
        case .appleHealth:
            AppleHealthView()
        case .dataSources:
            DataSourcesView()
        case .shortcutsExport:
            #if os(iOS)
            ShortcutExportSettingsView()
            #else
            EmptyView()
            #endif
        case .selfHostedPush:
            #if os(iOS)
            SelfHostedPushSettingsView()
            #else
            EmptyView()
            #endif
        case .noopLimitations:
            NoopLimitationsView()
        }
    }

    @ViewBuilder
    private func settingsSheetContent(_ sheet: SettingsSheet) -> some View {
        switch sheet {
        case .whatsNew:
            WhatsNewView(onClose: dismissPresentedSheet)
        case .scoringGuide:
            #if os(iOS)
            if NoopVisualStyle.skin == .forge {
                NavigationStack { ForgeHowScoresView(onClose: dismissPresentedSheet) }
            } else {
                ScoringGuideView(onClose: dismissPresentedSheet)
            }
            #else
            ScoringGuideView(onClose: dismissPresentedSheet)
            #endif
        case .acknowledgements:
            AcknowledgementsView(onClose: dismissPresentedSheet)
        case .accuracy:
            NavigationStack { AccuracyView(onClose: dismissPresentedSheet) }
        case .howNoopWorks:
            HowNoopWorksView(onClose: dismissPresentedSheet)
        case .appleWatchSetup:
            AppleWatchSetupView(onClose: dismissPresentedSheet)
        case .heartRateZones:
            HRZoneEditorSheet(onClose: dismissPresentedSheet)
        case .stepCalibration:
            StepsCalibrationSheet(repo: model.repo, onClose: dismissPresentedSheet)
                .environmentObject(profile)
        case .diagnostics:
            #if os(iOS)
            DiagnosticsSheet(onClose: dismissPresentedSheet)
            #else
            EmptyView()
            #endif
        }
    }

    private func dismissPresentedSheet() {
        presentedSheet = nil
    }

    /// One page's cards. A page with a single card hides that card's header, since the page title
    /// already names it.
    @ViewBuilder
    private func settingsPageContent(_ page: SettingsPage) -> some View {
        pageCards(page)
        #if os(iOS)
        if NoopVisualStyle.skin == .forge {
            switch page {
            case .profile: AutomationsView(scope: .cycle)
            case .calculations:
                SettingsList {
                    NavigationLink {
                        ForgeSleepSettingsView()
                    } label: {
                        SettingsLinkLabel(icon: SettingsIcon("bed.double", topic: .sleep), title: Text("Sleep"))
                    }
                    .buttonStyle(.plain)
                }
            case .lab: AutomationsView(scope: .rhythm)
            default: EmptyView()
            }
        }
        #endif
    }

    @ViewBuilder
    private func pageCards(_ page: SettingsPage) -> some View {
        let ids = page.sectionIDs
        ForEach(ids, id: \.self) { id in
            // A section named like its page (Training on Training, Lab on Lab) would only repeat the page's title
            // under its head, so it goes without a header, as a page's only section does.
            sectionCard(id)
                .environment(\.settingsSectionHeaderHidden, ids.count == 1 || id.rawValue == page.rawValue)
        }
    }

    /// The card(s) for one section. Standalone pages render nothing here: `SettingsPageDestination`
    /// opens their own screens.
    @ViewBuilder
    private func sectionCard(_ id: SettingsSectionID) -> some View {
        switch id {
        case .profile: profileCard
        case .strap: strapCard
        case .steps: stepsSection
        case .heartRateSharing: heartRateSharingCard
        case .training: trainingCard
        case .guidedTraining: guidedTrainingCard
        case .todayLayout: todayLayoutCard
        case .todayCards:
            todayCardsCard
            // How Coach shows on Today lives with the other Today cards (moved from the Coach settings).
            CoachTodayEntrySettings()
        case .language: languageCard
        case .units: unitsCard
        case .design: designCard
        case .background: backgroundCard
        case .charts: chartsCard
        case .motion: motionCard
        case .calculation: calculationCard
        case .scoreRepair:
            AnalysisMaintenanceSettingsCard(engine: model.intelligence,
                                            onResetBaseline: { showRecalibrateConfirm = true })
        case .backup: backupCard
        case .dataConnections: dataConnectionsCard
        case .guides: guidesCard
        case .testCentre: testCentreCard
        case .diagnostics:
            rawSensorDiagnosticsCard
            #if os(iOS)
            deviceInfoCard
            #endif
        case .lab:
            labCard
            if model.repo.activeDeviceIsOura { ouraAllDayLiveHRCard }
        case .labWhoop5:
            if showFiveMGControls {
                FiveMGSettingsCard(model: model) { title, message in
                    backupAlertTitle = title
                    backupAlertMessage = message
                    showBackupAlert = true
                }
            }
        case .about: aboutCard
        case .roadmap, .goals, .batteryRecording, .strapActions, .notifications, .coach, .siri:
            EmptyView()
        }
    }

    // MARK: - Calculations

    /// Every switch that changes how NOOP computes a score, in one place (2026-10 Settings
    /// reorganisation). They used to sit on four pages — Profile (day start), Units (effort model), the
    /// HRV card and Sleep staging — where nothing said that flipping them recomputes past days.
    @ViewBuilder
    private var calculationCard: some View {
        if NoopVisualStyle.skin == .forge {
            calculationGroups
        } else {
            calculationClassicCard
        }
    }

    /// The day-start menu of the calculation page (shared by both looks).
    private var dayStartPicker: some View {
        Picker("Day start", selection: Binding(
            get: { DayCycleMode.persisted(dayCycleModeRaw) },
            set: { mode in
                dayCycleModeRaw = mode.rawValue
                Task { await model.intelligence.analyzeRecent(); await model.repo.refresh() }
            }
        )) {
            Text("Falling asleep").tag(DayCycleMode.sleepOnset)
            Text("Midnight").tag(DayCycleMode.midnight)
        }
        .labelsHidden()
        .pickerStyle(.menu)
        .appleInspiredTint("settings.controls")
    }

    /// The HRV-window menu of the calculation page (shared by both looks).
    private var hrvWindowPicker: some View {
        Picker("HRV window", selection: $hrvWindowRaw) {
            // #153: "Night" (not "Whole night") — a single short word so the two-segment control
            // doesn't truncate once it sizes to the row.
            Text("Whole night").tag(HrvWindow.whole.rawValue)
            Text("Deep sleep").tag(HrvWindow.deep.rawValue)
        }
        .labelsHidden()
        .pickerStyle(.menu)
        .tint(StrandPalette.accent)
        .accessibilityLabel("HRV window")
        .onChangeCompat(of: hrvWindowRaw) { _ in
            // #201/#195: analyzeRecent re-scores the recent ~21 nights' avgHrv under the new
            // window AND re-folds the HRV baseline in the same pass, so DON'T re-anchor the
            // baseline epoch (that reset read as "the setting is broken").
            Task { await model.intelligence.analyzeRecent(); await model.repo.refresh() }
        }
    }

    /// The sleep-stage-method menu of the calculation page (shared by both looks).
    private var sleepStageMethodPicker: some View {
        Picker("Sleep stage method", selection: Binding(
            get: { SleepStager.Method.resolvedPreference(
                rawValue: sleepStagerMethodRaw,
                legacyV2: UserDefaults.standard.object(forKey: PuffinExperiment.experimentalSleepV2Key) as? Bool) },
            set: { sleepStagerMethodRaw = $0.rawValue }
        )) {
            // Plain names (decision 13); the stored values stay v3, v2 and v1.
            Text("Current").tag(SleepStager.Method.v3)
            Text("Previous").tag(SleepStager.Method.v2)
            Text("Classic").tag(SleepStager.Method.v1)
        }
        .labelsHidden()
        .pickerStyle(.menu)
        .appleInspiredTint("settings.controls")
        .accessibilityLabel("Sleep stage method")
        .onChange(of: sleepStagerMethodRaw) { _ in
            Task { await model.intelligence.analyzeRecent(); await model.repo.refresh() }
        }
    }

    /// The Lab's sleep staging recipe menu (shared by both looks). A flip re-keys every day, so the whole history
    /// is staged again; the recorded streams and the wearer's corrected bed and wake times stay.
    private var sleepStagingRecipePicker: some View {
        Picker("Sleep stages (test)", selection: Binding(
            get: { SleepStager.StagingRecipe.resolved(rawValue: sleepStagingRecipeRaw) },
            set: { sleepStagingRecipeRaw = $0.rawValue }
        )) {
            Text("Standard").tag(SleepStager.StagingRecipe.standard)
            Text("With restlessness check").tag(SleepStager.StagingRecipe.restless)
            Text("Trained model").tag(SleepStager.StagingRecipe.trained)
        }
        .labelsHidden()
        .pickerStyle(.menu)
        .appleInspiredTint("settings.controls")
        .accessibilityLabel("Sleep stages (test)")
        .onChange(of: sleepStagingRecipeRaw) { _ in
            Task {
                await model.intelligence.reanalyzeHistoryReusingUnchangedDays(triggerLabel: "sleep-recipe")
                await model.repo.refresh()
            }
        }
    }

    /// What the chosen staging recipe does, in plain words, under the menu in both looks.
    @ViewBuilder private var sleepStagingRecipeExplanation: some View {
        switch SleepStager.StagingRecipe.resolved(rawValue: sleepStagingRecipeRaw) {
        case .standard:
            Text("The usual method. It reads your heart rate, how much it varies, your breathing rhythm and how you move. Recommended if you have no reason to switch.")
                .settingsCaption()
        case .restless:
            Text("Like Standard, with one check added. In REM sleep the body lies almost still. When the strap keeps moving slightly for longer than a few seconds, that time counts as light sleep instead of REM, because lying restless was often mistaken for REM. It never marks you as awake. Worth trying if your REM is often above 30 %. Checked against sleep-lab recordings.")
                .settingsCaption()
        case .trained:
            Text("Learned from sleep-lab recordings of other wrist devices and not yet checked on WHOOP nights. On some nights it shows very little REM. For testing only.")
                .settingsCaption()
        }
    }

    /// The wake-check switch of the calculation page (shared by both looks). Motion-aware wake
    /// refinement (#364 follow-up), default off; it self-gates on observed motion density.
    private var wakeCheckToggle: some View {
        Toggle(isOn: $motionAwareWakeEnabled) {
            Text("Wake check")
                .font(SettingsRowFont.value)
                .foregroundStyle(StrandPalette.textPrimary)
        }
        .toggleStyle(.switch)
        .appleInspiredTint("settings.controls")
        .frame(minHeight: 44)
    }

    /// The day start as its stored value; a new choice re-scores the recent days.
    private var dayStartSelection: Binding<String> {
        Binding(get: { DayCycleMode.persisted(dayCycleModeRaw).rawValue },
                set: { raw in
                    dayCycleModeRaw = raw
                    Task { await model.intelligence.analyzeRecent(); await model.repo.refresh() }
                })
    }

    private var dayStartHint: Text {
        Text(dayCycleModeRaw == DayCycleMode.midnight.rawValue
             ? "Uses a conventional local calendar day from 00:00 to 00:00."
             : "Default. Steps and in-progress Effort restart at the beginning of detected main sleep. Naps do not start a new day; missing sleep falls back to local midnight.")
    }

    /// The new design's calculation page: one group per setting, its control alone on the card and what it
    /// does as the footer under it; the page's note stays as the line above the groups.
    private var calculationGroups: some View {
        VStack(alignment: .leading, spacing: NoopMetrics.sectionSpacing) {
            SettingsListGroup(note: Text("Changes here can recompute past days. Your recorded data stays.")) {
                SettingsPreviewTiles(title: "Day start", info: dayStartHint, options: [
                    (DayCycleMode.sleepOnset.rawValue, Text("Falling asleep")),
                    (DayCycleMode.midnight.rawValue, Text("Midnight")),
                ], selection: dayStartSelection) { raw in
                    SymbolPreview(symbol: raw == DayCycleMode.midnight.rawValue ? "clock.fill" : "bed.double.fill",
                                  tint: raw == DayCycleMode.midnight.rawValue ? .indigo : .mint)
                }
                SettingsPreviewTiles(title: "HRV window",
                                     info: Text("Deep sleep gives lower values. Switching recalculates your recent nights."),
                                     options: [(HrvWindow.whole.rawValue, Text("Whole night")),
                                               (HrvWindow.deep.rawValue, Text("Deep sleep"))],
                                     selection: $hrvWindowRaw) { raw in
                    NightWindowPreview(deepOnly: raw == HrvWindow.deep.rawValue)
                }
                .onChangeCompat(of: hrvWindowRaw) { _ in
                    // #201/#195: the same re-score the classic menu starts.
                    Task { await model.intelligence.analyzeRecent(); await model.repo.refresh() }
                }
                SettingsToggleRow(icon: SettingsIcon("figure.walk.motion"), title: "Wake check",
                                  info: Text("Counts a wake-up only if you walked or changed position. A heart-rate rise alone stays light sleep. Skipped on nights with too little motion data. Applies from the next night."),
                                  isOn: $motionAwareWakeEnabled)
            }
        }
    }

    /// The classic look's calculation card (the new design draws `calculationGroups`).
    private var calculationClassicCard: some View {
        SettingsSection(
            icon: "function",
            title: "How NOOP calculates",
            blurb: "Changes here can recompute past days. Your recorded data stays."
        ) {
            SettingsRowStack {
                FormRow(label: "Day start") {
                    dayStartPicker
                }
                Text(dayCycleModeRaw == DayCycleMode.midnight.rawValue
                     ? "Uses a conventional local calendar day from 00:00 to 00:00."
                     : "Default. Steps and in-progress Effort restart at the beginning of detected main sleep. Naps do not start a new day; missing sleep falls back to local midnight.")
                    .font(StrandFont.footnote)
                    .foregroundStyle(StrandPalette.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
                rowDivider
                // The three sleep settings below act on a strap's own night: the HRV window, the stager and
                // the motion wake check. A watch night keeps Apple's stages and Apple's HRV, so for a watch
                // wearer they would change nothing.
                if model.repo.activeDeviceIsAppleWatch {
                    Text("Your sleep stages and night HRV come from your Apple Watch, so the sleep settings for a strap do not apply.")
                        .settingsCaption()
                } else {
                    // HRV window (#141) — Whole night (NOOP's long-standing value) or DEEP sleep only
                    // (WHOOP-style, reads lower). Unlike the Effort scale this CHANGES the number, so a switch
                    // re-scores + re-baselines (like a sleep edit).
                    FormRow(label: "HRV window") {
                        hrvWindowPicker
                    }
                    Text("Deep sleep gives lower values. Switching recalculates your recent nights.")
                        .settingsCaption()
                    rowDivider
                    FormRow(label: "Sleep stage method") {
                        sleepStageMethodPicker
                    }
                    Text("Current waits a little longer before it counts you as asleep. Previous starts the night a little sooner. Classic is the original method with its own stages. Switching recalculates recent nights.")
                        .font(StrandFont.footnote)
                        .foregroundStyle(StrandPalette.textTertiary)
                        .fixedSize(horizontal: false, vertical: true)
                    rowDivider
                    wakeCheckToggle
                    Text("Counts a wake-up only if you walked or changed position. A heart-rate rise alone stays light sleep. Skipped on nights with too little motion data. Applies from the next night.")
                        .font(StrandFont.footnote)
                        .foregroundStyle(StrandPalette.textTertiary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    // MARK: - Lab

    /// Unfinished features anyone can try, whatever their strap (2026-10 Settings reorganisation).
    /// Stress baseline, training-based VO₂max and AgeLess sat inside the WHOOP 5/MG card before, which
    /// only renders for a 5/MG — so a WHOOP 4.0 owner could not reach them at all.
    @ViewBuilder
    private var labCard: some View {
        if NoopVisualStyle.skin == .forge {
            labGroups
        } else {
            labClassicCard
        }
    }

    /// The new design's Lab, as iOS Settings lists independent switches: one group per feature, its switch
    /// on the card and what it does as the footer under it, so each explanation sits with its own switch.
    private var labGroups: some View {
        VStack(alignment: .leading, spacing: NoopMetrics.sectionSpacing) {
            SettingsListGroup(note: Text("Unfinished features. Off by default; turn one off again any time.")) {
                labToggle(SettingsIcon("brain.head.profile", topic: .mind), "Personal stress baseline", isOn: $stressPersonalBaselineEnabled,
                          blurb: "Compares your hourly stress with how your days usually run, instead of with the calm hours of the same day. Needs a few worn days. Tuned on one person so far. Never feeds recovery or illness scores.")
                labToggle(SettingsIcon("lungs.fill"), "Training-based VO₂max", isOn: $exerciseVO2maxEnabled,
                          blurb: "Estimates VO₂max from runs and walks with distance and heart rate, including measured climbs. Shown on Training Load beside the weekly estimate, compared with Apple Watch. Not counted as evidence until that comparison passes.")
                labToggle(SettingsIcon("dumbbell.fill"), "Strength in Effort", isOn: $effortStrengthBonusEnabled,
                          blurb: "Strength sessions you rate after training add to Effort beyond your heart rate, more for a harder rating and a longer session. Unrated sessions add nothing. Calibrated against WHOOP on an assumed effort of 7 out of 10.")
                    .onChangeCompat(of: effortStrengthBonusEnabled) { _ in
                        // Only days with a rated strength session change; every other day is reused.
                        Task {
                            await model.intelligence.reanalyzeHistoryReusingUnchangedDays(triggerLabel: "strength-effort")
                            await model.repo.refresh()
                        }
                    }
                // No topic of its own; yellow is free on the Lab page.
                labToggle(SettingsIcon("circle.dashed", hue: .yellow), "Daily rhythm", isOn: $rhythmAgeEnabled,
                          blurb: "WHOOP 5.0 and MG. How your day moves over a week, compared with a large study, as a rhythm age. Shown on Health. Needs three days worn day and night. Beta, not a medical age.")
                    .onChangeCompat(of: rhythmAgeEnabled) { on in
                        // Score today right away instead of at the next analysis pass, so the card fills on the flip.
                        if on { Task { await model.intelligence.rescoreRhythmAgeNow(); await model.repo.refresh() } }
                    }
                labToggle(SettingsIcon("sensor.tag.radiowaves.forward"), "Experimental devices", isOn: $experimentalDevicesEnabled,
                          blurb: "Offers Oura, Amazfit and Zepp, Mi Band and Garmin when you add a device. Best effort and not checked on every model. A device you already added keeps working when this is off.")
                // Blood oxygen is the heart topic, which VO₂max holds here; pink is its neighbour.
                labToggle(SettingsIcon("drop.fill", hue: .pink), "Blood oxygen on a WHOOP 4.0", isOn: $whoop4Spo2CandidateEnabled,
                          blurb: "Shows a blood oxygen value the 4.0 may measure during sleep, marked unconfirmed. It is checked against only a few readings so far. It never counts in a score and is never written to Apple Health.")
                    .onChangeCompat(of: whoop4Spo2CandidateEnabled) { _ in
                        Task {
                            await model.intelligence.reanalyzeHistoryReusingUnchangedDays(triggerLabel: "whoop4-spo2")
                            await model.repo.refresh()
                        }
                    }
                #if os(iOS)
                // A device row, but Experimental devices holds blue; cyan is free.
                labToggle(SettingsIcon("applewatch", hue: .cyan), "Score the watch alongside", isOn: $watchParallelEnabled,
                          blurb: "If you wear an Apple Watch and a strap, NOOP also scores the watch's nights and days on their own, so you can see how close the two come. Today keeps showing the strap.")
                    .onChangeCompat(of: watchParallelEnabled) { on in
                        if on { Task { await model.intelligence.scoreWatchAlongsideNow() } }
                    }
                // Effort is training, which Strength in Effort holds; brown is free.
                labToggle(SettingsIcon("waveform.path.ecg", hue: .brown), "Estimate Effort between watch readings", isOn: $watchEffortFillEnabled,
                          blurb: "A watch measures your pulse every few minutes, mostly while your wrist is still, so short climbs and walks can fall between two readings. NOOP estimates those minutes from the watch's movement. Effort then counts them as estimated. Never feeds Charge or the illness check.")
                    .onChangeCompat(of: watchEffortFillEnabled) { on in
                        SparseHeartRateFill.setEnabled(on)
                        Task {
                            await model.intelligence.reanalyzeHistoryReusingUnchangedDays(triggerLabel: "watch-effort-fill")
                            if watchParallelEnabled { await model.intelligence.scoreWatchAlongsideNow() }
                            await model.repo.refresh()
                        }
                    }
                #endif
            }
            SettingsListGroup(title: "Sleep stages (test)",
                              info: Text("Which method sorts your night into light, deep, REM and awake. Switching recalculates all nights; your recorded data and your sleep corrections stay.")) {
                // The one place for the sleep stage method (decision 13): it stood a second time under How NOOP
                // calculates, named V1, V2 and V3.
                FormRow(icon: SettingsIcon("moon.zzz.fill"), label: "Sleep start",
                        info: Text("Current waits a little longer before it counts you as asleep. Previous starts the night a little sooner. Classic is the original method with its own stages. Switching recalculates recent nights.")) { sleepStageMethodPicker }
                // Sleep, which Sleep start holds; purple is free on the Lab page.
                FormRow(icon: SettingsIcon("bed.double.fill", hue: .purple), label: "Method") { sleepStagingRecipePicker }
                sleepStagingRecipeExplanation
            }
            #if os(iOS)
            // Moved here from Data and backup (decision 13): a one-way export to the wearer's own server, unvalidated.
            SettingsList {
                SettingsNavRow(icon: (symbol: "arrow.up.forward.app.fill", id: "selfHostedPush"), topic: .water,
                               title: "Self-hosted push",
                               subtitle: "Your data to your own server, meal suggestions back",
                               route: .selfHostedPush)
            }
            #endif
            #if os(iOS) && DEBUG
            SettingsList {
                Button { showsTileBoard = true } label: {
                    SettingsLinkLabel(icon: SettingsIcon("square.grid.2x2.fill"), title: Text("Tile board"),
                                      info: Text("Every Today tile at every size, drawn by the views Today uses. Debug builds only."))
                }
                .buttonStyle(.plain)
            }
            #endif
        }
        #if os(iOS) && DEBUG
        .sheet(isPresented: $showsTileBoard) { ForgeTileBoardView() }
        #endif
    }

    /// One Lab feature in the new design: one row, its explanation behind the info symbol.
    private func labToggle(_ icon: SettingsIcon, _ title: LocalizedStringKey, isOn: Binding<Bool>,
                           blurb: LocalizedStringKey) -> some View {
        SettingsToggleRow(icon: icon, title: title, info: Text(blurb), isOn: isOn)
    }

    /// The classic look's Lab card (the new design draws `labGroups`).
    private var labClassicCard: some View {
        SettingsSection(
            icon: "flask",
            title: "Lab",
            blurb: "Unfinished features. Off by default; turn one off again any time."
        ) {
            SettingsRowStack(spacing: NoopMetrics.rowSpacing) {
                // The redesign's switch stood here until 2026-11-20. It is gone, not hidden: the design
                // ships to everyone and the screens under it are not maintained any more, so a way back
                // only produces reports from pages nobody is looking at (`retireTheOldDesign`).

                #if os(iOS) && DEBUG
                // The comparison board (debug only): every tile at every size on one page, so the two
                // phones can be held against each other without first arranging a layout by hand on both.
                Button { showsTileBoard = true } label: {
                    Text("Tile board")
                        .font(StrandFont.subhead)
                        .foregroundStyle(StrandPalette.accent)
                }
                .buttonStyle(.plain)
                Text("Every Today tile at every size, drawn by the views Today uses. Debug builds only.")
                    .settingsCaption()
                Divider().overlay(StrandPalette.hairline)
                #endif

                // MARK: #463 Personal daytime-stress baseline — score today's timeline vs a personal
                //       cross-day baseline instead of the day's own calm hours. Off by default.
                Toggle(isOn: $stressPersonalBaselineEnabled) {
                    Text("Personal stress baseline")
                        .font(SettingsRowFont.value)
                        .foregroundStyle(StrandPalette.textPrimary)
                }
                .toggleStyle(.switch)
                .tint(StrandPalette.accent)
                Text("Compares your hourly stress with how your days usually run, instead of with the calm hours of the same day. Needs a few worn days. Tuned on one person so far. Never feeds recovery or illness scores.")
                    .settingsCaption()

                // MARK: Training-based VO₂max — an instrument beside the weekly estimate. Off by default.
                Divider().overlay(StrandPalette.hairline)

                Toggle(isOn: $exerciseVO2maxEnabled) {
                    Text("Training-based VO₂max")
                        .font(SettingsRowFont.value)
                        .foregroundStyle(StrandPalette.textPrimary)
                }
                .toggleStyle(.switch)
                .tint(StrandPalette.accent)
                Text("Estimates VO₂max from runs and walks with distance and heart rate, including measured climbs. Shown on Training Load beside the weekly estimate, compared with Apple Watch. Not counted as evidence until that comparison passes.")
                    .settingsCaption()

                // MARK: Strength share of Effort (#2438). Off by default.
                Divider().overlay(StrandPalette.hairline)

                Toggle(isOn: $effortStrengthBonusEnabled) {
                    Text("Strength in Effort")
                        .font(SettingsRowFont.value)
                        .foregroundStyle(StrandPalette.textPrimary)
                }
                .toggleStyle(.switch)
                .tint(StrandPalette.accent)
                .onChangeCompat(of: effortStrengthBonusEnabled) { _ in
                    // Only days with a rated strength session change; every other day is reused.
                    Task {
                        await model.intelligence.reanalyzeHistoryReusingUnchangedDays(triggerLabel: "strength-effort")
                        await model.repo.refresh()
                    }
                }
                Text("Strength sessions you rate after training add to Effort beyond your heart rate, more for a harder rating and a longer session. Unrated sessions add nothing. Calibrated against WHOOP on an assumed effort of 7 out of 10.")
                    .settingsCaption()

                // MARK: Sleep staging recipe (Lab). Standard by default.
                Divider().overlay(StrandPalette.hairline)

                FormRow(icon: SettingsIcon("bed.double.fill"), label: "Sleep stages (test)") { sleepStagingRecipePicker }
                sleepStagingRecipeExplanation
                Text("Which method sorts your night into light, deep, REM and awake. Switching recalculates all nights; your recorded data and your sleep corrections stay.")
                    .settingsCaption()

                // MARK: Fork — daily rhythm (CosinorAge beta), WHOOP 5.0 and MG. Off by default.
                Divider().overlay(StrandPalette.hairline)

                Toggle(isOn: $rhythmAgeEnabled) {
                    Text("Daily rhythm")
                        .font(SettingsRowFont.value)
                        .foregroundStyle(StrandPalette.textPrimary)
                }
                .toggleStyle(.switch)
                .tint(StrandPalette.accent)
                .onChangeCompat(of: rhythmAgeEnabled) { on in
                    // Score today right away instead of at the next analysis pass, so the card fills on the flip.
                    if on { Task { await model.intelligence.rescoreRhythmAgeNow(); await model.repo.refresh() } }
                }
                Text("WHOOP 5.0 and MG. How your day moves over a week, compared with a large study, as a rhythm age. Shown on Health. Needs three days worn day and night. Beta, not a medical age.")
                    .settingsCaption()
            }
        }
        #if os(iOS) && DEBUG
        .sheet(isPresented: $showsTileBoard) { ForgeTileBoardView() }
        #endif
    }

    // MARK: - Help & Diagnostics

    private var guidesCard: some View {
        SettingsSection(
            icon: "book.fill",
            title: "Guides",
            blurb: "How NOOP works and where your numbers come from."
        ) {
            SettingsRowStack(spacing: 16) {
                #if os(iOS)
                if NoopVisualStyle.skin == .forge {
                    NavigationLink(value: MoreDestination.howItWorks) {
                        SettingsLinkLabel(icon: SettingsIcon("map.fill", topic: .journal), title: Text("Quick guide"))
                    }
                    .buttonStyle(.plain)
                }
                #endif
                // How NOOP works — the plain-English primer: how sleep is sorted, how scores +
                // calibration work, what recording means, and where the provenance badges come
                // from. The "?" entry point to the four-section explainability primer.
                Button {
                    presentedSheet = .howNoopWorks
                } label: {
                    if NoopVisualStyle.skin == .forge {
                        // A guide too, but the Quick guide holds brown on the Help page; indigo is free.
                        SettingsLinkLabel(icon: SettingsIcon("questionmark.circle.fill", hue: .indigo), title: Text("How NOOP works"))
                    } else {
                        HStack(spacing: 10) {
                            Image(systemName: "questionmark.circle")
                                .appleInspiredMenuIcon("intelligence")
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 1) {
                                Text("How NOOP works")
                                    .font(SettingsRowFont.title)
                                    .foregroundStyle(StrandPalette.textPrimary)
                                if NoopVisualStyle.skin != .forge {
                                    Text("Sleep sorting, scores, recording, and where your numbers come from.")
                                        .font(StrandFont.footnote)
                                        .foregroundStyle(StrandPalette.textSecondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(StrandPalette.textTertiary)
                                .accessibilityHidden(true)
                        }
                        .contentShape(Rectangle())
                    }
                }
                .buttonStyle(LiquidPressStyle())
                .accessibilityLabel("How NOOP works")

                // How your scores work — the honest explainer for Charge / Effort / Rest and the
                // confidence labels. Always reachable here, mirroring the "What's new" affordance.
                Button {
                    presentedSheet = .scoringGuide
                } label: {
                    if NoopVisualStyle.skin == .forge {
                        SettingsLinkLabel(icon: SettingsIcon("chart.bar.fill", topic: .coach), title: Text("How your scores work"))
                    } else {
                        HStack(spacing: 10) {
                            Image(systemName: "questionmark.circle")
                                .appleInspiredMenuIcon("intelligence")
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 1) {
                                Text("How your scores work")
                                    .font(SettingsRowFont.title)
                                    .foregroundStyle(StrandPalette.textPrimary)
                                if NoopVisualStyle.skin != .forge {
                                    Text("Charge, Effort and Rest (and how they differ from WHOOP).")
                                        .font(StrandFont.footnote)
                                        .foregroundStyle(StrandPalette.textSecondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(StrandPalette.textTertiary)
                                .accessibilityHidden(true)
                        }
                        .contentShape(Rectangle())
                    }
                }
                .buttonStyle(LiquidPressStyle())
                .accessibilityLabel("How your scores work")

                // About Apple Watch data: the honest capability/confidence page for running NOOP off
                // just an Apple Watch (what it's great at, where it's lighter than a strap, why recovery
                // calibrates, the SpO₂ caveat). Its primary action opens the watch setup + Health
                // permission flow. Renders the same on macOS and iOS (pure reference content); the setup
                // sheet itself does the iOS-only HealthKit request.
                SettingsNavRow(
                    icon: (symbol: "applewatch", id: "appleHealth"),
                    title: "About Apple Watch data",
                    subtitle: "Use NOOP with just an Apple Watch. What it's great at, and where it's lighter than a strap.",
                    route: .appleWatchData
                )

                // A device row, but "About Apple Watch data" holds blue on the Help page; cyan is free.
                SettingsNavRow(
                    icon: (symbol: "list.bullet.rectangle", id: "settings.about"), hue: .cyan,
                    title: "What each strap can do",
                    subtitle: "WHOOP 4.0 compared with 5.0 and MG.",
                    route: .noopLimitations
                )
            }
        }
    }

    #if os(iOS)
    private var deviceInfoCard: some View {
        SettingsSection(
            icon: "iphone",
            title: "This iPhone",
            blurb: "Device details for bug reports, and what to expect from a sideloaded app."
        ) {
            SettingsRowStack(spacing: 16) {
                // iOS reality & diagnostics — honest expectations for a sideloaded iPhone build, plus a
                // one-tap environment dump (device, iOS+build, Data Protection, background refresh,
                // low-power, sideload expiry) for bug reports. iOS-only; macOS doesn't have these gotchas.
                if NoopVisualStyle.skin == .forge {
                    iphoneForgeRows
                } else {
                    iosDiagnosticsRow
                    iphoneExpectations
                }

            }
        }
    }
    #endif

    // MARK: - Data & Backup

    private var dataConnectionsCard: some View {
        SettingsSection(
            icon: "square.stack.3d.up.fill",
            title: "Apple Health & imports",
            blurb: "Other sources NOOP reads, and the space it uses."
        ) {
            SettingsRowStack(spacing: 16) {
                // The rows below are all the water topic, which Backup holds on the Data & Backup page, so each
                // names a free hue: Apple Health its own heart's pink, data sources blue.
                SettingsNavRow(icon: (symbol: "heart.fill", id: "appleHealth"), hue: .pink,
                               title: "Apple Health",
                               route: .appleHealth)
                SettingsNavRow(icon: (symbol: "externaldrive.fill", id: "dataSources"), hue: .blue,
                               title: "Data Sources",
                               subtitle: "WHOOP export, files and other wearables",
                               route: .dataSources)
                #if os(iOS)
                SettingsNavRow(icon: (symbol: "square.and.arrow.up.fill", id: "shortcutsExport"), hue: .indigo,
                               title: "Shortcuts Export",
                               subtitle: "Apple Health without HealthKit, for sideloaded installs",
                               route: .shortcutsExport)
                // Self-hosted push lives in the Lab since 2026-12-17 (decision 13): everything unvalidated is there.
                #endif
                // Storage (#590) — on-device space breakdown (database, leftover import Inbox, stranded
                // temp files) plus a one-tap clean-up. iOS is where "Documents & Data" can balloon after
                // an Apple Health import; it compiles + reads fine on macOS too, so the link is unconditional.
                SettingsNavRow(
                    icon: (symbol: "internaldrive", id: "backupSync"), hue: .mint,
                    title: "Storage",
                    subtitle: "Where NOOP's on-device space is going, and a one-tap clean-up.",
                    route: .storage
                )

            }
        }
    }

    /// One backup action in the new design: the symbol in the accent colour and the action's name.
    func backupActionRow(_ title: String, systemImage: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            SettingsLinkLabel(icon: SettingsIcon(systemImage), title: Text(verbatim: title))
        }
        .buttonStyle(.plain)
    }

    var rowDivider: some View { SettingsRowDivider() }
}

// MARK: - Page routing

/// Opens a Settings page. Most pages are cards inside `SettingsView`; six are complete screens of their
/// own, reached from the Settings hub the same way (2026-10 Settings reorganisation). Every entry point
/// — the hub, a cross-link row, the More search, a deep link — goes through here, so a page cannot open
/// one way from one place and another way from the next.
struct SettingsPageDestination: View {
    let page: SettingsPage
    /// True when a screen below this one in the stack already declared the Settings destinations.
    var belowDeclaringScreen = false

    var body: some View {
        // Leading for every wrapped line below a Settings page: labels inside buttons and links otherwise
        // centre their second line.
        screen.settingsPageStyle(page)
            .multilineTextAlignment(.leading)
    }

    @ViewBuilder
    private var screen: some View {
        switch page {
        case .roadmap:
            ProjectHubView()
        case .goals:
            GoalsSettingsView()
        case .batteryRecording:
            PowerSavingView()
        case .strapActions:
            AutomationsView(scope: .strapActions)
        case .notifications:
            AutomationsView(scope: .notifications)
        case .coach:
            CoachSettingsView(usesHostNavigation: true)
        case .siri:
            #if os(iOS)
            SiriShortcutsSettingsView()
            #else
            EmptyView()
            #endif
        default:
            SettingsView(initialPage: page, declaresDestinations: !belowDeclaringScreen)
        }
    }
}

private extension View {
    /// The Settings page and subpage destinations, declared once per stack. A page opened from the hub
    /// is told it sits below a declaring screen, so it does not declare them again.
    @ViewBuilder
    func settingsDestinations<Subpage: View>(
        _ declares: Bool, subpage: @escaping (SettingsSubpage) -> Subpage
    ) -> some View {
        if declares {
            navigationDestination(for: SettingsPage.self) { page in
                SettingsPageDestination(page: page, belowDeclaringScreen: true)
            }
            .navigationDestination(for: SettingsSubpage.self) { route in
                subpage(route)
            }
        } else {
            self
        }
    }
}

/// The update card's Download button. It reads `openURL` itself so `SettingsView` does not. On iOS 17.5,
/// once a Settings page was pushed above the hub, SwiftUI re-evaluated the hub about a hundred times a
/// second and named `openURL` as the change every time, so the app froze on the first tap of any row
/// (12.0.0 onward). With the read moved here, every page opens; iOS 26 never showed the loop.
struct UpdateDownloadButton: View {
    let url: URL
    @Environment(\.openURL) private var openURL

    var body: some View {
        NoopButton("Download", systemImage: "arrow.down.circle.fill", kind: .primary) { openURL(url) }
    }
}

// MARK: - Analysis maintenance

/// "If scores look wrong": the repair tools in one card (2026-10 Settings reorganisation). Resetting
/// the Charge baseline sat on its own Recovery card before; the two refresh actions on this one.
private struct AnalysisMaintenanceSettingsCard: View {
    @ObservedObject var engine: IntelligenceEngine
    /// Opens the caller's confirmation for re-learning the Charge baseline.
    let onResetBaseline: () -> Void
    @State private var confirmingReanalysis = false

    private var busy: Bool {
        switch engine.analysisMaintenancePhase {
        case .checking, .migrating, .manualRecent, .refreshingToday: return true
        default: return engine.computing
        }
    }

    private var statusText: String {
        switch engine.analysisMaintenancePhase {
        case .idle:
            let ts = UserDefaults.standard.double(forKey: IntelligenceEngine.analysisLastRunKey)
            guard ts > 0 else { return String(localized: "Ready when a recent insight looks out of date.") }
            return String(
                format: String(localized: "Last completed %@"),
                locale: AppLanguage.activeLocale,
                Date(timeIntervalSince1970: ts).formatted(.relative(presentation: .named)))
        case .checking: return String(localized: "Checking recent insights…")
        case .migrating: return String(localized: "Updating calculations…")
        case .manualRecent: return String(localized: "Recalculating the last 21 days…")
        case .refreshingToday: return String(localized: "Refreshing today's activity…")
        case .completed(let date):
            return String(
                format: String(localized: "Completed %@"),
                locale: AppLanguage.activeLocale,
                date.formatted(.relative(presentation: .named)))
        case .failed(let message): return message
        }
    }

    var body: some View {
        Group {
            if NoopVisualStyle.skin == .forge { forgeCard } else { classicCard }
        }
        .confirmationDialog("Recalculate the last 21 days?",
                            isPresented: $confirmingReanalysis, titleVisibility: .visible) {
            Button("Recalculate") { Task { _ = await engine.manuallyReanalyzeRecent() } }
            Button("Cancel", role: .cancel) { }
        } message: {
            Text("This can take several minutes. NOOP keeps all raw data and manual corrections and recalculates only derived scores.")
        }
    }

    /// The new design's repair card: the state, then one row per action with what it does behind its info symbol.
    private var forgeCard: some View {
        SettingsListGroup(title: "If scores look wrong",
                          info: Text("NOOP updates new data on its own. Use these only when a score looks out of date or off.")) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 7) {
                    if busy && engine.analysisProgress == nil { ProgressView().controlSize(.small) }
                    Text(statusText).font(StrandFont.subhead).foregroundStyle(statusTone)
                }
                if let progress = engine.analysisProgress {
                    analysisProgressView(progress)
                }
            }
            action("figure.walk.motion", "Refresh today",
                   info: Text("This updates calculated scores only. Raw data and your sleep or workout corrections stay unchanged.")) {
                Task { _ = await engine.manuallyRefreshCurrentDayActivity() }
            }
            .disabled(busy)
            action("clock.arrow.2.circlepath", "Recalculate the last 21 days",
                   info: Text("This updates calculated scores only. Raw data and your sleep or workout corrections stay unchanged.")) {
                confirmingReanalysis = true
            }
            .disabled(busy)
            action("arrow.triangle.2.circlepath", "Reset Charge baseline",
                   info: Text("Restarts the roughly 4-night build-up for Charge and your HRV baseline from tonight. Use it if a bad first week, like wearing it while sick, set your baseline off. Your history stays."),
                   perform: onResetBaseline)
        }
    }

    private func action(_ symbol: String, _ title: LocalizedStringKey, info: Text,
                        perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            SettingsLinkLabel(icon: SettingsIcon(symbol), title: Text(title), info: info)
        }
        .buttonStyle(.borderless)
    }

    private var classicCard: some View {
        SettingsSection(
            icon: "arrow.triangle.2.circlepath.circle",
            title: "If scores look wrong",
            blurb: "NOOP updates new data on its own. Use these only when a score looks out of date or off."
        ) {
            SettingsRowStack(spacing: NoopMetrics.rowSpacing) {
                HStack(spacing: 7) {
                    if busy && engine.analysisProgress == nil { ProgressView().controlSize(.small) }
                    Text(statusText)
                        .font(StrandFont.caption)
                        .foregroundStyle(statusTone)
                }

                // A running pass shows what it is actually doing. The indeterminate spinner above is kept
                // only for the window where the engine is busy but has not published a step yet — it looks
                // identical for a pass on day 7 and one that stopped an hour ago, which is precisely the
                // confusion this block removes.
                if let progress = engine.analysisProgress {
                    analysisProgressView(progress)
                }

                NoopButton("Refresh today", systemImage: "figure.walk.motion", kind: .secondary) {
                    Task { _ = await engine.manuallyRefreshCurrentDayActivity() }
                }
                .disabled(busy)

                NoopButton("Recalculate the last 21 days", systemImage: "clock.arrow.2.circlepath", kind: .secondary) {
                    confirmingReanalysis = true
                }
                .disabled(busy)

                Text("This updates calculated scores only. Raw data and your sleep or workout corrections stay unchanged.")
                    .settingsCaption()

                Divider().overlay(StrandPalette.hairline)

                NoopButton("Reset Charge baseline", systemImage: "arrow.triangle.2.circlepath", kind: .secondary) {
                    onResetBaseline()
                }
                Text("Restarts the roughly 4-night build-up for Charge and your HRV baseline from tonight. Use it if a bad first week, like wearing it while sick, set your baseline off. Your history stays.")
                    .settingsCaption()
            }
        }
    }

    /// The live progress block: a determinate bar, the day position with an estimate once one can be
    /// justified, and the freshness line. `TimelineView` drives the clock so the freshness ages on screen
    /// without the engine having to publish anything — a stalled pass therefore reveals itself by the line
    /// growing, which a spinner can never do. One tick a second, and only while a pass is in flight.
    @ViewBuilder
    private func analysisProgressView(_ progress: AnalysisProgress) -> some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let now = context.date
            VStack(alignment: .leading, spacing: 5) {
                ProgressView(value: progress.fraction)
                    .tint(StrandPalette.accent)
                Text(AnalysisProgressFormat.detailLine(progress, now: now))
                    .settingsCaption()
                Text(AnalysisProgressFormat.freshnessLine(progress, now: now))
                    .font(StrandFont.caption)
                    .foregroundStyle(progress.looksStalled(now: now)
                                     ? StrandPalette.statusWarningForeground : StrandPalette.textTertiary)
            }
            .accessibilityElement(children: .combine)
        }
    }

    private var statusTone: Color {
        if case .failed = engine.analysisMaintenancePhase { return StrandPalette.statusWarning }
        return StrandPalette.textSecondary
    }
}

// MARK: - iOS diagnostics sheet

#if os(iOS)
/// A read-only environment dump for bug reports: device, iOS+build, Data Protection (#222),
/// background refresh, low-power, sideload + cert expiry — with a one-tap Copy.
private struct DiagnosticsSheet: View {
    let onClose: () -> Void

    /// Captured once at presentation; a snapshot, not a live monitor.
    private let lines: [String] = IOSDiagnostics.capture().summaryLines()

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Diagnostics").font(StrandFont.title2)
                        .foregroundStyle(StrandPalette.textPrimary)
                    Text("Attach this to a bug report.").font(StrandFont.caption)
                        .foregroundStyle(StrandPalette.textTertiary)
                }
                Spacer()
                Button(action: onClose) {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 20))
                        .foregroundStyle(StrandPalette.textTertiary)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close")
            }
            .padding(20)

            Divider().overlay(StrandPalette.hairline)

            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    if lines.isEmpty {
                        Text("No iOS diagnostics available.")
                            .font(StrandFont.subhead)
                            .foregroundStyle(StrandPalette.textTertiary)
                    } else {
                        ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                            Text(line)
                                .font(StrandFont.mono(12))
                                .foregroundStyle(StrandPalette.textSecondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .textSelection(.enabled)
                        }
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(StrandPalette.surfaceInset,
                            in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(20)
            }
            #if os(iOS)
            // #697/#horizontal-swipe parity, see ScreenScaffold.
            .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
            #endif

            Divider().overlay(StrandPalette.hairline)

            HStack {
                Spacer()
                Button {
                    // UIPasteboard via the shared cross-platform wrapper.
                    PlatformPasteboard.copy(lines.joined(separator: "\n"))
                } label: {
                    Label("Copy", systemImage: "doc.on.doc")
                        .frame(minWidth: 120)
                }
                .buttonStyle(NoopButtonStyle(.primary))
                .disabled(lines.isEmpty)
            }
            .padding(16)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(StrandPalette.surfaceBase)
    }
}
#endif

// MARK: - Steps estimate calibration

/// Small shared formatters for the steps-estimate calibration UI — kept apart from the sheet so the
/// Profile-card summary row and the sheet agree on the confidence wording. Mirrors the Android
/// `StepsCalibrationFormat` object.
enum StepsCalibrationFormat {
    /// A 0–1 confidence as Low / Medium / High — the honest read-out the sheet and the summary row share.
    /// Thirds: < 0.34 Low, < 0.67 Medium, else High. A manual coefficient is confidence 1.0 → "High".
    static func confidenceLabel(_ confidence: Double) -> String {
        switch confidence {
        case ..<0.34: return String(localized: "Low")
        case ..<0.67: return String(localized: "Medium")
        default:      return String(localized: "High")
        }
    }
}

/// One recent day's estimated-vs-phone steps comparison row, for the sheet's accuracy table.
private struct StepsComparisonRow: Identifiable {
    let day: String          // yyyy-MM-dd
    let estimated: Int
    let actual: Int
    var id: String { day }
    /// Signed error of the estimate against the phone count, as a percentage (estimate − actual) / actual.
    var errorPct: Double { actual > 0 ? Double(estimated - actual) / Double(actual) * 100 : 0 }
}

/// WHOOP 4.0 steps-ESTIMATE calibration — honest explainer + current fit + a recent estimated-vs-phone
/// table + a manual coefficient override with a live preview. Presented as a sheet from Settings →
/// Profile → "Steps estimate". Reads the SAME data the engine fits against (the computed `steps_est`
/// series and the phone's `steps`), never recomputing the headline. Mirrors Android `StepsCalibrationScreen`.
// Internal (not file-private) so the Today Steps tile can present the SAME calibration sheet directly
// when it's showing an ESTIMATE for a WHOOP 4.0 user — one shared entry point, no duplicated screen (H6).
struct StepsCalibrationSheet: View {
    let repo: Repository
    let onClose: () -> Void
    @EnvironmentObject var profile: ProfileStore

    /// Recent days that have BOTH an estimate and a real phone step count, newest first — the accuracy table.
    @State private var comparison: [StepsComparisonRow] = []
    /// A representative recent motion volume (median of recent days' motion), used so the manual-coefficient
    /// preview reflects a TYPICAL day. nil until loaded / no recent estimated day with a known motion.
    @State private var sampleMotion: Double?

    /// The draft manual coefficient the slider edits, committed to ProfileStore on release. 0 = auto-fit.
    @State private var draftManual: Double = 0
    @State private var didLoad = false

    /// The strap has banked no motion, as the analysis pass found it.
    ///
    /// Named once because two places depend on it and they must stay exactly complementary: the
    /// no-motion banner appears, and the calibration countdown does NOT. It reads the same persisted
    /// flag as the Today tile's caption (`stepsHasBankedMotion`), so the two surfaces cannot disagree.
    /// The sheet's own `sampleMotion` is not a presence test: it is only measured once a calibration
    /// exists, so a strap that synced weeks of motion but had not been calibrated yet was told that no
    /// motion had arrived (a WHOOP 5.0 tester, 2026-11-08).
    private var strapHasNoMotion: Bool { !profile.stepsHasBankedMotion }

    /// #107: the sheet's guidance depends on the strap family. A WHOOP 4.0 streams motion automatically, so
    /// "let it sync" is right; a 5/MG only streams motion once the experimental deep-data unlock is on, so
    /// the 4.0 advice is futile there and the empty state must say so instead.
    @AppStorage("selectedWhoopModel") private var selectedWhoopModelRaw = WhoopModel.whoop4.rawValue
    @AppStorage(PuffinExperiment.deepDataKey) private var deepDataEnabled = false
    private var is5MG: Bool { selectedWhoopModelRaw == WhoopModel.whoop5mg.rawValue }

    /// The coefficient the slider's max anchors to — generous headroom over whatever the auto-fit found so
    /// a manual nudge in either direction is reachable. Floor keeps the slider usable before any fit.
    private var sliderMax: Double {
        max(profile.stepsCalibrationCoefficient, profile.stepsManualCoefficient, 50) * 2
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            Divider().overlay(StrandPalette.hairline)
            ScrollView {
                VStack(alignment: .leading, spacing: NoopMetrics.sectionSpacing) {
                    explainerCard
                    if strapHasNoMotion { noMotionNote }
                    currentFitCard
                    comparisonCard
                    manualAdjustCard
                }
                .padding(20)
            }
            #if os(iOS)
            // #697/#horizontal-swipe parity, see ScreenScaffold.
            .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
            #endif
            Divider().overlay(StrandPalette.hairline)
            footerBar
        }
        #if os(macOS)
        .frame(width: 560, height: 680)
        #else
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .noopSheetPresentation(largeFirst: true)
        #endif
        .background(StrandPalette.surfaceBase)
        .task { await loadIfNeeded() }
    }

    // MARK: Header / footer

    private var header: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("STEPS ESTIMATE").font(StrandFont.overline)
                    .tracking(StrandFont.overlineTracking)
                    .foregroundStyle(StrandPalette.textTertiary)
                Text("Calibrate your steps").font(StrandFont.rounded(26, weight: .bold))
                    .foregroundStyle(StrandPalette.textPrimary)
                Text(is5MG ? "WHOOP 5.0 / MG · motion → steps" : "WHOOP 4.0 · motion → steps").font(StrandFont.caption)
                    .foregroundStyle(StrandPalette.textSecondary)
            }
            Spacer()
            Button(action: onClose) {
                Image(systemName: "xmark.circle.fill")
                    .font(.system(size: 22))
                    .foregroundStyle(StrandPalette.textTertiary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Close")
        }
        .padding(20)
    }

    private var footerBar: some View {
        HStack {
            Spacer()
            Button(action: onClose) {
                Text("Done").frame(minWidth: 120)
            }
            .buttonStyle(NoopButtonStyle(.primary))
            .keyboardShortcut(.defaultAction)
        }
        .padding(NoopMetrics.space4)
    }

    // MARK: Cards

    /// The honest "it's an estimate, not a step counter" framing — reused verbatim from the engine doc.
    private var explainerCard: some View {
        NoopCard {
            VStack(alignment: .leading, spacing: 10) {
                Label("How this works", systemImage: "figure.walk.motion")
                    .font(StrandFont.headline)
                    .foregroundStyle(StrandPalette.textPrimary)
                Text(is5MG
                     ? String(localized: "NOOP estimates your steps from your WHOOP's stored motion, calibrated to your phone's step count. It's an estimate, not a hardware step counter; normal WHOOP 5/MG history sync supplies the motion data.")
                     : String(localized: "NOOP estimates your steps from your WHOOP's motion, calibrated to your phone's step count. It's an estimate, not a step counter. A WHOOP 4.0 doesn't transmit steps."))
                    .font(StrandFont.subhead)
                    .foregroundStyle(StrandPalette.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Text("On the days your phone also counted steps, NOOP learns how much your motion maps to steps, then applies that to the strap-only days. The more matching days it has, the more it trusts the estimate.")
                    .font(StrandFont.footnote)
                    .foregroundStyle(StrandPalette.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    /// Shown when the strap has banked NO motion yet (sampleMotion is nil) — the real reason a fresh
    /// WHOOP 4.0 shows zero steps (#37 bringiton321). Steps are built from the strap's synced motion
    /// history, so without a backfill there is nothing to estimate from — calibration can't help yet.
    ///
    /// #107: family-aware. A 4.0 streams motion automatically → "let it sync" is right. A 5/MG only streams
    /// motion once the experimental deep-data unlock is ON — so on a 5/MG the honest advice is "turn that on
    /// and reconnect", not "wait for a sync" (which never comes). Imports don't supply strap motion either.
    private var noMotionNote: some View {
        NoopCard(tint: StrandPalette.metricAmber) {
            VStack(alignment: .leading, spacing: 10) {
                Label("No motion synced yet", systemImage: "antenna.radiowaves.left.and.right.slash")
                    .font(StrandFont.headline)
                    .foregroundStyle(StrandPalette.textPrimary)
                Text(noMotionLead)
                    .font(StrandFont.subhead)
                    .foregroundStyle(StrandPalette.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Text(noMotionAction)
                    .font(StrandFont.footnote)
                    .foregroundStyle(StrandPalette.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    /// The "why it's empty" line — a 5/MG needs the deep-data unlock before it streams motion at all.
    private var noMotionLead: String {
        if is5MG {
            return String(localized: "We're not seeing motion from your WHOOP 5.0 / MG yet. Keep NOOP connected and let strap history finish syncing; the experimental R22 flags are not required. Account or Apple Health imports do not contain the raw strap motion this estimate needs.")
        }
        return String(localized: "We're not seeing any motion from your strap yet. Steps are estimated from your WHOOP's banked motion history, so your strap needs to sync that history before NOOP has anything to count.")
    }

    /// The "what to do" line — 5/MG points at the deep-data toggle (unless it's already on, then just sync).
    private var noMotionAction: String {
        if is5MG && !deepDataEnabled {
            return String(localized: "Open NOOP near the strap and let WHOOP 5/MG history finish syncing. The step estimate and calibration fill in once enough stored motion has arrived; the legacy R22 experiment is not required.")
        }
        if is5MG {
            return String(localized: "Deep data is on — open NOOP near your strap and let it sync its motion history (a full first-run sync can take a while). Once a day or two of motion lands, your step estimate and the calibration below fill in.")
        }
        return String(localized: "Open NOOP near your strap and let it catch up (a full history sync can take a while on first run). Once a day or two of motion lands, your step estimate and the calibration below will start to fill in.")
    }

    /// The current calibration read-out: coefficient, sample days, and a Low/Medium/High confidence —
    /// or, if nothing's fit yet and no manual value is set, an honest "what we still need" prompt.
    private var currentFitCard: some View {
        NoopCard(tint: StrandPalette.accent) {
            VStack(alignment: .leading, spacing: 12) {
                Text("Current calibration").strandOverline()
                if profile.stepsCalibrationCoefficient > 0 || profile.stepsManualCoefficient > 0 {
                    let coeff = profile.stepsManualCoefficient > 0
                        ? profile.stepsManualCoefficient : profile.stepsCalibrationCoefficient
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(String(format: "%.1f", locale: .current, coeff))
                            .font(StrandFont.number(30))
                            .foregroundStyle(StrandPalette.accent)
                        Text("steps per motion unit")
                            .font(StrandFont.footnote)
                            .foregroundStyle(StrandPalette.textTertiary)
                    }
                    if profile.stepsManualCoefficient > 0 {
                        statLine(String(localized: "Source"), String(localized: "Manual (you set this by hand)"))
                    } else {
                        statLine(String(localized: "Fitted from"),
                                 profile.stepsCalibrationSampleDays == 1
                                     ? String(localized: "1 day your phone also counted")
                                     : String(localized: "\(profile.stepsCalibrationSampleDays) days your phone also counted"))
                        statLine(String(localized: "Confidence"), "\(StepsCalibrationFormat.confidenceLabel(profile.stepsCalibrationConfidence)) · \(UnitFormatter.percent(profile.stepsCalibrationConfidence * 100))")
                    }
                } else {
                    Text("Not calibrated yet")
                        .font(StrandFont.bodyNumber)
                        .foregroundStyle(StrandPalette.textPrimary)
                    // Only ask for phone-step days when phone-step days are what is actually missing.
                    //
                    // A step estimate is `motion * coefficient` (`StepsEstimateEngine.estimate`) and a
                    // calibration point is the ratio `steps / motion`, so BOTH halves are required. With no
                    // banked strap motion neither the estimate nor the fit can move however many days the
                    // phone counts. The countdown below then names the half the user already has and hides
                    // the half they do not — a field report asked whether entering Apple Health steps by
                    // hand would start the calibration, which is exactly the conclusion it invites.
                    //
                    // The no-motion banner at the top of this sheet already explains the real blocker, so
                    // the honest move is to stop competing with it rather than to add more copy.
                    if !strapHasNoMotion {
                    // #589: a concrete countdown instead of a vague "a few days". Headline comes straight
                    // from the engine's needsMoreDays state so the wording matches the Today steps tile.
                    // #693: drive `have` off `profile.stepsCalibrationSampleDays` — the value the engine
                    // persists for the not-yet-calibrated case (IntelligenceEngine.swift sets it to the
                    // usable-day `have`, the SAME source the Today tile reads). `usableMatchedDays` can't be
                    // used here: `loadIfNeeded` early-returns before computing it when coeff == 0 (no fit
                    // yet), so it would always read 0 and the card was stuck on "Need 3 more days".
                    Text(StepsEstimateEngine.CalibrationStatus
                        .needsMoreDays(have: profile.stepsCalibrationSampleDays,
                                       need: StepsEstimateEngine.minCalibrationDays)
                        .headline)
                        .font(StrandFont.bodyNumber)
                        .foregroundStyle(StrandPalette.accent)
                    Text("These are the days where your phone also counted steps, so NOOP can learn how your motion maps to steps. Or set the coefficient manually below.")
                        .font(StrandFont.footnote)
                        .foregroundStyle(StrandPalette.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        }
    }

    /// The accuracy table: recent days that have BOTH an estimate and a phone count, side by side, so the
    /// user can SEE how close the estimate runs. Empty until enough both-have days exist.
    private var comparisonCard: some View {
        NoopCard {
            VStack(alignment: .leading, spacing: 12) {
                Text("Estimated vs your phone").strandOverline()
                if comparison.isEmpty {
                    Text("No days yet where both NOOP and your phone counted steps. Once your phone logs a few days alongside the strap, they'll appear here so you can see how close the estimate is.")
                        .font(StrandFont.footnote)
                        .foregroundStyle(StrandPalette.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    // Column header.
                    HStack {
                        Text("Day").font(StrandFont.caption).foregroundStyle(StrandPalette.textTertiary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        Text("Est.").font(StrandFont.caption).foregroundStyle(StrandPalette.textTertiary)
                            .frame(width: 64, alignment: .trailing)
                        Text("Phone").font(StrandFont.caption).foregroundStyle(StrandPalette.textTertiary)
                            .frame(width: 64, alignment: .trailing)
                        Text("Δ").font(StrandFont.caption).foregroundStyle(StrandPalette.textTertiary)
                            .frame(width: 52, alignment: .trailing)
                    }
                    ForEach(comparison) { row in
                        HStack {
                            Text(Self.shortDay(row.day))
                                .font(StrandFont.footnote).foregroundStyle(StrandPalette.textSecondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            Text(Self.grouped(row.estimated))
                                .font(StrandFont.captionNumber).foregroundStyle(StrandPalette.textPrimary)
                                .frame(width: 64, alignment: .trailing)
                            Text(Self.grouped(row.actual))
                                .font(StrandFont.captionNumber).foregroundStyle(StrandPalette.textPrimary)
                                .frame(width: 64, alignment: .trailing)
                            Text(verbatim: UnitFormatter.signedPercent(row.errorPct))
                                .font(StrandFont.captionNumber)
                                .foregroundStyle(abs(row.errorPct) <= 15
                                                 ? StrandPalette.metricCyan : StrandPalette.statusWarningForeground)
                                .frame(width: 52, alignment: .trailing)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel("\(Self.shortDay(row.day)): estimated \(row.estimated) steps, phone \(row.actual) steps, \(Int(row.errorPct.rounded())) percent difference")
                    }
                    Text("These days are excluded from the estimate (your phone's real count is shown instead). They're here only so you can judge the estimate's accuracy.")
                        .settingsCaption()
                        .padding(.top, 2)
                }
            }
        }
    }

    /// Manual override: a slider bound to a draft, committed on release, with a live preview of what a
    /// typical recent day would estimate at the chosen coefficient. 0 returns to auto-fit.
    private var manualAdjustCard: some View {
        NoopCard {
            VStack(alignment: .leading, spacing: 12) {
                Text("Adjust manually").strandOverline()
                Text("Override the automatic fit with your own steps-per-motion value. Useful if your phone has no step history to learn from, or the estimate runs consistently high or low. Set it back to auto by dragging to the far left.")
                    .font(StrandFont.footnote)
                    .foregroundStyle(StrandPalette.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)

                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(draftManual > 0 ? String(format: "%.1f", locale: .current, draftManual) : String(localized: "Auto"))
                        .font(StrandFont.number(24))
                        .foregroundStyle(draftManual > 0 ? StrandPalette.accent : StrandPalette.textSecondary)
                    Text(draftManual > 0 ? "steps / motion unit" : "fit from your phone")
                        .font(StrandFont.footnote)
                        .foregroundStyle(StrandPalette.textTertiary)
                    Spacer()
                }

                Slider(value: $draftManual, in: 0...sliderMax, step: 0.5) {
                    Text("Manual steps coefficient")
                } minimumValueLabel: {
                    Text("Auto").font(StrandFont.caption).foregroundStyle(StrandPalette.textTertiary)
                } maximumValueLabel: {
                    Text("High").font(StrandFont.caption).foregroundStyle(StrandPalette.textTertiary)
                } onEditingChanged: { editing in
                    // Commit on release — snap a tiny drag back to 0 (auto) so "auto" is reachable.
                    if !editing { profile.stepsManualCoefficient = draftManual < 0.5 ? 0 : draftManual }
                }
                .appleInspiredTint("settings.controls")
                .accessibilityValue(draftManual > 0
                                    ? "\(UnitFormatter.localizedMark(String(format: "%.1f", draftManual))) steps per motion unit"
                                    : "Automatic")

                // Live preview: a typical recent day re-estimated at the draft coefficient.
                if let motion = sampleMotion {
                    let effective = draftManual > 0 ? draftManual : profile.stepsCalibrationCoefficient
                    if effective > 0 {
                        let preview = Int((motion * effective).rounded())
                        statLine(String(localized: "A typical recent day"),
                                 draftManual > 0
                                     ? String(localized: "≈ \(Self.grouped(preview)) steps at this setting")
                                     : String(localized: "≈ \(Self.grouped(preview)) steps (auto)"))
                    }
                }
                if draftManual > 0 {
                    Text("Takes effect on the next analytics pass (after the next sync).")
                        .settingsCaption()
                }
            }
        }
    }

    /// A small "label … value" line shared by the fit + preview cards.
    private func statLine(_ label: String, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Text(label).font(StrandFont.footnote).foregroundStyle(StrandPalette.textTertiary)
            Spacer(minLength: 12)
            Text(value).font(StrandFont.footnote).foregroundStyle(StrandPalette.textSecondary)
                .multilineTextAlignment(.trailing)
        }
    }

    // MARK: Data

    /// Build the comparison table + a typical-day motion, once. The engine stores `steps_est` ONLY for
    /// strap-only days (a phone-covered day uses the phone's real count), so an estimate and a phone count
    /// never co-exist in storage. To still SHOW "how close the estimate is", we reconstruct what the
    /// estimate WOULD have been on recent phone-covered days: read each day's motion volume the same way
    /// the engine does (gravity over [localMidnight, +24h)) and run the public `StepsEstimateEngine` with
    /// the live calibration. This reuses the engine, never invents a number, and needs no extra storage.
    private func loadIfNeeded() async {
        guard !didLoad else { return }
        didLoad = true
        draftManual = profile.stepsManualCoefficient

        // Effective calibration in force right now: a manual override wins, else the persisted auto-fit.
        let coeff = profile.stepsManualCoefficient > 0
            ? profile.stepsManualCoefficient : profile.stepsCalibrationCoefficient

        // Phone reference steps from Apple Health daily rows (steps > 0 only), newest first.
        let appleRows = await repo.appleDailyRows()
        let phoneDays = appleRows
            .compactMap { row -> (day: String, steps: Int)? in
                guard let s = row.steps, s > 0 else { return nil }
                return (row.day, s)
            }
            .sorted { $0.day > $1.day }

        // Reconstruct the estimate for the most recent phone-covered days, motion-by-motion.
        guard coeff > 0 else { return }
        let cal = StepsEstimateEngine.Calibration(coefficient: coeff,
                                                  sampleDays: profile.stepsCalibrationSampleDays,
                                                  confidence: profile.stepsCalibrationConfidence,
                                                  manual: profile.stepsManualCoefficient > 0)
        let dayParser = DateFormatter(); dayParser.locale = Locale(identifier: "en_US_POSIX"); dayParser.dateFormat = "yyyy-MM-dd"
        let calendar = Calendar.current
        var rows: [StepsComparisonRow] = []
        var motions: [Double] = []
        for entry in phoneDays.prefix(10) {           // scan a few extra to fill 7 after motion gaps
            guard let dayDate = dayParser.date(from: entry.day) else { continue }
            let mid = Int(calendar.startOfDay(for: dayDate).timeIntervalSince1970)
            // #1643: the UNION, not `repo.deviceId` alone — a re-added strap leaves motion under both the
            // active id and the canonical one, and reading either by itself makes this screen disagree
            // with the estimator it is supposed to be reconstructing.
            let grav = await repo.gravitySamplesUnion(from: mid, to: mid + 86_400 - 1)
            let motion = StepsEstimateEngine.dayMotionIntensity(grav)
            guard motion > 0, let est = StepsEstimateEngine.estimate(motion: motion, calibration: cal) else { continue }
            motions.append(motion)
            rows.append(StepsComparisonRow(day: entry.day, estimated: est, actual: entry.steps))
            if rows.count >= 7 { break }
        }
        comparison = rows
        // #693: the "Need N more days…" countdown is now driven by `profile.stepsCalibrationSampleDays`
        // (the engine-persisted usable-day count, read directly in the card) — NOT a local match count
        // computed here. This scan reaches here ONLY when coeff > 0 (already calibrated), so a local count
        // would never reflect the not-yet-calibrated state the countdown describes. The rows still feed the
        // accuracy table (`comparison`) above.

        // Typical recent day's motion for the live preview = median of the motions we just measured.
        if !motions.isEmpty {
            let s = motions.sorted()
            sampleMotion = s[s.count / 2]
        }
    }

    // MARK: Formatting

    private static let groupedFormatter: NumberFormatter = {
        let f = NumberFormatter(); f.numberStyle = .decimal; return f
    }()
    private static func grouped(_ n: Int) -> String { groupedFormatter.string(from: NSNumber(value: n)) ?? "\(n)" }
    private static let shortDayFormatter: DateFormatter = {
        let f = DateFormatter(); f.dateFormat = "EEE d MMM"; return f
    }()
    /// "yyyy-MM-dd" → "EEE d MMM" for the table's day column.
    private static func shortDay(_ key: String) -> String {
        guard let d = StoreReader.localDay(fromKey: key) else { return key }
        return shortDayFormatter.string(from: d)
    }
}

private struct TrainingEquipmentSettingsView: View {
    @State private var selected = TrainingPreferences.usualEquipment
    @State private var places = EquipmentProfiles.decode(UserDefaults.standard.string(forKey: EquipmentProfiles.settingsKey))
    private var today: String { TrainingBlockState.dayKey(Date()) }

    private func savePlaces() { UserDefaults.standard.set(places.encode(), forKey: EquipmentProfiles.settingsKey) }

    var body: some View {
        List {
            // Q73: today's other place, for one day, and the saved places, without typing.
            Section {
                Picker(EquipmentPlaceText.todayTitle, selection: Binding(
                    get: { places.override(on: today) },
                    set: { place in places.todayPlace = place; places.todayDay = place == nil ? nil : today; savePlaces() })) {
                    Text(EquipmentPlaceText.usual).tag(EquipmentProfiles.Place?.none)
                    ForEach(EquipmentProfiles.Place.allCases.filter { places.equipment($0) != nil }, id: \.self) {
                        Text(EquipmentPlaceText.name($0)).tag(EquipmentProfiles.Place?.some($0))
                    }
                }
            }
            Section {
                ForEach(EquipmentProfiles.Place.allCases, id: \.self) { place in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(EquipmentPlaceText.name(place))
                            Text(places.equipment(place).map { "\($0.count)" } ?? EquipmentPlaceText.nothingSaved)
                                .font(StrandFont.caption).foregroundStyle(StrandPalette.textSecondary)
                        }
                        Spacer()
                        Button(EquipmentPlaceText.saveHere) { places.saved[place.rawValue] = selected.sorted(); savePlaces() }
                            .buttonStyle(.borderless)
                        if let set = places.equipment(place) {
                            Button(EquipmentPlaceText.use) { selected = set; TrainingPreferences.setEquipment(set) }
                                .buttonStyle(.borderless)
                        }
                    }
                }
            } header: { Text(EquipmentPlaceText.placesTitle) } footer: { Text(EquipmentPlaceText.note) }
            Section {
                ForEach(TrainingPreferences.knownEquipment, id: \.self) { equipment in
                    Toggle(TrainingDisplayNames.equipment(equipment), isOn: Binding(
                        get: { selected.contains(equipment) },
                        set: { enabled in
                            if enabled { selected.insert(equipment) } else { selected.remove(equipment) }
                            TrainingPreferences.setEquipment(selected)
                        }))
                }
            } footer: {
                Text("Choose the equipment you can use. The exercise library can then show matching exercises. If nothing is selected, every exercise remains available.")
            }
        }
        .forgeListBackground()
        .navigationTitle(Text("Available equipment"))
    }
}

// MARK: - Preview

#if DEBUG
#Preview("Settings") {
    let model = AppModel()
    model.live.bonded = true
    model.live.connected = true
    model.live.batteryPct = 64
    return SettingsView()
        .environmentObject(model)
        .environmentObject(model.liveHR)
        .environmentObject(model.live)
        .environmentObject(model.profile)
        // iPhone-width (402pt) so the narrow Backup row stays in the preview's blast radius —
        // at 720 the three-up button row had slack and the truncation regression slipped through. (#188)
        .frame(width: 402, height: 900)
        .background(StrandPalette.surfaceBase)
        .preferredColorScheme(.dark)
}
#endif
