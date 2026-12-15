package com.jarvis.assistant.reminders

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.jarvis.assistant.data.ReminderItem
import com.jarvis.assistant.data.ReminderSpokenMode
import com.jarvis.assistant.ui.sheets.RemindersSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class RemindersSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun remindersSheet_containsZeroAlarmOrTimerControls_andExposesSeparateDateAndTimeCards() {
        val fixedNowMs = ZonedDateTime.of(2026, 12, 14, 10, 0, 0, 0, ZoneId.systemDefault())
            .toInstant().toEpochMilli()

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                RemindersSheet(
                    reminders = emptyList(),
                    permissionHealth = ReminderPermissionHealth(
                        exactAlarmGranted = false,
                        notificationsGranted = true,
                        batteryUnrestricted = false
                    ),
                    onDismiss = {},
                    onToggleReminder = {},
                    onDeleteReminder = {},
                    nowProvider = { fixedNowMs }
                )
            }
        }

        // Permission Health Banner visible when exact alarms / battery need attention
        composeRule.onNodeWithTag("reminder_permission_health_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_fix_exact_alarm_button").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_fix_battery_button").assertIsDisplayed()

        // Open Reminders Composer
        composeRule.onNodeWithTag("reminder_add_button").performClick()
        composeRule.waitForIdle()

        // Strictly Reminders-Only: zero "Alarm" or "Timer" type-selector nodes
        assertEquals(0, composeRule.onAllNodesWithText("Alarm", ignoreCase = false).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Timer", ignoreCase = false).fetchSemanticsNodes().size)

        // Separate dedicated Date selector card & Time selector card exist
        composeRule.onNodeWithTag("reminder_date_picker_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_time_picker_card").performScrollTo().assertIsDisplayed()

        // Interactive Custom Weekly S M T W T F S chips toggle independently & update Next preview
        composeRule.onNodeWithTag("reminder_repeat_weekly_custom").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_weekday_chip_MON").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_weekday_chip_WED").performScrollTo().performClick()
        composeRule.onNodeWithTag("reminder_weekday_chip_FRI").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_next_preview_text").assertTextContains("Next:", substring = true)
    }

    @Test
    fun remindersSheet_pastTimeGuardBlocksSaveAndShiftToTomorrowResolvesIt() {
        val zone = ZoneId.systemDefault()
        val fixedNow = ZonedDateTime.of(2026, 12, 14, 15, 0, 0, 0, zone)
        val pastToday = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, zone)
        val savedItems = mutableListOf<ReminderItem>()

        val pastReminder = ReminderItem(
            id = "rem_past_edit",
            title = "Morning report",
            dueAtMs = pastToday.toInstant().toEpochMilli(),
            localDate = "2026-12-14",
            localTime = "09:00",
            zoneId = zone.id,
            spokenMode = ReminderSpokenMode.SMART_QUIET
        )

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                RemindersSheet(
                    reminders = listOf(pastReminder),
                    permissionHealth = ReminderPermissionHealth(
                        exactAlarmGranted = true,
                        notificationsGranted = true,
                        batteryUnrestricted = true
                    ),
                    onDismiss = {},
                    onSaveReminder = { savedItems.add(it) },
                    onToggleReminder = {},
                    onDeleteReminder = {},
                    nowProvider = { fixedNow.toInstant().toEpochMilli() }
                )
            }
        }

        // Past reminder is categorized under Missed tab — switch to Missed tab and tap card to edit
        composeRule.onNodeWithTag("reminders_filter_bar").assertIsDisplayed()
        composeRule.onAllNodesWithText("Missed", substring = true)[0].performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_card_rem_past_edit").performClick()
        composeRule.waitForIdle()

        // Past-Time Guard warning must be displayed and Save button disabled
        composeRule.onNodeWithTag("reminder_past_time_warning").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_save_button").performScrollTo().assertIsNotEnabled()

        // 1-Tap Shift to Tomorrow resolves past-time warning and enables Save
        composeRule.onNodeWithTag("reminder_shift_tomorrow_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_save_button").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("reminder_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, savedItems.size)
        assertEquals("2026-12-15", savedItems.first().localDate)
        assertTrue((savedItems.first().dueAtMs ?: 0L) > fixedNow.toInstant().toEpochMilli())
    }
}
