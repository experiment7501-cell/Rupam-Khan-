package com.jarvis.assistant.pcautomation

import android.content.Context
import java.util.UUID

/**
 * JARVIS V5.6 — Unified 108-Capability Human-Like PC Automation Orchestrator.
 *
 * Re-bound cleanly onto the single `ZeroTouchPcTunnel` (`PcTunnelTransport`) transport layer:
 * 1. Atomic Emergency Kill-Switch gate (`DeviceElectionLock`) + PC `KILL_SWITCH_TRIGGERED` no-retry lock
 * 2. Visual Prompt Injection Firewall on untrusted screen/OCR observations
 * 3. `HumanPcGoalPlanner` (explicit capability -> learned macro skill -> compound 108-cap plan)
 * 4. `ThreeTierPcSafetyGuard` (Tier-A auto, Tier-B 45s single-use hash-bound voice confirm, Tier-C hard block)
 * 5. `DeviceElectionLock` single-executor desktop lease
 * 6. `SpeculativeBatchExecutor` -> `OtavSelfHealingFsm` channel escalation
 * 7. Encrypted SQLite v19 audit trail & learned skill reinforcement (`LearnedPcSkillRepository`)
 */
object PcAutomationOrchestrator {

    private data class HeldTierBContext(
        val plan: PcGoalPlan,
        val ownerId: String
    )

    private val heldLock = Any()
    private val heldPlansByToken = linkedMapOf<String, HeldTierBContext>()

    /**
     * Heuristic detector for direct natural-language PC automation requests in Live Voice & Chat
     * when the paired PC tunnel is connected (complements Gemini tool-calling).
     */
    fun looksLikeDirectPcCommand(utterance: String): Boolean {
        val lower = utterance.trim().lowercase()
        if (lower.length < 4) return false
        val hasPcTarget = lower.contains(" pc") ||
            lower.startsWith("pc ") ||
            lower.contains("laptop") ||
            lower.contains("desktop") ||
            lower.contains("computer") ||
            lower.contains("windows ")
        if (!hasPcTarget) return false
        val plan = HumanPcGoalPlanner.buildPlan(goalText = utterance)
        return plan.steps.isNotEmpty()
    }

    suspend fun executeGoal(
        context: Context,
        goalText: String,
        explicitCapabilityIdOrCode: String? = null,
        explicitArguments: Map<String, String> = emptyMap(),
        observedScreenContext: String = "",
        confirmationTokenId: String? = null,
        ownerId: String = "jarvis_android_main",
        transport: PcTunnelTransport = ZeroTouchPcTunnel.getInstance(context.applicationContext),
        nowMs: Long = System.currentTimeMillis()
    ): PcOrchestrationOutcome {
        val startedMs = System.currentTimeMillis()
        val appCtx = context.applicationContext
        val repo = LearnedPcSkillRepository.getInstance(appCtx)
        val planIdFallback = "plan_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        // 1. Kill-switch check
        if (DeviceElectionLock.isKillSwitchEngaged()) {
            repo.recordAudit(
                PcActionAuditRecord(
                    auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                    goalSummary = goalText.take(240),
                    capabilityId = "#108",
                    domain = PcCapabilityDomain.HYBRID_UIA_VISION_SKILL.wireValue,
                    riskTier = PcRiskTier.TIER_A_AUTO.wireValue,
                    executionChannel = PcExecutionChannel.NATIVE_API.wireValue,
                    outcomeStatus = "KILLED",
                    safetyReason = "Blocked while Emergency Kill-Switch is engaged",
                    durationMs = 1L,
                    killedByUser = true,
                    createdAtMs = nowMs
                ),
                nowMs = nowMs
            )
            return PcOrchestrationOutcome(
                ok = false,
                planId = planIdFallback,
                goalText = goalText,
                finalPhase = OtavPhase.ABORTED,
                summary = "PC automation kill-switch active hai. Developer Vault mein release karo phir chalayenge.",
                abortedByKillSwitch = true,
                totalDurationMs = 1L
            )
        }

        // 2. Visual Prompt Injection Firewall on untrusted screen context
        if (observedScreenContext.isNotBlank()) {
            val screenScan = VisualPromptInjectionFirewall.scanAndSanitize(observedScreenContext)
            if (screenScan.injectionDetected) {
                repo.recordAudit(
                    PcActionAuditRecord(
                        auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                        goalSummary = goalText.take(240),
                        capabilityId = "#105",
                        domain = PcCapabilityDomain.HYBRID_UIA_VISION_SKILL.wireValue,
                        riskTier = PcRiskTier.TIER_C_BLOCK.wireValue,
                        executionChannel = PcExecutionChannel.VISION_FALLBACK.wireValue,
                        outcomeStatus = "BLOCKED_INJECTION",
                        safetyReason = "Visual Prompt Injection blocked: ${screenScan.matchedPatterns.joinToString()}",
                        durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                        createdAtMs = nowMs
                    ),
                    nowMs = nowMs
                )
                return PcOrchestrationOutcome(
                    ok = false,
                    planId = planIdFallback,
                    goalText = goalText,
                    finalPhase = OtavPhase.ABORTED,
                    summary = "Screen text mein suspicious prompt-injection pattern mila, isliye PC action block kar diya.",
                    blockedBySafety = true,
                    blockedByInjectionFirewall = true,
                    totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                )
            }
        }

        // 3. Build goal plan
        val plan = HumanPcGoalPlanner.buildPlan(
            goalText = goalText,
            explicitCapabilityIdOrCode = explicitCapabilityIdOrCode,
            explicitArguments = explicitArguments,
            skillRepository = repo
        )
        if (plan.steps.isEmpty()) {
            return PcOrchestrationOutcome(
                ok = false,
                planId = plan.planId,
                goalText = goalText,
                finalPhase = OtavPhase.FAILED,
                summary = "Is PC command ke liye koi valid capability match nahi hui.",
                totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            )
        }

        // 4. Evaluate Three-Tier Safety Guard on EVERY planned step BEFORE touching PC
        for (step in plan.steps) {
            val verdict = ThreeTierPcSafetyGuard.evaluate(
                capability = step.capability,
                arguments = step.arguments,
                rawGoalText = goalText,
                confirmationTokenId = confirmationTokenId,
                nowMs = nowMs
            )
            when (verdict.verdict) {
                PcSafetyVerdictType.BLOCK_HARD -> {
                    repo.recordAudit(
                        PcActionAuditRecord(
                            auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                            goalSummary = goalText.take(240),
                            capabilityId = step.capability.id,
                            domain = step.capability.domain.wireValue,
                            riskTier = PcRiskTier.TIER_C_BLOCK.wireValue,
                            executionChannel = step.capability.executionChannel.wireValue,
                            outcomeStatus = "BLOCKED_TIER_C",
                            safetyReason = verdict.reason,
                            durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                            createdAtMs = nowMs
                        ),
                        nowMs = nowMs
                    )
                    return PcOrchestrationOutcome(
                        ok = false,
                        planId = plan.planId,
                        goalText = goalText,
                        finalPhase = OtavPhase.ABORTED,
                        summary = "Ye action Tier-C hard safety policy ke tahat permanently blocked hai (${step.capability.title}).",
                        blockedBySafety = true,
                        totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                    )
                }

                PcSafetyVerdictType.REQUIRE_VOICE_CONFIRM -> {
                    val pending = verdict.pendingConfirmation
                    if (pending != null) {
                        synchronized(heldLock) {
                            heldPlansByToken.clear()
                            heldPlansByToken[pending.tokenId] = HeldTierBContext(
                                plan = plan,
                                ownerId = ownerId
                            )
                        }
                    }
                    repo.recordAudit(
                        PcActionAuditRecord(
                            auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                            goalSummary = goalText.take(240),
                            capabilityId = step.capability.id,
                            domain = step.capability.domain.wireValue,
                            riskTier = PcRiskTier.TIER_B_VOICE_CONFIRM.wireValue,
                            executionChannel = step.capability.executionChannel.wireValue,
                            outcomeStatus = "HELD_CONFIRM",
                            safetyReason = verdict.reason,
                            durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                            createdAtMs = nowMs
                        ),
                        nowMs = nowMs
                    )
                    return PcOrchestrationOutcome(
                        ok = false,
                        planId = plan.planId,
                        goalText = goalText,
                        finalPhase = OtavPhase.THINK,
                        summary = pending?.promptHinglish
                            ?: "Bhai, '${step.capability.title}' PC par execute karne se pehle confirm kar do.",
                        pendingConfirmation = pending,
                        totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                    )
                }

                PcSafetyVerdictType.ALLOW_AUTO -> Unit
            }
        }

        // 5. Acquire single-executor desktop lease
        if (!DeviceElectionLock.tryAcquireLease(ownerId = ownerId, nowMs = nowMs)) {
            val holder = DeviceElectionLock.currentOwner(nowMs) ?: "another session"
            return PcOrchestrationOutcome(
                ok = false,
                planId = plan.planId,
                goalText = goalText,
                finalPhase = OtavPhase.ABORTED,
                summary = "PC desktop lease abhi '$holder' ke paas hai — thoda ruko phir chalata hoon.",
                totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            )
        }

        return try {
            val allResults = mutableListOf<PcStepExecutionResult>()
            var batchExecuted = false
            var startStepIdx = 0

            // 6A. Speculative Batch fast path on eligible Tier-A multi-step plans
            if (plan.speculativeBatchEligible) {
                val batchOutcome = SpeculativeBatchExecutor.tryExecuteBatch(
                    plan = plan,
                    transport = transport
                )
                if (batchOutcome.abortedByKillSwitch) {
                    return PcOrchestrationOutcome(
                        ok = false,
                        planId = plan.planId,
                        goalText = goalText,
                        finalPhase = OtavPhase.ABORTED,
                        summary = "Emergency Kill-Switch se PC batch turant rok diya gaya.",
                        abortedByKillSwitch = true,
                        totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                    )
                }
                if (batchOutcome.allSucceeded) {
                    batchExecuted = true
                    allResults.addAll(batchOutcome.completedResults)
                    startStepIdx = plan.steps.size
                } else if (batchOutcome.completedResults.isNotEmpty()) {
                    allResults.addAll(batchOutcome.completedResults)
                    startStepIdx = batchOutcome.failedAtIndex.coerceAtLeast(0)
                }
            }

            // 6B. Step-by-step OTAV Self-Healing FSM execution
            var finalPhase = OtavPhase.COMPLETED
            for (idx in startStepIdx until plan.steps.size) {
                val step = plan.steps[idx]
                val stepOutcome = OtavSelfHealingFsm.executeStepWithRecovery(
                    step = step,
                    transport = transport
                )
                allResults.add(stepOutcome.result)
                finalPhase = stepOutcome.finalPhase

                repo.recordAudit(
                    PcActionAuditRecord(
                        auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                        goalSummary = goalText.take(240),
                        capabilityId = step.capability.id,
                        domain = step.capability.domain.wireValue,
                        riskTier = step.capability.riskTier.wireValue,
                        executionChannel = stepOutcome.result.channelUsed.wireValue,
                        outcomeStatus = when (stepOutcome.finalPhase) {
                            OtavPhase.COMPLETED -> "SUCCESS"
                            OtavPhase.ABORTED -> "KILLED"
                            else -> "FAILED"
                        },
                        safetyReason = stepOutcome.result.error.ifBlank {
                            if (stepOutcome.injectionScan.injectionDetected) "Output sanitized by Visual Firewall" else "Verified"
                        },
                        durationMs = stepOutcome.result.durationMs,
                        killedByUser = stepOutcome.finalPhase == OtavPhase.ABORTED,
                        createdAtMs = nowMs
                    ),
                    nowMs = nowMs
                )

                if (stepOutcome.finalPhase == OtavPhase.ABORTED || !stepOutcome.result.success) {
                    break
                }
            }

            if (batchExecuted) {
                allResults.forEachIndexed { idx, res ->
                    val cap = plan.steps.getOrNull(idx)?.capability
                    repo.recordAudit(
                        PcActionAuditRecord(
                            auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                            goalSummary = goalText.take(240),
                            capabilityId = res.capabilityId,
                            domain = cap?.domain?.wireValue ?: PcCapabilityDomain.HYBRID_UIA_VISION_SKILL.wireValue,
                            riskTier = cap?.riskTier?.wireValue ?: PcRiskTier.TIER_A_AUTO.wireValue,
                            executionChannel = res.channelUsed.wireValue,
                            outcomeStatus = if (res.success) "SUCCESS" else "FAILED",
                            safetyReason = "Speculative Batch verified",
                            durationMs = res.durationMs,
                            createdAtMs = nowMs
                        ),
                        nowMs = nowMs
                    )
                }
            }

            val allOk = allResults.size == plan.steps.size && allResults.all { it.success }
            if (allOk) {
                repo.saveVerifiedSkill(goalText, plan.steps, nowMs)
            } else if (plan.matchedLearnedSkillId != null) {
                repo.recordSkillFailure(plan.matchedLearnedSkillId, nowMs)
            }

            val summaryText = if (allOk) {
                allResults.joinToString(" | ") { it.outputSummary.ifBlank { "${it.codeName} done" } }
            } else {
                allResults.lastOrNull()?.error?.ifBlank { "PC action failed" } ?: "PC action failed"
            }

            PcOrchestrationOutcome(
                ok = allOk,
                planId = plan.planId,
                goalText = goalText,
                finalPhase = if (allOk) OtavPhase.COMPLETED else finalPhase,
                summary = summaryText,
                stepResults = allResults.toList(),
                abortedByKillSwitch = finalPhase == OtavPhase.ABORTED,
                batchExecuted = batchExecuted,
                totalDurationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            )
        } finally {
            DeviceElectionLock.releaseLease(ownerId)
            repo.refreshLabSnapshot(nowMs)
        }
    }

    suspend fun confirmPendingTierBByVoice(
        context: Context,
        utterance: String,
        transport: PcTunnelTransport = ZeroTouchPcTunnel.getInstance(context.applicationContext),
        nowMs: Long = System.currentTimeMillis()
    ): PcOrchestrationOutcome? {
        val pending = ThreeTierPcSafetyGuard.matchVoiceApprovalToPendingToken(utterance, nowMs)
            ?: return null
        val held = synchronized(heldLock) { heldPlansByToken.remove(pending.tokenId) }
            ?: return null
        val firstStep = held.plan.steps.firstOrNull() ?: return null
        return executeGoal(
            context = context,
            goalText = held.plan.goalText,
            explicitCapabilityIdOrCode = firstStep.capability.id,
            explicitArguments = firstStep.arguments,
            confirmationTokenId = pending.tokenId,
            ownerId = held.ownerId,
            transport = transport,
            nowMs = nowMs
        )
    }

    suspend fun engageKillSwitch(
        context: Context,
        sendRemoteKill: Boolean = true,
        reason: String = "REMOTE_PHONE_KILL",
        transport: PcTunnelTransport = ZeroTouchPcTunnel.getInstance(context.applicationContext),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        DeviceElectionLock.engageKillSwitch()
        synchronized(heldLock) { heldPlansByToken.clear() }
        val repo = LearnedPcSkillRepository.getInstance(context.applicationContext)
        repo.recordAudit(
            PcActionAuditRecord(
                auditId = "pca_${UUID.randomUUID().toString().take(10)}",
                goalSummary = "Emergency Kill-Switch Engaged ($reason)",
                capabilityId = "#108",
                domain = PcCapabilityDomain.HYBRID_UIA_VISION_SKILL.wireValue,
                riskTier = PcRiskTier.TIER_A_AUTO.wireValue,
                executionChannel = PcExecutionChannel.NATIVE_API.wireValue,
                outcomeStatus = "KILLED",
                safetyReason = "User triggered Emergency Kill-Switch ($reason)",
                durationMs = 1L,
                killedByUser = true,
                createdAtMs = nowMs
            ),
            nowMs = nowMs
        )
        return if (sendRemoteKill) {
            transport.sendEmergencyKill(reason)
        } else {
            true
        }
    }

    fun releaseKillSwitch(context: Context, nowMs: Long = System.currentTimeMillis()) {
        DeviceElectionLock.releaseKillSwitch()
        LearnedPcSkillRepository.getInstance(context.applicationContext).refreshLabSnapshot(nowMs)
    }

    fun clearRuntimeStateForWipe(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appCtx = context.applicationContext
        DeviceElectionLock.clearForTesting()
        ThreeTierPcSafetyGuard.clearForTesting()
        PcAutoSyncCoordinator.clearQueueForTesting()
        synchronized(heldLock) { heldPlansByToken.clear() }
        runCatching {
            ZeroTouchPcTunnel.getInstance(appCtx).unpairAndWipe(wipeSkillsAndAudits = true, nowMs = nowMs)
        }
        runCatching {
            PcTunnelBackgroundGuardian.disarmGuardian(appCtx, skipWorkManagerForTesting = true)
        }
        runCatching {
            val repo = LearnedPcSkillRepository.getInstance(appCtx)
            repo.clearAll(nowMs)
            repo.refreshLabSnapshot(nowMs)
        }
    }
}
