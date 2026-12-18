package com.jarvis.assistant.voice

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.AwayAutoReplyDelta
import com.jarvis.assistant.data.DailyLiveMemoryManager
import com.jarvis.assistant.data.GreetingSessionStateRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

interface GreetingClock {
    fun nowMs(): Long
    fun zoneId(): ZoneId
}

object SystemGreetingClock : GreetingClock {
    override fun nowMs(): Long = System.currentTimeMillis()
    override fun zoneId(): ZoneId = ZoneId.systemDefault()
}

enum class LocalTimeBand(val wireValue: String, val label: String) {
    EARLY_MORNING("early_morning", "early morning"),
    MORNING("morning", "morning"),
    AFTERNOON("afternoon", "afternoon"),
    EVENING("evening", "evening"),
    LATE_NIGHT("late_night", "late night");

    companion object {
        fun fromHourOfDay(hour24: Int): LocalTimeBand {
            val h = ((hour24 % 24) + 24) % 24
            return when (h) {
                in 4..6 -> EARLY_MORNING
                in 7..11 -> MORNING
                in 12..16 -> AFTERNOON
                in 17..20 -> EVENING
                else -> LATE_NIGHT
            }
        }
    }
}

enum class GreetingModality(val wireValue: String) {
    HOME("HOME"),
    CHAT("CHAT"),
    VOICE("VOICE"),
    CAMERA("CAMERA"),
    SCREEN("SCREEN")
}

enum class ReentryMode(val wireValue: String) {
    SILENT_NETWORK_RECOVERY("SILENT_NETWORK_RECOVERY"),
    INSTANT_TOGGLE_RESUME("INSTANT_TOGGLE_RESUME"),
    SHORT_BREAK_CONTINUATION("SHORT_BREAK_CONTINUATION"),
    SITUATIONAL_BRIEFING_RETURN("SITUATIONAL_BRIEFING_RETURN"),
    FRESH_DAY_OPENING("FRESH_DAY_OPENING"),
    INCOGNITO_START("INCOGNITO_START")
}

/**
 * Lightweight zero-permission ambient device signals fed into `[REENTRY_DIRECTIVE]`.
 */
data class AmbientDeviceSignals(
    val bluetoothAudioConnected: Boolean = false,
    val doNotDisturbActive: Boolean = false,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null
) {
    val isLowBatteryWarning: Boolean
        get() = batteryPercent != null && batteryPercent in 1..15 && isCharging == false

    fun toCompactDirectiveTag(): String {
        val parts = mutableListOf<String>()
        if (doNotDisturbActive) parts.add("DND=ON(ultra-brief)")
        if (bluetoothAudioConnected) parts.add("BT_AUDIO=CONNECTED(headphones)")
        if (isLowBatteryWarning && batteryPercent != null) {
            parts.add("BATTERY_LOW=${batteryPercent}%")
        } else if (isCharging == true && batteryPercent != null && batteryPercent <= 25) {
            parts.add("CHARGING=${batteryPercent}%")
        }
        return parts.joinToString(", ")
    }
}

data class GreetingDecision(
    val mode: ReentryMode,
    val shouldSpeakOpening: Boolean,
    val localTimeBand: LocalTimeBand,
    val localDayKey: String,
    val elapsedMs: Long,
    val ambientSignals: AmbientDeviceSignals,
    val reentryDirective: String
)

data class HomeBannerCopy(
    val headline: String,
    val subtitle: String,
    val timeBand: LocalTimeBand
)

/**
 * Segment-scoped concurrency guard guaranteeing:
 * 1. At most ONE opening greeting per live segment (zero double-fire on recomposition/reconnect).
 * 2. Immediate Direct-Intent Bypass if the user speaks or submits a prompt before the greeting plays.
 * 3. Spoken openings are written to `recent_openings` ONLY when completed without barge-in.
 */
class GreetingSegmentGuard {
    private val activeSegmentId = AtomicReference("")
    private val openingDispatched = AtomicBoolean(false)
    private val directIntentBypassed = AtomicBoolean(false)
    private val openingInFlight = AtomicBoolean(false)
    private val openingBargedIn = AtomicBoolean(false)

    fun beginSegment(segmentId: String) {
        activeSegmentId.set(segmentId)
        openingDispatched.set(false)
        directIntentBypassed.set(false)
        openingInFlight.set(false)
        openingBargedIn.set(false)
    }

    fun tryAcquireOpeningDispatch(segmentId: String): Boolean {
        if (segmentId.isNotBlank() && activeSegmentId.get() != segmentId) {
            beginSegment(segmentId)
        }
        if (directIntentBypassed.get()) return false
        val acquired = openingDispatched.compareAndSet(false, true)
        if (acquired) {
            openingInFlight.set(true)
            openingBargedIn.set(false)
        }
        return acquired
    }

    fun markDirectIntentBypass() {
        directIntentBypassed.set(true)
        if (openingInFlight.get()) {
            openingBargedIn.set(true)
        }
    }

    fun markBargeInInterrupt() {
        if (openingInFlight.get()) {
            openingBargedIn.set(true)
            openingInFlight.set(false)
        }
    }

    fun isDirectIntentBypassed(): Boolean = directIntentBypassed.get()

    fun isOpeningInFlight(): Boolean = openingInFlight.get()

    /**
     * Returns the cleaned opening text to persist in the 5-item `recent_openings` ring buffer
     * ONLY if the opening completed cleanly without user barge-in cancellation.
     */
    fun consumeCompletedOpeningForRingBuffer(openingText: String): String? {
        val wasInFlight = openingInFlight.getAndSet(false)
        if (!wasInFlight || openingBargedIn.get() || directIntentBypassed.get()) {
            return null
        }
        val clean = openingText.replace(Regex("\\s+"), " ").trim().take(160)
        return clean.takeIf { it.isNotEmpty() }
    }
}

/**
 * Unified 6-Tier Situational Greeting Engine for Home Hub, Chat, Live Voice, Camera Vision,
 * and Screen Share.
 *
 * Guarantees:
 * - Zero hardcoded robotic greetings or clichés ("Good to see you", "Jai Hind Sir",
 *   "kya madad kar sakta hoon", "How can I assist you?").
 * - Local device timezone via injectable `GreetingClock` (never UTC).
 * - Enriches `[REENTRY_DIRECTIVE]` with zero-permission ambient device signals (Bluetooth audio,
 *   Do Not Disturb, battery/charging) while staying strictly under the `< 2,600`-character combined
 *   memory + return context budget.
 * - Decouples Home UI banner copy from spoken Live openings so tab switches (`Home <-> Settings`)
 *   never trigger re-entry transitions.
 */
object SituationalGreetingEngine {

    const val SILENT_RECOVERY_THRESHOLD_MS = 8_000L
    const val INSTANT_TOGGLE_THRESHOLD_MS = 2L * 60L * 1000L
    const val SHORT_BREAK_THRESHOLD_MS = 30L * 60L * 1000L
    const val FRESH_OPENING_THRESHOLD_MS = 5L * 60L * 60L * 1000L
    const val MAX_COMBINED_CONTEXT_CHARS = 2_580

    private val DAY_KEY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    fun evaluate(
        persistedState: GreetingSessionStateRecord,
        modality: GreetingModality,
        language: AssistantLanguage,
        addressedUser: String,
        isIncognito: Boolean = false,
        isReconnectRecovery: Boolean = false,
        directIntentBypassed: Boolean = false,
        wasUnexpectedExit: Boolean = false,
        autoReplyDelta: AwayAutoReplyDelta = AwayAutoReplyDelta(),
        openLoops: List<String> = emptyList(),
        ambientSignals: AmbientDeviceSignals = AmbientDeviceSignals(),
        clock: GreetingClock = SystemGreetingClock
    ): GreetingDecision {
        val nowMs = clock.nowMs()
        val zonedNow = Instant.ofEpochMilli(nowMs).atZone(clock.zoneId())
        val timeBand = LocalTimeBand.fromHourOfDay(zonedNow.hour)
        val localDayKey = zonedNow.format(DAY_KEY_FORMATTER)

        val prevTs = persistedState.lastSessionEndTs
        val elapsedMs = if (prevTs > 0L) (nowMs - prevTs).coerceAtLeast(0L) else Long.MAX_VALUE
        val isSameLocalDay = persistedState.greetedDayKey.isNotBlank() &&
            persistedState.greetedDayKey == localDayKey
        val hasUrgentAutoReplies = autoReplyDelta.totalCount > 0

        val mode = when {
            isIncognito -> ReentryMode.INCOGNITO_START
            isReconnectRecovery -> ReentryMode.SILENT_NETWORK_RECOVERY
            prevTs > 0L && elapsedMs < SILENT_RECOVERY_THRESHOLD_MS ->
                ReentryMode.SILENT_NETWORK_RECOVERY
            prevTs == 0L || !isSameLocalDay || elapsedMs >= FRESH_OPENING_THRESHOLD_MS ->
                ReentryMode.FRESH_DAY_OPENING
            elapsedMs < INSTANT_TOGGLE_THRESHOLD_MS && !hasUrgentAutoReplies ->
                ReentryMode.INSTANT_TOGGLE_RESUME
            elapsedMs < SHORT_BREAK_THRESHOLD_MS && !hasUrgentAutoReplies ->
                ReentryMode.SHORT_BREAK_CONTINUATION
            else ->
                ReentryMode.SITUATIONAL_BRIEFING_RETURN
        }

        val shouldSpeak = !directIntentBypassed && mode != ReentryMode.SILENT_NETWORK_RECOVERY
        val isCleanDay0FirstMeeting = prevTs == 0L && !isIncognito &&
            (addressedUser.isBlank() ||
                addressedUser.trim().equals("Sir", ignoreCase = true) ||
                addressedUser.trim().equals("Dost", ignoreCase = true))
        val cleanUser = DailyLiveMemoryManager.sanitizeForPrompt(addressedUser, 44).ifBlank { "Dost" }
        val directive = buildReentryDirective(
            mode = mode,
            modality = modality,
            language = language,
            addressedUser = cleanUser,
            isCleanDay0FirstMeeting = isCleanDay0FirstMeeting,
            timeBand = timeBand,
            elapsedMs = elapsedMs,
            wasUnexpectedExit = wasUnexpectedExit,
            lastTopicHint = persistedState.lastTopicHint,
            recentOpenings = if (isIncognito) emptyList() else persistedState.recentOpenings,
            autoReplyDelta = if (isIncognito) AwayAutoReplyDelta() else autoReplyDelta,
            openLoops = if (isIncognito) emptyList() else openLoops,
            ambientSignals = ambientSignals,
            directIntentBypassed = directIntentBypassed
        )

        return GreetingDecision(
            mode = mode,
            shouldSpeakOpening = shouldSpeak,
            localTimeBand = timeBand,
            localDayKey = localDayKey,
            elapsedMs = if (elapsedMs == Long.MAX_VALUE) 0L else elapsedMs,
            ambientSignals = ambientSignals,
            reentryDirective = directive
        )
    }

    private fun buildReentryDirective(
        mode: ReentryMode,
        modality: GreetingModality,
        language: AssistantLanguage,
        addressedUser: String,
        isCleanDay0FirstMeeting: Boolean,
        timeBand: LocalTimeBand,
        elapsedMs: Long,
        wasUnexpectedExit: Boolean,
        lastTopicHint: String,
        recentOpenings: List<String>,
        autoReplyDelta: AwayAutoReplyDelta,
        openLoops: List<String>,
        ambientSignals: AmbientDeviceSignals,
        directIntentBypassed: Boolean
    ): String {
        val elapsedLabel = if (elapsedMs == Long.MAX_VALUE) "first_launch" else ReturnContextBuilder.formatDurationLabel(elapsedMs)
        val ambientTag = ambientSignals.toCompactDirectiveTag()
        val topicSnippet = DailyLiveMemoryManager.sanitizeForPrompt(
            openLoops.lastOrNull().orEmpty().ifBlank { lastTopicHint },
            80
        )

        if (directIntentBypassed) {
            return "[REENTRY_DIRECTIVE | mode=DIRECT_INTENT_BYPASS | lang=${language.wireValue}] " +
                "User already issued an immediate intent—skip ALL opening greetings and answer/execute directly for $addressedUser."
        }

        if (mode == ReentryMode.SILENT_NETWORK_RECOVERY) {
            return "[REENTRY_DIRECTIVE | mode=SILENT_NETWORK_RECOVERY | silent_resume=true | lang=${language.wireValue}] " +
                "Reconnected seamlessly (<8s or active segment) for $addressedUser. Do NOT greet or say welcome back; stay quiet until user speaks or continue naturally."
        }

        val tierRule = when (mode) {
            ReentryMode.INCOGNITO_START ->
                "Private Incognito session (${modality.wireValue}): zero memory reads/writes. Give 1 crisp private-mode ready line (max 10 words)."
            ReentryMode.INSTANT_TOGGLE_RESUME ->
                "Instant reopen ($elapsedLabel, same day): NO formal time-of-day greeting. 1 ultra-short ready line (3-6 words, e.g., right here / ready)."
            ReentryMode.SHORT_BREAK_CONTINUATION ->
                if (topicSnippet.isNotBlank()) {
                    "Short break ($elapsedLabel): skip formal greeting; 1 crisp continuation line referencing '$topicSnippet'."
                } else {
                    "Short break ($elapsedLabel): skip formal greeting; 1 relaxed natural check-in line (max 12 words)."
                }
            ReentryMode.SITUATIONAL_BRIEFING_RETURN -> {
                val deltaBits = mutableListOf<String>()
                if (autoReplyDelta.totalCount > 0) {
                    deltaBits.add("${autoReplyDelta.autoSentCount} auto-sent, ${autoReplyDelta.pendingDraftCount} pending draft(s)")
                }
                if (topicSnippet.isNotBlank()) deltaBits.add("open loop: $topicSnippet")
                if (wasUnexpectedExit) deltaBits.add("previous session dropped unexpectedly")
                val deltaSummary = deltaBits.joinToString("; ").ifBlank { "no urgent deltas" }
                "Return after $elapsedLabel (${timeBand.label}): 1-2 crisp sentences for $addressedUser covering only genuine deltas ($deltaSummary)."
            }
            ReentryMode.FRESH_DAY_OPENING -> {
                if (isCleanDay0FirstMeeting) {
                    "First-ever Day-0 meeting in ${language.displayLabel} (zero memories yet): give a warm, relaxed 1-2 sentence hello with an audible smile and casually ask what to call them. ZERO 'Sir', ZERO 'wait kar raha', ZERO 'kya plan hai', ZERO butler clichés."
                } else {
                    val loopNote = if (topicSnippet.isNotBlank()) " Optionally mention open item: $topicSnippet." else ""
                    "Fresh ${timeBand.label} opening for $addressedUser in ${language.displayLabel} (1-2 natural, warm, fresh sentences).$loopNote"
                }
            }
            ReentryMode.SILENT_NETWORK_RECOVERY -> ""
        }

        val ambientRule = buildString {
            if (ambientSignals.doNotDisturbActive || timeBand == LocalTimeBand.LATE_NIGHT) {
                append(" Keep opening ultra-brief and calm (DND/late night active).")
            }
            if (ambientSignals.bluetoothAudioConnected) {
                append(" Bluetooth headphones/audio active—speak naturally as in-ear companion.")
            }
            if (ambientSignals.isLowBatteryWarning && ambientSignals.batteryPercent != null) {
                append(" Briefly note battery is ${ambientSignals.batteryPercent}% (not charging).")
            }
        }

        val doNotRepeatLine = if (recentOpenings.isNotEmpty()) {
            val joined = recentOpenings.takeLast(5).joinToString(" | ") {
                DailyLiveMemoryManager.sanitizeForPrompt(it, 60)
            }
            "\n- DO_NOT_REPEAT recent openings: [$joined]"
        } else {
            ""
        }

        return buildString {
            append("[REENTRY_DIRECTIVE | mode=${mode.wireValue} | band=${timeBand.wireValue} | gap=$elapsedLabel | modality=${modality.wireValue} | lang=${language.wireValue}")
            if (ambientTag.isNotEmpty()) append(" | ambient=$ambientTag")
            append("]\n")
            append("- User: \"$addressedUser\" (he/him). Strictly follow active language lock (${language.displayLabel}).\n")
            append("- $tierRule$ambientRule\n")
            append("- NEVER use robotic or butler clichés (no \"Jai Hind Sir\", no \"Bas aapka hi wait kar raha tha Sir\", no \"aaj kya plan hai\", no \"loud and clear\", no \"kya madad kar sakta hoon\", no \"How can I assist you?\", no \"Good to see you\").")
            append(doNotRepeatLine)
        }.trim()
    }

    /**
     * Enforces the hard `< 2,600`-character combined budget across Daily Live Memory + Reentry Directive.
     */
    fun fitWithinCombinedBudget(
        dailyMemoryBlock: String,
        reentryDirective: String,
        maxCombinedChars: Int = MAX_COMBINED_CONTEXT_CHARS
    ): Pair<String, String> {
        val safeCap = maxCombinedChars.coerceAtMost(2_590)
        if (dailyMemoryBlock.length + reentryDirective.length <= safeCap) {
            return dailyMemoryBlock to reentryDirective
        }
        val directiveBudget = (safeCap / 3).coerceAtLeast(360)
        val trimmedDirective = if (reentryDirective.length > directiveBudget) {
            reentryDirective.take(directiveBudget - 1).trimEnd() + "…"
        } else {
            reentryDirective
        }
        val memoryBudget = (safeCap - trimmedDirective.length).coerceAtLeast(0)
        val trimmedMemory = if (dailyMemoryBlock.length > memoryBudget && memoryBudget > 16) {
            dailyMemoryBlock.take(memoryBudget - 1).trimEnd() + "…"
        } else if (memoryBudget <= 16) {
            ""
        } else {
            dailyMemoryBlock
        }
        return trimmedMemory to trimmedDirective
    }

    /**
     * Decoupled Home UI visual banner builder.
     * Pure computation based on local time band, language lock, ambient signals, and session status—
     * NEVER mutates `greeting_session_state` and NEVER triggers spoken re-entry transitions on tab switches.
     */
    fun buildHomeBanner(
        language: AssistantLanguage,
        displayUserName: String,
        isIncognito: Boolean = false,
        pendingAutoRepliesCount: Int = 0,
        openLoopHint: String = "",
        ambientSignals: AmbientDeviceSignals = AmbientDeviceSignals(),
        clock: GreetingClock = SystemGreetingClock
    ): HomeBannerCopy {
        val zonedNow = Instant.ofEpochMilli(clock.nowMs()).atZone(clock.zoneId())
        val band = LocalTimeBand.fromHourOfDay(zonedNow.hour)
        val name = displayUserName.trim().ifBlank { "Dost" }
        val cleanLoop = openLoopHint.trim().take(48)

        val headline = when (language) {
            AssistantLanguage.HINGLISH -> when {
                isIncognito -> "Incognito ready, $name"
                band == LocalTimeBand.EARLY_MORNING -> "Early start, $name"
                band == LocalTimeBand.MORNING -> "Subah ready, $name"
                band == LocalTimeBand.AFTERNOON -> "Afternoon focus, $name"
                band == LocalTimeBand.EVENING -> "Shaam ka flow, $name"
                else -> "Late night mode, $name"
            }

            AssistantLanguage.BENGLISH -> when {
                isIncognito -> "Incognito ready, $name"
                band == LocalTimeBand.EARLY_MORNING -> "Bhorer shuru, $name"
                band == LocalTimeBand.MORNING -> "Shokal ready, $name"
                band == LocalTimeBand.AFTERNOON -> "Dupur focus, $name"
                band == LocalTimeBand.EVENING -> "Shondhyar flow, $name"
                else -> "Raater mode, $name"
            }

            AssistantLanguage.ENGLISH -> when {
                isIncognito -> "Incognito mode, $name"
                band == LocalTimeBand.EARLY_MORNING -> "Early start, $name"
                band == LocalTimeBand.MORNING -> "Morning desk, $name"
                band == LocalTimeBand.AFTERNOON -> "Afternoon focus, $name"
                band == LocalTimeBand.EVENING -> "Evening workspace, $name"
                else -> "Quiet night mode, $name"
            }
        }

        val subtitle = when {
            isIncognito -> when (language) {
                AssistantLanguage.HINGLISH -> "Private session — memory save band hai"
                AssistantLanguage.BENGLISH -> "Private session — memory save bondho"
                AssistantLanguage.ENGLISH -> "Private session — memory writes paused"
            }

            pendingAutoRepliesCount > 0 -> when (language) {
                AssistantLanguage.HINGLISH -> "$pendingAutoRepliesCount auto-reply update review ke liye ready"
                AssistantLanguage.BENGLISH -> "$pendingAutoRepliesCount-ti auto-reply update ready ache"
                AssistantLanguage.ENGLISH -> "$pendingAutoRepliesCount auto-reply update(s) ready to review"
            }

            ambientSignals.doNotDisturbActive -> when (language) {
                AssistantLanguage.HINGLISH -> "DND active — short aur calm mode"
                AssistantLanguage.BENGLISH -> "DND active — shanto ebong brief mode"
                AssistantLanguage.ENGLISH -> "Do Not Disturb active — brief quiet mode"
            }

            cleanLoop.isNotEmpty() -> when (language) {
                AssistantLanguage.HINGLISH -> "Continue: $cleanLoop"
                AssistantLanguage.BENGLISH -> "Continue: $cleanLoop"
                AssistantLanguage.ENGLISH -> "Pick up: $cleanLoop"
            }

            ambientSignals.bluetoothAudioConnected -> when (language) {
                AssistantLanguage.HINGLISH -> "Headphones connected — Live voice ready"
                AssistantLanguage.BENGLISH -> "Headphones connected — Live voice ready"
                AssistantLanguage.ENGLISH -> "Headphones connected — Live voice ready"
            }

            else -> when (language) {
                AssistantLanguage.HINGLISH -> "Voice, Camera aur Chat sab ready"
                AssistantLanguage.BENGLISH -> "Voice, Camera ar Chat shob ready"
                AssistantLanguage.ENGLISH -> "Voice, Camera, and Chat standing by"
            }
        }

        return HomeBannerCopy(
            headline = headline,
            subtitle = subtitle,
            timeBand = band
        )
    }

    /**
     * Reads lightweight zero-permission ambient device signals:
     * - Bluetooth audio output active via `AudioManager.getDevices(GET_DEVICES_OUTPUTS)`
     * - Do Not Disturb active via `NotificationManager.currentInterruptionFilter`
     * - Battery level & charging state via sticky `ACTION_BATTERY_CHANGED`
     */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun readAmbientSignals(context: Context?): AmbientDeviceSignals {
        if (context == null) return AmbientDeviceSignals()
        val appCtx = context.applicationContext

        val btAudioConnected = runCatching {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return@runCatching false
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { device ->
                val t = device.type
                t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (t == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            t == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                            t == AudioDeviceInfo.TYPE_HEARING_AID))
            }
        }.getOrDefault(false)

        val dndActive = runCatching {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return@runCatching false
            val filter = nm.currentInterruptionFilter
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }.getOrDefault(false)

        val (batteryPct, isCharging) = runCatching {
            val statusIntent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) {
                ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            } else {
                val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            }
            val charging = if (status != -1) {
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
            } else null
            pct to charging
        }.getOrDefault(null to null)

        return AmbientDeviceSignals(
            bluetoothAudioConnected = btAudioConnected,
            doNotDisturbActive = dndActive,
            batteryPercent = batteryPct,
            isCharging = isCharging
        )
    }
}
