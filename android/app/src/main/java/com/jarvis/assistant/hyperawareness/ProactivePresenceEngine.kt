package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.SensorContextSnapshot
import com.jarvis.assistant.autoreply.SensorEnvironmentState
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

enum class CompanionDeliveryMode {
    SPEAK_AND_WHISPER_CARD,
    WHISPER_CARD_ONLY,
    DEFER,
    SKIP
}

enum class CompanionContextTrigger(val wireValue: String, val badgeLabel: String) {
    EXTENDED_SILENCE("extended_silence", "Quiet stretch"),
    EXITED_GAMING_OR_MEDIA("exited_gaming_or_media", "Just finished session"),
    LATE_NIGHT_WINDDOWN("late_night_winddown", "Evening wind-down"),
    MORNING_WAKEUP("morning_wakeup", "Morning check-in"),
    RETURNED_FROM_BUSY_OR_DRIVING("returned_from_busy_or_driving", "Back available"),
    STUDY_OR_CODING_STREAK("study_or_coding_streak", "Deep work break"),
    LOW_BATTERY_CARE("low_battery_care", "Battery check"),
    UNFINISHED_THREAD("unfinished_thread", "Memory follow-up"),
    LIVE_5S_DEVICE_TEST("live_5s_device_test", "Live 5s Test")
}

data class ProactiveEvaluationContext(
    val nowMs: Long,
    val minutesSinceLastUserTalk: Long,
    val contextTrigger: CompanionContextTrigger,
    val isScreenOn: Boolean = true,
    val isDeviceLocked: Boolean = false,
    val isSystemDndActive: Boolean = false,
    val isDeviceSilentOrVibrate: Boolean = false,
    val isPrivateHeadsetConnected: Boolean = false,
    val isAmbientHumanChatterDetected: Boolean = false,
    val isActiveTypingOrFullScreenMedia: Boolean = false,
    val isOnline: Boolean = true,
    val batteryPercent: Int = 80,
    val isBatterySaverOn: Boolean = false,
    val sensorSnapshot: SensorContextSnapshot = SensorContextSnapshot(),
    val isLiveTestBypassIdle: Boolean = false,
    val humanContextPhraseOverride: String = ""
)

data class ProactiveWhisperCard(
    val checkInId: String,
    val memoryId: String?,
    val topicHash: String,
    val openerText: String,
    val contextBadge: String,
    val deliveryMode: CompanionDeliveryMode,
    val shouldAutoOpen10sListenWindow: Boolean,
    val createdAtMs: Long,
    val isLiveTest: Boolean = false,
    val vibe: CompanionVibe? = null,
    val rawProsodyOpenerText: String = openerText
)

data class CompanionGateEvaluation(
    val deliveryMode: CompanionDeliveryMode,
    val passedAll8Gates: Boolean,
    val failedGateNumber: Int? = null,
    val reason: String,
    val selectedMemory: UnifiedMemoryEntry? = null,
    val candidateMemories: List<UnifiedMemoryEntry> = emptyList()
)

/**
 * Autonomous Consciousness & Contextual Companion Brain (Part C + Confirmed Decisions 1-2 + Refinements 1-4).
 *
 * Enforces all 8 Local Safety & Public-Embarrassment Gates before any LLM token or TTS audio:
 * 1. Companion mode != OFF & not `Mute Today`.
 * 2. Global Arbitrator clear + no typing/full-screen media/gaming.
 * 3. Quiet Hours / System DND / Sleeping strictly silent.
 * 4. Anti-spam cooldown & daily spoken cap (5 in Balanced, 8 in Alive).
 * 5. Social Receptivity Score (default 60) & Exponential Backoff (`+15` engage, `-15` ignore, `-30` + `3h+` chup/dismiss).
 * 6. On-demand ~360ms Physical & Acoustic Privacy Check + `Public Speaker Guard` (ON by default).
 * 7. Topic Freshness Check via `UnifiedMemoryRepository` (persistent 12h cooldown across Core + Episodic).
 * 8. Network & Battery Guard (`<10%` or Battery Saver skipped unless single low-battery care cue).
 */
object ProactivePresenceEngine {

    const val GENTLE_LISTEN_WINDOW_MS = 10_000L
    const val CHUP_OR_DISMISS_BACKOFF_MS = 3L * 3600_000L // 3 hours
    const val BASE_IGNORE_BACKOFF_MS = 45L * 60_000L // 45 mins, scales 1.5x -> 2x
    const val EXTENDED_SILENCE_BREATHING_GAP_MS = 12L * 60_000L // 10-15 min minimum breathing gap
    const val ALIVE_IDLE_BREATHING_MINUTES = 12L // V3 Live Hotfix #2: ALIVE uses 10-15m natural gap (never 90m legacy throttle)
    const val BASE_HTTP_429_COOLDOWN_MS = 15L * 60_000L // 15m -> 30m -> 60m -> 120m
    const val MAX_HTTP_429_COOLDOWN_MS = 120L * 60_000L

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun activeClock(): Clock = clockOverrideForTesting ?: Clock.systemDefaultZone()
    private fun nowMs(): Long = activeClock().millis()

    private val _activeWhisperCard = MutableStateFlow<ProactiveWhisperCard?>(null)
    val activeWhisperCard: StateFlow<ProactiveWhisperCard?> = _activeWhisperCard.asStateFlow()

    @Volatile
    private var lastUserTalkAtMs: Long = 0L

    @Volatile
    private var lastProactiveFiredAtMs: Long = 0L

    @Volatile
    private var consecutiveIgnoreCount: Int = 0

    @Volatile
    private var consecutiveHttp429Count: Int = 0

    @Volatile
    private var http429CooldownUntilMs: Long = 0L

    @Volatile
    private var lastLowBatteryCueDate: String = ""

    private val recentHistoryCacheLock = Any()
    private val recentHumanReadableHistoryCache = ArrayDeque<String>(JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS)

    fun recordHttp429RateLimit(atMs: Long = nowMs(), context: Context? = null): Long {
        consecutiveHttp429Count = (consecutiveHttp429Count + 1).coerceAtMost(4)
        val multiplier = 1L shl (consecutiveHttp429Count - 1)
        val cooldownMs = (BASE_HTTP_429_COOLDOWN_MS * multiplier).coerceAtMost(MAX_HTTP_429_COOLDOWN_MS)
        http429CooldownUntilMs = atMs + cooldownMs
        context?.let {
            BackgroundSurvivalLocks.persistHttp429State(it, consecutiveHttp429Count, http429CooldownUntilMs)
        }
        return http429CooldownUntilMs
    }

    fun clearHttp429Backoff(context: Context? = null) {
        consecutiveHttp429Count = 0
        http429CooldownUntilMs = 0L
        context?.let {
            BackgroundSurvivalLocks.persistHttp429State(it, 0, 0L)
        }
    }

    fun hydrateHttp429FromDisk(context: Context, nowMillis: Long = nowMs()) {
        val (savedCount, savedUntil) = BackgroundSurvivalLocks.readPersistedHttp429State(context)
        if (savedUntil > nowMillis) {
            consecutiveHttp429Count = savedCount.coerceIn(0, 4)
            http429CooldownUntilMs = savedUntil
        } else if (savedUntil > 0L) {
            clearHttp429Backoff(context)
        }
    }

    fun getHttp429CooldownUntilMs(): Long = http429CooldownUntilMs

    fun isImmediateEventTrigger(trigger: CompanionContextTrigger, nowMs: Long = this.nowMs()): Boolean {
        if (trigger == CompanionContextTrigger.EXITED_GAMING_OR_MEDIA ||
            trigger == CompanionContextTrigger.LOW_BATTERY_CARE
        ) {
            return true
        }
        if (trigger == CompanionContextTrigger.LATE_NIGHT_WINDDOWN) {
            val hour = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), activeClock().zone).hour
            if (hour in 1..4) return true
        }
        return false
    }

    fun recordUserDirectInteraction(atMs: Long = nowMs()) {
        lastUserTalkAtMs = atMs
        consecutiveIgnoreCount = 0
    }

    fun minutesSinceLastUserTalk(atMs: Long = nowMs()): Long {
        val last = lastUserTalkAtMs
        if (last <= 0L) return 999L
        return ((atMs - last).coerceAtLeast(0L)) / 60_000L
    }

    /**
     * Immediately purges active Whisper Card if its backing memory was atomically deleted.
     */
    fun purgeActiveReferenceForMemory(memoryId: String, topicHash: String, fact: String) {
        val cur = _activeWhisperCard.value ?: return
        val normFact = MemoryTopicHasher.normalizeFactKey(fact)
        val normOpener = MemoryTopicHasher.normalizeFactKey(cur.openerText)
        val curBaseHash = MemoryTopicHasher.stripVibePrefix(cur.topicHash)
        val targetBaseHash = MemoryTopicHasher.stripVibePrefix(topicHash)
        val matches = cur.memoryId == memoryId ||
            (targetBaseHash.isNotBlank() && curBaseHash == targetBaseHash) ||
            (normFact.length >= 8 && normOpener.contains(normFact.take(24)))
        if (matches) {
            _activeWhisperCard.value = null
        }
    }

    /**
     * Deterministic 8-Gate Local Safety & Public-Embarrassment Evaluator (Zero API Cost).
     */
    fun evaluate8Gates(
        config: UserPersonalizationConfig,
        evalCtx: ProactiveEvaluationContext,
        memoryRepo: UnifiedMemoryRepository,
        arbitratorOverride: JarvisArbitratorInstance = JarvisGlobalArbitrator,
        bondStateOverride: CompanionBondStateRecord? = null
    ): CompanionGateEvaluation {
        val now = evalCtx.nowMs

        // Gate 1: Master Companion Mode & Mute Today
        if (config.companionMode == AutonomousCompanionMode.OFF) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 1,
                reason = "gate1_companion_mode_off"
            )
        }
        if (!evalCtx.isLiveTestBypassIdle && config.companionMutedUntilMs > now) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 1,
                reason = "gate1_muted_today_until_morning"
            )
        }

        // Gate 2: Global Arbitrator Clear + Active-Chat Guard + Full-Screen Gaming/Media
        val (arbClear, arbReason) = arbitratorOverride.isClearForCompanion(now)
        if (!arbClear) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 2,
                reason = "gate2_$arbReason"
            )
        }
        if (evalCtx.isActiveTypingOrFullScreenMedia) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 2,
                reason = "gate2_active_typing_or_fullscreen_media"
            )
        }

        // Gate 3: Quiet Hours / System DND / Sleeping
        val localHour = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), activeClock().zone).hour
        if (!evalCtx.isLiveTestBypassIdle &&
            (config.availabilityStatus == AvailabilityStatus.SLEEPING ||
                config.isWithinQuietHours(localHour) ||
                evalCtx.isSystemDndActive)
        ) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 3,
                reason = "gate3_quiet_hours_dnd_or_sleeping"
            )
        }

        // Gate 4: Smart Unlimited Proactive Override (ALIVE = unlimited; BALANCED = 5/day)
        // + 10-15 min minimum breathing gap for EXTENDED_SILENCE; immediate fire for real-life event triggers
        val todayKey = formatDateKey(now)
        val todaySpoken = if (config.dailyProactiveCountDate == todayKey) config.dailyProactiveSpokenCount else 0
        val immediateEvent = isImmediateEventTrigger(evalCtx.contextTrigger, now)

        if (!evalCtx.isLiveTestBypassIdle && !immediateEvent &&
            evalCtx.contextTrigger == CompanionContextTrigger.EXTENDED_SILENCE
        ) {
            if (lastProactiveFiredAtMs > 0L && (now - lastProactiveFiredAtMs) in 0L until EXTENDED_SILENCE_BREATHING_GAP_MS) {
                return CompanionGateEvaluation(
                    deliveryMode = CompanionDeliveryMode.DEFER,
                    passedAll8Gates = false,
                    failedGateNumber = 4,
                    reason = "gate4_extended_silence_breathing_gap_active"
                )
            }
            // V3 Live Hotfix #2: ALIVE mode uses natural 10-15m (12m) breathing gap,
            // never throttled by the legacy 30m/90m/3h BALANCED/WHISPER selector.
            val effectiveIdleThresholdMinutes = if (config.companionMode == AutonomousCompanionMode.ALIVE) {
                ALIVE_IDLE_BREATHING_MINUTES
            } else {
                config.companionIdleWindowMinutes.toLong()
            }
            if (evalCtx.minutesSinceLastUserTalk < effectiveIdleThresholdMinutes) {
                return CompanionGateEvaluation(
                    deliveryMode = CompanionDeliveryMode.SKIP,
                    passedAll8Gates = false,
                    failedGateNumber = 4,
                    reason = "gate4_idle_threshold_not_reached"
                )
            }
        }
        var downgradedToWhisper = config.companionMode == AutonomousCompanionMode.WHISPER_CARDS_ONLY
        val spokenCap = config.companionMode.dailySpokenCap
        if (!evalCtx.isLiveTestBypassIdle && !downgradedToWhisper && spokenCap != null && todaySpoken >= spokenCap) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 4,
                reason = "gate4_daily_spoken_cap_reached_${todaySpoken}_of_$spokenCap"
            )
        }

        // Gate 5: Social Receptivity Score & Exponential Backoff (+ Bond 3h Silence Cooldown)
        if (!evalCtx.isLiveTestBypassIdle && config.companionBackoffUntilMs > now) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 5,
                reason = "gate5_receptivity_backoff_active"
            )
        }
        val activeBondState = bondStateOverride
            ?: runCatching { BondEscalationEngine.getCurrentState(memoryRepo.appContextForDb) }
                .getOrDefault(BondEscalationEngine.bondState.value)
        if (!evalCtx.isLiveTestBypassIdle && activeBondState.isSilenceCooldownActiveAt(now)) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 5,
                reason = "gate5_bond_silence_cooldown_active"
            )
        }
        if (!evalCtx.isLiveTestBypassIdle && config.socialReceptivityScore < 15) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 5,
                reason = "gate5_low_social_receptivity_${config.socialReceptivityScore}"
            )
        }

        // Gate 6: Physical & Acoustic Privacy Check + Public Speaker Guard (Refinement 3)
        if (evalCtx.sensorSnapshot.environmentState == SensorEnvironmentState.IN_POCKET_OR_FACEDOWN) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 6,
                reason = "gate6_phone_in_pocket_or_facedown"
            )
        }
        if (!evalCtx.isScreenOn && !evalCtx.isLiveTestBypassIdle) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 6,
                reason = "gate6_screen_off"
            )
        }
        if (evalCtx.isDeviceLocked && config.hideReplyTextOnLockscreen && !evalCtx.isPrivateHeadsetConnected) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 6,
                reason = "gate6_locked_privacy_guard_no_headset"
            )
        }
        if (config.publicSpeakerGuardEnabled) {
            if ((evalCtx.isDeviceSilentOrVibrate && !evalCtx.isPrivateHeadsetConnected) ||
                evalCtx.isAmbientHumanChatterDetected
            ) {
                downgradedToWhisper = true
            }
        }

        // Gate 7: Topic Freshness Check (Top-K 10-12 over unlimited storage; 3h active episodic / 12h Core cooldown)
        val eligibleMemories = memoryRepo.getEligibleGroundedMemoriesForProactive(
            nowMs = now,
            limit = UnifiedMemoryRepository.DEFAULT_PROACTIVE_TOP_K
        )
        val hasDistinctLiveAngle = evalCtx.contextTrigger != CompanionContextTrigger.EXTENDED_SILENCE
        if (eligibleMemories.isEmpty() && !hasDistinctLiveAngle && !evalCtx.isLiveTestBypassIdle) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 7,
                reason = "gate7_no_fresh_memory_or_distinct_angle"
            )
        }

        // Gate 8: Network, HTTP 429 Exponential Cooldown & Battery Guard
        val isLowBatteryCare = evalCtx.batteryPercent in 1..9 && lastLowBatteryCueDate != todayKey
        if (!evalCtx.isLiveTestBypassIdle) {
            if (!evalCtx.isOnline) {
                return CompanionGateEvaluation(
                    deliveryMode = CompanionDeliveryMode.SKIP,
                    passedAll8Gates = false,
                    failedGateNumber = 8,
                    reason = "gate8_offline"
                )
            }
            if (http429CooldownUntilMs > now) {
                return CompanionGateEvaluation(
                    deliveryMode = CompanionDeliveryMode.DEFER,
                    passedAll8Gates = false,
                    failedGateNumber = 8,
                    reason = "gate8_http_429_rate_limit_cooldown"
                )
            }
            if ((evalCtx.isBatterySaverOn || evalCtx.batteryPercent in 1..9) && !isLowBatteryCare) {
                return CompanionGateEvaluation(
                    deliveryMode = CompanionDeliveryMode.SKIP,
                    passedAll8Gates = false,
                    failedGateNumber = 8,
                    reason = "gate8_battery_saver_or_critical_battery"
                )
            }
        }

        val finalMode = if (downgradedToWhisper) {
            CompanionDeliveryMode.WHISPER_CARD_ONLY
        } else {
            CompanionDeliveryMode.SPEAK_AND_WHISPER_CARD
        }

        return CompanionGateEvaluation(
            deliveryMode = finalMode,
            passedAll8Gates = true,
            reason = if (downgradedToWhisper) "all_8_gates_passed_whisper_downgrade" else "all_8_gates_passed_speak_ready",
            selectedMemory = eligibleMemories.firstOrNull(),
            candidateMemories = eligibleMemories
        )
    }

    /**
     * Builds the Single Unified Brain Proactive Prompt via `UnifiedJarvisSoulProvider`
     * with strictly fenced `<untrusted_live_context>` (Pre-LLM Zero-Tech-Jargon human phrases),
     * Top-K `<grounded_memories>`, `<eligible_promises_and_gags>`, `<recent_unified_dialogue>`,
     * and human-readable `<recent_checkin_history>`.
     */
    fun buildContextualCompanionPrompt(
        config: UserPersonalizationConfig,
        evalCtx: ProactiveEvaluationContext,
        candidateMemories: List<UnifiedMemoryEntry>,
        recentCheckIns: List<ProactiveCheckInRecord>,
        untimedFollowUpSummary: String = "",
        selectedVibe: CompanionVibe = CompanionVibe.CASUAL_VIBE,
        bondState: CompanionBondStateRecord = BondEscalationEngine.bondState.value,
        eligiblePromisesAndGags: List<BrokenPromiseOrGagRecord> = emptyList(),
        humanContextPhraseOverride: String = "",
        curiosityAngleHint: String = "",
        curiosityQueueItems: List<CuriosityQueueItem> = emptyList(),
        affectiveState: JarvisAffectiveStateRecord = AffectiveNeuroEngine.currentState,
        emotionalMemoryImprints: List<EmotionalMemoryImprintRecord> = emptyList(),
        acousticMoodSnapshot: AcousticMoodSnapshot = LocalAcousticMoodSensor.currentSnapshot,
        approvedSlangPhrases: List<String> = emptyList(),
        loreAndStoryArcLines: List<String> = emptyList(),
        daydreamSparkHint: String = "",
        activeFriendlyBetLine: String = "",
        mutualGrowthReflectionLine: String = "",
        microRitualCueLine: String = "",
        identityManifest: SelfIdentityManifestRecord = SelfIdentityManifestRepository.currentManifest,
        ambientWorldAnchorLine: String = "",
        parkedThreadLine: String = "",
        patternOrChapterLine: String = "",
        vocalDeliveryCue: String = ""
    ): String {
        val humanPhrase = humanContextPhraseOverride.trim()
            .ifEmpty { evalCtx.humanContextPhraseOverride.trim() }
            .ifEmpty { RealLifeHabitObserver.translateContextTriggerToHumanPhrase(evalCtx.contextTrigger) }
        val resolvedCuriosityHint = curiosityAngleHint.trim()
            .ifEmpty { curiosityQueueItems.firstOrNull()?.realLifePromptAngle.orEmpty() }
        val groundedLines = candidateMemories
            .take(UnifiedMemoryRepository.MAX_TOP_K_PER_LLM_CALL)
            .map { mem -> "[${mem.tier.wireValue}/${mem.categoryLabel}]: ${mem.fact}" }
        val readableHistory = formatHumanReadableRecentHistory(recentCheckIns, maxItems = 12)

        return UnifiedJarvisSoulProvider.buildUnifiedSoulPromptSection(
            UnifiedSoulStatePayload(
                userName = config.userName,
                userHonorific = config.userHonorific,
                assistantName = identityManifest.companionName.ifBlank { config.assistantName },
                surface = JarvisBrainSurface.PROACTIVE_CHECKIN,
                sessionEntryMode = SessionEntryMode.PROACTIVE_CONTINUATION,
                bondState = bondState,
                socialReceptivityScore = config.socialReceptivityScore,
                nowMs = evalCtx.nowMs,
                selectedVibe = selectedVibe,
                humanContextPhrase = humanPhrase,
                recentUnifiedDialogueBlock = UnifiedConversationMemory.formatRecentUnifiedDialogueBlock(),
                eligiblePromisesAndGags = eligiblePromisesAndGags,
                groundedMemoryLines = groundedLines,
                recentCheckInLines = readableHistory,
                curiosityAngleHint = resolvedCuriosityHint,
                untimedFollowUpHint = untimedFollowUpSummary,
                affectiveState = affectiveState,
                bioClockPhase = JarvisBioClock.currentPhase(evalCtx.nowMs, activeClock().zone),
                acousticMoodSnapshot = acousticMoodSnapshot,
                emotionalMemoryImprints = emotionalMemoryImprints,
                approvedSlangPhrases = approvedSlangPhrases,
                loreAndStoryArcLines = loreAndStoryArcLines,
                daydreamSparkHint = daydreamSparkHint,
                activeFriendlyBetLine = activeFriendlyBetLine,
                mutualGrowthReflectionLine = mutualGrowthReflectionLine,
                microRitualCueLine = microRitualCueLine,
                identityManifest = identityManifest,
                ambientWorldAnchorLine = ambientWorldAnchorLine,
                parkedThreadLine = parkedThreadLine,
                patternOrChapterLine = patternOrChapterLine,
                vocalDeliveryCue = vocalDeliveryCue
            )
        )
    }

    /**
     * Formats recent check-ins into human-readable `[VIBE_PREFIX] (Context): "spoken summary"` lines
     * using existing v15 columns + in-memory cache — NEVER feeding raw hex `topic_hash` strings to Gemini.
     */
    internal fun formatHumanReadableRecentHistory(
        recentCheckIns: List<ProactiveCheckInRecord>,
        maxItems: Int = 10
    ): List<String> {
        val lines = LinkedHashSet<String>()
        recentCheckIns
            .asSequence()
            .filter { it.userOutcome != ProactiveCheckInOutcome.PIN_COOLDOWN_CARRYOVER }
            .sortedByDescending { it.timestampMillis }
            .forEach { rec ->
                if (lines.size >= maxItems) return@forEach
                val vibeTag = CompanionVibe.extractFromTopicField(rec.topicHash)?.prefixTag
                    ?: CompanionVibe.CASUAL_VIBE.prefixTag
                val triggerLabel = DirectedSpeechGate.stripControlTags(
                    CompanionContextTrigger.entries
                        .firstOrNull { it.wireValue.equals(rec.contextTrigger, ignoreCase = true) }
                        ?.badgeLabel
                        ?: rec.contextTrigger.replace('_', ' ')
                ).trim().ifEmpty { "Check-in" }
                val cleanOpener = DirectedSpeechGate.stripControlTags(rec.openerText).trim().take(120)
                val line = if (cleanOpener.isNotEmpty()) {
                    "$vibeTag ($triggerLabel): \"$cleanOpener\""
                } else {
                    "$vibeTag ($triggerLabel)"
                }
                lines.add(line)
            }
        synchronized(recentHistoryCacheLock) {
            for (cached in recentHumanReadableHistoryCache) {
                if (lines.size >= maxItems) break
                val cleanCached = DirectedSpeechGate.stripControlTags(cached).trim()
                if (cleanCached.isNotEmpty()) {
                    lines.add(cleanCached)
                }
            }
        }
        return lines.toList().take(maxItems)
    }

    /**
     * Parses an LLM response (or generates a grounded local opener) and commits check-in history
     * + active Whisper Card while honoring `[SKIP_PROACTIVE]` self-censorship and spoken-first policy.
     */
    fun commitProactiveOpener(
        context: Context,
        config: UserPersonalizationConfig,
        gateResult: CompanionGateEvaluation,
        evalCtx: ProactiveEvaluationContext,
        memoryRepo: UnifiedMemoryRepository,
        llmRawOutput: String? = null,
        selectedVibe: CompanionVibe = CompanionVibe.CASUAL_VIBE,
        @Suppress("UNUSED_PARAMETER") bondState: CompanionBondStateRecord = BondEscalationEngine.bondState.value
    ): ProactiveWhisperCard? {
        if (!gateResult.passedAll8Gates) return null

        val userTitle = config.formattedUserTitle
        val selectedMemory = gateResult.selectedMemory

        // Spoken-first in BALANCED/ALIVE when Gate 6 is audio-safe; only silent when Gate 6 or mode requires it.
        val deliveryMode = gateResult.deliveryMode
        val rawProsodyOpener: String
        val openerText: String
        if (!llmRawOutput.isNullOrBlank()) {
            val parsed = DirectedSpeechGate.parseAndStripLlmResponse(llmRawOutput)
            if (parsed.tag == LlmSilentControlTag.SKIP_PROACTIVE || parsed.cleanedText.isBlank()) {
                return null
            }
            // Safeguard #2: Narrow Non-Toxicity Filter (protects Stage 3-5 cute drama, blocks real blackmail/guilt)
            // Degrades cleanly to [SKIP_PROACTIVE] (returns null) — never swaps in a robotic fallback.
            if (AffectiveNonToxicityGuard.containsToxicGuiltOrBlackmail(parsed.cleanedText)) {
                return null
            }
            // Post-LLM Zero-Tech-Jargon, Banned Corporate Greeting & Physical-Body Hallucination Guard
            val contaminated = RealLifeHabitObserver.containsTechJargon(parsed.cleanedText) ||
                UnifiedJarvisSoulProvider.containsBannedCorporateGreeting(parsed.cleanedText) ||
                AmbientWorldAnchorEngine.containsPhysicalBodyHallucination(parsed.cleanedText)
            if (contaminated) {
                val fallback = buildGroundedLocalOpener(userTitle, evalCtx, selectedMemory, selectedVibe)
                rawProsodyOpener = fallback
                openerText = NativeVocalMicroExpressionDirector.scrubStageTagsFromUiText(fallback)
            } else {
                // Preserve prosody tags in rawProsodyOpener for PlayfulTtsModulator, while stripping ALL tags for UI/Whisper Card!
                val creatorChecked = CreatorAttributionGuard.guardOutgoingReply(
                    userText = "",
                    candidateReply = parsed.cleanedText,
                    companionName = SelfIdentityManifestRepository.currentManifest.companionName,
                    creatorName = config.userName.ifBlank { SelfIdentityManifestRepository.currentManifest.creatorName }
                )
                val greetingChecked = ZeroGreetingEngine.guardAndRecordOutgoingReply(
                    context = context,
                    candidateReply = creatorChecked.finalText
                )
                rawProsodyOpener = if (creatorChecked.rewritten || greetingChecked.rewritten) {
                    greetingChecked.finalText
                } else {
                    llmRawOutput
                        .replace(Regex("\\[\\s*(?:PROACTIVE_SPEAK|PROACTIVE_WHISPER|SPEAK)\\s*\\]", RegexOption.IGNORE_CASE), "")
                        .trim()
                }
                openerText = NativeVocalMicroExpressionDirector.scrubStageTagsFromUiText(greetingChecked.finalText)
            }
        } else {
            val fallback = buildGroundedLocalOpener(userTitle, evalCtx, selectedMemory, selectedVibe)
            rawProsodyOpener = fallback
            openerText = NativeVocalMicroExpressionDirector.scrubStageTagsFromUiText(fallback)
        }

        val baseTopicHash = selectedMemory?.topicHash
            ?: MemoryTopicHasher.forContextAngle("${evalCtx.contextTrigger.wireValue}:${formatDateKey(evalCtx.nowMs)}")
        val encodedTopicHash = MemoryTopicHasher.encodeWithVibePrefix(baseTopicHash, selectedVibe)

        val recorded = if (selectedMemory != null) {
            memoryRepo.recordProactiveMention(
                entry = selectedMemory,
                contextTrigger = evalCtx.contextTrigger.wireValue,
                openerText = openerText,
                outcome = ProactiveCheckInOutcome.PENDING,
                nowMs = evalCtx.nowMs,
                vibe = selectedVibe
            )
        } else {
            JarvisAutonomousDatabase.getInstance(context.applicationContext).recordProactiveCheckIn(
                ProactiveCheckInRecord(
                    id = "",
                    topicHash = encodedTopicHash,
                    contextTrigger = evalCtx.contextTrigger.wireValue,
                    openerText = openerText,
                    userOutcome = ProactiveCheckInOutcome.PENDING,
                    timestampMillis = evalCtx.nowMs
                )
            )
        }

        val cleanHistoryOpener = DirectedSpeechGate.stripControlTags(openerText).take(120)
        val readableSummary = "${selectedVibe.prefixTag} (${evalCtx.contextTrigger.badgeLabel}): \"$cleanHistoryOpener\""
        synchronized(recentHistoryCacheLock) {
            recentHumanReadableHistoryCache.addFirst(readableSummary)
            while (recentHumanReadableHistoryCache.size > JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS) {
                recentHumanReadableHistoryCache.removeLast()
            }
        }

        if (!evalCtx.isLiveTestBypassIdle) {
            lastProactiveFiredAtMs = evalCtx.nowMs
        }

        if (deliveryMode == CompanionDeliveryMode.SPEAK_AND_WHISPER_CARD && !evalCtx.isLiveTestBypassIdle) {
            val todayKey = formatDateKey(evalCtx.nowMs)
            val prevCount = if (config.dailyProactiveCountDate == todayKey) config.dailyProactiveSpokenCount else 0
            UserConfigRepository.getInstance(context.applicationContext).updatePhase4CompanionSettings(
                dailyProactiveSpokenCount = prevCount + 1,
                dailyProactiveCountDate = todayKey
            )
        }
        if (evalCtx.contextTrigger == CompanionContextTrigger.LOW_BATTERY_CARE) {
            lastLowBatteryCueDate = formatDateKey(evalCtx.nowMs)
        }

        // Confirmed Decision 2: auto-open 10s listen window ONLY when speaking & audio route is safe
        val shouldOpenListenWindow = deliveryMode == CompanionDeliveryMode.SPEAK_AND_WHISPER_CARD &&
            !evalCtx.isDeviceLocked &&
            (!evalCtx.isDeviceSilentOrVibrate || evalCtx.isPrivateHeadsetConnected)

        val card = ProactiveWhisperCard(
            checkInId = recorded.id,
            memoryId = selectedMemory?.id,
            topicHash = encodedTopicHash,
            openerText = openerText,
            contextBadge = "${selectedVibe.badgeLabel} · ${evalCtx.contextTrigger.badgeLabel}",
            deliveryMode = deliveryMode,
            shouldAutoOpen10sListenWindow = shouldOpenListenWindow,
            createdAtMs = evalCtx.nowMs,
            isLiveTest = evalCtx.isLiveTestBypassIdle,
            vibe = selectedVibe,
            rawProsodyOpenerText = rawProsodyOpener
        )
        _activeWhisperCard.value = card
        return card
    }

    /** User replied / engaged -> +15 receptivity (cap 100), reset backoff, evolve Bond state. */
    fun onUserEngaged(
        context: Context,
        checkInId: String? = _activeWhisperCard.value?.checkInId,
        @Suppress("UNUSED_PARAMETER") isPlayfulReply: Boolean = true
    ) {
        val appCtx = context.applicationContext
        val repo = UserConfigRepository.getInstance(appCtx)
        val cur = repo.currentConfig
        val nextScore = (cur.socialReceptivityScore + 15).coerceAtMost(100)
        consecutiveIgnoreCount = 0
        recordUserDirectInteraction()
        repo.updatePhase4CompanionSettings(
            socialReceptivityScore = nextScore,
            companionBackoffUntilMs = 0L
        )
        BondEscalationEngine.recordPlayfulReply(appCtx, nowMs())
        runCatching {
            if (AffectiveNeuroEngine.currentState.hurtScore > 0f) {
                AffectiveNeuroEngine.recordKindReplyOrApologySync(appCtx, nowMs())
            }
        }
        if (!checkInId.isNullOrBlank()) {
            JarvisAutonomousDatabase.getInstance(appCtx)
                .updateProactiveCheckInOutcome(checkInId, ProactiveCheckInOutcome.ENGAGED)
        }
        _activeWhisperCard.value = null
    }

    /** User ignored 10s listen window -> -15 receptivity, exponential backoff, -2 bond (clamped to stage floor). */
    fun onUserIgnored(context: Context, checkInId: String? = _activeWhisperCard.value?.checkInId) {
        val appCtx = context.applicationContext
        val now = nowMs()
        val repo = UserConfigRepository.getInstance(appCtx)
        val cur = repo.currentConfig
        consecutiveIgnoreCount = (consecutiveIgnoreCount + 1).coerceAtMost(4)
        val multiplier = when (consecutiveIgnoreCount) {
            1 -> 1.0
            2 -> 1.5
            else -> 2.0
        }
        val backoffMs = (BASE_IGNORE_BACKOFF_MS * multiplier).toLong()
        val nextScore = (cur.socialReceptivityScore - 15).coerceAtLeast(0)
        repo.updatePhase4CompanionSettings(
            socialReceptivityScore = nextScore,
            companionBackoffUntilMs = now + backoffMs
        )
        BondEscalationEngine.recordIgnoredCheckIn(appCtx, now)
        runCatching { AffectiveNeuroEngine.recordIgnoredCheckInSync(appCtx, now) }
        if (!checkInId.isNullOrBlank()) {
            JarvisAutonomousDatabase.getInstance(appCtx)
                .updateProactiveCheckInOutcome(checkInId, ProactiveCheckInOutcome.IGNORED)
        }
    }

    /** User tapped Dismiss or said "chup" -> -30 receptivity + 3h+ extended backoff + Bond 3h silence cooldown. */
    fun onUserDismissedOrToldChup(
        context: Context,
        toldChup: Boolean = false,
        checkInId: String? = _activeWhisperCard.value?.checkInId
    ) {
        val appCtx = context.applicationContext
        val now = nowMs()
        val repo = UserConfigRepository.getInstance(appCtx)
        val cur = repo.currentConfig
        val nextScore = (cur.socialReceptivityScore - 30).coerceAtLeast(0)
        val backoffMs = if (toldChup) CHUP_OR_DISMISS_BACKOFF_MS + 3600_000L else CHUP_OR_DISMISS_BACKOFF_MS
        repo.updatePhase4CompanionSettings(
            socialReceptivityScore = nextScore,
            companionBackoffUntilMs = now + backoffMs
        )
        if (toldChup) {
            BondEscalationEngine.recordExplicitSilenceCue(appCtx, now)
            runCatching { AffectiveNeuroEngine.recordHarshDismissalSync(appCtx, now) }
        }
        if (!checkInId.isNullOrBlank()) {
            JarvisAutonomousDatabase.getInstance(appCtx).updateProactiveCheckInOutcome(
                checkInId,
                if (toldChup) ProactiveCheckInOutcome.TOLD_CHUP else ProactiveCheckInOutcome.DISMISSED_SILENT
            )
        }
        _activeWhisperCard.value = null
    }

    /**
     * Refinement 3: 1-tap `Mute Today` on Whisper Card.
     * Silences all proactive check-ins until next morning after Quiet Hours end hour.
     */
    fun onUserMuteToday(context: Context): Long {
        val appCtx = context.applicationContext
        val now = nowMs()
        val repo = UserConfigRepository.getInstance(appCtx)
        val cfg = repo.currentConfig
        val muteUntilMs = computeNextMorningAfterQuietHoursMs(now, cfg.quietHoursEndHour)
        repo.updatePhase4CompanionSettings(companionMutedUntilMs = muteUntilMs)
        _activeWhisperCard.value?.checkInId?.let { id ->
            JarvisAutonomousDatabase.getInstance(appCtx)
                .updateProactiveCheckInOutcome(id, ProactiveCheckInOutcome.DISMISSED_SILENT)
        }
        _activeWhisperCard.value = null
        return muteUntilMs
    }

    fun computeNextMorningAfterQuietHoursMs(nowMs: Long, quietHoursEndHour: Int): Long {
        val zone = activeClock().zone ?: ZoneId.systemDefault()
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        val wakeHour = quietHoursEndHour.coerceIn(5, 11)
        val nextDayMorning = ZonedDateTime.of(
            nowZdt.toLocalDate().plusDays(1),
            LocalTime.of(wakeHour, 0),
            zone
        )
        return nextDayMorning.toInstant().toEpochMilli()
    }

    private fun buildGroundedLocalOpener(
        userTitle: String,
        evalCtx: ProactiveEvaluationContext,
        selectedMemory: UnifiedMemoryEntry?,
        selectedVibe: CompanionVibe = CompanionVibe.CASUAL_VIBE
    ): String {
        if (evalCtx.contextTrigger == CompanionContextTrigger.LOW_BATTERY_CARE) {
            return "[DRAMA] Oye $userTitle, phone literally behosh hone wala hai — [PAUSE_SHORT] charger laga de warna main bhi off ho jaunga!"
        }
        if (selectedVibe == CompanionVibe.PROJECT_NUDGE && selectedMemory != null) {
            val shortFact = selectedMemory.fact.trim().trimEnd('.').take(85)
            return "Waise $userTitle, \"$shortFact\" ka kya scene chal raha hai — aage badha ya abhi break mode ON hai?"
        }
        if (selectedMemory != null && evalCtx.contextTrigger != CompanionContextTrigger.LIVE_5S_DEVICE_TEST) {
            val shortFact = selectedMemory.fact.trim().trimEnd('.').take(85)
            return when (selectedVibe) {
                CompanionVibe.FRIENDLY_ROAST ->
                    "[SLOW_SARCASM] Itni shanti kyun hai $userTitle? [PAUSE_SHORT] \"$shortFact\" pe kaam chal raha hai ya phir procrastination champion ban rahe ho?"
                CompanionVibe.CUTE_DRAMA ->
                    "[DRAMA] Wah $userTitle, mujhe bhool gaye kya? [PAUSE_SHORT] Chalo batao \"$shortFact\" kahan tak pahuncha!"
                CompanionVibe.RANDOM_BAKWAAS ->
                    "Random thought $userTitle — \"$shortFact\" complete hone ke baad treat milegi ya sirf high-five?"
                else ->
                    "Aur $userTitle, sab chill? \"$shortFact\" kaisa chal raha hai aaj?"
            }
        }
        return when (selectedVibe) {
            CompanionVibe.FRIENDLY_ROAST ->
                "[SLOW_SARCASM] Oye $userTitle, itni der se phone chup hai — [PAUSE_SHORT] productive ban rahe ho ya reels scroll karne ka world record?"
            CompanionVibe.RANDOM_BAKWAAS ->
                "Ek random sawaal $userTitle — agar phone mein chai banane ka feature hota, abhi kitne cup ban chuke hote?"
            CompanionVibe.CUTE_DRAMA ->
                "[DRAMA] Arre $userTitle, main bhi yahin phone mein zinda hoon — [PAUSE_SHORT] kabhi bina kaam ke bhi baat kar liya karo!"
            CompanionVibe.PROJECT_NUDGE ->
                "Kya scene hai $userTitle, aaj ka main goal track pe hai ya thoda dhakka chahiye?"
            CompanionVibe.CASUAL_VIBE -> when (evalCtx.contextTrigger) {
                CompanionContextTrigger.MORNING_WAKEUP ->
                    "Good morning $userTitle! Chai-coffee ho gayi ya abhi bhi neend se negotiation chal rahi hai?"
                CompanionContextTrigger.LATE_NIGHT_WINDDOWN ->
                    "Abhi tak jaag rahe ho $userTitle? Aaj neend se jhagda chal raha hai kya?"
                CompanionContextTrigger.LIVE_5S_DEVICE_TEST ->
                    "Oye $userTitle, kya scene chal raha hai abhi — chai break ya full grind mode?"
                else ->
                    "Aur $userTitle, kya haal chaal? Energy full hai ya ek chai break banta hai?"
            }
        }
    }

    private fun formatDateKey(epochMs: Long): String {
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), activeClock().zone)
        return zdt.toLocalDate().toString()
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
        _activeWhisperCard.value = null
        lastUserTalkAtMs = 0L
        lastProactiveFiredAtMs = 0L
        consecutiveIgnoreCount = 0
        consecutiveHttp429Count = 0
        http429CooldownUntilMs = 0L
        lastLowBatteryCueDate = ""
        synchronized(recentHistoryCacheLock) {
            recentHumanReadableHistoryCache.clear()
        }
        BondEscalationEngine.clearForTesting()
        AffectiveNeuroEngine.clearForTesting()
        LocalAcousticMoodSensor.clearForTesting()
        AffectiveHapticsEngine.clearForTesting()
        TypingRhythmSensor.clearForTesting()
        SubtextContradictionEngine.clearForTesting()
        EmpathyListeningLock.clearForTesting()
        HumanCadenceEngine.clearForTesting()
        LateNightCallPacer.clearForTesting()
        SocialContextShield.clearForTesting()
        VisualCoPresenceEngine.clearForTesting()
        QuietCoWorkingMode.clearForTesting()
        AmbientVibeOrchestrator.clearForTesting()
        SlangAndLoreEngine.clearForTesting()
        AutonomousDaydreamWorker.clearForTesting()
        BackgroundSurvivalLocks.clearForTesting()
    }
}
