package com.jarvis.assistant.hyperawareness

import androidx.annotation.Keep
import com.jarvis.assistant.voice.VapTurnDecision

/**
 * JARVIS V7 Wave 4 — @Keep Data Contracts for Extreme Layers 4 & 5.
 * Ensures full R8 release minification compatibility across all serialized DTOs & SQLite records.
 */

@Keep
data class InnerWorldReflectionRecord(
    val id: String,
    val sourceCategory: String,
    val reflectionText: String,
    val noveltyScore: Float,
    val urgent: Boolean = false,
    val surfaced: Boolean = false,
    val createdAtMs: Long,
    val expiresAtMs: Long
) {
    fun isExpiredAt(nowMs: Long): Boolean = expiresAtMs > 0L && nowMs >= expiresAtMs

    companion object {
        const val DEFAULT_TTL_MS = 24L * 3600_000L
    }
}

@Keep
data class InnerWorldDiscoveryRecord(
    val id: String,
    val topic: String,
    val summary: String,
    val sourceUrl: String = "",
    val sourceTitle: String = "",
    val urgent: Boolean = false,
    val surfaced: Boolean = false,
    val createdAtMs: Long,
    val expiresAtMs: Long = createdAtMs + DEFAULT_TTL_MS
) {
    fun isExpiredAt(nowMs: Long): Boolean = expiresAtMs > 0L && nowMs >= expiresAtMs

    companion object {
        const val DEFAULT_TTL_MS = 24L * 3600_000L
    }
}

@Keep
data class InnerWorldCycleResult(
    val executed: Boolean,
    val skippedReason: String = "",
    val reflectionsCreated: Int = 0,
    val discoveriesCreated: Int = 0,
    val queriesUsedToday: Int = 0,
    val homeostasisUpdated: Boolean = false,
    val urgentNotificationTriggered: Boolean = false,
    val workerShouldSucceed: Boolean = true
)

@Keep
enum class AbsenceTier(
    val tierNumber: Int,
    val minElapsedMs: Long,
    val maxExclusiveMs: Long?,
    val wireValue: String
) {
    TIER_0_SEAMLESS_PICKUP(0, 0L, 3L * 60_000L, "TIER_0_SEAMLESS"),
    TIER_1_MICRO_TRANSITION(1, 3L * 60_000L, 30L * 60_000L, "TIER_1_MICRO"),
    TIER_2_BUDDY_VIBE_CHECK(2, 30L * 60_000L, 2L * 3600_000L, "TIER_2_BUDDY"),
    TIER_3_INNER_WORLD_BRIDGE(3, 2L * 3600_000L, 8L * 3600_000L, "TIER_3_INNER_WORLD"),
    TIER_4_CYCLE_CONTINUITY(4, 8L * 3600_000L, 24L * 3600_000L, "TIER_4_CYCLE"),
    TIER_5_CANDID_FRIEND_TEASE(5, 24L * 3600_000L, 72L * 3600_000L, "TIER_5_TEASE"),
    TIER_6_MULTILINGUAL_REUNION(6, 72L * 3600_000L, null, "TIER_6_REUNION");

    companion object {
        /**
         * Strictly contiguous, non-overlapping half-open intervals covering `[0, ∞)`:
         * Tier 0 `[0, 3m)`, Tier 1 `[3m, 30m)`, Tier 2 `[30m, 2h)`, Tier 3 `[2h, 8h)`,
         * Tier 4 `[8h, 24h)`, Tier 5 `[24h, 72h)`, Tier 6 `[72h, ∞)`.
         */
        fun resolveElapsedMs(elapsedMs: Long): AbsenceTier {
            val safe = elapsedMs.coerceAtLeast(0L)
            return entries.firstOrNull { tier ->
                safe >= tier.minElapsedMs && (tier.maxExclusiveMs == null || safe < tier.maxExclusiveMs)
            } ?: TIER_6_MULTILINGUAL_REUNION
        }
    }
}

@Keep
data class AbsenceAssessment(
    val tier: AbsenceTier,
    val elapsedMs: Long,
    val openerDirective: String,
    val suggestedLine: String,
    val surfacedInnerWorldId: String? = null,
    val surfacedDiscoveryId: String? = null,
    val shouldTriggerGreeting: Boolean,
    val contextShifted: Boolean
)

@Keep
data class ProactiveAutoMicDecision(
    val allowed: Boolean,
    val shouldOpen10sMic: Boolean,
    val blockReason: String = "",
    val launchReason: String = "",
    val surfacedItemId: String? = null,
    val promptLine: String = ""
)

@Keep
enum class CameraMicroGesture(val wireValue: String) {
    NONE("NONE"),
    LOW_LIGHT_UNKNOWN("LOW_LIGHT_UNKNOWN"),
    HEAD_NOD("HEAD_NOD"),
    HEAD_SHAKE("HEAD_SHAKE"),
    FINGER_TO_LIPS("FINGER_TO_LIPS"),
    HAND_WAVE("HAND_WAVE"),
    FACEPALM("FACEPALM"),
    TIRED_SLUMP("TIRED_SLUMP"),
    SMILE_LAUGH("SMILE_LAUGH"),
    GAZE_AWAY("GAZE_AWAY"),
    STRANGER_OR_MULTI_FACE("STRANGER_OR_MULTI_FACE")
}

@Keep
data class CameraFrameSample(
    val lumaMean0To1: Float,
    val faceCount: Int = 1,
    val isStrangerDetected: Boolean = false,
    val candidateGesture: CameraMicroGesture = CameraMicroGesture.NONE,
    val confidence: Float = 0f,
    val foregroundPackage: String? = null,
    val isFlagSecureWindow: Boolean = false,
    val visibleScreenHint: String = "",
    val nowMs: Long = System.currentTimeMillis()
)

@Keep
fun interface AmbientFrameGestureClassifier {
    fun classifyFrame(sample: CameraFrameSample): CameraMicroGesture
}

@Keep
data class GestureRecognitionResult(
    val activeCameraGatePassed: Boolean,
    val privacyBlocked: Boolean,
    val lowLightUnknown: Boolean,
    val confirmedGesture: CameraMicroGesture,
    val pendingGesture: CameraMicroGesture,
    val debounced: Boolean,
    val silentHoldTriggered: Boolean,
    val wingmanShieldTriggered: Boolean,
    val careSofteningActive: Boolean,
    val witGainForcedZero: Boolean,
    val reason: String
)

@Keep
data class ContinuousScreenCareResult(
    val due: Boolean,
    val continuousMinutes: Int,
    val pcActiveCategory: String = "",
    val commitmentHint: String = "",
    val careDirective: String = "",
    val blockedReason: String = ""
)

@Keep
data class MultimodalVapDecision(
    val baseVap: VapTurnDecision,
    val finalVap: VapTurnDecision,
    val appliedVisualGesture: CameraMicroGesture = CameraMicroGesture.NONE,
    val multimodalAdjusted: Boolean = false,
    val adjustmentReason: String = ""
)

@Keep
data class Wave4AmbientSnapshot(
    val liveCameraActive: Boolean = false,
    val lastConfirmedGesture: CameraMicroGesture = CameraMicroGesture.NONE,
    val lastConfirmedGestureAtMs: Long = 0L,
    val lowLightSuppressed: Boolean = false,
    val continuousScreenMinutes: Int = 0,
    val latestCareNudge: String = "",
    val latestAbsenceTier: AbsenceTier = AbsenceTier.TIER_0_SEAMLESS_PICKUP,
    val activeDiscoveryCount: Int = 0,
    val activeReflectionCount: Int = 0
)
