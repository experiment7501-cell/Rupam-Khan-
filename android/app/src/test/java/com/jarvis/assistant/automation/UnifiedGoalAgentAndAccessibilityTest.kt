package com.jarvis.assistant.automation

import android.content.Intent
import com.jarvis.assistant.pcautomation.ThreeTierPcSafetyGuard
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.HumanSpokenErrorFormatter
import com.jarvis.assistant.voice.PendingRetryKind
import com.jarvis.assistant.voice.PendingRetryQueue
import com.jarvis.assistant.voice.PendingRetryTrigger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UnifiedGoalAgentAndAccessibilityTest {

    private class FakeGestureBackend(
        private val snapshotProvider: () -> GroundedScreenSnapshot
    ) : GestureDispatchBackend {
        var tapCount = 0

        override suspend fun dispatchPath(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            durationMs: Long
        ): Boolean {
            tapCount++
            return true
        }

        override suspend fun dispatchPinch(
            centerX: Float,
            centerY: Float,
            zoomIn: Boolean,
            durationMs: Long
        ): Boolean = true

        override fun performGlobal(globalAction: Int): Boolean = true

        override fun clearAndSetText(targetText: String, newText: String): Boolean = true

        override fun captureSnapshot(): GroundedScreenSnapshot = snapshotProvider()

        override fun launchIntent(intent: Intent): Boolean = false
    }

    private fun makeScreen(
        pkg: String,
        sig: String,
        elements: List<GroundedUiElement>
    ): GroundedScreenSnapshot {
        return GroundedScreenSnapshot(
            packageName = pkg,
            widthPx = 1080,
            heightPx = 2400,
            elements = elements,
            fingerprint = ScreenFingerprint(
                packageName = pkg,
                activityHint = "Main",
                elementCount = elements.size,
                signatureHash = sig,
                capturedAtMs = 1_000L
            )
        )
    }

    private fun makeElement(id: Int, label: String, clickable: Boolean = true): GroundedUiElement {
        return GroundedUiElement(
            id = id,
            text = label,
            contentDescription = label,
            className = "android.widget.Button",
            viewId = "id_$id",
            centerX = 200 + id * 50,
            centerY = 400 + id * 50,
            left = 100,
            top = 350,
            right = 500,
            bottom = 450,
            isClickable = clickable,
            isEditable = false,
            isScrollable = false
        )
    }

    @Test
    fun humanSpokenErrorFormatter_zeroJargonAndNaturalVoiceConfirmation() {
        val quotaMsgHi = HumanSpokenErrorFormatter.toPlainSpokenMessage("HTTP 429 quota exceeded", "hinglish", retryQueued = true, waitSec = 30)
        assertFalse(quotaMsgHi.contains("429"))
        assertFalse(quotaMsgHi.lowercase().contains("http"))
        assertFalse(quotaMsgHi.lowercase().contains("quota"))
        assertTrue(quotaMsgHi.contains("30"))

        val authMsgEn = HumanSpokenErrorFormatter.toPlainSpokenMessage("401 invalid API key", "english")
        assertFalse(authMsgEn.contains("401"))
        assertFalse(authMsgEn.lowercase().contains("api key"))

        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("yes, do it"))
        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("haan kar do"))
        assertTrue(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("hya kore dao"))
        assertFalse(HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation("nahi mat karo"))

        assertTrue(HumanSpokenErrorFormatter.isNegativeVoiceConfirmation("nahi rehne do"))
        assertTrue(HumanSpokenErrorFormatter.isNegativeVoiceConfirmation("cancel"))
        assertTrue(HumanSpokenErrorFormatter.isNegativeVoiceConfirmation("koro na"))

        assertEquals(0, HumanSpokenErrorFormatter.parseSpokenChoiceIndex("pehla wala", 3))
        assertEquals(1, HumanSpokenErrorFormatter.parseSpokenChoiceIndex("doosra option", 3))
        assertEquals(2, HumanSpokenErrorFormatter.parseSpokenChoiceIndex("third one", 3))
        assertNull(HumanSpokenErrorFormatter.parseSpokenChoiceIndex("third one", 2))

        val spokenChoices = HumanSpokenErrorFormatter.formatSpokenChoices(
            listOf("Alpha", "Beta", "Gamma", "Delta"),
            language = "english"
        )
        assertTrue(spokenChoices.contains("Alpha"))
        assertTrue(spokenChoices.contains("Gamma"))
        assertFalse(spokenChoices.contains("Delta"))

        assertTrue(HumanSpokenErrorFormatter.isHardSecurityWall("Enter UPI OTP screen"))
        assertFalse(HumanSpokenErrorFormatter.isHardSecurityWall("Search button not visible"))
    }

    @Test
    fun pendingRetryQueue_enforcesAllowlistDedupeTtlSingleAttemptAndPersistence() {
        val tempDir = Files.createTempDirectory("jarvis_retry_test").toFile()
        val file = File(tempDir, "retries.json")
        try {
            val wakes = mutableListOf<Pair<PendingRetryTrigger, Long>>()
            val queue = PendingRetryQueue(
                persistenceFile = file,
                maxEntries = 5,
                ttlMs = 15L * 60_000L,
                onScheduleWake = { trig, delay -> wakes.add(trig to delay) }
            )
            val now = 100_000L

            // Strictly reject mutating / destructive actions
            assertNull(queue.enqueueIfAllowed(PendingRetryKind.PHONE_CALL, "call mom", PendingRetryTrigger.NETWORK_ONLINE, nowMs = now))
            assertNull(queue.enqueueIfAllowed(PendingRetryKind.SEND_MESSAGE, "hi", PendingRetryTrigger.NETWORK_ONLINE, nowMs = now))
            assertNull(queue.enqueueIfAllowed(PendingRetryKind.ORDER_OR_PAYMENT, "shoes", PendingRetryTrigger.COOLDOWN_END, nowMs = now))
            assertNull(queue.enqueueIfAllowed(PendingRetryKind.FILE_MUTATION, "delete", PendingRetryTrigger.COOLDOWN_END, nowMs = now))
            assertNull(queue.enqueueIfAllowed(PendingRetryKind.DESTRUCTIVE_ACTION, "wipe", PendingRetryTrigger.COOLDOWN_END, nowMs = now))
            assertEquals(0, queue.activeCount(now))

            // Allow & dedupe read-only lookup
            val e1 = queue.enqueueIfAllowed(PendingRetryKind.WEB_SEARCH, "Weather in Kolkata", PendingRetryTrigger.NETWORK_ONLINE, nowMs = now)
            val e2 = queue.enqueueIfAllowed(PendingRetryKind.WEB_SEARCH, "  weather in kolkata ", PendingRetryTrigger.NETWORK_ONLINE, nowMs = now + 500L)
            assertNotNull(e1)
            assertEquals(e1!!.retryId, e2!!.retryId)
            assertEquals(1, queue.activeCount(now + 500L))

            // Cooldown retry triggers single-shot wake callback
            val c1 = queue.enqueueIfAllowed(
                PendingRetryKind.INFO_LOOKUP,
                "train status",
                PendingRetryTrigger.COOLDOWN_END,
                cooldownDelayMs = 60_000L,
                nowMs = now
            )
            assertNotNull(c1)
            assertEquals(1, wakes.size)
            assertEquals(PendingRetryTrigger.COOLDOWN_END, wakes[0].first)
            assertTrue(wakes[0].second >= 60_000L)

            // Network restore drains only NETWORK_ONLINE once
            val dueNet = queue.drainDueEntries(PendingRetryTrigger.NETWORK_ONLINE, now + 1_000L)
            assertEquals(1, dueNet.size)
            assertEquals(1, dueNet[0].attempts)
            assertTrue(queue.drainDueEntries(PendingRetryTrigger.NETWORK_ONLINE, now + 2_000L).isEmpty())

            // Cooldown not due yet before dueAtMs, due once after dueAtMs, then gone
            assertTrue(queue.drainDueEntries(PendingRetryTrigger.COOLDOWN_END, now + 10_000L).isEmpty())
            val dueCool = queue.drainDueEntries(PendingRetryTrigger.COOLDOWN_END, now + 65_000L)
            assertEquals(1, dueCool.size)
            assertTrue(queue.drainDueEntries(PendingRetryTrigger.COOLDOWN_END, now + 70_000L).isEmpty())

            // Expiry check (15m TTL)
            queue.enqueueIfAllowed(PendingRetryKind.WEATHER_LOOKUP, "Delhi weather", PendingRetryTrigger.NETWORK_ONLINE, nowMs = now)
            assertEquals(0, queue.activeCount(now + 15L * 60_000L + 1_000L))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun autonomousAgent_multiTapLocalFallbackAndPartialStatusAndVoiceConfirmation() = runBlocking {
        val screen = makeScreen(
            pkg = "com.example.shop",
            sig = "sig_shop_1",
            elements = listOf(
                makeElement(1, "Shoes"),
                makeElement(2, "Filter")
            )
        )
        val backend = FakeGestureBackend { screen }
        val agent = AndroidAutonomousAgent(
            gestureEngine = UniversalGestureEngine(backend = backend, settleDelayMs = 0L),
            backend = backend,
            planner = object : AgentActionPlanner {
                override suspend fun planNextAction(
                    goal: String,
                    screen: GroundedScreenSnapshot,
                    history: List<String>,
                    apiKey: String
                ): PlannedAgentAction? = null
            }
        )

        // Two distinct local A11y elements on the same screen MUST both be selectable sequentially
        val first = agent.findLocalAccessibilityFallbackAction(
            goal = "shoes filter",
            screen = screen,
            history = emptyList()
        )
        assertNotNull(first)
        assertEquals(1, first!!.targetId)

        val second = agent.findLocalAccessibilityFallbackAction(
            goal = "shoes filter",
            screen = screen,
            history = listOf("tap_element:sig_shop_1:1:ok")
        )
        assertNotNull(second)
        assertEquals(2, second!!.targetId)

        // Step exhaustion with actions executed must report PARTIAL (never fake COMPLETED)
        val screenA = makeScreen("com.example.app", "sig_A", listOf(makeElement(1, "Next")))
        val screenB = makeScreen("com.example.app", "sig_B", listOf(makeElement(2, "Continue")))
        var flip = false
        val flippingBackend = FakeGestureBackend {
            flip = !flip
            if (flip) screenA else screenB
        }
        val loopAgent = AndroidAutonomousAgent(
            gestureEngine = UniversalGestureEngine(backend = flippingBackend, settleDelayMs = 0L),
            backend = flippingBackend,
            planner = object : AgentActionPlanner {
                override suspend fun planNextAction(
                    goal: String,
                    screen: GroundedScreenSnapshot,
                    history: List<String>,
                    apiKey: String
                ): PlannedAgentAction = PlannedAgentAction(action = "tap_element", targetId = screen.elements.first().id, targetText = screen.elements.first().label)
            }
        )
        val partialOutcome = loopAgent.runGoal("finish wizard", apiKey = "AIzaTestKey1234567890123", maxSteps = 2)
        assertFalse(partialOutcome.ok)
        assertEquals("PARTIAL", partialOutcome.status)
        assertEquals(2, partialOutcome.stepsExecuted)

        // Voice confirmation resolves pending Tier-C confirmation using Hinglish phrase
        var confirmNow = 10_000L
        val confirmScreen = makeScreen("com.example.shop", "sig_pay", listOf(makeElement(1, "Place Order")))
        val confirmBackend = FakeGestureBackend { confirmScreen }
        val confirmAgent = AndroidAutonomousAgent(
            gestureEngine = UniversalGestureEngine(backend = confirmBackend, settleDelayMs = 0L),
            backend = confirmBackend,
            planner = object : AgentActionPlanner {
                override suspend fun planNextAction(
                    goal: String,
                    screen: GroundedScreenSnapshot,
                    history: List<String>,
                    apiKey: String
                ): PlannedAgentAction = PlannedAgentAction(action = "tap_element", targetId = 1, targetText = "Place Order")
            },
            clockMs = { confirmNow }
        )
        val paused = confirmAgent.runGoal("place order", apiKey = "AIzaTestKey1234567890123")
        assertEquals("AWAITING_CONFIRMATION", paused.status)
        assertEquals(120_000L, AndroidAutonomousAgent.TIER_C_TTL_MS)
        assertEquals(120_000L, ThreeTierPcSafetyGuard.CONFIRMATION_TTL_MS)
        val voiceConfirmed = confirmAgent.resolvePendingConfirmationByVoice("haan kar do")
        assertNotNull(voiceConfirmed)
        assertTrue(voiceConfirmed!!.ok)
        assertEquals("COMPLETED", voiceConfirmed.status)
        assertEquals(1, confirmBackend.tapCount)
    }

    @Test
    fun skillCache_persistsParameterizedPatternsAndScrubsSecrets() {
        val tempDir = Files.createTempDirectory("jarvis_skill_test").toFile()
        val file = File(tempDir, "skills.json")
        try {
            val writer = ProceduralSkillCache(maxEntries = 30, persistenceFile = file)
            writer.putVerified(
                goal = "search 'blue shoes' on 9876543210",
                appHint = "com.example.shop",
                steps = listOf(
                    PlannedAgentAction(action = "clear_and_type", targetText = "Search", text = "secret_value"),
                    PlannedAgentAction(action = "tap_element", targetId = 3, targetText = "Go")
                )
            )
            assertTrue(file.exists())

            val reader = ProceduralSkillCache(maxEntries = 30, persistenceFile = file)
            val hit = reader.lookup("search 'red shirt' on 1234567890", "com.example.shop")
            assertNotNull(hit)
            assertEquals(2, hit!!.size)
            assertEquals("", hit[0].text)
            assertEquals("Go", hit[1].targetText)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun activeChatTurn_doesNotPauseForegroundToolResolution_andPersonalityExposesControlTools() {
        GeminiModelResolver.beginUserChatTurn()
        try {
            assertTrue(GeminiModelResolver.isBackgroundLlmPaused())
            // Blank/invalid key returns emptyList cleanly without throwing or returning paused error
            assertTrue(GeminiModelResolver.resolveForegroundToolModels(null, "").isEmpty())
        } finally {
            GeminiModelResolver.endUserChatTurn()
        }

        val allDecls = JSONArray()
            .put(JSONObject().put("name", "control_macro_execution"))
            .put(JSONObject().put("name", "run_pc_chain"))
            .put(JSONObject().put("name", "pc_companion_execute"))
            .put(JSONObject().put("name", "android_autonomous_goal"))

        val liveFiltered = AssistantPersonality.filterDeclarationsByIntent(
            allDecls = allDecls,
            queryHint = "stop",
            isLiveVoice = true,
            pcConnected = true
        )
        val liveNames = (0 until liveFiltered.length()).map { liveFiltered.getJSONObject(it).getString("name") }.toSet()
        assertTrue("control_macro_execution" in liveNames)
        assertTrue("run_pc_chain" in liveNames)
        assertTrue("pc_companion_execute" in liveNames)

        val chatFiltered = AssistantPersonality.filterDeclarationsByIntent(
            allDecls = allDecls,
            queryHint = "mere liye check karo aur batao",
            isLiveVoice = false,
            pcConnected = false
        )
        val chatNames = (0 until chatFiltered.length()).map { chatFiltered.getJSONObject(it).getString("name") }.toSet()
        assertTrue("android_autonomous_goal" in chatNames)
        assertTrue("control_macro_execution" in chatNames)
        assertEquals(120, UniversalScreenGrounder.MAX_ELEMENTS)
        assertEquals(32, AndroidVisionSomEngine.MAX_SOM_TAGS)
    }
}
