package com.noop.ui.forge

import com.noop.R
import com.noop.ui.NotifApp
import com.noop.ui.filterNotificationApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Settings › Strap Actions and Notifications (Android parity, package 3). The rules behind the heart-rate ceiling and
 * the Training Load alert are the shared core's and are tested there (`CoreAlertsTests`); here the pages are the Forge
 * pages, with the screens they open one level down,.
 */
class ForgeSettingsAlertsTest {

    @Test
    fun strapActionsAndNotificationsAreForgePagesNotHostedClassicScreens() {
        assertFalse(ForgeSettingsPage.StrapActions.hosted)
        assertFalse(ForgeSettingsPage.Notifications.hosted)
        assertFalse(ForgeSettingsPage.WristAlerts.hosted)
        assertFalse(ForgeSettingsPage.QuietHours.hosted)
    }

    @Test
    fun setCompletionSearchOpensTraining() {
        val entry = matchingSettingsEntries("complete a set") { "" }.single()
        assertEquals(ForgeSettingsPage.Training, entry.page)
        assertEquals(R.string.forge_tap_setting, entry.titleRes)
        assertTrue(matchingSettingsEntries("double-tap") { "" }.any { it.page == ForgeSettingsPage.StrapActions })
    }

    @Test
    fun searchSeparatesPhoneNotificationsFromWristControls() {
        fun destination(title: Int) = SETTINGS_SEARCH_ENTRIES.single { it.titleRes == title }.page
        assertEquals(ForgeSettingsPage.Notifications, destination(R.string.nav_notifications))
        assertEquals(ForgeSettingsPage.Notifications, destination(R.string.notif_stress_check_ins))
        assertEquals(ForgeSettingsPage.WristAlerts, destination(R.string.fsp3_wrist_apps))
        assertEquals(ForgeSettingsPage.Training, destination(R.string.training_wrist_alerts))
        for (query in listOf("interval timer", "live session cues", "workout start")) {
            assertTrue(matchingSettingsEntries(query) { "" }.any {
                it.page == ForgeSettingsPage.Training && it.titleRes == R.string.training_wrist_alerts
            })
        }
        assertEquals(ForgeSettingsPage.WristAlerts, destination(R.string.nav_health))
    }

    @Test
    fun trainingShortcutsAndSearchOpenTraining() {
        assertEquals(ForgeSettingsPage.Training, NotificationTarget.TargetZone.page)
        assertEquals(ForgeSettingsPage.Training, NotificationTarget.Training.page)
        val entry = matchingSettingsEntries("target zone") { "" }.single()
        assertEquals(ForgeSettingsPage.Training, entry.page)
        assertEquals(R.string.target_zone_wrist_alerts, entry.titleRes)
    }

    @Test
    fun reminderSearchMatchesFeatureDestinations() {
        for ((query, page) in mapOf(
            "session rating" to ForgeSettingsPage.Training,
            "daily weigh-in" to ForgeSettingsPage.Notifications,
            "weekly measurement" to ForgeSettingsPage.Notifications,
            "journal reminder" to ForgeSettingsPage.Notifications,
            "ask about yesterday" to ForgeSettingsPage.Notifications,
            "goal notifications" to ForgeSettingsPage.Goals,
        )) {
            assertEquals(query, page, matchingSettingsEntries(query) { "" }.single().page)
        }
    }

    @Test
    fun windDownShortcutDoesNotTriggerOrConsumeAddSleep() {
        SleepArrival.requestWindDown()
        try {
            assertFalse(SleepArrival.consume())
            assertTrue(SleepArrival.windDown)
            SleepArrival.requestAdd()
            SleepArrival.finishWindDown()
            assertFalse(SleepArrival.windDown)
            assertTrue(SleepArrival.consume())
        } finally {
            SleepArrival.finishWindDown()
            SleepArrival.consume()
        }
    }

    @Test
    fun sleepAndNutritionSettingsAreSearchable() {
        for ((query, page) in mapOf("nap detection" to ForgeSettingsPage.Sleep, "smart alarm" to ForgeSettingsPage.Sleep,
                                    "food data" to ForgeSettingsPage.Nutrition, "plan your diet" to ForgeSettingsPage.Nutrition)) {
            assertEquals(query, page, matchingSettingsEntries(query) { "" }.single().page)
        }
    }

    @Test
    fun quietHoursHasItsOwnMenuAndSearchResults() {
        val pages = HUB_GROUPS.single { it.first == R.string.forge_settings_group_notifications_alerts }.second
        assertEquals(listOf(ForgeSettingsPage.Notifications, ForgeSettingsPage.WristAlerts, ForgeSettingsPage.QuietHours), pages)
        for (query in listOf("quiet hours", "do not disturb", "bedtime")) {
            val hits = matchingSettingsEntries(query) { "" }
            assertTrue(hits.any { it.page == ForgeSettingsPage.QuietHours })
            assertEquals(query == "do not disturb", hits.any { it.page == ForgeSettingsPage.WristAlerts })
        }
    }

    @Test
    fun breathingPacerAndSupportAreSearchableInTheirNewGroups() {
        val pacer = matchingSettingsEntries("breathing pacer") { "" }.single { it.page == ForgeSettingsPage.WristAlerts }
        assertEquals(R.string.breathing_wrist_alerts, pacer.titleRes)
        assertTrue(matchingSettingsEntries("support") { "" }.any { it.page == ForgeSettingsPage.Notifications })
    }

    @Test
    fun appSearchMatchesNamesAndPackagesWithoutChangingDisplayOrder() {
        val own = NotifApp("io.noop", "NOOP Forge")
        val tracker = NotifApp("com.example.simpletimetracker", "Simple Time Tracker")
        val apps = listOf(own, tracker, NotifApp("io.other", "Time"))
        assertEquals(apps, filterNotificationApps(apps, "  "))
        assertEquals(apps.drop(1), filterNotificationApps(apps, " TiMe "))
        assertEquals(listOf(tracker), filterNotificationApps(apps, "simpletimetracker"))
        assertTrue(filterNotificationApps(apps, "unlisted").isEmpty())
    }

    @Test
    fun theScreensBelowThePagesAreRegisteredSoTheyCanBeOpenedAndRestored() {
        val names = ForgeSettingsSub.entries.map { it.name }
        assertTrue(names.containsAll(listOf("WristAlerts", "Rhythm")))
        assertFalse("NapDetection" in names) // Sleep hosts nap review directly.
        assertEquals(null, ForgeSettingsSub.WristAlerts.cards)
        assertFalse(ForgeSettingsSub.WristAlerts.closes)
    }
}
