package com.noop.ui.forge

import com.noop.core.StudioText
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.noop.ingest.WhoopCsvExporter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.ui.watchActive
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.runtime.CompositionLocalProvider
import com.noop.ui.LightTokens
import com.noop.ui.DarkTokens
import com.noop.ui.PaletteTokens
import com.noop.ui.HostedPalette
import com.noop.ui.LocalHostedChrome
import com.noop.ui.HostedChrome
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeviceHub
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Help
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Battery5Bar
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noop.BuildConfig
import com.noop.BuildIdentity
import com.noop.R
import android.widget.Toast
import androidx.lifecycle.viewmodel.compose.viewModel
import com.noop.analytics.ClockFormatPreference
import com.noop.analytics.DayCycleMode
import com.noop.analytics.SkinTempDisplay
import com.noop.ble.PuffinExperiment
import com.noop.core.CoreShadow
import com.noop.push.SelfHostedPushScreen
import com.noop.ui.AppViewModel
import com.noop.ui.CardAppearance
import com.noop.ui.BackupSyncScreen
import com.noop.ui.ClassicSettingsCard
import com.noop.ui.CoachSettingsScreen
import com.noop.ui.CoachViewModel
import com.noop.ui.DataSourcesScreen
import com.noop.ui.HealthConnectWeightSync
import com.noop.ui.HowNoopWorksScreen
import com.noop.ui.HrvWindow
import com.noop.ui.NoopLimitationsScreen
import com.noop.ui.NotificationsSettingsScreen
import com.noop.ui.Palette
import com.noop.ui.ScoringGuideScreen
import com.noop.ui.SettingsScreen
import com.noop.ui.StepsCalibrationScreen
import com.noop.ui.TemperatureUnit
import com.noop.ui.GroundTruthCollectorScreen
import com.noop.ui.TestCentreScreen
import com.noop.ui.TestCentreSection
import com.noop.ui.WhatsNewSheet
import com.noop.ui.WhoopModelComparisonScreen
import com.noop.ui.setAppIcon
import com.noop.ui.waistCmStep
import com.noop.ui.waistInchesStep
import com.noop.ui.AppLanguage
import com.noop.ui.AppLanguagePrefs
import com.noop.ui.AppearanceMode
import com.noop.ui.AppearancePrefs
import com.noop.ui.ClockPrefs
import com.noop.ui.EffortScale
import com.noop.ui.NoopPrefs
import com.noop.ui.ProfileStore
import com.noop.ui.UnitFormatter
import com.noop.ui.UnitPrefs
import com.noop.ui.UnitSystem
import com.noop.update.UpdateCheck
import com.noop.update.UpdateWatch
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val ISSUES_URL = "https://github.com/DX23876/noop_forge/issues"

/**
 * The Forge Settings pages, as the iOS hub lists them (`SettingsPage`): title, subtitle and icon. [hosted] marks the
 * pages that are a classic screen of their own, as iOS marks `isStandaloneScreen` (Strap hosts the classic Strap
 * card, which keeps its Bluetooth controls in one place).
 */
enum class ForgeSettingsPage(val titleRes: Int, val subtitleRes: Int, val icon: ImageVector, val hosted: Boolean = false) {
    Roadmap(R.string.project_page_title, R.string.fsp6_sub_roadmap, Icons.Rounded.Map),
    Profile(R.string.l10n_settings_screen_profile_ff4fc027, R.string.forge_settings_profile_subtitle, Icons.Rounded.AccountCircle),
    Goals(R.string.forge_goals_more_title, R.string.forge_sg_goals_subtitle, Icons.Rounded.TrackChanges),
    Strap(R.string.l10n_settings_screen_strap_02b88eeb, R.string.fsp6_sub_strap, Icons.Rounded.SettingsInputAntenna),
    BatteryRecording(R.string.forge_settings_battery, R.string.fsp6_sub_battery, Icons.Rounded.Battery5Bar),
    StrapActions(R.string.forge_settings_actions, R.string.fsp6_sub_actions, Icons.Rounded.TouchApp),
    Training(R.string.forge_training, R.string.forge_st_subtitle, Icons.Rounded.FitnessCenter),
    Sleep(R.string.nav_sleep, R.string.sleep_settings_detail, Icons.Rounded.Bedtime),
    Nutrition(R.string.explore_category_nutrition, R.string.nutrition_settings_detail, Icons.Rounded.Restaurant),
    TodayTrends(R.string.forge_settings_today_trends, R.string.fsp6_sub_today, Icons.Rounded.Dashboard),
    Coach(R.string.forge_settings_coach, R.string.fsp6_sub_coach, Icons.Rounded.AutoAwesome, hosted = true),
    Notifications(R.string.nav_notifications, R.string.fsp6_alerts_subtitle, Icons.Rounded.NotificationsActive),
    WristAlerts(R.string.l10n_notifications_settings_screen_wrist_alerts_75581d51, R.string.fsp6_wrist_subtitle, Icons.Rounded.Vibration),
    QuietHours(R.string.l10n_notifications_settings_screen_quiet_hours_706b24d0, R.string.quiet_subtitle, Icons.Rounded.Bedtime),
    LanguageUnits(R.string.forge_settings_language_units, R.string.fsp6_sub_language, Icons.Rounded.Language),
    Appearance(R.string.l10n_settings_screen_appearance_41def7a0, R.string.fsp6_sub_appearance, Icons.Rounded.Contrast),
    Calculations(R.string.forge_settings_calculations, R.string.forge_settings_calculations_subtitle, Icons.Rounded.Functions),
    DataBackup(R.string.forge_settings_data_backup, R.string.fsp6_sub_data, Icons.Rounded.Storage),
    Help(R.string.forge_settings_help, R.string.forge_settings_help_subtitle, Icons.AutoMirrored.Rounded.Help),
    Lab(R.string.forge_settings_lab, R.string.forge_settings_lab_subtitle, Icons.Rounded.Science),
    About(R.string.l10n_settings_screen_about_6b21fb79, R.string.forge_settings_about_subtitle, Icons.Rounded.Info),
}

/**
 * The hub's groups in iOS order (`SettingsHubLayout`). Siri has no Android counterpart, so its row is left out;
 * Today & Trends carries only its cards.
 */
internal val HUB_GROUPS = listOf(
    // Its own card above everything else, with no heading: the quickest reach in Settings, as on iOS.
    0 to listOf(ForgeSettingsPage.Roadmap),
    R.string.forge_settings_group_you to listOf(ForgeSettingsPage.Profile, ForgeSettingsPage.Goals),
    R.string.forge_settings_group_strap to listOf(ForgeSettingsPage.Strap, ForgeSettingsPage.BatteryRecording,
                                                  ForgeSettingsPage.StrapActions),
    R.string.forge_settings_group_training to listOf(ForgeSettingsPage.Training, ForgeSettingsPage.Sleep, ForgeSettingsPage.Nutrition, ForgeSettingsPage.TodayTrends, ForgeSettingsPage.Coach),
    R.string.forge_settings_group_notifications_alerts to listOf(ForgeSettingsPage.Notifications, ForgeSettingsPage.WristAlerts,
                                                                 ForgeSettingsPage.QuietHours),
    R.string.forge_settings_group_display to listOf(ForgeSettingsPage.LanguageUnits, ForgeSettingsPage.Appearance),
    R.string.forge_settings_group_data to listOf(ForgeSettingsPage.Calculations, ForgeSettingsPage.DataBackup),
    R.string.forge_settings_group_help to listOf(ForgeSettingsPage.Help, ForgeSettingsPage.Lab, ForgeSettingsPage.About),
)

/**
 * The screens a page opens one level further down. [cards] hosts those cards of the classic Settings under a Forge
 * title; [closes] marks the classic screens that draw their own close button and fill the page.
 */
enum class ForgeSettingsSub(val titleRes: Int, val cards: Set<ClassicSettingsCard>? = null, val closes: Boolean = false) {
    Alarms(R.string.nav_alarms),
    NapDetection(R.string.l10n_automations_screen_nap_detection_ca2dedf5),
    FoodData(R.string.food_data_title),
    FoodSetup(R.string.food_setup_again),
    FoodReminders(R.string.food_reminder_channel),
    DietPlanner(R.string.diet_plan_your_diet),
    EnergyOverview(R.string.forge_energy_title),
    StepsCalibration(R.string.l10n_settings_screen_steps_estimate_ce7a604d, closes = true),
    StrapConnection(R.string.fsw8_strap_conn_title),
    HeartRateSharing(R.string.fsp2_hrs_title),
    Devices(R.string.nav_devices),
    /** How the strap is doing and the one thing to do about it (iOS `StrapHealthView`). */
    StrapHealth(R.string.forge_strap_health),
    /** Power meter, foot pod, cadence sensor, treadmill and smart trainer beside the strap. */
    TrainingSensors(R.string.forge_ts_title),
    SensorTest(R.string.forge_ts_test),
    DevicesSources(R.string.forge_set_devices_sources),
    FusedRecord(R.string.fsp2_values_title),
    Charge(R.string.l10n_settings_screen_charge_d4e1aee4, cards = setOf(ClassicSettingsCard.Charge)),
    BackupSync(R.string.l10n_settings_screen_automatic_backups_8a772f3c),
    DataSources(R.string.nav_data_sources),
    AppleHealth(R.string.nav_apple_health),
    SelfHostedPush(R.string.nav_self_hosted_push),
    Storage(R.string.fsp5_storage_title),
    YourData(R.string.forge_your_data),
    /** How much Forge may say on its own (plan "lebendig"), from the Notifications page. */
    ConversationDial(R.string.conv_dial_title),
    /** What Forge learned from the wearer's answers (plan "lebendig"), beside Your data. */
    Learned(R.string.learned_title),
    HowNoopWorks(R.string.l10n_settings_screen_how_noop_works_3396b27a, closes = true),
    ScoringGuide(R.string.l10n_settings_screen_how_your_scores_work_21a0e2be, closes = true),
    HowScores(R.string.forge_set_how_scores),
    HowItWorks(R.string.forge_help_title),
    ModelComparison(R.string.l10n_settings_screen_whoop_4_0_vs_5_0_2babb05a, closes = true),
    Limitations(R.string.nav_noop_limitations),
    TestCentre(R.string.nav_test_centre),
    // Settings parity, wave 3: the pages the Test Centre index opens, and the classic screen (reached from All settings).
    TestCentreModes(R.string.l10n_test_centre_screen_test_modes_e21f1d3c),
    TestCentreCollector(R.string.fsw3_collector),
    TestCentreProtocol(R.string.raw_diag_title),
    TestCentreDiagnostics(R.string.l10n_test_centre_screen_diagnostic_tools_04ba4d3f),
    TestCentreExport(R.string.forge_roadmap_report),
    TestCentreExperimental(R.string.l10n_test_centre_screen_experimental_algorithms_e09581e2),
    HealthWellness(R.string.l10n_settings_screen_health_wellness_93475778, cards = setOf(ClassicSettingsCard.HealthWellness)),
    Advanced(R.string.l10n_settings_screen_advanced_4d064726, cards = setOf(ClassicSettingsCard.Advanced)),
    WhatsNew(R.string.l10n_settings_screen_what_s_new_4d8dc5fe, closes = true),
    Acknowledgements(R.string.forge_provider_acknowledgements),
    /** "How accurate is Forge?" (wave 2), beside the acknowledgements in About. */
    Accuracy(R.string.w2_accuracy_title),
    ExerciseMedia(R.string.forge_st_manage_media),
    HrZones(R.string.fsp1_hz_title),
    Equipment(R.string.fsp1_equipment_title),
    WarmupSteps(R.string.strength_warmup_steps),
    RestTimer(R.string.strength_rest_timer),
    OwnedWeights(R.string.strength_owned_weights),
    ProjectRoadmap(R.string.forge_roadmap_title),
    ProjectProblems(R.string.project_card_problems_title),
    ProjectWishes(R.string.project_card_wishes_title),
    RawDonation(R.string.donation_title, closes = false),
    // Settings parity, package 3: the screens the Strap Actions, Notifications and Wrist Alerts pages open one level down.
    WristAlerts(R.string.fsp3_wrist_apps, closes = false),
    Rhythm(R.string.forge_more_heart_rhythm),
    /** The intervals.icu lane (docs/fork/intervals-icu/PLAN.md), from the intervals.icu card in Data sources. */
    IntervalsICU(R.string.icu_title),
}

/** One step of the Settings stack: a hub page or a screen below it. */
private sealed interface Route {
    data class Page(val page: ForgeSettingsPage) : Route
    data class Sub(val sub: ForgeSettingsSub) : Route
}

/** The stack as one saveable string, so a rotation or a process restart keeps the open page. */
private fun List<Route>.encode(): String = joinToString(",") {
    when (it) {
        is Route.Page -> "p:${it.page.name}"
        is Route.Sub -> "s:${it.sub.name}"
    }
}

private fun decodeRoutes(raw: String): List<Route> = raw.split(",").mapNotNull { part ->
    val name = part.substringAfter(":")
    when (part.substringBefore(":")) {
        "p" -> ForgeSettingsPage.entries.firstOrNull { it.name == name }?.let { Route.Page(it) }
        "s" -> ForgeSettingsSub.entries.firstOrNull { it.name == name }?.let { Route.Sub(it) }
        else -> null
    }
}

/**
 * What a page is about under the menu-colour rule ([MenuTopic]), the same topic iOS's `SettingsPage.menuTopic` names:
 * the page's colour wherever no other row of the same menu already carries it.
 */
internal val ForgeSettingsPage.menuTopic: MenuTopic
    get() = when (this) {
        ForgeSettingsPage.Roadmap, ForgeSettingsPage.Goals -> MenuTopic.goals
        ForgeSettingsPage.Profile -> MenuTopic.body
        ForgeSettingsPage.Strap, ForgeSettingsPage.StrapActions, ForgeSettingsPage.WristAlerts,
        ForgeSettingsPage.LanguageUnits, ForgeSettingsPage.Appearance -> MenuTopic.device
        ForgeSettingsPage.BatteryRecording, ForgeSettingsPage.Nutrition -> MenuTopic.food
        ForgeSettingsPage.Training -> MenuTopic.training
        ForgeSettingsPage.Coach, ForgeSettingsPage.Calculations, ForgeSettingsPage.Lab -> MenuTopic.coach
        ForgeSettingsPage.QuietHours, ForgeSettingsPage.Sleep -> MenuTopic.sleep
        ForgeSettingsPage.DataBackup -> MenuTopic.water
        ForgeSettingsPage.Help, ForgeSettingsPage.About -> MenuTopic.journal
        ForgeSettingsPage.TodayTrends, ForgeSettingsPage.Notifications -> MenuTopic.neutral
    }

/** A page's colour: its topic's hue, on the search results and on the page's own head. */
@Composable
internal fun ForgeSettingsPage.tint(): Color = menuTopic.color()

@Composable
internal fun ForgeColor.resolve(): Color = Color(if (Forge.colors.dark) dark else light)

/**
 * Fork (DX23876), Android plan E-3 (D15 lists settings in the first testing build): Forge Settings as the iOS
 * hub has them, groups of pages with an icon tile, title and subtitle, each opening its own page. The native pages
 * read and write the same stores the classic Settings use (`ProfileStore`, `AppLanguagePrefs`, `ClockPrefs`,
 * `NoopPrefs`, `UnitPrefs`, `AppearancePrefs`, `PuffinExperiment`, `UpdateWatch`) and the same view-model calls, so
 * the two never disagree. The pages iOS keeps as screens of their own host the classic Android screens, and the
 * last row hosts the whole classic Settings, so no Android setting is out of reach from here.
 */
@Composable
fun ForgeSettings(viewModel: AppViewModel, onClose: () -> Unit, initialPage: ForgeSettingsPage? = null,
                  onSearch: (() -> Unit)? = null, initialSub: ForgeSettingsSub? = null,
                  notificationTarget: NotificationTarget? = null) {
    // The one search over the foot of the index, wherever Settings opens from: the caller's own, else the app's
    // search (More, with its field focused), closing Settings first, as iOS's hub always offers it.
    val appSearch = rememberOpenSearch()
    val hubSearch: (() -> Unit)? = onSearch ?: appSearch?.let { open -> { onClose(); open() } }
    // Opened on one page (More's profile row, as iOS opens `SettingsView(initialPage: .profile)`), Back from it closes.
    // A help topic's "Show me" opens a subpage the same way (Backup & Sync, Data Sources).
    val opened: Route? = initialSub?.let { Route.Sub(it) } ?: initialPage?.let { Route.Page(it) }
    var stackRaw by rememberSaveable { mutableStateOf(opened?.let { listOf(it).encode() } ?: "") }
    val stack = decodeRoutes(stackRaw)
    // Each page on the stack keeps its own saved state, its scroll position above all, while a page above it is
    // shown, so Back returns to where the wearer left it, as a navigation stack does. A popped page's state goes.
    val pageStates = rememberSaveableStateHolder()
    fun push(route: Route) { stackRaw = (stack + route).encode() }
    fun pop() {
        if (opened != null && stack.size == 1) onClose()
        else { pageStates.removeState(stack.encode()); stackRaw = stack.dropLast(1).encode() }
    }
    BackHandler(enabled = stack.isNotEmpty()) { pop() }
    ForgeSceneBackdrop(if (ForgeDesign.preview) ForgeBackdrop.Canvas else ForgeBackdrop.Sky) {
        AnimatedContent(
            targetState = stack,
            transitionSpec = {
                // A push slides in from the end, back slides out to it, as a navigation stack does.
                val forward = targetState.size > initialState.size
                (slideInHorizontally { w -> if (forward) w else -w / 3 } + fadeIn()) togetherWith
                    (slideOutHorizontally { w -> if (forward) -w / 3 else w } + fadeOut())
            },
        ) { shown ->
            pageStates.SaveableStateProvider(shown.encode()) {
            when (val top = shown.lastOrNull()) {
                null -> if (ForgeDesign.preview) NewDesignHub(viewModel, onClose, onOpen = { push(Route.Page(it)) },
                                                         onSub = { push(Route.Sub(it)) }, onSearch = hubSearch)
                        else Hub(onClose, onOpen = { push(Route.Page(it)) })
                is Route.Page ->
                    if (top.page.hosted) HostedPage(top.page, viewModel, onBack = ::pop)
                    else Page(top.page, viewModel, onBack = ::pop, onOpen = { push(Route.Sub(it)) },
                              onOpenPage = { push(Route.Page(it)) },
                              notificationTarget = notificationTarget.takeIf { shown.size == 1 },
                              fromStrapActions = shown.getOrNull(shown.lastIndex - 1) == Route.Page(ForgeSettingsPage.StrapActions))
                is Route.Sub -> SubScreen(top.sub, viewModel, onBack = ::pop, onOpen = { push(Route.Sub(it)) },
                                          onOpenPage = { push(Route.Page(it)) })
            }
            }
        }
    }
}

@Composable
private fun Hub(onClose: () -> Unit, onOpen: (ForgeSettingsPage) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ForgeBackground.load(context) }
    SettingsColumn {
        Row(Modifier.fillMaxWidth().padding(top = ForgeMetrics.space2), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.l10n_settings_screen_settings_c7f73bb5), style = Forge.type.title1,
                 color = Forge.sceneInk.text, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, stringResource(R.string.forge_cancel), tint = Forge.sceneInk.text)
            }
        }
        // A testing build from two weeks on says it may be out of date (`StaleBuildNote`).
        StaleBuildNote { onOpen(ForgeSettingsPage.About) }
        HUB_GROUPS.forEach { (titleRes, pages) ->
            if (titleRes != 0) SectionHeader(stringResource(titleRes))
            ForgeCard(Modifier.fillMaxWidth(), radius = ForgeMetrics.groupedRadius, contentPadding = 0.dp) {
                pages.forEachIndexed { i, p ->
                    HubRow(p.icon, p.tint(), stringResource(p.titleRes), stringResource(p.subtitleRes)) { onOpen(p) }
                    if (i < pages.lastIndex) HubDivider(MenuRowLabelInset)
                }
            }
        }
    }
}

/**
 * The Forge Settings index, in the same order as iOS: search, profile and strap, then the page categories.
 */
@Composable
private fun NewDesignHub(viewModel: AppViewModel, onClose: () -> Unit, onOpen: (ForgeSettingsPage) -> Unit,
                         onSub: (ForgeSettingsSub) -> Unit, onSearch: (() -> Unit)?) {
    val context = LocalContext.current
    val colors = Forge.colors
    LaunchedEffect(Unit) { ForgeBackground.load(context) }
    val coachOn = com.noop.ui.BottomBarStyleStore.coachEnabled
    // With a Health Connect watch as the active device there is no strap: its row and actions stay out, as iOS
    // `StrapOnly` keeps them out for the Apple Watch.
    val strapless = viewModel.watchActive()
    val labelInset = MenuRowLabelInset
    @Composable
    fun group(title: Int, rows: List<@Composable () -> Unit>) {
        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
            SettingsGroupHeader(stringResource(title))
            SettingsGroupSurface(contentPadding = 0.dp) {
                rows.forEachIndexed { i, row -> row(); if (i < rows.lastIndex) HubDivider(labelInset) }
            }
        }
    }
    // A page's row: its name and, in grey under it, what the page holds (iOS `pageRow` over `SettingsPage.subtitle`).
    // Its symbol is the page's topic colour (ForgeMenuHues), or [hue] where another row of this index already
    // carries that colour.
    fun page(p: ForgeSettingsPage, title: Int? = null, value: String? = null, hue: MenuHue? = null): @Composable () -> Unit = {
        HubRow(p.icon, hue?.symbol() ?: p.menuTopic.symbol(), stringResource(title ?: p.titleRes),
               stringResource(p.subtitleRes), value) { onOpen(p) }
    }
    SettingsColumn {
        PageTitle(stringResource(R.string.l10n_settings_screen_settings_c7f73bb5), onClose)
        if (onSearch != null) {
            val shape = RoundedCornerShape(ForgeMetrics.groupedRadius)
            Row(Modifier.fillMaxWidth().heightIn(min = ForgeTokens.NoopMetrics.controlHeight.dp)
                    .background(colors.surface, shape).border(ForgeMetrics.hairline, colors.divider, shape)
                    .clickable(role = Role.Button, onClick = onSearch).padding(horizontal = ForgeMetrics.space4),
                horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.textSecondary,
                     modifier = Modifier.size(ForgeMetrics.space5))
                Text(stringResource(R.string.forge_hub_search), style = Forge.type.body, color = colors.textSecondary)
            }
        }
        StaleBuildNote { onOpen(ForgeSettingsPage.About) }
        SettingsGroupSurface(contentPadding = 0.dp) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { onOpen(ForgeSettingsPage.Profile) }
                    .padding(horizontal = ForgeMetrics.space4, vertical = ForgeMetrics.space2),
                horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space3), verticalAlignment = Alignment.CenterVertically) {
                com.noop.ui.ProfileAvatar(size = SettingsGlyphSize, contentDescription = null)
                Column(Modifier.weight(1f)) {
                    Text(com.noop.ui.ProfileStore.from(androidx.compose.ui.platform.LocalContext.current).name
                             .ifBlank { stringResource(R.string.forge_set_your_profile) },
                         style = Forge.type.body.copy(fontWeight = FontWeight.Medium), color = colors.text)
                    Text(stringResource(ForgeSettingsPage.Profile.subtitleRes), style = Forge.type.subhead,
                         color = colors.textSecondary, maxLines = 2)
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = colors.textTertiary, modifier = Modifier.size(18.dp))
            }
            if (!strapless) {
                HubDivider(labelInset)
                StrapHubRow(viewModel) { onOpen(ForgeSettingsPage.Strap) }
            }
        }
        group(R.string.forge_hub_plan_coach, listOf(
            page(ForgeSettingsPage.Training),
            page(ForgeSettingsPage.Sleep),
            page(ForgeSettingsPage.Nutrition),
            page(ForgeSettingsPage.Coach, value = stringResource(if (coachOn) R.string.forge_hub_on else R.string.forge_hub_off))))
        group(if (strapless) R.string.watch_settings_devices else R.string.forge_set_strap_devices, listOfNotNull(
            // As iOS's hub: Battery & Recording sits on the Strap page, not in this group.
            if (strapless) null else page(ForgeSettingsPage.StrapActions),
            { HubRow(Icons.Rounded.DeviceHub, MenuTopic.water.symbol(), stringResource(R.string.forge_set_devices_sources),
                     StudioText.t("Devices, imports and where steps come from")) { onSub(ForgeSettingsSub.DevicesSources) } }))
        val language = AppLanguagePrefs.selected(context)
        group(R.string.forge_hub_look_language, listOf(
            // device blue is the strap actions' above
            page(ForgeSettingsPage.Appearance, value = stringResource(ForgeColorProfile.current.settingsLabelRes), hue = MenuHue.cyan),
            // no topic of its own; the free hue
            page(ForgeSettingsPage.TodayTrends, hue = MenuHue.green),
            page(ForgeSettingsPage.LanguageUnits, value = language.autonym.takeUnless { language == AppLanguage.SYSTEM }, hue = MenuHue.gray),
        ))
        group(R.string.forge_settings_group_notifications_alerts, listOf(
            // alerts in red, as the page has always been marked
            page(ForgeSettingsPage.Notifications, hue = MenuHue.red),
            // device blue is taken; the alert is felt on the wrist
            page(ForgeSettingsPage.WristAlerts, hue = MenuHue.pink),
            page(ForgeSettingsPage.QuietHours)))
        // As iOS's hub: data and calculations only; how the scores work sits under Help ("How your scores work").
        // Sixteen rows and thirteen hues: Data & backup repeats Devices & sources' water, Lab repeats Coach and About
        // repeats the strap actions' blue, each the same meaning in another group.
        group(R.string.forge_hub_data_calc, listOf(page(ForgeSettingsPage.DataBackup),
            // coach purple is the Coach row's
            page(ForgeSettingsPage.Calculations, hue = MenuHue.mint)))
        group(R.string.forge_hub_help_more, listOf(page(ForgeSettingsPage.Help), page(ForgeSettingsPage.Roadmap),
            page(ForgeSettingsPage.Lab),
            // journal brown is Help's, one row above
            page(ForgeSettingsPage.About, hue = MenuHue.blue)))
    }
}

/** The strap's row at the head of the index: a battery ring and its state at the end, as iOS's `ForgeStrapRow`. */
@Composable
private fun StrapHubRow(viewModel: AppViewModel, onClick: () -> Unit) {
    val colors = Forge.colors
    // The one strap battery status the battery page and the strap settings show (iOS `ForgeStrapRow` over
    // `StrapBatteryStatusReader`): a level from an earlier link carries its stamp and a quieter ring.
    val status = rememberStrapBatteryStatus(viewModel)
    // "Not connected" is an answer, not the first picture: with the core loaded, no status yet is still being read.
    val loading = status == null && com.noop.core.SwiftCore.available
    val state = status?.summary ?: stringResource(R.string.forge_strap_disconnected)
    val fraction = status?.takeIf { it.active }?.percent?.let { (it / 100.0).coerceIn(0.0, 1.0).toFloat() }
    val ringAlpha = if (status?.isLive == true) 1f else 0.4f
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ForgeMetrics.space4, vertical = ForgeMetrics.space2),
        horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space3), verticalAlignment = Alignment.CenterVertically) {
        // The battery ring while a level is known; with none (nothing connected) the empty ring said nothing, so the
        // row carries the strap's own symbol on its device tile instead, as every menu row (ForgeMenuIcon).
        if (fraction == null) {
            ForgeMenuIcon(ForgeSettingsPage.Strap.icon, MenuTopic.device.color(), SettingsGlyphSize)
        } else Box(Modifier.size(SettingsGlyphSize).drawBehind {
            val w = ForgeMetrics.space1.toPx()
            val inset = w / 2
            val size = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            drawArc(colors.inset, 0f, 360f, false, topLeft, size, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
            drawArc(colors.charge.copy(alpha = ringAlpha), -90f, 360f * fraction, false, topLeft, size,
                style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        })
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.l10n_settings_screen_strap_02b88eeb),
                 style = Forge.type.body.copy(fontWeight = FontWeight.Medium), color = colors.text)
            if (loading) ForgeLinesLoading(lines = 1, modifier = Modifier.padding(vertical = ForgeMetrics.space1))
            else Text(state, style = Forge.type.subhead, color = colors.textSecondary)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = colors.textTertiary, modifier = Modifier.size(18.dp))
    }
}

/** A page title with its back arrow, as the pages and the hosted screens open, and the page's [picture] at its end. */
@Composable
internal fun PageTitle(title: String?, onBack: () -> Unit,
                       picture: PagePicture? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = ForgeMetrics.space2), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.forge_settings_back),
                 tint = Forge.sceneInk.text)
        }
        if (title != null) {
            // Two lines before an ellipsis: German page names ("Hinweise und Erinnerungen") outgrow one.
            Text(title, style = Forge.type.title1, color = Forge.sceneInk.text,
                 maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (trailing != null) trailing()
        if (picture != null) ForgeCoachPicture(picture.main, picture.accent, picture.tint, Modifier.size(CoachPictureSize.medium))
    }
}

@Composable
private fun Page(page: ForgeSettingsPage, viewModel: AppViewModel, onBack: () -> Unit, onOpen: (ForgeSettingsSub) -> Unit,
                 onOpenPage: (ForgeSettingsPage) -> Unit, fromStrapActions: Boolean,
                 notificationTarget: NotificationTarget?) {
    val context = LocalContext.current
    val profile = remember { ProfileStore.from(context) }
    // The stores are plain preferences; one counter re-reads them after a change, as the classic screen does.
    var revision by remember { mutableIntStateOf(0) }
    fun change(block: () -> Unit) { block(); revision++ }
    // Outside the revision key, so a change made while editing the profile keeps the page in edit mode.
    var profileEditing by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    SettingsColumn(scroll) {
        PageTitle(stringResource(page.titleRes), onBack)
        // The Forge pages begin with their controls, as on iPhone.
        if (!ForgeDesign.preview && page != ForgeSettingsPage.Profile && page != ForgeSettingsPage.Strap) SettingsPageHead(page)
        key(revision) {
            when (page) {
                ForgeSettingsPage.Roadmap -> ProjectHubSection(
                    onRoadmap = { onOpen(ForgeSettingsSub.ProjectRoadmap) },
                    onProblems = { onOpen(ForgeSettingsSub.ProjectProblems) },
                    onWishes = { onOpen(ForgeSettingsSub.ProjectWishes) },
                    onDonation = { onOpen(ForgeSettingsSub.RawDonation) },
                )
                ForgeSettingsPage.Profile -> ProfileSection(profile, viewModel, ::change, onOpen, profileEditing) { profileEditing = it }
                ForgeSettingsPage.Goals -> GoalsSettingsSection(viewModel, scroll, notificationTarget)
                ForgeSettingsPage.Strap -> StrapSettingsPage(viewModel, onOpenPage, onOpen)
                ForgeSettingsPage.BatteryRecording -> BatteryRecordingSettings(viewModel)
                ForgeSettingsPage.StrapActions -> StrapActionsSection(viewModel, onOpen, onOpenPage)
                ForgeSettingsPage.Notifications -> NotificationsSection(viewModel, onOpen, onOpenPage)
                ForgeSettingsPage.Sleep -> {
                    SleepAlertsCard(viewModel) { onOpen(ForgeSettingsSub.Alarms) }
                    com.noop.ui.NapDetectionCard(viewModel)
                }
                ForgeSettingsPage.Nutrition -> NutritionSettingsCards(scroll, onOpen)
                ForgeSettingsPage.QuietHours -> QuietHoursSection()
                ForgeSettingsPage.WristAlerts -> WristAlertsSection(viewModel, onOpen, onOpenPage)
                ForgeSettingsPage.Training -> {
                    TrainingSettingsSection(viewModel, scroll, notificationTarget, fromStrapActions,
                                            onOpenMedia = { onOpen(ForgeSettingsSub.ExerciseMedia) },
                                            onOpenEquipment = { onOpen(ForgeSettingsSub.Equipment) }, onOpenStrength = onOpen,
                                            onOpenDonation = { onOpen(ForgeSettingsSub.RawDonation) })
                }
                ForgeSettingsPage.LanguageUnits -> LanguageUnitsSection(context, ::change)
                ForgeSettingsPage.Appearance -> AppearanceSection(::change)
                // The dashboard styles were the Today screens under the old design; with no way back to it
                // they would only offer a Today nobody reaches. The Mac still has them, where there is no
                // new design (iOS `todayLayoutCard`, macOS only since the same day).
                ForgeSettingsPage.TodayTrends -> TodayCardsSection(::change)
                ForgeSettingsPage.Calculations -> CalculationsSection(viewModel, ::change, onOpen)
                ForgeSettingsPage.DataBackup -> DataBackupSection(viewModel, onOpen)
                ForgeSettingsPage.Help -> HelpSection(viewModel, onOpen)
                ForgeSettingsPage.Lab -> LabSection(viewModel, onOpen)
                ForgeSettingsPage.About -> AboutSection(onOpen)
                else -> Unit
            }
        }
    }
}

/** A classic screen under a Forge back bar. Screens that carry their own title get the bar without one. */
@Composable
internal fun Hosted(title: String?, onBack: () -> Unit, head: ForgeSettingsPage? = null, picture: PagePicture? = null,
                    content: @Composable () -> Unit) {
    // Every Settings page has one look, as on iOS: the classic screen takes the Forge colours (no beige canvas),
    // draws nothing behind itself so the backdrop runs through, and puts the Forge title at the top of its own
    // scroll instead of under a fixed bar.
    val colors = Forge.colors
    val ink = Forge.sceneInk
    val tokens = remember(colors) { hostedTokens(colors) }
    val chrome = remember(title, onBack, ink, head, picture) {
        HostedChrome(
            horizontalPadding = ForgeMetrics.screenPadding, maxContentWidth = ForgeMetrics.maxContentWidth,
            rowSpacing = ForgeMetrics.gap, cardRadius = ForgeMetrics.groupedRadius,
        ) { pageTitle, subtitle, trailing ->
            Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space1)) {
                // The page's picture at the end of its title row, after any action, as iOS's scaffold draws it.
                val end: (@Composable () -> Unit)? = if (picture == null) trailing else {
                    {
                        trailing?.invoke()
                        ForgeCoachPicture(picture.main, picture.accent, picture.tint, Modifier.size(CoachPictureSize.medium))
                    }
                }
                PageTitle(title ?: pageTitle, onBack, trailing = end)
                // A Settings page says what it is for in its head, which replaces the classic subtitle.
                if (head != null) {
                    SettingsPageHead(head)
                } else if (subtitle != null) {
                    Text(subtitle, style = Forge.type.subhead, color = ink.secondary,
                         modifier = Modifier.padding(horizontal = ForgeMetrics.space1))
                }
            }
        }
    }
    HostedPalette(tokens, colors.dark) {
        CompositionLocalProvider(LocalHostedChrome provides chrome) {
            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) { content() }
        }
    }
}

/**
 * A classic screen drawn in the Forge colours on its own, outside any Forge page: the terms gate and the onboarding
 * run before the Forge shell exists, and without this they showed ryanbr's warm-paper palette (2026-11-14, the owner:
 * that beige must not appear any more).
 */
@Composable
fun ForgeHostedClassic(content: @Composable () -> Unit) {
    ForgeTheme {
        val colors = Forge.colors
        val tokens = remember(colors) { hostedTokens(colors) }
        HostedPalette(tokens, colors.dark) { content() }
    }
}

/**
 * The classic palette as iOS colours it, for a classic screen in the Settings: the Forge surfaces, text and accent,
 * Effort and Rest in the colours of their rings, and every other token (Charge, status, sleep stages, zones) from
 * the iOS palette of the same name, so a page reads like its iOS twin. Tokens iOS has no twin for keep the classic
 * value.
 */
internal fun hostedTokens(c: ForgeColors): PaletteTokens {
    fun ios(color: ForgeColor) = Color(if (c.dark) color.dark else color.light)
    with(ForgeTokens.StrandPalette) {
        return (if (c.dark) DarkTokens else LightTokens).copy(
            surfaceBase = c.canvas,
            surfaceRaised = c.surface,
            surfaceOverlay = c.surfaceTop,
            surfaceInset = c.inset,
            hairline = c.divider,
            hairlineStrong = c.border,
            textPrimary = c.text,
            textSecondary = c.textSecondary,
            textTertiary = c.textTertiary,
            accent = c.accent,
            recovery000 = ios(recovery000),
            recovery030 = ios(recovery030),
            recovery055 = ios(recovery055),
            recovery078 = ios(recovery078),
            recovery100 = ios(recovery100),
            strain000 = ios(strain000),
            strain033 = ios(strain033),
            strain066 = ios(strain066),
            strain100 = ios(strain100),
            sleepAwake = ios(sleepAwake),
            sleepLight = ios(sleepLight),
            sleepDeep = ios(sleepDeep),
            sleepREM = ios(sleepREM),
            zone1 = ios(zone1),
            zone2 = ios(zone2),
            zone3 = ios(zone3),
            zone4 = ios(zone4),
            zone5 = ios(zone5),
            statusPositive = ios(statusPositive),
            statusWarning = ios(statusWarning),
            statusWarningForeground = ios(statusWarningForeground),
            statusCritical = ios(statusCritical),
            metricCyan = ios(metricCyan),
            metricPurple = ios(metricPurple),
            metricAmber = ios(metricAmber),
            metricRose = ios(metricRose),
            chargeColor = ios(chargeColor),
            chargeDeep = ios(chargeDeep),
            chargeBright = ios(chargeBright),
            effortColor = c.effort,
            effortDeep = c.effort,
            effortBright = c.effort,
            restColor = c.rest,
            restDeep = c.rest,
            restBright = c.rest,
            restGlow = c.rest,
            stressColor = ios(stressColor),
            stressDeep = ios(stressDeep),
            stressBright = ios(stressBright),
            scenicCenter = ios(scenicCenter),
            scenicEdge = ios(scenicEdge),
            scenicStar = ios(scenicStar),
            cardFillTop = ios(cardFillTop),
            cardFillBottom = ios(cardFillBottom),
            gold = ios(gold),
            goldLight = ios(goldLight),
            goldDeep = ios(goldDeep),
            goldDeepText = ios(goldDeepText),
            signalYellow = ios(signalYellow),
            titaniumTop = ios(titaniumTop),
            titaniumMid = ios(titaniumMid),
            titaniumLow = ios(titaniumLow),
            titaniumDeep = ios(titaniumDeep),
            tipCore = ios(tipCore),
            heroFill = c.heroFill,
            heroBorder = c.heroBorder,
            chargeGlow = ios(chargeColor), effortGlow = c.effort, stressGlow = ios(stressColor),
            accentHover = c.accent, accentMuted = c.accent.copy(alpha = 0.16f), focusRing = c.accent,
        )
    }
}

@Composable
private fun HostedPage(page: ForgeSettingsPage, viewModel: AppViewModel, onBack: () -> Unit) {
    when (page) {
        ForgeSettingsPage.Coach -> CoachSettingsPages(stringResource(page.titleRes), onBack, headPage = page)
        else -> Unit
    }
}

@Composable
private fun SubScreen(sub: ForgeSettingsSub, viewModel: AppViewModel, onBack: () -> Unit, onOpen: (ForgeSettingsSub) -> Unit,
                      onOpenPage: (ForgeSettingsPage) -> Unit = {}) {
    val context = LocalContext.current
    when (sub) {
        ForgeSettingsSub.Alarms -> Hosted(stringResource(sub.titleRes), onBack) { com.noop.ui.SmartAlarmScreen(viewModel) }
        ForgeSettingsSub.NapDetection -> SettingsColumn {
            PageTitle(stringResource(sub.titleRes), onBack)
            com.noop.ui.NapDetectionCard(viewModel)
        }
        ForgeSettingsSub.FoodData -> ForgeFoodDataPage(onBack)
        ForgeSettingsSub.FoodReminders -> {
            val scroll = rememberScrollState()
            SettingsColumn(scroll) {
                PageTitle(stringResource(ForgeSettingsPage.Nutrition.titleRes), onBack)
                NutritionSettingsCards(scroll, onOpen, showNotifications = true)
            }
        }
        ForgeSettingsSub.FoodSetup -> ForgeFoodSetupPage { markFoodSetupDone(context); onBack() }
        ForgeSettingsSub.DietPlanner -> DietPlannerSettings(onBack)
        ForgeSettingsSub.EnergyOverview -> ForgeEnergyOverview(onBack)
        ForgeSettingsSub.StepsCalibration -> Hosted(stringResource(sub.titleRes), onBack) {
            val profile = remember { ProfileStore.from(context) }
            var revision by remember { mutableIntStateOf(0) }
            key(revision) {
                StepsCalibrationScreen(vm = viewModel, profile = profile, onProfileChanged = { revision++ }, onClose = onBack)
            }
        }
        ForgeSettingsSub.StrapConnection -> SettingsColumn {
            PageTitle(stringResource(sub.titleRes), onBack)
            SettingsPageHead(ForgeSettingsPage.Strap)
            StrapConnectionSettings(viewModel, onOpen)
        }
        ForgeSettingsSub.HeartRateSharing -> SettingsColumn {
            PageTitle(stringResource(sub.titleRes), onBack)
            HeartRateSharingSettings(viewModel)
        }
        ForgeSettingsSub.Devices -> DevicesSettingsPage(viewModel, onBack, stringResource(sub.titleRes),
            onStrapHealth = { onOpen(ForgeSettingsSub.StrapHealth) }) { onOpen(ForgeSettingsSub.TrainingSensors) }
        ForgeSettingsSub.StrapHealth -> StrapHealthSettingsPage(viewModel, stringResource(sub.titleRes), onBack) {
            onOpen(ForgeSettingsSub.Devices)
        }
        ForgeSettingsSub.TrainingSensors -> TrainingSensorsPage(stringResource(sub.titleRes), onBack) { onOpen(ForgeSettingsSub.SensorTest) }
        ForgeSettingsSub.SensorTest -> SensorTestPage(stringResource(sub.titleRes), onBack)
        ForgeSettingsSub.DevicesSources -> SettingsColumn {
            PageTitle(stringResource(sub.titleRes), onBack)
            DevicesSourcesSettings(viewModel.watchActive(), onOpen, viewModel::pickWearable)
        }
        ForgeSettingsSub.FusedRecord -> ValuesBySourcePage(viewModel, onBack, stringResource(sub.titleRes))
        ForgeSettingsSub.HowNoopWorks -> Hosted(stringResource(sub.titleRes), onBack) { HowNoopWorksScreen(onClose = onBack) }
        ForgeSettingsSub.ScoringGuide -> Hosted(stringResource(sub.titleRes), onBack) { ScoringGuideScreen(onClose = onBack) }
        ForgeSettingsSub.HowScores -> HowScoresPage(viewModel, onBack, stringResource(sub.titleRes))
        ForgeSettingsSub.HowItWorks -> ForgeHelpPage(stringResource(sub.titleRes), onBack)
        ForgeSettingsSub.ModelComparison -> Hosted(stringResource(sub.titleRes), onBack) { WhoopModelComparisonScreen(onClose = onBack) }
        ForgeSettingsSub.WhatsNew -> Hosted(stringResource(sub.titleRes), onBack) { WhatsNewSheet(onClose = onBack) }
        ForgeSettingsSub.BackupSync -> BackupSyncSettingsPage(viewModel, onBack)
        ForgeSettingsSub.DataSources -> Hosted(stringResource(sub.titleRes), onBack) {
            DataSourcesScreen(viewModel, onOpenIntervalsICU = { onOpen(ForgeSettingsSub.IntervalsICU) })
        }
        ForgeSettingsSub.IntervalsICU -> ForgeIntervalsICUPage(onBack)
        ForgeSettingsSub.AppleHealth -> Hosted(stringResource(sub.titleRes), onBack) { com.noop.ui.AppleHealthScreen(viewModel) }
        ForgeSettingsSub.SelfHostedPush -> Hosted(stringResource(sub.titleRes), onBack) { SelfHostedPushScreen() }
        ForgeSettingsSub.Limitations -> LimitationsSettingsPage(stringResource(sub.titleRes), onBack)
        ForgeSettingsSub.TestCentre -> TestCentreSettingsPage(viewModel, stringResource(sub.titleRes), onBack, onOpen)
        ForgeSettingsSub.TestCentreModes, ForgeSettingsSub.TestCentreProtocol, ForgeSettingsSub.TestCentreDiagnostics,
        ForgeSettingsSub.TestCentreExport, ForgeSettingsSub.TestCentreExperimental ->
            Hosted(stringResource(sub.titleRes), onBack) {
                TestCentreScreen(viewModel, section = when (sub) {
                    ForgeSettingsSub.TestCentreModes -> TestCentreSection.Modes
                    ForgeSettingsSub.TestCentreProtocol -> TestCentreSection.Protocol
                    ForgeSettingsSub.TestCentreDiagnostics -> TestCentreSection.Diagnostics
                    ForgeSettingsSub.TestCentreExport -> TestCentreSection.Export
                    else -> TestCentreSection.Experimental
                })
            }
        ForgeSettingsSub.TestCentreCollector -> Hosted(stringResource(sub.titleRes), onBack) { GroundTruthCollectorScreen(viewModel) }
        ForgeSettingsSub.Acknowledgements -> AcknowledgementsPage(onBack)
        ForgeSettingsSub.Accuracy -> ForgeAccuracyPage(onBack)
        ForgeSettingsSub.ExerciseMedia -> ForgeExerciseMediaSettings(onBack)
        ForgeSettingsSub.HrZones -> HrZonesSettingsPage(onBack)
        ForgeSettingsSub.Equipment -> EquipmentSettingsPage(onBack)
        ForgeSettingsSub.WarmupSteps -> WarmupStepsSettingsPage(stringResource(sub.titleRes), onBack)
        ForgeSettingsSub.RestTimer -> RestRulesSettingsPage(stringResource(sub.titleRes), onBack)
        ForgeSettingsSub.OwnedWeights -> OwnedWeightsSettingsPage(stringResource(sub.titleRes), onBack)
        ForgeSettingsSub.Storage -> StorageSettingsPage(onBack)
        ForgeSettingsSub.YourData -> YourDataPage(onBack, onOpen, onOpenPage)
        ForgeSettingsSub.ConversationDial -> ForgeConversationDialPage(onBack)
        ForgeSettingsSub.Learned -> ForgeLearnedPage(onBack)
        ForgeSettingsSub.ProjectRoadmap -> SettingsColumn {
            PageTitle(stringResource(R.string.forge_roadmap_title), onBack)
            RoadmapPlanSection()
        }
        ForgeSettingsSub.ProjectProblems -> SettingsColumn {
            PageTitle(stringResource(R.string.project_card_problems_title), onBack)
            ProblemsSection(
                onOpenTestCentre = { onOpen(ForgeSettingsSub.TestCentre) },
                onOpenTracker = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ISSUES_URL))) },
                viewModel = viewModel,
            )
        }
        ForgeSettingsSub.ProjectWishes -> SettingsColumn {
            PageTitle(stringResource(R.string.project_card_wishes_title), onBack)
            WishesSection()
        }
        ForgeSettingsSub.RawDonation -> SettingsColumn {
            PageTitle(stringResource(R.string.donation_title), onBack)
            RawDonationSection()
        }
        ForgeSettingsSub.WristAlerts -> Hosted(stringResource(sub.titleRes), onBack) { NotificationsSettingsScreen(viewModel) }
        ForgeSettingsSub.Rhythm -> Hosted(stringResource(sub.titleRes), onBack) { com.noop.ui.RhythmRoute(viewModel) }
        ForgeSettingsSub.Charge, ForgeSettingsSub.HealthWellness, ForgeSettingsSub.Advanced ->
            Hosted(stringResource(sub.titleRes), onBack) {
                SettingsScreen(viewModel, onOpenSelfHostedPush = { onOpen(ForgeSettingsSub.SelfHostedPush) },
                               cards = sub.cards.orEmpty())
            }
    }
}
