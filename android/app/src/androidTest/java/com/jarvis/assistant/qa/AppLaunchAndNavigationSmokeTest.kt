package com.jarvis.assistant.qa

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate
import com.jarvis.assistant.ui.onboarding.WelcomeGateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Layer 2 Real Android Emulator Smoke Test:
 * Launches MainActivity cold on Android OS, verifies package ID, renders Warm Cotton Clay UI,
 * traverses all 4 tabs (including fullscreen Camera Vision exit) and Settings preferences,
 * toggles preferences, and verifies ActivityScenario.recreate() lifecycle survival.
 */
@RunWith(AndroidJUnit4::class)
class AppLaunchAndNavigationSmokeTest {

    private val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(*runtimePermissionsForApi())
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissionRule).around(composeRule)

    private fun waitForTag(tag: String, timeoutMs: Long = 25_000L) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ensureWelcomeDismissedIfShown(timeoutMs: Long = 25_000L) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            FirstInstallWelcomeGate.state.value != WelcomeGateState.CHECKING
        }
        if (FirstInstallWelcomeGate.state.value == WelcomeGateState.SHOW ||
            composeRule.onAllNodesWithTag("first_install_welcome_overlay").fetchSemanticsNodes().isNotEmpty()
        ) {
            waitForTag("welcome_explore_app_button", timeoutMs)
            composeRule.onNodeWithTag("welcome_explore_app_button").assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = timeoutMs) {
                FirstInstallWelcomeGate.state.value == WelcomeGateState.DISMISSED &&
                    composeRule.onAllNodesWithTag("first_install_welcome_overlay").fetchSemanticsNodes().isEmpty()
            }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun coldLaunchNavigationSettingsAndActivityRecreation_succeedWithoutCrashes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.jarvis.assistant", ctx.packageName)

        // Ensure First-Install Welcome Note settles and is dismissed before Home Hub navigation
        ensureWelcomeDismissedIfShown()

        // Wait for cold-launch choreography and primary dock to settle
        waitForTag("dock_tab_home")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("top_brand_home_button").assertIsDisplayed()
        composeRule.onAllNodesWithText("JOVIN").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_home").assertIsDisplayed()

        // Navigate across all 4 dock tabs
        composeRule.onNodeWithTag("dock_tab_chat").performClick()
        waitForTag("chat_message_input")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_message_input").assertIsDisplayed()

        composeRule.onNodeWithTag("dock_tab_call").performClick()
        waitForTag("live_call_toggle_button")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_call_toggle_button").assertIsDisplayed()

        composeRule.onNodeWithTag("dock_tab_camera").performClick()
        waitForTag("camera_close_button")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("camera_torch_button").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_close_button").assertIsDisplayed()

        // CameraVisionScreen is fullscreen (dock intentionally hidden); exit via close button back to Home
        composeRule.onNodeWithTag("camera_close_button").performClick()
        waitForTag("dock_tab_home")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dock_tab_home").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Open Settings sheet and toggle preference switches
        waitForTag("home_settings_button")
        composeRule.onNodeWithTag("home_settings_button").performClick()
        waitForTag("settings_lazy_list")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()

        val vmBefore = ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]
        val prevKeepAwake = vmBefore.settings.value.keepAwake
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_toggle_keep_awake"))
        composeRule.onNodeWithTag("settings_toggle_keep_awake").performClick()
        composeRule.waitForIdle()
        assertEquals(!prevKeepAwake, vmBefore.settings.value.keepAwake)

        val prevWebSearch = vmBefore.settings.value.webSearchEnabled
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_toggle_web_search"))
        composeRule.onNodeWithTag("settings_toggle_web_search").performClick()
        composeRule.waitForIdle()
        assertEquals(!prevWebSearch, vmBefore.settings.value.webSearchEnabled)

        composeRule.runOnUiThread { vmBefore.dismissSheet() }
        composeRule.waitForIdle()
        assertEquals(ActiveModalSheet.NONE, vmBefore.activeSheet.value)

        // Verify background/foreground / configuration recreation survival
        composeRule.activityRule.scenario.recreate()
        waitForTag("dock_tab_home")
        composeRule.waitForIdle()
        assertEquals(WelcomeGateState.DISMISSED, FirstInstallWelcomeGate.state.value)
        composeRule.onNodeWithTag("top_brand_home_button").assertIsDisplayed()
        composeRule.onAllNodesWithText("JOVIN").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_home").assertIsDisplayed()
        val vmAfter = ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]
        assertEquals(MainTab.HOME, vmAfter.selectedTab.value)
    }

    companion object {
        private fun runtimePermissionsForApi(): Array<String> = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }
}

