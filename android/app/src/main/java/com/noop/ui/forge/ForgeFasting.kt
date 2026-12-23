package com.noop.ui.forge

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.noop.R
import com.noop.core.CoreFasting
import com.noop.core.CoreShadow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun rememberFastingDay(day: String, pageRevision: Int): CoreFasting.State? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val coreRevision by CoreShadow.dataRevision.collectAsState()
    var state by remember(day) { mutableStateOf<CoreFasting.State?>(null) }
    var asking by remember { mutableStateOf(false) }
    // The page's own revision moves after a meal is logged, which is when the core may have a question waiting.
    LaunchedEffect(day, coreRevision, pageRevision) {
        val read = withContext(Dispatchers.IO) { CoreFasting.state(context, day = day) }
        state = read
        asking = read?.asksToEnd == true
        FastingNotification.follow(context, read?.running)
    }
    val s = state ?: return null
    val transitionAt = s.transitionAt
    LaunchedEffect(transitionAt) {
        val due = transitionAt ?: return@LaunchedEffect
        kotlinx.coroutines.delay((due * 1000 - System.currentTimeMillis()).coerceAtLeast(0))
        withContext(Dispatchers.IO) { FastingStartWorker.refresh(context) }
    }
    if (asking) FastingQuestion(onAnswer = { end ->
        asking = false
        scope.launch(Dispatchers.IO) {
            CoreFasting.answer(context, end)
            if (end) FastingStartWorker.refresh(context, notify = false)
        }
    })
    return s
}

// The mutation already publishes the data change through CoreShadow.
private suspend fun <T> updateFast(context: Context, change: () -> T): T = withContext(Dispatchers.IO) {
    change().also { FastingStartWorker.refresh(context, notify = false) }
}

@Composable
internal fun FoodFastingCard(undo: ForgeUndoState, s: CoreFasting.State, today: Boolean,
                             scope: kotlinx.coroutines.CoroutineScope, cardOffset: () -> Int,
                             setFastHidden: (String, Boolean) -> Unit,
                             onManualChange: (Pair<Boolean, Int>) -> Unit) {
    val context = LocalContext.current
    var editing by remember { mutableStateOf<FastEdit?>(null) }

    ForgeCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space3)) {
            val running = s.running
            if (today && running == null) {
                // A strip, not the page's largest picture: the timer is idle (unslop round, 2026-12-19, as iOS).
                if (s.ended.isEmpty()) ForgePagePhoto(R.drawable.fasting_hero, height = 96.dp)
                var picked by remember(s.defaultTargetMinutes) { mutableStateOf<Int?>(s.defaultTargetMinutes) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FastingIcon()
                    Spacer(Modifier.width(ForgeMetrics.space3))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.w23_fasting_timer), style = Forge.type.body.copy(fontWeight = FontWeight.SemiBold),
                             color = Forge.colors.text)
                        FastingLengthMenu(picked, s.choicesHours) { picked = it }
                    }
                    FastingPill(stringResource(R.string.w23_start), Icons.Rounded.PlayArrow) {
                        val offset = cardOffset()
                        val target = picked
                        scope.launch {
                            val started = updateFast(context) { CoreFasting.start(context, target) }
                            if (started != null) onManualChange(true to offset)
                        }
                    }
                }
                val due = s.due
                if (due != null) {
                    FastStartRow(stringResource(R.string.fast_auto_start), deadlineText(due))
                } else {
                    s.reminder?.let { NextFastCountdown(it) }
                }
            } else if (today && running != null) {
                FastingRunning(running, s.choicesHours, onEdit = {
                    editing = FastEdit(running.id, running.startTs, null)
                }, onEnd = {
                    val offset = cardOffset()
                    scope.launch {
                        val result = updateFast(context) { CoreFasting.stop(context) }
                        if (result == "kept" || result == "dropped") onManualChange(false to offset)
                    }
                }, onLength = { minutes ->
                    scope.launch { updateFast(context) { CoreFasting.setTarget(context, minutes) } }
                })
            }
            s.ended.forEachIndexed { index, line ->
                if (today || index > 0) HorizontalDivider(color = Forge.colors.divider, thickness = 0.5.dp)
                FastingEndedRow(line, onEdit = { editing = FastEdit(line.id, line.startTs, line.endTs) }) {
                    setFastHidden(line.id, true)
                    undo.offer(context.getString(R.string.w23_deleted_fast, line.durationText),
                               failure = context.getString(R.string.w23_not_deleted_fast),
                               undo = { setFastHidden(line.id, false) },
                               commit = {
                                   val removed = updateFast(context) { CoreFasting.delete(context, line.id) }
                                   if (!removed) setFastHidden(line.id, false)
                                   removed
                               })
                }
            }
        }
    }
    editing?.let { line -> FastEditor(line) { editing = null } }
}

@Composable
private fun NextFastCountdown(reminder: Long) {
    var remaining by remember(reminder) { mutableLongStateOf(reminder - System.currentTimeMillis() / 1000) }
    LaunchedEffect(reminder) {
        while (remaining >= 0) {
            delay(1000)
            remaining = reminder - System.currentTimeMillis() / 1000
        }
    }
    FastStartRow(stringResource(R.string.fast_next),
        if (remaining < 0) stringResource(R.string.fast_overdue) else clockDuration(remaining))
}

@Composable
private fun FastStartRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = Forge.type.footnote, color = Forge.colors.textSecondary)
        Text(value, style = Forge.type.captionNumber, color = Forge.colors.text)
    }
}

/** The running fast: since when, the time fasted ticking, End, the length and target end time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FastingRunning(running: CoreFasting.Running, choicesHours: List<Int>, onEnd: () -> Unit, onLength: (Int?) -> Unit, onEdit: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(running.id) { while (true) { now = System.currentTimeMillis() / 1000; delay(1000) } }
    val elapsed = (now - running.startTs).coerceAtLeast(0)
    val startText = remember(running.startTs) { clockText(running.startTs) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FastingIcon()
            Spacer(Modifier.width(ForgeMetrics.space2))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.w23_fasting_since, startText),
                        modifier = Modifier.weight(1f, fill = false), style = Forge.type.footnote,
                        color = Forge.colors.textSecondary)
                    IconButton(onClick = onEdit, modifier = Modifier.height(ForgeMetrics.space6)) {
                        Icon(Icons.Rounded.Edit, stringResource(R.string.forge_lay_edit),
                            modifier = Modifier.size(ForgeMetrics.space4), tint = Forge.colors.textSecondary)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space3),
                    verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                    Text(clockDuration(elapsed), modifier = Modifier.align(Alignment.CenterVertically),
                        style = Forge.type.title1, color = Forge.colors.text, maxLines = 1)
                    FastingPill(stringResource(R.string.w23_end_fast), Icons.Rounded.Stop, onClick = onEnd)
                }
            }
        }
        val endText = running.targetMinutes?.let { length ->
            val end = running.targetEndTs ?: return@let null
            val zone = ZoneId.systemDefault()
            val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
            val tomorrow = Instant.ofEpochSecond(end).atZone(zone).toLocalDate() == today.plusDays(1)
            val time = if (tomorrow) "${stringResource(R.string.forge_nx_tomorrow)}, ${clockText(end)}"
                else remember(end, today, zone) { deadlineText(end) }
            stringResource(R.string.fast_length_until, length / 60, time)
        }
        FastingLengthMenu(running.targetMinutes, choicesHours, label = endText, compact = true, pick = onLength)
    }
}

/** An ended fast: "Fasted 16 h 10", from when to when, and a bin that hands it to the undo bar. */
@Composable
private fun FastingEndedRow(line: CoreFasting.Line, onEdit: () -> Unit, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.w23_fasted, line.durationText), style = Forge.type.body, color = Forge.colors.text)
            Text(stringResource(R.string.w23_time_range, clockText(line.startTs), clockText(line.endTs)), style = Forge.type.footnote,
                 color = Forge.colors.textSecondary)
        }
        IconButton(onClick = onEdit) {
            Icon(Icons.Rounded.Edit, stringResource(R.string.forge_lay_edit), tint = Forge.colors.textSecondary)
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.Delete, stringResource(R.string.w23_delete), tint = Forge.colors.textSecondary)
        }
    }
}

private data class FastEdit(val id: String, val startTs: Long, val endTs: Long?)

@Composable
private fun FastEditor(line: FastEdit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var start by remember { mutableLongStateOf(line.startTs) }
    var end by remember { mutableLongStateOf(line.endTs ?: line.startTs) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text(stringResource(R.string.w23_fasting)) },
        text = {
            Column {
                FastDateTime(stringResource(R.string.w23_start), start) { start = it; failed = false }
                if (line.endTs != null) {
                    FastDateTime(stringResource(R.string.forge_as_end), end) { end = it; failed = false }
                }
                if (failed) Text(stringResource(R.string.fast_edit_error))
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                saving = true
                scope.launch {
                    val saved = updateFast(context) { CoreFasting.edit(context, line.id, start, end.takeIf { line.endTs != null }) }
                    saving = false
                    if (saved) dismiss() else failed = true
                }
            }) { Text(stringResource(R.string.food_save)) }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = dismiss) { Text(stringResource(R.string.food_cancel)) } },
    )
}

@Composable
private fun FastDateTime(label: String, seconds: Long, change: (Long) -> Unit) {
    val context = LocalContext.current
    val date = Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton(onClick = {
            android.app.DatePickerDialog(context, { _, year, month, day ->
                change(date.with(java.time.LocalDate.of(year, month + 1, day)).toEpochSecond())
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }) { Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT))) }
        TextButton(onClick = {
            android.app.TimePickerDialog(context, { _, hour, minute ->
                change(date.with(java.time.LocalTime.of(hour, minute)).toEpochSecond())
            }, date.hour, date.minute, android.text.format.DateFormat.is24HourFormat(context)).show()
        }) { Text(clockText(seconds)) }
    }
}

@Composable
private fun FastingIcon() {
    Box(Modifier.size(34.dp).background(Forge.colors.nutritionAccent.copy(alpha = 0.35f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Timer, null, tint = Forge.colors.nutritionInk, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun FastingPill(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.background(Forge.colors.inset, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, null, tint = Forge.colors.nutritionInk, modifier = Modifier.size(16.dp))
            Text(text, style = Forge.type.footnote.copy(fontWeight = FontWeight.SemiBold), color = Forge.colors.nutritionInk)
        }
    }
}

/** The length picker: no set length, or one of the core's plain choices. */
@Composable
private fun FastingLengthMenu(selected: Int?, choicesHours: List<Int>, label: String? = null, compact: Boolean = false, pick: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.heightIn(min = if (compact) ForgeMetrics.space6 else 36.dp).clickable(role = Role.Button) { open = true }, verticalAlignment = Alignment.CenterVertically) {
            Text(label ?: selected?.let { stringResource(R.string.w23_length, hoursText(it / 60)) } ?: stringResource(R.string.w23_no_length),
                 style = Forge.type.footnote, color = Forge.colors.nutritionInk)
            Icon(Icons.Rounded.UnfoldMore, null, tint = Forge.colors.nutritionInk, modifier = Modifier.size(14.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.w23_no_length)) }, onClick = { open = false; pick(null) })
            choicesHours.forEach { h ->
                DropdownMenuItem(text = { Text(hoursText(h)) }, onClick = { open = false; pick(h * 60) })
            }
        }
    }
}

/** The one question a meal logged during a fast asks: did it end the fast? Asked once per fast. */
@Composable
private fun FastingQuestion(onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.w23_meal_question)) },
        text = { Text(stringResource(R.string.w23_meal_question_body)) },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.w23_end_fast)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.w23_keep_fasting)) } },
    )
}

@Composable
private fun hoursText(hours: Int): String = stringResource(R.string.w23_hours, hours)

internal fun clockText(epochSeconds: Long): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()))

private fun deadlineText(epochSeconds: Long): String {
    val at = Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault())
    if (at.toLocalDate() == java.time.LocalDate.now(at.zone)) return clockText(epochSeconds)
    return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(at)
}

/** A running clock, "16:05:09", as iOS's `Text(timerInterval:)` draws one. */
private fun clockDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
}

/**
 * The ongoing notification while a fast runs (iOS shows a Live Activity): the system chronometer counts up from the
 * start, so it needs no updates. It is the wearer's own running timer, posted only while it runs and only when
 * notifications are allowed, never asked of the conversation ledger (`NotificationExemption.fastingTimer`).
 */
internal object FastingNotification {
    const val CHANNEL = "noop.fasting.timer"
    const val ENABLED = "fasting.ongoingNotification"
    private const val ID = 0x46_41_53 // "FAS"

    fun enabled(context: Context) = com.noop.ui.NoopPrefs.of(context).getBoolean(ENABLED, true)

    @SuppressLint("MissingPermission") // guarded by areNotificationsEnabled()
    fun follow(context: Context, running: CoreFasting.Running?) {
        if (running == null || !enabled(context)) {
            val manager = context.getSystemService(NotificationManager::class.java)
            // An upcoming start can occupy the same slot before the ongoing timer exists.
            if (activeReminder(manager, ID)?.isOngoing() == true) manager.cancel(ID)
            return
        }
        val prefs = com.noop.ui.NoopPrefs.of(context)
        val end = running.targetEndTs
        val endingSoon = end != null && end > System.currentTimeMillis() / 1000 &&
            prefs.getBoolean(CoreFasting.END, false) && prefs.getLong("${CoreFasting.END}.sent", 0) == end
        postTimer(context, running, endingSoon, alert = false)
    }

    fun alertTimerEnding(context: Context, running: CoreFasting.Running?, event: Long): Boolean {
        if (running == null || running.targetEndTs != event || !enabled(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        if (activeReminder(manager, ID, running.startTs)?.isOngoing() != true) return false
        return postTimer(context, running, endingSoon = !running.targetReached, alert = true)
    }

    fun restoreTimerTitle(context: Context, running: CoreFasting.Running) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (activeReminder(manager, ID, running.startTs)?.isOngoing() == true) follow(context, running)
    }

    @Synchronized
    private fun postTimer(context: Context, running: CoreFasting.Running, endingSoon: Boolean, alert: Boolean): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        ensureChannel(context)
        val reached = running.targetReached
        val title = when {
            reached -> R.string.fast_target_time_reached
            endingSoon -> R.string.fast_end_alert_title
            else -> R.string.w23_fasting
        }
        val text = running.targetEndTs?.let {
            context.getString(if (reached) R.string.fast_notification_reached_at else R.string.fast_notification_ends_at, clockText(it))
        }
        val endIntent = Intent(context, EndFastReceiver::class.java)
            .setData(Uri.Builder().scheme("noop").authority("end-fast").appendPath(running.id).build())
        val endAction = PendingIntent.getBroadcast(context, ID, endIntent, PendingIntent.FLAG_IMMUTABLE)
        val titleText = context.getString(title)
        if (!alert) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val current = activeReminder(manager, ID, running.startTs)
            if (current?.isOngoing() == true &&
                current.extras.getCharSequence(android.app.Notification.EXTRA_TITLE) == titleText &&
                current.extras.getCharSequence(android.app.Notification.EXTRA_TEXT) == text &&
                current.actions?.firstOrNull()?.actionIntent == endAction) return true
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(titleText)
            .apply { if (text != null) setContentText(text) }
            .setUsesChronometer(true)
            .setWhen(running.startTs * 1000)
            .setShowWhen(true)
            .setOngoing(true)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            .addAction(0, context.getString(R.string.fast_end_now), endAction)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(PendingIntent.getActivity(context, ID, com.noop.ui.appLaunchIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        return runCatching { com.noop.notif.WristNotifications.post(context, ID, n, alertUpdate = alert) }.isSuccess
    }

    @SuppressLint("MissingPermission")
    fun remind(context: Context, reminder: CoreFasting.Reminder, useTimerSlot: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(context)
        val id = if (useTimerSlot && enabled(context)) ID else reminderId(reminder.start)
        val title = reminderTitle(reminder.start, System.currentTimeMillis() / 1000 >= reminder.event)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(context.getString(title))
            .setContentText(clockText(reminder.event))
            .setWhen(reminder.event * 1000)
            .setShowWhen(false)
            .setContentIntent(PendingIntent.getActivity(context, id, com.noop.ui.appLaunchIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        com.noop.notif.WristNotifications.post(context, CHANNEL, id, notification)
    }

    @SuppressLint("MissingPermission") // Only updates an existing notification.
    fun updateReminderTitle(context: Context, start: Boolean, event: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val timerSlot = if (start) activeReminder(manager, ID, event)?.takeUnless { it.isOngoing() } else null
        val id = if (timerSlot != null) ID else reminderId(start)
        val notification = timerSlot ?: activeReminder(manager, id, event) ?: return
        val title = context.getString(reminderTitle(start, reached = true))
        if (notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE) == title) return
        val updated = android.app.Notification.Builder.recoverBuilder(context, notification)
            .setContentTitle(title)
            .setOnlyAlertOnce(true)
            .build()
        try {
            manager.notify(id, updated)
        } catch (_: SecurityException) {
            // Notification permission may have changed since the reminder was posted.
        }
    }

    fun clearStartReminderForOngoingTimer(context: Context, event: Long): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!enabled(context) || !manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val id = reminderId(start = true)
        if (activeReminder(manager, id, event) != null) manager.cancel(id)
        return true
    }

    private fun activeReminder(manager: NotificationManager, id: Int, event: Long? = null) =
        manager.activeNotifications.firstOrNull {
            it.tag == null && it.id == id && (event == null || it.notification.`when` == event * 1000)
        }?.notification

    private fun android.app.Notification.isOngoing() = flags and android.app.Notification.FLAG_ONGOING_EVENT != 0

    private fun reminderId(start: Boolean) = if (start) ID + 1 else ID + 2

    private fun reminderTitle(start: Boolean, reached: Boolean) = when {
        reached && start -> R.string.fast_started
        reached -> R.string.fast_ended
        start -> R.string.fast_start_alert_title
        else -> R.string.fast_end_alert_title
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.w23_channel), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { setShowBadge(false) })
    }
}

class EndFastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                CoreFasting.stop(app, expectedId = id)
                FastingStartWorker.refresh(app, notify = false)
            } catch (e: RuntimeException) {
                android.util.Log.w("Fasting", "Could not end the fast", e)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** The Log sheet's one tap (as iOS `ForgeFastingModel.toggle`): starts a fast with the configured length, or ends it. */
internal fun toggleFast(context: Context) {
    val state = CoreFasting.state(context) ?: return
    if (state.running == null) CoreFasting.start(context, state.defaultTargetMinutes) else CoreFasting.stop(context)
    FastingStartWorker.refresh(context, notify = false)
}
