package com.jarvis.assistant.qa

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.jarvis.assistant.autoreply.IncomingChatNotification
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisWhiteLabelFormatter
import com.jarvis.assistant.data.VoiceEnginePreference
import com.jarvis.assistant.ui.sheets.AutonomousCommSheet
import com.jarvis.assistant.ui.sheets.SettingsSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Automated JARVIS V6 White-Label UI Branding & Clean Auto-Reply Fallback Regression Guard.
 *
 * Verifies:
 * 1. Auto-Reply badges & error formatters emit "JARVIS AI" / clean JARVIS copy with zero
 *    "Gemini", "Direct Gemini", "Cloud HTTP", or "models/gemini-*" leaks — even for legacy DB rows.
 * 2. Settings still preserves the "Gemini API Key" section label (strict exception #1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisWhiteLabelBrandingGuardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun whiteLabelFormatter_mapsLegacyAndLiveSourcesAndScrubsModelSlugs() {
        assertEquals("JARVIS AI", JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("gemini"))
        assertEquals("JARVIS AI", JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("Gemini"))
        assertEquals("JARVIS AI", JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("Gemini AI"))
        assertEquals("JARVIS AI", JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("direct_gemini"))
        assertEquals("JARVIS Cloud", JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("cloud"))
        assertEquals("JARVIS Local", JarvisWhiteLabelFormatter.formatAutoReplySourceBadge("local_fallback"))

        val legacyRawFallback =
            "Direct Gemini: models/gemini-2.5-flash: HTTP 404 NOT_FOUND | Cloud HTTP 404"
        val cleanFallback = JarvisWhiteLabelFormatter.sanitizeAutoReplyFallbackReason(legacyRawFallback)
        assertTrue(cleanFallback.contains("JARVIS"))
        assertFalse(cleanFallback.contains("Gemini", ignoreCase = true))
        assertFalse(cleanFallback.contains("gemini-", ignoreCase = true))
        assertFalse(cleanFallback.contains("models/", ignoreCase = true))
        assertFalse(cleanFallback.contains("Cloud HTTP", ignoreCase = true))

        val offlineFallback = JarvisWhiteLabelFormatter.sanitizeAutoReplyFallbackReason("Device offline: no internet")
        assertEquals("JARVIS local reply (offline)", offlineFallback)

        val legacyAudit = JarvisWhiteLabelFormatter.sanitizeAutoReplyAuditReason(
            "Held as draft due to MONEY_UPI (Fallback: Direct Gemini: gemini-2.5-flash: HTTP 404)"
        )
        assertTrue(legacyAudit.contains("MONEY_UPI"))
        assertFalse(legacyAudit.contains("Gemini", ignoreCase = true))
        assertFalse(legacyAudit.contains("gemini-2.5", ignoreCase = true))

        val chatErr = JarvisWhiteLabelFormatter.sanitizeUserFacingError(
            rawError = "models/gemini-2.5-flash-native-audio-preview-12-2025 is not found for API version v1beta",
            httpStatus = 404
        )
        assertTrue(chatErr.contains("JARVIS"))
        assertFalse(chatErr.contains("Gemini", ignoreCase = true))
        assertFalse(chatErr.contains("models/gemini-", ignoreCase = true))

        assertFalse(VoiceEnginePreference.GEMINI_AI.label.contains("Gemini", ignoreCase = true))
        assertFalse(VoiceEnginePreference.GEMINI_AI.subtitle.contains("Gemini", ignoreCase = true))
        assertTrue(VoiceEnginePreference.GEMINI_AI.label.contains("JARVIS"))
    }

    @Test
    fun autoReplyHistoryUi_rendersLegacyGeminiRowsAsJarvisAiWithCleanFallbacks() {
        val now = System.currentTimeMillis()
        val legacyAiRow = IncomingChatNotification(
            key = "notif_legacy_ai_row",
            id = "legacy_ai_row",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Aarav",
            messageText = "Bro free hai kya?",
            timestampMs = now,
            hasDirectRemoteReply = true,
            autoReplied = true,
            generatedReply = "Abhi thoda busy hoon, thodi der mein call karta hoon.",
            status = "auto_sent",
            decision = "AUTO_SEND",
            confidence = 0.94f,
            triageReason = "Gemini context-aware AUTO_SEND (94%)",
            replySource = "Gemini AI",
            fallbackReason = ""
        )
        val legacyFallbackRow = IncomingChatNotification(
            key = "notif_legacy_fb_row",
            id = "legacy_fb_row",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            senderName = "Riya",
            messageText = "Kahan pahuncha?",
            timestampMs = now - 60_000L,
            hasDirectRemoteReply = true,
            autoReplied = true,
            generatedReply = "Abhi busy hoon, baad mein reply karta hoon.",
            status = "auto_sent",
            decision = "AUTO_SEND",
            confidence = 0.85f,
            triageReason = "Local fallback: Direct Gemini: models/gemini-2.5-flash HTTP 404 | Cloud HTTP 404",
            replySource = "local_fallback",
            fallbackReason = "Direct Gemini: gemini-2.5-flash: HTTP 404 NOT_FOUND | Cloud HTTP 404"
        )

        composeRule.setContent {
            JarvisClayTheme {
                AutonomousCommSheet(
                    config = UserPersonalizationConfig(),
                    incomingChats = listOf(legacyAiRow, legacyFallbackRow),
                    onDismiss = {},
                    onUpdateIdentity = { _, _, _ -> },
                    onToggleAutoReply = {},
                    onSetMessagingMode = {},
                    initialSubTabIndex = 1
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("autonomous_comm_lazy_list")
            .performScrollToNode(hasTestTag("comm_hist_source_legacy_ai_row"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("JARVIS AI", substring = false).assertIsDisplayed()

        composeRule.onNodeWithTag("autonomous_comm_lazy_list")
            .performScrollToNode(hasTestTag("comm_hist_fallback_reason_legacy_fb_row"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comm_hist_fallback_reason_legacy_fb_row").assertIsDisplayed()

        assertTrue(
            "End-user Auto-Reply UI must never display 'Gemini AI'",
            composeRule.onAllNodesWithText("Gemini", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "End-user Auto-Reply UI must never display raw gemini-* model slugs",
            composeRule.onAllNodesWithText("gemini-", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "End-user Auto-Reply UI must never display Cloud HTTP 404",
            composeRule.onAllNodesWithText("Cloud HTTP", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun settingsSheet_preservesGeminiApiKeySectionLabel() {
        composeRule.setContent {
            JarvisClayTheme {
                SettingsSheet(
                    settings = JarvisSettings(),
                    companionStatus = CompanionStatus(),
                    permissions = DevicePermissionsHealth(),
                    onDismiss = {},
                    onOpenSubSheet = {},
                    onUpdateSettings = {},
                    onSaveApiKey = {},
                    onTestVoice = {},
                    onExportBackupFile = {},
                    onImportBackupFile = {},
                    onCopyBackupJson = { "{}" },
                    onImportBackupJson = {},
                    onRequestRuntimePermissions = {},
                    onOpenSystemSettings = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_lazy_list")
            .performScrollToNode(hasTestTag("settings_api_key_input"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Gemini API Key").assertIsDisplayed()
    }

    @Test
    fun developerVaultAndPipelineDiagnostics_retainRawModelIdsAndHttpErrorsUntouched() {
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.clearAll()
        val rawModelId = "models/gemini-2.5-flash-native-audio-preview-12-2025"
        val rawChatModelId = "gemini-2.5-flash"
        val rawHttpTrace = "Direct Gemini: models/gemini-2.5-flash: HTTP 404 NOT_FOUND"

        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordChatModelStatus(
            modelId = rawChatModelId,
            httpStatus = 404,
            fromListModels = true
        )
        com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recordError(
            component = "GeminiChatClient",
            message = rawHttpTrace
        )

        val snapshot = com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.lastTurnSnapshot.value
        val errors = com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.recentErrors.value
        assertEquals(rawChatModelId, snapshot.chatModelId)
        assertEquals(404, snapshot.chatHttpStatus)
        assertTrue(
            "JarvisPipelineDiagnostics must preserve raw HTTP & models/gemini-* trace untouched",
            errors.any { it.message.contains("models/gemini-2.5-flash") && it.message.contains("HTTP 404") }
        )

        composeRule.setContent {
            JarvisClayTheme {
                com.jarvis.assistant.ui.sheets.DeveloperVaultSheet(
                    config = UserPersonalizationConfig(),
                    bondState = com.jarvis.assistant.hyperawareness.CompanionBondStateRecord(),
                    affectiveState = com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord(),
                    acousticMood = com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot(),
                    unresolvedImprintCount = 0,
                    arbitratorState = com.jarvis.assistant.hyperawareness.ArbitratorState(),
                    voiceAwareness = com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot(),
                    acousticHardwareStatus = com.jarvis.assistant.hyperawareness.AcousticHardwareStatus(),
                    v5Summary = com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary(),
                    simulatedBioClockPreset = com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset.REAL_CLOCK_AUTO,
                    phase4SimResults = emptyList(),
                    live5sTestCountdownSec = 0,
                    lastTurnDiagnostics = snapshot.copy(liveModelId = rawModelId),
                    diagnosticErrors = errors,
                    onDismiss = {},
                    resolvedModelsState = com.jarvis.assistant.voice.ResolvedModelsSnapshot(
                        activeLiveModel = rawModelId,
                        activeChatModel = rawChatModelId,
                        resolvedFromListModels = true
                    )
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_error_ring_card"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(rawHttpTrace, substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_model_resolver_card"))
        composeRule.waitForIdle()
        val liveModelNodes = composeRule.onAllNodesWithText(rawModelId, substring = true)
        assertTrue(liveModelNodes.fetchSemanticsNodes().isNotEmpty())
        liveModelNodes.onFirst().assertIsDisplayed()

        val chatModelNodes = composeRule.onAllNodesWithText(rawChatModelId, substring = true)
        assertTrue(chatModelNodes.fetchSemanticsNodes().isNotEmpty())
        chatModelNodes.onFirst().assertIsDisplayed()
    }
}
