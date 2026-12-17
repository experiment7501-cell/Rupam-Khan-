package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.voice.SilentHoldMuteController
import java.time.Instant
import java.time.ZoneId

/**
 * JARVIS V7 Wave 5 (Layer 6 Turn Arbitrator) — Strict Mutual Exclusion (`<= 1` quirk/turn)
 * & ContextBudgetOrchestrator Integration (`<= 100` tokens, `ZeroCreepinessSanitizer` guarded).
 *
 * Priority Ranking per casual turn:
 * 1. Due Active Friendly Bet (`checkAfterMs <= nowMs`)
 * 2. Rare Tip-of-the-Tongue (TOT) Pause-and-Recover (`10–12%`, non-consecutive)
 * 3. Rare Organic Self-Correction (`10–15%`, non-consecutive)
 *
 * Guarantees AT MOST ONE Layer-6 quirk executes on any single turn and returns zero quirks when
 * any empathy, stress (`>= 0.55f`), hurt (`> 15f`), shield, urgency, or exact-precision lock is active.
 */
object Layer6TurnArbitrator {

    fun arbitrateCasualTurn(
        context: Context,
        userText: String,
        recalledMemorySnippet: String = "",
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        acousticStress: Float = 0f,
        hurtScore: Float = 0f,
        sadnessLockActive: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = EmpathyListeningLock.currentState.antiFixItMode,
        wingmanShieldActive: Boolean = SocialContextShield.isActive(),
        silentHoldActive: Boolean = SilentHoldMuteController.shouldBlockAudioUplink(),
        quietHoursActive: Boolean? = null,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Layer6TurnArbitrationResult {
        val appCtx = context.applicationContext
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val resolvedQuietHours = quietHoursActive ?: runCatching {
            val hour = Instant.ofEpochMilli(nowMs).atZone(zoneId).hour
            UserConfigRepository.getInstance(appCtx).currentConfig.isWithinQuietHours(hour)
        }.getOrDefault(false)

        val exactOverride = HumanMemoryRecallFilter.isExactRecallQuery(userText)
        val techOrMixed = HumanSelfCorrectionEngine.isTechnicalFactualOrMixedTurn(userText)

        // Priority 1: Due Friendly Bet callback on calm unshielded turn
        val dueBet = if (!exactOverride && !techOrMixed) {
            FriendlyBetsEngine.collectDueBetCallback(
                db = db,
                nowMs = nowMs,
                language = language,
                sadnessLockActive = sadnessLockActive,
                dominantDrive = dominantDrive,
                antiFixItMode = antiFixItMode,
                hurtScore = hurtScore,
                acousticStress = acousticStress,
                wingmanShieldActive = wingmanShieldActive,
                silentHoldActive = silentHoldActive,
                quietHoursActive = resolvedQuietHours,
                activeCall = activeCall,
                isPriorityP1ToP3Active = isPriorityP1ToP3Active,
                markSurfacedInSession = true
            )
        } else {
            null
        }

        if (dueBet != null) {
            AntiRepetitionLedger.recordLayer6TurnCadence(usedSelfCorrection = false, usedTotRecall = false)
            val safeDirective = ZeroCreepinessSanitizer.sanitize(dueBet.callbackHint)
            return Layer6TurnArbitrationResult(
                selectedQuirkSlot = "DUE_FRIENDLY_BET",
                directive = safeDirective,
                dueBetSurfaced = dueBet,
                totApplied = false,
                selfCorrectionApplied = false,
                exactRecallOverride = false
            )
        }

        // Priority 2: Rare TOT Memory Recall (if memory snippet supplied and not blocked)
        val memoryResult = if (recalledMemorySnippet.isNotBlank()) {
            HumanMemoryRecallFilter.filterMemorySnippetForPrompt(
                memorySnippet = recalledMemorySnippet,
                userQuery = userText,
                language = language,
                context = appCtx,
                nowMs = nowMs,
                zoneId = zoneId,
                acousticStress = acousticStress,
                hurtScore = hurtScore,
                sadnessLockActive = sadnessLockActive,
                dominantDrive = dominantDrive,
                antiFixItMode = antiFixItMode,
                wingmanShieldActive = wingmanShieldActive,
                silentHoldActive = silentHoldActive,
                quietHoursActive = resolvedQuietHours,
                activeCall = activeCall,
                isPriorityP1ToP3Active = isPriorityP1ToP3Active,
                allowTotThisTurn = true
            )
        } else {
            null
        }

        if (memoryResult != null && memoryResult.totPauseTriggered) {
            AntiRepetitionLedger.recordLayer6TurnCadence(usedSelfCorrection = false, usedTotRecall = true)
            val safeDirective = ZeroCreepinessSanitizer.sanitize(memoryResult.filteredText)
            return Layer6TurnArbitrationResult(
                selectedQuirkSlot = "TOT_MEMORY_RECALL",
                directive = safeDirective,
                dueBetSurfaced = null,
                totApplied = true,
                selfCorrectionApplied = false,
                exactRecallOverride = false
            )
        }

        // Priority 3: Rare Organic Self-Correction (10–15% cap, never consecutive)
        val selfCorr = HumanSelfCorrectionEngine.evaluateTurn(
            context = appCtx,
            userText = userText,
            language = language,
            acousticStress = acousticStress,
            hurtScore = hurtScore,
            sadnessLockActive = sadnessLockActive,
            dominantDrive = dominantDrive,
            antiFixItMode = antiFixItMode,
            wingmanShieldActive = wingmanShieldActive,
            silentHoldActive = silentHoldActive,
            quietHoursActive = resolvedQuietHours,
            activeCall = activeCall,
            isPriorityP1ToP3Active = isPriorityP1ToP3Active,
            allowTriggerThisTurn = true,
            nowMs = nowMs,
            zoneId = zoneId
        )

        AntiRepetitionLedger.recordLayer6TurnCadence(
            usedSelfCorrection = selfCorr.triggered,
            usedTotRecall = false
        )

        if (selfCorr.triggered && selfCorr.directive.isNotBlank()) {
            val safeDirective = ZeroCreepinessSanitizer.sanitize(selfCorr.directive)
            return Layer6TurnArbitrationResult(
                selectedQuirkSlot = "SELF_CORRECTION",
                directive = safeDirective,
                dueBetSurfaced = null,
                totApplied = false,
                selfCorrectionApplied = true,
                exactRecallOverride = exactOverride
            )
        }

        val fallbackFuzzyDirective = if (memoryResult != null && memoryResult.filteredText.isNotBlank()) {
            ZeroCreepinessSanitizer.sanitize(memoryResult.filteredText)
        } else {
            ""
        }
        return Layer6TurnArbitrationResult(
            selectedQuirkSlot = "NONE",
            directive = fallbackFuzzyDirective,
            dueBetSurfaced = null,
            totApplied = false,
            selfCorrectionApplied = false,
            exactRecallOverride = exactOverride,
            suppressedReason = selfCorr.blockedReason
        )
    }

    fun buildWave5ContextCandidates(
        arbitration: Layer6TurnArbitrationResult
    ): List<ContextBudgetCandidate> {
        val clean = ZeroCreepinessSanitizer.sanitize(arbitration.directive)
        if (clean.isEmpty()) return emptyList()
        return when (arbitration.selectedQuirkSlot) {
            "DUE_FRIENDLY_BET" -> listOf(
                ContextBudgetCandidate(
                    id = "layer6_due_friendly_bet",
                    priority = ContextBudgetOrchestrator.PRIORITY_LAYER6_DUE_BET,
                    text = clean,
                    suppressIfVetoed = true
                )
            )
            "TOT_MEMORY_RECALL" -> listOf(
                ContextBudgetCandidate(
                    id = "layer6_tot_recall",
                    priority = ContextBudgetOrchestrator.PRIORITY_LAYER6_TEXTURE,
                    text = clean,
                    suppressIfVetoed = true
                )
            )
            "SELF_CORRECTION" -> listOf(
                ContextBudgetCandidate(
                    id = "layer6_self_correction",
                    priority = ContextBudgetOrchestrator.PRIORITY_LAYER6_TEXTURE,
                    text = clean,
                    suppressIfVetoed = true
                )
            )
            else -> emptyList()
        }
    }

    fun clearForTesting() {
        HumanSelfCorrectionEngine.clearForTesting()
        HumanMemoryRecallFilter.clearForTesting()
        FriendlyBetsEngine.clearSessionSurfacingForTesting()
    }
}
