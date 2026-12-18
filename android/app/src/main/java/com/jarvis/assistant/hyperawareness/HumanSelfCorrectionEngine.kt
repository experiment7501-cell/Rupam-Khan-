package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.voice.SilentHoldMuteController
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * JARVIS V7 Wave 5 (Layer 6A) — Organic Cognitive Self-Correction Engine.
 *
 * Allows JARVIS on rare, relaxed casual turns (strictly capped at 10–15%, never consecutive)
 * to naturally revise phrasing/angle mid-thought or repair a lighthearted misread across
 * Hinglish, Banglish, and English.
 *
 * Hard Suppression (0% — ZERO self-correction):
 * - Any urgency (`P1–P3`)
 * - `SADNESS_EMPATHY_LOCK` / `DEEP_EMPATHY` / `antiFixItMode`
 * - `hurtScore > 15.0f` or `acousticStress >= 0.55f` (inclusive boundary)
 * - `Wingman Shield`, `SilentHoldMuteController`, `Quiet Hours`, or active phone call
 * - Technical, coding, hardware-repair, exact factual/scheduling queries, OR mixed casual+technical turns
 */
object HumanSelfCorrectionEngine {

    private const val CADENCE_INTERVAL_TURNS = 8
    private const val FIRST_TRIGGER_OFFSET = 6
    private const val MAX_40_TURN_TRIGGERS = 6 // 6 / 40 = 15.0%

    private val TECHNICAL_CODING_HARDWARE_REGEX = Regex(
        "(?:\\b(?:" +
            "code|coding|kotlin|java|python|javascript|typescript|gradle|sqlite|sql|database|query|" +
            "api|endpoint|json|xml|yaml|regex|bug|debug|debugger|crash|stacktrace|exception|nullpointer|" +
            "compile|compiler|build\\s*(?:error|failure|fail|failed|issue|log|gradle|script|variant|output|tool)|gradle\\s*build|lint|proguard|r8|apk|aab|manifest|compose|viewmodel|coroutine|flow|livedata|" +
            "mutex|thread|async|git|commit|merge|rebase|docker|linux|bash|powershell|ssh|wss|http|https|port|ip|" +
            "algorithm|function|class|variable|refactor|syntax|error\\s*code|stack\\s*trace|" +
            "pinout|resistor|capacitor|inductor|diode|mosfet|transistor|relay|pcb|solder|soldering|" +
            "multimeter|voltage|ampere|current|watt|ohm|circuit|schematic|arduino|esp32|raspberry|microcontroller|" +
            "vcc|gnd|uart|i2c|spi|pwm|motherboard|charging\\s*port|firmware|bios|driver" +
            ")\\b)",
        RegexOption.IGNORE_CASE
    )

    private val FACTUAL_UTILITY_OR_SCHEDULING_REGEX = Regex(
        "(?:\\b(?:" +
            "alarm|timer|reminder|remind\\s+me|navigate|directions|route|traffic|weather|" +
            "calculate|convert|currency|schedule|calendar|meeting|flight|train|pnr|otp|password|" +
            "exact\\s+date|exact\\s+time|when\\s+exactly|what\\s+time|what\\s+date|exact\\s+kab|" +
            "kitne\\s+baje|kitne\\s+baj|date\\s+batao|tarikh\\s+batao|kitna\\s+paisa|kitna\\s+price|price\\s+kya|" +
            "kobe\\s+bolechilam|koytay|koto\\s+tay|date\\s+ta\\s+bol|tarikh\\s+bol|dam\\s+koto|price\\s+koto|" +
            "model\\s+number|serial\\s+number|formula|spec|specs|price|cost|bill|invoice|receipt" +
            ")\\b)",
        RegexOption.IGNORE_CASE
    )

    private val MISREAD_SIGNAL_REGEX = Regex(
        "(?:\\b(?:wait\\s+no|you\\s+meant|nahi\\s+mera\\s+matlab|arrey\\s+woh\\s+nahi|ami\\s+bhablam|tui\\s+etar\\s+kotha|actually\\s+the\\s+other)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val PHRASING_REVISIONS = mapOf(
        AssistantLanguage.HINGLISH to listOf(
            "nahi ruk, maine thoda ajeeb bol diya... matlab us sense mein nahi, mera point ye tha ki",
            "ek second, maine ulta frame kar diya—matlab woh nahi, seedha bolun toh",
            "wait nahi, waisa sound kar gaya jaise main kuch aur bol raha hoon—mera matlab tha",
            "ruk, thoda clunky nikal gaya—seedhe shabdon mein bolun toh",
            "arrey nahi, main confuse kar gaya thoda—asli baat ye hai ki"
        ),
        AssistantLanguage.BENGLISH to listOf(
            "na dara, ami ektu ulto bhabe bole fellam... mane oirokom na, amar point ta holo",
            "ek second, ektu onnorokom shonalo—mane ota na, asole bolte chaichilam je",
            "dara na, ami ektu ghuriye bollam—soja kotha holo",
            "areh na, ektu golmal kore fellam—asole bishoyta holo",
            "wait, amar kothata ektu ajeeb shonalo na—ami bolte chaichilam"
        ),
        AssistantLanguage.ENGLISH to listOf(
            "wait no, that came out weird—what I actually meant was",
            "hold on, let me rephrase that cleanly—I didn't mean it like that, my point was",
            "wait, that sounded way clunkier in my head—what I'm trying to say is",
            "sorry, scratch that framing—put simply, I meant",
            "wait let me back up a second—I phrased that sideways, what I meant was"
        )
    )

    private val MISREAD_REPAIRS = mapOf(
        AssistantLanguage.HINGLISH to listOf(
            "oh accha aap uski baat kar rahe the! Mujhe laga aap doosri cheez bol rahe hain haha",
            "ek second, maine thoda ulta pakad liya—haan ab samjha aap kya bol rahe hain",
            "arrey haan! Ek pal ke liye mujhe laga kuch aur chal raha hai—got it"
        ),
        AssistantLanguage.BENGLISH to listOf(
            "oh achha apni otar kotha bolchilen! Ami toh bhablam onno kichu haha",
            "ek second, ami ektu bhul bujhechilam—hyan ebar bujhechi apni kon tar kotha bolchen",
            "areh hyan! Ek muhurto bhablam onno topic—ekhon clear"
        ),
        AssistantLanguage.ENGLISH to listOf(
            "oh wait, you meant that one—my bad, I totally misread you for a second",
            "oh gotcha, I had the wrong thing in my head for a second there haha",
            "wait my fault, I read that completely backwards at first—now I follow"
        )
    )

    private val lock = Any()
    private var eligibleCasualTurnsSeen: Int = 0
    private var lastTriggeredAtEligibleTurn: Int = -CADENCE_INTERVAL_TURNS
    private val recentCasualDecisions = ArrayDeque<Boolean>()

    /**
     * Returns true whenever the turn contains technical, coding, hardware-repair, factual,
     * scheduling, or mixed casual+technical/factual content that requires crisp accuracy.
     */
    fun isTechnicalFactualOrMixedTurn(userText: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.isEmpty()) return false
        return TECHNICAL_CODING_HARDWARE_REGEX.containsMatchIn(clean) ||
            FACTUAL_UTILITY_OR_SCHEDULING_REGEX.containsMatchIn(clean) ||
            HumanMemoryRecallFilter.isExactRecallQuery(clean)
    }

    fun evaluateTurn(
        context: Context? = null,
        userText: String,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        acousticStress: Float = 0f,
        hurtScore: Float = 0f,
        sadnessLockActive: Boolean = false,
        dominantDrive: DominantInternalDrive = DominantInternalDrive.NONE,
        antiFixItMode: Boolean = false,
        wingmanShieldActive: Boolean = false,
        silentHoldActive: Boolean = SilentHoldMuteController.shouldBlockAudioUplink(),
        quietHoursActive: Boolean? = null,
        activeCall: Boolean = false,
        isPriorityP1ToP3Active: Boolean = false,
        allowTriggerThisTurn: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SelfCorrectionDecision {
        val resolvedQuietHours = quietHoursActive ?: context?.applicationContext?.let { appCtx ->
            runCatching {
                val hour = Instant.ofEpochMilli(nowMs).atZone(zoneId).hour
                UserConfigRepository.getInstance(appCtx).currentConfig.isWithinQuietHours(hour)
            }.getOrDefault(false)
        } ?: false

        val blockedReason = when {
            isPriorityP1ToP3Active -> "p1_p3_priority_lock"
            sadnessLockActive || dominantDrive == DominantInternalDrive.DEEP_EMPATHY -> "sadness_empathy_lock"
            antiFixItMode -> "anti_fix_it_empathy_lock"
            hurtScore > Layer6Thresholds.LAYER6_HURT_THRESHOLD -> "hurt_threshold_blocked"
            acousticStress >= Layer6Thresholds.LAYER6_ACOUSTIC_STRESS_THRESHOLD -> "acoustic_stress_blocked"
            wingmanShieldActive -> "wingman_shield_active"
            silentHoldActive -> "silent_hold_active"
            resolvedQuietHours -> "quiet_hours_active"
            activeCall -> "active_call_blocked"
            isTechnicalFactualOrMixedTurn(userText) -> "technical_or_factual_precision_lock"
            userText.trim().length < 4 -> "utterance_too_short"
            else -> ""
        }

        if (blockedReason.isNotEmpty()) {
            return SelfCorrectionDecision(
                allowed = false,
                triggered = false,
                blockedReason = blockedReason,
                observedRatePercent = currentWindowRatePercent()
            )
        }

        if (!allowTriggerThisTurn) {
            return SelfCorrectionDecision(
                allowed = true,
                triggered = false,
                blockedReason = "mutual_exclusion_suppressed",
                observedRatePercent = currentWindowRatePercent()
            )
        }

        synchronized(lock) {
            eligibleCasualTurnsSeen++
            val turnNum = eligibleCasualTurnsSeen
            val prevTurnFired = (recentCasualDecisions.lastOrNull() == true) ||
                AntiRepetitionLedger.wasSelfCorrectionPreviousTurn()
            val gapSinceLast = turnNum - lastTriggeredAtEligibleTurn
            val cadenceMatch = turnNum >= FIRST_TRIGGER_OFFSET &&
                ((turnNum - FIRST_TRIGGER_OFFSET) % CADENCE_INTERVAL_TURNS == 0)
            val recent40Triggers = recentCasualDecisions.takeLast(39).count { it }
            val under40TurnCap = recent40Triggers < MAX_40_TURN_TRIGGERS

            val shouldTrigger = cadenceMatch && !prevTurnFired && gapSinceLast >= 4 && under40TurnCap

            pushDecisionLocked(shouldTrigger)
            if (!shouldTrigger) {
                return SelfCorrectionDecision(
                    allowed = true,
                    triggered = false,
                    blockedReason = if (prevTurnFired) "anti_consecutive_guard" else "rarity_cadence_skip",
                    observedRatePercent = currentWindowRatePercentLocked()
                )
            }

            lastTriggeredAtEligibleTurn = turnNum
            val correctionType = if (MISREAD_SIGNAL_REGEX.containsMatchIn(userText) || (turnNum / CADENCE_INTERVAL_TURNS) % 3 == 2) {
                SelfCorrectionType.LIGHTHEARTED_MISREAD_REPAIR
            } else {
                SelfCorrectionType.PHRASING_REVISION
            }

            val pool = when (correctionType) {
                SelfCorrectionType.PHRASING_REVISION -> PHRASING_REVISIONS[language] ?: PHRASING_REVISIONS.getValue(AssistantLanguage.HINGLISH)
                SelfCorrectionType.LIGHTHEARTED_MISREAD_REPAIR -> MISREAD_REPAIRS[language] ?: MISREAD_REPAIRS.getValue(AssistantLanguage.HINGLISH)
            }
            val selectedRaw = pool.firstOrNull { !AntiRepetitionLedger.wasSelfCorrectionUsedRecently(it) }
                ?: pool[(turnNum / CADENCE_INTERVAL_TURNS) % pool.size]
            val selected = ZeroCreepinessSanitizer.sanitize(selectedRaw, fallbackIfUnsafe = pool.first())
            AntiRepetitionLedger.recordSelfCorrection(selected, context = context, language = language, nowMs = nowMs)

            val directiveRaw = when (correctionType) {
                SelfCorrectionType.PHRASING_REVISION ->
                    "Casual warmth allowed: optionally catch and rephrase your thought mid-sentence once (e.g., '$selected'). Keep it brief and natural."
                SelfCorrectionType.LIGHTHEARTED_MISREAD_REPAIR ->
                    "Casual warmth allowed: optionally repair a brief playful misread warmly (e.g., '$selected')."
            }
            val directive = ZeroCreepinessSanitizer.sanitize(directiveRaw)

            return SelfCorrectionDecision(
                allowed = true,
                triggered = true,
                correctionType = correctionType,
                samplePhrase = selected,
                directive = directive,
                blockedReason = "",
                observedRatePercent = currentWindowRatePercentLocked()
            )
        }
    }

    fun currentWindowRatePercent(): Float = synchronized(lock) {
        currentWindowRatePercentLocked()
    }

    private fun currentWindowRatePercentLocked(): Float {
        if (recentCasualDecisions.isEmpty()) return 0f
        return (recentCasualDecisions.count { it }.toFloat() / recentCasualDecisions.size.toFloat()) * 100f
    }

    private fun pushDecisionLocked(triggered: Boolean) {
        recentCasualDecisions.addLast(triggered)
        while (recentCasualDecisions.size > 40) {
            recentCasualDecisions.removeFirst()
        }
    }

    fun clearForTesting() {
        synchronized(lock) {
            eligibleCasualTurnsSeen = 0
            lastTriggeredAtEligibleTurn = -CADENCE_INTERVAL_TURNS
            recentCasualDecisions.clear()
        }
    }
}
