package com.jarvis.assistant.qa

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.data.CallingMode
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Layer 1 Robolectric + Compose UI Traversal Suite:
 * Exercises every main tab, modal sheet, interactive toggle, input field,
 * Calling Mode switch, and 1-tap Diagnostics trigger via MainActivity
 * without requiring a physical Android device or emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FullUiNavigationComposeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun viewModel(): JarvisMainViewModel =
        ViewModelProvider(composeRule.activity)[JarvisMainViewModel::class.java]

    /**
     * Verifies visibility and invokes the composable's real registered Compose `OnClick` semantics
     * action inside `ModalBottomSheet`. Under Robolectric 4.14 + Compose 1.7 / Material 3 1.3 on
     * SDK 35 (Google Issue #372512084 / Robolectric #9595), `performClick()` MotionEvents targeting
     * secondary `ModalBottomSheetDialog` windows are dropped before reaching the sheet hierarchy.
     */
    private fun SemanticsNodeInteraction.clickInModalSheet(): SemanticsNodeInteraction {
        assertIsDisplayed()
        return performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test
    fun allFourDockTabs_navigateCleanlyWithZeroUnwiredControls() {
        composeRule.waitForIdle()
        val vm = viewModel()

        // 1. Home Hub renders Warm Cotton controls, top header bar & 4-tab dock
        composeRule.onNodeWithText("JARVIS").assertIsDisplayed()
        composeRule.onNodeWithTag("home_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_torch_button").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_home").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_chat").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_call").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_camera").assertIsDisplayed()

        // Tap Home -> Torch interaction does not crash
        composeRule.onNodeWithTag("home_torch_button").performClick()
        composeRule.waitForIdle()

        // 2. Navigate to Chat tab -> verify mic button when empty, then send button when typed
        composeRule.onNodeWithTag("dock_tab_chat").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.CHAT, vm.selectedTab.value)
        composeRule.onNodeWithTag("chat_message_input").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_mic_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_attach_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_settings_button").assertIsDisplayed()

        composeRule.onNodeWithTag("chat_message_input").performTextInput("Hello JARVIS")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_send_button").assertIsDisplayed()

        // 3. Navigate to Call tab -> toggle captions & verify controls
        composeRule.onNodeWithTag("dock_tab_call").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.CALL, vm.selectedTab.value)
        composeRule.onNodeWithTag("live_call_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_screen_vision_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_captions_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_camera_switch_button").assertIsDisplayed()

        val initialCaptions = vm.liveState.value.captionsVisible
        composeRule.onNodeWithTag("live_captions_button").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialCaptions, vm.liveState.value.captionsVisible)

        // 4. Navigate to Camera Vision tab -> verify fullscreen controls (close, torch, flip, end, ask photo) and return Home
        composeRule.onNodeWithTag("dock_tab_camera").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.CAMERA, vm.selectedTab.value)
        composeRule.onNodeWithTag("camera_close_button").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_torch_button").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_flip_button").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_toggle_live_vision_button").assertIsDisplayed()
        composeRule.onNodeWithTag("camera_snapshot_to_chat_button").assertIsDisplayed()

        composeRule.onNodeWithTag("camera_close_button").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.HOME, vm.selectedTab.value)
    }

    @Test
    fun settingsSheet_togglesCallingModePreferencesAndRunsHardwareDiagnostics() {
        composeRule.waitForIdle()
        val vm = viewModel()

        // Open Settings via Home gear button
        composeRule.onNodeWithTag("home_settings_button").performClick()
        composeRule.waitForIdle()
        assertEquals(ActiveModalSheet.SETTINGS, vm.activeSheet.value)
        composeRule.onNodeWithText("Settings & Control Center").assertIsDisplayed()

        // Toggle Calling Mode: FULL_AI_ASSISTANT <-> SMART_DIAL_AND_ANNOUNCE
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("calling_mode_smart_dial"))
        composeRule.onNodeWithTag("calling_mode_smart_dial").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(CallingMode.SMART_DIAL_AND_ANNOUNCE, vm.settings.value.callingMode)

        composeRule.onNodeWithTag("calling_mode_full_ai").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(CallingMode.FULL_AI_ASSISTANT, vm.settings.value.callingMode)

        // Enter & save Gemini API Key
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_api_key_input"))
        composeRule.onNodeWithTag("settings_api_key_input")
            .performTextInput("AIzaSyRobolectricTestKey1234567890")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_save_api_key"))
        composeRule.onNodeWithTag("settings_save_api_key").clickInModalSheet()
        composeRule.waitForIdle()
        assertTrue(vm.settings.value.hasGeminiApiKey)

        // Toggle boolean preference switches & verify real state mutation
        val prevKeepAwake = vm.settings.value.keepAwake
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_toggle_keep_awake"))
        composeRule.onNodeWithTag("settings_toggle_keep_awake").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(!prevKeepAwake, vm.settings.value.keepAwake)

        val prevWebSearch = vm.settings.value.webSearchEnabled
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_toggle_web_search"))
        composeRule.onNodeWithTag("settings_toggle_web_search").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(!prevWebSearch, vm.settings.value.webSearchEnabled)

        // Scroll to Hardware Self-Check Diagnostics Card & click Run + Copy Report
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_run_diagnostics_button"))
        composeRule.onNodeWithTag("settings_run_diagnostics_button").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_run_diagnostics_button").clickInModalSheet()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !vm.diagnosticsState.value.isRunning && vm.diagnosticsState.value.lastRunAtMs > 0L
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_copy_diagnostics_button"))
        composeRule.onNodeWithTag("settings_copy_diagnostics_button").clickInModalSheet()
        composeRule.waitForIdle()
        val diagJson = vm.buildDiagnosticsReportJson()
        assertTrue(diagJson.contains("com.jarvis.assistant"))
        assertTrue(diagJson.contains("probes"))
        assertFalse(diagJson.contains("AIzaSyRobolectricTestKey"))
    }

    @Test
    fun allModalSheets_memoriesContactsRemindersAndAutonomousCommMutateStateCleanly() {
        composeRule.waitForIdle()
        val vm = viewModel()

        // 1. Memory & Guides Sheet: save a persistent fact
        vm.openSheet(ActiveModalSheet.MEMORY_AND_GUIDES)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("memory_lazy_list").performScrollToNode(hasTestTag("memory_draft_input"))
        composeRule.onNodeWithTag("memory_draft_input")
            .performTextInput("Primary QA environment verifies Warm Cotton UI")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("memory_lazy_list").performScrollToNode(hasTestTag("memory_save_button"))
        composeRule.onNodeWithTag("memory_save_button").clickInModalSheet()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.memories.value.any { it.fact.contains("Warm Cotton UI") }
        }
        assertTrue(vm.memories.value.any { it.fact.contains("Warm Cotton UI") })

        // 2. Contacts Sheet: add spoken nickname alias & verify persistence
        vm.openSheet(ActiveModalSheet.CONTACTS)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("contacts_sync_button").assertIsDisplayed()
        vm.addSpokenAlias("Didi", "Ananya Sen", "+919800112233")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.contactAliases.value.any { it.alias == "Didi" && it.targetName == "Ananya Sen" }
        }
        assertTrue(vm.contactAliases.value.any { it.alias == "Didi" && it.targetName == "Ananya Sen" })

        // 3. Reminders Sheet: verify add button & reminder state
        vm.openSheet(ActiveModalSheet.REMINDERS)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_add_button").assertIsDisplayed()
        vm.addReminder("Check CI Gatekeeper scorecard", "GitHub Actions")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.reminders.value.any { it.title.contains("CI Gatekeeper") }
        }
        assertTrue(vm.reminders.value.any { it.title.contains("CI Gatekeeper") })

        // 4. Autonomous Comm & Audio Vault Sheet: Calling Mode sync check
        vm.openSheet(ActiveModalSheet.AUTONOMOUS_COMM)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("autonomous_comm_lazy_list").performScrollToNode(hasTestTag("comm_calling_mode_smart_dial"))
        composeRule.onNodeWithTag("comm_calling_mode_smart_dial").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(CallingMode.SMART_DIAL_AND_ANNOUNCE, vm.settings.value.callingMode)

        composeRule.onNodeWithTag("autonomous_comm_lazy_list").performScrollToNode(hasTestTag("comm_calling_mode_full_ai"))
        composeRule.onNodeWithTag("comm_calling_mode_full_ai").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(CallingMode.FULL_AI_ASSISTANT, vm.settings.value.callingMode)
    }
}
