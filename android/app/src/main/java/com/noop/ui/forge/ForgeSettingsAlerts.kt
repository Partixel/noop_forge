package com.noop.ui.forge

import com.noop.ui.TimeChip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.noop.notif.NotificationMigration
import com.noop.ui.BuzzPatternButton
import com.noop.ui.notificationAppLabel
import com.noop.ui.TestIconButton
import androidx.compose.foundation.layout.Arrangement
import com.noop.notif.WristAlertPolicy
import com.noop.notif.NotifPrefs
import com.noop.notif.PhoneCallAlerts
import com.noop.ui.WristChannelShortcut
import com.noop.notif.StressCheckInNotifier
import com.noop.notif.ScheduledReportNotifier
import com.noop.notif.InactivityNotifier
import com.noop.notif.IllnessAlertNotifier
import com.noop.notif.BatteryAlertNotifier
import com.noop.alarm.WindDownScheduler
import android.Manifest
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.noop.core.CoreTrainingReminders
import com.noop.notif.SessionRatingReminderWorker
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.ScrollState
import android.content.Context
import android.widget.Toast
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.R
import com.noop.analytics.ClockFormat
import com.noop.core.CoreRhythm
import com.noop.notif.QuietHoursDnd
import com.noop.notif.ReportAnswerNotifier
import com.noop.notif.TrainingLoadNotifier
import com.noop.notif.WristAlertAccess
import com.noop.ui.AppViewModel
import com.noop.ui.CoachSettingsScreen
import com.noop.ui.CoachSettingsSection
import com.noop.ui.CoachViewModel
import com.noop.ui.coachSectionTitle
import com.noop.ui.BiofeedbackPrefs
import com.noop.ui.ClockPrefs
import com.noop.ui.DoubleTapAction
import com.noop.ui.HapticPrefs
import com.noop.ui.HrCeilingPrefs
import com.noop.ui.InactivityPrefs
import com.noop.ui.MomentsStore
import com.noop.ui.NoopPrefs
import com.noop.ui.NotificationAccessPrompt
import com.noop.ui.Palette
import com.noop.ui.ProfileStore
import com.noop.ui.RhythmConsent
import com.noop.ui.cycleOptInApplies
import com.noop.ui.rememberEnabledChannels
import com.noop.ui.rememberWristAlertsEnabled
import com.noop.ui.watchActive
import com.noop.core.CoreFasting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

// Fork (DX23876), Android Settings parity, package 3: the two Settings pages iOS builds from `AutomationsView`, Strap
// Actions and Notifications, as Forge pages made of the shared Settings blocks. Every control of the classic
// Automations screen has a home here, on the page iOS puts it on; the per-app wrist alerts (Android only) stay one row
// away. The rules behind the heart-rate ceiling and the Training Load alert are the core's (`CoreAlerts`).

// MARK: - Strap Actions

@Composable
internal fun SettingsShortcutTarget(scroll: ScrollState, jumpToCard: Boolean, content: @Composable () -> Unit) {
    // Only shortcut navigation jumps to the card. Preserve manual scrolling on Back and rotation.
    var jumpPending by rememberSaveable { mutableStateOf(jumpToCard) }
    var cardTop by remember { mutableStateOf<Int?>(null) }
    val anchor = if (jumpPending) Modifier.onGloballyPositioned {
        cardTop = it.positionInParent().y.toInt()
    } else Modifier
    Box(anchor) { content() }
    if (jumpPending) {
        LaunchedEffect(cardTop) {
            val top = cardTop ?: return@LaunchedEffect
            scroll.scrollTo(top)
            jumpPending = false
        }
    }
}

/** Strap gestures and nap detection. */
@Composable
internal fun StrapActionsSection(
    viewModel: AppViewModel,
    onOpen: (ForgeSettingsSub) -> Unit,
    onOpenPage: (ForgeSettingsPage) -> Unit,
) {
    DoubleTapCard(viewModel)
    val master = rememberWristAlertsEnabled()
    SettingsCard(null, null) {
        LinkRow(stringResource(R.string.forge_tap_setting), null,
                trailingIcon = Icons.Rounded.OpenInNew) { onOpenPage(ForgeSettingsPage.Training) }
        RowDivider()
        LinkRow(
            stringResource(R.string.notif_phone_calls),
            null,
            trailingIcon = Icons.Rounded.OpenInNew,
        ) { onOpenPage(ForgeSettingsPage.WristAlerts) }
        RowDivider()
        LinkRow(
            stringResource(R.string.notif_manage_app_alerts),
            if (master) null else stringResource(R.string.wrist_master_off),
            trailingIcon = Icons.Rounded.OpenInNew,
        ) {
            if (master) onOpen(ForgeSettingsSub.WristAlerts) else onOpenPage(ForgeSettingsPage.WristAlerts)
        }
        LegacyAlertsRow()
    }
}

@Composable
private fun doubleTapLabel(action: DoubleTapAction): String = stringResource(when (action) {
    DoubleTapAction.NONE -> R.string.fsp3_dt_none
    DoubleTapAction.BUZZ_BACK -> R.string.fsp3_dt_buzz_back
    DoubleTapAction.MARK_MOMENT -> R.string.fsp3_dt_mark_moment
    DoubleTapAction.SLEEP_MARK -> R.string.fsp3_dt_sleep_mark
    DoubleTapAction.HAPTIC_CLOCK -> R.string.fsp3_dt_haptic_clock
})

@Composable
private fun DoubleTapCard(viewModel: AppViewModel) {
    val context = LocalContext.current
    val live = rememberLive(viewModel) { it.steady() }
    val action by viewModel.doubleTapAction.collectAsStateWithLifecycle()
    var moments by remember { mutableStateOf(MomentsStore.all(context)) }
    SettingsCard(stringResource(R.string.l10n_automations_screen_double_tap_8d2f1646), stringResource(R.string.fsp3_dt_blurb),
                 active = action != DoubleTapAction.NONE) {
        SettingRow(stringResource(R.string.l10n_automations_screen_when_i_double_tap_a1f1e04d)) {
            MenuPicker(doubleTapLabel(action), DoubleTapAction.entries.toList(), label = { doubleTapLabel(it) },
                       onSelect = { viewModel.setDoubleTapAction(it) })
        }
        RowDivider()
        val bonded = live.bonded
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val canTest = bonded && action != DoubleTapAction.NONE
            TextButton(onClick = { viewModel.testDoubleTapAction() }, enabled = canTest) {
                Text(stringResource(R.string.l10n_automations_screen_test_action_266df314),
                     color = if (canTest) Forge.colors.accent else Forge.colors.textSecondary.copy(alpha = 0.5f))
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(ForgeMetrics.space2).background(if (bonded) ForgeTokens.Color.systemGreen.resolve() else ForgeTokens.Color.systemOrange.resolve(), CircleShape))
            Spacer(Modifier.width(ForgeMetrics.space2))
            Text(stringResource(if (bonded) R.string.fsp3_dt_bonded else R.string.forge_w_strap_not_connected),
                 style = Forge.type.footnote, color = Forge.colors.textSecondary)
        }
        if (moments.isNotEmpty()) {
            RowDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.fsp3_dt_moments).uppercase(), style = Forge.type.footnote, color = Forge.colors.textSecondary,
                     modifier = Modifier.weight(1f))
                TextButton(onClick = { MomentsStore.clear(context); moments = emptyList() }) {
                    Text(stringResource(R.string.l10n_workouts_screen_clear_719ea396), color = Forge.colors.accent)
                }
            }
            val pattern = "EEE d MMM · " + ClockFormat.hourMinutePattern(ClockPrefs.uses24Hour(context))
            val format = remember(pattern) { java.text.SimpleDateFormat(pattern, Locale.getDefault()) }
            moments.takeLast(5).reversed().forEach {
                Text(format.format(Date(it)), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            }
        }
    }
}

@Composable
private fun HealthWristCard(viewModel: AppViewModel, master: Boolean) {
    val context = LocalContext.current
    val profile = remember { ProfileStore.from(context.applicationContext) }
    val ceilingOn by viewModel.zoneCoaching.collectAsStateWithLifecycle()
    val confirmRecovery by viewModel.zoneCoachRecovery.collectAsStateWithLifecycle()
    // The ceiling settings are plain preferences; one counter re-reads them after a change.
    var revision by remember { mutableIntStateOf(0) }
    fun change(block: () -> Unit) { block(); revision++ }
    SettingsCard(stringResource(R.string.nav_health), null,
                 active = master && ceilingOn) {
        ToggleRow(stringResource(R.string.fsp3_hc_ceiling), stringResource(R.string.fsp3_hc_ceiling_help), ceilingOn, enabled = master) {
            viewModel.setZoneCoaching(it)
        }
        if (ceilingOn) Column(Modifier.fillMaxWidth().alpha(if (master) 1f else Palette.disabledOpacity)) {
            val mode = remember(context, revision) { HrCeilingPrefs.mode(context) }
            val zone = remember(context, revision) { HrCeilingPrefs.allowedZone(context) }
            val fixed = remember(context, revision) { HrCeilingPrefs.fixedBpm(context) }
            RowDivider()
            SettingRow(stringResource(R.string.fsp3_hc_source)) {
                MenuPicker(master, stringResource(if (mode == HrCeilingPrefs.BPM) R.string.fsp3_hc_source_bpm else R.string.fsp3_hc_source_zone),
                           listOf(HrCeilingPrefs.ZONE, HrCeilingPrefs.BPM),
                           label = { stringResource(if (it == HrCeilingPrefs.BPM) R.string.fsp3_hc_source_bpm else R.string.fsp3_hc_source_zone) },
                           onSelect = { m -> change { HrCeilingPrefs.setMode(context, m) } })
            }
            Help(stringResource(R.string.fsp3_hc_source_help))
            RowDivider()
            if (mode == HrCeilingPrefs.ZONE) {
                SettingRow(stringResource(R.string.fsp3_hc_max_zone)) {
                    MenuPicker(master, stringResource(R.string.fsp1_hz_zone, zone), (1..4).toList(),
                               label = { stringResource(R.string.fsp1_hz_zone, it) },
                               onSelect = { z -> change { HrCeilingPrefs.setAllowedZone(context, z) } })
                }
                Help(stringResource(R.string.fsp3_hc_max_zone_help))
            } else {
                SettingRow(stringResource(R.string.fsp3_hc_ceiling)) {
                    Stepper("$fixed ${stringResource(R.string.fsp3_hc_bpm)}", enabled = master,
                            onMinus = { change { HrCeilingPrefs.setFixedBpm(context, fixed - 1) } },
                            onPlus = { change { HrCeilingPrefs.setFixedBpm(context, fixed + 1) } })
                }
                Help(stringResource(R.string.fsp3_hc_fixed_help))
            }
            RowDivider()
            val reminder = remember(context, revision) { HrCeilingPrefs.reminderMode(context) }
            SettingRow(stringResource(R.string.fsp3_hc_frequency)) {
                MenuPicker(master, stringResource(if (reminder == HrCeilingPrefs.EVERY_TWO_SECONDS) R.string.fsp3_hc_frequency_two else R.string.fsp1_hz_standard),
                           listOf(HrCeilingPrefs.STANDARD, HrCeilingPrefs.EVERY_TWO_SECONDS),
                           label = { stringResource(if (it == HrCeilingPrefs.EVERY_TWO_SECONDS) R.string.fsp3_hc_frequency_two else R.string.fsp1_hz_standard) },
                           onSelect = { m -> change { HrCeilingPrefs.setReminderMode(context, m) } })
            }
            Help(stringResource(R.string.fsp3_hc_frequency_help))
            RowDivider()
            val scope = remember(context, revision) { HrCeilingPrefs.scope(context) }
            SettingRow(stringResource(R.string.fsp3_hc_monitor)) {
                MenuPicker(master, stringResource(if (scope == HrCeilingPrefs.WORKOUT) R.string.fsp3_hc_monitor_workout else R.string.forge_rating_reminder_always),
                           listOf(HrCeilingPrefs.ALWAYS, HrCeilingPrefs.WORKOUT),
                           label = { stringResource(if (it == HrCeilingPrefs.WORKOUT) R.string.fsp3_hc_monitor_workout else R.string.forge_rating_reminder_always) },
                           onSelect = { m -> change { HrCeilingPrefs.setScope(context, m) } })
            }
            Help(stringResource(R.string.fsp3_hc_monitor_help))
            RowDivider()
            // Android only (A-22): the switch that used to read "Recovery buzz" keeps the wearer's choice. The iPhone
            // always confirms a recovery.
            ToggleRow(stringResource(R.string.fsp3_hc_recovery), stringResource(R.string.fsp3_hc_recovery_help), confirmRecovery, enabled = master) {
                viewModel.setZoneCoachRecovery(it)
            }
            RowDivider()
            // The value the wearer crosses comes from the core, from the zones in force or the fixed value.
            var buzzAt by remember { mutableStateOf<Int?>(null) }
            val zoneKey = profile.hrZoneSet.zones.map { it.lower }
            LaunchedEffect(mode, zone, fixed, profile.hrMax, zoneKey) {
                buzzAt = withContext(Dispatchers.Default) { HrCeilingPrefs.buzzAtBpm(context, profile) }
            }
            buzzAt?.let {
                Text(stringResource(R.string.fsp3_hc_buzz_at, it), style = Forge.type.bodyNumber, color = Forge.colors.accent,
                     modifier = Modifier.padding(vertical = ForgeMetrics.space1))
            }
            Text(stringResource(R.string.fsp3_hc_disclaimer), style = Forge.type.footnote, color = Forge.colors.textSecondary,
                 modifier = Modifier.padding(vertical = ForgeMetrics.space1))
        }
    }
}

@Composable
private fun DependentSettings(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = ForgeMetrics.space4)) { content() }
}

/** The explaining line under a picker or stepper row, as iOS prints it beneath the row's label. */
@Composable
private fun Help(text: String) {
    Text(text, style = Forge.type.footnote, color = Forge.colors.textTertiary, modifier = Modifier.padding(bottom = ForgeMetrics.space1))
}

// MARK: - Notifications

@Composable
private fun PhoneCallAlertRow(viewModel: AppViewModel, master: Boolean) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(PhoneCallAlerts.enabled(context)) }
    LifecycleResumeEffect(context) {
        enabled = PhoneCallAlerts.enabled(context)
        onPauseOrDispose { }
    }
    fun save(value: Boolean) {
        NotifPrefs.setBool(context, NotifPrefs.PHONE_CALLS, value)
        enabled = value
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        save(granted)
        if (!granted) Toast.makeText(context, R.string.notif_phone_denied, Toast.LENGTH_LONG).show()
    }
    val title = stringResource(R.string.notif_phone_calls)
    ToggleRow(title, null, enabled, enabled = master) { requested ->
        if (requested && !PhoneCallAlerts.granted(context)) permission.launch(Manifest.permission.READ_PHONE_STATE)
        else save(requested)
    }
    if (enabled) {
        var pattern by remember(context) { mutableStateOf(PhoneCallAlerts.pattern(context)) }
        val live = rememberLive(viewModel) { it.steady() }
        Row(
            modifier = Modifier.padding(bottom = ForgeMetrics.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2),
        ) {
            BuzzPatternButton(pattern, master, title, phone = true) {
                PhoneCallAlerts.setPattern(context, it)
                pattern = it
            }
            if (live.connected && live.bonded) {
                TestIconButton(master, title) { viewModel.buzzWristAlert(pattern.loops) }
            }
        }
    }
}

@Composable
private fun LegacyAlertsRow() {
    val context = LocalContext.current
    var defaults by remember(context) { mutableStateOf(NotificationMigration.activeDefaults(context)) }
    LifecycleResumeEffect(context) {
        defaults = NotificationMigration.activeDefaults(context)
        onPauseOrDispose { }
    }
    if (defaults.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.notif_legacy_settings)
    RowDivider()
    LinkRow(title, null) { open = true }
    if (!open) return
    var disabled by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.notif_legacy_help))
                defaults.forEach { key ->
                    val label = when (key) {
                        NotificationMigration.VOIP -> stringResource(R.string.notif_legacy_voip)
                        NotificationMigration.ALARMS -> stringResource(R.string.notif_legacy_alarms)
                        else -> remember(context, key) {
                            notificationAppLabel(context.packageManager, key.removePrefix(NotifPrefs.APP_DEFAULT_PATTERN))
                        }
                    }
                    ToggleRow(label, null, key !in disabled) { checked ->
                        disabled = ArrayList(disabled).apply { if (checked) remove(key) else add(key) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                NotificationMigration.disableDefaults(context, disabled.toSet())
                defaults = NotificationMigration.activeDefaults(context)
                open = false
            }) { Text(stringResource(R.string.forge_training_save)) }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(R.string.forge_cancel)) }
        },
    )
}

@Composable
internal fun WristAlertsSection(
    viewModel: AppViewModel,
    onOpen: (ForgeSettingsSub) -> Unit,
    onOpenPage: (ForgeSettingsPage) -> Unit,
) {
    val context = LocalContext.current
    val master = rememberWristAlertsEnabled()
    var accessPrompt by rememberSaveable { mutableStateOf(false) }
    val accessSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (NotifPrefs.getBool(context, NotifPrefs.MASTER, false) && WristAlertAccess.granted(context)) {
            onOpen(ForgeSettingsSub.WristAlerts)
        }
    }
    if (accessPrompt) {
        NotificationAccessPrompt(onDismiss = { accessPrompt = false }) { accessSettings.launch(it) }
    }
    WristAlertsCard(viewModel, master, onOpenStrap = { onOpenPage(ForgeSettingsPage.Strap) }) { requested ->
        NotifPrefs.setBool(context, NotifPrefs.MASTER, requested)
    }
    val count = rememberEnabledChannels()
    SettingsCard(null, null) {
        PhoneCallAlertRow(viewModel, master)
        RowDivider()
        LinkRow(
            stringResource(R.string.notif_manage_app_alerts),
            pluralStringResource(R.plurals.notif_channels_enabled, count, count),
            enabled = master,
        ) {
            if (WristAlertAccess.granted(context)) onOpen(ForgeSettingsSub.WristAlerts)
            else accessPrompt = true
        }
        LegacyAlertsRow()
    }
    HealthWristCard(viewModel, master)
    SettingsCard(null, null) {
        NotificationShortcut(NotificationTarget.TargetZone, R.string.training_wrist_alerts)
        RowDivider()
        FeatureShortcut(R.string.breathing_wrist_alerts) { close ->
            ForgeSceneBackdrop(ForgeBackdrop.Sky) {
                Hosted(stringResource(R.string.nav_breathe), close) {
                    com.noop.ui.BreatheScreen(viewModel, showWristAlert = true)
                }
            }
        }
    }
}

private data class TrainingCue(val key: String, val label: Int, val help: Int)

private val trainingCues = listOf(
    TrainingCue(HapticPrefs.TARGET_ZONE, R.string.target_zone_wrist_alerts, R.string.target_zone_wrist_help),
    TrainingCue(HapticPrefs.INTERVALS, R.string.haptics_intervals_label, R.string.fsp3_haptics_intervals_help),
    TrainingCue(HapticPrefs.LIVE_SESSION, R.string.haptics_live_session_label, R.string.fsp3_haptics_live_help),
    TrainingCue(HapticPrefs.WORKOUT, R.string.haptics_workout_label, R.string.fsp3_haptics_workout_help),
)

@Composable
internal fun TrainingWristCard() {
    val master = rememberWristAlertsEnabled()
    val context = LocalContext.current
    val cues = remember(context) {
        trainingCues.map { it to mutableStateOf(HapticPrefs.enabled(context, it.key)) }
    }
    SettingsCard(stringResource(R.string.l10n_notifications_settings_screen_wrist_alerts_75581d51),
                 if (master) null else stringResource(R.string.training_wrist_disabled),
                 active = master && cues.any { it.second.value }) {
        WristAlertsShortcut(master)
        if (!master) RowDivider()
        cues.forEachIndexed { index, (cue, checked) ->
            if (index > 0) RowDivider()
            ToggleRow(stringResource(cue.label), stringResource(cue.help), checked.value, enabled = master) {
                checked.value = it
                HapticPrefs.setEnabled(context, cue.key, it)
            }
        }
    }
}

enum class NotificationTarget(val page: ForgeSettingsPage) {
    Training(ForgeSettingsPage.Training),
    Goals(ForgeSettingsPage.Goals),
    TargetZone(ForgeSettingsPage.Training),
}

@Composable
internal fun NotificationShortcut(target: NotificationTarget, label: Int) {
    FeatureShortcut(label) { close ->
        ForgeSettings(viewModel<AppViewModel>(), onClose = close, initialPage = target.page, notificationTarget = target)
    }
}

@Composable
internal fun WristAlertsShortcut(master: Boolean) {
    FeatureShortcut(R.string.l10n_notifications_settings_screen_enable_wrist_alerts_462b9e0f, showLink = !master) { close ->
        ForgeSettings(viewModel<AppViewModel>(), onClose = close, initialPage = ForgeSettingsPage.WristAlerts)
    }
}

@Composable
internal fun FeatureShortcut(
    label: Int,
    showLink: Boolean = true,
    title: String = stringResource(label),
    detail: String? = null,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    // Keep the open page in place when enabling alerts hides its shortcut.
    if (showLink) LinkRow(title, detail, trailingIcon = Icons.Rounded.OpenInNew) { open = true }
    if (open) {
        val close = { open = false }
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            content(close)
        }
    }
}

@Composable
internal fun NotificationsSection(viewModel: AppViewModel, onOpen: (ForgeSettingsSub) -> Unit) {
    NotificationsOffCard()
    // How much the app says on its own leads the page: every voice below asks it first (iOS `CounterpartSettingsEntry.dial`).
    SettingsCard(title = null, blurb = null) {
        // How much the app says on its own: the coach's topic (ForgeMenuHues).
        TileLinkRow(androidx.compose.material.icons.Icons.Rounded.Forum, MenuTopic.coach.color(),
                    stringResource(R.string.conv_dial_title), stringResource(R.string.conv_dial_entry_sub)) {
            onOpen(ForgeSettingsSub.ConversationDial)
        }
    }
    // With a watch as the active device there is no strap to buzz or charge: the battery alerts stay out, as on iOS.
    if (!viewModel.watchActive()) BatteryCard(viewModel)
    DailyReportsCard()
    HealthAlertsCard(viewModel, onOpen)
    ReportNotificationsCard()
    SettingsCard(null, null) {
        NotificationShortcut(NotificationTarget.Training, R.string.training_notifications)
        RowDivider()
        FeatureShortcut(R.string.food_reminder_channel) { close ->
            ForgeSceneBackdrop(ForgeBackdrop.Sky) {
                var setup by rememberSaveable { mutableStateOf(false) }
                androidx.activity.compose.BackHandler(setup) { setup = false }
                if (setup) ForgeFoodSetupPage { setup = false }
                else ForgeFoodDataPage(onBack = close, onSetup = { setup = true }, showNotifications = true)
            }
        }
        RowDivider()
        LinkRow(stringResource(R.string.l10n_smart_alarm_screen_wind_down_nudge_5ca87a0f), null,
                trailingIcon = Icons.Rounded.OpenInNew) { SleepArrival.requestWindDown() }
        RowDivider()
        FeatureShortcut(R.string.forge_body_title) { close ->
            ForgeSceneBackdrop(ForgeBackdrop.Sky) {
                var weight by rememberSaveable { mutableStateOf(false) }
                androidx.activity.compose.BackHandler(weight) { weight = false }
                if (weight) ForgeWeightPage { weight = false }
                else ForgeBodyPage(onBack = close, onOpenWeight = { weight = true }, showNotifications = true)
            }
        }
        RowDivider()
        FeatureShortcut(R.string.journal_reminders) { close ->
            JournalNotificationDestination(viewModel, close)
        }
        RowDivider()
        NotificationShortcut(NotificationTarget.Goals, R.string.goal_notifications)
        RowDivider()
        CoachContactShortcut()
    }
}

@Composable
private fun CoachContactShortcut() {
    val section = CoachSettingsSection.Contact
    val title = coachSectionTitle(section) ?: stringResource(R.string.notif_own_coach)
    FeatureShortcut(R.string.notif_own_coach, title = title) { close ->
        ForgeSceneBackdrop(ForgeBackdrop.Sky) {
            Hosted(title, close) {
                CoachSettingsScreen(viewModel<CoachViewModel>(), section = section)
            }
        }
    }
}

@Composable
internal fun OngoingFastNotificationRow(controlsEnabled: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(FastingNotification.enabled(context)) }
    val toggle = rememberNotificationToggle(change = { value ->
        enabled = value
        com.noop.ui.NoopPrefs.of(context).edit().putBoolean(FastingNotification.ENABLED, value).apply()
        scope.launch(Dispatchers.IO) { FastingStartWorker.refresh(context, notify = false) }
    })
    ToggleRow(stringResource(R.string.fast_ongoing_notification), null, enabled, enabled = controlsEnabled, onChange = toggle)
    if (enabled && controlsEnabled) WristChannelShortcut(FastingNotification.CHANNEL)
}

@Composable
internal fun FastReminderRows(start: Boolean, controlsEnabled: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = com.noop.ui.NoopPrefs.of(context)
    val key = if (start) CoreFasting.START else CoreFasting.END
    val label = if (start) R.string.fast_start_alert else R.string.fast_end_alert
    var enabled by remember(key) { mutableStateOf(prefs.getBoolean(key, false)) }
    var minutes by remember(key) { mutableStateOf(prefs.getInt("$key.minutes", 15)) }
    fun save(on: Boolean, lead: Int) {
        enabled = on
        minutes = lead.coerceIn(0, 720)
        prefs.edit().putBoolean(key, enabled).putInt("$key.minutes", minutes).apply()
        scope.launch(Dispatchers.IO) { FastingStartWorker.refresh(context) }
    }
    val toggle = rememberNotificationToggle(change = { save(it, minutes) })
    ToggleRow(stringResource(label), null, enabled, enabled = controlsEnabled, onChange = toggle)
    if (enabled) {
        GoalStepper(stringResource(R.string.fast_alert_lead), stringResource(R.string.forge_plan_minutes, minutes),
            { save(true, minutes - 5) }, { save(true, minutes + 5) }, enabled = controlsEnabled)
        if (controlsEnabled) WristChannelShortcut(FastingNotification.CHANNEL)
    }
}

@Composable
internal fun FoodReminderRows() {
    val context = LocalContext.current
    val prompt = rememberNotificationToggle()
    for ((key, label) in listOf(
        FoodReminders.MORNING to R.string.food_reminder_morning,
        FoodReminders.EVENING to R.string.food_reminder_evening,
    )) {
        var enabled by remember(key) { mutableStateOf(FoodReminders.on(context, key)) }
        ToggleRow(stringResource(label), null, enabled) { value ->
            enabled = value
            prompt(value)
            FoodReminders.set(context, key, value)
        }
        if (enabled) WristChannelShortcut(FoodReminderWorker.CHANNEL)
    }
}

@Composable
internal fun SleepAlertsCard(viewModel: AppViewModel, onAlarms: () -> Unit) {
    val wake = rememberTomorrowWake(viewModel)
    val clock = rememberClockFormatter()
    val windDown by viewModel.windDownEnabled.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val detail = if (windDown) {
        val store = remember(context) { com.noop.alarm.WindDownStore.from(context) }
        val reminder = wake.minusMinutes((store.sleepNeedMinutes + store.leadMinutes).toLong())
        stringResource(R.string.forge_sl_reminder_at, reminder.format(clock))
    } else null
    SettingsCard(stringResource(R.string.nav_notifications), detail, active = windDown) {
        SmartAlarmRow(rememberAlarmStatement(viewModel)?.row.orEmpty(), onAlarms)
        RowDivider()
        ToggleRow(
            stringResource(R.string.l10n_smart_alarm_screen_wind_down_nudge_5ca87a0f),
            com.noop.core.StudioText.t("A calm evening reminder, timed from your wake time and usual sleep need. It's a suggestion, not an alarm."),
            windDown,
            onChange = viewModel::setWindDownEnabled,
        )
        if (windDown) WristChannelShortcut(WindDownScheduler.CHANNEL_ID)
    }
}

@Composable
private fun WristAlertsCard(
    viewModel: AppViewModel,
    master: Boolean,
    onOpenStrap: () -> Unit,
    onMasterChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    // Without "Keep connected in the background" the link to the strap ends when NOOP closes, and every wrist alert
    // with it. Read again on resume, since the switch sits on the Strap page.
    var background by remember { mutableStateOf(NoopPrefs.backgroundConnection(context)) }
    LifecycleResumeEffect(context) {
        background = NoopPrefs.backgroundConnection(context)
        onPauseOrDispose { }
    }
    SettingsCard(null, null) {
        ToggleRow(stringResource(R.string.l10n_notifications_settings_screen_enable_wrist_alerts_462b9e0f),
                  stringResource(R.string.fsp3_wrist_master_help), master, onChange = onMasterChange)
        com.noop.ui.WristAlertStatus(viewModel)
        if (master && !background) {
            RowDivider()
            LinkRow(stringResource(R.string.l10n_settings_screen_keep_connected_in_the_background_44499d45),
                    stringResource(R.string.wrist_background_off), onClick = onOpenStrap)
        }
        RowDivider()
        WristAlertBehaviour(enabled = master)
    }
}

@Composable
private fun WristAlertBehaviour(enabled: Boolean) {
    val context = LocalContext.current
    var worn by remember { mutableStateOf(NotifPrefs.getBool(context, NotifPrefs.WORN, true)) }
    ToggleRow(stringResource(R.string.l10n_notifications_settings_screen_only_buzz_when_worn_6211cee3),
              null, worn, enabled = enabled) {
        worn = it
        NotifPrefs.setBool(context, NotifPrefs.WORN, it)
    }

}

@Composable
internal fun QuietHoursSection() {
    val context = LocalContext.current
    var quiet by remember { mutableStateOf(NotifPrefs.getBool(context, NotifPrefs.QUIET, false)) }
    var followDnd by remember { mutableStateOf(NotifPrefs.getBool(context, NotifPrefs.FOLLOW_DND, false)) }
    var dnd by remember { mutableStateOf(QuietHoursDnd.enabled(context)) }
    var prompt by rememberSaveable { mutableStateOf(false) }
    fun changeDnd(requested: Boolean) {
        dnd = QuietHoursDnd.setEnabled(context, requested)
        if (dnd != requested) Toast.makeText(context, R.string.quiet_dnd_error, Toast.LENGTH_LONG).show()
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        changeDnd(QuietHoursDnd.granted(context))
    }
    LifecycleResumeEffect(context) {
        dnd = QuietHoursDnd.enabled(context)
        QuietHoursDnd.refresh(context)
        onPauseOrDispose { }
    }
    SettingsCard(null, null) {
        ToggleRow(stringResource(R.string.l10n_notifications_settings_screen_quiet_hours_706b24d0),
                  stringResource(R.string.notif_quiet_detail), quiet) {
            quiet = it
            NotifPrefs.setBool(context, NotifPrefs.QUIET, it)
            QuietHoursDnd.refresh(context)
        }
    }
    SettingsCard(null, null) { QuietHoursRows(enabled = quiet) }
    SettingsCard(stringResource(R.string.quiet_dnd_heading), null) {
        ToggleRow(stringResource(R.string.wrist_follow_dnd), stringResource(R.string.wrist_follow_dnd_help),
                  followDnd, enabled = quiet) {
            followDnd = it
            NotifPrefs.setBool(context, NotifPrefs.FOLLOW_DND, it)
        }
        RowDivider()
        ToggleRow(stringResource(R.string.quiet_dnd), stringResource(R.string.quiet_dnd_detail), dnd, enabled = quiet) {
            if (it && !QuietHoursDnd.granted(context)) prompt = true else changeDnd(it)
        }
        RowDivider()
        LinkRow(stringResource(R.string.quiet_dnd_schedule), null, enabled = quiet && dnd,
                trailingIcon = Icons.Rounded.OpenInNew) {
            if (!QuietHoursDnd.openSchedule(context)) {
                Toast.makeText(context, R.string.quiet_dnd_error, Toast.LENGTH_LONG).show()
            }
        }
    }
    if (prompt) {
        AlertDialog(
            onDismissRequest = { prompt = false },
            title = { Text(stringResource(R.string.quiet_dnd_access)) },
            text = { Text(stringResource(R.string.quiet_dnd_explanation)) },
            confirmButton = {
                TextButton(onClick = {
                    prompt = false
                    if (!QuietHoursDnd.openSettings(context) { settings.launch(it) }) {
                        Toast.makeText(context, R.string.quiet_dnd_error, Toast.LENGTH_LONG).show()
                    }
                }) { Text(stringResource(R.string.onboarding_cta_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { prompt = false }) { Text(stringResource(R.string.forge_cancel)) }
            },
        )
    }
}

@Composable
private fun QuietHoursRows(enabled: Boolean) {
    val context = LocalContext.current
    var followsSleep by remember { mutableStateOf(WristAlertPolicy.followsSleep(context)) }
    ToggleRow(stringResource(R.string.notif_quiet_follow_sleep), stringResource(R.string.notif_quiet_follow_sleep_help),
              followsSleep, enabled = enabled) {
        followsSleep = it
        CoreRhythm.setQuietFollowsSleep(context, it)
        QuietHoursDnd.refresh(context)
    }
    RowDivider()
    val controls = Modifier.fillMaxWidth().alpha(if (enabled) 1f else Palette.disabledOpacity)
    if (followsSleep) {
        var lead by remember { mutableIntStateOf(WristAlertPolicy.bedtimeLead(context)) }
        fun adjust(delta: Int) {
            val value = (lead + delta).coerceIn(0, WristAlertPolicy.MAX_LEAD)
            if (lead == value) return
            lead = value
            NotifPrefs.setInt(context, NotifPrefs.QUIET_LEAD, value)
            QuietHoursDnd.scheduleEdited(context)
        }
        Column(controls) {
            SettingRow(stringResource(R.string.quiet_lead)) {
                Stepper("$lead ${stringResource(R.string.forge_unit_min)}", enabled = enabled,
                    onMinus = { adjust(-WristAlertPolicy.LEAD_STEP) }, onPlus = { adjust(WristAlertPolicy.LEAD_STEP) })
            }
        }
        RowDivider()
        var detectWake by remember { mutableStateOf(WristAlertPolicy.endWhenAwake(context)) }
        var extra by remember { mutableIntStateOf(WristAlertPolicy.wakeExtension(context)) }
        ToggleRow(stringResource(R.string.quiet_end_awake), stringResource(R.string.quiet_end_awake_help),
                  detectWake, enabled = enabled) {
            detectWake = it
            NotifPrefs.setBool(context, NotifPrefs.QUIET_END_WHEN_AWAKE, it)
            QuietHoursDnd.refresh(context)
        }
        if (detectWake) {
            fun adjustLimit(delta: Int) {
                val value = (extra + delta).coerceIn(0, WristAlertPolicy.MAX_WAKE_EXTENSION)
                if (value == extra) return
                extra = value
                NotifPrefs.setInt(context, NotifPrefs.QUIET_WAKE_EXTENSION, value)
                QuietHoursDnd.scheduleEdited(context)
            }
            RowDivider()
            Column(controls) {
                SettingRow(stringResource(R.string.quiet_wake_limit)) {
                    Stepper("$extra ${stringResource(R.string.forge_unit_min)}", enabled = enabled,
                        onMinus = { adjustLimit(-WristAlertPolicy.WAKE_STEP) }, onPlus = { adjustLimit(WristAlertPolicy.WAKE_STEP) })
                }
            }
        }
        var window by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        LaunchedEffect(context) {
            window = withContext(Dispatchers.IO) { WristAlertPolicy.sleepWindow(context) }
        }
        // The window as the core draws it from the values on screen (`QuietHours.alertWindow`).
        val alert = remember(window, lead, detectWake, extra) {
            window?.let {
                WristAlertPolicy.quiet(context, lead = lead, endWhenAwake = detectWake, extension = extra, enabled = true)
            }
        }
        val start = alert?.start
        val end = alert?.end
        if (start != null && end != null) {
            val format = DateTimeFormatter.ofPattern(ClockFormat.hourMinutePattern(ClockPrefs.uses24Hour(context)))
            fun time(minute: Int) = LocalTime.of(minute / 60, minute % 60).format(format)
            if (detectWake) {
                RowDivider()
                Help(stringResource(R.string.quiet_wake_range, time(start), time(end)))
            } else Help("${time(start)} – ${time(end)}")
        }
    } else {
        var start by remember { mutableIntStateOf(NotifPrefs.getInt(context, NotifPrefs.QUIET_START, 22 * 60)) }
        var end by remember { mutableIntStateOf(NotifPrefs.getInt(context, NotifPrefs.QUIET_END, 7 * 60)) }
        Row(controls, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.l10n_notifications_settings_screen_from_3f66052a), style = Forge.type.body, color = Forge.colors.text)
            Spacer(Modifier.weight(1f))
            TimeChip(start, stringResource(R.string.notif_quiet_start), enabled = enabled) {
                start = it
                NotifPrefs.setInt(context, NotifPrefs.QUIET_START, it)
                QuietHoursDnd.scheduleEdited(context)
            }
            Text(stringResource(R.string.fsp3_in_to), style = Forge.type.body, color = Forge.colors.textSecondary,
                 modifier = Modifier.padding(horizontal = ForgeMetrics.space2))
            TimeChip(end, stringResource(R.string.notif_quiet_end), enabled = enabled) {
                end = it
                NotifPrefs.setInt(context, NotifPrefs.QUIET_END, it)
                QuietHoursDnd.scheduleEdited(context)
            }
        }
    }
}

@Composable
private fun InactivityIntervalRow(title: String, minutes: Int, onChange: (Int) -> Unit) {
    val range = InactivityPrefs.intervalMinutes
    val step = InactivityPrefs.INTERVAL_STEP_MIN
    SettingRow(title) {
        Stepper(
            "$minutes ${stringResource(R.string.forge_unit_min)}",
            onMinus = { onChange((minutes - step).coerceIn(range)) },
            onPlus = { onChange((minutes + step).coerceIn(range)) },
        )
    }
}

@Composable
private fun InactivityOptions() {
    val context = LocalContext.current
    var threshold by remember { mutableIntStateOf(InactivityPrefs.thresholdMinutes(context)) }
    var reNudge by remember { mutableIntStateOf(InactivityPrefs.reNudgeMinutes(context)) }
    var activeHours by remember { mutableStateOf(InactivityPrefs.activeHoursEnabled(context)) }
    var start by remember { mutableIntStateOf(InactivityPrefs.activeStartMinutes(context)) }
    var end by remember { mutableIntStateOf(InactivityPrefs.activeEndMinutes(context)) }
    Help(stringResource(R.string.fsp3_in_blurb))
    RowDivider()
    InactivityIntervalRow(stringResource(R.string.l10n_automations_screen_sitting_for_e464c472), threshold) {
        threshold = it
        InactivityPrefs.setInt(context, InactivityPrefs.THRESHOLD_MIN, it)
    }
    Help(stringResource(R.string.fsp3_in_sitting_help))
    RowDivider()
    InactivityIntervalRow(stringResource(R.string.l10n_automations_screen_re_nudge_every_646023cd), reNudge) {
        reNudge = it
        InactivityPrefs.setInt(context, InactivityPrefs.RENUDGE_MIN, it)
    }
    Help(stringResource(R.string.fsp3_in_renudge_help))
    RowDivider()
    ToggleRow(stringResource(R.string.l10n_automations_screen_only_during_active_hours_29c53fc9),
              stringResource(R.string.fsp3_in_active_help), activeHours) {
        activeHours = it; InactivityPrefs.setBool(context, InactivityPrefs.ACTIVE_HOURS_ENABLED, it)
    }
    if (activeHours) {
        RowDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.l10n_automations_screen_from_3f66052a), style = Forge.type.body, color = Forge.colors.text)
            Spacer(Modifier.weight(1f))
            TimeChip(start, stringResource(R.string.fsp3_in_start_a11y)) { start = it; InactivityPrefs.setInt(context, InactivityPrefs.ACTIVE_START_MIN, it) }
            Text(stringResource(R.string.fsp3_in_to), style = Forge.type.body, color = Forge.colors.textSecondary,
                 modifier = Modifier.padding(horizontal = ForgeMetrics.space2))
            TimeChip(end, stringResource(R.string.fsp3_in_end_a11y)) { end = it; InactivityPrefs.setInt(context, InactivityPrefs.ACTIVE_END_MIN, it) }
        }
    }
}

/** A time of day as a chip that opens the clock picker (iOS's compact `DatePicker`), in the wearer's 12 or 24 hour clock. */
@Composable
private fun HealthAlertsCard(viewModel: AppViewModel, onOpen: (ForgeSettingsSub) -> Unit) {
    val context = LocalContext.current
    val profile = remember { ProfileStore.from(context.applicationContext) }
    val illnessWatch by viewModel.illnessWatchEnabled.collectAsStateWithLifecycle()
    val hidden by viewModel.cycleAwarenessHidden.collectAsStateWithLifecycle()
    val tracking by viewModel.cycleTrackingEnabled.collectAsStateWithLifecycle()
    var rhythm by remember { mutableStateOf(RhythmConsent.isEnabled(context)) }
    var stress by remember { mutableStateOf(BiofeedbackPrefs.checkInEnabled(context)) }
    var nudge by remember { mutableStateOf(BiofeedbackPrefs.autoNudge(context)) }
    var resonance by remember { mutableStateOf(BiofeedbackPrefs.useResonancePace(context)) }
    fun setAutomatic(value: Boolean) {
        nudge = value
        BiofeedbackPrefs.setAutoNudge(context, value)
    }
    val toggleNudge = rememberNotificationToggle(::setAutomatic) { granted ->
        if (stress) setAutomatic(granted)
    }
    // The watch stays on without the permission: its banner on Today needs none.
    val toggleIllness = rememberNotificationToggle(viewModel::setIllnessWatchEnabled) { viewModel.setIllnessWatchEnabled(true) }
    SettingsCard(
        stringResource(R.string.nav_health),
        null,
        active = illnessWatch || stress || tracking || rhythm,
    ) {
        ToggleRow(
            stringResource(R.string.l10n_automations_screen_illness_early_warning_453ab477),
            stringResource(R.string.fsp3_il_toggle_help),
            illnessWatch,
            onChange = toggleIllness,
        )
        if (illnessWatch) Help(stringResource(R.string.fsp3_il_blurb))
        if (illnessWatch) WristChannelShortcut(IllnessAlertNotifier.CHANNEL_ID)
        RowDivider()
        ToggleRow(stringResource(R.string.notif_stress_check_ins), stringResource(R.string.fsp3_hc_stress_help), stress) {
            stress = it
            BiofeedbackPrefs.setCheckInEnabled(context, it)
            if (!it) nudge = false
        }
        if (stress) {
            RowDivider()
            ToggleRow(stringResource(R.string.fsp3_hc_nudge), stringResource(R.string.fsp3_hc_nudge_help), nudge,
                      onChange = toggleNudge)
            if (nudge) WristChannelShortcut(StressCheckInNotifier.CHANNEL_ID)
            RowDivider()
            ToggleRow(stringResource(R.string.fsp3_hc_resonance), stringResource(R.string.fsp3_hc_resonance_help), resonance) {
                resonance = it; BiofeedbackPrefs.setUseResonancePace(context, it)
            }
        }
        RowDivider()
        // Not offered on a male profile (the cycle awareness reads a menstrual temperature shift); still shown while on,
        // so it can be turned off, as the Health tab gates its own offer.
        if (tracking || cycleOptInApplies(profile.sex)) {
            ToggleRow(stringResource(R.string.l10n_settings_screen_show_cycle_awareness_59709019), stringResource(R.string.fsp3_hi_show_help), !hidden) { show ->
                viewModel.setCycleAwarenessHidden(!show)
            }
            RowDivider()
            if (!hidden) {
                ToggleRow(stringResource(R.string.l10n_settings_screen_cycle_awareness_ffb94783), stringResource(R.string.fsp3_hi_cycle_help), tracking) {
                    viewModel.setCycleTrackingEnabled(it)
                }
                RowDivider()
                if (tracking) {
                    // The same switches as on the cycle page (same keys), so a reminder can be found where every
                    // other reminder lives.
                    FertileReminderToggles()
                    RowDivider()
                }
            }
        }
        ToggleRow(stringResource(R.string.fsp3_hi_rhythm), stringResource(R.string.fsp3_hi_rhythm_help), rhythm) {
            // Enabling only un-gates the experimental item; the screen still shows its consent note on first open.
            rhythm = it
            NoopPrefs.of(context).edit().putBoolean(RhythmConsent.KEY_ENABLED, it).apply()
        }
        if (rhythm) {
            RowDivider()
            SettingRow(stringResource(R.string.fsp3_hi_open)) {
                TextButton(onClick = { onOpen(ForgeSettingsSub.Rhythm) }) {
                    Text(stringResource(R.string.l10n_workout_start_open_cf9b7706), color = Forge.colors.accent)
                }
            }
        }
    }
}

@Composable
private fun BatteryCard(viewModel: AppViewModel) {
    val alerts by viewModel.batteryAlertsEnabled.collectAsStateWithLifecycle()
    val predictive by viewModel.predictiveBatteryAlertsEnabled.collectAsStateWithLifecycle()
    val toggle = rememberNotificationToggle(viewModel::setBatteryAlertsEnabled)
    SettingsCard(stringResource(R.string.l10n_devices_screen_battery_4a9be042), null, active = alerts) {
        ToggleRow(stringResource(R.string.l10n_automations_screen_notify_on_low_and_full_battery_d1903bb8),
                  stringResource(R.string.fsp3_ba_toggle_help), alerts, onChange = toggle)
        if (alerts) {
            RowDivider()
            ToggleRow(stringResource(R.string.l10n_automations_screen_predictive_runtime_warning_4d85f5a6),
                      stringResource(R.string.fsp3_ba_predictive_help), predictive) { viewModel.setPredictiveBatteryAlertsEnabled(it) }
            WristChannelShortcut(BatteryAlertNotifier.CHANNEL_ID)
        }
    }
}

@Composable
private fun DailyReportsCard() {
    val context = LocalContext.current
    var morning by remember { mutableStateOf(NoopPrefs.morningReportEnabled(context)) }
    val toggle = rememberNotificationToggle({
        morning = it
        NoopPrefs.setMorningReportEnabled(context, it)
    })
    SettingsCard(
        stringResource(R.string.l10n_notifications_settings_screen_daily_reports_c1a22a74),
        stringResource(R.string.notif_daily_reports_detail),
        active = morning,
    ) {
        ToggleRow(
            stringResource(R.string.l10n_notifications_settings_screen_morning_recap_45ec05c5),
            stringResource(R.string.notif_morning_recap_detail), morning, onChange = toggle,
        )
        if (morning) WristChannelShortcut(ScheduledReportNotifier.CHANNEL_ID)
    }
}

@Composable
private fun ReportNotificationsCard() {
    val context = LocalContext.current
    fun enabled() = ReportAnswerNotifier.isOn(context) && !needsNotificationPermission(context)
    var on by remember { mutableStateOf(enabled()) }
    LifecycleResumeEffect(context) {
        on = enabled()
        onPauseOrDispose { }
    }
    fun save(value: Boolean) {
        ReportAnswerNotifier.setOn(context, value)
        on = value
    }
    val toggle = rememberNotificationToggle(::save)
    SettingsCard(stringResource(R.string.nav_support), null, active = on) {
        ToggleRow(stringResource(R.string.report_notice_switch), stringResource(R.string.report_notice_switch_detail), on,
                  onChange = toggle)
        if (on) WristChannelShortcut(ReportAnswerNotifier.CHANNEL_ID)
    }
}

@Composable
internal fun TrainingAlertsCard(viewModel: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rating by remember { mutableStateOf(CoreTrainingReminders.prompt(context)) }
    var workout by remember { mutableStateOf(NoopPrefs.postWorkoutReportEnabled(context)) }
    var strain by remember { mutableStateOf(NoopPrefs.strainTargetEnabled(context)) }
    var inactivity by remember { mutableStateOf(InactivityPrefs.enabled(context)) }
    var load by remember { mutableStateOf(TrainingLoadNotifier.enabled(context)) }
    // A watch wearer has no strap to buzz: the inactivity reminder stays out, as on iOS.
    val watch = viewModel.watchActive()
    fun setLoad(value: Boolean) {
        load = value
        if (value) scope.launch(Dispatchers.IO) { TrainingLoadNotifier.enable(context) } else TrainingLoadNotifier.disable(context)
    }
    val toggleLoad = rememberNotificationToggle(::setLoad)
    val toggleWorkout = rememberNotificationToggle({
        workout = it
        NoopPrefs.setPostWorkoutReportEnabled(context, it)
        // Enabling summaries should only notify for future workouts.
        if (it) viewModel.seedWorkoutReportFrontier()
    })
    val toggleStrain = rememberNotificationToggle({
        strain = it
        NoopPrefs.setStrainTargetEnabled(context, it)
    })
    SettingsCard(
        stringResource(R.string.nav_notifications),
        null,
        active = load || workout || strain || inactivity || rating != "off",
    ) {
        ToggleRow(stringResource(R.string.fsp3_tl_title), stringResource(R.string.fsp3_tl_blurb), load,
                  onChange = toggleLoad)
        if (load) DependentSettings { Help(stringResource(R.string.fsp3_tl_toggle_help)) }
        if (load) WristChannelShortcut(TrainingLoadNotifier.CHANNEL)
        RowDivider()
        ToggleRow(
            stringResource(R.string.l10n_notifications_settings_screen_post_workout_summary_13e488f5),
            stringResource(R.string.notif_workout_summary_detail), workout, onChange = toggleWorkout,
        )
        if (workout) WristChannelShortcut(ScheduledReportNotifier.CHANNEL_ID)
        RowDivider()
        ToggleRow(
            stringResource(R.string.l10n_notifications_settings_screen_optimal_strain_reached_2862ec2b),
            stringResource(R.string.fsp3_st_blurb), strain, onChange = toggleStrain,
        )
        if (strain && watch) DependentSettings { Help(stringResource(R.string.fsp3_st_toggle_help_watch)) }
        if (strain) WristChannelShortcut(ScheduledReportNotifier.CHANNEL_ID)
        if (!watch) {
            RowDivider()
            ToggleRow(
                stringResource(R.string.l10n_automations_screen_inactivity_reminder_ca49b1ba),
                stringResource(R.string.fsp3_in_enable_help), inactivity,
            ) {
                inactivity = it
                InactivityPrefs.setBool(context, InactivityPrefs.ENABLED, it)
            }
            if (inactivity) DependentSettings { InactivityOptions() }
            if (inactivity) WristChannelShortcut(InactivityNotifier.CHANNEL_ID)
        }
        RowDivider()
        val ratingIds = listOf("off", "whenUseful", "always")
        val ratingLabels = listOf(stringResource(R.string.forge_rating_reminder_off),
            stringResource(R.string.forge_rating_reminder_useful), stringResource(R.string.forge_rating_reminder_always))
        SettingRow(stringResource(R.string.forge_st_rating)) {
            MenuPicker(ratingLabels[ratingIds.indexOf(rating).coerceAtLeast(0)], ratingLabels.indices.toList(), label = { ratingLabels[it] }) { i ->
                rating = ratingIds[i]
                NoopPrefs.of(context).edit().putString(CoreTrainingReminders.PREFERENCE, rating).apply()
                scope.launch(Dispatchers.IO) { SessionRatingReminderWorker.synchronize(context) }
            }
        }
        Help(stringResource(R.string.forge_st_rating_note))
        if (rating != "off") WristChannelShortcut(SessionRatingReminderWorker.CHANNEL)
    }
}

/**
 * With no callback, only prompt. Food and goals save their choices independently of permission. When notifications stay
 * off, a switch says why instead of flipping back without a word, with the way to the system settings (as on iPhone).
 */
@Composable
internal fun rememberNotificationToggle(
    change: (Boolean) -> Unit = {},
    onResult: (Boolean) -> Unit = change,
): (Boolean) -> Unit {
    val context = LocalContext.current
    var refused by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onResult(granted)
        refused = !granted
    }
    if (refused) {
        AlertDialog(
            onDismissRequest = { refused = false },
            title = { Text(stringResource(R.string.notif_off_title)) },
            text = { Text(stringResource(R.string.notif_off_why)) },
            confirmButton = {
                TextButton(onClick = { refused = false; openNotificationSettings(context) }) {
                    Text(stringResource(R.string.notif_off_open))
                }
            },
            dismissButton = {
                TextButton(onClick = { refused = false }) { Text(stringResource(R.string.l10n_breathe_screen_not_now_e4571490)) }
            },
        )
    }
    return { enabled ->
        if (enabled && needsNotificationPermission(context)) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else {
            change(enabled)
            // Allowed for the app, yet switched off for it in the system settings.
            refused = enabled && !notificationsAllowed(context)
        }
    }
}

/** One line with the way to the system settings, shown only while notifications are off and read again whenever the app
 *  comes back to the front (iOS `NotificationsOffRow`). */
@Composable
private fun NotificationsOffCard() {
    val context = LocalContext.current
    var off by remember { mutableStateOf(!notificationsAllowed(context)) }
    LifecycleResumeEffect(context) {
        off = !notificationsAllowed(context)
        onPauseOrDispose { }
    }
    if (!off) return
    SettingsCard(null, null) {
        Help(stringResource(R.string.notif_off_line))
        TextButton(onClick = { openNotificationSettings(context) }) {
            Text(stringResource(R.string.notif_off_open), color = Forge.colors.accent)
        }
    }
}

private fun notificationsAllowed(context: Context): Boolean =
    androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
}

internal fun needsNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
