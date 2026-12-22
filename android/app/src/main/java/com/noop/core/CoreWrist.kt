package com.noop.core

import android.content.Context
import org.json.JSONObject

/**
 * Fork (DX23876), PR #124 by @Partixel moved into the core: the wrist alerts' rules as the shared core decides them
 * (`CoreWrist` in NoopCore over `QuietHours`, `WristAlertPolicy`, `WristAlertRepeat` and `StrapBuzz`, the resolvers the
 * iPhone calls). Kotlin supplies facts and keeps the notification listener, the timers, Do Not Disturb and the strap
 * command. Every call but [confirmedWake] is pure and cheap enough for the main thread. Null when the core is not in
 * this build; callers then stay silent rather than guess. Analysis migration required: no.
 */
object CoreWrist {

    /** The quiet hours the wrist alerts keep: whether it is quiet now, the window, its start instant and next change. */
    data class Quiet(
        val quiet: Boolean, val start: Int?, val end: Int?, val windowStartSec: Long?, val nextBoundaryMs: Long?,
        val endsWhenAwake: Boolean, val followsSleep: Boolean,
    )

    /**
     * [times]: the stored "sleep"/"custom" choice, [customSet] whether the wearer ever set their own start or end;
     * [baseStart]/[baseEnd]: the plain window (`CoreRhythm.quietTimes`), the sleep window's when the times follow it;
     * [alarmAtSec]/[awakeAtSec]: when the smart alarm rang and when the strap's data confirmed the wearer awake.
     */
    fun quiet(
        enabled: Boolean, times: String?, customSet: Boolean, baseStart: Int, baseEnd: Int, lead: Int,
        endWhenAwake: Boolean, extension: Int, alarmAtSec: Long?, awakeAtSec: Long?, dnd: Boolean,
        atSec: Long = System.currentTimeMillis() / 1000, zone: String = java.time.ZoneId.systemDefault().id,
    ): Quiet? {
        val args = JSONObject().put("enabled", enabled).put("customSet", customSet).put("baseStart", baseStart)
            .put("baseEnd", baseEnd).put("lead", lead).put("endWhenAwake", endWhenAwake).put("extension", extension)
            .put("dnd", dnd).put("at", atSec).put("timeZone", zone)
        times?.let { args.put("times", it) }
        alarmAtSec?.let { args.put("alarmAt", it) }
        awakeAtSec?.let { args.put("awakeAt", it) }
        val o = CoreMath.call("wrist.quiet", args) ?: return null
        fun optInt(k: String) = if (o.has(k) && !o.isNull(k)) o.optInt(k) else null
        fun optLong(k: String) = if (o.has(k) && !o.isNull(k)) o.optLong(k) else null
        return Quiet(o.optBoolean("quiet"), optInt("start"), optInt("end"), optLong("windowStart"),
                     optLong("nextBoundaryMs"), o.optBoolean("endsWhenAwake"), o.optString("times") == "sleep")
    }

    /** What the host knows about a post as it arrives. */
    data class Post(
        val update: Boolean = false, val groupSummary: Boolean = false, val ongoing: Boolean = false,
        val onlyAlertOnce: Boolean = false,
    )

    /** The facts the host knows about one alert (`WristAlertPolicy.Facts`). */
    data class Facts(
        val master: Boolean, val channelEnabled: Boolean, val strapReady: Boolean, val worn: Boolean,
        val onlyWhenWorn: Boolean, val quiet: Boolean, val cue: String? = null, val test: Boolean = false,
        val hidden: Boolean = false, val post: Post? = null,
    )

    /**
     * `WristAlertPolicy.decide`: "buzz", "keep" (leave what runs, start nothing) or a reason for silence ("off",
     * "notReady", "channelOff", "hidden", "notWorn", "quiet").
     */
    fun decide(f: Facts): String? {
        val args = JSONObject().put("master", f.master).put("channelEnabled", f.channelEnabled)
            .put("strapReady", f.strapReady).put("worn", f.worn).put("onlyWhenWorn", f.onlyWhenWorn)
            .put("quiet", f.quiet).put("test", f.test).put("hidden", f.hidden)
        f.cue?.let { args.put("cue", it) }
        f.post?.let {
            args.put("post", JSONObject().put("update", it.update).put("groupSummary", it.groupSummary)
                .put("ongoing", it.ongoing).put("onlyAlertOnce", it.onlyAlertOnce))
        }
        return CoreMath.call("wrist.decide", args)?.optString("decision")?.ifEmpty { null }
    }

    /** Call before message (`WristAlertPolicy.waitsForPhone`, `mayBuzzBesideCall`). */
    fun waitsForPhone(incoming: Boolean, untyped: Boolean, phoneCallAlerts: Boolean): Boolean? =
        CoreMath.call("wrist.call", JSONObject().put("incoming", incoming).put("untyped", untyped)
            .put("phoneCallAlerts", phoneCallAlerts))?.optBoolean("waits")

    fun mayBuzzBesideCall(waited: Boolean, ringing: Boolean, phoneCallAlerts: Boolean): Boolean? =
        CoreMath.call("wrist.call", JSONObject().put("waited", waited).put("ringing", ringing)
            .put("phoneCallAlerts", phoneCallAlerts))?.optBoolean("mayBuzz")

    /** A new alert's course (`WristAlertRepeat.plan`), with what a double tap does and whether a stop is remembered. */
    data class Plan(
        val pulses: Int, val repeats: Boolean, val intervalMs: Long, val timeoutMs: Long,
        val stopOnTap: Boolean, val dismissOnTap: Boolean, val remembersSilence: Boolean,
    )

    fun plan(kind: String, loops: Int, delaySeconds: Int, timeoutSeconds: Int, dismiss: Boolean, source: String,
             fresh: Boolean): Plan? {
        val o = CoreMath.call("wrist.plan", JSONObject().put("kind", kind).put("loops", loops)
            .put("delay", delaySeconds).put("timeout", timeoutSeconds).put("dismiss", dismiss)
            .put("source", source).put("fresh", fresh)) ?: return null
        val p = o.optJSONObject("plan") ?: return null
        val tap = o.optJSONObject("tap") ?: JSONObject()
        return Plan(p.optInt("pulses", 1), p.optBoolean("repeats"), p.optLong("intervalMs"), p.optLong("timeoutMs"),
                    tap.optBoolean("stop"), tap.optBoolean("dismiss"), o.optBoolean("remembersSilence"))
    }

    /** One tick of a repeating alert: buzz and come back at [nextDueMs], or stop. */
    sealed class Step {
        data class Buzz(val nextDueMs: Long) : Step()
        object TimedOut : Step()
        object Gone : Step()
    }

    fun step(dueMs: Long, nowMs: Long, remainingMs: Long, intervalMs: Long, valid: Boolean): Step? {
        val o = CoreMath.call("wrist.step", JSONObject().put("dueMs", dueMs).put("nowMs", nowMs)
            .put("remainingMs", remainingMs).put("intervalMs", intervalMs).put("valid", valid)) ?: return null
        return when (o.optString("step")) {
            "buzz" -> Step.Buzz(o.optLong("nextDueMs"))
            "timedOut" -> Step.TimedOut
            else -> Step.Gone
        }
    }

    /** The RUN_HAPTICS_PATTERN payload for [pulses] whole patterns on the connected strap (`StrapBuzz`). */
    fun buzzPayload(pulses: Int, whoop5: Boolean): ByteArray? {
        val o = CoreMath.call("wrist.buzzPayload", JSONObject().put("pulses", pulses)
            .put("family", if (whoop5) "whoop5" else "whoop4")) ?: return null
        val a = o.optJSONArray("payload") ?: return null
        return ByteArray(a.length()) { a.optInt(it).toByte() }
    }

    /**
     * The wake the strap's data confirms for the quiet window that began at [windowStartSec] (`QuietWakeRead`), null
     * until it shows the wearer awake. Reads the store: off the main thread.
     */
    fun confirmedWake(context: Context, windowStartSec: Long, nowSec: Long = System.currentTimeMillis() / 1000): Long? {
        if (!SwiftCore.available) return null
        CoreRead.open(context)
        val text = SwiftCore.call("notify.confirmedWake", JSONObject().put("windowStart", windowStartSec)
            .put("timeZone", java.time.ZoneId.systemDefault().id).put("at", nowSec).toString()) ?: return null
        val o = runCatching { JSONObject(text) }.getOrNull()?.takeUnless { it.has("error") } ?: return null
        return if (o.has("wake") && !o.isNull("wake")) o.optLong("wake") else null
    }
}
