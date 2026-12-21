package com.noop.ui.forge

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.CheckCircle
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MedicalServices
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Mood
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noop.R

/**
 * What the new design's Log sheet can open, after iOS `ForgeLogChoice`. The Today shell maps each to a screen that
 * already exists, so the sheet only gathers the entry points. The coach's Photo shows only while its provider reads
 * images, as on iOS.
 */
enum class ForgeLogChoice { CoachWrite, CoachSpeak, CoachPhoto, StartWorkout, Workout, Weight, Status, Journal, Drink, Food, Sleep, LabMarkers, Breathe, LiveHeartRate,
    /** The fasting timer: the sheet starts or ends the fast itself, the shell then shows it on the Nutrition page. */
    Fasting }

/** [id] is what the sheet remembers as the entry picked last (iOS `forge.logSheet.lastItem`); stable across languages. */
private class LogItem(val id: String, val choice: ForgeLogChoice, val title: Int, val icon: ImageVector, val hue: MenuHue)

/**
 * The new design's "Log" sheet after iOS `ForgeLogSheet`: logging through the coach first (while the coach is on),
 * then the direct forms as chips in the prototype's order. Blood pressure and health records open the lab book;
 * mood and medication are logged with one tap on `ForgeQuickLogCard`, and their chips open the journal.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ForgeLogSheet(coachOn: Boolean, onDismiss: () -> Unit, coachPhotos: Boolean = false,
                           repo: com.noop.data.WhoopRepository? = null, onPick: (ForgeLogChoice) -> Unit) {
    val colors = Forge.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    // Plus tapped to the sheet's first frame (`NoopTrace`, W2-7).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.noop.NoopTrace.nextFrame()
        com.noop.NoopTrace.plusSheetShown()
    }
    val prefs = remember { com.noop.ui.NoopPrefs.of(context) }
    // The entry picked last is offered again on top (iOS `forge.logSheet.lastItem`, same key).
    var lastId by remember { mutableStateOf(prefs.getString("forge.logSheet.lastItem", "") ?: "") }
    // Whether a fast runs, so the entry reads "Start fast" or "End fast".
    var fasting by remember { mutableStateOf(false) }
    val revision = com.noop.core.CoreShadow.dataRevision.collectAsState()
    LaunchedEffect(revision.value) {
        fasting = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.noop.core.CoreFasting.state(context.applicationContext)?.running != null
        }
    }
    val pickScope = rememberCoroutineScope()
    val pick: (LogItem) -> Unit = { item ->
        if (item.choice == ForgeLogChoice.Fasting) {
            // Starting or ending a fast is no entry to log again; the sheet runs it and the shell shows the clock.
            pickScope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { toggleFast(context.applicationContext) }
                onPick(item.choice)
            }
        } else {
            lastId = item.id
            prefs.edit().putString("forge.logSheet.lastItem", item.id).apply()
            onPick(item.choice)
        }
    }
    // The water counter shows while water is tracked; it logs through the same store the water page uses.
    val tracking = remember { com.noop.ui.NoopPrefs.hydrationTracking(context) }
    val waterOn = repo != null && tracking
    var waterMl by remember { mutableStateOf<Double?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(waterOn) {
        if (waterOn && repo != null) waterMl = runCatching { com.noop.analytics.HydrationStore.total(repo) }.getOrNull()
    }
    // Each entry's symbol in its menu topic (ForgeMenuHues). Fifteen entries and thirteen hues: blood pressure
    // repeats live heart rate's red and breathing repeats mood's mint, each the same meaning.
    val direct = listOf(
        LogItem("startWorkout", ForgeLogChoice.StartWorkout, R.string.forge_qa_start_workout, Icons.AutoMirrored.Rounded.DirectionsRun,
                MenuTopic.training.hue),
        // training orange is Start workout's
        LogItem("workout", ForgeLogChoice.Workout, R.string.forge_log_add_workout, Icons.AutoMirrored.Rounded.DirectionsWalk,
                MenuHue.blue),
        LogItem("weight", ForgeLogChoice.Weight, R.string.forge_log_weight, Icons.Rounded.Accessibility, MenuTopic.body.hue),
        // no topic of its own; the bolt's yellow
        LogItem("status", ForgeLogChoice.Status, R.string.forge_log_status, Icons.Rounded.Bolt, MenuHue.yellow),
        LogItem("journal", ForgeLogChoice.Journal, R.string.forge_log_journal, Icons.AutoMirrored.Rounded.MenuBook,
                MenuTopic.journal.hue),
        LogItem("drink", ForgeLogChoice.Drink, R.string.forge_log_drink, Icons.Rounded.WaterDrop, MenuTopic.water.hue),
        LogItem("food", ForgeLogChoice.Food, R.string.forge_log_food, Icons.Rounded.Restaurant, MenuTopic.food.hue),
        // food green is Food's
        LogItem("fasting", ForgeLogChoice.Fasting, if (fasting) R.string.w23_end_fast else R.string.w23_start_fast,
                Icons.Rounded.Timer, MenuHue.cyan),
        LogItem("sleep", ForgeLogChoice.Sleep, R.string.forge_log_sleep, Icons.Rounded.Bedtime, MenuTopic.sleep.hue),
        LogItem("bloodPressure", ForgeLogChoice.LabMarkers, R.string.forge_log_blood_pressure, Icons.Rounded.WaterDrop,
                MenuTopic.heart.hue),
        LogItem("mood", ForgeLogChoice.Journal, R.string.forge_log_mood, Icons.Rounded.Mood, MenuTopic.mind.hue),
        LogItem("records", ForgeLogChoice.LabMarkers, R.string.forge_log_health_records, Icons.Rounded.Science,
                MenuTopic.coach.hue),
        LogItem("medication", ForgeLogChoice.Journal, R.string.forge_log_medication, Icons.Rounded.MedicalServices,
                MenuTopic.neutral.hue),
        LogItem("breathe", ForgeLogChoice.Breathe, R.string.forge_log_breathe, Icons.Rounded.Air, MenuTopic.mind.hue),
        LogItem("liveHR", ForgeLogChoice.LiveHeartRate, R.string.forge_log_live_hr, Icons.Rounded.Favorite,
                MenuTopic.heart.hue),
    )
    val section = Forge.type.title2.copy(fontWeight = FontWeight.Bold)
    // The journal's one-tap sets ("Morning": creatine, magnesium): one tap enters all of them for today, now.
    var stacks by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(emptyList<com.noop.core.CoreJournal.Stack>()) }
    var appliedStack by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        stacks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.noop.core.CoreJournal.stacks(context.applicationContext) }.getOrDefault(emptyList())
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = colors.canvas) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                   .padding(horizontal = ForgeMetrics.screenPadding).padding(bottom = ForgeMetrics.space4),
               verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space4)) {
            direct.firstOrNull { it.id == lastId }?.let { last -> AgainRow(last) { pick(last) } }
            if (waterOn && repo != null) WaterCounter(waterMl) { ml ->
                scope.launch {
                    runCatching { com.noop.analytics.HydrationStore.log(repo, ml) }
                    waterMl = runCatching { com.noop.analytics.HydrationStore.total(repo) }.getOrNull()
                }
            }
            ForgeQuickLogCard()
            if (coachOn) {
                Text(stringResource(R.string.forge_log_with_coach), style = section, color = colors.text)
                Row(Modifier.fillMaxWidth()) {
                    CoachButton(R.string.forge_log_write, Icons.Rounded.ChatBubble, Modifier.weight(1f)) { onPick(ForgeLogChoice.CoachWrite) }
                    CoachButton(R.string.forge_log_speak, Icons.Rounded.Mic, Modifier.weight(1f)) { onPick(ForgeLogChoice.CoachSpeak) }
                    if (coachPhotos) CoachButton(R.string.forge_log_photo, Icons.Rounded.PhotoCamera, Modifier.weight(1f)) {
                        onPick(ForgeLogChoice.CoachPhoto)
                    }
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.divider))
            }
            if (stacks.isNotEmpty()) {
                Text(stringResource(R.string.jb_your_sets), style = section, color = colors.text)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2),
                        verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                    stacks.forEach { stack ->
                        val applied = appliedStack == stack.id
                        Row(Modifier.heightIn(min = 40.dp).background(colors.surfaceTop, CircleShape)
                                .clickable(enabled = !applied, role = Role.Button) {
                                    scope.launch {
                                        val app = context.applicationContext
                                        val day = com.noop.ui.journalToday()
                                        val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            com.noop.core.CoreJournal.applyStack(app, stack.id, day,
                                                com.noop.ui.JournalBookState.minuteNow())
                                        }
                                        if (done) {
                                            com.noop.notif.JournalReminder.noteLogged(app, day)
                                            appliedStack = stack.id
                                        }
                                    }
                                }.padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (applied) Icons.Rounded.CheckCircle else Icons.Rounded.Layers, contentDescription = null,
                                 tint = colors.accent, modifier = Modifier.size(18.dp))
                            Text(stack.name, style = Forge.type.subhead.copy(fontWeight = FontWeight.Medium), color = colors.text)
                        }
                    }
                }
            }
            Text(stringResource(R.string.forge_log_yourself), style = section, color = colors.text)
            // Round symbols in four columns, as iOS's grid.
            Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space4)) {
                direct.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                        row.forEach { item -> LogSymbol(item, Modifier.weight(1f)) { pick(item) } }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/**
 * One entry of the grid: its symbol in its menu colour on a neutral disc over its label (iOS `direct` grid cell). The
 * owner kept the discs here rather than the menu tiles (2026-12-18). The label keeps a two-line box, so a label that
 * wraps does not push its row out of line with the others.
 */
@Composable
private fun LogSymbol(item: LogItem, modifier: Modifier, onClick: () -> Unit) {
    val colors = Forge.colors
    Column(modifier.clickable(role = Role.Button, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(56.dp).background(colors.surface, CircleShape), contentAlignment = Alignment.Center) {
            Icon(item.icon, contentDescription = null, tint = item.hue.symbol(), modifier = Modifier.size(24.dp))
        }
        Text(stringResource(item.title), style = Forge.type.caption.copy(fontWeight = FontWeight.Medium), color = colors.text,
             textAlign = TextAlign.Center, minLines = 2, maxLines = 2)
    }
}

/** The entry logged last, offered again first: most days a wearer logs the same thing they did before. */
@Composable
private fun AgainRow(item: LogItem, onClick: () -> Unit) {
    val colors = Forge.colors
    ForgeCard(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick), contentPadding = 12.dp) {
        Row(Modifier.heightIn(min = 52.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(colors.inset, CircleShape), contentAlignment = Alignment.Center) {
                Icon(item.icon, contentDescription = null, tint = item.hue.symbol(), modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.forge_log_again), style = Forge.type.caption, color = colors.textSecondary)
                Text(stringResource(item.title), style = Forge.type.body.copy(fontWeight = FontWeight.SemiBold), color = colors.text)
            }
            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = colors.textTertiary, modifier = Modifier.size(20.dp))
        }
    }
}

/** Water counted in place: the day's total and two taps that add a cup or a bottle, the amounts the water page logs. */
@Composable
private fun WaterCounter(totalMl: Double?, onAdd: (Int) -> Unit) {
    val colors = Forge.colors
    val cyan = ForgeTokens.Color.systemCyan.resolve()
    ForgeCard(Modifier.fillMaxWidth(), contentPadding = 12.dp) {
        Row(Modifier.heightIn(min = 52.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(cyan.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.WaterDrop, contentDescription = null, tint = cyan, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.forge_log_water_today), style = Forge.type.caption, color = colors.textSecondary)
                Text(stringResource(R.string.forge_log_water_litres,
                                    String.format(java.util.Locale.getDefault(), "%.1f", (totalMl ?: 0.0) / 1000.0)),
                     style = Forge.type.body.copy(fontWeight = FontWeight.SemiBold), color = colors.text)
            }
            WaterButton(R.string.forge_log_plus_cup, cyan) { onAdd(com.noop.analytics.HydrationGoal.localCupMl()) }
            WaterButton(R.string.forge_log_plus_bottle, cyan) { onAdd(com.noop.analytics.HydrationGoal.BOTTLE_ML) }
        }
    }
}

@Composable
private fun WaterButton(title: Int, tint: Color, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 36.dp).background(tint.copy(alpha = 0.14f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(title), style = Forge.type.subhead.copy(fontWeight = FontWeight.SemiBold), color = tint)
    }
}

/** One of the coach's round buttons (iOS `coachIcon`): an accent symbol in a filled circle over its label. */
@Composable
private fun CoachButton(title: Int, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val colors = Forge.colors
    Column(modifier.clickable(role = Role.Button, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
        Box(Modifier.size(60.dp).background(colors.surfaceTop, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(24.dp))
        }
        Text(stringResource(title), style = Forge.type.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.text)
    }
}

/** A picked photo as base64 PNG with its long side at most 1024 px, as iOS scales it before the coach reads it. */
internal fun coachPhotoPng(context: android.content.Context, uri: android.net.Uri): String? = runCatching {
    val source = context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } ?: return null
    val scale = kotlin.math.min(1.0, 1_024.0 / kotlin.math.max(source.width, source.height).coerceAtLeast(1))
    val bitmap = android.graphics.Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
                                                            (source.height * scale).toInt().coerceAtLeast(1), true)
    val out = java.io.ByteArrayOutputStream()
    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
}.getOrNull()
