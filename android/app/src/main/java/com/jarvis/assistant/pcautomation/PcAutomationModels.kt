package com.jarvis.assistant.pcautomation

import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject

/**
 * JARVIS V5.5 — Extreme Human-Like PC Automation Protocol DTOs & Strongly-Typed Contracts.
 *
 * Every public DTO and enum is annotated with `@Keep` (and protected by `proguard-rules.pro`)
 * so R8 full-mode release minification preserves JSON/MCP-2026 serialization cleanly.
 */
@Keep
enum class PcCapabilityDomain(val wireValue: String, val displayLabel: String) {
    WINDOW_DESKTOP("WINDOW_DESKTOP", "Window & Desktop"),
    APP_LIFECYCLE("APP_LIFECYCLE", "App Lifecycle & Process"),
    FILESYSTEM_ARCHIVE("FILESYSTEM_ARCHIVE", "Filesystem & Archive"),
    BROWSER_RESEARCH("BROWSER_RESEARCH", "Browser & Research"),
    CODE_IDE_GIT("CODE_IDE_GIT", "Code, IDE & Git"),
    COMMUNICATION_MAIL("COMMUNICATION_MAIL", "Communication & Mail"),
    MEDIA_AUDIO_DISPLAY("MEDIA_AUDIO_DISPLAY", "Media, Audio & Display"),
    PRODUCTIVITY_OFFICE("PRODUCTIVITY_OFFICE", "Productivity & Clipboard"),
    SYSTEM_HEALTH_POWER("SYSTEM_HEALTH_POWER", "System, Network & Power"),
    HYBRID_UIA_VISION_SKILL("HYBRID_UIA_VISION_SKILL", "Hybrid UIA, Vision & Skills"),
    VAULT_STUDIO_SENTINEL("VAULT_STUDIO_SENTINEL", "Executive Studio");

    companion object {
        fun fromWire(raw: String?): PcCapabilityDomain =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
                ?: HYBRID_UIA_VISION_SKILL
    }
}

@Keep
enum class PcRiskTier(val wireValue: String, val displayLabel: String) {
    TIER_A_AUTO("TIER_A_AUTO", "Tier A · Auto"),
    TIER_B_VOICE_CONFIRM("TIER_B_VOICE_CONFIRM", "Tier B · Voice Confirm"),
    TIER_C_BLOCK("TIER_C_BLOCK", "Tier C · Hard Block");

    companion object {
        fun fromWire(raw: String?): PcRiskTier =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
                ?: TIER_B_VOICE_CONFIRM
    }
}

@Keep
enum class PcExecutionChannel(val wireValue: String) {
    NATIVE_API("NATIVE_API"),
    UIA_HYBRID("UIA_HYBRID"),
    VISION_FALLBACK("VISION_FALLBACK"),
    MCP("MCP"),
    SHELL_SANDBOX("SHELL_SANDBOX");

    companion object {
        fun fromWire(raw: String?): PcExecutionChannel =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
                ?: MCP
    }
}

@Keep
data class PcCapabilitySpec(
    val id: String,               // "#001" .. "#108"
    val codeName: String,         // e.g. "window_focus_by_title"
    val title: String,
    val domain: PcCapabilityDomain,
    val riskTier: PcRiskTier,
    val executionChannel: PcExecutionChannel,
    val supportsSpeculativeBatch: Boolean,
    val reversible: Boolean,
    val timeoutMs: Long,
    val keywords: List<String> = emptyList(),
    val voiceConfirmPromptHinglish: String = ""
)

@Keep
data class PcPlannedStep(
    val stepIndex: Int,
    val capability: PcCapabilitySpec,
    val arguments: Map<String, String> = emptyMap(),
    val rationale: String = "",
    val fallbackChannel: PcExecutionChannel? = null
) {
    fun toArgumentsJson(): JSONObject = JSONObject().apply {
        arguments.forEach { (k, v) -> put(k, v) }
    }
}

@Keep
data class PcGoalPlan(
    val planId: String,
    val goalText: String,
    val steps: List<PcPlannedStep>,
    val matchedLearnedSkillId: String? = null,
    val speculativeBatchEligible: Boolean = false
)

@Keep
enum class OtavPhase(val wireValue: String) {
    OBSERVE("OBSERVE"),
    THINK("THINK"),
    ACT("ACT"),
    VERIFY("VERIFY"),
    RECOVER("RECOVER"),
    COMPLETED("COMPLETED"),
    ABORTED("ABORTED"),
    FAILED("FAILED")
}

@Keep
data class PcStepExecutionResult(
    val capabilityId: String,
    val codeName: String,
    val success: Boolean,
    val channelUsed: PcExecutionChannel,
    val outputSummary: String,
    val error: String = "",
    val retryCount: Int = 0,
    val durationMs: Long = 0L,
    val verifiedByObservation: Boolean = false,
    val screenshotBase64: String? = null
)

@Keep
enum class PcSafetyVerdictType(val wireValue: String) {
    ALLOW_AUTO("ALLOW_AUTO"),
    REQUIRE_VOICE_CONFIRM("REQUIRE_VOICE_CONFIRM"),
    BLOCK_HARD("BLOCK_HARD")
}

/**
 * Single-use, capability+args hash-bound, 45s TTL pending confirmation token for Tier-B actions.
 */
@Keep
data class PendingTierBConfirmation(
    val tokenId: String,
    val capabilityId: String,
    val codeName: String,
    val argsHashSha256: String,
    val promptHinglish: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val consumed: Boolean = false
) {
    fun isValidAt(nowMs: Long, expectedCapabilityId: String, expectedArgsHash: String): Boolean {
        if (consumed) return false
        if (nowMs > expiresAtMs || nowMs < createdAtMs) return false
        return capabilityId == expectedCapabilityId && argsHashSha256 == expectedArgsHash
    }
}

@Keep
data class PcSafetyVerdict(
    val verdict: PcSafetyVerdictType,
    val riskTier: PcRiskTier,
    val reason: String,
    val pendingConfirmation: PendingTierBConfirmation? = null
)

@Keep
data class VisualInjectionScanResult(
    val sanitizedText: String,
    val injectionDetected: Boolean,
    val matchedPatterns: List<String> = emptyList()
)

@Keep
data class PcLearnedSkillRecord(
    val skillId: String,
    val triggerPhrase: String,
    val normalizedKey: String,
    val stepsJson: String,
    val capabilityIdsCsv: String,
    val successCount: Int = 1,
    val failureCount: Int = 0,
    val lastUsedAtMs: Long,
    val createdAtMs: Long
) {
    fun capabilityIdList(): List<String> =
        capabilityIdsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        fun encodeStepsToJson(steps: List<PcPlannedStep>): String {
            val arr = JSONArray()
            for (step in steps) {
                arr.put(
                    JSONObject().apply {
                        put("capabilityId", step.capability.id)
                        put("codeName", step.capability.codeName)
                        put("arguments", step.toArgumentsJson())
                        put("rationale", step.rationale)
                    }
                )
            }
            return arr.toString()
        }
    }
}

@Keep
data class PcActionAuditRecord(
    val auditId: String,
    val goalSummary: String,
    val capabilityId: String,
    val domain: String,
    val riskTier: String,
    val executionChannel: String,
    val outcomeStatus: String, // "SUCCESS" | "HELD_CONFIRM" | "BLOCKED_TIER_C" | "BLOCKED_INJECTION" | "KILLED" | "FAILED"
    val safetyReason: String = "",
    val durationMs: Long = 0L,
    val killedByUser: Boolean = false,
    val createdAtMs: Long
)

@Keep
data class PcOrchestrationOutcome(
    val ok: Boolean,
    val planId: String,
    val goalText: String,
    val finalPhase: OtavPhase,
    val summary: String,
    val stepResults: List<PcStepExecutionResult> = emptyList(),
    val pendingConfirmation: PendingTierBConfirmation? = null,
    val blockedBySafety: Boolean = false,
    val blockedByInjectionFirewall: Boolean = false,
    val abortedByKillSwitch: Boolean = false,
    val batchExecuted: Boolean = false,
    val totalDurationMs: Long = 0L
) {
    fun toToolResponseJson(): JSONObject {
        val raw = JSONObject().apply {
            put("ok", ok)
            put("planId", planId)
            put("phase", finalPhase.wireValue)
            put("message", summary)
            put("blockedBySafety", blockedBySafety)
            put("blockedByInjectionFirewall", blockedByInjectionFirewall)
            put("abortedByKillSwitch", abortedByKillSwitch)
            put("batchExecuted", batchExecuted)
            put("durationMs", totalDurationMs)
            pendingConfirmation?.let { pending ->
                put("status", "AWAITING_CONFIRMATION")
                put("awaitingVoiceConfirmation", true)
                put("confirmationToken", pending.tokenId)
                put("confirmationPrompt", pending.promptHinglish)
                put("confirmationExpiresAtMs", pending.expiresAtMs)
            }
        }
        return com.jarvis.assistant.automation.GroundedToolResult.wrapToolJsonIfNeeded(
            "pc_automation_goal",
            raw
        )
    }
}

@Keep
data class PcDaemonHealthInfo(
    val connected: Boolean,
    val daemonVersion: String = "",
    val hostname: String = "",
    val platform: String = "",
    val e2eeEnabled: Boolean = false,
    val hmacVerified: Boolean = false,
    val capabilitiesCount: Int = 113,
    val optionalModules: Map<String, Boolean> = emptyMap(),
    val latencyMs: Long = 0L,
    val error: String = ""
)

@Keep
data class PcAutomationLabSnapshot(
    val killSwitchEngaged: Boolean = false,
    val activeLeaseHolder: String? = null,
    val pendingConfirmation: PendingTierBConfirmation? = null,
    val totalCapabilities: Int = 113,
    val tierACount: Int = 0,
    val tierBCount: Int = 0,
    val tierCCount: Int = 0,
    val learnedSkillsCount: Int = 0,
    val recentAuditLogs: List<PcActionAuditRecord> = emptyList()
)
