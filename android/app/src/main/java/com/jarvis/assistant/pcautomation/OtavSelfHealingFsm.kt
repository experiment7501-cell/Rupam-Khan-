package com.jarvis.assistant.pcautomation

/**
 * Result of executing a single step through the OTAV Self-Healing FSM.
 */
data class OtavStepOutcome(
    val result: PcStepExecutionResult,
    val finalPhase: OtavPhase,
    val injectionScan: VisualInjectionScanResult,
    val channelsAttempted: List<PcExecutionChannel>
)

/**
 * JARVIS V5.6 — Observe → Think → Act → Verify → Recover (OTAV) Self-Healing FSM.
 *
 * Key Guarantees:
 * - Checks `DeviceElectionLock.isKillSwitchEngaged()` before & after EVERY phase transition.
 * - Hard No-Retry Lock: If the PC daemon reports `KILL_SWITCH_TRIGGERED` (keyboard double-tap,
 *   mouse corner slam, human mouse takeover, or remote phone kill), immediately locks
 *   `DeviceElectionLock` and aborts WITHOUT retrying or escalating channels.
 * - Escalates execution channels automatically on transient failures:
 *   `NATIVE_API` / `MCP` / `SHELL_SANDBOX` → `UIA_HYBRID` → `VISION_FALLBACK` (up to `maxRetries`).
 * - Gates every observed/returned PC output through `VisualPromptInjectionFirewall`.
 */
object OtavSelfHealingFsm {

    const val DEFAULT_MAX_RETRIES = 2

    fun escalationLadder(initial: PcExecutionChannel, fallbackHint: PcExecutionChannel? = null): List<PcExecutionChannel> {
        val ladder = linkedSetOf(initial)
        if (fallbackHint != null) ladder.add(fallbackHint)
        when (initial) {
            PcExecutionChannel.NATIVE_API,
            PcExecutionChannel.MCP,
            PcExecutionChannel.SHELL_SANDBOX -> {
                ladder.add(PcExecutionChannel.UIA_HYBRID)
                ladder.add(PcExecutionChannel.VISION_FALLBACK)
            }
            PcExecutionChannel.UIA_HYBRID -> {
                ladder.add(PcExecutionChannel.VISION_FALLBACK)
            }
            PcExecutionChannel.VISION_FALLBACK -> Unit
        }
        return ladder.toList()
    }

    suspend fun executeStepWithRecovery(
        step: PcPlannedStep,
        transport: PcTunnelTransport,
        maxRetries: Int = DEFAULT_MAX_RETRIES
    ): OtavStepOutcome {
        val ladder = escalationLadder(step.capability.executionChannel, step.fallbackChannel)
        val maxAttempts = (maxRetries.coerceIn(0, 3) + 1).coerceAtMost(ladder.size)
        val attempted = mutableListOf<PcExecutionChannel>()
        var lastResult: PcStepExecutionResult? = null
        var lastScan = VisualInjectionScanResult(sanitizedText = "", injectionDetected = false)

        for (attemptIdx in 0 until maxAttempts) {
            // OBSERVE / THINK phase kill-switch check
            if (DeviceElectionLock.isKillSwitchEngaged()) {
                return OtavStepOutcome(
                    result = PcStepExecutionResult(
                        capabilityId = step.capability.id,
                        codeName = step.capability.codeName,
                        success = false,
                        channelUsed = ladder[attemptIdx],
                        outputSummary = "",
                        error = "Aborted immediately by Emergency Kill-Switch (no retry).",
                        retryCount = attemptIdx
                    ),
                    finalPhase = OtavPhase.ABORTED,
                    injectionScan = lastScan,
                    channelsAttempted = attempted.toList()
                )
            }

            val channel = ladder[attemptIdx]
            attempted.add(channel)

            // ACT phase over single unified ZeroTouchPcTunnel transport
            val rawResult = transport.executeStep(
                step = step,
                channelOverride = channel
            )

            // Hard No-Retry Lock: NEVER auto-retry when PC Kill-Switch triggered
            val remoteKillTriggered = rawResult.error.contains("KILL_SWITCH_TRIGGERED", ignoreCase = true) ||
                rawResult.outputSummary.contains("KILL_SWITCH_TRIGGERED", ignoreCase = true)
            if (remoteKillTriggered || DeviceElectionLock.isKillSwitchEngaged()) {
                if (remoteKillTriggered) {
                    DeviceElectionLock.engageKillSwitch()
                }
                return OtavStepOutcome(
                    result = rawResult.copy(
                        success = false,
                        error = rawResult.error.ifBlank { "KILL_SWITCH_TRIGGERED: Aborted by user (no retry)." },
                        retryCount = attemptIdx
                    ),
                    finalPhase = OtavPhase.ABORTED,
                    injectionScan = lastScan,
                    channelsAttempted = attempted.toList()
                )
            }

            // VERIFY phase + Visual Prompt Injection Firewall gating
            val combinedObservation = rawResult.outputSummary.ifBlank { rawResult.error }
            lastScan = VisualPromptInjectionFirewall.scanAndSanitize(combinedObservation)
            val sanitizedResult = rawResult.copy(
                outputSummary = if (rawResult.outputSummary.isNotBlank()) lastScan.sanitizedText else "",
                retryCount = attemptIdx
            )
            lastResult = sanitizedResult

            if (sanitizedResult.success) {
                return OtavStepOutcome(
                    result = sanitizedResult,
                    finalPhase = OtavPhase.COMPLETED,
                    injectionScan = lastScan,
                    channelsAttempted = attempted.toList()
                )
            }
            // RECOVER phase: loop escalates to next channel in `ladder`
        }

        val failed = lastResult ?: PcStepExecutionResult(
            capabilityId = step.capability.id,
            codeName = step.capability.codeName,
            success = false,
            channelUsed = step.capability.executionChannel,
            outputSummary = "",
            error = "OTAV execution failed after all recovery channels",
            retryCount = (attempted.size - 1).coerceAtLeast(0)
        )
        return OtavStepOutcome(
            result = failed,
            finalPhase = OtavPhase.FAILED,
            injectionScan = lastScan,
            channelsAttempted = attempted.toList()
        )
    }
}
