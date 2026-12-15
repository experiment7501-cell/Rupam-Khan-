package com.jarvis.assistant.pcautomation

/**
 * Outcome of attempting speculative batch execution on a safe multi-step Tier-A plan.
 */
data class SpeculativeBatchOutcome(
    val batchAttempted: Boolean,
    val allSucceeded: Boolean,
    val completedResults: List<PcStepExecutionResult>,
    val failedAtIndex: Int = -1,
    val injectionDetected: Boolean = false,
    val abortedByKillSwitch: Boolean = false
)

/**
 * JARVIS V5.5 — Speculative Batch Executor.
 *
 * Groups consecutive safe `TIER_A_AUTO` steps with `supportsSpeculativeBatch = true` into a
 * single encrypted MCP-2026 `tools/batch` round-trip to slash multi-step latency. If the remote
 * daemon does not support batching or any step fails mid-batch, returns the exact `failedAtIndex`
 * so `PcAutomationOrchestrator` can cleanly resume remaining steps through `OtavSelfHealingFsm`.
 */
object SpeculativeBatchExecutor {

    suspend fun tryExecuteBatch(
        plan: PcGoalPlan,
        baseUrl: String,
        secret: String,
        bridgeClient: PcBridgeClient
    ): SpeculativeBatchOutcome {
        if (!plan.speculativeBatchEligible || plan.steps.size < 2) {
            return SpeculativeBatchOutcome(
                batchAttempted = false,
                allSucceeded = false,
                completedResults = emptyList()
            )
        }
        if (DeviceElectionLock.isKillSwitchEngaged()) {
            return SpeculativeBatchOutcome(
                batchAttempted = false,
                allSucceeded = false,
                completedResults = emptyList(),
                abortedByKillSwitch = true
            )
        }

        val rawResults = bridgeClient.executeSpeculativeBatch(baseUrl, secret, plan.steps)
            ?: return SpeculativeBatchOutcome(
                batchAttempted = true,
                allSucceeded = false,
                completedResults = emptyList(),
                failedAtIndex = 0
            )

        if (DeviceElectionLock.isKillSwitchEngaged()) {
            return SpeculativeBatchOutcome(
                batchAttempted = true,
                allSucceeded = false,
                completedResults = emptyList(),
                abortedByKillSwitch = true
            )
        }

        var injectionSeen = false
        val sanitized = mutableListOf<PcStepExecutionResult>()
        for ((index, r) in rawResults.withIndex()) {
            val scan = VisualPromptInjectionFirewall.scanAndSanitize(r.outputSummary)
            if (scan.injectionDetected) injectionSeen = true
            val cleanResult = r.copy(outputSummary = scan.sanitizedText)
            if (!cleanResult.success) {
                return SpeculativeBatchOutcome(
                    batchAttempted = true,
                    allSucceeded = false,
                    completedResults = sanitized.toList(),
                    failedAtIndex = index,
                    injectionDetected = injectionSeen
                )
            }
            sanitized.add(cleanResult)
        }

        return SpeculativeBatchOutcome(
            batchAttempted = true,
            allSucceeded = sanitized.size == plan.steps.size,
            completedResults = sanitized.toList(),
            failedAtIndex = if (sanitized.size == plan.steps.size) -1 else sanitized.size,
            injectionDetected = injectionSeen
        )
    }
}
