package com.noop.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import com.noop.analytics.NapCandidate
import org.json.JSONArray
import org.json.JSONObject

/**
 * NapStore — on-device, JSON-in-SharedPreferences persistence for the short-nap REVIEW QUEUE
 * (reimplemented from @cbarrado's PR #569 under NoopApp identity). Deliberately NO Room: a nap candidate
 * is a tiny, transient review item, not a first-class data row — it lives only until the user accepts it
 * (→ `WhoopRepository.addManualNap`, the #508 hand-corrected-nap path) or dismisses it. Mirrors the
 * CaffeineLog JSON-list pattern (org.json + the shared "noop_prefs" store); nothing leaves the device.
 *
 * A candidate carries a stable [NapCandidate]-derived id (start|end) so re-detecting the SAME window on a
 * later offload is idempotent — it won't double-queue, and a window the user already dismissed stays
 * dismissed (tracked in a small dismissed-id set, retention-pruned with the queue).
 *
 * All times are wall-clock unix SECONDS. Pure aside from the single SharedPreferences read/write; the
 * detection itself is the pure [com.noop.analytics.NapDetector].
 */
object NapStore {

    private const val PREFS = "noop_prefs"
    private const val KEY_PENDING = "noop.napPending"
    private const val KEY_DISMISSED = "noop.napDismissedIds"

    /** Drop pending/dismissed entries whose window ended more than this many hours ago — a stale, never
     *  reviewed candidate shouldn't linger, and the blob must stay bounded. */
    private const val RETENTION_HOURS = 36.0

    /** Stable id for a candidate window: a re-detect of the same span maps to the same id (idempotent). */
    fun idFor(c: NapCandidate): String = "${c.start}|${c.end}"

    /** End-ts parsed out of an id ("start|end"), or null if malformed — used only for retention pruning.
     *  Public + pure so the retention/dedup logic is unit-testable without a Context. */
    fun endTsOf(id: String): Long? = id.substringAfter('|', "").toLongOrNull()

    /**
     * Pure enqueue decision: a freshly-detected [candidate] should be queued only when its window isn't
     * already pending AND wasn't previously dismissed. Pulled out of [enqueue] so the dedup contract is
     * unit-testable without SharedPreferences. [pendingIds]/[dismissedIds] are the current id sets.
     */
    fun shouldEnqueue(candidate: NapCandidate, pendingIds: Set<String>, dismissedIds: Set<String>): Boolean {
        val id = idFor(candidate)
        return id !in dismissedIds && id !in pendingIds
    }

    /** Pure retention prune of a dismissed-id set: keep only ids whose window end is at/after [cutoff].
     *  Malformed ids (no parseable end) are dropped. Unit-testable without a Context. */
    fun pruneDismissed(ids: Set<String>, cutoff: Long): Set<String> =
        ids.filter { endTsOf(it)?.let { e -> e >= cutoff } ?: false }.toSet()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Detection can enqueue a nap after the sync timestamp has already changed. */
    fun observePending(context: Context): Flow<List<NapCandidate>> = callbackFlow {
        val store = prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_PENDING) trySend(pending(context))
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        trySend(pending(context))
        awaitClose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /** The pending nap candidates awaiting review, newest window first, stale entries pruned. */
    fun pending(context: Context, nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<NapCandidate> {
        val raw = prefs(context).getString(KEY_PENDING, "") ?: ""
        if (raw.isBlank()) return emptyList()
        val cutoff = nowEpochSec - (RETENTION_HOURS * 3600).toLong()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val start = o.optLong("start", Long.MIN_VALUE)
                val end = o.optLong("end", Long.MIN_VALUE)
                if (start == Long.MIN_VALUE || end == Long.MIN_VALUE || end <= start) return@mapNotNull null
                if (end < cutoff) return@mapNotNull null
                NapCandidate(
                    start = start,
                    end = end,
                    meanHr = if (o.has("meanHr") && !o.isNull("meanHr")) o.optInt("meanHr") else null,
                    confidence = o.optDouble("confidence", 0.0),
                )
            }.sortedByDescending { it.start }
        }.getOrDefault(emptyList())
    }

    /** Dismissed window ids (so a re-detect of an already-reviewed window doesn't re-queue). */
    private fun dismissedIds(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_DISMISSED, emptySet())?.toSet() ?: emptySet()

    private fun encode(candidate: NapCandidate): JSONObject = JSONObject()
        .put("start", candidate.start).put("end", candidate.end)
        .put("meanHr", candidate.meanHr ?: JSONObject.NULL).put("confidence", candidate.confidence)

    private fun decode(row: JSONObject): NapCandidate = NapCandidate(
        row.getLong("start"), row.getLong("end"),
        if (row.isNull("meanHr")) null else row.getInt("meanHr"),
        row.getDouble("confidence"),
    )

    internal data class Review(val pending: List<NapCandidate>, val selected: NapCandidate?)

    private fun reconcile(candidates: List<NapCandidate>, dismissed: Set<String>, now: Long, selected: String?): Review? {
        if (candidates.isEmpty()) return Review(emptyList(), null)
        if (!com.noop.core.SwiftCore.available) return null
        val args = JSONObject().put("candidates", JSONArray(candidates.map(::encode)))
            .put("dismissed", JSONArray(dismissed.toList())).put("now", now).put("selected", selected)
        val result = com.noop.core.SwiftCore.call("nap.review", args.toString()) ?: return null
        return runCatching {
            val answer = JSONObject(result)
            val rows = answer.getJSONArray("pending")
            Review(List(rows.length()) { decode(rows.getJSONObject(it)) }, answer.optJSONObject("selected")?.let(::decode))
        }.getOrNull()
    }

    private fun writePending(context: Context, list: List<NapCandidate>, dismissed: Set<String>? = null) {
        prefs(context).edit().putString(KEY_PENDING, JSONArray(list.map(::encode)).toString()).apply {
            if (dismissed != null) putStringSet(KEY_DISMISSED, dismissed)
        }.apply()
    }

    @Synchronized
    fun enqueue(context: Context, candidate: NapCandidate, nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        val current = pending(context, nowEpochSec)
        val dismissed = pruneDismissed(dismissedIds(context), nowEpochSec - (RETENTION_HOURS * 3600).toLong())
        val next = reconcile(current + candidate, dismissed, nowEpochSec, null)?.pending
            ?: if (shouldEnqueue(candidate, current.map(::idFor).toSet(), dismissed)) {
                (current + candidate).sortedByDescending { it.start }
            } else current
        if (current == next) return false
        writePending(context, next)
        return next.any { it.start <= candidate.start && it.end >= candidate.end }
    }

    @Synchronized
    internal fun refresh(context: Context, selected: String? = null,
                         now: Long = System.currentTimeMillis() / 1000L): Review {
        val current = pending(context, now)
        val dismissed = pruneDismissed(dismissedIds(context), now - (RETENTION_HOURS * 3600).toLong())
        val review = reconcile(current, dismissed, now, selected) ?: return Review(current, null)
        if (current != review.pending) writePending(context, review.pending)
        return review
    }

    @Synchronized
    fun remove(context: Context, id: String, nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<NapCandidate> {
        val next = pending(context, nowEpochSec).filterNot { idFor(it) == id }
        writePending(context, next)
        return next
    }

    /**
     * Dismiss a candidate: drop it from pending AND record its id so a later re-detect can't re-queue it.
     * The dismissed-id set is pruned to the retention horizon so it can't grow without bound.
     */
    @Synchronized
    fun dismiss(context: Context, id: String, nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<NapCandidate> {
        val review = refresh(context, id, nowEpochSec)
        val selected = review.selected ?: review.pending.firstOrNull { idFor(it) == id } ?: return review.pending
        val cutoff = nowEpochSec - (RETENTION_HOURS * 3600).toLong()
        // Keep only still-fresh dismissed ids, then record this one (pure prune, unit-tested).
        val kept = pruneDismissed(dismissedIds(context), cutoff).toMutableSet()
        kept.add(idFor(selected))
        val next = review.pending.filterNot { it == selected }
        writePending(context, next, kept)
        return next
    }
}
