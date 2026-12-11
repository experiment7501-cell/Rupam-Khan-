package com.jarvis.assistant.macro

import android.content.Context
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.JarvisVaultDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * Closed-Loop Sequential Multi-Step Macro Agent Orchestrator.
 *
 * Strictly decoupled from any specific LLM SDK or API transport:
 * - Depends ONLY on `MacroPlannerProvider`, `MacroTaskPlanner`, `MacroSafetyGate`,
 *   `MacroStepExecutor`, `MacroExecutionLock`, and `MacroNotificationController`.
 * - Executes steps strictly sequentially inside a single foreground coroutine with max 2 retries
 *   and Accessibility-first + Vision-fallback closed-loop verification.
 * - Enforces `MacroSafetyGate` ONLY for user-initiated Macro steps (never background Auto-Reply).
 * - Automatically pauses after 60s if a high-impact confirmation prompt is unanswered (never auto-runs).
 * - Holds `MacroExecutionLock` ONLY during active UI automation, releasing immediately on pause,
 *   confirmation wait, completion, or instant kill-switch cancel.
 */
class MacroAgentOrchestrator internal constructor(
    private val appContext: Context,
    private val plannerProvider: MacroPlannerProvider,
    private val stepExecutor: MacroStepExecutor,
    private val notificationController: MacroNotificationController?,
    private val contactsProvider: () -> List<ContactRecord>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val confirmationTimeoutMs: Long = DEFAULT_CONFIRMATION_TIMEOUT_MS,
    private val terminalAutoClearMs: Long = DEFAULT_TERMINAL_AUTO_CLEAR_MS
) {

    private val planner: MacroTaskPlanner = MacroTaskPlanner(
        appContext = appContext,
        plannerProvider = plannerProvider
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val activeJobRef = AtomicReference<Job?>(null)
    private val autoClearJobRef = AtomicReference<Job?>(null)
    private val pauseGate = MutableStateFlow(false)
    private val pendingConfirmationDeferred = AtomicReference<CompletableDeferred<MacroConfirmationResponse>?>(null)

    private val _state = MutableStateFlow(MacroExecutionState())
    val state: StateFlow<MacroExecutionState> = _state.asStateFlow()

    val activeProviderId: String
        get() = plannerProvider.providerId

    /**
     * Plans a compound command via the configured `MacroPlannerProvider` and immediately
     * launches sequential execution in the orchestrator coroutine.
     */
    suspend fun startCommand(
        command: String,
        prestructuredSteps: JSONArray? = null,
        summary: String = ""
    ): JSONObject {
        val cleanCmd = command.trim()
        if (cleanCmd.isEmpty() && (prestructuredSteps == null || prestructuredSteps.length() == 0)) {
            return JSONObject()
                .put("ok", false)
                .put("error", "Missing compound command for Macro Agent.")
        }

        // Cancel any previously running macro before planning the new one
        cancelActiveMacroInternal(reason = "Replaced by new macro command", emitCancelledState = false)

        publishState(
            MacroExecutionState(
                phase = MacroExecutionPhase.PLANNING,
                statusHeadline = "Planning sequential steps...",
                updatedAtMs = System.currentTimeMillis()
            )
        )

        val plan = runCatching {
            planner.planCommand(
                command = cleanCmd,
                prestructuredSteps = prestructuredSteps,
                providedSummary = summary
            )
        }.getOrElse { err ->
            publishState(
                MacroExecutionState(
                    phase = MacroExecutionPhase.FAILED,
                    statusHeadline = "Could not plan macro",
                    lastError = err.message ?: "Planning error",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            scheduleTerminalClear()
            return JSONObject()
                .put("ok", false)
                .put("error", err.message ?: "Could not build macro plan.")
        }

        if (plan.steps.isEmpty()) {
            publishState(
                MacroExecutionState(
                    phase = MacroExecutionPhase.FAILED,
                    statusHeadline = "No executable steps found",
                    lastError = "Empty plan",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            scheduleTerminalClear()
            return JSONObject()
                .put("ok", false)
                .put("error", "No executable steps could be decomposed from the command.")
        }

        startPlan(plan)

        val confirmCount = plan.steps.count { it.requiresUserConfirmation }
        val spokenSummary = buildString {
            append("Started ${plan.steps.size}-step macro: ${plan.summary}.")
            if (confirmCount > 0) {
                append(" I will ask for your confirmation before $confirmCount high-impact action${if (confirmCount == 1) "" else "s"}.")
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("planId", plan.planId)
            .put("providerId", plannerProvider.providerId)
            .put("stepCount", plan.steps.size)
            .put("confirmationSteps", confirmCount)
            .put("plan", plan.toJson())
            .put("message", spokenSummary)
    }

    /**
     * Launches a pre-built `MacroPlan` in a strictly sequential foreground coroutine.
     */
    fun startPlan(plan: MacroPlan): Job {
        cancelActiveMacroInternal(reason = "Replaced by new plan", emitCancelledState = false)
        autoClearJobRef.getAndSet(null)?.cancel()
        pauseGate.value = false

        val job = scope.launch {
            runPlanSequentially(plan)
        }
        activeJobRef.set(job)
        return job
    }

    fun pause() {
        val current = _state.value
        if (!current.isActive) return
        pauseGate.value = true
        if (current.phase == MacroExecutionPhase.RUNNING) {
            publishState(
                current.copy(
                    phase = MacroExecutionPhase.PAUSED,
                    statusHeadline = "Paused at ${current.stepCounterLabel}",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun resume() {
        val current = _state.value
        if (current.phase == MacroExecutionPhase.PAUSED) {
            pauseGate.value = false
            val step = current.activePlan?.steps?.getOrNull(current.currentStepIndex)
            publishState(
                current.copy(
                    phase = MacroExecutionPhase.RUNNING,
                    statusHeadline = step?.buildCompactLabel() ?: "Resuming macro...",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun togglePause() {
        if (_state.value.phase == MacroExecutionPhase.PAUSED || pauseGate.value) {
            resume()
        } else {
            pause()
        }
    }

    /**
     * Submits user's decision from the in-app Confirmation Sheet or actionable notification.
     */
    fun submitConfirmation(
        decision: MacroConfirmationDecision,
        editedPayload: String? = null
    ): Boolean {
        val deferred = pendingConfirmationDeferred.get()
        if (deferred != null && !deferred.isCompleted) {
            if (deferred.complete(MacroConfirmationResponse(decision = decision, editedPayload = editedPayload))) {
                pendingConfirmationDeferred.compareAndSet(deferred, null)
                val cur = _state.value
                if (cur.phase == MacroExecutionPhase.AWAITING_CONFIRMATION) {
                    val nextPhase = if (decision == MacroConfirmationDecision.CANCEL_ALL) {
                        MacroExecutionPhase.CANCELLED
                    } else {
                        MacroExecutionPhase.RUNNING
                    }
                    val nextHeadline = when (decision) {
                        MacroConfirmationDecision.CONFIRM -> "Confirmed — executing step..."
                        MacroConfirmationDecision.SKIP -> "Skipping step..."
                        MacroConfirmationDecision.CANCEL_ALL -> "Macro cancelled"
                    }
                    publishState(
                        cur.copy(
                            phase = nextPhase,
                            pendingConfirmation = null,
                            statusHeadline = nextHeadline,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                }
                return true
            }
        }
        if (decision == MacroConfirmationDecision.CANCEL_ALL) {
            cancelActiveMacro("Cancelled at confirmation")
            return true
        }
        return false
    }

    /**
     * Instant Kill-Switch: immediately cancels any active macro, unblocks any confirmation wait,
     * clears queued steps, releases `MacroExecutionLock`, and clears notifications.
     */
    fun cancelActiveMacro(reason: String = "Cancelled by user"): Boolean {
        return cancelActiveMacroInternal(reason = reason, emitCancelledState = true)
    }

    fun dismissTerminalState() {
        val cur = _state.value
        if (!cur.isActive && cur.phase != MacroExecutionPhase.IDLE) {
            autoClearJobRef.getAndSet(null)?.cancel()
            publishState(MacroExecutionState(phase = MacroExecutionPhase.IDLE))
        }
    }

    private fun cancelActiveMacroInternal(reason: String, emitCancelledState: Boolean): Boolean {
        val hadActive = _state.value.isActive || activeJobRef.get()?.isActive == true
        pauseGate.value = false
        pendingConfirmationDeferred.getAndSet(null)?.let { deferred ->
            if (!deferred.isCompleted) {
                deferred.complete(MacroConfirmationResponse(MacroConfirmationDecision.CANCEL_ALL))
            }
        }
        activeJobRef.getAndSet(null)?.cancel(CancellationException(reason))
        MacroExecutionLock.forceReleaseAll()

        if (emitCancelledState && hadActive) {
            val cur = _state.value
            val updatedPlan = cur.activePlan?.let { p ->
                p.copy(
                    steps = p.steps.map { s ->
                        if (s.status == MacroStepStatus.PENDING ||
                            s.status == MacroStepStatus.RUNNING ||
                            s.status == MacroStepStatus.AWAITING_CONFIRMATION
                        ) {
                            s.copy(status = MacroStepStatus.CANCELLED)
                        } else {
                            s
                        }
                    }
                )
            }
            publishState(
                cur.copy(
                    phase = MacroExecutionPhase.CANCELLED,
                    activePlan = updatedPlan,
                    pendingConfirmation = null,
                    statusHeadline = reason.ifBlank { "Macro cancelled" },
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            scheduleTerminalClear()
        }
        return hadActive
    }

    private suspend fun runPlanSequentially(initialPlan: MacroPlan) {
        val mutableSteps = initialPlan.steps.toMutableList()
        var currentPlan = initialPlan
        var completedCount = 0
        var skippedCount = 0

        try {
            for (index in mutableSteps.indices) {
                if (!scope.isActive) break
                awaitNotPaused(currentPlan, index, completedCount, skippedCount)

                var step = mutableSteps[index]
                val contacts = runCatching { contactsProvider() }.getOrDefault(emptyList())
                val gate = MacroSafetyGate.evaluate(step, contacts)
                if (gate.requiresConfirmation != step.requiresUserConfirmation || gate.riskCategory != step.riskCategory) {
                    step = step.copy(
                        requiresUserConfirmation = gate.requiresConfirmation,
                        riskCategory = gate.riskCategory
                    )
                    mutableSteps[index] = step
                    currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                }

                // High-impact Safety Gate (strictly isolated to user-initiated Macro Agent steps)
                if (step.requiresUserConfirmation) {
                    var confirmedStep: MacroStep? = null
                    var shouldSkip = false
                    var shouldCancelAll = false

                    while (confirmedStep == null && !shouldSkip && !shouldCancelAll) {
                        val confirmReq = buildConfirmationRequest(
                            plan = currentPlan,
                            step = step,
                            stepIndex = index,
                            reason = gate.reason
                        )
                        mutableSteps[index] = step.copy(status = MacroStepStatus.AWAITING_CONFIRMATION)
                        currentPlan = currentPlan.copy(steps = mutableSteps.toList())

                        publishState(
                            MacroExecutionState(
                                phase = MacroExecutionPhase.AWAITING_CONFIRMATION,
                                activePlan = currentPlan,
                                currentStepIndex = index,
                                statusHeadline = "Confirm: ${step.riskCategory.badgeLabel}",
                                pendingConfirmation = confirmReq,
                                completedStepsCount = completedCount,
                                skippedStepsCount = skippedCount,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )

                        val deferred = CompletableDeferred<MacroConfirmationResponse>()
                        pendingConfirmationDeferred.set(deferred)

                        val response = withTimeoutOrNull(confirmationTimeoutMs) {
                            deferred.await()
                        }
                        pendingConfirmationDeferred.compareAndSet(deferred, null)

                        if (response == null) {
                            // 60s Confirmation Auto-Pause safety: retain state & release lock; never auto-run!
                            pauseGate.value = true
                            publishState(
                                MacroExecutionState(
                                    phase = MacroExecutionPhase.PAUSED,
                                    activePlan = currentPlan,
                                    currentStepIndex = index,
                                    statusHeadline = "Auto-paused waiting for confirmation (tap Resume)",
                                    pendingConfirmation = null,
                                    completedStepsCount = completedCount,
                                    skippedStepsCount = skippedCount,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                            awaitNotPaused(currentPlan, index, completedCount, skippedCount)
                            continue
                        }

                        when (response.decision) {
                            MacroConfirmationDecision.CONFIRM -> {
                                val updatedPayload = response.editedPayload?.trim()
                                confirmedStep = if (updatedPayload != null && updatedPayload.isNotEmpty()) {
                                    step.copy(payload = updatedPayload)
                                } else {
                                    step
                                }
                                mutableSteps[index] = confirmedStep
                                currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                            }

                            MacroConfirmationDecision.SKIP -> {
                                shouldSkip = true
                            }

                            MacroConfirmationDecision.CANCEL_ALL -> {
                                shouldCancelAll = true
                            }
                        }
                    }

                    if (shouldCancelAll) {
                        cancelRemainingSteps(mutableSteps, index)
                        publishState(
                            MacroExecutionState(
                                phase = MacroExecutionPhase.CANCELLED,
                                activePlan = currentPlan.copy(steps = mutableSteps.toList()),
                                currentStepIndex = index,
                                statusHeadline = "Macro cancelled",
                                pendingConfirmation = null,
                                completedStepsCount = completedCount,
                                skippedStepsCount = skippedCount,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                        scheduleTerminalClear()
                        return
                    }

                    if (shouldSkip) {
                        mutableSteps[index] = step.copy(
                            status = MacroStepStatus.SKIPPED,
                            verificationSummary = "Skipped by user"
                        )
                        currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                        skippedCount++
                        continue
                    }

                    step = confirmedStep ?: step
                }

                // Active step execution under atomic MacroExecutionLock
                mutableSteps[index] = step.copy(status = MacroStepStatus.RUNNING)
                currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                publishState(
                    MacroExecutionState(
                        phase = MacroExecutionPhase.RUNNING,
                        activePlan = currentPlan,
                        currentStepIndex = index,
                        statusHeadline = step.buildCompactLabel(),
                        pendingConfirmation = null,
                        completedStepsCount = completedCount,
                        skippedStepsCount = skippedCount,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )

                val result = MacroExecutionLock.withMacroLock("macro_${step.stepId}") {
                    stepExecutor.executeStepClosedLoop(step) { attempt, statusText ->
                        mutableSteps[index] = step.copy(
                            status = MacroStepStatus.RUNNING,
                            attemptCount = attempt
                        )
                        currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                        publishState(
                            MacroExecutionState(
                                phase = MacroExecutionPhase.RUNNING,
                                activePlan = currentPlan,
                                currentStepIndex = index,
                                statusHeadline = statusText,
                                pendingConfirmation = null,
                                completedStepsCount = completedCount,
                                skippedStepsCount = skippedCount,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                }

                if (result.success) {
                    mutableSteps[index] = step.copy(
                        status = MacroStepStatus.COMPLETED,
                        attemptCount = result.attempts,
                        verificationSummary = result.verificationSummary,
                        usedVisionFallback = result.usedVisionFallback
                    )
                    currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                    completedCount++
                } else {
                    mutableSteps[index] = step.copy(
                        status = MacroStepStatus.FAILED,
                        attemptCount = result.attempts,
                        verificationSummary = result.verificationSummary,
                        usedVisionFallback = result.usedVisionFallback
                    )
                    currentPlan = currentPlan.copy(steps = mutableSteps.toList())
                    publishState(
                        MacroExecutionState(
                            phase = MacroExecutionPhase.FAILED,
                            activePlan = currentPlan,
                            currentStepIndex = index,
                            statusHeadline = "Stopped at Step ${index + 1}/${mutableSteps.size}: ${result.verificationSummary.take(90)}",
                            pendingConfirmation = null,
                            lastError = result.verificationSummary,
                            completedStepsCount = completedCount,
                            skippedStepsCount = skippedCount,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    scheduleTerminalClear()
                    return
                }
            }

            publishState(
                MacroExecutionState(
                    phase = MacroExecutionPhase.COMPLETED,
                    activePlan = currentPlan,
                    currentStepIndex = (mutableSteps.size - 1).coerceAtLeast(0),
                    statusHeadline = buildCompletionHeadline(completedCount, skippedCount, mutableSteps.size),
                    pendingConfirmation = null,
                    completedStepsCount = completedCount,
                    skippedStepsCount = skippedCount,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            scheduleTerminalClear()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            publishState(
                MacroExecutionState(
                    phase = MacroExecutionPhase.FAILED,
                    activePlan = currentPlan,
                    statusHeadline = "Macro failed: ${e.message ?: "unexpected error"}",
                    pendingConfirmation = null,
                    lastError = e.message ?: "Unexpected macro error",
                    completedStepsCount = completedCount,
                    skippedStepsCount = skippedCount,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            scheduleTerminalClear()
        } finally {
            pendingConfirmationDeferred.set(null)
        }
    }

    private suspend fun awaitNotPaused(
        plan: MacroPlan,
        index: Int,
        completedCount: Int,
        skippedCount: Int
    ) {
        if (!pauseGate.value) return
        if (_state.value.phase != MacroExecutionPhase.PAUSED) {
            publishState(
                MacroExecutionState(
                    phase = MacroExecutionPhase.PAUSED,
                    activePlan = plan,
                    currentStepIndex = index,
                    statusHeadline = "Paused at Step ${index + 1}/${plan.steps.size}",
                    pendingConfirmation = null,
                    completedStepsCount = completedCount,
                    skippedStepsCount = skippedCount,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        pauseGate.first { !it }
    }

    private fun buildConfirmationRequest(
        plan: MacroPlan,
        step: MacroStep,
        stepIndex: Int,
        reason: String
    ): MacroConfirmationRequest {
        val recipientOrTarget = step.resolvedRecipient.ifBlank { step.targetQuery }
        val editable = step.actionType == MacroActionType.SEND_MESSAGE ||
            step.actionType == MacroActionType.INPUT_TEXT ||
            step.payload.isNotBlank()
        return MacroConfirmationRequest(
            planId = plan.planId,
            stepId = step.stepId,
            stepNumber = stepIndex + 1,
            totalSteps = plan.steps.size,
            actionType = step.actionType,
            riskCategory = step.riskCategory,
            targetApp = step.targetApp,
            recipientOrTarget = recipientOrTarget,
            draftPayload = step.payload,
            isPayloadEditable = editable,
            reason = reason,
            expiresAtMs = System.currentTimeMillis() + confirmationTimeoutMs
        )
    }

    private fun cancelRemainingSteps(steps: MutableList<MacroStep>, fromIndex: Int) {
        for (i in fromIndex until steps.size) {
            steps[i] = steps[i].copy(status = MacroStepStatus.CANCELLED)
        }
    }

    private fun buildCompletionHeadline(completed: Int, skipped: Int, total: Int): String {
        return when {
            skipped == 0 -> "Completed all $completed/$total steps"
            else -> "Done: $completed completed, $skipped skipped"
        }
    }

    private fun publishState(next: MacroExecutionState) {
        _state.value = next
        notificationController?.updateForState(next)
    }

    private fun scheduleTerminalClear() {
        if (terminalAutoClearMs <= 0L) return
        autoClearJobRef.getAndSet(null)?.cancel()
        val clearJob = scope.launch {
            delay(terminalAutoClearMs)
            val cur = _state.value
            if (!cur.isActive && cur.phase != MacroExecutionPhase.IDLE) {
                publishState(MacroExecutionState(phase = MacroExecutionPhase.IDLE))
            }
        }
        autoClearJobRef.set(clearJob)
    }

    companion object {
        const val DEFAULT_CONFIRMATION_TIMEOUT_MS = 60_000L
        const val DEFAULT_TERMINAL_AUTO_CLEAR_MS = 4_500L

        @Volatile
        private var instance: MacroAgentOrchestrator? = null

        /**
         * Registers a custom `MacroPlannerProvider` factory (e.g., future offline
         * `Gemma4MacroPlannerProvider` via LiteRT-LM) before or at runtime without touching
         * the Orchestrator, SafetyGate, StepExecutor, or UI.
         */
        @JvmStatic
        fun setPlannerProviderFactory(factory: ((Context) -> MacroPlannerProvider)?) {
            synchronized(this) {
                MacroPlannerProviderRegistry.registerFactory(factory)
                instance?.cancelActiveMacroInternal("Swapping planner provider", emitCancelledState = false)
                instance = null
            }
        }

        @JvmStatic
        fun getInstance(context: Context): MacroAgentOrchestrator {
            return instance ?: synchronized(this) {
                instance ?: createDefaultInstance(context.applicationContext).also { instance = it }
            }
        }

        @JvmStatic
        fun getInstanceOrNull(): MacroAgentOrchestrator? = instance

        private fun createDefaultInstance(appContext: Context): MacroAgentOrchestrator {
            val provider = MacroPlannerProviderRegistry.resolve(appContext)
            val backend = AndroidMacroStepBackend(
                appContext = appContext,
                plannerProvider = provider
            )
            return MacroAgentOrchestrator(
                appContext = appContext,
                plannerProvider = provider,
                stepExecutor = MacroStepExecutor(backend = backend),
                notificationController = MacroNotificationController(appContext),
                contactsProvider = {
                    runCatching { JarvisVaultDatabase.getInstance(appContext).contacts.value }
                        .getOrDefault(emptyList())
                }
            )
        }

        @JvmStatic
        fun resetForTesting() {
            synchronized(this) {
                instance?.cancelActiveMacroInternal("Test reset", emitCancelledState = false)
                instance = null
            }
            MacroPlannerProviderRegistry.resetForTesting()
            MacroExecutionLock.resetForTesting()
        }
    }
}
