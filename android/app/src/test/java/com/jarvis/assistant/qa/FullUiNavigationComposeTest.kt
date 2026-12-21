package com.jarvis.assistant.qa

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MainTab
import com.jarvis.assistant.ui.ActiveModalSheet
import com.jarvis.assistant.ui.JarvisMainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Layer 1 Robolectric + Compose UI Traversal Suite:
 * Exercises every main tab, modal sheet, interactive toggle, input field,
 * Message Auto-Reply switch, and 1-tap Diagnostics trigger via MainActivity
 * without requiring a physical Android device or emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class FullUiNavigationComposeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setUp() {
        resetPersistedTestState()
        composeRule.waitForIdle()
    }

    @After
    fun tearDown() {
        resetPersistedTestState()
    }

    private fun resetPersistedTestState() {
        val appCtx = ApplicationProvider.getApplicationContext<Context>().applicationContext
        runBlocking {
            JarvisSettingsStore.getInstance(appCtx).resetToDefaults()
            UserConfigRepository.getInstance(appCtx).resetToDefaults()
        }
        appCtx.getSharedPreferences("jarvis_native_sync_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        appCtx.getSharedPreferences("CapWebViewSettings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        appCtx.getSharedPreferences("jarvis_autoreply_sync_prefs_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        CallerIntelligencePipeline.syncRuntimeCloudConfig(
            context = appCtx,
            serverBaseUrl = null,
            geminiApiKey = "",
            voiceName = "Puck"
        )
        JarvisVaultDatabase.getInstance(appCtx).clearAllVaultData()
        JarvisAutonomousDatabase.getInstance(appCtx).clearAllData()
        JarvisNotificationListenerService.clearAllCaches()
        com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.markWelcomeSeen(appCtx)
    }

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

        // 1. Home Hub renders Warm Cotton controls, top header bar, All-Time Voice pill & 4-tab dock
        composeRule.onNodeWithText("JARVIS").assertIsDisplayed()
        composeRule.onNodeWithTag("home_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_all_time_voice_button").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_home").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_chat").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_call").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_tab_camera").assertIsDisplayed()

        // 2. Navigate to Chat tab -> verify attachment, camera, mic button when empty, then send button when typed
        composeRule.onNodeWithTag("dock_tab_chat").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.CHAT, vm.selectedTab.value)
        composeRule.onNodeWithTag("chat_message_input").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_mic_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_file_attach_button").assertIsDisplayed()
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
    fun chatCameraButton_opensInChatCaptureModalWithoutSwitchingToLiveVision() {
        composeRule.waitForIdle()
        val vm = viewModel()

        // Open Chat tab and tap the in-chat camera button
        composeRule.onNodeWithTag("dock_tab_chat").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.CHAT, vm.selectedTab.value)

        composeRule.onNodeWithTag("chat_camera_attach_button").performClick()
        composeRule.waitForIdle()

        // Must stay on Chat tab (never switch to Live Vision CAMERA tab) and open v87 capture modal
        assertEquals(MainTab.CHAT, vm.selectedTab.value)
        composeRule.onNodeWithTag("chat_camera_capture_modal").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_mode_photo").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_mode_video").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_shutter_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_gallery_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_system_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_camera_close_button").assertIsDisplayed()

        // Switch Photo -> Video mode inside modal cleanly
        composeRule.onNodeWithTag("chat_camera_mode_video").clickInModalSheet()
        composeRule.waitForIdle()
        assertEquals(MainTab.CHAT, vm.selectedTab.value)

        // Close modal -> remains on Chat tab; bottom dock Camera tab still opens Live Vision
        composeRule.onNodeWithTag("chat_camera_close_button").clickInModalSheet()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_camera_capture_modal").assertDoesNotExist()
        assertEquals(MainTab.CHAT, vm.selectedTab.value)

        composeRule.onNodeWithTag("dock_tab_camera").performClick()
        composeRule.waitForIdle()
        assertEquals(MainTab.CAMERA, vm.selectedTab.value)
        composeRule.onNodeWithTag("camera_toggle_live_vision_button").assertIsDisplayed()
    }

    @Test
    fun settingsSheet_savesSanitizedApiKeyAndTogglesV87Preferences() {
        composeRule.waitForIdle()
        val vm = viewModel()

        // Open Settings via Home gear button
        composeRule.onNodeWithTag("home_settings_button").performClick()
        composeRule.waitForIdle()
        assertEquals(ActiveModalSheet.SETTINGS, vm.activeSheet.value)
        composeRule.onNodeWithText("Settings").assertIsDisplayed()

        // Enter & save Gemini API Key (with surrounding quotes/whitespace to verify sanitization)
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_api_key_input"))
        composeRule.onNodeWithTag("settings_api_key_input")
            .performTextReplacement("  \"AIzaSyRobolectricTestKey1234567890\"  ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_save_api_key"))
        composeRule.onNodeWithTag("settings_save_api_key").clickInModalSheet()
        composeRule.waitForIdle()
        assertTrue(vm.settings.value.hasGeminiApiKey)
        assertEquals("AIzaSyRobolectricTestKey1234567890", vm.settings.value.geminiApiKey)
        composeRule.onNodeWithTag("settings_save_api_key").assertIsNotEnabled()
        composeRule.onNodeWithTag("settings_api_key_input").performTextInput("X")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_save_api_key").assertIsEnabled()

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

        // Verify V5.6 Connect PC setting card is present with Copy Setup Command, Scan QR & manual pair actions
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("settings_connect_pc_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_connect_pc_card").assertIsDisplayed()
        composeRule.onNodeWithTag("pc_copy_setup_command_button").assertIsDisplayed()
        composeRule.onNodeWithTag("pc_scan_qr_button").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("pc_toggle_manual_pair_button"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pc_toggle_manual_pair_button").clickInModalSheet()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasText("JARVIS AI Assistant"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pc_pair_secure_tunnel_button").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pc_pair_secure_tunnel_button").assertIsDisplayed()
    }

    @Test
    fun topHistoryButton_opensSlideOutHistoryDrawerReliablyOnFirstTap() {
        composeRule.waitForIdle()
        // V7.5 header: Home Hub shows Autonomous Reply (not History); History lives on Chat page.
        composeRule.onNodeWithTag("top_autonomous_reply_button").assertIsDisplayed()
        composeRule.runOnUiThread { viewModel().selectTab(MainTab.CHAT) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("top_history_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_history_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("history_drawer_root").assertIsDisplayed()
    }

    @Test
    fun allModalSheets_memoriesContactsRemindersAndAutonomousCommMutateStateCleanly() {
        composeRule.waitForIdle()
        val vm = viewModel()

        // 1. Memory & Guides Sheet: save a persistent fact
        openSheetAndAwaitTag(vm, ActiveModalSheet.MEMORY_AND_GUIDES, "memory_lazy_list")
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
        openSheetAndAwaitTag(vm, ActiveModalSheet.CONTACTS, "contacts_sync_button")
        composeRule.onNodeWithTag("contacts_sync_button").assertIsDisplayed()
        vm.addSpokenAlias("Didi", "Ananya Sen", "+919800112233")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.contactAliases.value.any { it.alias == "Didi" && it.targetName == "Ananya Sen" }
        }
        assertTrue(vm.contactAliases.value.any { it.alias == "Didi" && it.targetName == "Ananya Sen" })

        // 3. Reminders Sheet: verify add button & reminder state
        openSheetAndAwaitTag(vm, ActiveModalSheet.REMINDERS, "reminder_add_button")
        composeRule.onNodeWithTag("reminder_add_button").assertIsDisplayed()
        vm.addReminder("Check CI Gatekeeper scorecard", "GitHub Actions")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.reminders.value.any { it.title.contains("CI Gatekeeper") }
        }
        assertTrue(vm.reminders.value.any { it.title.contains("CI Gatekeeper") })

        // 4. Autonomous Comm Sheet: Message Auto-Reply switches sync check
        openSheetAndAwaitTag(vm, ActiveModalSheet.AUTONOMOUS_COMM, "autonomous_comm_lazy_list")
        val prevVoiceOverride = vm.autoReplyConfig.value.voiceOverrideActive
        composeRule.onNodeWithTag("autonomous_comm_lazy_list").performScrollToNode(hasTestTag("comm_voice_override_switch"))
        composeRule.onNodeWithTag("comm_voice_override_switch").clickInModalSheet()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.autoReplyConfig.value.voiceOverrideActive == !prevVoiceOverride
        }
        assertEquals(!prevVoiceOverride, vm.autoReplyConfig.value.voiceOverrideActive)

        val prevAutoReply = vm.autoReplyConfig.value.autoReplyEnabled
        composeRule.onNodeWithTag("autonomous_comm_lazy_list").performScrollToNode(hasTestTag("comm_autoreply_messaging_switch"))
        composeRule.onNodeWithTag("comm_autoreply_messaging_switch").clickInModalSheet()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.autoReplyConfig.value.autoReplyEnabled == !prevAutoReply
        }
        assertEquals(!prevAutoReply, vm.autoReplyConfig.value.autoReplyEnabled)
    }

    private fun openSheetAndAwaitTag(
        vm: JarvisMainViewModel,
        sheet: ActiveModalSheet,
        rootTag: String
    ) {
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            vm.openSheet(sheet)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            if (vm.activeSheet.value != sheet) {
                vm.openSheet(sheet)
            }
            composeRule.onAllNodesWithTag(rootTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }
}
