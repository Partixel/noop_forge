package com.noop.ui.forge

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.noop.R
import com.noop.alarm.NextAlarm
import com.noop.alarm.SmartAlarmStore
import com.noop.ble.PuffinExperiment
import com.noop.core.StudioText
import com.noop.ui.AppViewModel
import com.noop.ui.alarmTimeRemaining
import com.noop.ui.watchActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** What the alarm does next, in words: [line] for a card ("Alarm 7:00", "No alarm set"), [row] for the alarm row. */
internal data class AlarmStatement(val line: String, val row: String,
                                   /** The moment it rings, null when none is set. */
                                   val fireAt: java.time.ZonedDateTime? = null,
                                   val windowStart: java.time.ZonedDateTime? = null,
                                   val nowMs: Long = 0)

/**
 * The next alarm as every bedtime card and the alarm row state it (iOS `NextAlarmStatement`), through [NextAlarm]. Null
 * until the first answer, so nothing claims "No alarm set" before anyone looked. Reads again each minute and whenever
 * an alarm setting changes.
 */
@Composable
internal fun rememberAlarmStatement(viewModel: AppViewModel): AlarmStatement? {
    val context = LocalContext.current
    val clock = rememberClockFormatter()
    val watch = viewModel.watchActive()
    val phoneOn by viewModel.phoneAlarmEnabled.collectAsState()
    val phoneTarget by viewModel.phoneAlarmTargetMinutes.collectAsState()
    val phoneWindow by viewModel.phoneAlarmWindowMinutes.collectAsState()
    val phoneDays by viewModel.phoneAlarmWeekdays.collectAsState()
    val phoneOverrides by viewModel.phoneAlarmDayOverrides.collectAsState()
    val strapOn by viewModel.smartAlarmEnabled.collectAsState()
    val strapTime by viewModel.smartAlarmMinutes.collectAsState()
    val strapDays by viewModel.smartAlarmWeekdays.collectAsState()
    val strapOverrides by viewModel.smartAlarmDayOverrides.collectAsState()
    val follows by viewModel.smartAlarmFollowsPhone.collectAsState()
    val followed by viewModel.followedPhoneAlarmEpochSec.collectAsState()
    val whoop5 by viewModel.strapIsFiveMg.collectAsState()

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    var read by remember { mutableStateOf<Pair<Long, NextAlarm.Fire?>?>(null) }
    val settings = listOf(phoneOn, phoneTarget, phoneWindow, phoneDays, phoneOverrides, strapOn, strapTime, strapDays,
                          strapOverrides, follows, followed, whoop5, watch)
    LaunchedEffect(now, settings) {
        // The core answers the strap's plan, off the main thread.
        val instant = now
        read = instant to withContext(Dispatchers.IO) {
            val phone = if (phoneOn && viewModel.canScheduleExactAlarms()) SmartAlarmStore.from(context) else null
            // A 5/MG takes a strap alarm only with the protocol probes on, and a watch wearer has no strap.
            val reaches = !watch && (!whoop5 || PuffinExperiment.from(context).isEnabled)
            val strap = if (strapOn && reaches) viewModel.strapAlarmPlan(instant).fireEpochSec else null
            NextAlarm.resolve(instant, phone?.scheduledDeadlineMs, strap, liveStream = !watch,
                              phoneWindowStartMs = phone?.scheduledWindowStartMs)
        }
    }
    val (resolvedAt, next) = read ?: return null
    val fire = next ?: return StudioText.t("No alarm set").let { AlarmStatement(it, it) }
    val at = Instant.ofEpochMilli(fire.atMs).atZone(ZoneId.systemDefault())
    val time = if (NextAlarm.isSoon(fire, resolvedAt)) at.format(clock)
               else at.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " " + at.format(clock)
    return AlarmStatement(
        line = StudioText.t("Alarm %@", time),
        row = StudioText.t(if (fire.lightPhase) "Alarm %@, earlier if you sleep lightly" else "Alarm %@", time),
        fireAt = at,
        windowStart = fire.windowStartMs?.let { Instant.ofEpochMilli(it).atZone(at.zone) },
        nowMs = resolvedAt)
}

@Composable
internal fun NextAlarmReadout(alarm: AlarmStatement) {
    val labelStyle = Forge.type.body.copy(fontWeight = FontWeight.SemiBold)
    val end = alarm.fireAt
    if (end == null) {
        Text(stringResource(R.string.sleep_no_next_alarm), style = labelStyle, color = Forge.colors.text)
        return
    }
    val today = Instant.ofEpochMilli(alarm.nowMs).atZone(end.zone).toLocalDate()
    val clock = rememberClockFormatter()
    val endDay = alarmDayLabel(end.toLocalDate(), today)
    val endTime = end.format(clock)
    val start = alarm.windowStart
    val time = when {
        start == null -> "$endDay · $endTime"
        start.toLocalDate() == end.toLocalDate() -> "$endDay · ${start.format(clock)} → $endTime"
        else -> "${alarmDayLabel(start.toLocalDate(), today)} · ${start.format(clock)} → $endDay · $endTime"
    }
    Text(stringResource(R.string.sleep_next_phone_alarm), style = labelStyle, color = Forge.colors.text)
    Text(time, style = Forge.type.subhead, color = Forge.colors.textSecondary)
    val remaining = alarmTimeRemaining(end.toInstant().toEpochMilli() - alarm.nowMs)
    val countdown = if (start != null) {
        stringResource(R.string.forge_join_dot, stringResource(R.string.alarm_guaranteed_wake), remaining)
    } else remaining
    Text(countdown, style = Forge.type.caption, color = Forge.colors.textSecondary)
}

@Composable
private fun alarmDayLabel(day: java.time.LocalDate, today: java.time.LocalDate): String = when (day) {
    today -> stringResource(R.string.nav_today)
    today.plusDays(1) -> stringResource(R.string.forge_nx_tomorrow)
    else -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
}
