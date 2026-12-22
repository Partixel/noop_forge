package com.noop.ui.forge

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.noop.core.CoreFasting
import com.noop.core.CoreShadow
import java.util.concurrent.TimeUnit

/** Android may wake late. The shared timer records the scheduled instant and ignores cancelled starts. */
class FastingStartWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val state = CoreFasting.state(applicationContext) ?: return Result.retry()
        val event = inputData.getLong("event", 0)
        if (event != 0L) {
            val fire = inputData.getLong("fire", 0)
            val start = inputData.getBoolean("start", false)
            if (start && state.running?.startTs == event &&
                FastingNotification.clearStartReminderForOngoingTimer(applicationContext, event)) {
                return Result.success()
            }
            if (inputData.getBoolean("updateTitle", false)) {
                if (System.currentTimeMillis() / 1000 < event) return Result.retry()
                val matches = if (start) state.running?.startTs == event || state.reminder == event
                    else state.running?.targetEndTs == event || state.lastTargetEnd == event
                if (matches) {
                    FastingNotification.updateReminderTitle(applicationContext, start, event)
                    val running = state.running
                    if (!start && running != null && running.targetEndTs == event) {
                        FastingNotification.restoreTimerTitle(applicationContext, running)
                    }
                }
                return Result.success()
            }
            val alert = state.reminders.firstOrNull { it.event == event && it.fire == fire && it.start == start }
                ?: CoreFasting.Reminder(true, event, fire).takeIf {
                    start && fire == event && state.running?.startTs == event && startAtEvent(applicationContext)
                }
            if (alert != null) {
                val prefs = com.noop.ui.NoopPrefs.of(applicationContext)
                val key = if (alert.start) CoreFasting.START else CoreFasting.END
                if (prefs.getLong("$key.sent", 0) != event) {
                    if (start || !FastingNotification.alertTimerEnding(applicationContext, state.running, event)) {
                        FastingNotification.remind(applicationContext, alert, useTimerSlot = start && state.due == event)
                    }
                    if (alert.fire < event && System.currentTimeMillis() / 1000 < event) {
                        schedule(WorkManager.getInstance(applicationContext), null, "$key.title", event,
                            workDataOf("event" to event, "start" to start, "updateTitle" to true))
                    }
                    prefs.edit().putLong("$key.sent", event).apply()
                }
            }
            return Result.success()
        }
        // An early wake must leave a worker for the pending start.
        val due = state.transitionAt
        if (due != null && "$WORK:$due:0" in tags) return Result.retry()
        reconcile(applicationContext, state, fromWorker = true)
        FastingNotification.follow(applicationContext, state.running)
        CoreShadow.noteDataChanged()
        return Result.success()
    }

    companion object {
        private const val WORK = "fasting.afterDinner"

        private fun startAtEvent(context: Context): Boolean {
            val prefs = com.noop.ui.NoopPrefs.of(context)
            val key = CoreFasting.START
            return prefs.getBoolean(key, false) && prefs.getInt("$key.minutes", 15) == 0
        }

        @Synchronized
        fun refresh(context: Context, notify: Boolean = true,
                    zone: String = java.time.ZoneId.systemDefault().id): Boolean {
            val state = CoreFasting.state(context, zone = zone) ?: return false
            reconcile(context, state)
            FastingNotification.follow(context, state.running)
            if (notify) CoreShadow.noteDataChanged()
            return true
        }

        private fun reconcile(context: Context, state: CoreFasting.State, fromWorker: Boolean = false) {
            val manager = WorkManager.getInstance(context)
            // WorkManager tags each request with its worker class. Read all three jobs in one IO query.
            val tags = try {
                val active = manager.getWorkInfosByTag(FastingStartWorker::class.java.name).get()
                    .filterNot { it.state.isFinished }
                // Older requests only carry the class tag. Reconcile those by unique name once.
                if (active.any { it.tags.size == 1 }) null else active.flatMap { it.tags }.toSet()
            } catch (_: java.util.concurrent.ExecutionException) {
                null
            }
            val due = state.transitionAt
            if (!fromWorker || due != null) schedule(manager, tags, WORK, due)
            for (start in listOf(true, false)) {
                val key = if (start) CoreFasting.START else CoreFasting.END
                val alert = state.reminders.firstOrNull { it.start == start }
                // A start worker can consume the deadline just before the simultaneous alert worker checks it.
                val runningStart = state.running?.startTs
                if (start && alert == null && runningStart != null && startAtEvent(context)
                    && (tags == null || "$key:$runningStart:$runningStart" in tags)) continue
                val data = alert?.let { workDataOf("event" to it.event, "fire" to it.fire, "start" to start) }
                schedule(manager, tags, key, alert?.fire, data ?: Data.EMPTY)
            }
        }

        private fun schedule(manager: WorkManager, active: Set<String>?, key: String, at: Long?, data: Data = Data.EMPTY) {
            val tag = "$key:$at:${data.getLong("event", 0)}"
            if (active != null && tag in active) return
            val delay = at?.let { it * 1000 - System.currentTimeMillis() }
            if (delay == null || delay < -30_000) {
                if (active == null || key in active) manager.cancelUniqueWork(key)
                return
            }
            val request = OneTimeWorkRequestBuilder<FastingStartWorker>()
                .addTag(key)
                .addTag(tag)
                .setInputData(data)
                .setInitialDelay(delay.coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .build()
            manager.enqueueUniqueWork(key, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
