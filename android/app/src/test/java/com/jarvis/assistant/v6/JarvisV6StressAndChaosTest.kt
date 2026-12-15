package com.jarvis.assistant.v6

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.ChatMessageItem
import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.DevicePermissionsHealth
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.LanguageMode
import com.jarvis.assistant.hyperawareness.LanguageSoulEngine
import com.jarvis.assistant.memory.TimelineEventRecord
import com.jarvis.assistant.memory.UnifiedTimelineRepository
import com.jarvis.assistant.ui.ThinkDeeperMode
import com.jarvis.assistant.ui.screens.ChatScreen
import com.jarvis.assistant.ui.sheets.SettingsSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.NativeAudioEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class JarvisV6StressAndChaosTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        UnifiedTimelineRepository.getInstance(context).clearAllForFreshStartWipe()
    }

    @Test
    fun stress01_tenThousandEventInfiniteTimelinePaginationSearchAndSecretFirewall() {
        val repo = UnifiedTimelineRepository.getInstance(context)
        val baseTs = 1_750_000_000_000L
        val batch = buildList(10_000) {
            for (i in 1..10_000) {
                val content = when (i) {
                    5_000 -> "Milestone note: QuantumCompiler benchmark dropped latency to 14ms"
                    9_990 -> "Banglish check: Kolkata trip plan confirm hoyeche next weekend"
                    else -> "Everyday companion timeline event number $i across work and music"
                }
                add(
                    TimelineEventRecord(
                        eventUuid = "v6_stress_$i",
                        surface = if (i % 2 == 0) "CHAT" else "LIVE_VOICE",
                        role = if (i % 2 == 0) "user" else "assistant",
                        content = content,
                        languageRegister = if (i == 9_990) "BENGLISH" else "HINGLISH",
                        salience = if (i == 5_000) 95 else 50,
                        isPinned = (i == 5_000),
                        createdAtMs = baseTs + i * 1_000L
                    )
                )
            }
        }
        val inserted = repo.appendBatch(batch)
        assertEquals(10_000, inserted)
        assertEquals(10_000L, repo.countActiveEvents())

        // Layer 4 secret firewall rejects API key / OTP even under stress
        val blockedRow = repo.appendEvent(
            TimelineEventRecord(
                surface = "CHAT",
                role = "user",
                content = "My API key is AIzaSyD1234567890abcdefghijklmnopqrstuvwx"
            )
        )
        assertEquals(-1L, blockedRow)
        assertEquals(10_000L, repo.countActiveEvents())

        // Keyset cursor pagination loads 40-item pages deterministically without duplicates
        val page1 = repo.loadPage(cursorId = null, limit = 40)
        assertEquals(40, page1.items.size)
        assertTrue((page1.nextCursorId ?: 0L) > 0L)
        val page2 = repo.loadPage(cursorId = page1.nextCursorId, limit = 40)
        assertEquals(40, page2.items.size)
        assertTrue(page1.items.last().id > page2.items.first().id)

        // Hybrid FTS5 / FTS4 / LIKE search locates needle across 10,000 rows
        val hits = repo.searchHybrid("QuantumCompiler benchmark", limit = 5, nowMs = baseTs + 10_000_000L)
        assertTrue("Search must locate needle inside 10,000 events", hits.any { it.eventUuid == "v6_stress_5000" })

        // Pin / Edit / Forget lifecycle works atomically
        assertTrue(repo.editEventContent("v6_stress_9990", "Kolkata trip confirmed for Sunday morning"))
        assertTrue(repo.forgetEvent("v6_stress_9990"))
        assertEquals(9_999L, repo.countActiveEvents())
    }

    @Test
    fun stress02_oddBytePcmStreamChaosPreservesExactSamples() {
        val original = ByteArray(2_000) { idx -> (idx * 37 and 0xFF).toByte() }
        val reconstructed = mutableListOf<Byte>()
        var carry: Byte? = null
        var offset = 0
        var step = 1
        while (offset < original.size) {
            val chunkLen = minOf(step, original.size - offset)
            val slice = original.copyOfRange(offset, offset + chunkLen)
            val (aligned, nextCarry) = NativeAudioEngine.alignPcm16EvenBytes(slice, carry)
            assertEquals("Aligned PCM16 chunk must always be even length", 0, aligned.size % 2)
            aligned.forEach { reconstructed.add(it) }
            carry = nextCarry
            offset += chunkLen
            step = if (step >= 17) 1 else step + 2
        }
        assertEquals(null, carry)
        assertEquals(original.size, reconstructed.size)
        for (i in original.indices) {
            assertEquals(original[i], reconstructed[i])
        }
    }

    @Test
    fun stress03_hundredTurnThreeLanguageCodeSwitchingStability() {
        LanguageSoulEngine.configureFromSettings(LanguageMode.AUTO, AssistantLanguage.HINGLISH)
        var current = AssistantLanguage.HINGLISH
        repeat(34) {
            val r1 = LanguageSoulEngine.resolveForTurn(
                "Yaar Docker container restart ho gaya phir se, logs dekhna hai",
                LanguageMode.AUTO,
                current
            )
            assertEquals(AssistantLanguage.HINGLISH, r1.activeRegister)
            current = r1.activeRegister

            val r2 = LanguageSoulEngine.resolveForTurn(
                "Bhai amar laptop ta khub slow hoye geche aajke, ki holo bujhchi na",
                LanguageMode.AUTO,
                current
            )
            assertEquals(AssistantLanguage.BENGLISH, r2.activeRegister)
            current = r2.activeRegister

            val r3 = LanguageSoulEngine.resolveForTurn(
                "Can you compare WebSockets and Server-Sent Events for mobile battery life?",
                LanguageMode.AUTO,
                current
            )
            assertEquals(AssistantLanguage.ENGLISH, r3.activeRegister)
            current = r3.activeRegister
        }
    }

    @Test
    fun composeUi_v6SettingsFourLanguageModesAndChatThinkDeeperPill() {
        var capturedMode = LanguageMode.AUTO
        var thinkTaps = 0
        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                SettingsSheet(
                    settings = JarvisSettings(languageMode = LanguageMode.AUTO),
                    companionStatus = CompanionStatus(),
                    permissions = DevicePermissionsHealth(),
                    apiKeyValidationStatus = "",
                    isValidatingApiKey = false,
                    memories = emptyList(),
                    guides = emptyList(),
                    chatsCount = 0,
                    contactsCount = 0,
                    onDismiss = {},
                    onOpenSubSheet = {},
                    onUpdateSettings = { transform ->
                        capturedMode = transform(JarvisSettings(languageMode = capturedMode)).languageMode
                    },
                    onToggleAllTimeBgVoice = {},
                    onSaveApiKey = {},
                    onTestVoice = {},
                    onRequestRuntimePermissions = {},
                    onOpenAccessibilitySettings = {},
                    onOpenNotificationListenerSettings = {},
                    onOpenBatterySettings = {},
                    onOpenExactAlarmSettings = {},
                    onToggleScreenShare = {},
                    onLaunchBackupExport = {},
                    onLaunchBackupImport = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_sheet_list")
            .performScrollToNode(hasTestTag("settings_lang_mode_banglish_lock"))
        composeRule.onNodeWithTag("settings_lang_mode_auto").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lang_mode_hinglish_lock").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lang_mode_banglish_lock").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("settings_lang_mode_english_lock").assertIsDisplayed()
        composeRule.waitForIdle()
        assertEquals(LanguageMode.BANGLISH_LOCK, capturedMode)

        composeRule.setContent {
            JarvisClayTheme(themeMode = "light") {
                ChatScreen(
                    messages = listOf(
                        ChatMessageItem(
                            id = "a1",
                            role = "assistant",
                            text = "Here is a clean architecture sketch:\n```svg\n<svg width=\"100\" height=\"60\"><rect width=\"100\" height=\"60\" rx=\"8\"/></svg>\n```"
                        )
                    ),
                    isStreaming = false,
                    streamingDraft = "",
                    hasPendingImage = false,
                    onSendMessage = {},
                    onSpeakMessage = {},
                    onClearHistory = {},
                    onClearPendingImage = {},
                    onOpenCameraTab = {},
                    onOpenCallTab = {},
                    onOpenSettings = {},
                    onCopiedFeedback = {},
                    thinkDeeperMode = ThinkDeeperMode.ONE_TURN,
                    onTapThinkDeeper = { thinkTaps++ }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_think_deeper_pill").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("visual_workbench_card").assertIsDisplayed()
        assertEquals(1, thinkTaps)
    }
}
