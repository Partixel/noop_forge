package com.noop.ui.forge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.res.pluralStringResource
import com.noop.core.CoreUndoDelete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import com.noop.R
import com.noop.core.CoreDietPlan
import com.noop.core.CoreEnergyPlan
import com.noop.core.CoreFood
import com.noop.core.CoreFasting
import com.noop.core.CoreRead
import com.noop.ingest.FoodHealthConnect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import com.noop.ui.logicalDayNow
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fork (DX23876), decision 2026-11-08: the Food page after iOS `ForgeFoodView`, in its two views since 2026-12-03:
 * Day shows how the day stands and takes entries, History holds the readings. One day of the shared food log:
 * calories against the energy plan's goal (`FoodTargets` in the core), the macronutrients, the nutrients worth a
 * look and the meals in eating order; adding through search, recent, favourites, own foods, the barcode scanner,
 * a quick calorie entry and, with the coach on, a described meal. Every figure comes from the core.
 */
@Composable
internal fun ForgeFoodPage(onBack: () -> Unit, onOpenBody: () -> Unit = {}, asTab: Boolean = false,
                           viewModel: com.noop.ui.AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The pages the "All in Nutrition" list opens (energy, water), over the tab.
    val more = rememberMoreNavigator()
    var day by remember { mutableStateOf(logicalDayNow()) }
    // As the Nutrition tab the page can stay open past midnight; a page on today moves on with the date (iOS
    // `followToday`), another day stays where it was put. Re-stamped on every resume, as the journal does.
    var knownToday by remember { mutableStateOf(logicalDayNow()) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val today = logicalDayNow()
                if (today != knownToday) {
                    if (day == knownToday) day = today
                    knownToday = today
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // The day's figures open on what the page last read for it in this process (`ForgeTabCache`), so the Nutrition tab
    // opened again draws its summary and goals at once and reads again behind them.
    var summary by remember { mutableStateOf(ForgeTabCache.get<CoreFood.Day>("food.summary.$day")) }
    // Entries whose delete waits on the undo bar (decision 7, 2026-12-17): the core leaves them out of the day.
    var hiddenEntries by remember { mutableStateOf(emptySet<String>()) }
    val undo = rememberForgeUndoState()
    // The diet plan (decision 2026-11-09) outranks the base goals; its figures come from the core.
    var dietPlan by remember { mutableStateOf(CoreDietPlan.load(context)) }
    // The plan as the weight goal names its goal weight, read off the main thread (one goal weight, 2026-11-26).
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { CoreDietPlan.loadLinked(context) }?.let { dietPlan = it }
    }
    var planResolved by remember { mutableStateOf<CoreDietPlan.Resolved?>(null) }
    var keepFailed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var planWeek by remember { mutableStateOf<CoreDietPlan.Outcome?>(null) }
    var planWeekApplied by remember { mutableStateOf(false) }
    var planInputs by remember { mutableStateOf<Pair<Double?, Double?>>(null to null) }
    // The energy plan, held rather than asked for twice: it reads a month of day summaries and a balance
    // estimate over half a year, and the goal below needs the same one the burn figures came from.
    var energyPlan by remember { mutableStateOf<CoreEnergyPlan.Plan?>(null) }
    var planning by remember { mutableStateOf(false) }
    var showPlan by remember { mutableStateOf(false) }
    // The day as the plan reads it (core `food.planDay`): its phase, training-day shift and active-day extra.
    var planDay by remember { mutableStateOf<CoreDietPlan.PlanDay?>(null) }
    var advice by remember { mutableStateOf<CoreDietPlan.AdviceReport?>(null) }
    // The coach's proposed plan change waiting on the plan page (iOS `DietChangeCard`).
    var planChange by remember { mutableStateOf<CoreDietPlan.Change?>(null) }
    var proteinFoods by remember { mutableStateOf(false) }
    // The day's goal, resolved by the CORE in the one order the app resolves it in (`FoodTargets.dayGoal`):
    // the plan's own day, then the plan without that day's context, then the fixed goal, then the energy
    // plan. The Today tile asks the same way, so the page and the tile cannot name different goals, and
    // this page no longer holds a second copy of that order (2026-11-19).
    var goals by remember { mutableStateOf(ForgeTabCache.get<CoreFood.Goals>("food.goals.$day")) }
    val goal = goals?.kcal
    var dayNutrients by remember { mutableStateOf<CoreFood.NutrientReport?>(null) }
    var pinned by remember { mutableStateOf(foodPinned(context)) }
    var burnedByDay by remember { mutableStateOf(ForgeTabCache.get<Map<String, Double>>("food.burnedByDay") ?: emptyMap()) }
    var revision by remember { mutableIntStateOf(0) }
    var hiddenFasts by remember { mutableStateOf(emptySet<String>()) }
    fun setFastHidden(id: String, hidden: Boolean) {
        hiddenFasts = if (hidden) hiddenFasts + id else hiddenFasts - id
    }
    // The first-visit setup (owner, 2026-11-09) comes first; a request to add (Today's Log sheet, the Health & body
    // card) is kept and opens the add page once the setup closes.
    var setup by remember { mutableStateOf(foodSetupNeeded(context)) }
    val arrivedToAdd = remember { FoodArrival.consume() }
    // Held only while the setup stands in front; an add page opened at once is not opened again later.
    var addAfterSetup by remember { mutableStateOf(arrivedToAdd && setup) }
    var adding by remember { mutableStateOf(arrivedToAdd && !setup) }
    // The meal whose plus opened the add page; everything added then joins it.
    var addSlot by remember { mutableStateOf<CoreFood.Slot?>(null) }
    // The page always opens on the day; the shown date holds for both views.
    var history by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CoreFood.Entry?>(null) }
    var nutrients by remember { mutableStateOf<CoreFood.NutrientReport?>(null) }
    var showNutrients by remember { mutableStateOf(false) }
    var week by remember { mutableStateOf(ForgeTabCache.get<CoreFood.Week>("food.week.$day")) }
    // Each day of the week strip measured against its own goal, from the same resolver as the shown day (iOS).
    var weekGoals by remember { mutableStateOf<Map<String, CoreFood.Goals>>(emptyMap()) }
    var habit by remember { mutableStateOf<CoreFood.Habit?>(null) }
    var sentence by remember { mutableStateOf<List<CoreFood.SentencePoint>>(emptyList()) }
    var showScore by remember { mutableStateOf(false) }
    // Notes, goal state, badges, favourites and kept meals (owner, 2026-11-21), all from the core.
    var quality by remember { mutableStateOf<com.noop.core.CoreFoodNotes.Quality?>(null) }
    var showBadges by remember { mutableStateOf(false) }
    var celebrating by remember { mutableStateOf<String?>(null) }
    var keptMeals by remember { mutableStateOf<List<com.noop.core.CoreFoodNotes.Meal>>(emptyList()) }
    var ideas by remember { mutableStateOf<List<com.noop.core.CoreFoodNotes.Idea>>(emptyList()) }
    var loggingIdea by remember { mutableStateOf(false) }
    var favouriteFoods by remember { mutableStateOf<List<CoreFood.Item>>(emptyList()) }
    var favouriteMotifs by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var lastGrams by remember { mutableStateOf<Map<String, Double?>>(emptyMap()) }
    var favouritePick by remember { mutableStateOf<CoreFood.Item?>(null) }
    var buildingMeal by remember { mutableStateOf<com.noop.core.CoreFoodNotes.Meal?>(null) }
    var keepingIds by remember { mutableStateOf<List<String>?>(null) }
    var copyingMeal by remember { mutableStateOf<CoreFood.Meal?>(null) }
    // Pot names for the portion rows, and the meal whose foods become a pot (plan "Topf aus Zutaten").
    var potNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var makingPot by remember { mutableStateOf<CoreFood.Meal?>(null) }
    // Single plates from a food block, one dish under a hidden recipe until the wearer keeps one (core `FoodPot.keepDish`).
    var hiddenDishes by remember { mutableStateOf<Set<String>>(emptySet()) }
    var keepingDish by remember { mutableStateOf<List<CoreFood.Entry>?>(null) }
    // Read on every pass, so a change in the food settings shows when they close.
    val mealPictures = com.noop.ui.NoopPrefs.of(context).getBoolean(MEAL_PICTURES, true)
    var invited by remember { mutableStateOf(FoodReminders.invited(context) || FoodReminders.on(context, FoodReminders.MORNING)) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            CoreRead.open(context)
            CoreFood.prepare()
            FoodHealthConnect.importDays(context)
            val plan = CoreEnergyPlan.plan(context, dismissedTrainingWorkouts(context))
            energyPlan = plan
            burnedByDay = ForgeTabCache.put("food.burnedByDay", plan?.burnedByDay) ?: emptyMap()
            planInputs = planInputs(plan)
            // The plan moves to the strap's current energy model once its history is recomputed (iOS
            // `adoptBurnModel`): Forge's old adjustments start from zero and the page says once what changed.
            CoreDietPlan.load(context)?.let { current ->
                CoreDietPlan.adoptBurnModel(context, current, plan?.everydayMeanKcal)?.let { adopted ->
                    CoreDietPlan.save(context, adopted); dietPlan = adopted
                }
            }
            // Once a day: the weekly look at the plan. Simple mode with Forge steering applies the change (with undo).
            CoreDietPlan.load(context)?.let { current ->
                val today = logicalDayNow().toString()
                if (current.lastAdjustedDay != today) {
                    val outcome = CoreDietPlan.weekly(current, dietPerson(context), planInputs.first, planInputs.second,
                                                      CoreEnergyPlan.scaleCorrection(context))
                    planWeek = outcome
                    if (outcome != null && outcome.hold == null && current.mode == "simple" && current.steering == "coached") {
                        val next = current.copy(adjustmentKcal = current.adjustmentKcal + outcome.changeKcal, lastAdjustedDay = today)
                        CoreDietPlan.save(context, next); dietPlan = next; planWeekApplied = true
                    }
                }
            }
        }
    }
    LaunchedEffect(day, dietPlan, planInputs) {
        planResolved = dietPlan?.let { p ->
            withContext(Dispatchers.IO) { CoreDietPlan.resolve(p, dietPerson(context), planInputs.first, planInputs.second, day.toString()) }
        }
    }
    LaunchedEffect(day, dietPlan, planInputs, burnedByDay, revision) {
        planDay = dietPlan?.let { p ->
            withContext(Dispatchers.IO) {
                CoreDietPlan.day(p, dietPerson(context), planInputs.first, planInputs.second, burnedByDay, day.toString(),
                                 dismissedTrainingWorkouts(context))
            }
        }
    }
    LaunchedEffect(day, dietPlan, planInputs, burnedByDay, energyPlan, revision) {
        val shown = day
        goals = ForgeTabCache.put("food.goals.$shown", withContext(Dispatchers.IO) {
            CoreDietPlan.dayGoal(context, dietPlan, dietPerson(context), planInputs.first, planInputs.second,
                                 burnedByDay, shown.toString(), dismissedTrainingWorkouts(context), energyPlan)
        })
    }
    // This week's suggestions (iOS `DietAdviceCard`), from the shared core over the same reads as the plan's day.
    LaunchedEffect(dietPlan, planInputs, burnedByDay, revision) {
        advice = dietPlan?.let { p ->
            withContext(Dispatchers.IO) {
                CoreDietPlan.advice(context, p, dietPerson(context), planInputs.first, planInputs.second, burnedByDay,
                                    dismissedTrainingWorkouts(context))
            }
        }
    }
    LaunchedEffect(dietPlan, planInputs, burnedByDay, revision, showPlan) {
        planChange = dietPlan?.let { p ->
            withContext(Dispatchers.IO) {
                CoreDietPlan.pendingChange(p, dietPerson(context), planInputs.first, planInputs.second, burnedByDay,
                                           dismissedTrainingWorkouts(context))
            }
        }
    }
    LaunchedEffect(week, dietPlan, planInputs, burnedByDay, energyPlan, revision) {
        val days = week?.days?.map { it.day } ?: return@LaunchedEffect
        weekGoals = withContext(Dispatchers.IO) {
            days.mapNotNull { d ->
                CoreDietPlan.dayGoal(context, dietPlan, dietPerson(context), planInputs.first, planInputs.second,
                                     burnedByDay, d, dismissedTrainingWorkouts(context), energyPlan)?.let { d to it }
            }.toMap()
        }
    }
    LaunchedEffect(day, revision, goal, hiddenEntries) {
        // The figures first, kept for the next visit; the meal names, the hidden dishes and the nutrients after them,
        // read side by side so none waits on another.
        summary = withContext(Dispatchers.IO) { CoreFood.day(day.toString(), hiddenEntries) }
            .also { ForgeTabCache.put("food.summary.$day", it) }
        val namesRead = async(Dispatchers.IO) { com.noop.core.CoreFoodBlock.dishNames() }
        val dishesRead = async(Dispatchers.IO) { com.noop.core.CoreFoodBlock.hiddenDishIds() }
        val nutrientsRead = async(Dispatchers.IO) {
            val profile = com.noop.ui.ProfileStore.from(context)
            CoreFood.nutrients(day.toString(), profile.sex, profile.age, profile.weightKg, profile.heightCm, goal)
        }
        val dayNutrientsRead = async(Dispatchers.IO) {
            val profile = com.noop.ui.ProfileStore.from(context)
            CoreFood.nutrients(day.toString(), profile.sex, profile.age, profile.weightKg, profile.heightCm, goal, span = "day")
        }
        potNames = namesRead.await()
        hiddenDishes = dishesRead.await()
        // Today's eating for the Nutrition widget, as the iPhone's food model publishes it (2026-11-28).
        summary?.let { s ->
            withContext(Dispatchers.IO) {
                com.noop.widget.DayWidgets.publishFood(context, day.toString(), s.totals, goals?.kcal, goals?.proteinG,
                                                      goals?.carbsG, goals?.fatG)
            }
        }
        nutrients = nutrientsRead.await()
        dayNutrients = dayNutrientsRead.await()
        withContext(Dispatchers.IO) {
            val profile = com.noop.ui.ProfileStore.from(context)
            val today = logicalDayNow()
            week = ForgeTabCache.put("food.week.$day", CoreFood.week(day.toString(), today.toString(), false, profile.sex))
            quality = com.noop.core.CoreFoodNotes.quality(day.toString(), today.toString(), profile.sex, profile.age, profile.weightKg,
                                                          profile.heightCm, dietPlan?.form, goals?.kcal, goals?.proteinG,
                                                          CoreEnergyPlan.formulaLog(context), CoreEnergyPlan.measuredBasal(context))
            keptMeals = com.noop.core.CoreFoodNotes.meals()
            favouriteFoods = CoreFood.favourites()
            favouriteMotifs = com.noop.core.CoreFoodNotes.motifs(favouriteFoods)
            lastGrams = CoreFood.recents().associate { it.first.id to it.second }
            FoodReminders.schedule(context)
            habit = if (day == today && !foodHabitDismissed(context, today.toString())) CoreFood.habit(today.toString(), System.currentTimeMillis() / 1000) else null
            // The evening sentence from 18:00 on today, any time for a past day (iOS `FoodDaySentence.fromHour`).
            sentence = if (day != today || java.time.LocalTime.now().hour >= 18)
                CoreFood.sentence(day.toString(), goals?.proteinG, profile.sex, profile.age, profile.weightKg, profile.heightCm, goal)
            else emptyList()
        }
    }
    // The wearer's own dishes that fit what today still leaves (iOS `ForgeFoodModel.ideas`).
    LaunchedEffect(day, summary, goals) {
        val s = summary
        val g = goals
        ideas = if (s == null || g == null || day != logicalDayNow()) emptyList() else withContext(Dispatchers.IO) {
            com.noop.core.CoreFoodNotes.ideas(day.toString(), g.kcal - (s.totals["energy_kcal"] ?: 0.0),
                                              g.proteinG?.let { it - (s.totals["protein_g"] ?: 0.0) })
        }
    }
    // A light tick when the day changes, not when the page opens.
    var shownOnce by remember { mutableStateOf(false) }
    LaunchedEffect(day) {
        if (shownOnce) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        shownOnce = true
    }
    fun reload() { revision++ }
    // Foods kept before the coach classified products count once it has, a few per visit, as iOS's
    // `classifyKeptFoods` (owner, 2026-11-28: many foods counted as nothing in the score).
    LaunchedEffect(Unit) {
        if (!com.noop.ui.NoopPrefs.coachEnabled(context)) return@LaunchedEffect
        val classified = withContext(Dispatchers.IO) {
            CoreRead.open(context)
            CoreFood.coachClassifyKept()
        }
        if (classified > 0) reload()
    }

    // A badge earned since the page last celebrated one; a log from before badges existed is taken as seen.
    LaunchedEffect(quality?.earned) {
        val earned = quality?.earned ?: return@LaunchedEffect
        val seen = FoodReminders.seenBadges(context)
        if (seen == null) { FoodReminders.markSeen(context, earned.map { it.key }); return@LaunchedEffect }
        celebrating = earned.lastOrNull { it.key !in seen }?.key
    }
    celebrating?.let { key ->
        FoodBadgeCelebration(key) { celebrating = null; FoodReminders.markSeen(context, quality?.earned?.map { it.key } ?: emptyList()) }
    }
    val q = quality
    if (showScore && q != null) {
        BackHandler { showScore = false }
        ForgeFoodNotePage(q, male = com.noop.ui.ProfileStore.from(context).sex.lowercase() == "male", onBack = { showScore = false })
        return
    }
    if (showBadges && q != null) {
        BackHandler { showBadges = false }
        ForgeFoodBadgesPage(q, onBack = { showBadges = false })
        return
    }
    buildingMeal?.let { meal ->
        val close: () -> Unit = { buildingMeal = null; revision++ }
        BackHandler(onBack = close)
        ForgeMealBuilderPage(meal, meal.name, onBack = close, onSaved = close)
        return
    }
    favouritePick?.let { item ->
        FoodPortionDialog(item, lastGrams[item.id], onDismiss = { favouritePick = null }) { line ->
            favouritePick = null
            scope.launch {
                val at = if (day == logicalDayNow()) Instant.now().epochSecond
                         else day.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toEpochSecond()
                withContext(Dispatchers.IO) { foodLogged(context, CoreFood.logCart(listOf(line), at, null)) }
                reload()
            }
        }
    }
    makingPot?.let { meal ->
        FoodMakePotDialog(meal.entries.filter { it.portionId == null }, onDismiss = { makingPot = null }, onDone = { makingPot = null; reload() })
    }
    keepingDish?.let { dish ->
        FoodMakePotDialog(dish, keepDish = true, initialName = dish.first().recipeId?.let { potNames[it] } ?: "",
                          onDismiss = { keepingDish = null }, onDone = { keepingDish = null; reload() })
    }
    copyingMeal?.let { meal ->
        FoodCopyDialog(day, onDismiss = { copyingMeal = null }, onCopy = { days ->
            copyingMeal = null
            scope.launch {
                withContext(Dispatchers.IO) { foodLogged(context, CoreFood.copy(meal.entries.map { it.id }, days)) }
                reload()
            }
        })
    }
    keepingIds?.let { ids ->
        var name by remember(ids) { mutableStateOf(mealNameText(context, summary?.meals?.firstOrNull { m -> m.entries.any { it.id in ids } }?.kind ?: "snack")) }
        AlertDialog(onDismissRequest = { keepingIds = null }, title = { Text(stringResource(R.string.food_keep_as_favourite)) },
            text = {
                Column {
                    Text(stringResource(R.string.food_keep_message), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.food_name)) })
                }
            },
            confirmButton = { TextButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { com.noop.core.CoreFoodNotes.saveFromEntries(name, ids) }; keepingIds = null; reload() }
            }) { Text(stringResource(R.string.food_keep)) } },
            dismissButton = { TextButton(onClick = { keepingIds = null }) { Text(stringResource(R.string.food_cancel)) } })
    }
    if (planning) {
        BackHandler { planning = false }
        ForgeDietPlanner(dietPlan, planInputs.first, planInputs.second, onClose = { planning = false }) { saved ->
            dietPlan = saved; planWeek = null; planning = false
        }
        return
    }
    val currentPlan = dietPlan
    if (showPlan && currentPlan != null && proteinFoods) {
        advice?.let { a -> ForgeDietProteinPage(a, onBack = { proteinFoods = false }); return }
    }
    if (showPlan && currentPlan != null) {
        // Keeping the plan's goal failed; the plan still runs (as iOS's alert in `DietPlanView`).
        if (keepFailed) androidx.compose.material3.AlertDialog(onDismissRequest = { keepFailed = false },
            title = { Text(stringResource(R.string.diet_keep_failed)) },
            text = { Text(stringResource(R.string.diet_keep_failed_note)) },
            confirmButton = { TextButton(onClick = { keepFailed = false }) { Text(stringResource(android.R.string.ok)) } })
        val selectTab = LocalForgeTabSelect.current
        val opening = stringResource(R.string.diet_coach_opening)
        ForgeDietPlanPage(currentPlan, planResolved, planWeek, planWeekApplied, planDay = planDay, advice = advice,
            change = planChange,
            onChangeApply = { next ->
                CoreDietPlan.save(context, next); dietPlan = next; planChange = null
                scope.launch(Dispatchers.IO) { CoreDietPlan.dismissChange() }
                revision++
            },
            onChangeDismiss = { planChange = null; scope.launch(Dispatchers.IO) { CoreDietPlan.dismissChange() } },
            onAskCoach = if (com.noop.ui.BottomBarStyleStore.coachEnabled) { {
                scope.launch {
                    val prompt = withContext(Dispatchers.IO) {
                        CoreDietPlan.coachAsk(currentPlan, dietPerson(context), planInputs.first, planInputs.second, burnedByDay,
                                              dismissedTrainingWorkouts(context), opening, planWeek,
                                              advice?.suggestions?.map { it.kind } ?: emptyList())
                    } ?: opening
                    com.noop.ui.CoachHandoff.pendingPrompt = prompt; showPlan = false; selectTab(ForgeTab.Coach)
                }
            } } else null,
            onAdvice = { a ->
                when (a.action) {
                    "showProteinFoods" -> proteinFoods = true
                    "openWeight" -> onOpenBody()
                    "openLog" -> { showPlan = false; adding = true }
                    else -> scope.launch {
                        val next = withContext(Dispatchers.IO) { CoreDietPlan.applyAdvice(currentPlan, a) }
                        if (next != null) {
                            CoreDietPlan.save(context, next); dietPlan = next
                            advice?.let { r -> CoreDietPlan.dismissAdvice(context, r.week, a.kind) }
                            revision++
                        }
                    }
                }
            },
            onAdviceDismiss = { a -> advice?.let { r ->
                CoreDietPlan.dismissAdvice(context, r.week, a.kind)
                advice = r.copy(suggestions = r.suggestions.filter { it.kind != a.kind })
            } },
            onBack = { showPlan = false }, onEdit = { planning = true },
            onEnd = { keepGoal ->
                // Keeping the goal: the plan's average day becomes the fixed goal and split (`FoodGoalAuthority.takeover`).
                // Nothing is written and the plan keeps running when that fails. Otherwise the goals from before the
                // plan act again, as they were.
                val resolved = planResolved
                scope.launch {
                    val kept = !keepGoal || withContext(Dispatchers.IO) {
                        val take = resolved?.let(CoreDietPlan::takeover) ?: return@withContext false
                        if (!CoreFood.setCalorieGoal(take.kcal)) return@withContext false
                        com.noop.ui.NoopPrefs.of(context).edit().putFloat("food.goal.kcal", take.kcal.toFloat())
                            .putFloat("food.goal.proteinPercent", take.proteinPercent.toFloat())
                            .putFloat("food.goal.carbsPercent", take.carbsPercent.toFloat())
                            .putFloat("food.goal.fatPercent", take.fatPercent.toFloat()).apply()
                        true
                    }
                    if (!kept) { keepFailed = true; return@launch }
                    CoreDietPlan.save(context, null); dietPlan = null; planResolved = null; showPlan = false
                    revision++
                }
            },
            onPlanChange = { CoreDietPlan.save(context, it); dietPlan = it },
            onWeekAccept = { planWeek?.let { w ->
                val next = currentPlan.copy(adjustmentKcal = currentPlan.adjustmentKcal + w.changeKcal, lastAdjustedDay = logicalDayNow().toString())
                CoreDietPlan.save(context, next); dietPlan = next; planWeekApplied = true } },
            onWeekDecline = { planWeek?.let { w ->
                val back = if (planWeekApplied) currentPlan.adjustmentKcal - w.changeKcal else currentPlan.adjustmentKcal
                val next = currentPlan.copy(adjustmentKcal = back, lastAdjustedDay = logicalDayNow().toString())
                CoreDietPlan.save(context, next); dietPlan = next; planWeek = null; planWeekApplied = false } })
        return
    }
    if (showNutrients && nutrients != null && dayNutrients != null) {
        BackHandler { showNutrients = false }
        ForgeFoodNutrientsPage(nutrients!!, dayNutrients!!, pinned, onPin = { key -> pinned = toggleFoodPin(context, key) },
                               onBack = { showNutrients = false })
        return
    }
    // A changed setting (the fixed goal, the split) changes the day's goal, which the core resolves: the
    // revision is what re-asks it.
    fun reloadGoals() { revision++ }
    // Every delete on the page goes through the undo bar: hidden at once, written when the bar goes (iOS
    // `ForgeFoodModel.deleteWithUndo`). A pot portion goes whole; the core hides it so.
    fun deleteWithUndo(entries: List<CoreFood.Entry>, label: String, wholeMeal: Boolean) {
        if (entries.isEmpty()) return
        val ids = entries.map { it.id }.toSet()
        hiddenEntries = hiddenEntries + ids
        undo.offer(context.getString(R.string.forge_b_deleted, label),
                   failure = context.getString(if (wholeMeal) R.string.forge_b_not_deleted_meal else R.string.forge_b_not_deleted_entry),
                   undo = { hiddenEntries = hiddenEntries - ids },
                   commit = {
                       val removed = withContext(Dispatchers.IO) {
                           CoreFood.delete(ids.toList()).also { FoodHealthConnect.removed(context, it) }
                       }
                       hiddenEntries = hiddenEntries - ids
                       reload()
                       removed.isNotEmpty()
                   })
    }
    if (setup) {
        val close = {
            markFoodSetupDone(context); setup = false; reloadGoals()
            if (addAfterSetup) { addAfterSetup = false; adding = true }
        }
        BackHandler(onBack = close)
        ForgeFoodSetupPage(onDone = close)
        return
    }
    if (settings) {
        BackHandler { settings = false; revision++ }
        ForgeFoodDataPage(onBack = { settings = false; reloadGoals() },
                          onSetup = { settings = false; setup = true })
        return
    }
    if (adding) {
        BackHandler { adding = false; addSlot = null }
        ForgeFoodAddPage(day = day, slot = addSlot, onBack = { adding = false; addSlot = null; reload() }, goalKcal = goal,
                         dayKcal = summary?.totals?.get("energy_kcal") ?: 0.0, losing = dietPlan?.goal == "lose")
        return
    }
    editing?.let { entry ->
        FoodEntryDialog(entry, onDismiss = { editing = null }, onSave = { grams, meal, changeMeal ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    CoreFood.edit(entry.id, grams, null, meal, changeMeal)?.let { (next, old) ->
                        FoodHealthConnect.replaced(context, old, next)
                    }
                }
                editing = null; reload()
            }
        }, onDelete = {
            editing = null
            deleteWithUndo(listOf(entry), foodUndoName(entry), wholeMeal = false)
        }, onCorrected = { editing = null; reload() })
    }

    // The Food page's picture (iOS `FoodHeroPicture`): a dark still life behind the title, fading out above the plate.
    // It scrolls with the page, as on iOS, instead of staying behind the cards that scroll over it.
    // Each view keeps its own place.
    val dayScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val historyScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val pageScroll = if (history) historyScroll else dayScroll
    val addTo: (CoreFood.Slot?) -> Unit = { slot -> addSlot = slot; adding = true }
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxSize()) {
        // drawable-night holds the night photo, drawable the daylight one, so it never sits as a dark block on light.
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.food_hero), contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = Alignment.TopEnd,
            // Short enough to fade out before the compact plate, which must stay readable on the light canvas.
            // The picture runs on under the status bar, as iOS's does: the shell pads the page below it, so the
            // picture reaches up by that much and is that much taller.
            modifier = Modifier.fillMaxWidth().offset(y = -statusBar).height(270.dp + statusBar)
                // Read in the layer phase, so scrolling moves the picture without recomposing the page.
                .graphicsLayer {
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                    // Past the top item the picture has long faded out; it stays out of sight.
                    translationY = if (pageScroll.firstVisibleItemIndex == 0) -pageScroll.firstVisibleItemScrollOffset.toFloat()
                                   else -size.height
                }
                .drawWithContent {
                    drawContent()
                    drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to androidx.compose.ui.graphics.Color.Black, 0.4f to androidx.compose.ui.graphics.Color.Black,
                        0.7f to androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.35f), 0.92f to androidx.compose.ui.graphics.Color.Transparent),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                })
        val fasting = if (history) null else rememberFastingDay(day.toString(), revision)?.let { state ->
            if (hiddenFasts.isEmpty()) state else state.copy(ended = state.ended.filterNot { it.id in hiddenFasts })
        }
        val runningToday = day == knownToday && fasting?.running != null
        val hasFavourites = keptMeals.isNotEmpty() || favouriteFoods.isNotEmpty()
        var fastScroll by remember(day, history) { mutableStateOf<Pair<Boolean, Int>?>(null) }
        val fastKey = if (runningToday) "day.fasting.running" else "day.fasting"
        fun fastOffset() = dayScroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == fastKey }?.offset ?: 0
        LaunchedEffect(fastScroll, runningToday) {
            val (requested, offset) = fastScroll ?: return@LaunchedEffect
            if (requested != runningToday) return@LaunchedEffect
            // The idle card follows the header, hero, details, optional food sections and fasting heading.
            val index = if (runningToday) 1 else 4 + (if (hasFavourites) 1 else 0) + (if (ideas.isNotEmpty()) 1 else 0)
            dayScroll.scrollToItem(index, scrollOffset = -offset)
            fastScroll = null
        }
        // Lazy (2026-12-19), as the iPhone's page: a scrolling Column composed every card at once, below the fold
        // included. The top item carries the header and the plate, taller than the picture, so the picture follows
        // the scroll exactly while it can be seen.
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding()
                .padding(horizontal = ForgeMetrics.screenPadding).widthIn(max = ForgeMetrics.maxContentWidth)
                .navigationBarsPadding(),
            state = pageScroll, contentPadding = PaddingValues(bottom = ForgeMetrics.space4),
            verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
            item(key = "top") {
                Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                    val foodButtons: @Composable () -> Unit = {
                        IconButton(onClick = { settings = true }) {
                            Icon(Icons.Rounded.Tune, stringResource(R.string.food_data_title), tint = Forge.sceneInk.text)
                        }
                    }
                    if (asTab) {
                        // The day picker below owns the selected date, as on iOS.
                        val openSettings = LocalForgeOpenSettings.current ?: LocalForgeOpenMore.current
                        TabHeader(stringResource(R.string.food_title), onProfile = { openSettings?.invoke() },
                                  onSearch = rememberOpenSearch(), coach = CoachPage("nutrition", day.toString()), showsDate = false,
                                  viewModel = viewModel)
                    } else {
                        PageTitle(stringResource(R.string.food_title), onBack) { foodButtons() }
                        Text(dayTitle(day), style = Forge.type.overline, color = Forge.sceneInk.secondary)
                    }
                    FoodDayJump(day) { day = it }
                    ForgeSegmented(listOf(stringResource(R.string.food_view_day), stringResource(R.string.food_view_history)),
                                   if (history) 1 else 0, Modifier.fillMaxWidth()) { history = it == 1 }
                    if (history) {
                        week?.let { w ->
                            // The seven days up to the shown one, not Training's calendar week, as iOS (critique 2026-11-28).
                            FoodSectionHeader(stringResource(R.string.food_span_week))
                            FoodWeekStrip(w.days, day.toString(), goals, goalFor = { weekGoals[it] }) {
                                // A day tapped in the strip opens in the Day view.
                                day = LocalDate.parse(it); history = false
                            }
                        }
                    }
                }
            }
            if (!history) {
                if (runningToday) item(key = fastKey) {
                    FoodFastingCard(undo, requireNotNull(fasting), today = true, scope = scope,
                                    cardOffset = ::fastOffset, setFastHidden = ::setFastHidden) { fastScroll = it }
                }
                item(key = "day.hero") {
                    FoodHero(day, summary?.totals ?: emptyMap(), goals, burnedByDay[day.toString()], onDay = { day = it })
                }
            }
            val s = summary
            if (history) {
                item(key = "history") {
                    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                        q?.let { FoodNoteCard(it, isToday = day == logicalDayNow()) { showScore = true } }
                        // A day with nothing logged has no nutrients to show (iOS, design review 2026-11-28): no column of zeros.
                        if (s != null && s.meals.isNotEmpty()) {
                            FoodSectionHeader(stringResource(R.string.food_nutrients)) { showNutrients = true }
                            FoodNutrientCard(dayNutrients, pinned) { showNutrients = true }
                        }
                        DietPlanLine(dietPlan, planResolved) { if (dietPlan == null) planning = true else showPlan = true }
                        q?.let { FoodBadgesStrip(it) { showBadges = true } }
                        if (!invited && q?.day != null) {
                            FoodReminderInvite(onAccept = {
                                FoodReminders.markInvited(context); invited = true
                                FoodReminders.set(context, FoodReminders.MORNING, true); FoodReminders.set(context, FoodReminders.EVENING, true)
                            }, onDecline = { FoodReminders.markInvited(context); invited = true })
                        }
                    }
                }
            } else {
                item(key = "day.head") {
                    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                        planDay?.let { FoodPlanDayLines(it) }
                        if (sentence.isNotEmpty()) FoodSentence(sentence)
                        q?.let { FoodNoteLine(it) { showScore = true } }
                        // Without a plan its invitation stands in History alone.
                        if (dietPlan != null) DietPlanLine(dietPlan, planResolved) { if (dietPlan == null) planning = true else showPlan = true }
                        dietPlan?.let { p ->
                            DietBurnModelNote(p) {
                                val next = p.copy(burnModelNoteKcal = null)
                                CoreDietPlan.save(context, next); dietPlan = next
                            }
                        }
                        // The day's burn and drinking as two rows of one card, as iOS `FoodEnergyWaterCard` (unslop round 2026-12-19).
                        if (day == logicalDayNow()) {
                            FoodEnergyWaterCard(viewModel, onEnergy = { more.push(MoreRoute.Dest(MoreDest.Energy)) },
                                                onHydration = if (MoreDest.Hydration.shown(context)) {
                                                    { more.push(MoreRoute.Dest(MoreDest.Hydration)) }
                                                } else null)
                        }
                        summary?.otherKcal?.let { kcal -> FoodOtherIntakeNote(kcal, summary?.otherSource ?: "") }
                    }
                }
                if (hasFavourites) item(key = "day.favourites") {
                    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                        FoodSectionHeader(stringResource(R.string.food_favourites))
                        FoodFavouritesBar(keptMeals, favouriteFoods, favouriteMotifs, onLogMeal = { kept ->
                            scope.launch {
                                val at = if (day == logicalDayNow()) Instant.now().epochSecond
                                         else day.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toEpochSecond()
                                withContext(Dispatchers.IO) { foodLogged(context, com.noop.core.CoreFoodNotes.log(kept.id, at)) }
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                reload()
                            }
                        }, onPickFood = { favouritePick = it }, onEditMeal = { buildingMeal = it }, onRemoveMeal = { kept ->
                            scope.launch { withContext(Dispatchers.IO) { com.noop.core.CoreFoodNotes.delete(kept.id) }; reload() }
                        })
                    }
                }
                if (ideas.isNotEmpty()) item(key = "day.ideas") {
                    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                        FoodSectionHeader(stringResource(R.string.food_ideas_title))
                        FoodIdeasCard(ideas) { idea ->
                            // The page reads again after each one, so a quick second press would log it twice.
                            if (!loggingIdea) scope.launch {
                                loggingIdea = true
                                val at = Instant.now().epochSecond
                                withContext(Dispatchers.IO) {
                                    foodLogged(context, if (idea.kind == "pot")
                                        com.noop.core.CoreFoodBlock.logPortion(idea.sourceId, idea.servings, at, null)
                                    else com.noop.core.CoreFoodNotes.log(idea.sourceId, at))
                                }
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                reload()
                                loggingIdea = false
                            }
                        }
                    }
                }
                if (!runningToday && fasting != null && (day == knownToday || fasting.ended.isNotEmpty())) {
                    item(key = "day.fasting.header") { FoodSectionHeader(stringResource(R.string.w23_fasting)) }
                    item(key = fastKey) {
                        FoodFastingCard(undo, fasting, today = day == knownToday, scope = scope,
                                        cardOffset = ::fastOffset, setFastHidden = ::setFastHidden) { fastScroll = it }
                    }
                }
                item(key = "day.mealsHeader") {
                    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                        FoodSectionHeader(stringResource(R.string.food_meals))
                        habit?.let { h ->
                            FoodHabitCard(h, onAdd = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { foodLogged(context, CoreFood.copy(h.entries.map { it.id }, listOf(day.toString()))) }
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    reload()
                                }
                            }, onDismiss = { dismissFoodHabit(context, day.toString()); habit = null })
                        }
                        if (s != null && s.meals.isEmpty()) {
                            Text(stringResource(R.string.food_empty_body), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                        }
                    }
                }
                if (s != null) {
                    // Keyed on the meal, so a card's open menu or delete confirmation stays with its meal when a reload
                    // adds or removes one above it. An entry belongs to one meal, so its first entry names it.
                    items(s.meals, key = { "meal-${it.kind}-${it.start}-${it.entries.firstOrNull()?.id}" }) { meal ->
                        MealCard(meal, showPicture = mealPictures, onEdit = { editing = it },
                                 onKeep = { keepingIds = meal.entries.filter { it.grams != null }.map { it.id } },
                                 onCopy = { copyingMeal = meal }, onAdd = { addTo(meal.slot) }, potNames = potNames,
                                 hiddenDishes = hiddenDishes, onKeepDish = { keepingDish = it },
                                 onMakePot = { makingPot = meal }, onDelete = {
                            // A whole meal of several dishes was confirmed in the card first.
                            deleteWithUndo(meal.entries, mealNameText(context, meal.kind), wholeMeal = foodDishes(meal.entries).size > 1)
                        })
                    }
                    if (s.empty.isNotEmpty()) item(key = "day.empty") { FoodEmptyMealsCard(s.empty) { addTo(it) } }
                }
                item(key = "day.footer") {
                    Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.gap)) {
                        if (asTab) {
                            // "All in Nutrition" at the end of the page (navigation round 2026-12-17, as iOS): energy, water and the
                            // food data, each one tap. The food data left the header's sliders for this list.
                            ForgeAllInFooter(AllInTab.nutrition, mapOf("foodData" to { settings = true })) { more.push(MoreRoute.Dest(it)) }
                        }
                        // Room under the last row for the fixed button: its height, the gap under it and one above it, so
                        // the favourites on a short day scroll clear of it (unslop round 2026-12-18, as iOS's inset).
                        Spacer(Modifier.height(FOOD_ADD_BUTTON_HEIGHT + ForgeMetrics.space2 + ForgeMetrics.space3))
                    }
                }
            }
        }
        if (!history) FoodAddButton(Modifier.align(Alignment.BottomCenter)) { addTo(null) }
        // Above the add button, as iOS keeps the bar over its inset.
        ForgeUndoBarHost(undo, Modifier.align(Alignment.BottomCenter).padding(bottom = if (history) 0.dp else 64.dp))
    }
    MoreOverlay(more, viewModel, onOpenSettings = {})
}

/** An entry's amount as its row shows it: the portion's name, or the grams (iOS `FoodEntryRow.amount`). */
internal fun foodAmountText(entry: CoreFood.Entry): String? = entry.portionLabel ?: entry.grams?.let { "${gramsText(it)} g" }

/** The entry as the undo bar names it: the first part of its name and its amount, "Oats, 80 g" (iOS `undoName`). */
internal fun foodUndoName(entry: CoreFood.Entry): String {
    val name = entry.name.substringBefore(", ")
    return foodAmountText(entry)?.let { "$name, $it" } ?: name
}

/** The nutrients pinned to the Food page, the same key and default as iOS (`FoodTargets.Keys.pinned`). */
internal fun foodPinned(context: android.content.Context): List<String> =
    (com.noop.ui.NoopPrefs.of(context).getString("food.pinnedNutrients", "") ?: "").split(',').filter { it.isNotBlank() }
        .ifEmpty { listOf("fiber_g", "epa_g", "sat_fat_g", "salt_g") }.take(4)

internal fun toggleFoodPin(context: android.content.Context, key: String): List<String> {
    val list = foodPinned(context).toMutableList()
    if (!list.remove(key)) list.add(key)
    val next = list.takeLast(4)
    com.noop.ui.NoopPrefs.of(context).edit().putString("food.pinnedNutrients", next.joinToString(",")).apply()
    return next
}

internal fun kcalText(value: Double?): String =
    value?.let { NumberFormat.getIntegerInstance(Locale.getDefault()).format(it.roundToInt()) } ?: "–"

internal fun gramsText(value: Double?): String {
    val v = value ?: return "–"
    val f = NumberFormat.getNumberInstance(Locale.getDefault())
    f.maximumFractionDigits = if (v < 10) 1 else 0
    // No grouping: this text is also what the amount fields parse back ("1.200" would read as 1.2).
    f.isGroupingUsed = false
    return f.format(v)
}

@Composable
internal fun mealName(kind: String): String = stringResource(when (kind) {
    "breakfast" -> R.string.food_meal_breakfast
    "lunch" -> R.string.food_meal_lunch
    "dinner" -> R.string.food_meal_dinner
    else -> R.string.food_meal_snack
})

@Composable
private fun dayTitle(day: LocalDate): String = when (day) {
    logicalDayNow() -> stringResource(R.string.food_today)
    logicalDayNow().minusDays(1) -> stringResource(R.string.food_yesterday)
    else -> day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(Locale.getDefault()))
}

/** The shown day as iOS `FoodDayPicker`: the day before and after a tap away, the date itself opens a calendar, and a
 *  way back to today whenever another day is shown (owner, 2026-11-25). The plate no longer carries arrows of its own
 *  (design critique 2026-11-28). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun FoodDayJump(day: LocalDate, onDay: (LocalDate) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val colors = Forge.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconButton(onClick = { onDay(day.minusDays(1)) }) {
            Icon(Icons.Rounded.ChevronLeft, stringResource(R.string.food_previous_day), tint = colors.nutritionInk)
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.heightIn(min = 44.dp).clickable(role = androidx.compose.ui.semantics.Role.Button,
                                                      onClickLabel = stringResource(R.string.food_choose_day)) { choosing = true },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(dayTitle(day), style = Forge.type.headline, color = colors.text)
            Icon(Icons.Rounded.CalendarMonth, null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
        }
        if (day != logicalDayNow()) {
            Text(stringResource(R.string.food_today), style = Forge.type.subhead.copy(fontWeight = FontWeight.SemiBold),
                 color = colors.nutritionInk,
                 modifier = Modifier.clip(CircleShape).background(colors.nutritionAccent.copy(alpha = 0.35f))
                     .clickable(role = androidx.compose.ui.semantics.Role.Button) { onDay(logicalDayNow()) }
                     .padding(horizontal = 12.dp, vertical = 6.dp))
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { onDay(day.plusDays(1)) }) {
            Icon(Icons.Rounded.ChevronRight, stringResource(R.string.food_next_day), tint = colors.nutritionInk)
        }
    }
    if (choosing) {
        val state = androidx.compose.material3.rememberDatePickerState(
            initialSelectedDateMillis = day.toEpochDay() * 86_400_000,
            selectableDates = object : androidx.compose.material3.SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis / 86_400_000 <= logicalDayNow().toEpochDay()
            })
        androidx.compose.material3.DatePickerDialog(onDismissRequest = { choosing = false }, confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onDay(LocalDate.ofEpochDay(it / 86_400_000)) }
                choosing = false
            }) { Text(stringResource(com.noop.R.string.forge_library_ok)) }
        }, dismissButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.food_cancel)) } }) {
            androidx.compose.material3.DatePicker(state)
        }
    }
}

/**
 * The plate standing free in the scene, as iOS `FoodPlate`: calories eaten as the outer ring, protein, carbohydrate
 * and fat as three finer rings inside it, what is left of the goal in the middle, the three macronutrients beside it
 * and the day's energy under it.
 */
@Composable
private fun FoodHero(day: LocalDate, totals: Map<String, Double>, goals: CoreFood.Goals?, burned: Double?,
                     onDay: (LocalDate) -> Unit) {
    val colors = Forge.colors
    val eaten = totals["energy_kcal"] ?: 0.0
    val goal = goals?.kcal
    val macros = listOf(
        PlateMacro(stringResource(R.string.food_protein), totals["protein_g"] ?: 0.0, goals?.proteinG, colors.protein),
        PlateMacro(stringResource(R.string.food_carbs), totals["carbs_g"] ?: 0.0, goals?.carbsG, colors.carbs),
        PlateMacro(stringResource(R.string.food_fat), totals["fat_g"] ?: 0.0, goals?.fatG, colors.fat),
    )
    var showReason by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = ForgeMetrics.space2), horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space5)) {
        Row(Modifier.fillMaxWidth().pointerInput(day) {
                var dx = 0f
                detectHorizontalDragGestures(onDragEnd = {
                    if (abs(dx) > 60) onDay(if (dx < 0) day.plusDays(1) else day.minusDays(1))
                    dx = 0f
                }) { _, d -> dx += d }
            }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space5, Alignment.CenterHorizontally)) {
            // The day row above pages the days, as iOS: arrows here too made two pagers on one screen (critique
            // 2026-11-28). A swipe over the plate still turns the day.
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(168.dp)) {
                        // Outer ring 236 dp at 18 dp, inner rings 199, 169 and 139 dp at 11 dp, each 4 dp apart.
                        fun ring(diameter: Float, line: Float, share: Double, tint: androidx.compose.ui.graphics.Color) {
                            val d = (diameter * PLATE_SCALE).dp.toPx(); val w = (line * PLATE_SCALE).dp.toPx()
                            val topLeft = Offset((size.width - d) / 2, (size.height - d) / 2)
                            val box = androidx.compose.ui.geometry.Size(d, d)
                            drawArc(tint.copy(alpha = 0.2f), 0f, 360f, false, topLeft, box, style = Stroke(w))
                            val sweep = (360 * min(1.0, max(0.0, share))).toFloat()
                            if (sweep > 0) {
                                // The arc alone: the glow under it went in the calm-chrome round (2026-12-14, as iOS).
                                drawArc(tint, -90f, sweep, false, topLeft, box, style = Stroke(w, cap = StrokeCap.Round))
                            }
                            // Past a full turn a second lap in a deeper shade, as iOS `GlowRing(overflow:)` draws it.
                            val lap = (360 * min(1.0, max(0.0, share - 1))).toFloat()
                            if (lap > 0) {
                                val deep = androidx.compose.ui.graphics.lerp(tint, androidx.compose.ui.graphics.Color.Black, 0.28f)
                                drawArc(deep, -90f, lap, false, topLeft, box, style = Stroke(w, cap = StrokeCap.Round))
                            }
                        }
                        ring(236f, 18f, goal?.let { eaten / max(1.0, it) } ?: 0.0, colors.food)
                        listOf(199f, 169f, 139f).zip(macros).forEach { (d, m) ->
                            ring(d, 11f, m.goal?.let { m.grams / max(1.0, it) } ?: 0.0, m.tint)
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val left = goal?.let { it - eaten }
                        Text(kcalText(abs(left ?: eaten)), style = Forge.type.heroNumber.copy(fontSize = 24.sp),
                             color = if ((left ?: 0.0) < 0) colors.effort else colors.text)
                        Text(stringResource(when {
                            left == null -> R.string.food_kcal_eaten_short
                            left >= 0 -> R.string.food_kcal_left_short
                            else -> R.string.food_kcal_over_short
                        }), style = Forge.type.caption, color = colors.textSecondary)
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space3)) {
                macros.forEach { m ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(m.tint, CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Text(m.name, style = Forge.type.footnote, color = colors.textSecondary)
                        }
                        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.Bottom) {
                            Text(gramsText(m.grams), style = Forge.type.title2, color = colors.text)
                            Text(m.goal?.let { " " + stringResource(R.string.food_slash_grams, gramsText(it)) } ?: " " + stringResource(R.string.food_grams_unit),
                                 style = Forge.type.footnote, color = colors.textSecondary, modifier = Modifier.padding(bottom = 2.dp))
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            EnergyFigure(stringResource(R.string.food_eaten_label), kcalText(eaten))
            if (goals != null) {
                EnergyFigure(stringResource(R.string.food_goal_label), kcalText(goals.kcal), info = true,
                             modifier = Modifier.clickable(role = Role.Button) { showReason = true })
            }
            if (burned != null) {
                EnergyFigure(stringResource(if (day == logicalDayNow()) R.string.food_burned_so_far else R.string.food_burned), kcalText(burned))
            }
        }
    }
    if (showReason && goals != null) {
        val usual = stringResource(if (goals.basis == "measured") R.string.food_goal_usual else R.string.food_goal_formula, kcalText(goals.burnKcal))
        val text = when {
            goals.basis == "plan" -> stringResource(R.string.diet_goal_from_plan)
            goals.basis == "fixed" -> stringResource(R.string.food_goal_fixed)
            goals.planDeltaKcal < 0 -> usual + " " + stringResource(R.string.food_goal_plan_off, kcalText(-goals.planDeltaKcal))
            goals.planDeltaKcal > 0 -> usual + " " + stringResource(R.string.food_goal_plan_adds, kcalText(goals.planDeltaKcal))
            else -> usual
        }
        AlertDialog(onDismissRequest = { showReason = false }, title = { Text(stringResource(R.string.food_goal_how)) },
                    text = { Text(text) },
                    confirmButton = { TextButton(onClick = { showReason = false }) { Text(stringResource(R.string.food_done)) } })
    }
}

/** The plate's size against its full 236 dp ring, so the meals start on the first screen (iOS `FoodPlate.scale`). */
private const val PLATE_SCALE = 0.64f

private data class PlateMacro(val name: String, val grams: Double, val goal: Double?, val tint: androidx.compose.ui.graphics.Color)

@Composable
private fun EnergyFigure(title: String, value: String, info: Boolean = false, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = Forge.type.footnote, color = Forge.colors.textSecondary)
            if (info) {
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.Info, null, tint = Forge.colors.textSecondary, modifier = Modifier.size(14.dp))
            }
        }
        Text(value, style = Forge.type.bodyNumber, color = Forge.colors.text)
    }
}

/** A section's title standing in the scene above its card; with an action it opens the section's own page. */
@Composable
internal fun FoodSectionHeader(title: String, onOpen: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = ForgeMetrics.space4)
            .then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Forge.type.title2, color = Forge.sceneInk.text)
        if (onOpen != null) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.ChevronRight, null, tint = Forge.sceneInk.secondary)
        }
    }
}

/** iOS's `FoodTargets.Keys.mealPictures`: whether each meal card carries its picture, on by default. */
internal const val MEAL_PICTURES = "food.mealPictures"

/** The day's meals with nothing logged yet, one slim row each with its own plus (iOS `FoodEmptyMealsCard`). */
@Composable
private fun FoodEmptyMealsCard(slots: List<CoreFood.Slot>, onAdd: (CoreFood.Slot) -> Unit) {
    ForgeCard(Modifier.fillMaxWidth(), contentPadding = 0.dp) {
        slots.forEachIndexed { index, slot ->
            if (index > 0) androidx.compose.material3.HorizontalDivider(color = Forge.colors.inset,
                modifier = Modifier.padding(horizontal = ForgeMetrics.cardPadding))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.food_add)) { onAdd(slot) }
                    .padding(horizontal = ForgeMetrics.cardPadding), verticalAlignment = Alignment.CenterVertically) {
                Text(mealName(slot.kind), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.Add, null, tint = Forge.colors.nutritionInk)
            }
        }
    }
}

@Composable
private fun MealCard(meal: CoreFood.Meal, showPicture: Boolean, onEdit: (CoreFood.Entry) -> Unit, onKeep: () -> Unit = {}, onCopy: () -> Unit,
                     onAdd: () -> Unit, onDelete: () -> Unit, potNames: Map<String, String> = emptyMap(), onMakePot: () -> Unit = {},
                     hiddenDishes: Set<String> = emptySet(), onKeepDish: (List<CoreFood.Entry>) -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    // A whole meal of several dishes is confirmed before the undo bar (core `UndoDelete`, decision 7).
    var confirmingDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dishCount = foodDishes(meal.entries).size
    if (confirmingDelete) {
        AlertDialog(onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.forge_b_delete_meal_title, mealName(meal.kind))) },
            text = { Text(pluralStringResource(R.plurals.forge_b_delete_meal_body, dishCount, dishCount)) },
            confirmButton = {
                TextButton(onClick = { confirmingDelete = false; onDelete() }) {
                    Text(stringResource(R.string.food_delete_meal), color = ForgeTokens.Color.systemRed.resolve())
                }
            },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text(stringResource(R.string.food_cancel)) } })
    }
    val time = Instant.ofEpochSecond(meal.start).atZone(ZoneId.systemDefault()).toLocalTime()
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.getDefault()))
    ForgeCard(Modifier.fillMaxWidth()) {
        foodMotifDrawable(meal.motif)?.takeIf { showPicture }?.let { res ->
            FoodMotifPicture(res, Modifier.fillMaxWidth().height(132.dp))
            Spacer(Modifier.height(ForgeMetrics.space3))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mealName(meal.kind), style = Forge.type.headline, color = Forge.colors.text)
            Spacer(Modifier.width(ForgeMetrics.space2))
            Text(time, style = Forge.type.footnote, color = Forge.colors.textSecondary, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.forge_ed_kcal, kcalText(meal.totals["energy_kcal"])), style = Forge.type.body, color = Forge.colors.textSecondary)
            IconButton(onClick = onAdd) {
                Icon(Icons.Rounded.Add, stringResource(R.string.food_add) + ", " + mealName(meal.kind), tint = Forge.colors.nutritionInk)
            }
            Box {
                TextButton(onClick = { menu = true }) { Text("···", color = Forge.colors.textSecondary) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (meal.entries.any { it.grams != null }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_keep_as_favourite)) }, onClick = { menu = false; onKeep() })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.food_copy_days)) }, onClick = { menu = false; onCopy() })
                    if (meal.entries.any { it.grams != null && it.portionId == null }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.food_pot_make)) }, onClick = { menu = false; onMakePot() })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.food_delete_meal)) }, onClick = {
                        menu = false
                        scope.launch {
                            if (CoreUndoDelete.needsConfirmation(CoreUndoDelete.MEAL, dishCount)) confirmingDelete = true else onDelete()
                        }
                    })
                }
            }
        }
        // A pot portion is one dish (N4): its pot's name, its ingredients folded under it.
        foodDishes(meal.entries).forEach { dish ->
            val entry = dish.first()
            if (entry.portionId != null) {
                FoodPortionRow(dish, entry.recipeId?.let { potNames[it] }, onEdit,
                               onKeep = if (entry.recipeId in hiddenDishes) ({ onKeepDish(dish) }) else null)
                return@forEach
            }
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onEdit(entry) }.padding(vertical = ForgeMetrics.space2),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    // A database name like "Vollmilch frisch, 3,5 % Fett" reads as its first part; the rest goes below.
                    val rest = entry.name.substringAfter(", ", "").ifEmpty { null }
                    Text(entry.name.substringBefore(", "), style = Forge.type.body, color = Forge.colors.text, maxLines = 2)
                    // An amount the coach read off a photo stays marked once it is saved (decision 7, 2026-12-17).
                    val amount = foodAmountText(entry)?.let {
                        if (entry.amountEstimated) stringResource(R.string.forge_b_amount_estimated, it) else it
                    }
                    val detail = listOfNotNull(rest, amount, entry.brand)
                    if (detail.isNotEmpty()) Text(detail.joinToString(" · "), style = Forge.type.footnote, color = Forge.colors.textSecondary,
                                                  maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                Text(kcalText(entry.totals["energy_kcal"]), style = Forge.type.bodyNumber, color = Forge.colors.text)
            }
        }
    }
}

@Composable
private fun FoodEntryDialog(entry: CoreFood.Entry, onDismiss: () -> Unit, onSave: (Double?, String?, Boolean) -> Unit,
                            onDelete: () -> Unit, onCorrected: () -> Unit = onDismiss) {
    var grams by remember { mutableStateOf(entry.grams?.let { gramsText(it) } ?: "") }
    var meal by remember { mutableStateOf(entry.meal) }
    // The product this entry was logged from, the wearer's own copy first; null for a quick calorie figure (iOS
    // `FoodEntrySheet.loadProduct`).
    val product by androidx.compose.runtime.produceState<CoreFood.Item?>(null, entry.foodId) {
        value = entry.foodId?.let { id -> withContext(Dispatchers.IO) { CoreFood.itemById(id) } }
    }
    var correcting by remember { mutableStateOf(false) }
    product?.takeIf { correcting }?.let { item ->
        // A kept correction restated the log, so this dialog's figures are the old ones: it closes.
        FoodProductEditPage(item, onDismiss = { correcting = false }, onSaved = { correcting = false; onCorrected() })
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(entry.name) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2),
               modifier = Modifier.verticalScroll(rememberScrollState())) {
            if (entry.per100g != null) {
                // A drink is edited in millilitres; its label is where a logged entry keeps that (core `FoodLog.edited`).
                val drink = entry.portionLabel?.contains(Regex("""\d\s?ml\b""")) == true
                OutlinedTextField(grams, { grams = it },
                                  label = { Text(stringResource(if (drink) R.string.food_millilitres else R.string.food_grams)) },
                                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
            }
            MealChooser(meal) { meal = it }
            // Every nutrient this entry knows, for the amount typed above.
            val g = grams.replace(',', '.').toDoubleOrNull()
            val totals = entry.per100g?.takeIf { g != null }?.mapValues { it.value * g!! / 100.0 } ?: entry.totals
            Text(stringResource(R.string.food_nutrients), style = Forge.type.headline, color = Forge.colors.text)
            (listOf("energy_kcal", "protein_g", "carbs_g", "fat_g") + foodNutrientGroups.flatMap { it.second }).distinct()
                .filter { totals[it] != null }.forEach { key ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NutrientBadge(key)
                        Spacer(Modifier.width(ForgeMetrics.space2))
                        Text(if (key == "energy_kcal") stringResource(R.string.food_energy) else nutrientName(key),
                             style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                        Text(nutrientAmount(totals.getValue(key), key), style = Forge.type.bodyNumber, color = Forge.colors.text)
                    }
                }
            product?.let { item ->
                FoodCorrectRow(stringResource(R.string.food_fix_open), null) { correcting = true }
                Text(foodSourceNote(item), style = Forge.type.caption, color = Forge.colors.textTertiary)
            }
        }
    }, confirmButton = {
        TextButton(onClick = { onSave(grams.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }, meal, meal != entry.meal) }) {
            Text(stringResource(R.string.food_save))
        }
    }, dismissButton = {
        TextButton(onClick = onDelete) { Text(stringResource(R.string.food_delete), color = Forge.colors.effort) }
    })
}

@Composable
internal fun MealChooser(meal: String?, onChange: (String?) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
        (listOf<String?>(null) + listOf("breakfast", "lunch", "dinner", "snack")).forEach { kind ->
            val selected = kind == meal
            Text(if (kind == null) stringResource(R.string.food_by_time) else mealName(kind), style = Forge.type.footnote,
                 color = Forge.colors.text,
                 modifier = Modifier.background(if (selected) Forge.colors.food.copy(alpha = 0.24f) else Forge.colors.inset, RoundedCornerShape(50))
                     .clickable(role = Role.Button) { onChange(kind) }.padding(horizontal = 12.dp, vertical = 7.dp))
        }
    }
}

// MARK: - Adding

/** The add page: search, the three lists, scanner, quick entry, the coach, and a cart checked before saving. */
@Composable
private fun ForgeFoodAddPage(day: LocalDate, slot: CoreFood.Slot? = null, onBack: () -> Unit, goalKcal: Double? = null, dayKcal: Double = 0.0,
                             losing: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { FoodDataPrefs(context) }
    var query by remember { mutableStateOf("") }
    // Kept meals and the pictures of the listed foods (owner, 2026-11-21).
    var meals by remember { mutableStateOf<List<com.noop.core.CoreFoodNotes.Meal>>(emptyList()) }
    var motifs by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var building by remember { mutableStateOf<com.noop.core.CoreFoodNotes.Meal?>(null) }
    var buildingNew by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    // The meal of the hour, from the core's one rule (`FoodLog.MealKind.around`), for a new meal's name.
    var hourKind by remember { mutableStateOf("snack") }
    var results by remember { mutableStateOf<List<CoreFood.Item>>(emptyList()) }
    var online by remember { mutableStateOf<List<CoreFood.Item>>(emptyList()) }
    var onlineFailed by remember { mutableStateOf(false) }
    var recents by remember { mutableStateOf<List<Pair<CoreFood.Item, Double?>>>(emptyList()) }
    var favourites by remember { mutableStateOf<List<CoreFood.Item>>(emptyList()) }
    var mine by remember { mutableStateOf<List<CoreFood.Item>>(emptyList()) }
    val cart = remember { mutableStateListOf<CoreFood.CartLine>() }
    val portionContext = LocalContext.current
    val portionName: (String) -> String = { portionContext.getString(R.string.food_portion_one, it) }
    var portionFor by remember { mutableStateOf<CoreFood.Item?>(null) }
    var quick by remember { mutableStateOf(false) }
    var quickFailed by remember { mutableStateOf(false) }
    // Leaving with foods in the cart asks first (iOS `FoodAddSheet`, decision 7): a filled cart is not lost by one tap.
    var confirmingDiscard by remember { mutableStateOf(false) }
    val leave: () -> Unit = { if (cart.isEmpty()) onBack() else confirmingDiscard = true }
    var scanning by remember { mutableStateOf(false) }
    var describing by remember { mutableStateOf(false) }
    var meal by remember { mutableStateOf(slot?.mark) }
    var coachReads by remember { mutableStateOf(false) }
    var listRevision by remember { mutableIntStateOf(0) }
    // Food from a cooking chat and pots of meal prep (plan "Topf aus Zutaten"), as iOS's add sheet.
    var pots by remember { mutableStateOf<List<com.noop.core.CoreFoodBlock.Pot>>(emptyList()) }
    var blockText by remember { mutableStateOf<String?>(null) }
    var editingPot by remember { mutableStateOf<com.noop.core.CoreFoodBlock.Pot?>(null) }

    LaunchedEffect(listRevision) {
        withContext(Dispatchers.IO) {
            recents = CoreFood.recents(); favourites = CoreFood.favourites(); mine = CoreFood.own()
            meals = com.noop.core.CoreFoodNotes.meals()
            hourKind = com.noop.core.CoreFoodNotes.mealAround(System.currentTimeMillis() / 1000)
            motifs = com.noop.core.CoreFoodNotes.motifs(recents.map { it.first } + favourites + mine)
            coachReads = CoreFood.coachReadsPhotos()
            pots = com.noop.core.CoreFoodBlock.pots().sortedByDescending { it.left > 0 }
        }
    }
    LaunchedEffect(query) {
        delay(250)
        results = withContext(Dispatchers.IO) { if (query.isBlank()) emptyList() else CoreFood.search(query) }
        motifs = motifs + withContext(Dispatchers.IO) { com.noop.core.CoreFoodNotes.motifs(results) }
        online = emptyList(); onlineFailed = false
        if (prefs.mode == FoodDataPrefs.ONLINE && query.trim().length >= 3) {
            delay(650)   // Open Food Facts allows about ten searches a minute: wait for a pause in typing.
            val found = withContext(Dispatchers.IO) { CoreFood.onlineSearch(query, prefs.countries, Locale.getDefault().language) }
            if (found == null) onlineFailed = true else online = found.filter { o -> results.none { it.id == o.id } }
        }
    }
    val atEpoch = remember(day, slot) {
        if (slot != null) slot.at
        else if (day == logicalDayNow()) Instant.now().epochSecond
        else day.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toEpochSecond()
    }

    if (building != null || buildingNew) {
        val close: () -> Unit = { building = null; buildingNew = false; listRevision++ }
        BackHandler(onBack = close)
        ForgeMealBuilderPage(building, mealName(hourKind), onBack = close, onSaved = close)
        return
    }
    if (naming) {
        var name by remember { mutableStateOf(mealNameText(context, meal ?: hourKind)) }
        AlertDialog(onDismissRequest = { naming = false }, title = { Text(stringResource(R.string.food_save_as_meal)) },
            text = {
                Column {
                    Text(stringResource(R.string.food_keep_cart_message), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.food_name)) })
                }
            },
            confirmButton = { TextButton(onClick = {
                val lines = cart.toList()
                scope.launch { withContext(Dispatchers.IO) { com.noop.core.CoreFoodNotes.saveFromCart(name, lines) }; naming = false; listRevision++ }
            }) { Text(stringResource(R.string.food_save)) } },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.food_cancel)) } })
    }
    blockText?.let { text ->
        val close: () -> Unit = { blockText = null; listRevision++ }
        BackHandler(onBack = close)
        ForgeFoodBlockPage(text, onBack = close)
        return
    }
    editingPot?.let { pot ->
        val close: () -> Unit = { editingPot = null; listRevision++ }
        BackHandler(onBack = close)
        ForgeFoodPotEditPage(pot, onBack = close)
        return
    }
    if (scanning) {
        BackHandler { scanning = false }
        ForgeFoodScanPage(onBack = { scanning = false }) { found -> scanning = false; portionFor = found; listRevision++ }
        return
    }
    portionFor?.let { item ->
        FoodPortionDialog(item, recents.firstOrNull { it.first.id == item.id }?.second, onDismiss = { portionFor = null }) { line ->
            cart.add(line); portionFor = null
        }
    }
    if (quick) {
        // The dialog stays open until the entry is stored; a failed save keeps its input there (decision 7).
        FoodQuickDialog(onDismiss = { quick = false; quickFailed = false }, failed = quickFailed) { name, kcal, p, c, f ->
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    CoreFood.quick(name, kcal, p, c, f, atEpoch, meal).also { foodLogged(context, it) }
                }
                if (saved.isEmpty()) { quickFailed = true; return@launch }
                quickFailed = false; quick = false
                if (cart.isEmpty()) onBack()
            }
        }
    }
    if (describing) {
        FoodDescribeDialog(coachReads, onDismiss = { describing = false }) { lines -> cart.addAll(lines); describing = false }
    }
    // Registered after the page host's own handler, so it answers the back press first while the cart holds foods.
    BackHandler(enabled = cart.isNotEmpty()) { confirmingDiscard = true }
    if (confirmingDiscard) {
        AlertDialog(onDismissRequest = { confirmingDiscard = false },
            title = { Text(pluralStringResource(R.plurals.forge_b_discard_items, cart.size, cart.size)) },
            text = { Text(stringResource(R.string.forge_b_discard_body)) },
            confirmButton = {
                TextButton(onClick = { confirmingDiscard = false; cart.clear(); onBack() }) {
                    Text(stringResource(R.string.forge_b_discard), color = ForgeTokens.Color.systemRed.resolve())
                }
            },
            dismissButton = { TextButton(onClick = { confirmingDiscard = false }) { Text(stringResource(R.string.forge_b_keep_adding)) } })
    }

    Box(Modifier.fillMaxSize()) {
    SettingsColumn {
        PageTitle(slot?.let { mealName(it.kind) } ?: stringResource(R.string.food_add), leave)
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                          placeholder = { Text(stringResource(R.string.food_search_hint)) })
        Row(horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
            AddAction(stringResource(R.string.food_scan), Icons.Rounded.QrCodeScanner, Modifier.weight(1f)) { scanning = true }
            AddAction(stringResource(R.string.food_calories), Icons.Rounded.Numbers, Modifier.weight(1f)) { quick = true }
            if (com.noop.ui.NoopPrefs.coachEnabled(context)) {
                AddAction(stringResource(R.string.food_describe), Icons.Rounded.TextSnippet, Modifier.weight(1f)) { describing = true }
            }
        }
        if (query.isBlank()) {
            FoodChatCard(onPaste = { blockText = it })
            FoodPotsCard(pots, onLog = { pot, servings ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        foodLogged(context, com.noop.core.CoreFoodBlock.logPortion(pot.id, servings, atEpoch, meal ?: slot?.mark))
                    }
                    if (cart.isEmpty()) onBack() else listRevision++
                }
            }, onRefill = { pot ->
                scope.launch { withContext(Dispatchers.IO) { com.noop.core.CoreFoodBlock.refill(pot.id) }; listRevision++ }
            }, onEdit = { editingPot = it }, onDelete = { pot ->
                scope.launch { withContext(Dispatchers.IO) { com.noop.core.CoreFoodBlock.deletePot(pot.id) }; listRevision++ }
            })
        }
        ForgeCard(Modifier.fillMaxWidth()) {
            if (query.isBlank()) {
                // Favourites first: kept meals, then starred foods, then building a new meal (owner, 2026-11-21).
                Text(stringResource(R.string.food_favourites), style = Forge.type.overline, color = Forge.colors.textSecondary)
                if (meals.isEmpty() && favourites.isEmpty()) {
                    Text(stringResource(R.string.food_favourites_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                }
                meals.forEach { kept ->
                    SavedMealRow(kept, onLog = {
                        scope.launch {
                            withContext(Dispatchers.IO) { foodLogged(context, com.noop.core.CoreFoodNotes.log(kept.id, atEpoch, slot)) }
                            if (cart.isEmpty()) onBack() else listRevision++
                        }
                    }, onEdit = { building = kept }, onRemove = {
                        scope.launch { withContext(Dispatchers.IO) { com.noop.core.CoreFoodNotes.delete(kept.id) }; listRevision++ }
                    })
                }
                val last = recents.associate { it.first.id to it.second }
                favourites.forEach { item ->
                    FoodPickRow(item, motifs[item.id], last[item.id], true, onPick = { portionFor = item }, onFavourite = { on ->
                        scope.launch { withContext(Dispatchers.IO) { CoreFood.setFavourite(item, on) }; listRevision++ }
                    }, onQuickAdd = { g -> cart.add(CoreFood.CartLine.quick(item, g, portionName)) })
                }
                TextButton(onClick = { buildingNew = true }) {
                    Icon(Icons.Rounded.Add, null, tint = Forge.colors.food)
                    Text(stringResource(R.string.food_build_meal), color = Forge.colors.food, style = Forge.type.headline)
                }
            }
        }
        if (query.isBlank()) {
            ForgeCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.food_recent), style = Forge.type.overline, color = Forge.colors.textSecondary)
                val favouriteIds = favourites.map { it.id }.toSet()
                val list = recents.filter { it.first.id !in favouriteIds }
                if (list.isEmpty()) Text(stringResource(R.string.food_recent_empty), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                list.forEach { (item, grams) ->
                    FoodPickRow(item, motifs[item.id], grams, false, onPick = { portionFor = item }, onFavourite = { on ->
                        scope.launch { withContext(Dispatchers.IO) { CoreFood.setFavourite(item, on) }; listRevision++ }
                    }, onQuickAdd = { g -> cart.add(CoreFood.CartLine.quick(item, g, portionName)) })
                }
            }
            if (mine.isNotEmpty()) {
                ForgeCard(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.food_mine), style = Forge.type.overline, color = Forge.colors.textSecondary)
                    mine.forEach { item ->
                        FoodPickRow(item, motifs[item.id], null, favourites.any { it.id == item.id }, onPick = { portionFor = item },
                            onFavourite = { on -> scope.launch { withContext(Dispatchers.IO) { CoreFood.setFavourite(item, on) }; listRevision++ } },
                            onQuickAdd = null)
                    }
                }
            }
        }
        // The hint is for someone who has not chosen a source yet, as on iOS; with one there is nothing to say here.
        if (query.isNotBlank() || prefs.mode == FoodDataPrefs.NONE) ForgeCard(Modifier.fillMaxWidth()) {
            if (query.isBlank()) {
                Text(stringResource(R.string.food_branded_hint), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            } else {
                if (results.isEmpty() && online.isEmpty()) Text(stringResource(R.string.food_nothing_found), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                val last = recents.associate { it.first.id to it.second }
                results.forEach { item ->
                    FoodPickRow(item, motifs[item.id], last[item.id], favourites.any { it.id == item.id }, onPick = { portionFor = item },
                        onFavourite = { on -> scope.launch { withContext(Dispatchers.IO) { CoreFood.setFavourite(item, on) }; listRevision++ } },
                        onQuickAdd = { g -> cart.add(CoreFood.CartLine.quick(item, g, portionName)) })
                }
                if (prefs.mode == FoodDataPrefs.ONLINE) {
                    Text(stringResource(R.string.food_off_name), style = Forge.type.overline, color = Forge.colors.textSecondary)
                    if (onlineFailed) Text(stringResource(R.string.food_online_failed), style = Forge.type.footnote, color = Forge.colors.textSecondary)
                    // Online results get the same one-tap plus as every other list, with the product's stated portion.
                    online.forEach { item ->
                        FoodPickRow(item, motifs[item.id], last[item.id], favourites.any { it.id == item.id },
                            onPick = { portionFor = item }, onFavourite = {},
                            onQuickAdd = { g -> cart.add(CoreFood.CartLine.quick(item, g, portionName)) })
                    }
                }
            }
        }
        // Room under the last card for the pinned cart.
        if (cart.isNotEmpty()) Spacer(Modifier.height(260.dp))
    }
        // The cart pinned to the bottom, as iOS's `FoodCartBar`: at the end of the long list a one-tap add left
        // no trace on screen (owner, 2026-11-22). Its lines scroll inside it when there are many.
        if (cart.isNotEmpty()) {
            // Solid, as the tab bar: a card follows Card transparency and let the list show through.
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                       .padding(horizontal = ForgeMetrics.screenPadding, vertical = ForgeMetrics.space2)
                       .widthIn(max = ForgeMetrics.maxContentWidth)
                       .shadow(18.dp, RoundedCornerShape(24.dp))
                       .background(Forge.colors.surface, RoundedCornerShape(24.dp))
                       .padding(ForgeMetrics.cardPadding),
                   verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                Column(Modifier.heightIn(max = 132.dp).verticalScroll(rememberScrollState())) { cart.toList().forEach { line ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.food_item_grams, line.item.name, gramsText(line.grams)), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                        IconButton(onClick = { cart.remove(line) }) { Icon(Icons.Rounded.Close, stringResource(R.string.food_remove)) }
                    }
                } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { MealChooser(meal) { meal = it } }
                    TextButton(onClick = { naming = true }) {
                        Icon(Icons.Rounded.StarBorder, null, tint = Forge.colors.food)
                        Text(stringResource(R.string.food_keep), color = Forge.colors.food)
                    }
                }
                val kcal = cart.sumOf { it.item.scaled(it.grams)["energy_kcal"] ?: 0.0 }
                // The warning while logging (owner, 2026-11-21): only while losing weight, with the switch on.
                var warning by remember { mutableStateOf<Double?>(null) }
                LaunchedEffect(kcal, goalKcal, losing) {
                    warning = if (goalKcal != null && foodWarnOn(context)) withContext(Dispatchers.IO) {
                        com.noop.core.CoreFoodNotes.overWarning(dayKcal, kcal, goalKcal, losing)
                    } else null
                }
                warning?.let { total ->
                    Text(stringResource(R.string.food_over_warning, kcalText(total), kcalText(goalKcal)), style = Forge.type.footnote,
                         color = Forge.colors.effort)
                }
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            // The whole sequence runs in the core (`FoodCartLog`, as iOS `ForgeFoodModel.log`); missing
                            // vitamins and minerals only when the wearer chose that.
                            val coachOn = com.noop.ui.NoopPrefs.coachEnabled(context)
                            foodLogged(context, CoreFood.logCart(cart.toList(), atEpoch, meal, coach = coachOn,
                                fillGaps = coachOn && prefs.estimateMissing))
                        }
                        onBack()
                    }
                }, modifier = Modifier.fillMaxWidth().background(Forge.colors.accent, RoundedCornerShape(50))) {
                    Text(stringResource(R.string.food_add_cart, cart.size, kcalText(kcal)), style = Forge.type.headline, color = Forge.colors.onAccent)
                }
            }
        }
    }
}

@Composable
private fun AddAction(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.background(Forge.colors.inset, RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 64.dp).padding(ForgeMetrics.space2), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = Forge.colors.food)
        Text(title, style = Forge.type.footnote, color = Forge.colors.text)
    }
}

@Composable
internal fun FoodPortionDialog(product: CoreFood.Item, lastGrams: Double?, onDismiss: () -> Unit, onAdd: (CoreFood.CartLine) -> Unit) {
    // The product as it stands: a correction made here replaces it, and the amount keeps its own figure (iOS
    // `FoodPortionSheet`).
    var item by remember(product.id) { mutableStateOf(product) }
    var correcting by remember { mutableStateOf(false) }
    if (correcting) FoodProductEditPage(item, onDismiss = { correcting = false }, onSaved = { item = it; correcting = false })
    var text by remember { mutableStateOf(gramsText(lastGrams ?: item.servingG ?: 100.0)) }
    val grams = text.replace(',', '.').toDoubleOrNull() ?: 0.0
    // The same choices iOS offers, from the core: serving, last time, a can of a six-pack, half or the whole pack.
    // Read off the main thread: until then the amount stands alone, with the space of a row of choices under it.
    val portions by produceState<List<CoreFood.Portion>?>(null, item.id, lastGrams) {
        value = withContext(Dispatchers.IO) { CoreFood.portions(item, lastGrams) }
    }
    val unit = if (item.liquid) "ml" else "g"
    val choices = portions.orEmpty().map { p ->
        val amount = "${gramsText(p.amount)} $unit"
        val label = when (p.kind) {
            "serving" -> p.label?.let { stringResource(R.string.food_portion_one, it) } ?: stringResource(R.string.food_portion_one, amount)
            "lastTime" -> stringResource(R.string.food_portion_last_time, amount)
            "piece" -> stringResource(R.string.food_portion_piece, p.count ?: 1, amount)
            "halfPack" -> stringResource(R.string.food_portion_half_pack, amount)
            "wholePack" -> if ((p.count ?: 1) > 1 && item.packageAmount != null)
                stringResource(R.string.food_portion_whole_pack_of, p.count ?: 1, "${gramsText(item.packageAmount)} $unit")
                else stringResource(R.string.food_portion_whole_pack, amount)
            else -> amount
        }
        Triple(label, p.amount, p.kind in setOf("serving", "piece", "halfPack", "wholePack"))
    }
    val chips = choices.map { (label, value, _) -> label to value }
    val namedChips = choices.filter { it.third }.associate { (label, value, _) -> value to label }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(item.name) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
            OutlinedTextField(text, { text = it },
                              label = { Text(stringResource(if (item.liquid) R.string.food_millilitres else R.string.food_grams)) },
                              singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            if (portions == null) ForgeLinesLoading(1, Modifier.padding(vertical = 7.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
                chips.forEach { (label, value) ->
                    Text(label, style = Forge.type.footnote, color = Forge.colors.text,
                         modifier = Modifier.background(Forge.colors.inset, RoundedCornerShape(50)).clickable { text = gramsText(value) }
                             .padding(horizontal = 12.dp, vertical = 7.dp))
                }
            }
            val totals = item.scaled(grams)
            Text(stringResource(R.string.food_kcal_protein, kcalText(totals["energy_kcal"]), gramsText(totals["protein_g"]), stringResource(R.string.food_protein)),
                 style = Forge.type.body, color = Forge.colors.textSecondary)
            item.estimatedFrom?.let { from -> Text(
                if (from == "ai") stringResource(R.string.food_estimated_ai_note, item.estimatedCount)
                else stringResource(R.string.food_estimated_note, item.estimatedCount, from),
                style = Forge.type.caption, color = Forge.colors.textSecondary) }
            FoodCorrectRow(stringResource(R.string.food_fix_title), foodEnergyWarning(item)) { correcting = true }
            Text(foodSourceNote(item), style = Forge.type.caption, color = Forge.colors.textTertiary)
        }
    }, confirmButton = {
        TextButton(enabled = grams > 0 && grams <= 10_000, onClick = {
            // A named choice keeps its name; a drink typed in by hand keeps its millilitres.
            val label = namedChips.entries.firstOrNull { abs(it.key - grams) < 0.01 }?.value
                ?: if (item.liquid) "${gramsText(grams)} ml" else null
            onAdd(CoreFood.CartLine(item, grams, label))
        }) { Text(stringResource(R.string.food_add)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.food_cancel)) } })
}

@Composable
private fun FoodQuickDialog(onDismiss: () -> Unit, failed: Boolean = false,
                            onSave: (String, Double, Double?, Double?, Double?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var kcal by remember { mutableStateOf("") }
    var protein by remember { mutableStateOf("") }
    var carbs by remember { mutableStateOf("") }
    var fat by remember { mutableStateOf("") }
    fun num(s: String) = s.replace(',', '.').toDoubleOrNull()
    val defaultName = stringResource(R.string.food_quick_entry)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.food_calories)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2)) {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.food_what_was_it)) }, singleLine = true)
            OutlinedTextField(kcal, { kcal = it }, label = { Text("kcal") }, singleLine = true,
                              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(protein, { protein = it }, label = { Text(stringResource(R.string.food_protein_g)) }, singleLine = true,
                              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(carbs, { carbs = it }, label = { Text(stringResource(R.string.food_carbs_g)) }, singleLine = true,
                              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(fat, { fat = it }, label = { Text(stringResource(R.string.food_fat_g)) }, singleLine = true,
                              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            if (failed) Text(stringResource(R.string.forge_b_quick_not_saved), style = Forge.type.footnote,
                             color = ForgeTokens.Color.systemRed.resolve())
        }
    }, confirmButton = {
        TextButton(enabled = (num(kcal) ?: -1.0) in 0.0..19_999.0, onClick = {
            onSave(name.ifBlank { defaultName }, num(kcal) ?: 0.0, num(protein), num(carbs), num(fat))
        }) { Text(stringResource(R.string.food_save)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.food_cancel)) } })
}

@Composable
private fun FoodDescribeDialog(readsPhotos: Boolean, onDismiss: () -> Unit, onAdd: (List<CoreFood.CartLine>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf<List<CoreFood.CartLine>>(emptyList()) }
    var unmatched by remember { mutableStateOf<List<String>>(emptyList()) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { photo = withContext(Dispatchers.IO) { foodPhotoBase64(context, uri) } }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.food_describe_title)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(ForgeMetrics.space2), modifier = Modifier.verticalScrollIfNeeded()) {
            OutlinedTextField(text, { text = it }, placeholder = { Text(stringResource(R.string.food_describe_hint)) })
            if (readsPhotos) {
                TextButton(onClick = { picker.launch(androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text(stringResource(if (photo == null) R.string.food_add_photo else R.string.food_photo_added))
                }
            }
            TextButton(enabled = !working && (text.isNotBlank() || photo != null), onClick = {
                working = true; failed = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) { CoreFood.coachCart(text, photo) }
                    working = false
                    if (result == null) failed = true else { lines = result.first; unmatched = result.second }
                }
            }) { Text(stringResource(if (working) R.string.food_working else R.string.food_find_foods)) }
            Text(stringResource(R.string.food_describe_note), style = Forge.type.caption, color = Forge.colors.textSecondary)
            if (failed) Text(stringResource(R.string.food_coach_failed), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            lines.forEach { line ->
                Text(stringResource(R.string.food_item_grams_kcal, line.item.name, gramsText(line.grams), kcalText(line.item.scaled(line.grams)["energy_kcal"])),
                     style = Forge.type.body, color = Forge.colors.text)
            }
            if (unmatched.isNotEmpty()) Text(stringResource(R.string.food_not_found_list, unmatched.joinToString(", ")),
                                             style = Forge.type.footnote, color = Forge.colors.textSecondary)
        }
    }, confirmButton = {
        TextButton(enabled = lines.isNotEmpty(), onClick = { onAdd(lines) }) { Text(stringResource(R.string.food_add)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.food_cancel)) } })
}

private fun Modifier.verticalScrollIfNeeded(): Modifier = this

/** A picked photo as base64 JPEG, longest side 1,280 px, for the coach's provider. */
internal fun foodPhotoBase64(context: android.content.Context, uri: android.net.Uri): String? = runCatching {
    val source = context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } ?: return null
    val scale = min(1.0, 1_280.0 / max(source.width, source.height))
    val bitmap = android.graphics.Bitmap.createScaledBitmap(source, (source.width * scale).toInt(), (source.height * scale).toInt(), true)
    val out = java.io.ByteArrayOutputStream()
    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, out)
    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
}.getOrNull()

// MARK: - Product data

/** The wearer's product-data choice, under the same keys as iOS `FoodProductDataPrefs`. */
internal class FoodDataPrefs(context: android.content.Context) {
    private val prefs = com.noop.ui.NoopPrefs.of(context)
    var mode: String
        get() = prefs.getString("food.productData.mode", NONE) ?: NONE
        set(value) { prefs.edit().putString("food.productData.mode", value).apply() }
    var countries: List<String>
        get() = (prefs.getString("food.productData.countries", "") ?: "").split(',').filter { it.isNotBlank() }
            .ifEmpty { listOf(countryTag(Locale.getDefault().country) ?: "germany") }
        set(value) { prefs.edit().putString("food.productData.countries", value.sorted().joinToString(",")).apply() }
    var unknownBarcodesOnline: Boolean
        get() = prefs.getBoolean("food.productData.unknownBarcodesOnline", false)
        set(value) { prefs.edit().putBoolean("food.productData.unknownBarcodesOnline", value).apply() }
    var estimateMissing: Boolean
        get() = prefs.getBoolean("food.estimateMissing", false)
        set(value) { prefs.edit().putBoolean("food.estimateMissing", value).apply() }
    var writeHealth: Boolean
        get() = prefs.getBoolean(FoodHealthConnect.PREF_WRITE, true)
        set(value) { prefs.edit().putBoolean(FoodHealthConnect.PREF_WRITE, value).apply() }

    companion object {
        const val NONE = "none"; const val ONLINE = "online"; const val PACKS = "packs"
        /** Region -> Open Food Facts tag for the common countries (the full table is `FoodCountries` in the core). */
        private val commonTags = mapOf(
            "DE" to "germany", "AT" to "austria", "CH" to "switzerland", "FR" to "france", "IT" to "italy", "ES" to "spain",
            "NL" to "netherlands", "BE" to "belgium", "GB" to "united-kingdom", "US" to "united-states", "PL" to "poland",
            "PT" to "portugal", "RU" to "russia", "CN" to "china")
        fun countryTag(region: String): String? = commonTags[region.uppercase()]

        /** The countries to choose from when no pack manifest was read: every common country and the wearer's own. A
         *  fixed list of six left a Spanish wearer, whose own default is Spain, unable to pick Spain back (2026-12-02). */
        fun offlineChoices(): List<String> =
            (commonTags.values + listOfNotNull(countryTag(Locale.getDefault().country))).distinct()
        fun countryName(tag: String): String {
            val region = mapOf("germany" to "DE", "austria" to "AT", "switzerland" to "CH", "france" to "FR", "italy" to "IT",
                "spain" to "ES", "netherlands" to "NL", "belgium" to "BE", "united-kingdom" to "GB", "united-states" to "US",
                "poland" to "PL", "portugal" to "PT", "russia" to "RU", "china" to "CN")[tag]
            return region?.let { Locale("", it).getDisplayCountry(Locale.getDefault()) }
                ?: tag.split('-').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        }
    }
}

/** One pack the release offers (`manifest.json` from `Tools/build_food_packs.py`). */
private data class OfferedPack(val country: String, val rows: Int, val file: String, val bytes: Long, val sha256: String)

private const val PACKS_BASE = "https://github.com/DX23876/noop_forge/releases/download/food-packs/"

internal suspend fun foodLogged(context: android.content.Context, entries: List<CoreFood.Entry>) {
    if (entries.isEmpty()) return
    withContext(Dispatchers.IO) { FastingStartWorker.refresh(context) }
    FoodHealthConnect.wrote(context, entries)
}

@Composable
private fun FastingSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<CoreFasting.Automation?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(context) { settings = withContext(Dispatchers.IO) { CoreFasting.automation(context) } }
    val current = settings
    val ready = current != null
    fun save(change: (CoreFasting.Automation) -> CoreFasting.Automation) {
        val previous = settings ?: return
        val next = change(previous)
        if (next == previous) return
        settings = next
        if (saving) return
        saving = true
        scope.launch {
            try {
                var stored = previous
                while (true) {
                    val desired = settings ?: break
                    if (desired == stored) break
                    val saved = withContext(Dispatchers.IO) { CoreFasting.automation(context, desired) }
                    if (saved == null) {
                        settings = stored
                        break
                    }
                    stored = saved
                    if (settings == desired) settings = saved
                }
            } finally {
                saving = false
            }
            withContext(Dispatchers.IO) { FastingStartWorker.refresh(context) }
        }
    }
    ForgeTitledCard(stringResource(R.string.w23_fasting_timer), null) {
        val hours = current?.targetHours
        GoalStepper(stringResource(R.string.fast_target_length), if (hours != null) stringResource(R.string.w23_hours, hours) else "—",
            { save { it.copy(targetHours = (it.targetHours - 1).coerceAtLeast(1)) } }, { save { it.copy(targetHours = (it.targetHours + 1).coerceAtMost(24)) } }, enabled = ready)
        ForgeToggleRow(stringResource(R.string.fast_auto_end_at_target), null, current?.autoEnd == true, enabled = ready) { enabled ->
            save { it.copy(autoEnd = enabled) }
        }
        OngoingFastNotificationRow(controlsEnabled = ready)
        RowDivider()
        ForgeToggleRow(stringResource(R.string.fast_after_dinner), null, current?.afterDinner == true, enabled = ready) { enabled ->
            save { it.copy(afterDinner = enabled) }
        }
        if (current != null && current.afterDinner) {
            val delay = current.delayMinutes
            GoalStepper(stringResource(R.string.fast_start_delay), stringResource(R.string.forge_plan_minutes, delay),
                { save { it.copy(delayMinutes = (it.delayMinutes - 5).coerceAtLeast(0)) } }, { save { it.copy(delayMinutes = (it.delayMinutes + 5).coerceAtMost(720)) } })
        }
        ForgeToggleRow(stringResource(R.string.fast_before_bed), null, current?.beforeBed == true, enabled = ready) { enabled ->
            save { it.copy(beforeBed = enabled) }
        }
        if (current != null && current.beforeBed) {
            val lead = current.leadMinutes
            GoalStepper(stringResource(R.string.fast_bed_lead), stringResource(R.string.forge_plan_minutes, lead),
                { save { it.copy(leadMinutes = (it.leadMinutes - 15).coerceAtLeast(15)) } }, { save { it.copy(leadMinutes = (it.leadMinutes + 15).coerceAtMost(720)) } })
        }
        FastReminderRows(start = true, controlsEnabled = ready)
        RowDivider()
        ForgeToggleRow(stringResource(R.string.fast_end_food), null, current?.endWithFood == true, enabled = ready) { enabled ->
            save { it.copy(endWithFood = enabled) }
        }
        FastReminderRows(start = false, controlsEnabled = ready)
    }
}

@Composable
internal fun ForgeFoodDataPage(onBack: () -> Unit, onSetup: () -> Unit, showNotifications: Boolean = false) {
    val scroll = rememberScrollState()
    SettingsColumn(scroll) {
        PageTitle(stringResource(R.string.food_data_title), onBack)
        FoodGoalsCard()
        FastingSettings()
        FoodProductDataCards()
        FoodExtrasCards(scroll, showNotifications)
        ForgeTitledCard(null, null) { ForgeLinkRow(stringResource(R.string.food_setup_again), null, onClick = onSetup) }
        ForgeTitledCard(stringResource(R.string.food_sources), stringResource(R.string.food_sources_credits)) {}
    }
}

/** Where branded products come from, the countries and the packs: Food data and the first-visit setup share it. */
@Composable
internal fun FoodProductDataCards() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { FoodDataPrefs(context) }
    var mode by remember { mutableStateOf(prefs.mode) }
    var installed by remember { mutableStateOf<List<CoreFood.Pack>>(emptyList()) }
    var offered by remember { mutableStateOf<List<OfferedPack>?>(null) }
    var manifestFailed by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var countries by remember { mutableStateOf(prefs.countries) }
    var unknownOnline by remember { mutableStateOf(prefs.unknownBarcodesOnline) }
    val failedText = stringResource(R.string.food_download_failed)
    val spaceText = stringResource(R.string.food_no_space)

    LaunchedEffect(mode) {
        installed = withContext(Dispatchers.IO) { CoreFood.packs() }
        if (mode != FoodDataPrefs.NONE && offered == null) {
            offered = withContext(Dispatchers.IO) { fetchManifest() }
            manifestFailed = offered == null
        }
    }
    fun download(pack: OfferedPack) {
        downloading = pack.country; failure = null
        scope.launch {
            val error = withContext(Dispatchers.IO) { downloadPack(context, pack) }
            downloading = null
            failure = when (error) { null -> null; "notEnoughSpace" -> spaceText; else -> failedText }
            installed = withContext(Dispatchers.IO) { CoreFood.packs() }
        }
    }

    ForgeTitledCard(stringResource(R.string.food_branded), stringResource(when (mode) {
        FoodDataPrefs.ONLINE -> R.string.food_mode_online_note; FoodDataPrefs.PACKS -> R.string.food_mode_packs_note
        else -> R.string.food_mode_none_note })) {
        listOf(FoodDataPrefs.NONE to R.string.food_mode_none, FoodDataPrefs.ONLINE to R.string.food_mode_online,
               FoodDataPrefs.PACKS to R.string.food_mode_packs).forEach { (value, label) ->
            Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { mode = value; prefs.mode = value }
                .padding(vertical = ForgeMetrics.space2), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected = mode == value, onClick = { mode = value; prefs.mode = value })
                Text(stringResource(label), style = Forge.type.body, color = Forge.colors.text)
            }
        }
    }
    if (mode == FoodDataPrefs.ONLINE) {
        ForgeTitledCard(stringResource(R.string.food_countries), null) {
            (offered?.map { it.country } ?: FoodDataPrefs.offlineChoices())
                .sortedBy { FoodDataPrefs.countryName(it) }.forEach { tag ->
                    Row(Modifier.fillMaxWidth().clickable {
                        countries = if (tag in countries) countries - tag else if (countries.size < 3) countries + tag else countries
                        prefs.countries = countries
                    }.padding(vertical = ForgeMetrics.space2)) {
                        Text(FoodDataPrefs.countryName(tag), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                        if (tag in countries) Text("✓", color = Forge.colors.accent)
                    }
                }
        }
    }
    if (mode == FoodDataPrefs.PACKS) {
        ForgeTitledCard(stringResource(R.string.food_on_phone), if (installed.isEmpty()) stringResource(R.string.food_no_pack) else null) {
            installed.forEach { pack ->
                Row(Modifier.fillMaxWidth().padding(vertical = ForgeMetrics.space2), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(FoodDataPrefs.countryName(pack.country), style = Forge.type.body, color = Forge.colors.text)
                        Text(stringResource(R.string.food_products, NumberFormat.getIntegerInstance().format(pack.rows)),
                             style = Forge.type.footnote, color = Forge.colors.textSecondary)
                    }
                    offered?.firstOrNull { it.country == pack.country && it.sha256 != pack.sha256 }?.let { update ->
                        TextButton(enabled = downloading == null, onClick = { download(update) }) { Text(stringResource(R.string.food_update)) }
                    }
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { CoreFood.removePack(pack.country) }; installed = withContext(Dispatchers.IO) { CoreFood.packs() } } }) {
                        Text(stringResource(R.string.food_delete), color = Forge.colors.effort)
                    }
                }
            }
        }
        ForgeTitledCard(stringResource(R.string.food_download), stringResource(R.string.food_download_note)) {
            if (manifestFailed) Text(stringResource(R.string.food_manifest_failed), style = Forge.type.footnote, color = Forge.colors.textSecondary)
            offered.orEmpty().filter { o -> installed.none { it.country == o.country } }.forEach { pack ->
                ForgeLinkRow(FoodDataPrefs.countryName(pack.country),
                        stringResource(R.string.food_products, NumberFormat.getIntegerInstance().format(pack.rows)) +
                            " · " + android.text.format.Formatter.formatShortFileSize(context, pack.bytes),
                        busy = downloading == pack.country) { if (downloading == null) download(pack) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.food_unknown_online), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                Switch(unknownOnline, { unknownOnline = it; prefs.unknownBarcodesOnline = it })
            }
        }
    }
    failure?.let { Text(it, style = Forge.type.body, color = Forge.colors.effort) }
}

/** Apple Health's twin (Health Connect), filling missing nutrients and the Lab score, as Food data and the setup show them. */
@Composable
internal fun FoodExtrasCards(scroll: androidx.compose.foundation.ScrollState? = null, showNotifications: Boolean = false) {
    val context = LocalContext.current
    val prefs = remember { FoodDataPrefs(context) }
    var writeHealth by remember { mutableStateOf(prefs.writeHealth) }
    var estimateMissing by remember { mutableStateOf(prefs.estimateMissing) }
    val permissions = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.health.connect.client.PermissionController.createRequestPermissionResultContract()) { }
    if (com.noop.ui.NoopPrefs.coachEnabled(context)) {
        ForgeTitledCard(stringResource(R.string.food_estimate_title), stringResource(R.string.food_estimate_note)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.food_estimate_toggle), style = Forge.type.body, color = Forge.colors.text)
                    Text(stringResource(R.string.food_recommended), style = Forge.type.caption, color = Forge.colors.accent)
                }
                Switch(estimateMissing, { estimateMissing = it; prefs.estimateMissing = it })
            }
        }
    }
    var mealPictures by remember { mutableStateOf(com.noop.ui.NoopPrefs.of(context).getBoolean(MEAL_PICTURES, true)) }
    ForgeTitledCard(stringResource(R.string.food_meal_pictures), stringResource(R.string.food_meal_pictures_note)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.food_meal_pictures_show), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
            Switch(mealPictures, { mealPictures = it; com.noop.ui.NoopPrefs.of(context).edit().putBoolean(MEAL_PICTURES, it).apply() })
        }
    }
    ForgeTitledCard(stringResource(R.string.food_health_connect), stringResource(R.string.food_health_connect_note)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.food_write_health), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
            Switch(writeHealth, { writeHealth = it; prefs.writeHealth = it })
        }
        ForgeLinkRow(stringResource(R.string.food_allow_health), null) { permissions.launch(FoodHealthConnect.READ + FoodHealthConnect.WRITE) }
    }
    var warnOn by remember { mutableStateOf(foodWarnOn(context)) }
    val reminders: @Composable () -> Unit = {
        ForgeTitledCard(stringResource(if (scroll == null) R.string.food_reminders else R.string.nav_notifications),
                        stringResource(R.string.food_reminders_note)) {
            FoodReminderRows()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.food_warn_logging), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
                Switch(warnOn, { warnOn = it; com.noop.ui.NoopPrefs.of(context).edit().putBoolean("food.warn.enabled", it).apply() })
            }
        }
    }
    if (scroll == null) reminders() else SettingsShortcutTarget(scroll, showNotifications, reminders)
}

private fun fetchManifest(): List<OfferedPack>? = runCatching {
    val request = okhttp3.Request.Builder().url(PACKS_BASE + "manifest.json")
        .header("User-Agent", "NOOP-Forge/1 (offline-first health app; food search)").build()
    okhttp3.OkHttpClient().newCall(request).execute().use { response ->
        if (!response.isSuccessful) return null
        val json = org.json.JSONObject(response.body?.string() ?: return null)
        if (json.optInt("tableFormat") != 1) return emptyList()
        val packs = json.optJSONArray("packs") ?: return emptyList()
        (0 until packs.length()).mapNotNull { packs.optJSONObject(it) }.map {
            OfferedPack(it.optString("country"), it.optInt("rows"), it.optString("file"), it.optLong("bytes"), it.optString("sha256"))
        }.sortedByDescending { it.rows }
    }
}.getOrNull()

/** Downloads a pack to the cache and hands it to the core, which checks the hash before using it. */
private fun downloadPack(context: android.content.Context, pack: OfferedPack): String? {
    val target = java.io.File(context.cacheDir, "food-pack-${pack.country}.zip")
    return try {
        val request = okhttp3.Request.Builder().url(PACKS_BASE + pack.file)
            .header("User-Agent", "NOOP-Forge/1 (offline-first health app; food search)").build()
        okhttp3.OkHttpClient.Builder().readTimeout(120, java.util.concurrent.TimeUnit.SECONDS).build()
            .newCall(request).execute().use { response ->
                if (!response.isSuccessful) return "download"
                response.body?.byteStream()?.use { input -> target.outputStream().use { input.copyTo(it) } } ?: return "download"
            }
        CoreFood.installPack(target.absolutePath, pack.sha256)
    } catch (e: Exception) {
        "download"
    } finally {
        target.delete()
    }
}

/** The calorie goal (the energy plan's, or a fixed number) and its split, as iOS `FoodGoalsSection`, same keys.
 *  The fixed goal lives in the core (`CalorieGoal`, D2); the preference keeps only its backup echo. */
@Composable
private fun FoodGoalsCard() {
    val context = LocalContext.current
    // While a diet plan sets the calories and macros, these settings change nothing (`FoodGoalAuthority`), so the
    // card says where the goal comes from instead, as iOS's `FoodDataSettingsView` does.
    val planRaw = remember { com.noop.ui.NoopPrefs.of(context).getString(CoreDietPlan.KEY, null) }
    if (CoreDietPlan.Plan.parse(planRaw) != null) {
        ForgeTitledCard(stringResource(R.string.food_goals), stringResource(R.string.food_goals_from_plan)) {}
        return
    }
    val prefs = remember { com.noop.ui.NoopPrefs.of(context) }
    val scope = rememberCoroutineScope()
    var fixed by remember { mutableStateOf(0.0) }
    var protein by remember { mutableStateOf(prefs.getFloat("food.goal.proteinPercent", 25f).toDouble()) }
    var carbs by remember { mutableStateOf(prefs.getFloat("food.goal.carbsPercent", 45f).toDouble()) }
    var fat by remember { mutableStateOf(prefs.getFloat("food.goal.fatPercent", 30f).toDouble()) }
    LaunchedEffect(Unit) {
        val legacy = prefs.getFloat("food.goal.kcal", 0f).toDouble().takeIf { it > 0 }
        fixed = withContext(Dispatchers.IO) { CoreFood.calorieGoal(legacy) } ?: 0.0
    }
    fun save() {
        val kcal = fixed
        // The preference is only the backup's echo (settings.json still carries the goal for older apps).
        prefs.edit().putFloat("food.goal.kcal", kcal.toFloat()).putFloat("food.goal.proteinPercent", protein.toFloat())
            .putFloat("food.goal.carbsPercent", carbs.toFloat()).putFloat("food.goal.fatPercent", fat.toFloat()).apply()
        scope.launch(Dispatchers.IO) { CoreFood.setCalorieGoal(kcal) }
    }
    val total = (protein + carbs + fat).roundToInt()
    ForgeTitledCard(stringResource(R.string.food_goals), stringResource(if (fixed > 0) R.string.food_goal_fixed_note else R.string.food_goal_plan_note) +
        if (total != 100) " " + stringResource(R.string.food_goal_scaled, total) else "") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.food_goal_fixed), style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
            Switch(fixed > 0, { on -> fixed = if (on) maxOf(fixed, 2_000.0) else 0.0; save() })
        }
        if (fixed > 0) GoalStepper(stringResource(R.string.food_goal_kcal), "${kcalText(fixed)} kcal",
                                   { fixed = maxOf(1_200.0, fixed - 50); save() }, { fixed = minOf(6_000.0, fixed + 50); save() })
        GoalStepper(stringResource(R.string.food_protein), "${protein.roundToInt()} %", { protein = maxOf(10.0, protein - 5); save() }, { protein = minOf(40.0, protein + 5); save() })
        GoalStepper(stringResource(R.string.food_carbs), "${carbs.roundToInt()} %", { carbs = maxOf(20.0, carbs - 5); save() }, { carbs = minOf(65.0, carbs + 5); save() })
        GoalStepper(stringResource(R.string.food_fat), "${fat.roundToInt()} %", { fat = maxOf(15.0, fat - 5); save() }, { fat = minOf(45.0, fat + 5); save() })
    }
}

@Composable
internal fun GoalStepper(title: String, value: String, minus: () -> Unit, plus: () -> Unit, enabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Forge.type.body, color = Forge.colors.text, modifier = Modifier.weight(1f))
        TextButton(onClick = minus, enabled = enabled) { Text("−", style = Forge.type.headline, color = if (enabled) Forge.colors.accent else Forge.colors.textSecondary) }
        Text(value, style = Forge.type.bodyNumber, color = Forge.colors.text)
        TextButton(onClick = plus, enabled = enabled) { Text("+", style = Forge.type.headline, color = if (enabled) Forge.colors.accent else Forge.colors.textSecondary) }
    }
}

/** The fixed add button's height; the page keeps this much room, and its gaps, under its last row. */
private val FOOD_ADD_BUTTON_HEIGHT = 48.dp

/** Adding, right under the plate it fills, as iOS's `addButton`: in reach without scrolling to the meals. */
@Composable
private fun FoodAddButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    // Nutrition's sand, as iOS (owner, 2026-11-28: the app's blue read as foreign on the page).
    val fill = Forge.colors.nutritionAccent
    val ink = Forge.colors.onNutritionAccent
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = ForgeMetrics.space2), contentAlignment = Alignment.Center) {
        Row(Modifier.shadow(12.dp, CircleShape).heightIn(min = FOOD_ADD_BUTTON_HEIGHT).clip(CircleShape).background(fill)
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Add, null, tint = ink, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.food_add), style = Forge.type.headline, color = ink)
        }
    }
}
