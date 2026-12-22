package com.noop.notif

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.noop.alarm.SmartAlarmReceiver
import com.noop.ble.LiveState
import com.noop.core.CoreRhythm
import com.noop.core.CoreShadow
import com.noop.core.CoreWrist
import com.noop.ui.NoopPrefs
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * The facts the wrist alerts' rules need, handed to the core (`CoreWrist`: `QuietHours`, `WristAlertPolicy`), and the
 * answers read back. Nothing is decided here: which post or cue may buzz, when the quiet hours start and end (the lead
 * before bedtime, the end at a confirmed wake or the smart alarm) and when they next change are the core's, as on the
 * iPhone. Without the core nothing buzzes and nothing is quiet.
 */
internal object WristAlertPolicy {
    /** The settings' steps and limits for the lead and the wake limit; the core clamps what is stored. */
    const val LEAD_STEP = 5
    const val MAX_LEAD = 240
    const val WAKE_STEP = 5
    const val MAX_WAKE_EXTENSION = 240
    private const val DEFAULT_WAKE_EXTENSION = 60

    /** Watch eligibility only while there is a repeat timer, including long delays between pulses. */
    fun observeEligibility(context: Context, invalidate: () -> Unit): () -> Unit {
        val app = context.applicationContext
        val prefs = NotifPrefs.prefs(app)
        val settings = NoopPrefs.of(app)
        val handler = Handler(Looper.getMainLooper())
        var watching = true
        val boundary = object : Runnable {
            fun schedule() {
                handler.removeCallbacks(this)
                if (!watching || !prefs.getBoolean(NotifPrefs.QUIET, false)) return
                val next = quiet(app)?.nextBoundaryMs ?: return
                handler.postDelayed(this, (next - System.currentTimeMillis()).coerceAtLeast(1L))
            }
            override fun run() {
                if (!watching) return
                invalidate()
                schedule()
            }
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
            when {
                key == null -> boundary.run()
                store == settings -> if (key == CoreRhythm.KEY_QUIET_TIMES) boundary.run()
                key.startsWith(NotifPrefs.CHOICES) || key.startsWith(NotifPrefs.PATTERNS) ||
                    key == NotifPrefs.PHONE_CALLS || key == NotifPrefs.PHONE_PATTERN ||
                    key == NotifPrefs.MASTER || key == NotifPrefs.WORN -> invalidate()
                key.startsWith("notif.quiet") || key == NotifPrefs.FOLLOW_DND -> boundary.run()
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = boundary.run()
        }
        val filter = IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings.registerOnSharedPreferenceChangeListener(listener)
        val stopSources = NoopWristChannels.observeSources(app, prefs, invalidate)
        boundary.schedule()
        return {
            watching = false
            handler.removeCallbacks(boundary)
            stopSources()
            settings.unregisterOnSharedPreferenceChangeListener(listener)
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            app.unregisterReceiver(receiver)
        }
    }

    /** Cheap check before discovery queues a delayed delivery. Recheck when the post is visible. */
    fun enabled(ctx: Context, appId: String, channelId: String): Boolean {
        val prefs = NotifPrefs.prefs(ctx)
        return prefs.getBoolean(NotifPrefs.MASTER, false) && NotifPrefs.channelEnabled(prefs, appId, channelId)
    }

    private fun dndActive(ctx: Context): Boolean {
        if (!NotifPrefs.getBool(ctx, NotifPrefs.FOLLOW_DND, false)) return false
        return when (ctx.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_NONE -> true
            else -> false
        }
    }

    /** The cue or channel a quiet-hours exemption is looked up by (`WristAlertPolicy.quietExemptCues`). */
    private fun cue(ctx: Context, appId: String, channelId: String): String? =
        channelId.takeIf { appId == ctx.packageName && it == SmartAlarmReceiver.CHANNEL_ID }

    private fun decide(
        ctx: Context, prefs: SharedPreferences, channelEnabled: Boolean, live: LiveState?, worn: Boolean,
        at: Calendar? = null, cue: String? = null, test: Boolean = false, hidden: Boolean = false,
        post: CoreWrist.Post? = null,
    ): String? = decider(CoreWrist.Facts(
        master = prefs.getBoolean(NotifPrefs.MASTER, false), channelEnabled = channelEnabled,
        strapReady = live?.let { it.connected && it.bonded } ?: true, worn = worn,
        onlyWhenWorn = prefs.getBoolean(NotifPrefs.WORN, true),
        // Tests ignore quiet hours, so they skip asking for them.
        quiet = !test && inQuietHours(ctx, at), cue = cue, test = test, hidden = hidden, post = post,
    ))

    /** The core's decision. A seam only for the JVM tests, which run without the core and drive the shell with it. */
    @VisibleForTesting
    internal var decider: (CoreWrist.Facts) -> String? = CoreWrist::decide

    /**
     * What to do as a post arrives: "buzz" with the channel's pattern, "keep" whatever already runs for it (a group
     * summary, a status update, an update that asked to alert once), or anything else to stop it.
     */
    fun arrival(ctx: Context, appId: String, channelId: String, live: LiveState, post: CoreWrist.Post): String {
        val prefs = NotifPrefs.prefs(ctx)
        return decide(ctx, prefs, NotifPrefs.channelEnabled(prefs, appId, channelId), live, live.worn,
                      cue = cue(ctx, appId, channelId),
                      hidden = appId == ctx.packageName && NoopWristChannels.isHidden(ctx, channelId),
                      post = post) ?: "notReady"
    }

    /** The channel's pattern while it may buzz; asked again on every repeat, so changes and wear apply at once. */
    fun playablePattern(ctx: Context, appId: String, channelId: String, live: LiveState, test: Boolean): BuzzPattern? {
        val prefs = NotifPrefs.prefs(ctx)
        val enabled = NotifPrefs.channelEnabled(prefs, appId, channelId)
        // The cheap no before the core: a channel that is off never buzzes.
        if (!enabled) return null
        val decision = decide(ctx, prefs, enabled, live, live.worn, cue = cue(ctx, appId, channelId), test = test,
                              hidden = appId == ctx.packageName && NoopWristChannels.isHidden(ctx, channelId))
        return if (decision == "buzz") NotifPrefs.channelPattern(prefs, appId, channelId) else null
    }

    /** A cue (or the phone call alert) with [gate] its quiet-hours exemption, read at delivery time. */
    fun canBuzz(ctx: Context, worn: Boolean, at: Calendar? = null, gate: String? = null): Boolean =
        decide(ctx, NotifPrefs.prefs(ctx), channelEnabled = true, live = null, worn = worn, at = at, cue = gate) == "buzz"

    // MARK: Quiet hours

    /** Whether the times follow the sleep window, as the core resolves the stored choice. */
    fun followsSleep(ctx: Context): Boolean =
        quiet(ctx)?.followsSleep ?: (NoopPrefs.of(ctx).getString(CoreRhythm.KEY_QUIET_TIMES, null) != "custom")

    fun bedtimeLead(ctx: Context): Int = NotifPrefs.getInt(ctx, NotifPrefs.QUIET_LEAD, 0)
    fun endWhenAwake(ctx: Context): Boolean = NotifPrefs.getBool(ctx, NotifPrefs.QUIET_END_WHEN_AWAKE, false)
    fun wakeExtension(ctx: Context): Int =
        NotifPrefs.getInt(ctx, NotifPrefs.QUIET_WAKE_EXTENSION, DEFAULT_WAKE_EXTENSION)

    /**
     * The core's quiet-hours answer at [atSec]; [lead], [endWhenAwake] and [extension] default to the stored ones
     * (the settings page previews unsaved values through them). [followDnd] false leaves the phone's Do Not Disturb
     * out, for the rule NOOP itself sets; [enabled] overrides the switch for a preview. Null without the core.
     */
    fun quiet(
        ctx: Context, atSec: Long = System.currentTimeMillis() / 1000, lead: Int = bedtimeLead(ctx),
        endWhenAwake: Boolean = endWhenAwake(ctx), extension: Int = wakeExtension(ctx), followDnd: Boolean = true,
        enabled: Boolean? = null, zone: String = java.time.ZoneId.systemDefault().id,
    ): CoreWrist.Quiet? {
        val prefs = NotifPrefs.prefs(ctx)
        val (baseStart, baseEnd) = quietWindow(ctx, zone)
        fun fact(key: String) = prefs.getLong(key, 0L).takeIf { it > 0 }
        return CoreWrist.quiet(
            enabled = enabled ?: prefs.getBoolean(NotifPrefs.QUIET, false),
            times = NoopPrefs.of(ctx).getString(CoreRhythm.KEY_QUIET_TIMES, null),
            customSet = prefs.contains(NotifPrefs.QUIET_START) || prefs.contains(NotifPrefs.QUIET_END),
            baseStart = baseStart, baseEnd = baseEnd, lead = lead, endWhenAwake = endWhenAwake, extension = extension,
            alarmAtSec = fact(NotifPrefs.QUIET_ALARM_WAKE), awakeAtSec = fact(NotifPrefs.QUIET_CONFIRMED_WAKE),
            dnd = followDnd && dndActive(ctx), atSec = atSec, zone = zone,
        )
    }

    /** Whether the wrist alerts and NOOP's own notices keep quiet at [at] (now when null). */
    fun inQuietHours(ctx: Context, at: Calendar? = null): Boolean {
        if (!NotifPrefs.getBool(ctx, NotifPrefs.QUIET, false)) return false
        val atSec = (at?.timeInMillis ?: System.currentTimeMillis()) / 1000
        return quiet(ctx, atSec)?.quiet ?: false
    }

    /** The window the alerts keep (lead and wake limit included), for the DND rule and the settings. */
    fun alertWindow(ctx: Context): Pair<Int, Int>? = quiet(ctx)?.let { q ->
        val start = q.start ?: return@let null
        val end = q.end ?: return@let null
        start to end
    }

    /** The plain sleep window for the settings preview; blocking, off the main thread. */
    fun sleepWindow(ctx: Context) = runCatching { CoreRhythm.quietTimes(ctx) }.getOrNull()

    /**
     * The quiet hours' plain times from the core's one resolver (`QuietHours`): the sleep window's unless the wearer
     * set their own; the stored times when the core cannot answer.
     */
    fun quietWindow(ctx: Context, zone: String = java.time.ZoneId.systemDefault().id): Pair<Int, Int> =
        runCatching { CoreRhythm.quietTimes(ctx, zone) }.getOrNull()
            ?: (NotifPrefs.getInt(ctx, NotifPrefs.QUIET_START, 22 * 60) to NotifPrefs.getInt(ctx, NotifPrefs.QUIET_END, 7 * 60))
}

/**
 * The facts the quiet hours' end needs, recorded for the core: when the smart alarm rang, and the wake the strap's
 * data confirms (`CoreWrist.confirmedWake`), checked after each data change while "end when awake" is on.
 */
internal object QuietWakeFacts {
    private var observer: Job? = null

    fun onSmartAlarm(context: Context, nowSec: Long = System.currentTimeMillis() / 1000) {
        if (!NotifPrefs.getBool(context, NotifPrefs.QUIET, false)) return
        NotifPrefs.setLong(context, NotifPrefs.QUIET_ALARM_WAKE, nowSec)
        QuietHoursDnd.refresh(context)
    }

    /** Called from the DND worker even without policy access. No timer or strap polling. */
    @Synchronized
    fun configure(context: Context, zone: String = java.time.ZoneId.systemDefault().id) {
        if (WristAlertPolicy.quiet(context, zone = zone)?.endsWhenAwake != true) {
            observer?.cancel()
            observer = null
            return
        }
        if (observer?.isActive == true) return
        val app = context.applicationContext
        observer = CoroutineScope(Dispatchers.IO).launch {
            CoreShadow.dataRevision.collect {
                try {
                    checkNight(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("QuietHours", "Sleep data unavailable, keeping the scheduled limit", e)
                }
                // StateFlow retains the newest revision during a burst of writes.
                delay(30_000)
            }
        }
    }

    private fun checkNight(context: Context) {
        val q = WristAlertPolicy.quiet(context) ?: return
        if (!q.quiet || !q.endsWhenAwake) return
        val start = q.windowStartSec ?: return
        val wake = CoreWrist.confirmedWake(context, start) ?: return
        NotifPrefs.setLong(context, NotifPrefs.QUIET_CONFIRMED_WAKE, wake)
        QuietHoursDnd.refresh(context)
    }
}
