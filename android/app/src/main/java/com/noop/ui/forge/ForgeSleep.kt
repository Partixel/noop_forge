package com.noop.ui.forge

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import com.noop.analytics.ClockFormat
import com.noop.analytics.StagePercentages
import com.noop.ui.ClockPrefs
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.noop.ui.SleepLayoutPrefs
import com.noop.ui.SleepSection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.runtime.collectAsState
import com.noop.R
import com.noop.ui.PendingNapReviews
import com.noop.core.CoreRead
import androidx.compose.runtime.produceState
import com.noop.core.CoreGoals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** A night reduced to what the Sleep screen states: minutes per stage, time in bed and asleep. */
data class SleepSummary(val inBedMin: Int, val asleepMin: Int, val minutesByStage: Map<String, Int>) {
    val restorativeMin: Int get() = (minutesByStage["deep"] ?: 0) + (minutesByStage["rem"] ?: 0)

    companion object {
        /** The stages a night is summed over, as the core names them. */
        val stages = listOf("wake", "light", "deep", "rem")

        /** The order the lanes are drawn in, as on iOS (`stageTimelineRow`): awake, REM, light, deep. */
        val laneOrder = listOf("wake", "rem", "light", "deep")

        fun of(night: CoreRead.Night): SleepSummary {
            // The core's stage totals, as iOS states them: time in bed is the stages' sum, which carries the
            // wake gap between the blocks of a split night as awake (`SleepNight.main`, #2930) and leaves out
            // only what lies outside the night's own fragments.
            night.minutes?.let { m ->
                val byStage = stages.associateWith { (m[it] ?: 0.0).roundToInt() }
                val total = m.values.sum()
                if (total > 0) {
                    return SleepSummary(total.roundToInt(), (total - (m["wake"] ?: 0.0)).roundToInt(), byStage)
                }
            }
            val byStage = stages.associateWith { stage ->
                (night.stages.filter { it.stage == stage }.sumOf { it.end - it.start } / 60).toInt()
            }
            val inBed = ((night.endTs - night.startTs) / 60).toInt()
            val staged = byStage.values.sum()
            // Without stages the whole stretch counts as asleep; with them, everything but wake.
            val asleep = if (staged == 0) inBed else staged - (byStage["wake"] ?: 0)
            return SleepSummary(inBed, asleep, byStage)
        }
    }
}

/**
 * A time of day as the wearer's Clock setting asks (`ClockPrefs`: system, 12 or 24 hours, the iOS twin), with
 * the locale still deciding the order and the AM/PM wording (`ClockFormat.hourMinuteTemplate`).
 */
@Composable
internal fun rememberClockFormatter(): DateTimeFormatter {
    val is24 = ClockPrefs.uses24Hour(LocalContext.current)
    val locale = Locale.getDefault()
    return remember(is24, locale) {
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, ClockFormat.hourMinuteTemplate(is24)), locale)
    }
}

private data class SleepModel(val nights: List<CoreRead.Night>, val restByDay: Map<String, Double>,
                              val days: List<com.noop.data.DailyMetric> = emptyList(),
                              val today: com.noop.core.CoreTodaySnapshot.Snapshot? = null)

/**
 * Fork (DX23876), Android plan E-3: the Sleep screen on the shared core. The night's Rest as a large ring, when
 * sleep started and ended, then the stage breakdown with each stage on its own lane across the night.
 */
@Composable
fun ForgeSleepScreen(padding: PaddingValues, width: ForgeWidth, viewModel: com.noop.ui.AppViewModel) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    // Each of the three below opens on what Sleep showed last (`ForgeTabCache`) and reads again behind it.
    var model by remember { mutableStateOf(ForgeTabCache.get<SleepModel>("sleep.model")) }
    var index by rememberSaveable { mutableIntStateOf(-1) }   // -1: the latest night
    // One data revision for the nights and the Night detail tiles below, so a sync refreshes both together
    // instead of the tiles moving to the new night while the ring and stages still show the old one: Room's
    // recent days (the tiles' fallback and every Room write) and the core's own revision (its passes and lanes).
    val recentDays by viewModel.recentDays.collectAsState()
    val coreRevision = rememberDataKey("sleep", "daily", "series")
    LaunchedEffect(recentDays, coreRevision) {
        model = ForgeTabCache.put("sleep.model", withContext(Dispatchers.IO) {
            CoreRead.open(context)
            val now = Instant.now().epochSecond
            val from = LocalDate.now().minusDays(61).toString()
            // Asked for together: each read waits its turn on the core's store.
            kotlinx.coroutines.coroutineScope {
                val nights = async { CoreRead.nights(now - 60L * 86_400, now) }
                val rest = async { CoreRead.series(CoreRead.Metric.Rest, from, LocalDate.now().toString()) }
                // The merged daily rows, as iOS's `repo.days`, for the typical stages and the asleep-duration trend.
                val days = async {
                    com.noop.core.CoreDailyRows.rows(LocalDate.now().minusDays(400).toString(),
                                                     LocalDate.now().toString(), "core").orEmpty()
                }
                val today = async { com.noop.core.CoreTodaySnapshot.read(context) }
                SleepModel(nights.await(), rest.await().associate { it.day to it.value }, days.await(), today.await())
            }
        })
    }
    var customizing by remember { mutableStateOf(false) }
    var alarmSettings by remember { mutableStateOf(false) }
    var alarms by remember { mutableStateOf(false) }
    // The jet-lag plan (wave 2), from "All in Sleep" as on iOS.
    var jetLag by remember { mutableStateOf(false) }
    // The undo offer and the last refusal, held HERE rather than on a night's page: deleting a night takes
    // its page out of the pager, and with it any state that lived there, so the strip that offers to put
    // the night back was never shown at all.
    val changes = remember { SleepChangeHost() }
    // The night whose times the shipped page is correcting; the new design keeps its own.
    var shippedEditing by remember { mutableStateOf<CoreRead.Night?>(null) }
    // The retired layout's own editing state. The scope is the SCREEN's, never the dialog's block: saving
    // closes that block, and a scope that leaves the composition takes the unfinished write with it.
    val shippedScope = androidx.compose.runtime.rememberCoroutineScope()
    val shippedExperiment = remember(context) { com.noop.ble.PuffinExperiment.from(context) }
    var shippedProblem by remember { mutableStateOf<String?>(null) }
    // The summary tiles open the Rest page and the night's sleep over time, as iOS's tiles push `rest` and the metric.
    var restPage by remember { mutableStateOf(false) }
    // The debt card opens its own page: the running estimate over a chosen span (iOS `ForgeSleepDebtView`).
    var debtPage by remember { mutableStateOf(false) }
    var restValue by remember { mutableStateOf<Double?>(null) }
    var restDay by remember { mutableStateOf<String?>(null) }
    var durationPage by remember { mutableStateOf<CoreRead.Metric?>(null) }
    val v5 by viewModel.v5Signals.collectAsState()
    // The Night detail tiles' model, built as the former Android Sleep screen built it (`fallbackSleepModel`
    // over the daily rows, the export-verbatim sleep figures and the merged sessions with their naps).
    val tiles by androidx.compose.runtime.produceState(ForgeTabCache.get<com.noop.ui.SleepModel>("sleep.tiles"), recentDays, coreRevision) {
        value = ForgeTabCache.put("sleep.tiles", withContext(Dispatchers.IO) {
            // The daily rows come from the shared core (the merged rows iOS's `repo.days` reads); Room's recent days
            // stand in only when the core is not open.
            val coreDays = com.noop.core.CoreDailyRows.rows(LocalDate.now().minusDays(com.noop.data.WhoopRepository.RECENT_DAYS_CAP.toLong()).toString(),
                                                            LocalDate.now().toString(), viewModel.activeStrapId)
            runCatching { nightDetailModel(viewModel, coreDays?.takeIf { it.isNotEmpty() } ?: recentDays) }.getOrNull()
        })
    }
    // The stored Rest traits (AI-35): the need every new-design sleep card names and each night's regularity.
    val traits by androidx.compose.runtime.produceState(
        ForgeTabCache.get<com.noop.analytics.RestTraitLookup>("sleep.traits") ?: com.noop.analytics.RestTraitLookup.EMPTY, recentDays, coreRevision) {
        value = withContext(Dispatchers.IO) {
            runCatching { viewModel.repo.restTraits(viewModel.activeStrapId) }.getOrDefault(com.noop.analytics.RestTraitLookup.EMPTY)
        }.also { ForgeTabCache.put("sleep.traits", it) }
    }
    val need = traits.needHoursFor(LocalDate.now().toString()) * 60
    // The need an import brought for a night wins for that night, as iOS's `ForgeNightNeed.needMin`.
    val importedNeed by produceCachedState<Map<String, Double>>("sleep.importedNeed.${viewModel.activeStrapId}", emptyMap(),
                                                                recentDays, coreRevision) {
        withContext(Dispatchers.IO) {
            runCatching {
                viewModel.repo.resolvedSeries("sleep_need_min", "my-whoop", "0000-00-00", "9999-99-99",
                                              strapDeviceId = viewModel.activeStrapId).points.associate { it.day to it.value }
            }.getOrDefault(emptyMap())
        }
    }
    fun needOf(day: String): Double = importedNeed[day]?.takeIf { it > 0 } ?: (traits.needHoursFor(day) * 60)
    var layoutRevision by remember { mutableIntStateOf(0) }
    val sections = remember(layoutRevision) {
        SleepLayoutDefaults.visible(SleepLayoutPrefs.orderRaw(context), SleepLayoutPrefs.hiddenRaw(context))
    }
    ForgeJetLagOverlay(jetLag) { jetLag = false }
    if (alarmSettings) {
        ForgeOverlayPage(onDismiss = { alarmSettings = false }) {
            ForgeSettings(viewModel, onClose = { alarmSettings = false }, initialSub = ForgeSettingsSub.Alarms)
        }
    }
    if (alarms) {
        ForgeOverlayPage(onDismiss = { alarms = false }) {
            ForgeSettings(viewModel, onClose = { alarms = false }, initialPage = ForgeSettingsPage.Sleep)
        }
    }
    if (debtPage) ForgeOverlayPage(onDismiss = { debtPage = false }) {
        ForgeSceneBackdrop(ForgeBackdrop.Sky) {
            androidx.activity.compose.BackHandler { debtPage = false }
            ForgeSleepDebtPage(onBack = { debtPage = false })
        }
    }
    if (restPage) ForgeOverlayPage(onDismiss = { restPage = false }) {
        ForgeSceneBackdrop(ForgeBackdrop.Sky) {
            androidx.activity.compose.BackHandler { restPage = false }
            // An earlier night opens its own day; the page of the newest one describes last night.
            val back = { restPage = false }
            ForgeScoreDayHost(com.noop.core.CoreScoreDay.Kind.Rest, viewModel, onBack = back, day = restDay) {
                if (restDay != null) ForgeScoreToday(com.noop.core.CoreScoreDay.Kind.Rest, viewModel, back)
                else ForgeRestPage(viewModel, restValue, onBack = back,
                                   onHistory = { restPage = false; durationPage = CoreRead.Metric.Rest })
            }
        }
    }
    ForgeMetricDetail(durationPage, viewModel) { durationPage = null }
    if (customizing) {
        ForgeOverlayPage(onDismiss = { customizing = false }) {
            ForgeSleepCustomization { saved -> customizing = false; if (saved) layoutRevision++ }
        }
    }
    val nights = model?.nights.orEmpty()
    val i = if (index < 0 || index >= nights.size) nights.lastIndex else index
    val night = nights.getOrNull(i)
    val wakeDay = night?.let { Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate() }
    // Key the result by its wake date so a late read cannot paint a previous night on this page.
    val datedRest by androidx.compose.runtime.produceState<Pair<String, Double>?>(null, wakeDay, model) {
        value = null
        val day = wakeDay?.toString() ?: return@produceState
        val loaded = model ?: return@produceState
        if (loaded.today?.restDay == day) return@produceState
        val snapshot = withContext(Dispatchers.IO) { com.noop.core.CoreTodaySnapshot.read(context, day) }
        if (snapshot?.restDay == day) value = snapshot.rest?.let { day to it }
    }
    val now = java.time.ZonedDateTime.now(zone)
    val isLastNight = night?.let { com.noop.ui.isLastNight(it.endTs, now) } == true
    LaunchedEffect(SleepArrival.windDown) {
        if (SleepArrival.windDown) {
            alarms = true
            SleepArrival.finishWindDown()
        }
    }
    val sleepSettingsShortcuts: @Composable () -> Unit = {
        SettingsCard(null, null) {
            LinkRow(stringResource(R.string.l10n_automations_screen_nap_detection_ca2dedf5), null,
                    trailingIcon = Icons.Rounded.OpenInNew) { alarms = true }
            RowDivider()
            LinkRow(stringResource(R.string.forge_sl_smart_alarm), null,
                    trailingIcon = Icons.Rounded.OpenInNew) { alarmSettings = true }
        }
    }
    val notificationsCard: @Composable () -> Unit = {
        SettingsCard(null, null) {
            LinkRow(stringResource(R.string.nav_sleep), stringResource(R.string.sleep_settings_detail)) { alarms = true }
        }
    }
    // The heading sits on the night band; everything below it on one canvas sheet with a rounded top, as on iOS
    // (`restHero` over `sleepNightTopBackground`, then `canvasSheet`).
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
        // The new design's header over the night, as iOS's `ForgeLargeHeader(title: "Sleep")`.
        LocalForgeOpenMore.current?.let { openMore ->
            Box(Modifier.padding(horizontal = ForgeMetrics.screenPadding)) {
                TabHeader(stringResource(R.string.nav_sleep), onProfile = LocalForgeOpenSettings.current ?: openMore, onSearch = rememberOpenSearch(),
                          coach = CoachPage("sleep", wakeDay?.toString()), viewModel = viewModel)
            }
        }
        HistoryProgress()
        // The new design pages the nights in one line under the tab header, as iOS's `nightNavigator`; the shipped
        // design keeps its own titled header over the scene.
        if (LocalForgeOpenMore.current != null) NightNavigator(night, zone, isLastNight, now.year,
               canBack = i > 0, canForward = i in 0 until nights.lastIndex,
               onBack = { index = i - 1 }, onForward = { index = i + 1 },
               firstDay = nights.firstOrNull()?.let { Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate() },
               onPick = { day ->
                   // The night of that morning, else the last one before it, else the first.
                   index = nights.indexOfLast { !Instant.ofEpochSecond(it.endTs).atZone(zone).toLocalDate().isAfter(day) }
                       .coerceAtLeast(0)
               })
        else Header(night, zone,
               canBack = i > 0, canForward = i in 0 until nights.lastIndex,
               onBack = { index = i - 1 }, onForward = { index = i + 1 })
        PendingNapReviews(viewModel, Modifier.padding(horizontal = ForgeMetrics.screenPadding))
        Spacer(Modifier.height(ForgeMetrics.space4))
        Column(
            Modifier.fillMaxWidth()
                .background(Forge.colors.canvas, RoundedCornerShape(topStart = SHEET_RADIUS, topEnd = SHEET_RADIUS))
                .padding(horizontal = ForgeMetrics.screenPadding).padding(top = ForgeMetrics.space5),
            verticalArrangement = Arrangement.spacedBy(ForgeMetrics.sectionGap),
        ) {
        // While last night is not in yet, the page says why, as iOS's Sleep pages (`SleepFreshnessNote`).
        // The new design carries the note inside its head when there is a night to show (iOS `ForgeSleepHead`).
        val headCarriesNote = night != null && LocalForgeOpenMore.current != null
        if (model != null && !headCarriesNote) SleepFreshnessCard(viewModel, nights.lastOrNull()?.endTs)
        if (model != null && night == null) {
            ForgeCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.forge_no_nights), style = Forge.type.body, color = Forge.colors.textSecondary)
            }
        }
        if (night != null) {
            val rest = wakeDay?.toString()?.let { day ->
                model?.today?.takeIf { it.restDay == day }?.rest
                    ?: datedRest?.takeIf { it.first == day }?.second ?: model?.restByDay?.get(day)
            }
            // The new design's summary, as iOS's `summaryTiles`: Rest and the night's sleep, each with its week; the
            // navigator above already carries the clock span, so the asleep and woke card stays in the shipped design.
            if (LocalForgeOpenMore.current != null) {
                // The head as iOS's `ForgeSleepHead`: time asleep, the gap to this night's need, Rest as a ring.
                val nightNeed = wakeDay?.let { needOf(it.toString()) } ?: need
                ForgeSleepHead(viewModel, night, rest, nightNeed, model?.days.orEmpty(), nights.lastOrNull()?.endTs,
                               isLastNight, onDuration = { durationPage = CoreRead.Metric.SleepMinutes },
                               onRest = {
                                   restValue = rest
                                   restDay = if (i < nights.lastIndex) wakeDay?.toString() else null
                                   restPage = true
                               })
                // The coach is the header's button; a second one under the tiles said the same (iOS, owner 2026-11-28).
            } else {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                OrganicRing(rest, Forge.colors.rest, if (width == ForgeWidth.Compact) 260.dp else 280.dp, OrganicMetric.Rest)
                if (rest != null) {
                    Spacer(Modifier.height(ForgeMetrics.space3))
                    Text(stringResource(RestWord.of(rest)), style = Forge.type.subhead.copy(fontWeight = FontWeight.SemiBold),
                         color = Forge.colors.rest)
                    // Who supplied the night's inputs, a pill under the verdict as on iOS (`restHero`'s source badge).
                    val sources by produceState(emptyList<String>(), wakeDay) {
                        value = withContext(Dispatchers.IO) { wakeDay?.let { CoreRead.day(it.toString())?.heroSource }.orEmpty() }
                    }
                    heroSourceLabel(sources)?.let { label ->
                        Spacer(Modifier.height(ForgeMetrics.space3))
                        Text(label, style = Forge.type.overline, color = Forge.colors.rest, maxLines = 1,
                             modifier = Modifier.background(Forge.colors.rest.copy(alpha = 0.12f), RoundedCornerShape(50))
                                 .border(1.dp, Forge.colors.rest.copy(alpha = 0.35f), RoundedCornerShape(50))
                                 .padding(horizontal = ForgeMetrics.space3, vertical = 4.dp))
                    }
                }
            }
            Times(night, zone)
            }
            // Customize sits at the end of the hero, as on iOS (`sleepArrangeAffordance`); the new design has no arranging.
            if (!ForgeDesign.preview) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Row(Modifier.clickable(role = Role.Button) { customizing = true }.padding(ForgeMetrics.space2),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, tint = Forge.colors.textTertiary,
                         modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(ForgeMetrics.space1))
                    Text(stringResource(R.string.forge_lay_customize), style = Forge.type.footnote,
                         color = Forge.colors.textTertiary)
                }
            }
        }
        if (ForgeDesign.preview) {
            NewDesignSleep(viewModel, night, wakeDay, zone, model?.days.orEmpty(), tiles, traits, need, ::needOf,
                           changes = changes, notificationsCard = notificationsCard, sleepSettingsShortcuts = sleepSettingsShortcuts,
                           latest = i == nights.lastIndex,
                           onSleepSettings = { alarms = true }, onAlarms = { alarmSettings = true },
                           onDebt = { debtPage = true }, bodyClock = v5?.bodyClock,
                           // An add refused for lying on top of a stored sleep offers THAT sleep. Only this
                           // level knows how the nights are paged, so it moves to the one holding the onset.
                           onShowNightAt = { onset ->
                               val target = nights.indexOfFirst { onset >= it.startTs && onset < it.endTs }
                               if (target >= 0) index = target
                           })
            Spacer(Modifier.height(ForgeMetrics.space2))
            return@Column
        }
        shippedEditing?.let { n ->
            // The same two writes as the live layout, through the same shared helpers. Its own copy used to
            // hold its coroutine scope INSIDE this block, which saving closes, so the write could be
            // cancelled before it began. The scope now comes from the screen, which outlives the dialog.
            SleepEditDialog(n, onSave = { start, end, relocating ->
                shippedEditing = null
                shippedScope.launch { shippedProblem = applySleepEdit(viewModel, context, n, start, end,
                                                                     shippedExperiment, relocating).message }
            }, onDelete = {
                shippedEditing = null
                shippedScope.launch { shippedProblem = applySleepDelete(viewModel, context, n).message }
            }, onDismiss = { shippedEditing = null })
        }
        shippedProblem?.let { text ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { shippedProblem = null },
                containerColor = Forge.colors.surface, tonalElevation = 0.dp,
                text = { Text(text, style = Forge.type.body, color = Forge.colors.text) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { shippedProblem = null }) {
                        Text(stringResource(com.noop.R.string.forge_library_ok), color = Forge.colors.rest)
                    }
                })
        }
        // Correcting the night's own times, which only the new design had: this page is the one most
        // wearers see, and a detection that is an hour out had no way back on it (#43). The dialog and
        // the write are the ones the new design uses, so a corrected night is corrected the same way.
        night?.let { n ->
            LargeRow(Icons.Rounded.Edit, Forge.colors.rest, stringResource(R.string.forge_sl_edit_times), "",
                     onClick = { shippedEditing = n })
        }
        // The alarms one tap from the night, as iOS puts its Alarms row under the Rest hero.
        // The new design lists the day's naps under the night, as iOS does (`ForgeSleepView.naps`), by the core's one
        // nap rule (`SleepNight.naps`), the same the Today timeline reads.
        // Where this night stands in the week's sleep goals (iOS `SleepGoalNightLine`), then the week's sleep goal
        // itself, where sleep is read (iOS `GoalsContextCard(context: .sleep)`); neither draws without a goal.
        if (wakeDay != null) {
            val nightLines by produceState(emptyList<String>(), wakeDay) {
                value = withContext(Dispatchers.IO) {
                    CoreGoals.lines(context, dismissedTrainingWorkouts(context), day = wakeDay.toString())?.night.orEmpty()
                }
            }
            ForgeGoalLines(nightLines)
        }
        ForgeGoalsContextCard("sleep")
        SleepTonightCard(viewModel, need, onSleepSettings = { alarms = true }, onAlarms = { alarmSettings = true })
        sleepSettingsShortcuts()
        // The arrangeable cards in the saved order, minus the hidden ones (`SleepLayoutDefaults`).
        sections.forEach { section ->
            when (section) {
                SleepSection.STAGES -> if (night != null) Breakdown(night, zone, model?.days.orEmpty())
                SleepSection.SLEEP_DEBT -> SleepDebtLedger { debtPage = true }
                SleepSection.STAGES_VS_TYPICAL -> if (night != null) {
                    val m = SleepSummary.of(night).minutesByStage
                    StagesVsTypicalCard((m["deep"] ?: 0).toDouble(), (m["rem"] ?: 0).toDouble(),
                                        (m["light"] ?: 0).toDouble(), model?.days.orEmpty())
                }
                SleepSection.ASLEEP_DURATION -> AsleepDurationCard(model?.days.orEmpty())
                SleepSection.SLEEP_MARKS -> ForgeSleepMarkCard(viewModel)
                SleepSection.NIGHT_DETAIL -> tiles?.let { m -> com.noop.ui.ForgeNightDetailCard(m) }
                // The 24-hour body-clock dial (`SleepBodyClockCard`): drawn only for a readable rhythm, from
                // the circadian estimate the view model already keeps, in the Forge colours.
                SleepSection.BODY_CLOCK -> {
                    val phase = v5?.bodyClock
                    if (night != null && phase != null &&
                        phase.confidence != com.noop.analytics.CircadianEngine.PhaseConfidence.UNREADABLE) {
                        val forgeColors = Forge.colors
                        val tokens = androidx.compose.runtime.remember(forgeColors) { hostedTokens(forgeColors) }
                        com.noop.ui.HostedPalette(tokens, Forge.colors.dark) {
                            com.noop.ui.BodyClockDialCard(phase, com.noop.ui.localClockHour(night.startTs),
                                                          com.noop.ui.localClockHour(night.endTs))
                        }
                    }
                }
                else -> Unit
            }
        }
        // The wearer's own most similar nights (iOS `ForgeSimilarNightsCard`).
        if (wakeDay != null) ForgeSimilarNightsCard(wakeDay.toString())
        // How steady the bedtime is, under the similar nights as on iOS.
        ForgeBedtimeRegularityCard()
        ForgeFreeDaySleepCard()
        // "All in Sleep" at the foot of the tab (navigation round 2026-12-17, as iOS).
        if (LocalForgeOpenMore.current != null) ForgeAllInFooter(
            AllInTab.sleep, mapOf("addSleep" to { SleepArrival.requestAdd() })) { dest ->
            when (dest) {
                MoreDest.JetLag -> jetLag = true
                MoreDest.Alarms -> alarms = true
                else -> Unit
            }
        }
        Spacer(Modifier.height(ForgeMetrics.space2))
        }
    }
}

private val SHEET_RADIUS = ForgeMetrics.cardRadius * 1.5f

/** The word under the sleep ring, banded as iOS bands it (`sleepScoreWord`): below 50, 70 and 85. */
object RestWord {
    fun of(score: Double): Int = when {
        score < 50 -> R.string.forge_rest_poor
        score < 70 -> R.string.forge_rest_fair
        score < 85 -> R.string.forge_rest_good
        else -> R.string.forge_rest_optimal
    }
}

/** Which night, and when it ran, between the arrows that page the nights. */
@Composable
private fun NightNavigator(night: CoreRead.Night?, zone: ZoneId, isLastNight: Boolean, currentYear: Int,
                           canBack: Boolean, canForward: Boolean,
                           onBack: () -> Unit, onForward: () -> Unit, firstDay: LocalDate?, onPick: (LocalDate) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    if (picking && night != null && firstDay != null) {
        ForgeDayPicker(Instant.ofEpochSecond(night.endTs).atZone(zone).toLocalDate(), onPick, firstDay) { picking = false }
    }
    val locale = Locale.getDefault()
    val clockFormat = rememberClockFormatter()
    val historicalDate = night?.takeUnless { isLastNight }?.let {
        val wake = Instant.ofEpochSecond(it.endTs).atZone(zone)
        val skeleton = if (wake.year == currentYear) DAY_MONTH_SKELETON else "y$DAY_MONTH_SKELETON"
        wake.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))
    }
    val weekday = DateTimeFormatter.ofPattern("EEE", locale)
    val label = night?.let {
        stringResource(R.string.forge_sleep_nav,
                       stringResource(R.string.forge_sleep_days, Instant.ofEpochSecond(it.startTs).atZone(zone).format(weekday),
                                      Instant.ofEpochSecond(it.endTs).atZone(zone).format(weekday)),
                       clock(it.startTs, zone, clockFormat), clock(it.endTs, zone, clockFormat))
    } ?: stringResource(R.string.forge_last_night)
    Row(Modifier.fillMaxWidth().padding(horizontal = ForgeMetrics.space1), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, enabled = canBack) {
            Icon(Icons.Rounded.ChevronLeft, stringResource(R.string.forge_previous_night),
                 tint = if (canBack) Forge.sceneInk.text else Forge.sceneInk.tertiary)
        }
        Column(Modifier.weight(1f).clickable(enabled = night != null, onClickLabel = com.noop.core.StudioText.t("Choose a day"),
                                             role = androidx.compose.ui.semantics.Role.Button) { picking = true },
               horizontalAlignment = Alignment.CenterHorizontally) {
            Text(historicalDate ?: label, style = Forge.type.body.copy(fontWeight = FontWeight.SemiBold),
                 color = Forge.sceneInk.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (historicalDate != null) {
                Text(stringResource(R.string.forge_sleep_days,
                                    clock(night.startTs, zone, clockFormat), clock(night.endTs, zone, clockFormat)),
                     style = Forge.type.caption, color = Forge.sceneInk.secondary,
                     textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        IconButton(onClick = onForward, enabled = canForward) {
            Icon(Icons.Rounded.ChevronRight, stringResource(R.string.forge_next_night),
                 tint = if (canForward) Forge.sceneInk.text else Forge.sceneInk.tertiary)
        }
    }
}

@Composable
private fun Header(night: CoreRead.Night?, zone: ZoneId, canBack: Boolean, canForward: Boolean,
                   onBack: () -> Unit, onForward: () -> Unit) {
    val colors = Forge.colors
    val locale = Locale.getDefault()
    val title = when {
        night == null || com.noop.ui.isLastNight(night.endTs, java.time.ZonedDateTime.now(zone)) -> stringResource(R.string.forge_last_night)
        else -> {
            val f = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, DAY_MONTH_SKELETON), locale)
            stringResource(R.string.forge_night_range,
                           Instant.ofEpochSecond(night.startTs).atZone(zone).format(f),
                           Instant.ofEpochSecond(night.endTs).atZone(zone).format(f))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = ForgeMetrics.space6).padding(start = ForgeMetrics.screenPadding,
                                                                            end = ForgeMetrics.space1),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Forge.type.overline, color = Forge.sceneInk.secondary, maxLines = 1,
                 overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.forge_sleep_performance), style = Forge.type.title2, color = Forge.sceneInk.text,
                 maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onBack, enabled = canBack) {
            Icon(Icons.Rounded.ChevronLeft, stringResource(R.string.forge_previous_night),
                 tint = if (canBack) Forge.sceneInk.text else Forge.sceneInk.tertiary)
        }
        IconButton(onClick = onForward, enabled = canForward) {
            Icon(Icons.Rounded.ChevronRight, stringResource(R.string.forge_next_night),
                 tint = if (canForward) Forge.sceneInk.text else Forge.sceneInk.tertiary)
        }
    }
}

private fun clock(ts: Long, zone: ZoneId, format: DateTimeFormatter): String =
    Instant.ofEpochSecond(ts).atZone(zone).format(format)

/** The naps of [wakeDay] after this night, one row each with its clock span and length; nothing without one. */
@Composable
private fun DayNaps(night: CoreRead.Night, wakeDay: java.time.LocalDate, zone: ZoneId,
                    onDelete: ((CoreRead.Nap) -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Keyed on the core's data revision as every other read on this page is: without it a nap the wearer
    // just added (or deleted) stayed invisible until the page was rebuilt, which is how it looked on the
    // emulator — written to the store, absent from the card.
    val napRevision by com.noop.core.CoreShadow.dataRevision.collectAsState()
    val naps by produceState(emptyList<CoreRead.Nap>(), night.endTs, wakeDay, napRevision) {
        val end = wakeDay.plusDays(1).atStartOfDay(zone).toEpochSecond()
        value = withContext(Dispatchers.IO) { CoreRead.open(context); CoreRead.naps(night.endTs, end) }
    }
    if (naps.isEmpty()) return
    val clockFormat = rememberClockFormatter()
    // The nap this screen is asking about, as iOS's "Delete this nap?" confirmation.
    var confirming by remember { mutableStateOf<CoreRead.Nap?>(null) }
    confirming?.let { nap ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirming = null },
            containerColor = Forge.colors.surface, tonalElevation = 0.dp,
            title = { Text(stringResource(R.string.forge_se_delete_nap_q), style = Forge.type.headline,
                           color = Forge.colors.text) },
            text = { Text(stringResource(R.string.forge_se_delete_nap_msg), style = Forge.type.body,
                          color = Forge.colors.textSecondary) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { confirming = null; onDelete?.invoke(nap) }) {
                    Text(stringResource(R.string.forge_se_delete_nap),
                         color = ForgeTokens.Color.systemRed.resolve())
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirming = null }) {
                    Text(stringResource(R.string.forge_se_cancel), color = Forge.colors.textSecondary)
                }
            })
    }
    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
        Text(stringResource(R.string.forge_sleep_naps), style = Forge.type.headline, color = Forge.colors.text,
             modifier = Modifier.padding(horizontal = ForgeMetrics.space1))
        ForgeCard(Modifier.fillMaxWidth()) {
            naps.forEachIndexed { i, nap ->
                if (i > 0) Box(Modifier.fillMaxWidth().padding(vertical = ForgeMetrics.space2)
                                   .height(ForgeMetrics.hairline).background(Forge.colors.divider))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = Forge.colors.rest)
                    Spacer(Modifier.width(ForgeMetrics.space3))
                    Column {
                        Text(stringResource(R.string.l10n_sleep_screen_deleted_sleep_window_range_7bc5f027,
                                            clock(nap.startTs, zone, clockFormat), clock(nap.endTs, zone, clockFormat)),
                             style = Forge.type.subhead.copy(fontWeight = FontWeight.SemiBold), color = Forge.colors.text)
                        // The WINDOW's length, as iOS's `napRow` prints: a nap the wearer entered has no
                        // staged sleep in it until the raw lands, and "0:00" under its own clock times
                        // states a measurement nobody took (#49).
                        Text(TodayTimeline.hoursMinutes((nap.endTs - nap.startTs) / 60.0),
                             style = Forge.type.caption, color = Forge.colors.textSecondary)
                    }
                    // A wrongly detected nap goes with the shared editor's delete and its undo (iOS `napRow`),
                    // and, as there, only after it has been asked for: one tap on a bin recomputes the day.
                    if (onDelete != null) {
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { confirming = nap }) {
                            Icon(androidx.compose.material.icons.Icons.Rounded.Delete, stringResource(R.string.forge_se_delete_nap),
                                 tint = Forge.colors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Times(night: CoreRead.Night, zone: ZoneId) {
    val colors = Forge.colors
    val clockFormat = rememberClockFormatter()
    val locale = Locale.getDefault()
    ForgeCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TimeColumn(Icons.Rounded.Bedtime, colors.rest, stringResource(R.string.forge_asleep),
                       clock(night.startTs, zone, clockFormat), Modifier.weight(1f))
            Box(Modifier.width(ForgeMetrics.hairline).height(44.dp).background(colors.divider))
            Spacer(Modifier.width(ForgeMetrics.space4))
            TimeColumn(Icons.Rounded.WbSunny, colors.effort, stringResource(R.string.forge_woke),
                       clock(night.endTs, zone, clockFormat), Modifier.weight(1f))
        }
    }
}

@Composable
private fun TimeColumn(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, label: String, time: String,
                       modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint)
        Spacer(Modifier.width(ForgeMetrics.space2))
        Column {
            Text(label, style = Forge.type.overline, color = Forge.colors.textSecondary, maxLines = 1)
            Text(time, style = Forge.type.title2, color = Forge.colors.text, maxLines = 1)
        }
    }
}

@Composable
private fun hm(minutes: Int): String = stringResource(R.string.forge_duration_hm, minutes / 60, minutes % 60)

@Composable
private fun Breakdown(night: CoreRead.Night, zone: ZoneId, days: List<com.noop.data.DailyMetric>) {
    val colors = Forge.colors
    val clockFormat = rememberClockFormatter()
    val summary = SleepSummary.of(night)
    val locale = Locale.getDefault()
    // Efficiency through the one resolver the sleep screens read (`NightSummaryFacts.efficiencyPct`).
    // This card multiplied the stored value by 100 whatever it was, so a night imported as 95 rather
    // than 0.95 read "9500 %" here while the card a tap away read "95 %".
    val efficiency = rememberNightFacts(night, days)?.efficiencyPct?.roundToInt()
    ForgeCard(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.forge_stage_breakdown), style = Forge.type.overline,
             color = colors.textSecondary)
        Text(if (efficiency == null) stringResource(R.string.forge_sl_in_bed_only, hm(summary.inBedMin))
             else stringResource(R.string.forge_in_bed, hm(summary.inBedMin), efficiency),
             style = Forge.type.caption, color = colors.textTertiary)
        Spacer(Modifier.height(ForgeMetrics.space4))
        Row {
            Column(Modifier.weight(1f)) {
                Text(hm(summary.asleepMin), style = Forge.type.title1, color = colors.text, maxLines = 1)
                Text(stringResource(R.string.forge_hours_of_sleep), style = Forge.type.overline,
                     color = colors.textSecondary, maxLines = 2)
            }
            Column(Modifier.weight(1f)) {
                Text(hm(summary.restorativeMin), style = Forge.type.title1, color = colors.sleepRem, maxLines = 1)
                Text(stringResource(R.string.forge_restorative), style = Forge.type.overline,
                     color = colors.textSecondary, maxLines = 2)
            }
        }
        if (night.stages.isNotEmpty()) {
            Spacer(Modifier.height(ForgeMetrics.space4))
            Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.rowSpacing)) {
                // ONE apportionment over the four stages, in the input order every surface uses
                // (`Charts.kt`'s `apportion`, mirrored by iOS `Stages.sharePercent`), so the lanes sum to
                // 100 and read the same number as the breakdown. Rounding each lane on its own let the
                // same stage read a point apart from the figure beside it. (Refs ryanbr/noop#2927)
                val shares = StagePercentages.wholePercentages(
                    SleepSummary.stages.map { (summary.minutesByStage[it] ?: 0).toDouble() },
                )
                SleepSummary.laneOrder.forEach { stage ->
                    StageLane(
                        night, stage, summary.minutesByStage[stage] ?: 0,
                        shares?.getOrNull(SleepSummary.stages.indexOf(stage)) ?: 0,
                    )
                }
                Row(Modifier.fillMaxWidth()) {
                    val mid = (night.startTs + night.endTs) / 2
                    Text(clock(night.startTs, zone, clockFormat), style = Forge.type.caption, color = colors.textTertiary)
                    Spacer(Modifier.weight(1f))
                    Text(clock(mid, zone, clockFormat), style = Forge.type.caption, color = colors.textTertiary)
                    Spacer(Modifier.weight(1f))
                    Text(clock(night.endTs, zone, clockFormat), style = Forge.type.caption, color = colors.textTertiary)
                }
            }
        }
    }
}

@Composable
private fun StageLane(night: CoreRead.Night, stage: String, minutes: Int, pct: Int) {
    val colors = Forge.colors
    val (label, color) = when (stage) {
        "wake" -> stringResource(R.string.forge_stage_awake) to colors.sleepAwake
        "light" -> stringResource(R.string.forge_stage_light) to colors.sleepLight
        "deep" -> stringResource(R.string.forge_stage_deep) to colors.sleepDeep
        else -> stringResource(R.string.forge_stage_rem) to colors.sleepRem
    }
    Column(Modifier.fillMaxWidth().background(colors.inset.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
               .padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = Forge.type.overline, color = colors.text, maxLines = 1)
            Spacer(Modifier.width(ForgeMetrics.space2))
            Text(stringResource(R.string.forge_percent, pct), style = Forge.type.captionNumber, color = color, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text(hm(minutes), style = Forge.type.captionNumber, color = colors.text, maxLines = 1)
        }
        Spacer(Modifier.height(6.dp))
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val span = (night.endTs - night.startTs).coerceAtLeast(1).toFloat()
            // The hatched night-long track of the iOS row (`StageHatchedTrack`), solid where the stage occurred.
            drawRect(colors.inset.copy(alpha = 0.9f))
            val step = 5.dp.toPx()
            var x = -size.height
            while (x < size.width) {
                drawLine(colors.textTertiary.copy(alpha = 0.16f), Offset(x, size.height), Offset(x + size.height, 0f),
                         strokeWidth = 1.dp.toPx())
                x += step
            }
            night.stages.filter { it.stage == stage }.forEach { s ->
                val x0 = (s.start - night.startTs) / span * size.width
                val x1 = (s.end - night.startTs) / span * size.width
                drawRoundRect(color, topLeft = Offset(x0, 0f), size = Size((x1 - x0).coerceAtLeast(2f), size.height),
                              cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()))
            }
        }
    }
}

/** The sleep-debt ledger after `SleepDebtLedgerCard`: the balance over the last 14 nights and each night's delta. */
@Composable
private fun SleepDebtLedger(onOpen: () -> Unit) {
    val ledger by produceState<com.noop.core.CoreSleepDebt.Ledger?>(null) {
        value = withContext(Dispatchers.IO) { com.noop.core.CoreSleepDebt.read() }
    }
    val l = ledger ?: return
    val rest = Forge.colors.rest
    val line = Forge.colors.border
    // The whole card opens the debt page, a chevron at its top corner as on iOS.
    ForgeCard(Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onOpen)) {
        androidx.compose.foundation.layout.Row(Modifier.padding(bottom = ForgeMetrics.space3),
                                               verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            // The balance alone: the footer counts the nights, and a fixed "Last 14 nights" was wrong with fewer.
            Text(stringResource(R.string.forge_sd_title), style = Forge.type.headline, color = Forge.colors.text,
                 modifier = Modifier.weight(1f))
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.ChevronRight, contentDescription = null,
                                            tint = Forge.colors.textTertiary)
        }
        if (l.nightCount == 0) {
            Text(stringResource(R.string.forge_sd_empty), style = Forge.type.subhead, color = Forge.colors.textTertiary)
            return@ForgeCard
        }
        androidx.compose.foundation.layout.Column(
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(ForgeMetrics.space2)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                Text(l.headline, style = Forge.type.title1, color = Forge.colors.text, modifier = Modifier.weight(1f))
                Text(l.tag, style = Forge.type.footnote, color = Forge.colors.textSecondary)
            }
            Text(l.read, style = Forge.type.subhead, color = Forge.colors.textSecondary)
            androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(56.dp)) {
                val scale = (l.deltas.maxOfOrNull { kotlin.math.abs(it) } ?: 1.0).coerceAtLeast(1.0)
                val slot = size.width / l.deltas.size.coerceAtLeast(1)
                val bar = (slot * 0.6f).coerceAtLeast(2f)
                val mid = size.height / 2
                drawLine(line, androidx.compose.ui.geometry.Offset(0f, mid), androidx.compose.ui.geometry.Offset(size.width, mid))
                l.deltas.forEachIndexed { i, d ->
                    val h = (kotlin.math.abs(d) / scale * (mid - 2)).toFloat().coerceAtLeast(2f)
                    val x = slot * i + (slot - bar) / 2
                    drawRoundRect(rest.copy(alpha = if (d >= 0) 1f else 0.55f),
                                  androidx.compose.ui.geometry.Offset(x, if (d >= 0) mid - h else mid),
                                  androidx.compose.ui.geometry.Size(bar, h), androidx.compose.ui.geometry.CornerRadius(4f, 4f))
                }
            }
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
                listOf(R.string.forge_sd_balance to l.balanceText, R.string.forge_sd_need to l.needText,
                       R.string.forge_sd_nights to l.nightCount.toString()).forEach { (label, value) ->
                    androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                        Text(stringResource(label), style = Forge.type.caption, color = Forge.colors.textSecondary)
                        Text(value, style = Forge.type.headline, color = Forge.colors.text)
                    }
                }
            }
        }
    }
}


/** The tiles' model: daily rows, the imported sleep figures and the merged sessions, as the classic screen read them. */
internal suspend fun nightDetailModel(viewModel: com.noop.ui.AppViewModel,
                                     days: List<com.noop.data.DailyMetric>): com.noop.ui.SleepModel? {
    val repo = viewModel.repo
    val strap = viewModel.activeStrapId
    val now = System.currentTimeMillis() / 1000L
    fun localEndDay(ts: Long): String =
        com.noop.analytics.AnalyticsEngine.dayString(ts, (java.util.TimeZone.getDefault().getOffset(ts * 1000) / 1000).toLong())
    val sleeps = com.noop.data.WhoopRepository.mergeSleepRichness(
        repo.sleepSessionsUnion(strap, 0L, now), repo.computedSleepSessionsUnion(strap, 0L, now)) { localEndDay(it.endTs) }
        .sortedBy { it.effectiveStartTs }
    // The export-verbatim sleep figures through the resolver the core answers (`read.resolvedSeries`).
    suspend fun load(key: String) = runCatching {
        repo.resolvedSeries(key, "my-whoop", "0000-00-00", "9999-99-99", strapDeviceId = strap).points
    }.getOrDefault(emptyList()).associate { it.day to it.value }
    val imported = com.noop.ui.ImportedSleepSeries(performance = load("sleep_performance"),
        consistency = load("sleep_consistency"), needMin = load("sleep_need_min"), debtMin = load("sleep_debt_min"),
        traits = runCatching { repo.restTraits(strap) }.getOrDefault(com.noop.analytics.RestTraitLookup.EMPTY))
    val habitual = runCatching { repo.habitualMidsleepSec(strap) }.getOrNull()
    return com.noop.ui.fallbackSleepModel(days, imported, com.noop.ui.napSleepMinutesByDay(sleeps, habitual), sessions = sleeps)
}

/**
 * Steadiness of one night as iOS's `ForgeNightBreakdown.shaped` reads it (`SleepModel.consistencySeries` up to that
 * night): the imported score for the night's wake day when there is one, else the bedtime-onset regularity of the
 * sessions up to the night (`consistencySeries`, the same rule).
 */
internal suspend fun nightSteadiness(viewModel: com.noop.ui.AppViewModel, night: CoreRead.Night, wakeDay: String): Double? {
    val repo = viewModel.repo
    val strap = viewModel.activeStrapId
    val imported = runCatching {
        repo.resolvedSeries("sleep_consistency", "my-whoop", wakeDay, wakeDay, strapDeviceId = strap).points
    }.getOrDefault(emptyList()).firstOrNull()?.value
    if (imported != null) return imported
    fun localEndDay(ts: Long): String =
        com.noop.analytics.AnalyticsEngine.dayString(ts, (java.util.TimeZone.getDefault().getOffset(ts * 1000) / 1000).toLong())
    val sleeps = com.noop.data.WhoopRepository.mergeSleepRichness(
        repo.sleepSessionsUnion(strap, 0L, night.endTs), repo.computedSleepSessionsUnion(strap, 0L, night.endTs)) { localEndDay(it.endTs) }
        .filter { it.effectiveStartTs <= night.startTs + 3600 }
    return com.noop.ui.consistencySeries(sleeps).latest
}

/**
 * The new design's Sleep page under the summary, in iOS's order (`ForgeSleepView.body`, owner 2026-11-28): the night
 * in detail (its curve, naps, stages and what shaped it), tonight (bedtime, sleep balance, alarm, marks) and the
 * weeks (history, body clock, the week's sleep goal). Each figure appears once.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NewDesignSleep(viewModel: com.noop.ui.AppViewModel, night: CoreRead.Night?,
                           wakeDay: java.time.LocalDate?, zone: ZoneId, days: List<com.noop.data.DailyMetric>,
                           tiles: com.noop.ui.SleepModel?, traits: com.noop.analytics.RestTraitLookup, need: Double, needOf: (String) -> Double,
                           changes: SleepChangeHost, notificationsCard: @Composable () -> Unit,
                           sleepSettingsShortcuts: @Composable () -> Unit,
                           latest: Boolean = false,
                           onSleepSettings: () -> Unit, onAlarms: () -> Unit, onDebt: () -> Unit,
                           bodyClock: com.noop.analytics.CircadianEngine.PhaseEstimate?,
                           onShowNightAt: (Long) -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var editing by remember { mutableStateOf<CoreRead.Night?>(null) }
    // Non-null while the "add a sleep" dialog is up, holding the window its pickers open with.
    var adding by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val experiment = remember(context) { com.noop.ble.PuffinExperiment.from(context) }
    // "Add entry, Sleep" lands here and opens the dialog, instead of opening the tab and stopping.
    LaunchedEffect(SleepArrival.pendingAdd) {
        if (SleepArrival.consume()) adding = seedForAdd(night != null)
    }
    // Yesterday's morning answer beside the comparison it fed, and a corrected night's before and after, said once
    // (wave 3, the core's `learned.answerNote` and `sleep.correctionEcho`, iOS `AnswerEchoText`).
    val answerRevision by com.noop.core.CoreShadow.dataRevision.collectAsState()
    val felt by androidx.compose.runtime.produceState<com.noop.core.CoreLearned.AnswerNote?>(null, answerRevision) {
        value = withContext(Dispatchers.IO) {
            com.noop.core.CoreLearned.answerNote(com.noop.core.CoreLearned.SLEEP_COMPARISON)
        }.takeIf { it.text != null && it.note != null }
    }
    var correction by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(wakeDay, answerRevision) {
        val day = wakeDay?.toString() ?: return@LaunchedEffect
        withContext(Dispatchers.IO) { com.noop.core.CoreSleepEdit.correctionEcho(day) }?.let { correction = day to it }
    }
    // The week strip and the night in lanes are sections of their own below, arranged like the others (iOS
    // `ForgeSleepView`, owner 2026-12-18).
    if (night != null && wakeDay != null) {
        // Scoring the night again takes a moment; until the page has the new times it says that they are saved.
        val clockFormat = rememberClockFormatter()
        changes.saved?.takeIf { (from, to) ->
            kotlin.math.abs(night.endTs - to) < 12 * 3_600 && (night.startTs != from || night.endTs != to)
        }?.let { (from, to) ->
            fun clock(ts: Long) = java.time.Instant.ofEpochSecond(ts).atZone(zone).format(clockFormat)
            Text(com.noop.core.StudioText.t("New times saved: %@ to %@. The page updates in a moment.", clock(from), clock(to)),
                 style = Forge.type.caption, color = Forge.colors.textSecondary)
        }
        LaunchedEffect(changes.saved) {
            if (changes.saved != null) { kotlinx.coroutines.delay(90_000); changes.saved = null }
        }
        correction?.takeIf { it.first == wakeDay.toString() }?.let { (_, line) ->
            Text(line, style = Forge.type.caption, color = Forge.colors.textSecondary)
        }
        val feltNote = felt
        if (latest && feltNote?.text != null && feltNote.note != null) {
            ForgeCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space1)) {
                    Text(feltNote.text, style = Forge.type.body, color = Forge.colors.text)
                    Text(feltNote.note, style = Forge.type.caption, color = Forge.colors.textSecondary)
                }
            }
        }
    }
    changes.undo?.let { held ->
        SleepUndoStrip(held, onUndo = {
            changes.undo = null
            scope.launch {
                // A failed undo is not a quiet one: the rows the core was holding can be gone (it keeps
                // one retirement, and only until the process does), and the night then stays deleted.
                if (!viewModel.undoSleepRetirement(held.token, held.retired)) {
                    changes.problem = context.getString(R.string.forge_sl_undo_failed)
                }
            }
        }, onExpire = { changes.undo = null })
    }
    editing?.let { n ->
        // Both writes go through the core on the night's OWN blocks, and both say what came of it. A
        // correction that reaches no row used to close this dialog in silence, which is how a wearer whose
        // nights NOOP computes itself lost every one he made (2026-11-21).
        SleepEditDialog(n, onSave = { start, end, relocating ->
            editing = null
            scope.launch {
                val change = applySleepEdit(viewModel, context, n, start, end, experiment, relocating)
                changes.accept(change)
                if (change.message == null) changes.saved = start to end
            }
        }, onDelete = {
            editing = null
            scope.launch { changes.accept(applySleepDelete(viewModel, context, n)) }
        }, onDismiss = { editing = null })
    }
    changes.problem?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { changes.problem = null },
            containerColor = Forge.colors.surface, tonalElevation = 0.dp,
            text = { Text(text, style = Forge.type.body, color = Forge.colors.text) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { changes.problem = null }) {
                    Text(stringResource(com.noop.R.string.forge_library_ok), color = Forge.colors.rest)
                }
            })
    }
    // The onset of the sleep an add was refused for, held until the page is showing the night that holds
    // it. Opening `night` instead would correct whichever night happened to be on screen, which on another
    // day is not the one that was in the way at all.
    var pendingEditAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(night?.startTs, pendingEditAt) {
        val onset = pendingEditAt ?: return@LaunchedEffect
        val shown = night ?: return@LaunchedEffect
        if (onset >= shown.startTs && onset < shown.endTs) {
            pendingEditAt = null
            editing = shown
        }
    }
    adding?.let { (seedStart, seedEnd) ->
        SleepAddDialog(seedStart, seedEnd, viewModel,
                       onEditInstead = { onset -> adding = null; pendingEditAt = onset; onShowNightAt(onset) },
                       onDismiss = { adding = null })
    }
    // The sections under the head in the wearer's order, arranged by holding one (package 9), as iOS's `sleepSection`.
    val arrange = rememberPageArrange(com.noop.core.CorePageLayout.SLEEP)
    val tonightAnchor = remember { BringIntoViewRequester() }
    val historyAnchor = remember { BringIntoViewRequester() }
    if (arrange.arranging) {
        ForgeArrangeBoard(arrange, Forge.colors.rest)
    } else {
        val key = wakeDay?.toString()
        val shown = arrange.shown.filter { night != null && key != null || it == "tonight" || it == "history" }
        if (night != null && ("tonight" in shown || "history" in shown)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                if ("tonight" in shown) {
                    SleepShortcut(R.string.forge_sl_tonight, Icons.Rounded.Bedtime) {
                        scope.launch { tonightAnchor.bringIntoView() }
                    }
                }
                if ("history" in shown) {
                    SleepShortcut(R.string.forge_sl_history, Icons.Rounded.History) {
                        scope.launch { historyAnchor.bringIntoView() }
                    }
                }
            }
        }
        if (arrange.loaded && "tonight" !in shown) {
            notificationsCard()
            sleepSettingsShortcuts()
        }
        shown.forEach { section ->
            val anchor = when (section) {
                "tonight" -> Modifier.bringIntoViewRequester(tonightAnchor)
                "history" -> Modifier.bringIntoViewRequester(historyAnchor)
                else -> Modifier
            }
            Column(anchor.fillMaxWidth().arrangeHold(arrange), verticalArrangement = Arrangement.spacedBy(ForgeMetrics.sectionGap)) {
                when (section) {
                    "week" -> if (night != null && wakeDay != null) ForgeSleepWeekStrip(wakeDay.toString(), days, needOf(wakeDay.toString()))
                    "stages" -> if (night != null && hasStageMinutes(night) && night.stages.isNotEmpty()) {
                        ForgeStageLanes(night, zone, viewModel, days)
                    }
                    "night" -> if (night != null && wakeDay != null) {
                        SleepNightCard(night, zone, days,
                                       isOura = com.noop.data.DeviceBrandCatalog.isOura(viewModel.activeStrapId),
                                       onEdit = { editing = night }, showMakeUp = false, showLanes = false)
                        DayNaps(night, wakeDay, zone, onDelete = { nap ->
                            // The nap's own row, as the core named it. Searching for it again by time window read one lane
                            // only, so a nap NOOP had computed itself could not be deleted and said nothing.
                            val block = nap.block
                            scope.launch {
                                if (block == null) {
                                    changes.problem = context.getString(R.string.forge_sl_edit_failed_missing)
                                    return@launch
                                }
                                changes.accept(applyNapDelete(viewModel, context, nap, block))
                            }
                        })
                        // Adding a sleep NOOP never recorded: a night it missed, or a nap. Under the night it would join,
                        // because that is where someone is standing when they notice the gap.
                        LargeRow(Icons.Rounded.Add, Forge.colors.rest, stringResource(R.string.forge_sl_add_row), "",
                                 onClick = { scope.launch { adding = seedForAdd(true) } })
                    }
                    "details" -> if (night != null && key != null) {
                        if (hasStageMinutes(night)) {
                            SleepStagesVsTypical(night, tiles)
                            // The night's steadiness as last read for it, so a return to the tab draws it at once.
                            val steadiness by produceCachedState<Double?>("sleep.steadiness.${viewModel.activeStrapId}.${night.startTs}",
                                                                          null, night.startTs) {
                                withContext(Dispatchers.IO) { runCatching { nightSteadiness(viewModel, night, key) }.getOrNull() }
                            }
                            SleepShaped(night, tiles, needOf(key), days.lastOrNull { it.day == key }, steadiness)
                        }
                        SleepThisNight(days, key, hasStageMinutes(night))
                        SleepNightHeartRateCard(night.startTs, night.endTs)
                    }
                    "tonight" -> {
                        // Tonight: when to go to bed, the balance behind it, the alarm and the night's marks.
                        // The title sits with its card as every section title on the page does, not a section gap above it.
                        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                            SleepSectionTitle(stringResource(R.string.forge_sl_tonight))
                            SleepTonightCard(viewModel, need, onSleepSettings, onAlarms)
                            // Tomorrow's Charge where the evening decision is made, as on iOS (evening only, as a range).
                            SleepTomorrowChargeCard(days, need)
                        }
                        SleepDebtLedger(onDebt)
                        sleepSettingsShortcuts()
                        ForgeSleepMarkCard(viewModel)
                    }
                    "history" -> {
                        // The weeks: the history, the body clock, the week's sleep goal and the nights deleted by mistake.
                        SleepHistory(viewModel, days, need, traits.consistencyPctByDay)
                        if (night != null && bodyClock != null &&
                            bodyClock.confidence != com.noop.analytics.CircadianEngine.PhaseConfidence.UNREADABLE) {
                            val forgeColors = Forge.colors
                            val tokens = remember(forgeColors) { hostedTokens(forgeColors) }
                            com.noop.ui.HostedPalette(tokens, forgeColors.dark) {
                                com.noop.ui.BodyClockDialCard(bodyClock, com.noop.ui.localClockHour(night.startTs),
                                                              com.noop.ui.localClockHour(night.endTs), bare = true)
                            }
                        }
                        // The wearer's own most similar nights (iOS `ForgeSimilarNightsCard`), under the body clock as there.
                        if (wakeDay != null) ForgeSimilarNightsCard(wakeDay.toString())
                        // How steady the bedtime is, under the similar nights as on iOS.
                        ForgeBedtimeRegularityCard()
                        ForgeFreeDaySleepCard()
                        ForgeGoalsContextCard("sleep")
                    }
                }
            }
        }
        ForgeArrangeHint()
        ForgeArrangeFoot(arrange)
    }
    // Upkeep at the foot behind one quiet link, only while there is something to look after (iOS `ForgeSleepPeriodsLink`).
    SleepPeriodsLink(viewModel)
}

/**
 * The note while last night is not on screen yet: syncing, being worked out, a failed sync, no sync since the day
 * began, or no night found. The shared core decides and words it (`CoreSleepFreshness`), as on iOS.
 */
@Composable
internal fun SleepFreshnessCard(viewModel: com.noop.ui.AppViewModel, latestWakeTs: Long?, embedded: Boolean = false) {
    val live = rememberLive(viewModel) { it.steady() }
    val syncing = rememberDebouncedSyncing(live.backfilling)
    val note by produceState<com.noop.core.CoreSleepFreshness.Note?>(null, latestWakeTs, syncing, live.analyzingHistory,
                                                                      live.lastSyncAt, live.lastSyncError, live.syncChunksThisSession) {
        value = withContext(Dispatchers.IO) {
            com.noop.core.CoreSleepFreshness.note(latestWakeTs, syncing, live.analyzingHistory, live.lastSyncAt,
                                                  live.lastSyncError != null, live.syncChunksThisSession)
        }
    }
    val shown = note ?: return
    val icon = when (shown.status) {
        "syncing", "awaitingSync" -> Icons.Rounded.Sync
        "syncFailed" -> Icons.Rounded.SyncProblem
        "calculating" -> Icons.Rounded.Insights
        else -> Icons.Rounded.Bedtime
    }
    // Inside the Sleep head (iOS `ForgeSleepHead.statusLine`): the same note as its first line, over a hairline.
    if (embedded) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(icon, contentDescription = null, tint = Forge.colors.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(shown.title, style = Forge.type.subhead.copy(fontWeight = FontWeight.SemiBold), color = Forge.colors.text)
                    if (shown.message.isNotEmpty()) Text(shown.message, style = Forge.type.caption, color = Forge.colors.textSecondary)
                }
            }
            Box(Modifier.fillMaxWidth().height(ForgeMetrics.hairline).background(Forge.colors.divider))
        }
        return
    }
    ForgeCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, tint = Forge.colors.accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(ForgeMetrics.space3))
            Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space1)) {
                Text(shown.title, style = Forge.type.headline, color = Forge.colors.text)
                if (shown.message.isNotEmpty()) {
                    Text(shown.message, style = Forge.type.subhead, color = Forge.colors.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun SleepShortcut(@androidx.annotation.StringRes title: Int, icon: androidx.compose.ui.graphics.vector.ImageVector,
                          onClick: () -> Unit) {
    // A quiet capsule, as iOS's shortcuts: bare words beside a card did not read as something to tap.
    TextButton(onClick = onClick, shape = CircleShape, colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
        containerColor = Forge.colors.inset)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = Forge.colors.rest)
        Spacer(Modifier.width(ForgeMetrics.space2))
        Text(stringResource(title), style = Forge.type.caption.copy(fontWeight = FontWeight.SemiBold), color = Forge.colors.rest)
    }
}
