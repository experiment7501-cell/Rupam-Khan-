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

            // 1. Cancel any pending debounced backups, periodic check-in worker & scheduled alarms BEFORE wiping DBs
            runCatching { com.jarvis.assistant.data.JarvisAutoBackupWorker.cancelPendingBackup() }
            runCatching { ProactiveCompanionWorker.cancelPeriodicHeartbeat(appCtx) }
            runCatching { InnerWorldWorker.cancel(appCtx) }
            runCatching {
                vaultDb.queryReminders().forEach { rem ->
                    com.jarvis.assistant.reminders.ReminderAlarmScheduler.cancelReminder(appCtx, rem.id)
                    com.jarvis.assistant.reminders.ReminderNotificationHelper.cancelReminderNotification(appCtx, rem.id)
                }
            }
            runCatching {
                autoDb.getPendingFollowUps().forEach { fu ->
                    com.jarvis.assistant.autoreply.CommitmentReminderScheduler.cancelFollowUp(appCtx, fu.id)
                }
            }

            // 2. Atomically wipe all encrypted SQLite v19 tables, Vault tables, caches & local backup files
            autoDb.clearAllData()
            vaultDb.clearAllVaultData()
            runCatching { com.jarvis.assistant.autoreply.JarvisNotificationListenerService.clearAllCaches() }
            runCatching { com.jarvis.assistant.autoreply.AutoReplyBriefingCoordinator.onHistoryCleared(appCtx) }
            runCatching { com.jarvis.assistant.data.BackupVaultManager.clearAllBackups(appCtx) }
            runCatching { com.jarvis.assistant.reminders.ReminderVoiceCacheManager.clearAllCache(appCtx) }

            // 3. Clear ALL companion, persistence, settings-sync & legacy API key SharedPreferences stores
            listOf(
                "jarvis_v45_persistence_prefs",
                "jarvis_v5_zero_greeting_prefs",
                "jarvis_v5_deep_reflection_prefs",
                "jarvis_v5_ambient_world_anchor",
                "jarvis_v7_inner_world_prefs",
                "jarvis_native_sync_prefs",
                "CapWebViewSettings"
            ).forEach { prefName ->
                runCatching {
                    appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit()
                }
            }
            runCatching {
                com.jarvis.assistant.ui.onboarding.FirstInstallWelcomeGate.clearWelcomeSeenPref(appCtx)
            }

            // 4. Reset personalization config AND saved Gemini API key + PC pairing credentials
            configRepo.resetForFreshDay0Sync()
            runCatching {
                kotlinx.coroutines.runBlocking {
                    com.jarvis.assistant.data.JarvisSettingsStore.getInstance(appCtx).resetToDefaults()
                }
            }
            runCatching {
                com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.getInstance(appCtx)
                    .unpairAndWipe(wipeSkillsAndAudits = true, nowMs = nowMs)
            }
            runCatching {
                com.jarvis.assistant.youtube.YouTubeSmartPreferences.setAutoAdSkipEnabled(appCtx, true)
                com.jarvis.assistant.voice.NativeAudioEngine.setHardwareCallAecModeEnabled(appCtx, false)
            }

            // 5. Reset ALL in-memory V1-V5 singletons cleanly (zero stale split-brain state)
            UnifiedConversationMemory.clearForTesting()
            UnifiedMemoryRepository.resetInstanceForTesting()
            ProactivePresenceEngine.clearForTesting()
            RealLifeHabitObserver.clearForTesting()
            NativeVocalMicroExpressionDirector.clearForTesting()
            ZeroGreetingEngine.clearForTesting(appCtx)
            DeepPatternReflectionEngine.clearForTesting(appCtx)
            AmbientWorldAnchorEngine.clearForTesting(appCtx)
            MoodContagionEngine.clearForTesting()
            TypingRhythmSensor.clearForTesting()
            SubtextContradictionEngine.clearForTesting()
            EmpathyListeningLock.clearForTesting()
            HumanCadenceEngine.clearForTesting()
            SlangAndLoreEngine.clearForTesting()
            SocialContextShield.deactivate(appCtx)
            VisualCoPresenceEngine.clearForTesting()
            QuietCoWorkingMode.clearForTesting()
            BackgroundSurvivalLocks.clearForTesting(appCtx)
            com.jarvis.assistant.autoreply.CallerIntelligencePipeline.clearHttp429CooldownForTesting(appCtx)
            JarvisBioClock.clearSimulationForTesting()
            LocalAcousticMoodSensor.clearForTesting()
            SelfIdentityManifestRepository.clearForTesting()
            IdentityRenameBridge.clearForTesting()
            com.jarvis.assistant.voice.GeminiModelResolver.clearAllOverridesAndCache(appCtx)
            com.jarvis.assistant.pcautomation.PcAutomationOrchestrator.clearRuntimeStateForWipe(appCtx, nowMs)
            LanguageSoulEngine.resetToDay0()
            CuriosityEngine.resetToDay0()
            AntiRepetitionLedger.resetToDay0(appCtx)
            RealTimePsychePulse.resetForTesting()
            EmotionalArcDirector.clearForTesting()
            LivingVaultsSoulBridge.resetToDay0()
            InnerWorldEngine.resetToDay0(appCtx)
            AbsenceAwarenessEngine.clearForTesting()
            UnifiedAmbientFusionEngine.clearForTesting()
            Layer6TurnArbitrator.clearForTesting()
            AdaptiveHabitAndTasteEngine.resetToDay0(appCtx)
            runCatching { com.jarvis.assistant.memory.UnifiedTimelineRepository.getInstance(appCtx).clearAllForFreshStartWipe() }
            runCatching {
                com.jarvis.assistant.handoff.OneSoulHandoffRuntime.getInstance(appCtx)
                    .requestApiKeyRevoke("android_fresh_start")
            }
            JarvisPipelineDiagnostics.clearAll()

            // 6. Re-seed exact Day-0 clean baseline in SQLite + StateFlows
            val cleanBond = BondEscalationEngine.resetBondToStage1(appCtx, nowMs)
            val cleanAffective = AffectiveNeuroEngine.resetToDay0FreshStartSync(appCtx, nowMs)
            SelfIdentityManifestRepository.loadOrInitialize(appCtx, nowMs = nowMs)
            ReactiveTimeMoodEngine.updateSignals(
                userName = "",
                languageMode = LanguageSoulEngine.currentMode,
                register = LanguageSoulEngine.activeRegister,
                pcConnected = false,
                isIncognito = false,
                pendingAutoReplies = 0,
                openLoopHint = "",
                nowMs = nowMs
            )
            UnifiedSoulSnapshotRepository.resetToDay0(nowMs)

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
