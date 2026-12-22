package com.noop.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fork (DX23876), Forge wave 2: the fasting timer from the shared core (`CoreFasting.swift` over `FastingTimer`). This
 * only turns the JSON into Kotlin values; when a fast may start, how a meal ends it, the "16 h 10" wording of a length
 * and the lengths offered are the core's, so the card, the Log sheet, the ongoing notification and the timeline read
 * the clock the iPhone reads. Blocking; call off the main thread.
 */
object CoreFasting {
    /** A running fast at the moment it was read. */
    data class Running(
        val id: String, val startTs: Long, val targetMinutes: Int?, val elapsedSeconds: Long,
        val targetEndTs: Long?, val remainingSeconds: Long?, val targetReached: Boolean,
        val elapsedText: String, val remainingText: String?,
    )

    /** An ended fast as the timeline and the card show it: "Fasted 16 h 10". */
    data class Line(val id: String, val startTs: Long, val endTs: Long, val seconds: Long, val durationText: String)

    const val START = "fasting.remind.start"
    const val END = "fasting.remind.end"
    data class Reminder(val start: Boolean, val event: Long, val fire: Long)

    data class State(
        val reminders: List<Reminder>,
        val running: Running?, val asksToEnd: Boolean, val defaultTargetMinutes: Int, val reminder: Long?, val choicesHours: List<Int>,
        val ended: List<Line>, val due: Long?, val transitionAt: Long?, val lastTargetEnd: Long?,
    )

    data class Automation(val afterDinner: Boolean, val delayMinutes: Int, val endWithFood: Boolean,
                          val targetHours: Int, val beforeBed: Boolean, val leadMinutes: Int, val autoEnd: Boolean)

    fun automation(context: Context, update: Automation? = null): Automation? {
        CoreRead.open(context)
        val args = JSONObject()
        if (update != null) {
            args.put("targetHours", update.targetHours)
            args.put("afterDinner", update.afterDinner).put("delayMinutes", update.delayMinutes)
                .put("beforeBed", update.beforeBed).put("leadMinutes", update.leadMinutes)
                .put("endWithFood", update.endWithFood).put("autoEnd", update.autoEnd)
        }
        val value = obj("fasting.automation", args) ?: return null
        return Automation(value.getBoolean("afterDinner"), value.getInt("delayMinutes"), value.getBoolean("endWithFood"),
                          value.getInt("targetHours"), value.getBoolean("beforeBed"), value.getInt("leadMinutes"), value.optBoolean("autoEnd", true))
    }

    /** The running fast, the pending meal question, the configured length and the fasts that ended in the last [days]. */
    fun state(context: Context, days: Int = 0, day: String? = null,
              zone: String = java.time.ZoneId.systemDefault().id): State? {
        CoreRead.open(context)
        val prefs = com.noop.ui.NoopPrefs.of(context)
        val args = CoreRhythm.sleepArgs(context, zone).put("days", days).put("day", day)
        if (prefs.getBoolean(START, false)) args.put("startLead", prefs.getInt("$START.minutes", 15))
        if (prefs.getBoolean(END, false)) args.put("endLead", prefs.getInt("$END.minutes", 15))
        val o = obj("fasting.state", args) ?: return null
        val alerts = o.getJSONArray("reminders")
        return State(
            reminders = List(alerts.length()) { index ->
                val alert = alerts.getJSONObject(index)
                Reminder(alert.getBoolean("start"), alert.getLong("event"), alert.getLong("fire"))
            },
            due = o.long("due"), transitionAt = o.long("transitionAt"), lastTargetEnd = o.long("lastTargetEnd"),
            running = o.optJSONObject("running")?.let(::running),
            asksToEnd = o.optBoolean("asksToEnd"),
            defaultTargetMinutes = o.getInt("defaultTargetMinutes"), reminder = o.long("reminder"),
            choicesHours = o.optJSONArray("choicesHours")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty(),
            ended = o.optJSONArray("ended")?.let(::lines).orEmpty(),
        )
    }

    /** Starts a fast now aiming for [targetMinutes] (null: no length); a running fast is kept as it is. */
    fun start(context: Context, targetMinutes: Int?): Running? {
        CoreRead.open(context)
        val args = JSONObject()
        if (targetMinutes != null) args.put("targetMinutes", targetMinutes)
        return obj("fasting.start", args)?.let(::running).also { CoreShadow.noteDataChanged() }
    }

    fun setTarget(context: Context, minutes: Int?): Running? {
        CoreRead.open(context)
        val args = JSONObject()
        if (minutes != null) args.put("minutes", minutes)
        return obj("fasting.setTarget", args)?.let(::running).also { CoreShadow.noteDataChanged() }
    }

    /** Ends the running fast now. "kept", "dropped" (stopped within a minute, not kept) or "none". */
    fun stop(context: Context, expectedId: String? = null): String {
        CoreRead.open(context)
        return (obj("fasting.stop", JSONObject().put("id", expectedId))?.optString("outcome") ?: "none").also { CoreShadow.noteDataChanged() }
    }

    /** The answer to "Did this meal end your fast?"; asked once per fast either way. */
    fun answer(context: Context, endFast: Boolean): String {
        CoreRead.open(context)
        return (obj("fasting.answer", JSONObject().put("end", endFast))?.optString("outcome") ?: "none")
            .also { CoreShadow.noteDataChanged() }
    }

    fun edit(context: Context, id: String, start: Long, end: Long?): Boolean {
        CoreRead.open(context)
        val args = JSONObject().put("id", id).put("start", start).put("end", end)
        return (obj("fasting.edit", args)?.optBoolean("ok") == true).also { if (it) CoreShadow.noteDataChanged() }
    }

    /** Removes an ended fast; the undo bar calls this once it has gone. True when it was removed. */
    fun delete(context: Context, id: String): Boolean {
        CoreRead.open(context)
        return (obj("fasting.delete", JSONObject().put("id", id))?.optBoolean("ok") == true)
            .also { if (it) CoreShadow.noteDataChanged() }
    }

    // MARK: - Plumbing

    private fun running(o: JSONObject) = Running(
        id = o.optString("id"), startTs = o.optLong("startTs"), targetMinutes = o.int("targetMinutes"),
        elapsedSeconds = o.optLong("elapsedSeconds"), targetEndTs = o.long("targetEndTs"),
        remainingSeconds = o.long("remainingSeconds"), targetReached = o.optBoolean("targetReached"),
        elapsedText = o.optString("elapsedText"),
        remainingText = if (o.isNull("remainingText") || !o.has("remainingText")) null else o.optString("remainingText"),
    )

    private fun lines(a: JSONArray): List<Line> = (0 until a.length()).mapNotNull { i ->
        a.optJSONObject(i)?.let { o ->
            Line(o.optString("id"), o.optLong("startTs"), o.optLong("endTs"), o.optLong("seconds"), o.optString("durationText"))
        }
    }

    private fun obj(op: String, args: JSONObject): JSONObject? {
        if (!SwiftCore.available) return null
        val text = SwiftCore.call(op, args.toString())?.takeIf { it != "null" } ?: return null
        return runCatching { JSONObject(text) }.getOrNull()?.takeIf { !it.has("error") }
    }

    private fun JSONObject.int(key: String): Int? = if (isNull(key) || !has(key)) null else optInt(key)
    private fun JSONObject.long(key: String): Long? = if (isNull(key) || !has(key)) null else optLong(key)
}
