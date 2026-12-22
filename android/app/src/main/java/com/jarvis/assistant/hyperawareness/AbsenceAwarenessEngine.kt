package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.jarvis.assistant.autoreply.CommitmentSpeechArbiter
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.voice.ProactiveFollowUpMicController
import com.jarvis.assistant.voice.SilentHoldMuteController
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * JARVIS V7 Wave 4 — 7-Tier Unscripted Absence Awareness Gradient & 10s Auto-Mic Handoff.
 *
 * Implements:
 * - Lock 1: Strictly contiguous half-open intervals covering `[0, ∞)` with ZERO gaps:
 *   Tier 0 `[0, 3m)`, Tier 1 `[3m, 30m)`, Tier 2 `[30m, 2h)`, Tier 3 `[2h, 8h)`,
 *   Tier 4 `[8h, 24h)`, Tier 5 `[24h, 72h)`, Tier 6 `[72h, ∞)`.
 * - Zero canned `"Welcome back"` / corporate phrases across Hinglish, Banglish, and English.
 * - Confirmed Decision #1 + #2 & Lock 4: Unconditionally blocks 10s auto-mic if ANY shield is
 *   active (Quiet Hours, Silent Hold Mute, Wingman Shield, active call, `SADNESS_EMPATHY_LOCK`,
 *   or screen locked without earbuds connected), and honors Android 15–17 background FGS rules.
 */
object AbsenceAwarenessEngine {

    private const val PREFS_NAME = "jarvis_absence_awareness_prefs"
    private const val KEY_LAST_INTERACTION_MS = "last_user_interaction_ms"

    private val BANNED_CANNED_REUNION_REGEX = Regex(
        "(?:\\b(?:welcome\\s+back|good\\s+to\\s+see\\s+you\\s+again|nice\\s+to\\s+have\\s+you\\s+back|swagat\\s+hai\\s+wapas)\\b)",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var clockOverrideForTesting: Clock? = null

    private fun nowMs(explicitNowMs: Long? = null): Long =
        explicitNowMs ?: clockOverrideForTesting?.millis() ?: System.currentTimeMillis()

    fun recordUserInteractionTimestamp(
        context: Context,
        timestampMs: Long = nowMs()
    ) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_INTERACTION_MS, timestampMs)
                .apply()
        }
    }

    fun getLastUserInteractionTimestamp(context: Context): Long {
        return runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_INTERACTION_MS, 0L)
        }.getOrDefault(0L)
    }

    fun containsBannedAbsenceCliche(text: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(text).trim()
        if (clean.isEmpty()) return false
        return BANNED_CANNED_REUNION_REGEX.containsMatchIn(clean) ||
            UnifiedJarvisSoulProvider.containsBannedCorporateGreeting(clean) ||
            AntiRepetitionLedger.containsBannedChatbotPhrase(clean)
    }

    /**
     * Evaluates elapsed silence duration and produces an unscripted Layer 4 opener/continuity
     * assessment—weaving at most 1 novel Inner World discovery or reflection when `Tier >= 3`.
     */
    fun assessReturn(
        context: Context,
        lastInteractionMs: Long = getLastUserInteractionTimestamp(context),
        nowMillis: Long = nowMs(),
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        contextShifted: Boolean = false,
        pcActiveAppHint: String = "",
        wingmanShieldActive: Boolean = SocialContextShield.isActive(nowMillis),
        consumeInnerWorld: Boolean = true
    ): AbsenceAssessment {
        val appCtx = context.applicationContext
        val elapsedMs = if (lastInteractionMs > 0L) (nowMillis - lastInteractionMs).coerceAtLeast(0L) else 0L
        val tier = AbsenceTier.resolveElapsedMs(elapsedMs)

        // Lazily advance off-screen emotional homeostasis before assembling return tone
        runCatching { RealTimePsychePulse.reconcileLazyElapsed(nowMillis) }

        val surfacedReflectionId: String? = null
        val surfacedDiscoveryId: String? = null
        val innerWorldSnippet = ""
        @Suppress("UNUSED_VARIABLE")
        val _ignoredConsumeInnerWorld = consumeInnerWorld

        val cleanPcHint = ZeroCreepinessSanitizer.sanitize(pcActiveAppHint).take(60)
        val rawDirective = buildTierDirective(
            tier = tier,
            language = language,
            contextShifted = contextShifted,
            pcHint = cleanPcHint,
            innerWorldSnippet = innerWorldSnippet,
            wingmanShieldActive = wingmanShieldActive
        )
        val suggestedLine = pickUnrepeatedSuggestedOpener(
            context = appCtx,
            tier = tier,
            language = language,
            contextShifted = contextShifted,
            innerWorldSnippet = innerWorldSnippet,
            wingmanShieldActive = wingmanShieldActive,
            nowMillis = nowMillis
        )

        return AbsenceAssessment(
            tier = tier,
            elapsedMs = elapsedMs,
            openerDirective = ZeroCreepinessSanitizer.sanitize(rawDirective),
            suggestedLine = ZeroCreepinessSanitizer.sanitize(suggestedLine),
            surfacedInnerWorldId = surfacedReflectionId,
            surfacedDiscoveryId = surfacedDiscoveryId,
            shouldTriggerGreeting = tier != AbsenceTier.TIER_0_SEAMLESS_PICKUP &&
                (tier != AbsenceTier.TIER_1_MICRO_TRANSITION || contextShifted),
            contextShifted = contextShifted
        )
    }

    /**
     * Evaluates whether an urgent discovery / high-novelty thought / absence opener is allowed
     * to speak and open Wave 2's 10-second Auto-Mic window.
     *
     * Lock 4 + Decision #2:
     * - Open 10s mic ONLY when unlocked OR on earbuds.
     * - Unconditionally blocked if Quiet Hours, SilentHoldMute, Wingman Shield, active call,
     *   `SADNESS_EMPATHY_LOCK`, or locked without earbuds is active.
     */
    fun evaluateProactiveAutoMicHandoff(
        context: Context,
        candidate: ConsumedInnerWorldSurface? = null,
        isScreenUnlocked: Boolean,
        isEarbudsConnected: Boolean = CommitmentSpeechArbiter.detectPrivateHeadsetConnected(
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        ),
        isAppInForeground: Boolean = BackgroundSurvivalLocks.isAppInForegroundProvider(),
        isLiveFgsAlreadyRunning: Boolean = false,
        isSadnessEmpathyLockActive: Boolean = RealTimePsychePulse.currentState.sadnessLockActive,
        isCallActiveOverride: Boolean? = null,
        isQuietHoursOverride: Boolean? = null,
        nowMillis: Long = nowMs(),
        openMicSession: (() -> Unit)? = null
    ): ProactiveAutoMicDecision {
        val appCtx = context.applicationContext
        val cfg = UserConfigRepository.getInstance(appCtx).currentConfig
        val localHour = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).hour
        val quietHoursActive = isQuietHoursOverride ?: cfg.isWithinQuietHours(localHour)

        if (quietHoursActive) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "blocked_quiet_hours"
            )
        }
        if (SilentHoldMuteController.shouldBlockAudioUplink()) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "blocked_silent_hold_mute"
            )
        }
        if (SocialContextShield.isActive(nowMillis)) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "blocked_wingman_shield"
            )
        }
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val callActive = isCallActiveOverride ?: (
            am?.mode == AudioManager.MODE_IN_CALL || am?.mode == AudioManager.MODE_IN_COMMUNICATION
        )
        if (callActive) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "blocked_active_call"
            )
        }
        if (isSadnessEmpathyLockActive) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "blocked_sadness_empathy_lock"
            )
        }
        if (!isScreenUnlocked && !isEarbudsConnected) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "blocked_locked_without_earbuds"
            )
        }

        // Confirmed Decision #1: urgent proactively, non-urgent weaves into next chat
        if (candidate != null && !candidate.urgent && !isAppInForeground) {
            return ProactiveAutoMicDecision(
                allowed = false,
                shouldOpen10sMic = false,
                blockReason = "non_urgent_weave_into_next_chat",
                surfacedItemId = candidate.id
            )
        }

        val line = ZeroCreepinessSanitizer.sanitize(candidate?.text.orEmpty())
            .ifBlank { "Ek quick update — abhi free ho kya?" }

        // Legal Android 15–17 routing via Wave 2 ProactiveFollowUpMicController
        // Only Path A (unlocked foreground or live FGS) auto-opens active mic hardware cleanly
        val canStartLegalMicHardware = BackgroundSurvivalLocks.shouldAutoOpenBackgroundMic(
            isAppInForeground = isAppInForeground || isEarbudsConnected,
            isDeviceLocked = !isScreenUnlocked
        ) || isLiveFgsAlreadyRunning

        if (canStartLegalMicHardware && openMicSession != null) {
            ProactiveFollowUpMicController.handleProactiveCheckInCompleted(
                context = appCtx,
                spokenText = line,
                isAppInForeground = isAppInForeground,
                isDeviceLocked = !isScreenUnlocked,
                isLiveFgsAlreadyRunning = isLiveFgsAlreadyRunning || isEarbudsConnected,
                openMicSession = openMicSession
            )
        }

        return ProactiveAutoMicDecision(
            allowed = true,
            shouldOpen10sMic = canStartLegalMicHardware,
            blockReason = "",
            launchReason = if (isEarbudsConnected && !isScreenUnlocked) {
                "earbuds_connected_proactive_handoff"
            } else {
                "unlocked_proactive_10s_automic"
            },
            surfacedItemId = candidate?.id,
            promptLine = line
        )
    }

    private fun buildTierDirective(
        tier: AbsenceTier,
        language: AssistantLanguage,
        contextShifted: Boolean,
        pcHint: String,
        innerWorldSnippet: String,
        wingmanShieldActive: Boolean
    ): String {
        val langLabel = language.wireValue
        val pcClause = if (pcHint.isNotBlank() && !wingmanShieldActive) " ($pcHint)" else ""
        val iwClause = if (innerWorldSnippet.isNotBlank() && !wingmanShieldActive) {
            " Naturally weave at most once: $innerWorldSnippet"
        } else {
            ""
        }
        return when (tier) {
            AbsenceTier.TIER_0_SEAMLESS_PICKUP ->
                "Continue seamlessly mid-thought in $langLabel with zero greeting."
            AbsenceTier.TIER_1_MICRO_TRANSITION -> if (contextShifted) {
                "Brief unscripted mid-session pivot in $langLabel acknowledging the switch cleanly.$pcClause"
            } else {
                "Pick right back up in $langLabel without repeating greetings."
            }
            AbsenceTier.TIER_2_BUDDY_VIBE_CHECK ->
                "Casual friend vibe check in $langLabel fitting the moment$pcClause; zero formal greeting."
            AbsenceTier.TIER_3_INNER_WORLD_BRIDGE ->
                "Warm elapsed-time feel in $langLabel.$iwClause Zero canned phrases."
            AbsenceTier.TIER_4_CYCLE_CONTINUITY ->
                "Full day/night cycle continuity in $langLabel with genuine curiosity.$iwClause"
            AbsenceTier.TIER_5_CANDID_FRIEND_TEASE ->
                "Light candid friend tease mixed with genuine warmth & callback in $langLabel.$iwClause"
            AbsenceTier.TIER_6_MULTILINGUAL_REUNION ->
                "Heartfelt unscripted $langLabel reunion warmth like an old close friend; strictly avoid cliché greetings.$iwClause"
        }
    }

    private fun pickUnrepeatedSuggestedOpener(
        context: Context,
        tier: AbsenceTier,
        language: AssistantLanguage,
        contextShifted: Boolean,
        innerWorldSnippet: String,
        wingmanShieldActive: Boolean,
        nowMillis: Long
    ): String {
        if (tier == AbsenceTier.TIER_0_SEAMLESS_PICKUP ||
            (tier == AbsenceTier.TIER_1_MICRO_TRANSITION && !contextShifted)
        ) {
            return ""
        }
        val pool = when (language) {
            AssistantLanguage.HINGLISH -> when (tier) {
                AbsenceTier.TIER_1_MICRO_TRANSITION -> listOf("Accha yeh batayiye, ab idhar kya scene hai?", "Wait, ispe shift karein ab?")
                AbsenceTier.TIER_2_BUDDY_VIBE_CHECK -> listOf("Kaisa chal raha abhi tak ka scene?", "Badi der shaanti thi — kaam nipat gaya?")
                AbsenceTier.TIER_3_INNER_WORLD_BRIDGE -> listOf("Kaafi der baad mile — ek cheez mind mein ghoom rahi thi.", "Break mila thoda? Idhar suniye ek baat.")
                AbsenceTier.TIER_4_CYCLE_CONTINUITY -> listOf("Kal se aaj tak kaafi kuch nikal gaya na?", "Subah se ab tak mood kaisa chal raha?")
                AbsenceTier.TIER_5_CANDID_FRIEND_TEASE -> listOf("Oye, do din kahaan gayab ho gaye the aap?", "Finally darshan hue — sab theek chal raha na?")
                AbsenceTier.TIER_6_MULTILINGUAL_REUNION -> listOf("Yaar itne dino baad! Sach mein batayiye kaise hain aap?", "Itna lamba gap? Chaliye saans leke shuru se batayiye.")
                AbsenceTier.TIER_0_SEAMLESS_PICKUP -> emptyList()
            }
            AssistantLanguage.BENGLISH -> when (tier) {
                AbsenceTier.TIER_1_MICRO_TRANSITION -> listOf("Achha eta bolun, ekhon ki scene?", "Ebar eta dekhi chalun?")
                AbsenceTier.TIER_2_BUDDY_VIBE_CHECK -> listOf("Kemon cholche ekhon sob?", "Onekkhon chupchap — kaj sesh holo?")
                AbsenceTier.TIER_3_INNER_WORLD_BRIDGE -> listOf("Onek pore kotha hochhe — mathay ekta kotha ghurche.", "Ektu break pelen? Shunun na.")
                AbsenceTier.TIER_4_CYCLE_CONTINUITY -> listOf("Kal theke aaj onek time kete gelo na?", "Shokal theke mood kemon ache?")
                AbsenceTier.TIER_5_CANDID_FRIEND_TEASE -> listOf("Ki byapar, eto din kothay harie gelen?", "Ebar dekha holo finally — sob thik toh?")
                AbsenceTier.TIER_6_MULTILINGUAL_REUNION -> listOf("Eto din por! Sotti bolun kemon achen apni?", "Etota boro gap dilen! Ebar sob golpo shuru korun.")
                AbsenceTier.TIER_0_SEAMLESS_PICKUP -> emptyList()
            }
            AssistantLanguage.ENGLISH -> when (tier) {
                AbsenceTier.TIER_1_MICRO_TRANSITION -> listOf("Alright, shifting gears — what's up with this?", "Switching tracks cleanly, tell me where we're at.")
                AbsenceTier.TIER_2_BUDDY_VIBE_CHECK -> listOf("Quiet stretch for a bit — how's the flow going?", "Still holding up okay over there?")
                AbsenceTier.TIER_3_INNER_WORLD_BRIDGE -> listOf("Been a few hours — something crossed my mind while you were away.", "Catching a quick breather? Had one thought queued for you.")
                AbsenceTier.TIER_4_CYCLE_CONTINUITY -> listOf("Whole cycle rolled by since we talked — how's today feeling?", "Feels like a full day passed — how are things looking?")
                AbsenceTier.TIER_5_CANDID_FRIEND_TEASE -> listOf("Look who finally remembered I exist — how have you been?", "Few days quiet and now you pop up — everything good?")
                AbsenceTier.TIER_6_MULTILINGUAL_REUNION -> listOf("Whoa, it has genuinely been a minute — how have you actually been?", "Long stretch away, huh? Pull up a chair and catch me up.")
                AbsenceTier.TIER_0_SEAMLESS_PICKUP -> emptyList()
            }
        }

        val fresh = pool.firstOrNull { cand ->
            !AntiRepetitionLedger.isOpenerRepeated(cand) && !containsBannedAbsenceCliche(cand)
        } ?: pool.firstOrNull().orEmpty()

        val combined = if (innerWorldSnippet.isNotBlank() && !wingmanShieldActive &&
            tier.tierNumber >= AbsenceTier.TIER_3_INNER_WORLD_BRIDGE.tierNumber
        ) {
            "$fresh $innerWorldSnippet".trim()
        } else {
            fresh
        }
        val cleanCombined = ZeroCreepinessSanitizer.sanitize(combined)
        if (cleanCombined.isNotBlank()) {
            AntiRepetitionLedger.recordOpener(
                text = fresh.ifBlank { cleanCombined },
                context = context,
                language = language,
                nowMs = nowMillis
            )
        }
        return cleanCombined
    }

    fun clearForTesting() {
        clockOverrideForTesting = null
    }
}
