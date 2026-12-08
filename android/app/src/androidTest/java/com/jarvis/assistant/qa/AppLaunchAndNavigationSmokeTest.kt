package com.jarvis.assistant.qa

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Layer 2 Real Android Emulator Smoke Test:
 * Launches MainActivity cold on Android OS, verifies package ID, renders Warm Cotton Clay UI,
 * traverses all 4 tabs and Settings/Diagnostics, toggles preferences, and verifies
 * ActivityScenario.recreate() lifecycle survival.
 */
@RunWith(AndroidJUnit4::class)
class AppLaunchAndNavigationSmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun coldLaunchNavigationSettingsAndActivityRecreation_succeedWithoutCrashes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.jarvis.assistant", ctx.packageName)

        composeRule.waitForIdle()
        composeRule.onNodeWithText("J.A.R.V.I.S.").assertIsDisplayed()

        // Navigate across all 4 dock tabs
        composeRule.onNodeWithTag("dock_tab_chat").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("JARVIS Chat").assertIsDisplayed()

        composeRule.onNodeWithTag("dock_tab_call").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_call_toggle_button").assertIsDisplayed()

        composeRule.onNodeWithTag("dock_tab_camera").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("camera_torch_button").assertIsDisplayed()

        composeRule.onNodeWithTag("dock_tab_home").performClick()
        composeRule.waitForIdle()

        // Open Settings sheet, toggle Calling Mode, and run 1-tap Self-Diagnostic
        composeRule.onNodeWithTag("home_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Settings & Control Center").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("calling_mode_smart_dial"))
        composeRule.onNodeWithTag("calling_mode_smart_dial").performClick()
        composeRule.waitForIdle()

        val vmBefore = ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]
        assertEquals(CallingMode.SMART_DIAL_AND_ANNOUNCE, vmBefore.settings.value.callingMode)

        composeRule.onNodeWithTag("calling_mode_full_ai").performClick()
        composeRule.waitForIdle()
        assertEquals(CallingMode.FULL_AI_ASSISTANT, vmBefore.settings.value.callingMode)

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_run_diagnostics_button"))
        composeRule.onNodeWithTag("settings_run_diagnostics_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !vmBefore.diagnosticsState.value.isRunning && vmBefore.diagnosticsState.value.lastRunAtMs > 0L
        }
        composeRule.waitForIdle()
        assertTrue(vmBefore.diagnosticsState.value.lastReportJson.contains("com.jarvis.assistant"))

        vmBefore.dismissSheet()
        composeRule.waitForIdle()
        assertEquals(ActiveModalSheet.NONE, vmBefore.activeSheet.value)

        // Verify background/foreground / configuration recreation survival
        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("J.A.R.V.I.S.").assertIsDisplayed()
        val vmAfter = ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]
        assertEquals(MainTab.HOME, vmAfter.selectedTab.value)
    }
}
