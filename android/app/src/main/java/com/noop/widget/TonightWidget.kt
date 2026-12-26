package com.noop.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.noop.NoopApplication
import com.noop.R
import com.noop.alarm.NextAlarm
import com.noop.alarm.PlannedNight
import com.noop.alarm.SmartAlarmScheduler
import com.noop.alarm.SmartAlarmStore
import com.noop.alarm.WindDownStore
import com.noop.analytics.BatteryEstimator
import com.noop.analytics.ClockFormat
import com.noop.ble.PuffinExperiment
import com.noop.ble.WhoopModel
import com.noop.core.CoreHealthPlatform
import com.noop.ui.ClockPrefs
import com.noop.ui.NoopPrefs
import com.noop.ui.logicalDayNow
import com.noop.ui.resolveStrapAlarm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DayTextStyle
import java.util.Locale
import kotlin.math.roundToLong

/**
 * The Tonight widget (iOS `NOOPTonightWidget`): when to go to bed for a full night, the next alarm if one will ring, and
 * a note when the strap needs a charge first. It keeps no copy of these: each drawing reads them from the resolvers the
 * app's own pages use ([PlannedNight], [NextAlarm] with [resolveStrapAlarm], and the night guard behind the bedtime
 * battery alert, [BatteryEstimator.bedtimeAlert]).
 */
object TonightWidget {
    data class Facts(val now: ZonedDateTime, val bedtime: ZonedDateTime, val alarm: NextAlarm.Fire?, val chargeFirst: Boolean)

    private const val PREFS = "noop_widget"
    /** Until when the strap should be charged (epoch ms), 0 when it lasts the night. */
    private const val KEY_CHARGE_UNTIL = "tonightChargeUntil"
    /** The learned night, read from the sleep history once a day: `day|midsleep seconds|hours asleep`. */
    private const val KEY_LEARNED = "tonightLearnedNight"
    /** With more than this left no night can be too long, so the sleep history is not read. */
    private const val PLENTY_HOURS = 24.0

    private val _facts = MutableStateFlow<Facts?>(null)
    internal val facts: StateFlow<Facts?> = _facts.asStateFlow()

    /** Reads again and redraws; ends at once when no Tonight widget is on a home screen. */
    suspend fun refresh(context: Context) {
        val app = context.applicationContext
        val placed = AppWidgetManager.getInstance(app)
            .getAppWidgetIds(ComponentName(app, TonightWidgetReceiver::class.java)).isNotEmpty()
        if (!placed) return
        read(app)
        runCatching { TonightGlanceWidget().updateAll(app) }
    }

    /** [refresh] from a place that cannot wait: the wearer leaves the app, where an alarm may just have been set. */
    fun refreshSoon(context: Context) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { refresh(context) } }
    }

    internal suspend fun read(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val nowMs = now.toInstant().toEpochMilli()
        val phone = SmartAlarmStore.from(app)
        val wake = PlannedNight.wake(logicalDayNow(zone), phone.targetMinutes, phone.targetOverrides, zone)
        val device = runCatching { (app as? NoopApplication)?.activeDeviceId }.getOrNull()
        val watch = CoreHealthPlatform.isActive(device)
        _facts.value = Facts(
            now = now,
            bedtime = PlannedNight.bedtime(wake, WindDownStore.from(app).sleepNeedMinutes),
            alarm = runCatching { nextAlarm(app, phone, nowMs, watch) }.getOrNull(),
            chargeFirst = !watch && runCatching { chargeFirst(app, device, now, nowMs) }.getOrDefault(false),
        )
    }

    /** The alarm the bedtime cards name (`rememberAlarmStatement`), from the stored settings. */
    private fun nextAlarm(app: Context, phone: SmartAlarmStore, nowMs: Long, watch: Boolean): NextAlarm.Fire? {
        val deadline = if (phone.enabled && SmartAlarmScheduler.canScheduleExact(app)) phone.scheduledDeadlineMs else null
        // With the app closed no strap may be connected, so its kind is also taken from the wearer's choice: a 5/MG
        // takes an alarm only with the protocol probes on, and an alarm it never gets is not named.
        val whoop5 = NoopPrefs.of(app).getString("noop.selectedWhoopModel", null) == WhoopModel.WHOOP5_MG.name ||
            (app as? NoopApplication)?.bleIfBuilt?.state?.value?.whoop5Detected == true
        val reaches = !watch && (!whoop5 || PuffinExperiment.from(app).isEnabled)
        val strap = if (reaches && NoopPrefs.smartAlarmEnabled(app)) resolveStrapAlarm(
            enabled = true, follows = NoopPrefs.smartAlarmFollowsPhone(app), minutes = NoopPrefs.smartAlarmMinutes(app),
            weekdays = NoopPrefs.smartAlarmWeekdays(app), overrides = NoopPrefs.smartAlarmDayOverrides(app),
            followedPhoneSec = NoopPrefs.followedPhoneAlarmEpochSec(app), nowMs = nowMs).fireEpochSec else null
        return NextAlarm.resolve(nowMs, deadline, strap, liveStream = !watch,
                                 phoneWindowStartMs = phone.scheduledWindowStartMs)
    }

    /**
     * Whether the strap will not last the night, asked while it is connected with the inputs the bedtime battery alert
     * gets (`WhoopConnectionService`) but without its once-a-night gate: a widget says what is so for as long as it is so.
     * Out of reach its charge is unknown and the last answer stands until bedtime.
     */
    private suspend fun chargeFirst(app: Context, device: String?, now: ZonedDateTime, nowMs: Long): Boolean {
        if (!NoopPrefs.batteryAlerts(app) || !NoopPrefs.predictiveBatteryAlerts(app)) return false
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val noop = app as? NoopApplication ?: return false
        val live = noop.bleIfBuilt?.state?.value
        if (live?.connected == true && device != null) {
            val nowS = nowMs / 1000
            val samples = noop.repository.batterySamples(device, nowS - 14L * 86_400, nowS, limit = 2_000)
                .mapNotNull { s -> s.soc?.let { s.ts to it } }
            val rated = if (live.whoop5Detected) BatteryEstimator.ratedLifeHoursWhoop5 else BatteryEstimator.ratedLifeHoursWhoop4
            val usable = BatteryEstimator.estimate(samples, rated)?.let { BatteryEstimator.usableRemainingHours(it) }
            val night = if (usable == null || usable >= PLENTY_HOURS) null else learnedNight(app, noop, device)
            val decision = BatteryEstimator.bedtimeAlert(
                nowSecOfDay = now.toLocalTime().toSecondOfDay(), habitualMidsleepSec = night?.first,
                typicalSleepHours = night?.second, usableRemainingHours = usable, charging = live.charging, alerted = false)
            val until = decision.runway?.takeIf { decision.fire }
                ?.let { nowMs + (it.hoursUntilBedtime * 3_600_000).roundToLong() } ?: 0L
            prefs.edit().putLong(KEY_CHARGE_UNTIL, until).apply()
        }
        return prefs.getLong(KEY_CHARGE_UNTIL, 0L) > nowMs
    }

    /** The learned middle of the night and its usual length, both over the whole history, so kept for the day. */
    private suspend fun learnedNight(app: Context, noop: NoopApplication, device: String): Pair<Int, Double>? {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = logicalDayNow().toString()
        parseLearned(prefs.getString(KEY_LEARNED, null), today)?.let { return it }
        val midsleep = noop.repository.habitualMidsleepSec(device)?.toInt() ?: return null
        val hours = BatteryEstimator.typicalSleepHours(
            noop.repository.daysMerged(device).mapNotNull { d -> d.totalSleepMin?.let { it / 60.0 } }) ?: return null
        prefs.edit().putString(KEY_LEARNED, "$today|$midsleep|$hours").apply()
        return midsleep to hours
    }

    internal fun parseLearned(raw: String?, today: String): Pair<Int, Double>? {
        val parts = raw?.split("|")?.takeIf { it.size == 3 && it[0] == today } ?: return null
        return (parts[1].toIntOrNull() ?: return null) to (parts[2].toDoubleOrNull() ?: return null)
    }

    /** A time in the wearer's clock, with the weekday when it is more than a day away, as the pages word an alarm. */
    internal fun clock(context: Context, at: ZonedDateTime): String {
        val locale = Locale.getDefault()
        return at.format(DateTimeFormatter.ofPattern(
            DateFormat.getBestDateTimePattern(locale, ClockFormat.hourMinuteTemplate(ClockPrefs.uses24Hour(context))), locale))
    }

    internal fun alarmTime(context: Context, fire: NextAlarm.Fire, now: ZonedDateTime): String {
        val at = Instant.ofEpochMilli(fire.atMs).atZone(now.zone)
        val time = clock(context, at)
        return if (NextAlarm.isSoon(fire, now.toInstant().toEpochMilli())) time
               else at.dayOfWeek.getDisplayName(DayTextStyle.SHORT, Locale.getDefault()) + " " + time
    }
}

class TonightGlanceWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dark = WidgetTheme.isDark(context)
        TonightWidget.read(context)
        provideContent {
            val facts by TonightWidget.facts.collectAsState()
            facts?.let { TonightContent(it, dark) }
        }
    }
}

class TonightWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = TonightGlanceWidget() }

@Composable
private fun TonightContent(facts: TonightWidget.Facts, dark: Boolean) {
    val context = LocalContext.current
    val ink = WidgetInk(dark)
    val wide = LocalSize.current.width >= 250.dp
    val heroSp = (LocalSize.current.height.value * 0.17f).coerceIn(28f, 48f)
    val alarm = facts.alarm?.let { context.getString(R.string.fw_tonight_alarm, TonightWidget.alarmTime(context, it, facts.now)) }
    val charge = if (facts.chargeFirst) context.getString(R.string.fw_tonight_charge) else null

    @Composable
    fun line(text: String, color: Color, sizeSp: Int = 12, weight: FontWeight = FontWeight.Medium, lines: Int = 2) =
        Text(text, maxLines = lines, style = TextStyle(color = ColorProvider(color), fontSize = sizeSp.sp, fontWeight = weight))

    Column(
        modifier = GlanceModifier.fillMaxSize().background(ColorProvider(ink.surface)).cornerRadius(16.dp)
            .clickable(openPageAction(context, WidgetPage.Sleep)).padding(12.dp),
    ) {
        line(context.getString(R.string.fw_tonight), ink.sleep, 13, FontWeight.Bold, lines = 1)
        val bedtime = context.getString(if (facts.bedtime <= facts.now) R.string.fw_tonight_now else R.string.fw_tonight_full)
        @Composable
        fun hero() = Text(TonightWidget.clock(context, facts.bedtime), maxLines = 1, style = TextStyle(
            color = ColorProvider(ink.text), fontSize = heroSp.sp, fontWeight = FontWeight.Bold))
        if (wide) {
            Row(GlanceModifier.fillMaxWidth()) {
                Column(GlanceModifier.defaultWeight()) {
                    hero()
                    line(bedtime, ink.secondary, 11, FontWeight.Normal)
                }
                if (alarm != null || charge != null) {
                    Spacer(GlanceModifier.width(12.dp))
                    Column(GlanceModifier.defaultWeight()) {
                        Spacer(GlanceModifier.height(6.dp))
                        alarm?.let { line(it, ink.text, lines = 1) }
                        charge?.let { line(it, ink.effort) }
                    }
                }
            }
        } else {
            hero()
            // Little room: the note to charge is the one that needs acting on, so it takes the caption's place.
            if (charge != null) line(charge, ink.effort, 11) else line(bedtime, ink.secondary, 11, FontWeight.Normal)
            Spacer(GlanceModifier.height(4.dp))
            alarm?.let { line(it, ink.text, lines = 1) }
        }
    }
}
