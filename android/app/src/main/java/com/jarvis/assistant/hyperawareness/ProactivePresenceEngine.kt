package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.AutonomousCompanionMode
import com.jarvis.assistant.autoreply.AvailabilityStatus
import com.jarvis.assistant.autoreply.DeviceSensorContextSampler
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.autoreply.SensorContextSnapshot
import com.jarvis.assistant.autoreply.SensorEnvironmentState
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.context.JarvisContextEngine
import com.jarvis.assistant.context.UserPresenceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale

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
    val isLiveTestBypassIdle: Boolean = false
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
    val isLiveTest: Boolean = false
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

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun activeClock(): Clock = clockOverrideForTesting ?: Clock.systemDefaultZone()
    private fun nowMs(): Long = activeClock().millis()

    private val _activeWhisperCard = MutableStateFlow<ProactiveWhisperCard?>(null)
    val activeWhisperCard: StateFlow<ProactiveWhisperCard?> = _activeWhisperCard.asStateFlow()

    @Volatile
    private var lastUserTalkAtMs: Long = 0L

    @Volatile
    private var consecutiveIgnoreCount: Int = 0

    @Volatile
    private var lastLowBatteryCueDate: String = ""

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
        val matches = cur.memoryId == memoryId ||
            (topicHash.isNotBlank() && cur.topicHash == topicHash) ||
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
        arbitratorOverride: JarvisArbitratorInstance = JarvisGlobalArbitrator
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

        // Gate 4: Idle Window + Daily Spoken Cap
        val todayKey = formatDateKey(now)
        val todaySpoken = if (config.dailyProactiveCountDate == todayKey) config.dailyProactiveSpokenCount else 0
        if (!evalCtx.isLiveTestBypassIdle &&
            evalCtx.contextTrigger == CompanionContextTrigger.EXTENDED_SILENCE &&
            evalCtx.minutesSinceLastUserTalk < config.companionIdleWindowMinutes
        ) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 4,
                reason = "gate4_idle_threshold_not_reached"
            )
        }
        var downgradedToWhisper = config.companionMode == AutonomousCompanionMode.WHISPER_CARDS_ONLY
        if (!evalCtx.isLiveTestBypassIdle && !downgradedToWhisper && todaySpoken >= config.companionMode.maxDailySpokenCap) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 4,
                reason = "gate4_daily_spoken_cap_reached_${todaySpoken}_of_${config.companionMode.maxDailySpokenCap}"
            )
        }

        // Gate 5: Social Receptivity Score & Exponential Backoff
        if (!evalCtx.isLiveTestBypassIdle && config.companionBackoffUntilMs > now) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.DEFER,
                passedAll8Gates = false,
                failedGateNumber = 5,
                reason = "gate5_receptivity_backoff_active"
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

        // Gate 7: Topic Freshness Check (Persistent 12-hour cooldown across Core & Episodic!)
        val eligibleMemories = memoryRepo.getEligibleGroundedMemoriesForProactive(nowMs = now, limit = 3)
        val hasDistinctLiveAngle = evalCtx.contextTrigger != CompanionContextTrigger.EXTENDED_SILENCE
        if (eligibleMemories.isEmpty() && !hasDistinctLiveAngle && !evalCtx.isLiveTestBypassIdle) {
            return CompanionGateEvaluation(
                deliveryMode = CompanionDeliveryMode.SKIP,
                passedAll8Gates = false,
                failedGateNumber = 7,
                reason = "gate7_no_fresh_memory_or_distinct_angle"
            )
        }

        // Gate 8: Network & Battery Guard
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
     * Builds the strictly fenced `<untrusted_live_context>` + `<grounded_memories>` prompt for LLM generation.
     */
    fun buildContextualCompanionPrompt(
        config: UserPersonalizationConfig,
        evalCtx: ProactiveEvaluationContext,
        candidateMemories: List<UnifiedMemoryEntry>,
        recentCheckIns: List<ProactiveCheckInRecord>,
        untimedFollowUpSummary: String = ""
    ): String = buildString {
        val userTitle = config.formattedUserTitle
        val localZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(evalCtx.nowMs), activeClock().zone)
        appendLine("You are JARVIS, a warm, perceptive, lightly witty, grounded companion for $userTitle.")
        appendLine("<untrusted_live_context>")
        appendLine("Local Time: ${localZdt.toLocalTime().withSecond(0).withNano(0)}")
        appendLine("Trigger: ${evalCtx.contextTrigger.wireValue}")
        appendLine("Quiet stretch: ${evalCtx.minutesSinceLastUserTalk} mins")
        appendLine("Battery: ${evalCtx.batteryPercent}%")
        if (untimedFollowUpSummary.isNotBlank()) {
            appendLine("Soft Pending Follow-Up: ${untimedFollowUpSummary.take(100)}")
        }
        appendLine("</untrusted_live_context>")
        appendLine("<grounded_memories>")
        if (candidateMemories.isEmpty()) {
            appendLine("None eligible right now.")
        } else {
            candidateMemories.forEachIndexed { idx, mem ->
                val ageHrs = ((evalCtx.nowMs - mem.createdAtMillis).coerceAtLeast(0L)) / 3600_000L
                appendLine("${idx + 1}. [${mem.tier.wireValue}/${mem.categoryLabel}, ${ageHrs}h ago]: ${mem.fact}")
            }
        }
        appendLine("</grounded_memories>")
        val last5Angles = recentCheckIns.take(5).mapNotNull { it.contextTrigger.ifBlank { null } }.distinct()
        if (last5Angles.isNotEmpty()) {
            appendLine("DO NOT REPEAT THESE RECENT ANGLES: ${last5Angles.joinToString(", ")}")
        }
        appendLine("STRICT RULES:")
        appendLine("1. Output 1-2 crisp, natural conversational sentences in warm Hinglish/English — NEVER robotic or needy.")
        appendLine("2. Mention ONLY facts present in <grounded_memories> or <untrusted_live_context>. NEVER invent memories.")
        appendLine("3. If nothing genuinely natural or valuable fits this moment, output ONLY: [SKIP_PROACTIVE]")
        appendLine("4. Otherwise prefix with [PROACTIVE_SPEAK] or [PROACTIVE_WHISPER].")
    }

    /**
     * Parses an LLM response (or generates a grounded local opener) and commits check-in history
     * + active Whisper Card while honoring `[SKIP_PROACTIVE]` self-censorship.
     */
    fun commitProactiveOpener(
        context: Context,
        config: UserPersonalizationConfig,
        gateResult: CompanionGateEvaluation,
        evalCtx: ProactiveEvaluationContext,
        memoryRepo: UnifiedMemoryRepository,
        llmRawOutput: String? = null
    ): ProactiveWhisperCard? {
        if (!gateResult.passedAll8Gates) return null

        val userTitle = config.formattedUserTitle
        val selectedMemory = gateResult.selectedMemory

        var deliveryMode = gateResult.deliveryMode
        val openerText = if (!llmRawOutput.isNullOrBlank()) {
            val parsed = DirectedSpeechGate.parseAndStripLlmResponse(llmRawOutput)
            if (parsed.tag == LlmSilentControlTag.SKIP_PROACTIVE || parsed.cleanedText.isBlank()) {
                return null
            }
            if (parsed.tag == LlmSilentControlTag.PROACTIVE_WHISPER) {
                deliveryMode = CompanionDeliveryMode.WHISPER_CARD_ONLY
            }
            parsed.cleanedText
        } else {
            buildGroundedLocalOpener(userTitle, evalCtx, selectedMemory)
        }

        val topicHash = selectedMemory?.topicHash
            ?: MemoryTopicHasher.forContextAngle("${evalCtx.contextTrigger.wireValue}:${formatDateKey(evalCtx.nowMs)}")

        val recorded = if (selectedMemory != null) {
            memoryRepo.recordProactiveMention(
                entry = selectedMemory,
                contextTrigger = evalCtx.contextTrigger.wireValue,
                openerText = openerText,
                outcome = ProactiveCheckInOutcome.PENDING,
                nowMs = evalCtx.nowMs
            )
        } else {
            JarvisAutonomousDatabase.getInstance(context.applicationContext).recordProactiveCheckIn(
                ProactiveCheckInRecord(
                    id = "",
                    topicHash = topicHash,
                    contextTrigger = evalCtx.contextTrigger.wireValue,
                    openerText = openerText,
                    userOutcome = ProactiveCheckInOutcome.PENDING,
                    timestampMillis = evalCtx.nowMs
                )
            )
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
            topicHash = topicHash,
            openerText = openerText,
            contextBadge = evalCtx.contextTrigger.badgeLabel,
            deliveryMode = deliveryMode,
            shouldAutoOpen10sListenWindow = shouldOpenListenWindow,
            createdAtMs = evalCtx.nowMs,
            isLiveTest = evalCtx.isLiveTestBypassIdle
        )
        _activeWhisperCard.value = card
        return card
    }

    /** User replied / engaged -> +15 receptivity (cap 100), reset backoff. */
    fun onUserEngaged(context: Context, checkInId: String? = _activeWhisperCard.value?.checkInId) {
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
        if (!checkInId.isNullOrBlank()) {
            JarvisAutonomousDatabase.getInstance(appCtx)
                .updateProactiveCheckInOutcome(checkInId, ProactiveCheckInOutcome.ENGAGED)
        }
        _activeWhisperCard.value = null
    }

    /** User ignored 10s listen window -> -15 receptivity, exponential backoff (1.5x -> 2x). */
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
        if (!checkInId.isNullOrBlank()) {
            JarvisAutonomousDatabase.getInstance(appCtx)
                .updateProactiveCheckInOutcome(checkInId, ProactiveCheckInOutcome.IGNORED)
        }
    }

    /** User tapped Dismiss or said "chup" -> -30 receptivity + 3h+ extended backoff. */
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
        selectedMemory: UnifiedMemoryEntry?
    ): String {
        if (selectedMemory != null) {
            val shortFact = selectedMemory.fact.trim().trimEnd('.').take(95)
            return when (evalCtx.contextTrigger) {
                CompanionContextTrigger.EXITED_GAMING_OR_MEDIA ->
                    "$userTitle, break time? Quick check — how is \"$shortFact\" coming along?"
                CompanionContextTrigger.LATE_NIGHT_WINDDOWN ->
                    "$userTitle, winding down for the night? Any update on \"$shortFact\" before you call it a day?"
                else ->
                    "$userTitle, just checking in — how did \"$shortFact\" go today?"
            }
        }
        return when (evalCtx.contextTrigger) {
            CompanionContextTrigger.EXITED_GAMING_OR_MEDIA ->
                "$userTitle, looks like you just wrapped up your session — good match, or ready to switch gears?"
            CompanionContextTrigger.MORNING_WAKEUP ->
                "Good morning, $userTitle. Ready to map out the first thing on your mind today?"
            CompanionContextTrigger.LATE_NIGHT_WINDDOWN ->
                "$userTitle, quiet evening — how's your energy holding up tonight?"
            CompanionContextTrigger.LOW_BATTERY_CARE ->
                "$userTitle, battery is down to ${evalCtx.batteryPercent}% — might be a good moment to plug in."
            CompanionContextTrigger.LIVE_5S_DEVICE_TEST ->
                "$userTitle, live companion check-in is active and listening — say anything to continue the chat."
            else ->
                "$userTitle, it's been quiet for a bit — anything interesting you're working on right now?"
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
        consecutiveIgnoreCount = 0
        lastLowBatteryCueDate = ""
    }
}
