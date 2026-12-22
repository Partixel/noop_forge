package com.noop.ui.forge

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.noop.core.CoreFasting
import com.noop.core.CoreShadow
import java.util.concurrent.TimeUnit

/** Android may wake late. The shared timer records the scheduled instant and ignores cancelled starts. */
class FastingStartWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val state = CoreFasting.state(applicationContext) ?: return Result.retry()
        state.due?.let { schedule(applicationContext, it) }
        FastingNotification.follow(applicationContext, state.running)
        CoreShadow.noteDataChanged()
        return Result.success()
    }

    companion object {
        private const val WORK = "fasting.afterDinner"

        fun refresh(context: Context) {
            val state = CoreFasting.state(context) ?: return
            schedule(context, state.due)
            FastingNotification.follow(context, state.running)
            CoreShadow.noteDataChanged()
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
