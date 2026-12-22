package com.noop.notif

import android.app.AlarmManager
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.Condition
import android.service.notification.ConditionProviderService
import com.noop.R
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Own one automatic rule so ending Quiet Hours never clears manual DND or another app's rule. */
internal object QuietHoursDnd {
    private const val OPT_IN = "notif.quietDnd"
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var pendingEdit: ScheduledFuture<*>? = null
    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)!!
    private fun owner(c: Context) = ComponentName(c, QuietHoursProvider::class.java)
    fun conditionId(c: Context): Uri = Condition.newId(c).appendPath("quiet-hours").build()
    fun granted(c: Context) = manager(c).isNotificationPolicyAccessGranted

    fun openSettings(c: Context, launch: (Intent) -> Unit): Boolean {
        // Android's per-package action is outside the public SDK. Some devices only expose the list.
        val detail = Intent("android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS",
            Uri.fromParts("package", c.packageName, null))
        return openFirst(listOf(detail, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)), launch)
    }

    fun openSchedule(c: Context): Boolean {
        val id = runCatching { rule(c)?.key }.getOrNull()
        return openFirst(scheduleIntents(id, Build.VERSION.SDK_INT)) { c.startActivity(it) }
    }

    internal fun scheduleIntents(id: String?, sdk: Int): List<Intent> = buildList {
        if (sdk >= 35 && id != null) {
            add(Intent(Settings.ACTION_AUTOMATIC_ZEN_RULE_SETTINGS).putExtra(Settings.EXTRA_AUTOMATIC_ZEN_RULE_ID, id))
        }
        add(Intent("android.settings.ZEN_MODE_AUTOMATION_SETTINGS"))
        add(Intent("android.settings.ZEN_MODE_SETTINGS"))
    }

    private fun openFirst(intents: List<Intent>, launch: (Intent) -> Unit): Boolean =
        intents.any { intent ->
            try {
                launch(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

    private fun rule(c: Context) = manager(c).automaticZenRules.entries.firstOrNull {
        it.value.owner == owner(c) && it.value.conditionId == conditionId(c)
    }

    fun enabled(c: Context): Boolean = NotifPrefs.getBool(c, OPT_IN, false) && granted(c) &&
        runCatching { rule(c)?.value?.isEnabled == true }.getOrDefault(false)

    @Suppress("DEPRECATION") // The owner-based constructor also supports Android 8 and 9.
    fun setEnabled(c: Context, requested: Boolean): Boolean {
        if (!granted(c)) {
            NotifPrefs.setBool(c, OPT_IN, false)
            refresh(c)
            return false
        }
        val success = runCatching {
            val existing = rule(c)
            when {
                !requested -> existing == null || manager(c).removeAutomaticZenRule(existing.key)
                existing == null -> manager(c).addAutomaticZenRule(AutomaticZenRule(
                    c.getString(R.string.l10n_notifications_settings_screen_quiet_hours_706b24d0),
                    owner(c), conditionId(c), NotificationManager.INTERRUPTION_FILTER_PRIORITY, true
                )) != null
                existing.value.isEnabled -> true
                else -> manager(c).updateAutomaticZenRule(existing.key, existing.value.apply { isEnabled = true })
            }
        }.getOrDefault(false)
        if (success) NotifPrefs.setBool(c, OPT_IN, requested)
        refresh(c)
        return enabled(c)
    }

    // Re-arm after a force stop and warm the sleep window before a main-thread wrist alert.
    fun restore(context: Context) {
        if (NotifPrefs.getBool(context, OPT_IN, false)) {
            refresh(context, checkZone = true)
        } else if (NotifPrefs.getBool(context, NotifPrefs.QUIET, false) && WristAlertPolicy.followsSleep(context)) {
            worker.execute {
                WristAlertPolicy.quietWindow(context)
                QuietWakeFacts.configure(context)
            }
        }
        if (!NotifPrefs.getBool(context, OPT_IN, false)) checkZone(context)
    }

    // Only coalesce UI edits. Broadcast receivers must always get their completion callback.
    @Synchronized
    fun scheduleEdited(context: Context) {
        val app = context.applicationContext
        pendingEdit?.cancel(false)
        pendingEdit = worker.schedule({ updateRule(app) }, 300, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun refresh(context: Context, checkZone: Boolean = false, finished: () -> Unit = {}) {
        val app = context.applicationContext
        pendingEdit?.cancel(false)
        pendingEdit = null
        worker.execute {
            try {
                val zone = java.time.ZoneId.systemDefault().id
                if (checkZone) updateZone(app, zone)
                updateRule(app, zone)
            } finally {
                finished()
            }
        }
    }

    fun checkZone(context: Context, refreshFasting: Boolean = false) {
        val app = context.applicationContext
        worker.execute {
            val zone = java.time.ZoneId.systemDefault().id
            if (updateZone(app, zone, refreshFasting)) updateRule(app, zone)
        }
    }

    // Accessed only on worker. A persisted zone can outlive a failed scheduling refresh.
    private var retryFastingRefresh = false

    private fun updateZone(context: Context, zone: String, refreshFasting: Boolean = false): Boolean {
        val changed = runCatching { com.noop.core.CoreRhythm.observeZone(context, zone) }.getOrNull()
            ?: return false
        if (changed || retryFastingRefresh || refreshFasting) {
            retryFastingRefresh = !runCatching { com.noop.ui.forge.FastingStartWorker.refresh(context, zone = zone) }
                .onFailure { android.util.Log.w("QuietHours", "Could not refresh fasting schedule", it) }
                .getOrDefault(false)
        }
        return changed
    }

    private fun updateRule(context: Context, zone: String = java.time.ZoneId.systemDefault().id) {
        try {
            QuietWakeFacts.configure(context, zone)
            sync(context, zone)
        } catch (e: RuntimeException) {
            android.util.Log.w("QuietHours", "Could not update the automatic rule", e)
        }
    }

    private fun sync(c: Context, zone: String) {
        val alarms = c.getSystemService(AlarmManager::class.java)!!
        val pending = PendingIntent.getBroadcast(c, 0, Intent(c, QuietHoursReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (!granted(c)) {
            if (NotifPrefs.getBool(c, OPT_IN, false)) NotifPrefs.setBool(c, OPT_IN, false)
            alarms.cancel(pending)
            return
        }
        val current = rule(c)
        if (current == null || !current.value.isEnabled) {
            alarms.cancel(pending)
            return
        }
        val on = NotifPrefs.getBool(c, OPT_IN, false) && NotifPrefs.getBool(c, NotifPrefs.QUIET, false)
        // The core's answer, without the phone's Do Not Disturb: this rule is what turns it on.
        val quiet = if (on) WristAlertPolicy.quiet(c, followDnd = false, zone = zone) else null
        val active = quiet?.quiet == true
        val next = quiet?.nextBoundaryMs
        if (next == null) {
            alarms.cancel(pending)
        } else {
            try {
                if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
                }
            } catch (_: SecurityException) {
                // Exact alarm access may change between checking it and setting the alarm.
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
            }
        }
        val condition = Condition(conditionId(c), current.value.name,
            if (active) Condition.STATE_TRUE else Condition.STATE_FALSE)
        if (Build.VERSION.SDK_INT >= 29) {
            manager(c).setAutomaticZenRuleState(current.key, condition)
        } else {
            val provider = QuietHoursProvider.connected
            if (provider != null) provider.notifyCondition(condition)
            else ConditionProviderService.requestRebind(owner(c))
        }
    }
}

/** Android binds this provider for the lifetime of its subscription to the Quiet Hours rule. */
class QuietHoursProvider : ConditionProviderService() {
    companion object {
        @Volatile internal var connected: QuietHoursProvider? = null
            private set
    }

    override fun onConnected() { connected = this }
    override fun onSubscribe(conditionId: Uri) {
        if (conditionId == QuietHoursDnd.conditionId(this)) QuietHoursDnd.refresh(this)
    }
    override fun onUnsubscribe(conditionId: Uri) = Unit
    override fun onDestroy() {
        if (connected === this) connected = null
        super.onDestroy()
    }
}

class QuietHoursReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val checkZone = when (intent.action) {
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> true
            else -> false
        }
        QuietHoursDnd.refresh(context, checkZone = checkZone) { result.finish() }
    }
}
