package com.jarvis.assistant.hyperawareness

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.CommitmentSpeechArbiter
import com.jarvis.assistant.autoreply.DeviceSensorContextSampler
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.SensorDeviceAudioState
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.JarvisSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

data class LiveCompanionCheckInRunResult(
    val triggered: Boolean,
    val deliveryMode: CompanionDeliveryMode,
    val gateReason: String,
    val whisperCard: ProactiveWhisperCard?,
    val routeSettledWithBtDelay: Boolean,
    val gentleListenWindowOpened: Boolean
)

/**
 * Low-cost, event-driven `WorkManager` Companion Heartbeat (`>= 30m` periodic cadence; ZERO
 * continuous background mic/sensor polling) + Refinement 4 On-Demand "Test Live Companion
 * Check-In (5s)" executor.
 */
class ProactiveCompanionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val cfg = UserConfigRepository.getInstance(applicationContext).currentConfig
            if (cfg.companionMode == AutonomousCompanionMode.OFF) {
                return Result.success()
            }
            BackgroundSurvivalLocks.rehydrateAllAfterProcessRestart(applicationContext)
            val langCode = runCatching {
                JarvisSettingsStore.getInstance(applicationContext).current.language.bcp47
            }.getOrDefault("hi-IN")
            evaluateAndTriggerCompanionCheckIn(
                context = applicationContext,
                isLive5sTest = false,
                speakProsodyOpener = { rawProsodyText, bondStage ->
                    withContext(Dispatchers.IO) {
                        BackgroundSurvivalLocks.speakEphemeralProactiveNativeVoice(
                            context = applicationContext,
                            rawProsodyText = rawProsodyText,
                            languageCode = langCode,
                            bondStage = bondStage
                        )
                    }
                }
            )
            Result.success()
        } catch (ex: Exception) {
            Log.w(TAG, "ProactiveCompanionWorker error: ${ex.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "ProactiveCompWorker"
        private const val UNIQUE_PERIODIC_WORK = "jarvis_phase4_companion_heartbeat"
        private const val PERIODIC_INTERVAL_MINUTES = 30L

        fun schedulePeriodicHeartbeat(context: Context) {
            if (!WorkManager.isInitialized()) return
            runCatching {
                val req = PeriodicWorkRequestBuilder<ProactiveCompanionWorker>(
                    PERIODIC_INTERVAL_MINUTES,
                    TimeUnit.MINUTES
                )
                    .addTag("jarvis_phase4_companion")
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_PERIODIC_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    req
                )
                NightlyRoastSynthesizerWorker.scheduleNightlySynthesis(context.applicationContext)
                AutonomousDaydreamWorker.schedule(context.applicationContext)
                DeepPatternReflectionWorker.schedule(context.applicationContext)
                InnerWorldWorker.schedule(context.applicationContext)
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule periodic companion heartbeat: ${err.message}")
            }
        }

        fun cancelPeriodicHeartbeat(context: Context) {
            if (!WorkManager.isInitialized()) return
            kotlin.runCatching<Unit> {
                val wm = WorkManager.getInstance(context.applicationContext)
                wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
                NightlyRoastSynthesizerWorker.cancelNightlySynthesis(context.applicationContext)
                AutonomousDaydreamWorker.cancel(context.applicationContext)
                wm.cancelUniqueWork(DeepPatternReflectionWorker.UNIQUE_REFLECTION_WORK)
                InnerWorldWorker.cancel(context.applicationContext)
                Unit
            }
        }

        /**
         * Refinement 4: On-demand "Test Live Companion Check-In (5s)" runner for the Device tab.
         * Waits [countdownSeconds] (default 5s), runs real on-device sensor burst + 8-gate check
         * (bypassing only the 30-90m idle duration while still enforcing Public Speaker Guard &
         * Arbitrator priority), posts the Whisper Card, speaks via [speakOpener], runs the 350ms
         * Bluetooth A2DP->SCO route-settle guard + `EFFECT_TICK`, and triggers [open10sGentleListenWindow].
         */
        suspend fun runLive5sTestCheckIn(
            context: Context,
            countdownSeconds: Int = 5,
            onCountdownTick: ((Int) -> Unit)? = null,
            speakOpener: (suspend (String) -> Unit)? = null,
            speakProsodyOpener: (suspend (String, BondStage) -> Unit)? = null,
            open10sGentleListenWindow: (() -> Unit)? = null
        ): LiveCompanionCheckInRunResult {
            for (sec in countdownSeconds downTo 1) {
                onCountdownTick?.invoke(sec)
                delay(1_000L)
            }
            onCountdownTick?.invoke(0)
            return evaluateAndTriggerCompanionCheckIn(
                context = context,
                isLive5sTest = true,
                speakOpener = speakOpener,
                speakProsodyOpener = speakProsodyOpener,
                open10sGentleListenWindow = open10sGentleListenWindow
            )
        }

        /**
         * Full bounded Companion Brain check-in cycle (used by both WorkManager & Live 5s Test).
         * Strictly guarantees 0 Gemini network calls if ANY of the 8 safety gates or P6 Arbitrator fails.
         */
        suspend fun evaluateAndTriggerCompanionCheckIn(
            context: Context,
            isLive5sTest: Boolean = false,
            llmOpenerGenerator: (suspend (String) -> String?)? = null,
            speakOpener: (suspend (String) -> Unit)? = null,
            speakProsodyOpener: (suspend (String, BondStage) -> Unit)? = null,
            open10sGentleListenWindow: (() -> Unit)? = null,
            evalCtxOverride: ProactiveEvaluationContext? = null,
            configOverride: UserPersonalizationConfig? = null,
            memoryRepoOverride: UnifiedMemoryRepository? = null,
            arbitratorOverride: JarvisArbitratorInstance = JarvisGlobalArbitrator,
            randomRoll: () -> Double = { kotlin.random.Random.nextDouble() }
        ): LiveCompanionCheckInRunResult {
            val appCtx = context.applicationContext
            val nowMs = evalCtxOverride?.nowMs ?: System.currentTimeMillis()
            JarvisPipelineDiagnostics.recordWave6SchedulerTick(nowMs)
            val config = configOverride ?: run {
                val repo = UserConfigRepository.getInstance(appCtx)
                runCatching { repo.applyPassiveReceptivityRecovery(nowMs) }
                repo.currentConfig
            }
            val memoryRepo = memoryRepoOverride ?: UnifiedMemoryRepository.getInstance(appCtx)
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            val bondState = BondEscalationEngine.getCurrentState(appCtx)
            val effectiveBondStage = bondState.effectiveStageAt(nowMs, config.socialReceptivityScore)

            val evalCtx = evalCtxOverride ?: run {
                // On-demand ~360ms transient sensor burst (auto-unregisters in finally)
                val sensorSnapshot = DeviceSensorContextSampler.sampleOnDemand(
                    context = appCtx,
                    enabled = config.sensorFusedAwarenessEnabled,
                    nowMs = nowMs
                )

                val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val notifManager = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val powerManager = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val keyguardManager = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager

                val ringerMode = runCatching { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
                    .getOrDefault(AudioManager.RINGER_MODE_NORMAL)
                val isSilentOrVibrate = ringerMode == AudioManager.RINGER_MODE_SILENT ||
                    ringerMode == AudioManager.RINGER_MODE_VIBRATE
                val isDndActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && notifManager != null) {
                    val f = runCatching { notifManager.currentInterruptionFilter }
                        .getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
                    f != NotificationManager.INTERRUPTION_FILTER_ALL &&
                        f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                } else {
                    false
                }
                val isHeadsetOrBt = CommitmentSpeechArbiter.detectPrivateHeadsetConnected(audioManager)
                val isScreenOn = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true)
                val isLocked = runCatching { keyguardManager?.isKeyguardLocked ?: false }.getOrDefault(false)
                val isBatterySaver = runCatching { powerManager?.isPowerSaveMode ?: false }.getOrDefault(false)
                val batteryPct = readBatteryPercent(appCtx, sensorSnapshot.batteryPercent)
                val isCharging = readIsCharging(appCtx)
                val isOnline = isNetworkOnline(appCtx)
                val isAmbientGuard = ConversationalHyperAwarenessEngine.currentState ==
                    LiveVoiceAwarenessState.AMBIENT_HUMAN_CONVERSATION_GUARD
                val isGamingOrVideo = sensorSnapshot.deviceAudioState == SensorDeviceAudioState.FULLSCREEN_GAMING_OR_MEDIA

                // V2.5 Zero-Polling On-Demand Habit Observer (only runs at wake boundary)
                val realLifeObs = RealLifeHabitObserver.observeOnDemand(
                    context = appCtx,
                    nowMs = nowMs,
                    batteryPercent = batteryPct,
                    isCharging = isCharging
                )

                val trigger = when {
                    isLive5sTest -> CompanionContextTrigger.LIVE_5S_DEVICE_TEST
                    batteryPct in 1..9 -> CompanionContextTrigger.LOW_BATTERY_CARE
                    realLifeObs.isImmediateEventTrigger -> realLifeObs.signal.preferredTrigger
                    else -> inferTimeOrIdleTrigger(nowMs)
                }

                ProactiveEvaluationContext(
                    nowMs = nowMs,
                    minutesSinceLastUserTalk = ProactivePresenceEngine.minutesSinceLastUserTalk(nowMs),
                    contextTrigger = trigger,
                    isScreenOn = isScreenOn,
                    isDeviceLocked = isLocked,
                    isSystemDndActive = isDndActive,
                    isDeviceSilentOrVibrate = isSilentOrVibrate,
                    isPrivateHeadsetConnected = isHeadsetOrBt,
                    isAmbientHumanChatterDetected = isAmbientGuard,
                    isActiveTypingOrFullScreenMedia = isGamingOrVideo && !isLive5sTest,
                    isOnline = isOnline,
                    batteryPercent = batteryPct,
                    isBatterySaverOn = isBatterySaver,
                    sensorSnapshot = sensorSnapshot,
                    isLiveTestBypassIdle = isLive5sTest,
                    humanContextPhraseOverride = realLifeObs.humanContextPhrase
                )
            }

            val isHeadsetOrBt = evalCtx.isPrivateHeadsetConnected
            val trigger = evalCtx.contextTrigger

            // Safeguard #1: Unlock Debounce (>= 8000ms screen-on dwell after ACTION_USER_PRESENT)
            if (!isLive5sTest && !BackgroundSurvivalLocks.hasSatisfiedUnlockDwell(nowMs)) {
                JarvisPipelineDiagnostics.recordWave6ShieldBlock()
                return LiveCompanionCheckInRunResult(
                    triggered = false,
                    deliveryMode = CompanionDeliveryMode.DEFER,
                    gateReason = "safeguard1_unlock_debounce_under_8000ms",
                    whisperCard = null,
                    routeSettledWithBtDelay = false,
                    gentleListenWindowOpened = false
                )
            }

            // Quiet Co-Working Mode suppresses regular proactive chatter (zero tokens)
            if (!isLive5sTest && QuietCoWorkingMode.isActive) {
                JarvisPipelineDiagnostics.recordWave6ShieldBlock()
                return LiveCompanionCheckInRunResult(
                    triggered = false,
                    deliveryMode = CompanionDeliveryMode.SKIP,
                    gateReason = "v45_quiet_coworking_active",
                    whisperCard = null,
                    routeSettledWithBtDelay = false,
                    gentleListenWindowOpened = false
                )
            }

            // Precision Lock: NEVER spawn a proactive check-in while a JARVIS Live Voice call is active
            if (!isLive5sTest && com.jarvis.assistant.voice.JarvisLiveForegroundService.liveVoiceSessionActive) {
                JarvisPipelineDiagnostics.recordWave6ShieldBlock()
                return LiveCompanionCheckInRunResult(
                    triggered = false,
                    deliveryMode = CompanionDeliveryMode.DEFER,
                    gateReason = "jarvis_live_voice_session_active",
                    whisperCard = null,
                    routeSettledWithBtDelay = false,
                    gentleListenWindowOpened = false
                )
            }

            // STRICT ZERO-TOKEN BOUNDARY: Evaluate all 8 safety gates BEFORE any vibe selection or Gemini call
            val gate = ProactivePresenceEngine.evaluate8Gates(
                config = config,
                evalCtx = evalCtx,
                memoryRepo = memoryRepo,
                arbitratorOverride = arbitratorOverride
            )
            if (!gate.passedAll8Gates) {
                JarvisPipelineDiagnostics.recordWave6ShieldBlock()
                return LiveCompanionCheckInRunResult(
                    triggered = false,
                    deliveryMode = gate.deliveryMode,
                    gateReason = gate.reason,
                    whisperCard = null,
                    routeSettledWithBtDelay = false,
                    gentleListenWindowOpened = false
                )
            }

            // Acquire P6 lowest-priority Arbitrator lease
            val arb = arbitratorOverride.requestExecution(
                tier = ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION,
                ownerTag = if (isLive5sTest) "companion_live_5s_test" else "companion_worker",
                detail = trigger.badgeLabel
            )
            if (!arb.granted) {
                JarvisPipelineDiagnostics.recordWave6ShieldBlock()
                return LiveCompanionCheckInRunResult(
                    triggered = false,
                    deliveryMode = CompanionDeliveryMode.DEFER,
                    gateReason = arb.reason,
                    whisperCard = null,
                    routeSettledWithBtDelay = false,
                    gentleListenWindowOpened = false
                )
            }

            try {
                val recentCheckIns = memoryRepo.getRecentCheckIns(JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS)
                val unexpiredEpisodic = memoryRepo.getAllUnexpiredEpisodicMemories(nowMs)
                val hasEligibleUnexpiredEpisodic = memoryRepo.hasEligibleUnexpiredEpisodicMemory(nowMs)

                // Local Zero-Token Vibe Selection (MoodGuard + Stress-Override + Anti-Repeat)
                val vibeSelection = CompanionVibeSelector.selectVibe(
                    socialReceptivityScore = config.socialReceptivityScore,
                    episodicMemories = unexpiredEpisodic,
                    recentCheckIns = recentCheckIns,
                    hasEligibleUnexpiredMemory = hasEligibleUnexpiredEpisodic,
                    nowMs = nowMs,
                    bondState = bondState,
                    randomRoll = randomRoll
                )

                val untimedHint = db.getUntimedCommitments(limit = 1)
                    .firstOrNull()
                    ?.let { "${it.senderName}: ${it.summary}" }
                    .orEmpty()
                val eligiblePromises = runCatching {
                    db.getEligiblePromisesAndGags(nowMs = nowMs, limit = 3)
                }.getOrDefault(emptyList())
                val curiosityItems = runCatching {
                    db.peekUnconsumedCuriosityItems(nowMs = nowMs, limit = 3)
                }.getOrDefault(emptyList())
                val affectiveState = runCatching {
                    AffectiveNeuroEngine.getDecayedState(appCtx, nowMs)
                }.getOrDefault(AffectiveNeuroEngine.currentState)
                val topEmotionalImprints = runCatching {
                    db.getTopEmotionalImprintsForPrompt(nowMs = nowMs, limit = 2)
                }.getOrDefault(emptyList())
                val approvedSlang = runCatching {
                    db.getApprovedSharedSlang(limit = UnifiedJarvisSoulProvider.MAX_V45_SLANG_ITEMS).map { it.phrase }
                }.getOrDefault(emptyList())
                val loreAndArcs = runCatching {
                    buildList {
                        db.getTopLoreItems(limit = 1).forEach { add("Lore: ${it.loreTitle}") }
                        db.getActiveStoryArcs(nowMs, limit = 2).forEach { add("Story Arc (${it.status.displayLabel}): ${it.arcTitle}") }
                    }.take(UnifiedJarvisSoulProvider.MAX_V45_LORE_AND_ARC_ITEMS)
                }.getOrDefault(emptyList())
                val topDaydreamSpark = runCatching {
                    db.getUnconsumedDaydreamSparks(nowMs = nowMs, limit = 1).firstOrNull()
                }.getOrNull()
                val activeBetLine = runCatching {
                    FriendlyBetsEngine.expireStaleBets(db, nowMs)
                    db.getActiveFriendlyBet()?.let {
                        val safeTopic = ZeroCreepinessSanitizer.sanitize(it.effectiveTopic(), fallbackIfUnsafe = it.betSummary)
                        "Active Friendly Bet: $safeTopic"
                    }.orEmpty()
                }.getOrDefault("")
                val eligibleGrowth = runCatching {
                    MutualGrowthEngine.getEligibleReflectionForPrompt(db, effectiveBondStage.stageNumber, nowMs, markMentioned = false)
                }.getOrNull()
                val microRitualCue = runCatching {
                    StoryArcAndRhythmEngine.getEligibleMicroRitualCue(db, nowMs, markAsFired = false)
                }.getOrDefault("")
                val v5Manifest = runCatching {
                    SelfIdentityManifestRepository.loadOrInitialize(appCtx, nowMs = nowMs)
                }.getOrDefault(SelfIdentityManifestRepository.currentManifest)
                val v5AmbientAnchor = runCatching {
                    AmbientWorldAnchorEngine.getCurrentAnchor(appCtx, nowMs = nowMs, allowNetworkRefresh = evalCtx.isOnline).promptLine
                }.getOrDefault("")
                val v5ParkedThread = runCatching {
                    ParkedThreadsEngine.getTopActiveParkedThread(appCtx, nowMs)?.topicSummary.orEmpty()
                }.getOrDefault("")
                val v5PatternOrChapter = runCatching {
                    DeepPatternReflectionEngine.consumeInsightIfEligible(appCtx, nowMs)
                        ?: FriendshipChaptersEngine.buildChapterReflectionIfEligible(appCtx, nowMs)
                        ?: ""
                }.getOrDefault("")
                val v5VocalCue = runCatching {
                    NativeVocalMicroExpressionDirector.selectMicroExpression(
                        affectiveState = affectiveState,
                        acousticMood = LocalAcousticMoodSensor.currentSnapshot.mood,
                        dominantDrive = affectiveState.dominantDrive,
                        bondStageNumber = effectiveBondStage.stageNumber,
                        isBackgroundEphemeralAudio = !isLive5sTest,
                        nowMillis = nowMs
                    ).voiceOnlyCue
                }.getOrDefault("")

                val prompt = ProactivePresenceEngine.buildContextualCompanionPrompt(
                    config = config,
                    evalCtx = evalCtx,
                    candidateMemories = gate.candidateMemories,
                    recentCheckIns = recentCheckIns,
                    untimedFollowUpSummary = untimedHint,
                    selectedVibe = vibeSelection.vibe,
                    bondState = bondState,
                    eligiblePromisesAndGags = eligiblePromises,
                    curiosityQueueItems = curiosityItems,
                    affectiveState = affectiveState,
                    emotionalMemoryImprints = topEmotionalImprints,
                    acousticMoodSnapshot = LocalAcousticMoodSensor.currentSnapshot,
                    approvedSlangPhrases = approvedSlang,
                    loreAndStoryArcLines = loreAndArcs,
                    daydreamSparkHint = topDaydreamSpark?.sparkAngle.orEmpty(),
                    activeFriendlyBetLine = activeBetLine,
                    mutualGrowthReflectionLine = eligibleGrowth?.traitShiftSummary.orEmpty(),
                    microRitualCueLine = microRitualCue,
                    identityManifest = v5Manifest,
                    ambientWorldAnchorLine = v5AmbientAnchor,
                    parkedThreadLine = v5ParkedThread,
                    patternOrChapterLine = v5PatternOrChapter,
                    vocalDeliveryCue = v5VocalCue
                )

                val effectiveGenerator: suspend (String) -> String? = llmOpenerGenerator ?: { promptText ->
                    ProactiveCompanionGeminiClient.generateBanterOpener(appCtx, promptText)
                }

                val llmOutput = withTimeoutOrNull(VoiceHardwareResilienceManager.PROACTIVE_LLM_TIMEOUT_MS) {
                    runCatching { effectiveGenerator.invoke(prompt) }.getOrNull()
                }

                val card = ProactivePresenceEngine.commitProactiveOpener(
                    context = appCtx,
                    config = config,
                    gateResult = gate,
                    evalCtx = evalCtx,
                    memoryRepo = memoryRepo,
                    llmRawOutput = llmOutput,
                    selectedVibe = vibeSelection.vibe,
                    bondState = bondState
                ) ?: return LiveCompanionCheckInRunResult(
                    triggered = false,
                    deliveryMode = CompanionDeliveryMode.SKIP,
                    gateReason = "llm_self_censored_skip_proactive",
                    whisperCard = null,
                    routeSettledWithBtDelay = false,
                    gentleListenWindowOpened = false
                )

                // Consume top curiosity item / daydream spark / mark referenced promise/gag used
                runCatching {
                    val openerLower = card.openerText.lowercase()
                    eligiblePromises.firstOrNull { item ->
                        item.summary.lowercase().split(" ")
                            .filter { it.length >= 4 }
                            .any { word -> openerLower.contains(word) }
                    }?.let { matched ->
                        db.markPromiseOrGagUsed(matched.id, nowMs)
                    }
                    curiosityItems.firstOrNull()?.let { topCuriosity ->
                        if (topCuriosity.realLifePromptAngle.lowercase().split(" ")
                                .filter { it.length >= 4 }
                                .any { word -> openerLower.contains(word) }
                        ) {
                            db.consumeCuriosityItem(topCuriosity.id)
                        }
                    }
                    if (topDaydreamSpark != null) {
                        db.consumeDaydreamSpark(topDaydreamSpark.id)
                    }
                    if (eligibleGrowth != null && openerLower.contains("learned")) {
                        db.markMutualGrowthMentioned(eligibleGrowth.id, nowMs)
                    }
                    if (microRitualCue.isNotBlank()) {
                        StoryArcAndRhythmEngine.getEligibleMicroRitualCue(db, nowMs, markAsFired = true)
                    }
                    // V3 Safeguard #3: Single follow-up guard so unresolvedTension imprints are followed up at most once
                    val matchedImprint = topEmotionalImprints.firstOrNull { imprint ->
                        imprint.summary.lowercase().split(" ")
                            .filter { it.length >= 4 }
                            .any { word -> openerLower.contains(word) }
                    } ?: topEmotionalImprints.firstOrNull { it.unresolvedTension }
                    if (matchedImprint != null) {
                        db.markEmotionalImprintFollowedUp(matchedImprint.id, nowMs)
                    }
                }

                // V3 Safe Emotional Haptic on Whisper Card delivery (respects DND/Silent/Haptic Settings & arms 300ms mic guard)
                runCatching {
                    AffectiveHapticsEngine.triggerForWhisperCard(
                        context = appCtx,
                        state = affectiveState,
                        drive = affectiveState.dominantDrive,
                        nowMillis = nowMs
                    )
                }

                // V2.5 MANDATORY WRITE-BEFORE-HANDOFF:
                // Persist spoken/whisper proactive opener into UnifiedConversationMemory BEFORE
                // Live Voice handoff opens so <immediate_prior_turn> is 100% deterministic.
                UnifiedConversationMemory.recordProactiveHandoffTurn(
                    checkInId = card.checkInId,
                    spokenText = card.openerText,
                    vibeTag = card.vibe?.prefixTag,
                    timestampMs = nowMs
                )
                UnifiedConversationMemory.persistToDisk(appCtx)

                var settledWithBtDelay = false
                var openedListenWindow = false
                val hasSpeakerCallback = speakProsodyOpener != null || speakOpener != null

                if (card.deliveryMode == CompanionDeliveryMode.SPEAK_AND_WHISPER_CARD && hasSpeakerCallback) {
                    com.jarvis.assistant.voice.ProactiveFollowUpMicController.onProactiveSpeechStarted()
                    AudioSessionCoordinator.withAudioSession("companion_proactive_tts") {
                        VoiceHardwareResilienceManager.onTtsStarted(card.openerText)
                        try {
                            if (speakProsodyOpener != null) {
                                speakProsodyOpener.invoke(card.rawProsodyOpenerText, effectiveBondStage)
                            } else {
                                speakOpener?.invoke(card.openerText)
                            }
                        } finally {
                            VoiceHardwareResilienceManager.onTtsFinished()
                        }
                    }

                    if (card.shouldAutoOpen10sListenWindow) {
                        val isFg = isLive5sTest || BackgroundSurvivalLocks.isAppInForegroundProvider()
                        val allowMicAutoOpen = BackgroundSurvivalLocks.shouldAutoOpenBackgroundMic(
                            isAppInForeground = isFg,
                            isDeviceLocked = evalCtx.isDeviceLocked
                        )
                        if (allowMicAutoOpen && open10sGentleListenWindow != null) {
                            AudioSessionCoordinator.settleRouteBeforeGentleListen(
                                context = appCtx,
                                isBluetoothOrHeadsetRouted = isHeadsetOrBt,
                                emitTickHaptic = true
                            )
                            // 250ms acoustic echo settle tail after proactive TTS so mic never catches tail echo
                            delay(com.jarvis.assistant.voice.ProactiveFollowUpMicController.ECHO_SETTLE_TAIL_MS)
                            settledWithBtDelay = isHeadsetOrBt
                        }
                        val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                            appCtx,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        val followUpSnap = com.jarvis.assistant.voice.ProactiveFollowUpMicController
                            .handleProactiveCheckInCompleted(
                                context = appCtx,
                                spokenText = card.openerText,
                                isAppInForeground = isFg,
                                isDeviceLocked = evalCtx.isDeviceLocked,
                                hasRecordAudioPermissionOverride = if (isLive5sTest) hasMicPerm else null,
                                openMicSession = {
                                    open10sGentleListenWindow?.invoke()
                                }
                            )
                        openedListenWindow = followUpSnap.state ==
                            com.jarvis.assistant.voice.ProactiveFollowUpState.PROACTIVE_FOLLOWUP_LISTENING &&
                            followUpSnap.activePath == com.jarvis.assistant.voice.ProactiveMicLaunchPath.PATH_A_ARMED_STANDBY &&
                            open10sGentleListenWindow != null
                    }
                }

                return LiveCompanionCheckInRunResult(
                    triggered = true,
                    deliveryMode = card.deliveryMode,
                    gateReason = gate.reason,
                    whisperCard = card,
                    routeSettledWithBtDelay = settledWithBtDelay,
                    gentleListenWindowOpened = openedListenWindow
                )
            } finally {
                arbitratorOverride.release(
                    ArbitratorPriorityTier.P6_AUTONOMOUS_COMPANION,
                    if (isLive5sTest) "companion_live_5s_test" else "companion_worker"
                )
            }
        }

        private fun inferTimeOrIdleTrigger(nowMs: Long): CompanionContextTrigger {
            val hour = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), java.time.ZoneId.systemDefault()).hour
            return when (hour) {
                in 7..10 -> CompanionContextTrigger.MORNING_WAKEUP
                in 21..23 -> CompanionContextTrigger.LATE_NIGHT_WINDDOWN
                else -> CompanionContextTrigger.EXTENDED_SILENCE
            }
        }

        private fun readBatteryPercent(context: Context, fallbackPct: Int): Int {
            if (fallbackPct in 1..100) return fallbackPct
            return runCatching {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (pct in 1..100) pct else {
                    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val lvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                    if (lvl >= 0 && scale > 0) ((lvl * 100f) / scale).toInt().coerceIn(0, 100) else 80
                }
            }.getOrDefault(80)
        }

        private fun readIsCharging(context: Context): Boolean {
            return runCatching {
                val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            }.getOrDefault(false)
        }

        private fun isNetworkOnline(context: Context): Boolean {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return true
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }.getOrDefault(true)
        }
    }
}
