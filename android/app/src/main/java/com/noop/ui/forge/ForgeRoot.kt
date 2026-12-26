package com.noop.ui.forge

import androidx.compose.foundation.layout.padding
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.noop.ui.AppViewModel
import kotlinx.coroutines.launch

/**
 * Fork (DX23876), Android plan E-3: the Forge app, shown by `NoopRoot` after the terms and onboarding gates with
 * the app's view model. The classic screens and their `forge_ui` launch switch were removed on 2026-12-09.
 */
object ForgeUi {
    /** Starts the app afresh, so a restored store is what it opens with. */
    fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Runtime.getRuntime().exit(0)
    }
}

@Composable
fun ForgeRoot(viewModel: AppViewModel) {
    val context = LocalContext.current
    remember { ForgeBackground.load(context) }
    // ForgeDesign.load runs in MainActivity before the theme, so the theme's first colours are the stored profile's.
    // A dashboard style this build dropped hands its arrangement to the style it resolves to, once.
    remember { DashboardStylePrefs.migrateRetiredStyle(context) }
    // The workout list Today's timeline, its latest-workout card, the dashboards and Training's count read: the view
    // model filled it only when the Workouts page, Insights or Data Sources opened, so those stayed empty until then.
    // Loaded at start and again after each analysis pass, when a synced workout can have arrived.
    val coreRevision by com.noop.core.CoreShadow.dataRevision.collectAsState()
    androidx.compose.runtime.LaunchedEffect(coreRevision) { viewModel.loadWorkouts() }
    // The tabs' kept figures belong to the strap they were read for: another strap starts from nothing, as a cold start.
    com.noop.ui.KeepScreenOnWhileSyncing(viewModel)
    val strap by viewModel.activeStrapIdFlow.collectAsState()
    remember(strap) { ForgeTabCache.belongTo(strap) }
    // Settings and pairing open over the tabs in the same window (`ForgeOverlayHost`).
    var moreOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var settingsOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var settingsTab by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf<ForgeTab?>(null)
    }
    // The coach sheet (owner, 2026-11-21): the new design's coach lives in each page's header, not in a tab.
    var coachOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    // The page a tapped notification opened over the tabs (`NotificationOpen`): one of More's pages, or "cycle",
    // "jetLag" and "reports", which stand on no list of More.
    val tapped = rememberMoreNavigator()
    var tappedPage by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    // A tab asked for by a page drawn over the shell (search, a tapped page, "You", the coach). The shell hands its own
    // switch only to the tabs inside it, so up here `LocalForgeTabSelect` did nothing: a routine started from the search
    // began and left the reader on the search.
    var askedTab by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<ForgeTab?>(null) }
    val coachScope = androidx.compose.runtime.rememberCoroutineScope()
    val openCoach: ((CoachPage?) -> Unit)? =
        if (ForgeDesign.preview && com.noop.ui.BottomBarStyleStore.coachEnabled) { page ->
            if (page != null) {
                val suggestions = coachPageSuggestions(context, page.kind)
                coachScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.noop.core.CoreCoach.page(page.kind, page.day, suggestions) }
            }
            // The tour's coach step (`HelpTour`) is done once the coach has been opened.
            coachScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.noop.core.CoreHelpTour.mark("coach", true) }
            coachOpen = true
        } else null
    ForgeOverlayHost {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalForgeOpenMore provides (if (ForgeDesign.preview) ({ moreOpen = true }) else null),
            LocalForgeOpenCoach provides openCoach,
            // The tabs lie under the More page while it is open.
            LocalForgeCovered provides (LocalForgeCovered.current || (moreOpen && ForgeDesign.preview))) {
        ForgeShell { tab, padding, width ->
            val asked = askedTab
            val switchTab = LocalForgeTabSelect.current
            androidx.compose.runtime.LaunchedEffect(asked) {
                if (asked == null) return@LaunchedEffect
                switchTab(asked)
                askedTab = null
            }
            // A weight widget's tap: Today pushes the weight page, so the shell moves there first.
            val openWeight by com.noop.widget.WeightNavigation.open.collectAsState()
            val selectTab = LocalForgeTabSelect.current
            androidx.compose.runtime.LaunchedEffect(openWeight, tab) {
                if (openWeight && tab != ForgeTab.Today) selectTab(ForgeTab.Today)
            }
            // A widget ring's tap (`ScoreNavigation`): Today's hero opens that score, so the shell moves there first.
            val openScore by com.noop.widget.ScoreNavigation.open.collectAsState()
            androidx.compose.runtime.LaunchedEffect(openScore, tab) {
                if (openScore != null && tab != ForgeTab.Today) selectTab(ForgeTab.Today)
            }
            // The Wind-down shortcut can be opened over Sleep itself or over another tab.
            val windDown = SleepArrival.windDown
            androidx.compose.runtime.LaunchedEffect(windDown) {
                if (!windDown) return@LaunchedEffect
                moreOpen = false
                settingsOpen = false
                coachOpen = false
                selectTab(ForgeTab.Sleep)
            }
            // Notification taps open destinations through Today. Close covering screens first.
            val openJournal by com.noop.notif.JournalNavigation.open.collectAsState()
            val openBreathe by com.noop.notif.StressCheckInNotifier.openBreathe.collectAsState()
            androidx.compose.runtime.LaunchedEffect(openJournal, openBreathe, tab) {
                if (!openJournal && !openBreathe) return@LaunchedEffect
                moreOpen = false
                settingsOpen = false
                coachOpen = false
                if (tab != ForgeTab.Today) selectTab(ForgeTab.Today)
            }
            // A help topic's "Show me" (guide page, coach, tips): what covers Today closes and Today opens the place.
            val helpTarget = ForgeHelpRequest.target
            androidx.compose.runtime.LaunchedEffect(helpTarget) {
                if (helpTarget == null) return@LaunchedEffect
                moreOpen = false
                settingsOpen = false
                coachOpen = false
                if (tab != ForgeTab.Today) selectTab(ForgeTab.Today)
            }
            // A tapped notification: the core names its page, what covers the tabs closes and the page opens. The tap
            // is cleared last, because clearing it ends this effect.
            val tap by com.noop.notif.NotificationOpen.pending.collectAsState()
            androidx.compose.runtime.LaunchedEffect(tap) {
                val asked = tap ?: return@LaunchedEffect
                val route = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val store = com.noop.ui.UpdateStore.from(context)
                        val found = com.noop.core.CoreMessages.route(store.inboxJson(), asked, com.noop.core.CoreMessages.letterMode(context))
                        val id = asked.messageId
                        if (found?.inList == true && id != null) {
                            store.markMessageRead(id)
                            // The chat is set up before the coach opens, so its first line is already there.
                            if (found.page == "coach" && found.coach && openCoach != null) com.noop.core.CoreCoach.openMessage(id)
                        }
                        found
                    }.getOrNull()
                }
                moreOpen = false
                settingsOpen = false
                coachOpen = false
                tappedPage = null
                while (tapped.stack.isNotEmpty()) tapped.pop()
                when (route?.page) {
                    "updates", "devices", "backupSync", "goals", "trends" -> ForgeHelpRequest.target = route.page
                    "helpTopic" -> ForgeHelpRequest.target = route.helpTarget ?: "updates"
                    "letter" -> if (route.inList) MomentumRequest.pending.value = MomentumRequest.LETTER + asked.messageId
                                else ForgeHelpRequest.target = "updates"
                    // With the coach off its message still stands in the list.
                    "coach" -> if (openCoach != null) coachOpen = true else ForgeHelpRequest.target = "updates"
                    "sleep" -> selectTab(ForgeTab.Sleep)
                    "windDown" -> SleepArrival.requestWindDown()
                    "training" -> selectTab(ForgeTab.Training)
                    "food" -> if (ForgeDesign.preview) selectTab(ForgeTab.Nutrition) else tapped.push(MoreRoute.Dest(MoreDest.Food))
                    "journal" -> com.noop.notif.JournalNavigation.open.value = true
                    "breathe" -> com.noop.notif.StressCheckInNotifier.openBreathe.value = true
                    "alarms" -> tapped.push(MoreRoute.Dest(MoreDest.Alarms))
                    "weight" -> tapped.push(MoreRoute.Dest(MoreDest.Weight))
                    "trainingLoad" -> tapped.push(MoreRoute.Dest(MoreDest.TrainingLoad))
                    "workouts" -> tapped.push(MoreRoute.Dest(MoreDest.Workouts))
                    "cycle", "jetLag", "reports" -> tappedPage = route.page
                    else -> selectTab(ForgeTab.Today)
                }
                com.noop.notif.NotificationOpen.pending.value = null
            }
            // Every other widget's tap: its page over the tabs, or its tab (`WidgetPage`).
            ForgeWidgetPageHost(viewModel, close = { moreOpen = false; settingsOpen = false; coachOpen = false; tappedPage = null
                                                              while (tapped.stack.isNotEmpty()) tapped.pop() },
                                onOpenSettings = { settingsOpen = true }, onOpenCoach = openCoach?.let { open -> { open(null) } })
            ForgeDemoStart.SelectTab()
            androidx.compose.runtime.CompositionLocalProvider(
                LocalForgeOpenSettings provides (if (ForgeDesign.preview) ({
                    settingsTab = tab
                    settingsOpen = true
                }) else null),
            ) {
                when (tab) {
                    // The four tabs a connected source feeds carry the pull gesture (`ForgePullToRefresh`),
                    // wrapped here rather than inside each screen so one place decides which tabs offer it
                    // and no screen can quietly stop offering it.
                    ForgeTab.Today -> ForgePullToRefresh(viewModel) { ForgeTodayScreen(padding, width, viewModel) }
                    ForgeTab.Trends -> ForgeTrendsScreen(padding, width, viewModel)
                    ForgeTab.Health -> ForgePullToRefresh(viewModel) { ForgeHealthTab(padding, width, viewModel) }
                    ForgeTab.Training -> ForgePullToRefresh(viewModel) { ForgeTrainingScreen(padding, viewModel) }
                    ForgeTab.Sleep -> ForgePullToRefresh(viewModel) { ForgeSleepScreen(padding, width, viewModel) }
                    ForgeTab.More -> ForgeMoreScreen(padding, viewModel)
                    // The food log in its own tab (owner, 2026-11-21); leaving it returns to Today, as the coach's tab.
                    ForgeTab.Nutrition -> {
                        val select = LocalForgeTabSelect.current
                        androidx.activity.compose.BackHandler { select(ForgeTab.Today) }
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(padding)) {
                            ForgeFoodPage(onBack = { select(ForgeTab.Today) }, asTab = true, viewModel = viewModel)
                        }
                    }
                    // No bar shows the coach as a tab any more (owner, 2026-11-21); selecting it opens the coach sheet.
                    ForgeTab.Coach -> Unit
                }
            }
        }
        }
        // Everything from here on lies over the shell: a tab asked for there closes what covers the tabs and moves there.
        androidx.compose.runtime.CompositionLocalProvider(LocalForgeTabSelect provides { t ->
            moreOpen = false
            settingsOpen = false
            coachOpen = false
            tappedPage = null
            while (tapped.stack.isNotEmpty()) tapped.pop()
            askedTab = t
        }) {
        // Debug builds only: the start route a screenshot comparison asks for (`ForgeDemoStart`).
        ForgeDemoStart.Host(viewModel, onOpenSettings = { settingsTab = null; settingsOpen = true })
        androidx.compose.animation.AnimatedVisibility(moreOpen && ForgeDesign.preview,
            enter = androidx.compose.animation.slideInHorizontally { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutHorizontally { it } + androidx.compose.animation.fadeOut()) {
            ForgeMoreOverlay(viewModel, onDismiss = { moreOpen = false })
        }
        // The profile photo opens the You page, as on iOS; Settings is its quiet row at the foot.
        if (settingsOpen && ForgeDesign.preview) {
            ForgeYouPage(viewModel, settingsTab, onClose = { settingsOpen = false },
                         onSearch = { settingsOpen = false; ForgeDesign.focusSearch = true; moreOpen = true })
        }
        // In the new design the coach sits in each main page's header and opens as a sheet, as on iOS; the floating
        // button is for the shipped tabs.
        if (coachOpen && openCoach != null) ForgeCoachSheet(viewModel, onDismiss = { coachOpen = false })
        if (!ForgeDesign.preview) ForgeCoachButton(viewModel)
        MoreOverlay(tapped, viewModel, onOpenSettings = { settingsOpen = true })
        ForgeJetLagOverlay(tappedPage == "jetLag") { tappedPage = null }
        when (tappedPage) {
            "cycle" -> ForgeCycleOverlay(viewModel, onDismiss = { tappedPage = null })
            "reports" -> ForgeOverlayPage(onDismiss = { tappedPage = null }) {
                ForgeSettings(viewModel, onClose = { tappedPage = null }, initialPage = ForgeSettingsPage.Roadmap)
            }
        }
        // The summary of a recording that was just saved, wherever it was ended (iOS `WorkoutCompletionView`).
        val finished by viewModel.finishedWorkout.collectAsState()
        finished?.let { start ->
            ForgeOverlayPage(onDismiss = viewModel::finishedWorkoutShown) {
                ForgeSceneBackdrop(ForgeBackdrop.Canvas) {
                    ForgeTrainingSessionDetailPage(com.noop.core.CoreTrainingSession.startingAt(start),
                                                   onClose = viewModel::finishedWorkoutShown)
                }
            }
        }
        // "How was yesterday?" opens as a sheet from the inbox row, as on iOS.
        ForgeYesterdayCheckHost()
        // Food text shared from a chat app (ACTION_SEND): its preview over the app, as iOS's "Log Food from Text".
        FoodBlockShareHost()
        // Yesterday's journal page on the first opening of the morning, as iOS's shell does.
        ForgeMorningJournalHost(paused = coachOpen, onOpenCoach = { coachOpen = true })
        }
    }
}

/**
 * Yesterday's journal page over the app on the first opening of the morning (journal plan 2026-12-07): checked on
 * every resume, `JournalMorning.due` says yes once a morning, between four and noon, while the wearer leaves the
 * switch on. iOS opens the same sheet from its shell (`RootTabView`); the classic Android shell did until it went.
 * A debug launch aimed at a tab or route (the screen captures) is left alone.
 */
@Composable
private fun ForgeMorningJournalHost(paused: Boolean, onOpenCoach: () -> Unit) {
    val context = LocalContext.current
    var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    // A letter from the coach that opens by itself once (`popup` mode), after the morning page, as iOS `RootTabView`.
    var letterId by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val pausedNow by androidx.compose.runtime.rememberUpdatedState(paused)
    androidx.compose.runtime.DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && !open && letterId == null && !pausedNow &&
                // Someone who tapped a notification wants its page; what opens by itself waits for the next time.
                !com.noop.notif.NotificationOpen.openedJustNow() && !ForgeDemoStart.requested(context)) {
                scope.launch {
                    val due = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { com.noop.ui.JournalMorning.due(context.applicationContext) }.getOrDefault(false)
                    }
                    if (due) { open = true; return@launch }
                    val store = com.noop.ui.UpdateStore.from(context)
                    val letter = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        // The mode as the picker stored it (it lives with the app's preferences, not the inbox's).
                        runCatching { store.popupLetter(com.noop.core.CoreMessages.letterMode(context)) }.getOrNull()
                    }
                    if (letter != null) { store.markMessageRead(letter); letterId = letter }
                }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // The morning talk's way on (plan "lebendig"): yesterday's journal page, or today's letter, which no longer opens
    // by itself.
    val request by MomentumRequest.pending
    androidx.compose.runtime.LaunchedEffect(request) {
        request?.takeIf { it.startsWith(MomentumRequest.LETTER) }?.let { open = false; letterId = it.removePrefix(MomentumRequest.LETTER) }
        when (request) {
            "journalYesterday" -> open = true
            "morningLetter" -> {
                val store = com.noop.ui.UpdateStore.from(context)
                val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.noop.core.CoreMessages.morningLetter(store.inboxJson()) }.getOrNull()
                }
                if (id != null) { store.markMessageRead(id); letterId = id }
            }
        }
        if (request != null) MomentumRequest.pending.value = null
    }
    if (open) com.noop.ui.JournalMorningSheet(onDismiss = { open = false })
    letterId?.let { id ->
        com.noop.ui.CoachLetterDialog(com.noop.ui.UpdateStore.from(context), id,
                                      onTalk = onOpenCoach, onDismiss = { letterId = null })
    }
}
