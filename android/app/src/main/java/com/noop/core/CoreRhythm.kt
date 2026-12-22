package com.noop.core

import com.noop.notif.WristAlertPolicy
import android.content.Context
import com.noop.ui.NoopPrefs
import org.json.JSONObject
import java.util.Calendar

/**
 * Fork (DX23876), training plan phase 3 (Q64, Q65, Q71, Q76): the one sleep window, the one quiet-hours window and
 * the one training notification budget, as the shared core resolves them (`CoreRhythm` in NoopCore over
 * `SleepWindow`, `QuietHours`, `TrainingNotificationPolicy`, the resolvers the iPhone asks). Kotlin keeps the stored
 * settings and the ledger string and posts; nothing is decided here. Blocking; call off the main thread.
 * Analysis migration required: no.
 */
object CoreRhythm {
    /** "essentials", "normal" (the default) or "stayOnIt"; carried in the backup. */
    const val KEY_MODE = "notif.training.mode"
    /** The send ledger, as the core encodes it. */
    const val KEY_LEDGER = "notif.training.ledger"
    /** "sleep" or "custom": whether quiet hours follow the sleep window; carried in the backup. */
    const val KEY_QUIET_TIMES = "notif.quietTimes"

    private const val NOTIF_FILE = "noop_notif_prefs"
    private const val QUIET = "notif.quietHoursEnabled"
    private const val QUIET_START = "notif.quietStartMinutes"
    private const val QUIET_END = "notif.quietEndMinutes"

    data class Window(val bedtime: Int, val wake: Int, val source: String, val morning: Int)
    data class Quiet(val enabled: Boolean, val start: Int, val end: Int, val quiet: Boolean?, val followsSleep: Boolean)
    /**
     * [settles]: the core's `Decision.settles`, whether a once-a-day notifier may mark the message done (sent, or
     * ruled out by the budget or the mode). A message held or dropped for the night, the wind-down is asked again later.
     */
    data class Decision(val kind: String, val until: Long?, val reason: String?, val settles: Boolean = kind == "send") {
        val sends: Boolean get() = kind == "send"
        val holds: Boolean get() = kind == "hold"
    }

    private fun tomorrowWake(context: Context): Int? = runCatching {
        val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
        com.noop.alarm.SmartAlarmStore.from(context).targetFor(tomorrow.get(Calendar.DAY_OF_WEEK))
    }.getOrNull()

    fun observeZone(context: Context, zone: String): Boolean? {
        CoreRead.open(context)
        val args = JSONObject().put("timeZone", zone)
        val changed = call("notify.observeZone", args)?.optBoolean("changed") ?: return null
        if (changed) cachedTimes = null
        return changed
    }

    internal fun sleepArgs(context: Context, zone: String = java.time.ZoneId.systemDefault().id) = JSONObject().apply {
        put("timeZone", zone)
        tomorrowWake(context)?.let { put("alarmWakeMinute", it) }
        put("sleepNeedMinutes", com.noop.alarm.WindDownStore.from(context).sleepNeedMinutes)
    }

    /** Phone notifications keep their own sleep, wind-down and budget rules. */
    internal fun notificationArgs(context: Context): JSONObject {
        val noop = NoopPrefs.of(context)
        return sleepArgs(context).apply {
            noop.getString(KEY_MODE, null)?.let { put("mode", it) }
            put("ledger", noop.getString(KEY_LEDGER, "") ?: "")
        }
    }

    // Preserve missing start/end values: the core distinguishes unset times from explicit defaults.
    private data class QuietKey(
        val times: String?, val start: Int?, val end: Int?, val wake: Int?, val sleepNeed: Int, val zone: String,
    )

    private fun quietKey(context: Context, zone: String = java.time.ZoneId.systemDefault().id): QuietKey {
        val notif = context.applicationContext.getSharedPreferences(NOTIF_FILE, Context.MODE_PRIVATE)
        return QuietKey(
            NoopPrefs.of(context).getString(KEY_QUIET_TIMES, null),
            if (notif.contains(QUIET_START)) notif.getInt(QUIET_START, 22 * 60) else null,
            if (notif.contains(QUIET_END)) notif.getInt(QUIET_END, 7 * 60) else null,
            tomorrowWake(context),
            com.noop.alarm.WindDownStore.from(context).sleepNeedMinutes, zone,
        )
    }

    /** Only the wrist window resolver receives the Android Quiet hours settings. */
    internal fun wristArgs(context: Context): JSONObject = wristArgs(context, quietKey(context))

    private fun wristArgs(context: Context, key: QuietKey): JSONObject = JSONObject().apply {
        val notif = context.applicationContext.getSharedPreferences(NOTIF_FILE, Context.MODE_PRIVATE)
        put("timeZone", key.zone)
        put("quietEnabled", notif.getBoolean(QUIET, false))
        key.start?.let { put("quietStart", it) }
        key.end?.let { put("quietEnd", it) }
        key.times?.let { put("quietTimes", it) }
        key.wake?.let { put("alarmWakeMinute", it) }
        put("sleepNeedMinutes", key.sleepNeed)
    }

    private fun call(op: String, args: JSONObject): JSONObject? {
        if (!SwiftCore.available) return null
        val json = SwiftCore.call(op, args.toString()) ?: return null
        return runCatching { JSONObject(json) }.getOrNull()?.takeIf { !it.has("error") }
    }

    /** The usual bedtime and wake time (`SleepWindow`). */
    fun sleepWindow(context: Context): Window? {
        CoreRead.open(context)
        val o = call("sleep.window", sleepArgs(context)) ?: return null
        return Window(o.optInt("bedtime"), o.optInt("wake"), o.optString("source"), o.optInt("morning"))
    }

    /** The quiet hours in force, and whether [minute] (of the local day) falls in them. */
    fun quiet(context: Context, minute: Int? = null): Quiet? = quiet(context, minute, quietKey(context))

    private fun quiet(context: Context, minute: Int?, key: QuietKey): Quiet? {
        CoreRead.open(context)
        val a = wristArgs(context, key).apply { minute?.let { put("minute", it) } }
        val o = call("notify.quiet", a) ?: return null
        return Quiet(o.optBoolean("enabled"), o.optInt("start"), o.optInt("end"),
                     if (o.has("quiet") && !o.isNull("quiet")) o.optBoolean("quiet") else null,
                     o.optString("times") == "sleep")
    }

    @Volatile private var cachedTimes: Triple<QuietKey, Long, Pair<Int, Int>>? = null

    /**
     * The quiet hours' start and end (minutes of the day) whether or not they are on: the sleep window's unless the
     * wearer set their own. Kept for ten minutes per setting, since wrist alerts can arrive in bursts; null when the
     * core cannot answer.
     */
    fun quietTimes(context: Context, zone: String = java.time.ZoneId.systemDefault().id): Pair<Int, Int>? {
        val key = quietKey(context, zone)
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = cachedTimes
        if (cached != null && cached.first == key && now - cached.second < 10 * 60_000L) return cached.third
        // Never a blocking core call on the main thread (the BLE looper and Compose ask from there): the last
        // answer for the same settings, else null so the caller keeps the stored times, while a background
        // thread asks the core for the next call.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            refreshQuietTimes(context.applicationContext, key)
            return cached?.takeIf { it.first == key }?.third
        }
        val q = quiet(context, null, key) ?: return null
        val times = q.start to q.end
        cachedTimes = Triple(key, now, times)
        return times
    }

    @Volatile private var refreshingQuietKey: QuietKey? = null

    private fun refreshQuietTimes(context: Context, key: QuietKey) {
        if (refreshingQuietKey == key) return
        refreshingQuietKey = key
        Thread {
            runCatching { quiet(context, null, key)?.let { cachedTimes = Triple(key, android.os.SystemClock.elapsedRealtime(), it.start to it.end) } }
            refreshingQuietKey = null
        }.apply { isDaemon = true; name = "noop-quiet-times" }.start()
    }

    /** Quiet hours follow the sleep window ("sleep") or the wearer's own times ("custom"). */
    fun setQuietFollowsSleep(context: Context, follows: Boolean) {
        NoopPrefs.of(context).edit().putString(KEY_QUIET_TIMES, if (follows) "sleep" else "custom").apply()
        cachedTimes = null
    }

    /** Include the Android alert lead without moving the underlying sleep window. */
    fun isQuietNow(context: Context): Boolean = WristAlertPolicy.inQuietHours(context)

    /**
     * Whether a training notification of [kind] ("morningAdvice", "trainingLoad", "strainTarget",
     * "activitySuggestion", "foodReminder") may go out now, be held for the morning, or must be dropped. A sent or
     * held one is noted in the ledger in the same call, so two notifiers cannot both take the last place.
     * Null when the core cannot answer; callers then keep their own old rule.
     */
    @Synchronized
    fun decide(context: Context, kind: String, id: String, atSeconds: Long = System.currentTimeMillis() / 1000,
               followUp: Boolean = false, record: Boolean = true): Decision? {
        CoreRead.open(context)
        val a = notificationArgs(context).put("kind", kind).put("id", id).put("at", atSeconds).put("followUp", followUp)
            .put("record", record)
        val o = call("notify.decide", a) ?: return null
        if (record) NoopPrefs.of(context).edit().putString(KEY_LEDGER, o.optString("ledger")).apply()
        val kind = o.optString("decision")
        return Decision(kind, if (o.isNull("until")) null else o.optLong("until"),
                        if (o.isNull("reason")) null else o.optString("reason"), o.optBoolean("settles", kind == "send"))
    }

    /** Notes that the wearer opened (or answered) a training notification, so it is not followed up. */
    @Synchronized
    fun opened(context: Context, id: String) {
        if (!SwiftCore.available) return
        val o = call("notify.opened", notificationArgs(context).put("id", id)) ?: return
        NoopPrefs.of(context).edit().putString(KEY_LEDGER, o.optString("ledger")).apply()
    }

    /** "Stay on it" only: the ignored notification of today that may be followed up once, as (id, kind). */
    fun followUpCandidate(context: Context): Pair<String, String>? {
        val o = call("notify.followUp", notificationArgs(context)) ?: return null
        val id = o.optString("id").takeIf { !o.isNull("id") && it.isNotEmpty() } ?: return null
        return id to o.optString("kind")
    }

    /** A message to raise because last night is missing (`messages.nightCheck`, messages page plan B1). */
    data class NightFinding(val kind: String, val id: String, val numbers: Map<String, Double>)

    /**
     * Whether last night is missing, as the core reads it from the store against the one sleep window: whether the
     * core answered, and the message to raise (null when nothing is missing). A caller withdraws an old message only
     * on an answer, never because the core could not be asked.
     */
    fun nightCheck(context: Context): Pair<Boolean, NightFinding?> {
        CoreRead.open(context)
        val o = call("messages.nightCheck", notificationArgs(context)) ?: return false to null
        if (o.isNull("kind")) return true to null
        val n = o.optJSONObject("numbers")
        val numbers = n?.keys()?.asSequence()?.associateWith { n.optDouble(it) } ?: emptyMap()
        return true to NightFinding(o.optString("kind"), o.optString("id"), numbers)
    }

    /**
     * A run of recorded days reaching 7, 14, 30, 60 or 100 (`messages.streakCheck`, messages page plan B4), as the
     * note to put on the page; null when there is none or the core could not be asked.
     */
    fun streakCheck(context: Context): NightFinding? {
        CoreRead.open(context)
        val o = call("messages.streakCheck", notificationArgs(context)) ?: return null
        if (o.isNull("kind")) return null
        val n = o.optJSONObject("numbers")
        val numbers = n?.keys()?.asSequence()?.associateWith { n.optDouble(it) } ?: emptyMap()
        return NightFinding(o.optString("kind"), o.optString("id"), numbers)
    }

    /** The weekly review (`messages.weekRecap`, plan B5) and the morning it may notify from. */
    data class WeekRecap(val kind: String, val id: String, val numbers: Map<String, Double>, val notBefore: Long)

    /** The weekly review on the first day of the week, null on other days, for a thin week or without the core. */
    fun weekRecap(context: Context, firstWeekday: Int): WeekRecap? {
        CoreRead.open(context)
        val o = call("messages.weekRecap", notificationArgs(context).put("firstWeekday", firstWeekday)) ?: return null
        if (o.isNull("kind")) return null
        val n = o.optJSONObject("numbers")
        val numbers = n?.keys()?.asSequence()?.associateWith { n.optDouble(it) } ?: emptyMap()
        return WeekRecap(o.optString("kind"), o.optString("id"), numbers, o.optLong("notBefore"))
    }

    /** Growing sleep debt to raise (`messages.sleepDebtCheck`, messages page plan B3). */
    data class SleepDebtFinding(val kind: String, val id: String, val numbers: Map<String, Double>,
                                val mayNotify: Boolean, val notBefore: Long, val day: String)

    /**
     * Whether sleep debt is growing, as the core reads it from the store with the Sleep tab's own estimate: whether
     * the core answered, and the message to raise (null when it is not growing). [lastPushDay] is the day of the
     * last notification, which the core keeps a week from the next.
     */
    fun sleepDebtCheck(context: Context, lastPushDay: String?): Pair<Boolean, SleepDebtFinding?> {
        CoreRead.open(context)
        val a = notificationArgs(context)
        if (lastPushDay != null) a.put("lastPushDay", lastPushDay)
        val o = call("messages.sleepDebtCheck", a) ?: return false to null
        if (o.isNull("kind")) return true to null
        val n = o.optJSONObject("numbers")
        val numbers = n?.keys()?.asSequence()?.associateWith { n.optDouble(it) } ?: emptyMap()
        return true to SleepDebtFinding(o.optString("kind"), o.optString("id"), numbers, o.optBoolean("mayNotify"),
                                        o.optLong("notBefore"), o.optString("day"))
    }

    /** The food reminders' minutes of the day from the sleep window: (morning, evening, evening allowed). */
    fun foodReminderTimes(context: Context): Triple<Int, Int, Boolean>? {
        CoreRead.open(context)
        val o = call("food.reminderTimes", notificationArgs(context)) ?: return null
        return Triple(o.optInt("morning", 7 * 60 + 30), o.optInt("evening", 20 * 60), o.optBoolean("eveningAllowed", true))
    }
}
