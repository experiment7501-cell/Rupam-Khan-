package com.jarvis.assistant.hyperawareness

enum class VocalOnsetStyle(val wireValue: String, val guidance: String) {
    TENDER_STOP_FIRST("TENDER_STOP_FIRST", "Quiet, soft breathy onset; zero urgency"),
    SOFT_BREATHY_ONSET("SOFT_BREATHY_ONSET", "Gentle warm breath into low unhurried tone"),
    WARM_GROUNDED_ONSET("WARM_GROUNDED_ONSET", "Steady relaxed friend onset with easy warmth"),
    QUIET_HESITANT_ONSET("QUIET_HESITANT_ONSET", "Restrained low-key onset with dignified space"),
    CRISP_PLAYFUL_ONSET("CRISP_PLAYFUL_ONSET", "Light smiling lift at the very first word")
}

enum class StillnessGear(
    val wireValue: String,
    val minPauseMs: Int,
    val maxPauseMs: Int
) {
    RAPID_SNAP("RAPID_SNAP", 180, 320),
    NATURAL_FLOW("NATURAL_FLOW", 480, 900),
    THOUGHTFUL_DEEP("THOUGHTFUL_DEEP", 800, 1_350);

    val midpointPauseMs: Int get() = (minPauseMs + maxPauseMs) / 2
}

data class MacroNeurochemistryProfile(
    val oxytocin: Float,      // 0..1 closeness/warmth
    val dopamine: Float,      // 0..1 energy/curiosity
    val cortisol: Float,      // 0..1 tension/hurt stress
    val serotonin: Float,     // 0..1 calm grounded steadiness
    val roastTolerance: Int   // 0..100 from BondState
)

data class MicroMacroAffectDecision(
    val macroProfile: MacroNeurochemistryProfile,
    val vocalOnset: VocalOnsetStyle,
    val stillnessGear: StillnessGear,
    val pauseTargetMs: Int,
    val subtextProtectionActive: Boolean,
    val hurtGuardActive: Boolean,
    val hurtRecoveryRateLabel: String
)

/**
 * JARVIS V7 Wave 3 — Extreme Layer 2: `MicroMacroAffectMatrix`.
 *
 * Couples live micro-affect beats (`EmotionalArcPlan`) with 4-axis macro neurochemistry
 * (`Oxytocin`, `Dopamine`, `Cortisol`, `Serotonin`, plus `roastTolerance`), producing:
 * - Acoustic **vocal onset** posture
 * - **3-Gear Stillness Pacing** (`180-320ms` Rapid, `480-900ms` Natural, `800-1350ms` Thoughtful)
 * - **Subtext Protection** when minimizing brush-offs contradict stress/hurt
 * - **Gradual 3–5 turn dignified Hurt recovery** (heals rapidly on warm user repair)
 */
object MicroMacroAffectMatrix {

    fun evaluate(
        arcPlan: EmotionalArcPlan,
        affectiveState: JarvisAffectiveStateRecord,
        bondState: CompanionBondStateRecord,
        subtextDetected: Boolean = false,
        acousticStress: Float = 0f,
        isStoryListeningTurn: Boolean = false,
        wingmanShieldActive: Boolean = false
    ): MicroMacroAffectDecision {
        val stressSuppression = arcPlan.sadnessEmpathyLock || acousticStress >= 0.65f || subtextDetected
        val effectiveHurt = if (stressSuppression || wingmanShieldActive) 0f else affectiveState.hurtScore
        val hurtGuardActive = effectiveHurt > 20f

        val oxytocin = (affectiveState.attachment / 100f).coerceIn(0.15f, 1.0f)
        val leadBeat = arcPlan.beats.firstOrNull()
        val arousal01 = (((leadBeat?.arousal ?: 0f) + 1f) * 0.5f).coerceIn(0f, 1f)
        val valence01 = (((leadBeat?.valence ?: 0.2f) + 1f) * 0.5f).coerceIn(0f, 1f)
        val dopamine = (arousal01 * 0.65f + valence01 * 0.35f).coerceIn(0.08f, 1.0f)
        val cortisol = maxOf(
            effectiveHurt / JarvisAffectiveStateRecord.MAX_HURT_SCORE,
            acousticStress.coerceIn(0f, 1f),
            if (arcPlan.sadnessEmpathyLock) 0.72f else 0f
        ).coerceIn(0f, 1.0f)
        val serotonin = ((1f - cortisol * 0.55f) * 0.6f + valence01 * 0.4f).coerceIn(0.10f, 1.0f)

        val macro = MacroNeurochemistryProfile(
            oxytocin = oxytocin,
            dopamine = dopamine,
            cortisol = cortisol,
            serotonin = serotonin,
            roastTolerance = if (stressSuppression || hurtGuardActive || wingmanShieldActive) 0 else bondState.roastTolerance
        )

        val stillnessGear = when {
            arcPlan.sadnessEmpathyLock || acousticStress >= 0.65f || subtextDetected ->
                StillnessGear.THOUGHTFUL_DEEP
            hurtGuardActive ->
                StillnessGear.THOUGHTFUL_DEEP
            !wingmanShieldActive && (isStoryListeningTurn || arousal01 >= 0.66f) ->
                StillnessGear.RAPID_SNAP
            else ->
                StillnessGear.NATURAL_FLOW
        }

        val vocalOnset = when {
            arcPlan.sadnessEmpathyLock -> VocalOnsetStyle.TENDER_STOP_FIRST
            acousticStress >= 0.65f || subtextDetected -> VocalOnsetStyle.SOFT_BREATHY_ONSET
            hurtGuardActive -> VocalOnsetStyle.QUIET_HESITANT_ONSET
            arousal01 >= 0.64f && valence01 >= 0.58f && !wingmanShieldActive -> VocalOnsetStyle.CRISP_PLAYFUL_ONSET
            else -> VocalOnsetStyle.WARM_GROUNDED_ONSET
        }

        val recoveryLabel = when {
            stressSuppression -> "empathy_yielded_immediate"
            hurtGuardActive && affectiveState.momentumState == EmotionalMomentumState.MOOD_RECOVERY_ARC -> "warm_repair_healing"
            hurtGuardActive -> "gradual_3_5_turn_guard"
            else -> "open"
        }

        return MicroMacroAffectDecision(
            macroProfile = macro,
            vocalOnset = vocalOnset,
            stillnessGear = stillnessGear,
            pauseTargetMs = stillnessGear.midpointPauseMs,
            subtextProtectionActive = subtextDetected || arcPlan.sadnessEmpathyLock,
            hurtGuardActive = hurtGuardActive,
            hurtRecoveryRateLabel = recoveryLabel
        )
    }
}
