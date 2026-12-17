package com.jarvis.assistant.hyperawareness

enum class BackchannelBlendMode(val wireValue: String) {
    SUPPRESSED("SUPPRESSED"),
    QUIET_HMM_ONLY("QUIET_HMM_ONLY"),
    MIX_SNAP_AND_HMM("MIX_SNAP_AND_HMM")
}

data class ProsodySculptorPlan(
    val witGain: Float,                        // Strictly 0.0f under Sadness / Stress>=0.65 / Hurt>20 / Wingman Shield
    val burstinessDirective: String,
    val microHesitationEnabled: Boolean,
    val backchannelMode: BackchannelBlendMode,
    val allowHypotheticalCuriosityHook: Boolean,
    val safetyVetoReason: String,
    val promptLine: String
)

/**
 * JARVIS V7 Wave 3 — Extreme Layer 3: `ProsodySculptor`.
 *
 * Crafts natural human cadence, sentence burstiness, micro-hesitations (`...`), selective
 * `proactive_audio` backchannel blending (short story snaps + quiet "hmm" cues), and gated
 * dry wit / curiosity hooks.
 *
 * **ABSOLUTE EMPATHY SAFETY OVERRIDE (Lock 1)**:
 * Unconditionally forces `witGain = 0.0f` and disables witty reframing & hypothetical banter
 * whenever ANY of these four conditions hold:
 * 1. `sadnessEmpathyLock` (`SADNESS_EMPATHY_LOCK`)
 * 2. `acousticStress >= 0.65f`
 * 3. `hurtScore > 20f`
 * 4. `wingmanShieldActive` (`SocialContextShield`)
 */
object ProsodySculptor {

    const val ACOUSTIC_STRESS_VETO_THRESHOLD = 0.65f
    const val HURT_SCORE_VETO_THRESHOLD = 20.0f

    fun sculpt(
        arcPlan: EmotionalArcPlan,
        matrixDecision: MicroMacroAffectDecision,
        affectiveState: JarvisAffectiveStateRecord,
        acousticStress: Float,
        wingmanShieldActive: Boolean,
        isStorySharingTurn: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        bondStageNumber: Int = 2
    ): ProsodySculptorPlan {
        val vetoReason = when {
            isPriorityP1ToP3Active -> "p1_p3_priority"
            wingmanShieldActive -> "wingman_privacy_shield"
            arcPlan.sadnessEmpathyLock -> "sadness_empathy_lock"
            acousticStress >= ACOUSTIC_STRESS_VETO_THRESHOLD -> "acoustic_stress_high"
            affectiveState.hurtScore > HURT_SCORE_VETO_THRESHOLD -> "hurt_guard_active"
            else -> ""
        }

        // Absolute Empathy & Privacy Safety Override
        if (vetoReason.isNotEmpty()) {
            val backchannel = if (arcPlan.sadnessEmpathyLock || acousticStress >= ACOUSTIC_STRESS_VETO_THRESHOLD) {
                BackchannelBlendMode.QUIET_HMM_ONLY
            } else {
                BackchannelBlendMode.SUPPRESSED
            }
            val directive = when (vetoReason) {
                "wingman_privacy_shield" ->
                    "Public privacy shield: neutral polite friend tone, concise steady rhythm, zero teasing or private callbacks."
                "sadness_empathy_lock" ->
                    "Turn-1 Empathy Lock: tender unhurried voice (${matrixDecision.stillnessGear.minPauseMs}-${matrixDecision.stillnessGear.maxPauseMs}ms pauses), brief natural '...' pauses ok, ZERO jokes, ZERO silver-lining."
                "acoustic_stress_high" ->
                    "High stress care: gentle slow cadence, calm validation only, zero wit or advice lectures."
                "hurt_guard_active" ->
                    "Dignified quiet distance: short measured replies, zero playful teasing until warmth repairs."
                else ->
                    "Direct clear cadence for urgent assistance."
            }
            return ProsodySculptorPlan(
                witGain = 0.0f,
                burstinessDirective = directive,
                microHesitationEnabled = arcPlan.sadnessEmpathyLock,
                backchannelMode = backchannel,
                allowHypotheticalCuriosityHook = false,
                safetyVetoReason = vetoReason,
                promptLine = directive
            )
        }

        val baseWit = when (bondStageNumber.coerceIn(1, 5)) {
            1 -> 0.18f
            2 -> 0.42f
            3 -> 0.65f
            4 -> 0.78f
            else -> 0.85f
        }
        val witGain = (baseWit * arcPlan.witGainCeiling * (0.6f + 0.4f * matrixDecision.macroProfile.dopamine))
            .coerceIn(0.05f, 1.0f)

        val backchannelMode = if (isStorySharingTurn) {
            BackchannelBlendMode.MIX_SNAP_AND_HMM
        } else {
            BackchannelBlendMode.QUIET_HMM_ONLY
        }

        val microHesitation = matrixDecision.stillnessGear != StillnessGear.RAPID_SNAP
        val allowHook = !isStorySharingTurn && witGain >= 0.35f && matrixDecision.macroProfile.dopamine >= 0.45f

        val pauseNote = "${matrixDecision.stillnessGear.minPauseMs}-${matrixDecision.stillnessGear.maxPauseMs}ms"
        val expressiveNote = if (arcPlan.rareExpressiveUsed.isNotEmpty()) {
            "Earned ${arcPlan.rareExpressiveUsed} touch ok; "
        } else {
            ""
        }
        val storyNote = if (isStorySharingTurn) {
            "React with brief natural snaps + quiet 'hmm' cues; "
        } else {
            ""
        }
        val burstNote = if (microHesitation) {
            "Mix short punchy reactions with relaxed thoughts (natural '...' breath, $pauseNote pace)."
        } else {
            "Snappy conversational burstiness ($pauseNote pace)."
        }
        val witNote = if (witGain >= 0.45f) " Light dry wit ok." else ""

        val promptLine = "$expressiveNote$storyNote$burstNote$witNote".trim()

        return ProsodySculptorPlan(
            witGain = witGain,
            burstinessDirective = burstNote,
            microHesitationEnabled = microHesitation,
            backchannelMode = backchannelMode,
            allowHypotheticalCuriosityHook = allowHook,
            safetyVetoReason = "",
            promptLine = promptLine
        )
    }
}
