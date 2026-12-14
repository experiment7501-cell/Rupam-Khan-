package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.JarvisVaultDatabase

/**
 * Result of executing the atomic "Complete Fresh-Start Wipe (Reset Everything to Day 0)"
 * inside the 5-Tap Hidden Developer Vault.
 */
data class FreshStartWipeReport(
    val success: Boolean,
    val bondScoreAfterWipe: Int,
    val valenceAfterWipe: Float,
    val arousalAfterWipe: Float,
    val attachmentAfterWipe: Float,
    val hurtScoreAfterWipe: Float,
    val socialReceptivityAfterWipe: Int,
    val remainingMemoriesCount: Int,
    val remainingSessionsCount: Int,
    val error: String? = null
)

/**
 * Atomic Day-0 Fresh-Start Wiper.
 * Clears ALL encrypted SQLite tables (JarvisAutonomousDatabase v19 + JarvisVaultDatabase),
 * resets companion/identity personalization back to true Day-0 defaults (preserving only
 * the user's Gemini API key in JarvisSettingsStore), clears all in-memory soul singletons,
 * greeting ring buffers, Wingman/Visual TTL caches, and re-initializes exact Day-0 baseline:
 * - Bond Score = 0 (Stage 1)
 * - Valence = 60, Arousal = 50, Attachment = 15, Hurt = 0, SocialReceptivity = 70
 * - 0 memories, 0 episodic memories, 0 lore/bets/arcs, 0 fake Home replies.
 */
object JarvisFreshStartWiper {

    fun executeCompleteFreshStartWipe(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): FreshStartWipeReport {
        val appCtx = context.applicationContext
        return try {
            val autoDb = JarvisAutonomousDatabase.getInstance(appCtx)
            val vaultDb = JarvisVaultDatabase.getInstance(appCtx)
            val configRepo = UserConfigRepository.getInstance(appCtx)

            // 1. Atomically wipe all encrypted SQLite v19 tables & Vault chat/memory/greeting tables
            autoDb.clearAllData()
            vaultDb.clearAllVaultData()

            // 2. Clear companion SharedPreferences caches (ZeroGreeting, Wingman, Ambient Anchor, Survival locks)
            listOf(
                "jarvis_v5_zero_greeting_prefs",
                "jarvis_zero_greeting_ring_v5",
                "jarvis_ambient_world_anchor_v5",
                "jarvis_social_context_shield_v45",
                "jarvis_bg_survival_locks_v45",
                "jarvis_quiet_coworking_v45"
            ).forEach { prefName ->
                runCatching {
                    appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit()
                }
            }

            // 3. Reset personalization config cleanly to Day-0 defaults (empty userName, JARVIS, receptivity=70)
            configRepo.resetForFreshDay0Sync()

            // 4. Reset all in-memory singletons cleanly (zero stale split-brain state)
            UnifiedConversationMemory.clearForTesting()
            NativeVocalMicroExpressionDirector.clearForTesting()
            ZeroGreetingEngine.clearForTesting(appCtx)
            TypingRhythmSensor.clearForTesting()
            SubtextContradictionEngine.clearForTesting()
            EmpathyListeningLock.clearForTesting()
            HumanCadenceEngine.clearForTesting()
            SocialContextShield.deactivate(appCtx)
            VisualCoPresenceEngine.clearForTesting()
            QuietCoWorkingMode.clearForTesting()
            JarvisBioClock.clearSimulationForTesting()
            LocalAcousticMoodSensor.clearForTesting()
            SelfIdentityManifestRepository.clearForTesting()
            IdentityRenameBridge.clearForTesting()
            JarvisPipelineDiagnostics.clearAll()

            // 5. Re-seed exact Day-0 clean baseline in SQLite + StateFlows
            val cleanBond = BondEscalationEngine.resetBondToStage1(appCtx, nowMs)
            val cleanAffective = AffectiveNeuroEngine.resetToDay0FreshStartSync(appCtx, nowMs)
            SelfIdentityManifestRepository.loadOrInitialize(appCtx, nowMs = nowMs)

            FreshStartWipeReport(
                success = true,
                bondScoreAfterWipe = cleanBond.bondScore,
                valenceAfterWipe = cleanAffective.valence,
                arousalAfterWipe = cleanAffective.arousal,
                attachmentAfterWipe = cleanAffective.attachment,
                hurtScoreAfterWipe = cleanAffective.hurtScore,
                socialReceptivityAfterWipe = configRepo.currentConfig.socialReceptivityScore,
                remainingMemoriesCount = vaultDb.memories.value.size + autoDb.getAllEpisodicMemories(nowMs = nowMs, includeExpired = true).size,
                remainingSessionsCount = vaultDb.chatSessions.value.size
            )
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError(
                component = "FreshStartWiper",
                message = "Complete Fresh-Start Wipe failed",
                throwable = e,
                nowMs = nowMs
            )
            FreshStartWipeReport(
                success = false,
                bondScoreAfterWipe = -1,
                valenceAfterWipe = -1f,
                arousalAfterWipe = -1f,
                attachmentAfterWipe = -1f,
                hurtScoreAfterWipe = -1f,
                socialReceptivityAfterWipe = -1,
                remainingMemoriesCount = -1,
                remainingSessionsCount = -1,
                error = e.message ?: "Unknown wipe error"
            )
        }
    }
}
