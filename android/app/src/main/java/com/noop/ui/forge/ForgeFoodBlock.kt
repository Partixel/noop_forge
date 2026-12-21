package com.noop.ui.forge

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.noop.R
import com.noop.core.CoreFood
import com.noop.core.CoreFoodBlock
import com.noop.data.BackupSettingsBridge
import com.noop.ingest.FoodHealthConnect
import com.noop.ui.NoopPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/*
 * Food from a cooking chat and pots of meal prep (plan "Topf aus Zutaten", 2026-12-16), as iOS's
 * `FoodBlockPreviewSheet`, `FoodPotRow`, `FoodPotEditSheet` and `FoodPortionRow`. Reading, matching, portions and the
 * rest of a pot all run in the core (`CoreFoodBlock`); these pages only show it and pass the wearer's choices back.
 */

/** Texts handed to NOOP: shared from another app (ACTION_SEND, text/plain), as iOS's "Log Food from Text" shortcut,
 *  and later the push inbox (plan 2) through [put]. They wait in a queue, oldest first; the shell shows each in the
 *  food block preview in turn, which decides whether anything is logged. */
object FoodBlockShare {
    /** One waiting text; the id tells two equal texts apart, so each opens its own page. A text from the agent
     *  inbox ([fromInbox]) stays in the core's queue until its page closed. */
    data class Waiting(val id: Long, val text: String, val fromInbox: Boolean = false)

    val queue = MutableStateFlow<List<Waiting>>(emptyList())
    private var next = 0L

    /** Queues a text for the preview. */
    @Synchronized
    fun put(text: String) {
        if (text.isBlank()) return
        queue.value = queue.value + Waiting(next++, text)
    }

    /** Takes the agent inbox's waiting list (all of it, on every drain, until a page closed): adds each copy of a
     *  text this queue does not hold yet, so a block opens once however often the inbox is drained. */
    @Synchronized
    fun syncInbox(texts: List<String>) {
        val held = queue.value.filter { it.fromInbox }.groupingBy { it.text }.eachCount().toMutableMap()
        var added = queue.value
        for (text in texts) {
            if (text.isBlank()) continue
            val have = held[text] ?: 0
            if (have > 0) { held[text] = have - 1; continue }
            added = added + Waiting(next++, text, fromInbox = true)
        }
        queue.value = added
    }

    /** Drops a text once its page closed, so the next one opens; an inbox text also leaves the core's queue. */
    @Synchronized
    fun done(id: Long) {
        val closed = queue.value.firstOrNull { it.id == id }
        queue.value = queue.value.filterNot { it.id == id }
        if (closed?.fromInbox == true) com.noop.push.FoodBlockPreviewHandOff.done(closed.text)
    }

    fun accept(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("text/") != true) return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: return
        put(shared)
        intent.removeExtra(Intent.EXTRA_TEXT)
    }
}

/** The preview over the whole app while a handed-over text waits, one after another. */
@Composable
internal fun FoodBlockShareHost() {
    val waiting by FoodBlockShare.queue.collectAsState()
    val first = waiting.firstOrNull() ?: return
    val close = { FoodBlockShare.done(first.id) }
    BackHandler(onBack = close)
    androidx.compose.runtime.key(first.id) {
        Box(Modifier.fillMaxSize().background(Forge.colors.canvas)) {
            ForgeFoodBlockPage(first.text, onBack = close)
        }
    }
}

internal fun portionsText(value: Double): String =
    if (value == 0.5) "½" else NumberFormat.getNumberInstance(Locale.getDefault()).apply { maximumFractionDigits = 2 }.format(value)

internal fun foodBlockSkipsPreview(context: android.content.Context): Boolean =
    NoopPrefs.of(context).getBoolean(BackupSettingsBridge.FOOD_BLOCK_SKIP_PREVIEW, false)

/** "Pre-formatted food" in the add page: paste the block a chat app wrote, or copy the template to give it. */
@Composable
internal fun FoodChatCard(onPaste: (String) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    ForgeCard(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.food_block_from_chat), style = Forge.type.overline, color = Forge.colors.textSecondary)
        // The block row reads like a favourite: what it is on the left, one quiet pill on the right.
        Row(Modifier.fillMaxWidth().padding(vertical = ForgeMetrics.space1), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.food_block_paste_title), style = Forge.type.body.copy(fontWeight = FontWeight.SemiBold),
                     color = Forge.colors.text)
                Text(stringResource(R.string.food_block_paste_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            }
            val paste = stringResource(R.string.food_block_paste_button)
            AddPill(paste, paste) {
                val text = clipboard.getText()?.text.orEmpty()
                if (text.isBlank()) Toast.makeText(context, R.string.food_block_clipboard_empty, Toast.LENGTH_SHORT).show()
                else onPaste(text)
            }
        }
        TextButton(onClick = {
            scope.launch {
                val template = withContext(Dispatchers.IO) { CoreFoodBlock.template(Locale.getDefault().language) }
                if (template.isNotEmpty()) {
                    clipboard.setText(AnnotatedString(template))
                    Toast.makeText(context, R.string.food_block_copied, Toast.LENGTH_SHORT).show()
                }
            }
        }, contentPadding = PaddingValues(0.dp)) {
            // A text action without an icon, flush with the row above.
            Text(stringResource(R.string.food_block_copy_template), color = Forge.colors.food, style = Forge.type.body)
        }
        Text(stringResource(R.string.food_block_from_chat_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
    }
}

/** The pots in the add page: one tap logs a portion (or half of one) as its share of every ingredient. */
@Composable
internal fun FoodPotsCard(pots: List<CoreFoodBlock.Pot>, onLog: (CoreFoodBlock.Pot, Double) -> Unit,
                          onRefill: (CoreFoodBlock.Pot) -> Unit, onEdit: (CoreFoodBlock.Pot) -> Unit,
                          onDelete: (CoreFoodBlock.Pot) -> Unit) {
    if (pots.isEmpty()) return
    ForgeCard(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.food_pots), style = Forge.type.overline, color = Forge.colors.textSecondary)
        pots.forEach { pot ->
            var menu by remember { mutableStateOf(false) }
            // The row opens the pot's menu; the pill logs one portion in one tap, like a favourite's quick add.
            Row(Modifier.fillMaxWidth().padding(vertical = ForgeMetrics.space1), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                Box(Modifier.weight(1f)) {
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { menu = true }.padding(vertical = ForgeMetrics.space1)) {
                        Text(pot.name, style = Forge.type.body.copy(fontWeight = FontWeight.SemiBold), color = Forge.colors.text, maxLines = 2)
                        Text(stringResource(R.string.food_pot_left, portionsText(pot.left), portionsText(pot.servings)),
                             style = Forge.type.footnote, color = Forge.colors.textSecondary)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_pot_log_one)) }, onClick = { menu = false; onLog(pot, 1.0) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_pot_log_half)) }, onClick = { menu = false; onLog(pot, 0.5) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_pot_refill)) }, onClick = { menu = false; onRefill(pot) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_pot_change)) }, onClick = { menu = false; onEdit(pot) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_pot_delete)) }, onClick = { menu = false; onDelete(pot) })
                    }
                }
                AddPill(stringResource(R.string.food_pot_one), stringResource(R.string.food_pot_log_one) + ", " + pot.name) { onLog(pot, 1.0) }
            }
        }
    }
}

/** A portion from a pot in a meal card: one dish named after its pot, its ingredients folded under it. */
@Composable
internal fun FoodPortionRow(entries: List<CoreFood.Entry>, potName: String?, onEdit: (CoreFood.Entry) -> Unit,
                            onKeep: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.padding(vertical = ForgeMetrics.space2),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(potName ?: stringResource(R.string.food_pot_portion), style = Forge.type.body, color = Forge.colors.text, maxLines = 2)
            // The fold mark sits by the count, so the calories stay in the column of every other row.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.food_pot_ingredients, entries.size), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = Forge.colors.textSecondary,
                     modifier = Modifier.size(16.dp))
            }
        }
        Text(kcalText(entries.sumOf { it.totals["energy_kcal"] ?: 0.0 }), style = Forge.type.bodyNumber, color = Forge.colors.text)
    }
    if (open) entries.forEach { entry ->
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onEdit(entry) }
                .padding(start = ForgeMetrics.space4, top = ForgeMetrics.space1, bottom = ForgeMetrics.space1),
            verticalAlignment = Alignment.CenterVertically) {
            Text(entry.name.substringBefore(", "), style = Forge.type.footnote, color = Forge.colors.text, modifier = Modifier.weight(1f), maxLines = 1)
            Text(stringResource(R.string.food_grams_value, gramsText(entry.grams)), style = Forge.type.footnote, color = Forge.colors.textSecondary)
        }
    }
    // A single plate's dish can be kept as a dish or pot of its own.
    if (open && onKeep != null) {
        TextButton(onClick = onKeep, modifier = Modifier.padding(start = ForgeMetrics.space3)) {
            Text(stringResource(R.string.food_dish_keep), color = Forge.colors.accent)
        }
    }
}

/** A meal's entries as dishes in order: the entries of one pot portion together, every other entry alone (core
 *  `FoodLog.dishes`; the core already sorted them). */
internal fun foodDishes(entries: List<CoreFood.Entry>): List<List<CoreFood.Entry>> =
    entries.groupBy { it.portionId ?: "entry:${it.id}" }.values.toList()

/** The preview of a food block (Q10, Q11): every line with its colour, the portion's and the pot's nutrients, and
 *  how many portions are eaten now. A red line blocks logging until it is settled or left out. */
@Composable
internal fun ForgeFoodBlockPage(text: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var preview by remember { mutableStateOf<CoreFoodBlock.Preview?>(null) }
    val blocks = remember { mutableStateListOf<CoreFoodBlock.Block>() }
    var chosen by remember { mutableIntStateOf(0) }
    var servings by remember { mutableStateOf(1.0) }
    var skip by remember { mutableStateOf(foodBlockSkipsPreview(context)) }
    var saving by remember { mutableStateOf(false) }
    var amountFor by remember { mutableStateOf<Pair<Int, CoreFood.Item>?>(null) }

    val save: (CoreFoodBlock.Block, Double) -> Unit = { block, eaten ->
        scope.launch {
            saving = true
            val logged = withContext(Dispatchers.IO) { CoreFoodBlock.log(block, eaten) }
            if (logged != null) {
                withContext(Dispatchers.IO) { foodLogged(context, logged.second) }
                onBack()
            }
            saving = false
        }
    }
    LaunchedEffect(text) {
        val read = withContext(Dispatchers.IO) { CoreFoodBlock.preview(text, foodBlockSkipsPreview(context)) }
        preview = read
        blocks.clear(); blocks.addAll(read?.blocks.orEmpty())
        chosen = read?.chosen ?: 0
        loading = false
        // The switch: one block, every line sure, logged at once.
        if (read != null && read.skipsPreview) read.blocks.firstOrNull()?.let { save(it, 1.0) }
    }
    val update: (CoreFoodBlock.Block?) -> Unit = { next -> if (next != null && chosen in blocks.indices) blocks[chosen] = next }
    val block = blocks.getOrNull(chosen)

    amountFor?.let { (index, item) ->
        var grams by remember(index, item.id) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { amountFor = null }, title = { Text(stringResource(R.string.food_block_amount)) },
            text = {
                Column {
                    Text(stringResource(R.string.food_block_amount_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                    OutlinedTextField(grams, { grams = it }, singleLine = true, label = { Text(stringResource(R.string.food_grams)) },
                                      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            },
            confirmButton = { TextButton(onClick = {
                val value = grams.replace(',', '.').toDoubleOrNull()
                val current = blocks.getOrNull(chosen)
                if (value != null && value > 0 && current != null) {
                    scope.launch { update(withContext(Dispatchers.IO) { CoreFoodBlock.resolve(current, index, item, value) }) }
                    amountFor = null
                }
            }) { Text(stringResource(R.string.food_block_use)) } },
            dismissButton = { TextButton(onClick = { amountFor = null }) { Text(stringResource(R.string.food_cancel)) } })
    }

    SettingsColumn {
        PageTitle(stringResource(R.string.food_block_preview_title), onBack) {
            TextButton(onClick = { block?.let { save(it, minOf(servings, it.servings)) } },
                       enabled = block?.loggable == true && !saving) {
                Text(stringResource(R.string.food_block_log_it), style = Forge.type.headline,
                     color = if (block?.loggable == true) Forge.colors.food else Forge.colors.textTertiary)
            }
        }
        if (loading) return@SettingsColumn
        if (block == null) {
            ForgeCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.food_block_none), style = Forge.type.headline, color = Forge.colors.text)
                Text(stringResource(R.string.food_block_none_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            }
            return@SettingsColumn
        }
        if (blocks.size > 1) {
            ForgeCard(Modifier.fillMaxWidth()) {
                blocks.forEachIndexed { index, b ->
                    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { chosen = index }.padding(vertical = ForgeMetrics.space2)) {
                        Text(b.name.ifEmpty { stringResource(R.string.food_block_number, index + 1) }, style = Forge.type.body,
                             color = if (index == chosen) Forge.colors.food else Forge.colors.text, modifier = Modifier.weight(1f))
                        if (index == chosen) Icon(Icons.Rounded.CheckCircle, null, tint = Forge.colors.food)
                    }
                }
                Text(stringResource(R.string.food_block_choice_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            }
        }
        // The one moment of the page: what is eaten now, in the ring colours of the Food page, before any detail.
        ForgeCard(Modifier.fillMaxWidth()) {
            Text(block.name.ifEmpty { stringResource(R.string.food_block_pot) }, style = Forge.type.headline, color = Forge.colors.text)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(kcalText((block.portionTotals["energy_kcal"] ?: 0.0) * servings), style = Forge.type.title1, color = Forge.colors.text)
                Text(stringResource(R.string.forge_unit_kcal), style = Forge.type.body, color = Forge.colors.textSecondary,
                     modifier = Modifier.padding(bottom = 4.dp))
            }
            Text(stringResource(R.string.food_block_portions_of, portionsText(servings), portionsText(block.servings)),
                 style = Forge.type.footnote, color = Forge.colors.textSecondary)
            Row(Modifier.padding(top = ForgeMetrics.space2), horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space4)) {
                BlockMacro(stringResource(R.string.food_protein), (block.portionTotals["protein_g"] ?: 0.0) * servings, Forge.colors.protein)
                BlockMacro(stringResource(R.string.food_carbs), (block.portionTotals["carbs_g"] ?: 0.0) * servings, Forge.colors.carbs)
                BlockMacro(stringResource(R.string.food_fat), (block.portionTotals["fat_g"] ?: 0.0) * servings, Forge.colors.fat)
            }
            block.eatenAt?.let { at ->
                BlockFact(stringResource(R.string.food_block_eaten), Instant.ofEpochSecond(at).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(Locale.getDefault())))
            }
            block.meal?.let { BlockFact(stringResource(R.string.food_block_meal), mealName(it)) }
        }
        ForgeCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.food_block_ingredients), style = Forge.type.overline, color = Forge.colors.textSecondary)
            block.lines.forEachIndexed { index, line ->
                BlockLineRow(line,
                    onChoose = { item ->
                        val grams = line.grams
                        if (grams != null) scope.launch { update(withContext(Dispatchers.IO) { CoreFoodBlock.resolve(block, index, item, grams) }) }
                        else amountFor = index to item
                    },
                    onChatValues = {
                        scope.launch {
                            val item = withContext(Dispatchers.IO) { CoreFoodBlock.chatValues(block, index) } ?: return@launch
                            val grams = line.grams
                            if (grams != null) update(withContext(Dispatchers.IO) { CoreFoodBlock.resolve(block, index, item, grams) })
                            else amountFor = index to item
                        }
                    },
                    onLeaveOut = { scope.launch { update(withContext(Dispatchers.IO) { CoreFoodBlock.remove(block, index) }) } })
            }
            when {
                block.unresolved > 0 -> Text(stringResource(R.string.food_block_red_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                // Pieces and spoons are never guessed, so these lines hold the button until they have grams.
                block.lines.any { it.grams == null } -> Text(
                    stringResource(if (block.lines.any { it.status == "check" && it.grams != null }) R.string.food_block_amount_and_check
                                   else R.string.food_block_amount_needed),
                    style = Forge.type.footnote, color = Forge.colors.textSecondary)
                block.toCheck > 0 -> Text(stringResource(R.string.food_block_check_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            }
        }
        ForgeCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.food_block_eaten_now), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                TextButton(onClick = { servings = maxOf(0.5, servings - 0.5) }) { Text("−", style = Forge.type.headline) }
                Text(portionsText(servings), style = Forge.type.bodyNumber, color = Forge.colors.text)
                TextButton(onClick = { servings = minOf(maxOf(0.5, block.servings), servings + 0.5) }) { Text("+", style = Forge.type.headline) }
            }
            Text(stringResource(R.string.food_block_rest_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
        }
        // Every nutrient, folded away: the summary above answers the usual question, this answers the exact one.
        ForgeCard(Modifier.fillMaxWidth()) {
            var all by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { all = !all }.padding(vertical = ForgeMetrics.space1),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.food_block_all_nutrients), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                Icon(if (all) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = Forge.colors.textSecondary)
            }
            if (all) block.potTotals.filterValues { it > 0 }.keys.forEach { key ->
                val portion = (block.portionTotals[key] ?: 0.0) * servings
                BlockFact(nutrientName(key), "${nutrientAmount(portion, key)} · ${nutrientAmount(block.potTotals[key] ?: 0.0, key)}")
            }
            if (all) Text(stringResource(R.string.food_block_nutrients), style = Forge.type.footnote, color = Forge.colors.textSecondary)
        }
        ForgeCard(Modifier.fillMaxWidth()) {
            ForgeToggleRow(stringResource(R.string.food_block_skip), stringResource(R.string.food_block_skip_hint), skip) { on ->
                skip = on
                NoopPrefs.of(context).edit().putBoolean(BackupSettingsBridge.FOOD_BLOCK_SKIP_PREVIEW, on).apply()
            }
        }
    }
}

@Composable
private fun BlockMacro(name: String, grams: Double, tint: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(tint, CircleShape))
        Text(name, style = Forge.type.footnote, color = Forge.colors.text)
        Text(stringResource(R.string.food_grams_value, gramsText(grams)), style = Forge.type.footnote, color = Forge.colors.text)
    }
}

@Composable
private fun BlockFact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = ForgeMetrics.space1)) {
        Text(label, style = Forge.type.body, color = Forge.colors.textSecondary, modifier = Modifier.weight(1f))
        Text(value, style = Forge.type.bodyNumber, color = Forge.colors.text)
    }
}

/** One block line: its colour, the chat's name, the food it matched and the amount; a tap offers the choices. */
@Composable
private fun BlockLineRow(line: CoreFoodBlock.Line, onChoose: (CoreFood.Item) -> Unit, onChatValues: () -> Unit, onLeaveOut: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val (icon, tint, status) = when (line.status) {
        "sure" -> Triple(Icons.Rounded.CheckCircle, Forge.colors.charge, R.string.food_block_status_sure)
        "check" -> Triple(Icons.Rounded.Warning, Forge.colors.effort, R.string.food_block_status_check)
        else -> Triple(Icons.Rounded.Cancel, Forge.colors.heart, R.string.food_block_status_unresolved)
    }
    Box {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { menu = true }.padding(vertical = ForgeMetrics.space2),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
            Icon(icon, stringResource(status), tint = tint)
            Column(Modifier.weight(1f)) {
                Text(line.original, style = Forge.type.body, color = Forge.colors.text, maxLines = 2)
                Text(line.item?.name ?: stringResource(R.string.food_block_nothing_found), style = Forge.type.footnote,
                     color = Forge.colors.textSecondary, maxLines = 2)
            }
            val amount = line.grams?.let { stringResource(R.string.food_grams_value, gramsText(it)) }
                ?: if (line.amount != null && line.pieceWord != null) "${portionsText(line.amount)} ${line.pieceWord}" else "–"
            Text(amount, style = Forge.type.bodyNumber, color = Forge.colors.text)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            (listOfNotNull(line.item) + line.alternatives).distinctBy { it.id }.take(7).forEach { food ->
                DropdownMenuItem(text = { Text(food.name) }, onClick = { menu = false; onChoose(food) })
            }
            if (line.hasChatValues) {
                DropdownMenuItem(text = { Text(stringResource(R.string.food_block_chat_values)) }, onClick = { menu = false; onChatValues() })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.food_block_leave_out)) }, onClick = { menu = false; onLeaveOut() })
        }
    }
}

/** Changes a pot (N2): name, portions, each ingredient's amount. With portions logged already, saving asks whether
 *  they follow the change. */
@Composable
internal fun ForgeFoodPotEditPage(pot: CoreFoodBlock.Pot, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(pot.name) }
    var servings by remember { mutableStateOf(pot.servings) }
    val grams = remember { mutableStateListOf(*pot.items.map { gramsText(it.grams) }.toTypedArray()) }
    val removed = remember { mutableStateListOf<Int>() }
    var logged by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(pot.id) { logged = withContext(Dispatchers.IO) { CoreFoodBlock.loggedPortions(pot.id) } }

    val edited: CoreFoodBlock.Pot? = run {
        if (name.isBlank() || servings <= 0) return@run null
        val amounts = HashMap<Int, Double>()
        for (index in pot.items.indices) {
            if (index in removed) continue
            amounts[index] = grams.getOrNull(index)?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 } ?: return@run null
        }
        if (amounts.isEmpty()) null else CoreFoodBlock.edited(pot, name.trim(), servings, amounts)
    }
    val save: (Boolean) -> Unit = { restate ->
        val next = edited
        if (next != null) scope.launch {
            val change = withContext(Dispatchers.IO) { CoreFoodBlock.change(next, restate) }
            if (change != null) {
                withContext(Dispatchers.IO) {
                    // Every changed portion's one meal goes and is written again from what is stored now.
                    val portions = (change.first + change.second).mapNotNull { it.portionId }.toSet()
                    FoodHealthConnect.rewrote(context, portions, removedEntries = change.second)
                }
                onBack()
            }
        }
    }
    if (asking) {
        AlertDialog(onDismissRequest = { asking = false }, title = { Text(stringResource(R.string.food_pot_restate_title)) },
            text = { Text(stringResource(R.string.food_pot_restate_message, logged)) },
            confirmButton = { TextButton(onClick = { asking = false; save(true) }) { Text(stringResource(R.string.food_pot_restate_yes)) } },
            dismissButton = { TextButton(onClick = { asking = false; save(false) }) { Text(stringResource(R.string.food_pot_restate_no)) } })
    }
    SettingsColumn {
        PageTitle(stringResource(R.string.food_pot_change), onBack) {
            TextButton(onClick = { if (logged > 0) asking = true else save(false) }, enabled = edited != null) {
                Text(stringResource(R.string.food_save), style = Forge.type.headline,
                     color = if (edited != null) Forge.colors.food else Forge.colors.textTertiary)
            }
        }
        ForgeCard(Modifier.fillMaxWidth()) {
            OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                              label = { Text(stringResource(R.string.food_name)) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.food_pot_servings), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                TextButton(onClick = { servings = maxOf(0.5, servings - 0.5) }) { Text("−", style = Forge.type.headline) }
                Text(portionsText(servings), style = Forge.type.bodyNumber, color = Forge.colors.text)
                TextButton(onClick = { servings = minOf(40.0, servings + 0.5) }) { Text("+", style = Forge.type.headline) }
            }
        }
        ForgeCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.food_block_ingredients), style = Forge.type.overline, color = Forge.colors.textSecondary)
            pot.items.forEachIndexed { index, item ->
                if (index in removed) return@forEachIndexed
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(item.name, style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f), maxLines = 2)
                    OutlinedTextField(grams[index], { grams[index] = it }, singleLine = true, modifier = Modifier.width(96.dp),
                                      label = { Text(stringResource(R.string.food_grams)) },
                                      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    IconButton(onClick = { removed.add(index) }) {
                        Icon(Icons.Rounded.Cancel, stringResource(R.string.food_remove), tint = Forge.colors.textSecondary)
                    }
                }
            }
        }
    }
}

/** Ingredients logged as they went into the pot become the pot (the second way, as iOS's "Cooked as a pot"). */
@Composable
internal fun FoodMakePotDialog(entries: List<CoreFood.Entry>, onDismiss: () -> Unit, onDone: () -> Unit,
                               keepDish: Boolean = false, initialName: String = "") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initialName) }
    var servings by remember { mutableStateOf(if (keepDish) "1" else "4") }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(if (keepDish) R.string.food_dish_keep else R.string.food_pot_make)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                if (!keepDish) Text(stringResource(R.string.food_pot_make_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.food_name)) })
                OutlinedTextField(servings, { servings = it }, singleLine = true, label = { Text(stringResource(R.string.food_pot_servings)) },
                                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        },
        confirmButton = { TextButton(onClick = {
            val count = servings.replace(',', '.').toDoubleOrNull()
            if (name.isNotBlank() && count != null && count > 0) scope.launch {
                if (keepDish) {
                    // The plate's own hidden recipe joins the lists; its logged entries stay as they are.
                    withContext(Dispatchers.IO) { CoreFoodBlock.keepDish(entries.map { it.id }, name.trim(), count) }
                } else {
                    val split = withContext(Dispatchers.IO) { CoreFoodBlock.split(name.trim(), entries.filter { it.grams != null }.map { it.id }, count) }
                    if (split != null) withContext(Dispatchers.IO) { FoodHealthConnect.removed(context, split.second) }
                }
                onDone()
            }
        }) { Text(stringResource(R.string.food_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.food_cancel)) } })
}
