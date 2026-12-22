package com.noop.ui.forge

import android.content.Context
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
            val alert = state.reminders.firstOrNull {
                it.event == event && it.fire == inputData.getLong("fire", 0) && it.start == inputData.getBoolean("start", false)
            }
            if (alert != null) {
                val prefs = com.noop.ui.NoopPrefs.of(applicationContext)
                val key = if (alert.start) CoreFasting.START else CoreFasting.END
                if (prefs.getLong("$key.sent", 0) != event) {
                    FastingNotification.remind(applicationContext, alert)
                    prefs.edit().putLong("$key.sent", event).apply()
                }
            }
            return Result.success()
        }
        reminders(applicationContext, state)
        state.due?.let { schedule(applicationContext, it) }
        FastingNotification.follow(applicationContext, state.running)
        CoreShadow.noteDataChanged()
        return Result.success()
    }

    companion object {
        private const val WORK = "fasting.afterDinner"

        fun refresh(context: Context) {
            val state = CoreFasting.state(context) ?: return
            reminders(context, state)
            schedule(context, state.due)
            FastingNotification.follow(context, state.running)
            CoreShadow.noteDataChanged()
        }

        private fun reminders(context: Context, state: CoreFasting.State) {
            val manager = WorkManager.getInstance(context)
            val now = System.currentTimeMillis()
            for (start in listOf(true, false)) {
                val key = if (start) CoreFasting.START else CoreFasting.END
                val alert = state.reminders.firstOrNull { it.start == start }
                if (alert == null) {
                    manager.cancelUniqueWork(key)
                    continue
                }
                val delay = alert.fire * 1000 - now
                if (delay < -30_000) continue
                val request = OneTimeWorkRequestBuilder<FastingStartWorker>()
                    .setInputData(workDataOf("event" to alert.event, "fire" to alert.fire, "start" to start))
                    .setInitialDelay(delay.coerceAtLeast(0), TimeUnit.MILLISECONDS)
                    .build()
                manager.enqueueUniqueWork(key, ExistingWorkPolicy.REPLACE, request)
            }
        }

        private fun schedule(context: Context, due: Long?) {
            val manager = WorkManager.getInstance(context)
            if (due == null) {
                manager.cancelUniqueWork(WORK)
            } else {
                val request = OneTimeWorkRequestBuilder<FastingStartWorker>()
                    .setInitialDelay((due * 1000 - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                    .build()
                manager.enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
            }
        }
    }
}
