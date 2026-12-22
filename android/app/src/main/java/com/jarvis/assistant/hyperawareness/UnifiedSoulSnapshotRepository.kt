package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LanguageMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * JARVIS V6.5 Pillar 0 — Single Authoritative Soul Snapshot.
 *
 * Eliminates every split-brain metric between `Last-Turn Live Pipeline Diagnostics`,
 * `Neurochemistry & Bio-Clock`, `HomePresenceState`, `LivingVaults`, and SQLite.
 * Day-0 baseline is deterministically identical across every screen:
 *   bond=0, stage=1, attachment=15/100, roastTolerance=15, valence=60, arousal=50, hurt=0.
 */
@Keep
data class UnifiedSoulSnapshot(
    val bondScore: Int = CompanionBondStateRecord.DEFAULT_BOND_SCORE,
    val bondStageNumber: Int = 1,
    val roastTolerance: Int = CompanionBondStateRecord.DEFAULT_ROAST_TOLERANCE,
    val valence: Float = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
    val arousal: Float = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
    val attachment: Float = JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT,
    val hurtScore: Float = JarvisAffectiveStateRecord.DEFAULT_HURT_SCORE,
    val socialReceptivity: Int = 70,
    val dominantDrive: DominantInternalDrive = DominantInternalDrive.WARM_COMPANION,
    val bioClockPhase: BioClockPhase = JarvisBioClock.currentPhase(),
    val languageMode: LanguageMode = LanguageSoulEngine.currentMode,
    val activeRegister: AssistantLanguage = LanguageSoulEngine.activeRegister,
    val opinionsCount: Int = 0,
    val evolutionCount: Int = 0,
    val parkedThreadsCount: Int = 0,
    val chaptersCount: Int = 0,
    val recentOpeningsCount: Int = 0,
    val updatedAtMs: Long = 0L
)

object UnifiedSoulSnapshotRepository {

    private val lock = Any()

    @Volatile
    private var lastContext: Context? = null

    private val _soulSnapshotFlow = MutableStateFlow(UnifiedSoulSnapshot())
    val soulSnapshotFlow: StateFlow<UnifiedSoulSnapshot> = _soulSnapshotFlow.asStateFlow()

    val current: UnifiedSoulSnapshot
        get() = _soulSnapshotFlow.value

    fun getInstance(context: Context): UnifiedSoulSnapshotRepository {
        lastContext = context.applicationContext
        return this
    }

    fun refreshNow(nowMs: Long = System.currentTimeMillis()): UnifiedSoulSnapshot {
        val ctx = lastContext
        return if (ctx != null) refreshFromDatabase(ctx, nowMs) else current
    }

    fun refreshFromDatabase(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): UnifiedSoulSnapshot = synchronized(lock) {
        val appCtx = context.applicationContext
        lastContext = appCtx
        val db = JarvisAutonomousDatabase.getInstance(appCtx)
        val bond = runCatching { db.getCompanionBondState() }.getOrDefault(CompanionBondStateRecord())
        val aff = runCatching { db.getAffectiveState() }.getOrDefault(JarvisAffectiveStateRecord())
        val receptivity = runCatching {
            UserConfigRepository.getInstance(appCtx).currentConfig.socialReceptivityScore
        }.getOrDefault(70)
        val livePhase = JarvisBioClock.currentPhase(nowMs)
        JarvisPipelineDiagnostics.syncLiveBioPhase(livePhase)
        val opinionsCount = runCatching { db.getAllCompanionOpinions(limit = 50).size }.getOrDefault(0)
        val evoCount = runCatching { db.getRecentSelfEvolutionMilestones(limit = 50).size }.getOrDefault(0)
        val parkedCount = runCatching { db.getActiveParkedThreadsCount(nowMs = nowMs) }.getOrDefault(0)
        val chaptersCount = runCatching { db.getFriendshipChaptersCount() }.getOrDefault(0)
        val ringCount = runCatching { ZeroGreetingEngine.getRecentOpenings(appCtx).size }.getOrDefault(0)

        val next = UnifiedSoulSnapshot(
            bondScore = bond.bondScore,
            bondStageNumber = bond.effectiveStageAt(nowMs, receptivity).stageNumber,
            roastTolerance = bond.roastTolerance,
            valence = aff.valence,
            arousal = aff.arousal,
            attachment = aff.attachment,
            hurtScore = aff.hurtScore,
            socialReceptivity = receptivity,
            dominantDrive = aff.dominantDrive,
            bioClockPhase = livePhase,
            languageMode = LanguageSoulEngine.currentMode,
            activeRegister = LanguageSoulEngine.activeRegister,
            opinionsCount = opinionsCount,
            evolutionCount = evoCount,
            parkedThreadsCount = parkedCount,
            chaptersCount = chaptersCount,
            recentOpeningsCount = ringCount,
            updatedAtMs = nowMs
        )
        _soulSnapshotFlow.value = next
        // Keep idle pipeline diagnostics locked to the same live SoulSnapshot + BioPhase
        JarvisPipelineDiagnostics.syncFromUnifiedSoul(next)
        next
    }

    fun updateLiveBioPhase(phase: BioClockPhase) = synchronized(lock) {
        val next = _soulSnapshotFlow.value.copy(bioClockPhase = phase)
        _soulSnapshotFlow.value = next
        JarvisPipelineDiagnostics.syncLiveBioPhase(phase)
    }

    fun resetToDay0(nowMs: Long = System.currentTimeMillis()): UnifiedSoulSnapshot = synchronized(lock) {
        val livePhase = JarvisBioClock.currentPhase(nowMs)
        JarvisPipelineDiagnostics.syncLiveBioPhase(livePhase)
        val clean = UnifiedSoulSnapshot(
            bondScore = CompanionBondStateRecord.DEFAULT_BOND_SCORE,
            bondStageNumber = 1,
            roastTolerance = CompanionBondStateRecord.DEFAULT_ROAST_TOLERANCE,
            valence = JarvisAffectiveStateRecord.DEFAULT_VALENCE,
            arousal = JarvisAffectiveStateRecord.DEFAULT_AROUSAL,
            attachment = JarvisAffectiveStateRecord.DEFAULT_ATTACHMENT,
            hurtScore = JarvisAffectiveStateRecord.DEFAULT_HURT_SCORE,
            socialReceptivity = 70,
            dominantDrive = DominantInternalDrive.WARM_COMPANION,
            bioClockPhase = livePhase,
            languageMode = LanguageSoulEngine.currentMode,
            activeRegister = LanguageSoulEngine.activeRegister,
            opinionsCount = 0,
            evolutionCount = 0,
            parkedThreadsCount = 0,
            chaptersCount = 0,
            recentOpeningsCount = 0,
            updatedAtMs = nowMs
        )
        _soulSnapshotFlow.value = clean
        JarvisPipelineDiagnostics.syncFromUnifiedSoul(clean)
        clean
    }
}
