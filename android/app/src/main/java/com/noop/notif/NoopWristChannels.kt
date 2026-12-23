package com.noop.notif

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import com.noop.R
import com.noop.alarm.SmartAlarmReceiver
import com.noop.alarm.SmartAlarmStore
import com.noop.alarm.WindDownScheduler
import com.noop.alarm.WindDownStore
import com.noop.ble.WhoopConnectionService
import com.noop.core.CoreActivity
import com.noop.core.TrainingGuidancePrefs
import com.noop.core.CoreMessages
import com.noop.core.CoreTrainingReminders
import com.noop.ingest.ImportProgress
import com.noop.ui.CoachBriefScheduler
import com.noop.ui.CoachBriefSettings
import com.noop.ui.CoachReminders
import com.noop.ui.BiofeedbackPrefs
import com.noop.ui.InactivityPrefs
import com.noop.ui.NoopPrefs
import com.noop.ui.WorkoutVoice
import com.noop.ui.WorkoutVoicePrefs
import com.noop.core.CoreFasting
import com.noop.ui.forge.FastingNotification
import com.noop.ui.forge.FoodReminderWorker
import com.noop.ui.forge.FoodReminders
import com.noop.ui.forge.RestNotification
import com.noop.ui.forge.RestTimerPrefs
import com.noop.ui.forge.studio.StudioReminderScheduler
import com.noop.ui.forge.studio.StudioReminderWorker

/**
 * Built-in channels are selectable before Android receives a first post. Reference the senders' IDs
 * without creating system channels, so each sender retains its own sound and importance settings.
 */
internal object NoopWristChannels {
    private val titles = mapOf(
        ActivitySuggestionNotifier.CHANNEL_ID to R.string.notif_own_activity,
        AppMessageNotifier.MESSAGES_CHANNEL to R.string.messages_section_title,
        BatteryAlertNotifier.CHANNEL_ID to R.string.battery_channel_name,
        BodyReminderWorker.CHANNEL to R.string.forge_body_title,
        CoachBriefScheduler.CHANNEL_ID to R.string.coach_brief_channel_name,
        CoachReminders.CHANNEL_ID to R.string.notif_own_coach,
        FertileReminderWorker.CHANNEL to R.string.forge_cy_cycle_update,
        FastingNotification.CHANNEL to R.string.w23_channel,
        FoodReminderWorker.CHANNEL to R.string.food_reminder_channel,
        GoalNoticeNotifier.CHANNEL_ID to R.string.forge_gn_channel,
        IllnessAlertNotifier.CHANNEL_ID to R.string.notif_illness_channel_name,
        ImportProgress.CHANNEL_ID to R.string.notif_import_channel_name,
        InactivityNotifier.CHANNEL_ID to R.string.notif_inactivity_channel_name,
        JournalReminderWorker.CHANNEL to R.string.journal_reminder_title,
        MorningAdviceNotifier.CHANNEL to R.string.forge_tg_morning_title,
        ReportAnswerNotifier.CHANNEL_ID to R.string.report_notice_switch,
        ScheduledReportNotifier.CHANNEL_ID to R.string.notif_reports_channel_name,
        SessionRatingReminderWorker.CHANNEL to R.string.forge_rating_reminder_channel,
        SmartAlarmReceiver.CHANNEL_ID to R.string.forge_sl_smart_alarm,
        StressCheckInNotifier.CHANNEL_ID to R.string.notif_stress_check_ins,
        StudioReminderWorker.CHANNEL to R.string.notif_own_studio,
        TrainingLoadNotifier.CHANNEL to R.string.forge_w_training_load,
        WhoopConnectionService.CHANNEL_ID to R.string.fgs_channel_name,
        WindDownScheduler.CHANNEL_ID to R.string.l10n_smart_alarm_screen_wind_down_nudge_5ca87a0f,
        WorkoutVoice.WARNING_CHANNEL to R.string.wv_warnings,
    )

    val restChannelIds: Set<String> = setOf(
        RestNotification.channelId(sound = false, haptics = false),
        RestNotification.channelId(sound = false, haptics = true),
        RestNotification.channelId(sound = true, haptics = false),
        RestNotification.channelId(sound = true, haptics = true),
    ) + RestNotification.TONES.flatMap { tone ->
        listOf(true, false).map { haptics -> RestNotification.channelId(sound = true, haptics = haptics, tone = tone) }
    }

    // Filter after merging the catalogue, Android channels and remembered posts. A disabled
    // source can still have entries in all three, and its saved wrist pattern should survive.
    fun label(id: String, text: (Int) -> String): String =
        text(if (id in restChannelIds) R.string.forge_rest_channel else titles.getValue(id))

    fun shared(id: String): Boolean = when (id) {
        ScheduledReportNotifier.CHANNEL_ID, BatteryAlertNotifier.CHANNEL_ID, CoachReminders.CHANNEL_ID,
        BodyReminderWorker.CHANNEL, GoalNoticeNotifier.CHANNEL_ID, FoodReminderWorker.CHANNEL, FastingNotification.CHANNEL,
        AppMessageNotifier.MESSAGES_CHANNEL -> true
        else -> false
    }

    fun hidden(context: Context): Set<String> = buildSet {
        titles.keys.filterTo(this) { isHidden(context, it) }
        val active = RestNotification.activeChannel(context)
        restChannelIds.filterTo(this) { it != active }
        addAll(RestNotification.LEGACY_CHANNEL_IDS)
    }

    /** Delivery checks just the posting channel, using the same rules as the list and its count. */
    fun isHidden(context: Context, id: String): Boolean = when (id) {
        ActivitySuggestionNotifier.CHANNEL_ID -> !ActivitySuggestionNotifier.on(context)
        AppMessageNotifier.MESSAGES_CHANNEL -> {
            val prefs = NoopPrefs.of(context)
            CoreMessages.topics.all { prefs.getBoolean(CoreMessages.topicOffKey(it), false) }
        }
        BatteryAlertNotifier.CHANNEL_ID -> !NoopPrefs.batteryAlerts(context)
        BodyReminderWorker.CHANNEL ->
            !BodyMeasurementReminder.weeklyEnabled(context) && !BodyMeasurementReminder.dailyEnabled(context)
        CoachBriefScheduler.CHANNEL_ID -> !NoopPrefs.coachEnabled(context) || !CoachBriefSettings.from(context).enabled
        CoachReminders.CHANNEL_ID -> !NoopPrefs.coachEnabled(context) ||
            (!CoachReminders.checkIn(context).enabled && !CoachReminders.planRemindersEnabled(context))
        FertileReminderWorker.CHANNEL -> !NoopPrefs.cycleTracking(context) || !CyclePagePrefs.reminder(context)
        FastingNotification.CHANNEL -> {
            val prefs = NoopPrefs.of(context)
            !FastingNotification.enabled(context) &&
                !prefs.getBoolean(CoreFasting.START, false) && !prefs.getBoolean(CoreFasting.END, false)
        }
        FoodReminderWorker.CHANNEL ->
            !FoodReminders.on(context, FoodReminders.MORNING) && !FoodReminders.on(context, FoodReminders.EVENING)
        GoalNoticeNotifier.CHANNEL_ID -> GoalNoticeNotifier.Kind.entries.none { GoalNoticeNotifier.isOn(context, it) } &&
            GoalNoticeNotifier.PeriodKind.entries.none { GoalNoticeNotifier.isOn(context, it) }
        IllnessAlertNotifier.CHANNEL_ID -> !NoopPrefs.illnessWatch(context)
        InactivityNotifier.CHANNEL_ID -> !InactivityPrefs.enabled(context)
        JournalReminderWorker.CHANNEL -> !JournalReminder.enabled(context)
        MorningAdviceNotifier.CHANNEL -> !MorningAdviceNotifier.enabled(context)
        ReportAnswerNotifier.CHANNEL_ID -> !ReportAnswerNotifier.isOn(context)
        ScheduledReportNotifier.CHANNEL_ID -> !NoopPrefs.morningReportEnabled(context) &&
            !NoopPrefs.postWorkoutReportEnabled(context) && !NoopPrefs.strainTargetEnabled(context)
        SessionRatingReminderWorker.CHANNEL -> CoreTrainingReminders.prompt(context) == "off"
        SmartAlarmReceiver.CHANNEL_ID -> !SmartAlarmStore.from(context).enabled
        StressCheckInNotifier.CHANNEL_ID -> !BiofeedbackPrefs.automaticCheckIns(context)
        StudioReminderWorker.CHANNEL -> !StudioReminderScheduler.isOn(context)
        TrainingLoadNotifier.CHANNEL -> !TrainingLoadNotifier.enabled(context)
        WindDownScheduler.CHANNEL_ID -> !WindDownStore.from(context).enabled
        WorkoutVoice.WARNING_CHANNEL -> !WorkoutVoicePrefs.notifications(context)
        in RestNotification.LEGACY_CHANNEL_IDS -> true
        // An open workout can deliver this channel even when phone banners are off.
        in restChannelIds -> id != RestNotification.activeChannel(context)
        else -> false
    }

    // Keep the wrist alert count in sync with the notification settings.
    // Settings from other screens are read afresh when entering this screen.
    fun observeHidden(context: Context, notifications: SharedPreferences, onChanged: (Set<String>) -> Unit): () -> Unit {
        var current = hidden(context)
        val stop = observeSources(context, notifications) {
            val next = hidden(context)
            if (current != next) {
                current = next
                onChanged(next)
            }
        }
        onChanged(current)
        return stop
    }

    fun observeSources(context: Context, notifications: SharedPreferences, onChanged: () -> Unit): () -> Unit {
        // Only settings read by isHidden can affect the catalogue. Ignore sync and delivery bookkeeping.
        val settings = NoopPrefs.of(context)
        val watched = mapOf(
            notifications to setOf(ReportAnswerNotifier.PREF_ENABLED),
            InactivityPrefs.prefs(context) to setOf(InactivityPrefs.ENABLED),
            CyclePagePrefs.prefs(context) to setOf(CyclePagePrefs.REMINDER),
            settings to buildSet {
                addAll(listOf(
                    NoopPrefs.KEY_AUTO_DETECT_WORKOUTS, CoreActivity.KEY_NOTIFY, NoopPrefs.KEY_BATTERY_ALERTS,
                    BodyMeasurementReminder.WEEKLY_ENABLED, BodyMeasurementReminder.DAILY_ENABLED,
                    NoopPrefs.KEY_COACH_ENABLED, NoopPrefs.KEY_CYCLE_TRACKING, FoodReminders.MORNING,
                    FoodReminders.EVENING, NoopPrefs.KEY_ILLNESS_WATCH, JournalReminder.ENABLED,
                    CoreFasting.START, CoreFasting.END, FastingNotification.ENABLED,
                    TrainingGuidancePrefs.MORNING_ADVICE, NoopPrefs.KEY_REPORT_MORNING, NoopPrefs.KEY_REPORT_WORKOUT,
                    NoopPrefs.KEY_REPORT_STRAIN_TARGET, CoreTrainingReminders.PREFERENCE, BiofeedbackPrefs.KEY_CHECK_IN,
                    BiofeedbackPrefs.KEY_AUTO_NUDGE, StudioReminderScheduler.KEY, TrainingLoadNotifier.KEY_ENABLED,
                    WorkoutVoicePrefs.NOTIFICATIONS, RestTimerPrefs.SOUND, RestTimerPrefs.HAPTICS,
                ))
                GoalNoticeNotifier.Kind.entries.mapTo(this) { "goals.notify.${it.key}" }
                GoalNoticeNotifier.PeriodKind.entries.mapTo(this) { "goals.notify.${it.key}" }
                CoreMessages.topics.mapTo(this) { CoreMessages.topicOffKey(it) }
            },
        )
        val stores = watched.keys
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
            if (key == null || key in watched[store].orEmpty()) onChanged()
        }
        stores.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
        return { stores.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) } }
    }

    fun labels(context: Context, text: (Int) -> String = { context.getString(it) }): Map<String, String> {
        val labels = titles.mapValuesTo(mutableMapOf()) { text(it.value) }
        restChannelIds.forEach { id -> labels[id] = label(id, text) }
        val manager = context.getSystemService(NotificationManager::class.java)
        for (channel in manager?.notificationChannels.orEmpty()) {
            if (channel.id !in RestNotification.LEGACY_CHANNEL_IDS) {
                labels.putIfAbsent(channel.id, channel.name.toString())
            }
        }
        return labels
    }
}
