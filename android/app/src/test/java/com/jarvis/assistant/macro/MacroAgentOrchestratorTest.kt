package com.jarvis.assistant.macro

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.autoreply.JarvisNotificationListenerService
import com.jarvis.assistant.data.ContactRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric verification suite for Phase 2: Sequential Multi-Step Macro Agent Orchestrator.
 * Covers:
 * - Decoupled `MacroPlannerProvider` swappability (simulating a local offline Gemma 4 provider)
 * - Structured JSON plan parsing & deterministic fallback decomposition
 * - Deterministic `MacroSafetyGate` enforcement (`SEND_MESSAGE`, `DELETE`, `PAYMENT_UPI`, `CALL_UNKNOWN`)
 * - Closed-loop Accessibility-first verification, Vision fallback escalation, banking Vision block & retries
 * - Confirmation Sheet flows (`Confirm` with edited draft, `Skip Step`, `Cancel All`, auto-pause timeout, kill-switch)
 * - Atomic `MacroExecutionLock` deferral and lock-release queue draining in `JarvisNotificationListenerService`
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MacroAgentOrchestratorTest {

    private lateinit var context: Context

    private val sampleContacts = listOf(
        ContactRecord(id = "c1", name = "Rahul Sharma", phone = "+919876543210", nickname = "Rahul"),
        ContactRecord(id = "c2", name = "Mom", phone = "+919900112233")
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MacroAgentOrchestrator.resetForTesting()
        JarvisNotificationListenerService.clearDeferredAccessibilityRepliesForTesting()
    }

    @After
    fun tearDown() {
        MacroAgentOrchestrator.resetForTesting()
        JarvisNotificationListenerService.clearDeferredAccessibilityRepliesForTesting()
    }

    @Test
    fun decoupledProviderSwap_customOfflineGemmaProviderPlansWithoutGemini() = runBlocking {
        var capturedRequest: MacroPlanningRequest? = null
        val fakeOfflineGemmaProvider = object : MacroPlannerProvider {
            override val providerId: String = "gemma4_litert_local"
            override suspend fun generatePlanJson(request: MacroPlanningRequest): MacroPlanningResponse {
                capturedRequest = request
                val json = """
                    ```json
                    {
                      "summary": "Draft WhatsApp message and open YouTube",
                      "steps": [
                        {
                          "stepId": "step_1",
                          "targetApp": "WhatsApp",
                          "actionType": "DRAFT_MESSAGE",
                          "targetQuery": "Rahul",
                          "payload": "Meeting at 5pm",
                          "requiresUserConfirmation": true,
                          "expectedPostCondition": "WhatsApp draft ready"
                        },
                        {
                          "stepId": "step_2",
                          "targetApp": "YouTube",
                          "actionType": "OPEN_APP",
                          "targetQuery": "YouTube",
                          "payload": "",
                          "requiresUserConfirmation": false,
                          "expectedPostCondition": "YouTube open"
                        }
                      ]
                    }
                    ```
                """.trimIndent()
                return MacroPlanningResponse(
                    rawJson = json,
                    providerId = providerId,
                    modelId = "gemma-4-local-int4",
                    succeeded = true
                )
            }
        }

        val planner = MacroTaskPlanner(context, plannerProvider = fakeOfflineGemmaProvider)
        val plan = planner.planCommand("Draft message to Rahul on WhatsApp then open YouTube")

        assertNotNull(capturedRequest)
        assertEquals(2, plan.steps.size)
        assertEquals(MacroActionType.DRAFT_MESSAGE, plan.steps[0].actionType)
        // Deterministic safety gate ensures DRAFT_MESSAGE auto-executes even if LLM over-flagged it
        assertFalse(plan.steps[0].requiresUserConfirmation)
        assertEquals(MacroActionType.OPEN_APP, plan.steps[1].actionType)
        assertFalse(plan.steps[1].requiresUserConfirmation)
    }

    @Test
    fun twoStepMacroWebGrounding_fetchesPlainTextFactsFirstAndInjectsIntoJsonRequest() = runBlocking {
        var resolvedQueries = 0
        var capturedRequest: MacroPlanningRequest? = null

        val fakePlannerProvider = object : MacroPlannerProvider {
            override val providerId: String = "test_two_step_provider"
            override suspend fun generatePlanJson(request: MacroPlanningRequest): MacroPlanningResponse {
                capturedRequest = request
                val json = """
                    {
                      "summary": "Send Kolkata weather update to Rahul",
                      "steps": [
                        {
                          "stepId": "step_1",
                          "targetApp": "WhatsApp",
                          "actionType": "DRAFT_MESSAGE",
                          "targetQuery": "Rahul",
                          "payload": "Kolkata weather today is 29C and clear.",
                          "requiresUserConfirmation": false,
                          "expectedPostCondition": "Draft ready"
                        }
                      ]
                    }
                """.trimIndent()
                return MacroPlanningResponse(
                    rawJson = json,
                    providerId = providerId,
                    modelId = "gemini-3.8-flash",
                    succeeded = true
                )
            }
        }

        val planner = MacroTaskPlanner(
            appContext = context,
            plannerProvider = fakePlannerProvider,
            webFactResolver = { q ->
                resolvedQueries++
                "Kolkata live temperature is 29C for query: $q"
            }
        )

        // Fresh-info command triggers Step 1 web facts before Step 2 JSON planning
        val plan = planner.planCommand("Check Kolkata weather today and draft WhatsApp message to Rahul")
        assertEquals(1, resolvedQueries)
        assertNotNull(capturedRequest)
        assertTrue(capturedRequest!!.webFacts.contains("Kolkata live temperature is 29C"))
        assertTrue(capturedRequest!!.userPrompt.contains("VERIFIED LIVE WEB FACTS:"))
        assertEquals(1, plan.steps.size)

        // Non-web command skips Step 1 web pre-fetch completely
        planner.planCommand("Open YouTube and search Lo-Fi beats")
        assertEquals(1, resolvedQueries)
    }

    @Test
    fun deterministicFallbackPlan_parsesCompoundHinglishCommandSafely() {
        val plan = MacroPromptContract.buildDeterministicFallbackPlan(
            originalCommand = "WhatsApp par Rahul ko message draft karo, phir YouTube khol kar Lo-Fi chalao, aur Notes me kal ka task likh do",
            contacts = sampleContacts
        )
        assertTrue(plan.steps.size >= 3)
        assertEquals(MacroActionType.DRAFT_MESSAGE, plan.steps[0].actionType)
        assertEquals("Rahul Sharma", plan.steps[0].resolvedRecipient)
        assertFalse(plan.steps[0].requiresUserConfirmation)
        assertTrue(plan.steps.any { it.targetApp.equals("YouTube", ignoreCase = true) })
        assertTrue(plan.steps.any { it.targetApp.equals("Notes", ignoreCase = true) })
    }

    @Test
    fun safetyGate_deterministicallyFlagsHighImpactActionsEvenWhenLlmUnderFlags() {
        val sendStep = MacroStep(
            targetApp = "WhatsApp",
            actionType = MacroActionType.SEND_MESSAGE,
            targetQuery = "Rahul",
            payload = "On my way",
            requiresUserConfirmation = false
        )
        val sendGate = MacroSafetyGate.evaluate(sendStep, sampleContacts)
        assertTrue(sendGate.requiresConfirmation)
        assertEquals(MacroRiskCategory.SEND_MESSAGE, sendGate.riskCategory)

        val deleteStep = MacroStep(
            targetApp = "Files",
            actionType = MacroActionType.FIND_AND_TAP,
            targetQuery = "Delete permanently",
            requiresUserConfirmation = false
        )
        val deleteGate = MacroSafetyGate.evaluate(deleteStep, sampleContacts)
        assertTrue(deleteGate.requiresConfirmation)
        assertEquals(MacroRiskCategory.DELETE, deleteGate.riskCategory)

        val upiStep = MacroStep(
            targetApp = "PhonePe",
            actionType = MacroActionType.FIND_AND_TAP,
            targetQuery = "Pay ₹500",
            requiresUserConfirmation = false
        )
        val upiGate = MacroSafetyGate.evaluate(upiStep, sampleContacts)
        assertTrue(upiGate.requiresConfirmation)
        assertEquals(MacroRiskCategory.PAYMENT_UPI, upiGate.riskCategory)

        val unknownCallStep = MacroStep(
            targetApp = "Phone",
            actionType = MacroActionType.FIND_AND_TAP,
            targetQuery = "Call +919111222333",
            requiresUserConfirmation = false
        )
        val unknownCallGate = MacroSafetyGate.evaluate(unknownCallStep, sampleContacts)
        assertTrue(unknownCallGate.requiresConfirmation)
        assertEquals(MacroRiskCategory.CALL_UNKNOWN, unknownCallGate.riskCategory)

        val knownCallStep = MacroStep(
            targetApp = "Phone",
            actionType = MacroActionType.FIND_AND_TAP,
            targetQuery = "Call Rahul",
            resolvedRecipient = "Rahul Sharma",
            resolvedPhone = "+919876543210",
            requiresUserConfirmation = false
        )
        val knownCallGate = MacroSafetyGate.evaluate(knownCallStep, sampleContacts)
        assertFalse(knownCallGate.requiresConfirmation)

        // Voice kill-switch checks
        assertTrue(MacroSafetyGate.isVoiceKillSwitch("Stop"))
        assertTrue(MacroSafetyGate.isVoiceKillSwitch("JARVIS cancel macro"))
        assertTrue(MacroSafetyGate.isVoiceKillSwitch("Ruk jao"))
        assertFalse(MacroSafetyGate.isVoiceKillSwitch("Open YouTube and play music"))
    }

    @Test
    fun closedLoopExecutor_usesAccessibilityFirstAndVisionFallbackOnlyWhenUnlabelledAndNonBanking() = runBlocking {
        // 1. Accessibility succeeds -> zero Vision calls
        val a11yBackend = FakeMacroStepBackend(
            currentPkg = "com.google.android.youtube",
            labels = listOf("Search", "Lo-Fi"),
            clickSucceeds = true
        )
        val a11yExecutor = MacroStepExecutor(a11yBackend, maxRetries = 2, baseBackoffMs = 5L, postActionSettleMs = 5L)
        val a11yRes = a11yExecutor.executeStepClosedLoop(
            MacroStep(
                targetApp = "YouTube",
                actionType = MacroActionType.FIND_AND_TAP,
                targetQuery = "Play",
                expectedPostCondition = "Lo-Fi"
            )
        )
        assertTrue(a11yRes.success)
        assertFalse(a11yRes.usedVisionFallback)
        assertEquals(0, a11yBackend.visionCalls)

        // 2. Unlabelled custom UI in non-banking app -> escalates to Vision fallback cleanly
        val customUiBackend = FakeMacroStepBackend(
            currentPkg = "com.example.canvasplayer",
            labels = emptyList(),
            clickSucceeds = false,
            clickNeedsVision = true,
            visionLocateResult = VisionLocatorResult(found = true, xNormalized = 500f, yNormalized = 400f, summary = "Play icon")
        )
        val visionExecutor = MacroStepExecutor(customUiBackend, maxRetries = 1, baseBackoffMs = 5L, postActionSettleMs = 5L)
        val visionRes = visionExecutor.executeStepClosedLoop(
            MacroStep(
                targetApp = "CanvasPlayer",
                actionType = MacroActionType.FIND_AND_TAP,
                targetQuery = "Play icon",
                expectedPostCondition = "Playing"
            )
        )
        assertTrue(visionRes.success)
        assertTrue(visionRes.usedVisionFallback)
        assertEquals(1, customUiBackend.visionCalls)
        assertEquals(1, customUiBackend.coordinateTaps)

        // 3. Banking/UPI app -> Vision screenshot fallback is strictly BLOCKED
        val bankingBackend = FakeMacroStepBackend(
            currentPkg = "com.phonepe.app",
            labels = emptyList(),
            clickSucceeds = false,
            clickNeedsVision = true,
            visionLocateResult = VisionLocatorResult(found = true, xNormalized = 500f, yNormalized = 500f)
        )
        val bankingExecutor = MacroStepExecutor(bankingBackend, maxRetries = 1, baseBackoffMs = 5L, postActionSettleMs = 5L)
        val bankingRes = bankingExecutor.executeStepClosedLoop(
            MacroStep(
                targetApp = "PhonePe",
                actionType = MacroActionType.FIND_AND_TAP,
                targetQuery = "Confirm",
                expectedPostCondition = "Done"
            )
        )
        assertFalse(bankingRes.success)
        assertEquals(0, bankingBackend.screenshotCalls)
        assertEquals(0, bankingBackend.visionCalls)
    }

    @Test
    fun orchestrator_supportsConfirmWithEditedDraft_SkipStep_CancelAll_AndAutoPauseTimeout() = runBlocking {
        val backend = FakeMacroStepBackend(currentPkg = "com.whatsapp", labels = listOf("Rahul"))
        val executor = MacroStepExecutor(backend, maxRetries = 1, baseBackoffMs = 5L, postActionSettleMs = 5L)
        val orchestrator = MacroAgentOrchestrator(
            appContext = context,
            plannerProvider = NoopPlannerProvider(),
            stepExecutor = executor,
            notificationController = null,
            contactsProvider = { sampleContacts },
            dispatcher = Dispatchers.Default,
            confirmationTimeoutMs = 5_000L,
            terminalAutoClearMs = 0L
        )

        val plan = MacroPlan(
            originalCommand = "Send message to Rahul then delete old draft then open YouTube",
            summary = "3-step confirmation test",
            steps = listOf(
                MacroStep(
                    stepId = "s1",
                    targetApp = "WhatsApp",
                    actionType = MacroActionType.SEND_MESSAGE,
                    targetQuery = "Rahul",
                    resolvedRecipient = "Rahul Sharma",
                    resolvedPhone = "+919876543210",
                    payload = "Original draft",
                    requiresUserConfirmation = true,
                    riskCategory = MacroRiskCategory.SEND_MESSAGE,
                    expectedPostCondition = "WhatsApp"
                ),
                MacroStep(
                    stepId = "s2",
                    targetApp = "Notes",
                    actionType = MacroActionType.FIND_AND_TAP,
                    targetQuery = "Delete all notes",
                    requiresUserConfirmation = true,
                    riskCategory = MacroRiskCategory.DELETE,
                    expectedPostCondition = "Deleted"
                ),
                MacroStep(
                    stepId = "s3",
                    targetApp = "YouTube",
                    actionType = MacroActionType.OPEN_APP,
                    targetQuery = "YouTube",
                    expectedPostCondition = "YouTube"
                )
            )
        )

        val job = orchestrator.startPlan(plan)

        // Step 1 halts for confirmation -> confirm with EDITED payload
        waitForConfirmationStep(orchestrator, "s1")
        assertEquals("s1", orchestrator.state.value.pendingConfirmation?.stepId)
        assertFalse(MacroExecutionLock.isActiveNow())
        assertTrue(orchestrator.submitConfirmation(MacroConfirmationDecision.CONFIRM, editedPayload = "Edited safe message!"))

        // Step 2 (DELETE) halts for confirmation -> SKIP step
        waitForConfirmationStep(orchestrator, "s2")
        assertEquals("s2", orchestrator.state.value.pendingConfirmation?.stepId)
        assertTrue(orchestrator.submitConfirmation(MacroConfirmationDecision.SKIP))

        // Step 3 (OPEN_APP YouTube) auto-executes and plan finishes cleanly
        job.join()
        assertEquals(MacroExecutionPhase.COMPLETED, orchestrator.state.value.phase)
        assertEquals("Edited safe message!", backend.lastSentMessage)
        assertEquals(2, orchestrator.state.value.completedStepsCount)
        assertEquals(1, orchestrator.state.value.skippedStepsCount)
        assertFalse(MacroExecutionLock.isActiveNow())
    }

    @Test
    fun orchestrator_cancelAllAtConfirmationAbortsRemainingStepsImmediately() = runBlocking {
        val backend = FakeMacroStepBackend(currentPkg = "com.whatsapp", labels = listOf("Rahul"))
        val orchestrator = MacroAgentOrchestrator(
            appContext = context,
            plannerProvider = NoopPlannerProvider(),
            stepExecutor = MacroStepExecutor(backend, maxRetries = 0, baseBackoffMs = 5L, postActionSettleMs = 5L),
            notificationController = null,
            contactsProvider = { sampleContacts },
            dispatcher = Dispatchers.Default,
            confirmationTimeoutMs = 5_000L,
            terminalAutoClearMs = 0L
        )
        val plan = MacroPlan(
            originalCommand = "Delete notes then open YouTube",
            summary = "Cancel All test",
            steps = listOf(
                MacroStep(
                    stepId = "del_1",
                    targetApp = "Notes",
                    actionType = MacroActionType.FIND_AND_TAP,
                    targetQuery = "Delete note",
                    requiresUserConfirmation = true,
                    riskCategory = MacroRiskCategory.DELETE
                ),
                MacroStep(
                    stepId = "yt_2",
                    targetApp = "YouTube",
                    actionType = MacroActionType.OPEN_APP,
                    targetQuery = "YouTube"
                )
            )
        )
        val job = orchestrator.startPlan(plan)
        waitForConfirmationStep(orchestrator, "del_1")
        assertTrue(orchestrator.submitConfirmation(MacroConfirmationDecision.CANCEL_ALL))
        job.join()
        assertEquals(MacroExecutionPhase.CANCELLED, orchestrator.state.value.phase)
        assertEquals(0, orchestrator.state.value.completedStepsCount)
        assertEquals("com.whatsapp", backend.currentPkg)
        assertFalse(MacroExecutionLock.isActiveNow())
    }

    @Test
    fun orchestrator_autoPausesAfterConfirmationTimeoutWithoutAutoExecuting() = runBlocking {
        val backend = FakeMacroStepBackend(currentPkg = "com.whatsapp", labels = listOf("Rahul"))
        val orchestrator = MacroAgentOrchestrator(
            appContext = context,
            plannerProvider = NoopPlannerProvider(),
            stepExecutor = MacroStepExecutor(backend, maxRetries = 0, baseBackoffMs = 5L, postActionSettleMs = 5L),
            notificationController = null,
            contactsProvider = { sampleContacts },
            dispatcher = Dispatchers.Default,
            confirmationTimeoutMs = 120L,
            terminalAutoClearMs = 0L
        )

        val plan = MacroPlan(
            originalCommand = "Send WhatsApp message",
            summary = "Timeout safety test",
            steps = listOf(
                MacroStep(
                    stepId = "s1",
                    targetApp = "WhatsApp",
                    actionType = MacroActionType.SEND_MESSAGE,
                    targetQuery = "Rahul",
                    payload = "Should not auto send",
                    requiresUserConfirmation = true,
                    riskCategory = MacroRiskCategory.SEND_MESSAGE
                )
            )
        )

        orchestrator.startPlan(plan)
        waitForPhase(orchestrator, MacroExecutionPhase.PAUSED)

        // Confirmed: did NOT auto-send on timeout, lock is released
        assertEquals("", backend.lastSentMessage)
        assertFalse(MacroExecutionLock.isActiveNow())

        // Instant kill-switch cleans up immediately
        assertTrue(orchestrator.cancelActiveMacro("Cancelled by test"))
        assertEquals(MacroExecutionPhase.CANCELLED, orchestrator.state.value.phase)
        assertFalse(MacroExecutionLock.isActiveNow())
    }

    @Test
    fun executionLock_defersAccessibilityAutoReplyFallbackAndDrainsOnRelease() {
        val lockToken = MacroExecutionLock.acquire("test_macro")
        assertTrue(MacroExecutionLock.isMacroExecutionActive.value)

        // Accessibility fallback must defer cleanly instead of running while macro holds the lock
        val immediateResult = JarvisNotificationListenerService.tryAccessibilityReplyFallback(
            notificationKey = "0|com.whatsapp|101|null|10001",
            replyText = "Hey, Rupam is busy right now and will get back to you soon."
        )
        assertFalse(immediateResult)
        assertEquals(1, JarvisNotificationListenerService.pendingDeferredAccessibilityReplyCount())

        // Attempting to flush while still locked must keep entry queued
        assertEquals(0, JarvisNotificationListenerService.flushDeferredAccessibilityReplies())
        assertEquals(1, JarvisNotificationListenerService.pendingDeferredAccessibilityReplyCount())

        // Release macro lock -> listener triggers & deferred queue drains cleanly
        val drained = mutableListOf<Pair<String, String>>()
        MacroExecutionLock.release(lockToken)
        assertFalse(MacroExecutionLock.isMacroExecutionActive.value)

        val flushedCount = JarvisNotificationListenerService.flushDeferredAccessibilityReplies { key, text ->
            drained.add(key to text)
            true
        }
        assertEquals(1, flushedCount)
        assertEquals(1, drained.size)
        assertEquals("0|com.whatsapp|101|null|10001", drained[0].first)
        assertEquals(0, JarvisNotificationListenerService.pendingDeferredAccessibilityReplyCount())
    }

    private suspend fun waitForPhase(
        orchestrator: MacroAgentOrchestrator,
        target: MacroExecutionPhase
    ) {
        withTimeout(3_000L) {
            while (orchestrator.state.value.phase != target) {
                delay(15L)
            }
        }
    }

    private suspend fun waitForConfirmationStep(
        orchestrator: MacroAgentOrchestrator,
        stepId: String
    ) {
        withTimeout(3_000L) {
            while (
                orchestrator.state.value.phase != MacroExecutionPhase.AWAITING_CONFIRMATION ||
                orchestrator.state.value.pendingConfirmation?.stepId != stepId
            ) {
                delay(15L)
            }
        }
    }

    private class NoopPlannerProvider : MacroPlannerProvider {
        override val providerId: String = "noop_test_provider"
        override suspend fun generatePlanJson(request: MacroPlanningRequest): MacroPlanningResponse {
            return MacroPlanningResponse(providerId = providerId, succeeded = false)
        }
    }

    private class FakeMacroStepBackend(
        var currentPkg: String = "com.jarvis.assistant",
        var labels: List<String> = listOf("Home"),
        var clickSucceeds: Boolean = true,
        var clickNeedsVision: Boolean = false,
        var visionLocateResult: VisionLocatorResult = VisionLocatorResult(found = false)
    ) : MacroStepBackend {
        var screenshotCalls = 0
        var visionCalls = 0
        var coordinateTaps = 0
        var lastSentMessage = ""
        private var uiMutationCounter = 0

        override suspend fun inspectAccessibilityScreen(): AccessibilityScreenState {
            return AccessibilityScreenState(
                packageName = currentPkg,
                elementLabels = labels + if (uiMutationCounter > 0) listOf("state_$uiMutationCounter") else emptyList()
            )
        }

        override suspend fun launchApp(targetApp: String): BackendActionOutcome {
            uiMutationCounter++
            currentPkg = when (targetApp.lowercase()) {
                "youtube" -> "com.google.android.youtube"
                "whatsapp" -> "com.whatsapp"
                else -> "com.example.${targetApp.lowercase()}"
            }
            labels = listOf(targetApp)
            return BackendActionOutcome(true, "Opened $targetApp")
        }

        override suspend fun resolveExpectedPackage(targetApp: String): String? = when (targetApp.lowercase()) {
            "youtube" -> "com.google.android.youtube"
            "whatsapp" -> "com.whatsapp"
            else -> null
        }

        override suspend fun clickByAccessibilityText(query: String): BackendActionOutcome {
            if (clickSucceeds) {
                uiMutationCounter++
                return BackendActionOutcome(true, "Clicked $query")
            }
            return BackendActionOutcome(false, "Element not found", needsVisionFallback = clickNeedsVision)
        }

        override suspend fun tapNormalizedCoordinates(xNorm: Float, yNorm: Float): BackendActionOutcome {
            coordinateTaps++
            uiMutationCounter++
            labels = listOf("Playing")
            return BackendActionOutcome(true, "Tapped ($xNorm, $yNorm)")
        }

        override suspend fun inputText(targetApp: String, targetQuery: String, payload: String): BackendActionOutcome {
            uiMutationCounter++
            labels = listOf(payload)
            return BackendActionOutcome(true, "Typed $payload")
        }

        override suspend fun scrollScreen(direction: String): BackendActionOutcome {
            uiMutationCounter++
            return BackendActionOutcome(true, "Scrolled $direction")
        }

        override suspend fun draftMessageWithoutSending(
            platform: String,
            recipient: String,
            phone: String,
            message: String
        ): BackendActionOutcome {
            uiMutationCounter++
            labels = listOf(recipient, message)
            return BackendActionOutcome(true, "Drafted for $recipient")
        }

        override suspend fun sendMessageAfterConfirmation(
            platform: String,
            recipient: String,
            phone: String,
            message: String
        ): BackendActionOutcome {
            uiMutationCounter++
            lastSentMessage = message
            labels = listOf(recipient, message)
            return BackendActionOutcome(true, "Sent to $recipient")
        }

        override suspend fun captureScreenshotBase64(): String? {
            screenshotCalls++
            return "ZmFrZV9qcGVn"
        }

        override suspend fun locateOrVerifyWithVision(
            screenshotBase64: String,
            step: MacroStep,
            mode: String
        ): VisionLocatorResult {
            visionCalls++
            return visionLocateResult
        }
    }
}
