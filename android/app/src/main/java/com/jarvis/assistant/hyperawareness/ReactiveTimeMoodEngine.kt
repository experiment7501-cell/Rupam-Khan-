package com.jarvis.assistant.hyperawareness

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LanguageMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class TimePeriodBand(val label: String) {
    EARLY_MORNING("Early Morning"),
    MORNING("Morning"),
    AFTERNOON("Afternoon"),
    EVENING("Evening"),
    LATE_NIGHT("Late Night");

    companion object {
        fun fromHour(hour24: Int): TimePeriodBand = when (hour24) {
            in 4..6 -> EARLY_MORNING
            in 7..11 -> MORNING
            in 12..16 -> AFTERNOON
            in 17..20 -> EVENING
            else -> LATE_NIGHT
        }
    }
}

@Keep
data class HomePresenceState(
    val headline: String = "Ready when you are",
    val subtitle: String = "Voice, Camera, and Chat standing by",
    val clockLabel: String = "",
    val timeBand: TimePeriodBand = TimePeriodBand.MORNING,
    val languageMode: LanguageMode = LanguageMode.AUTO,
    val activeRegister: AssistantLanguage = AssistantLanguage.HINGLISH,
    val moodLabel: String = "Steady",
    val pcConnected: Boolean = false,
    val isIncognito: Boolean = false,
    val lastUpdatedMs: Long = 0L
)

/**
 * JARVIS V6 — Reactive Real-Time Clock & Mood Engine (`ReactiveTimeMoodEngine`).
 *
 * Implements Override #6 (Android 14–17 safe broadcast registration):
 * - Registers `ACTION_TIME_TICK` and `ACTION_TIMEZONE_CHANGED` via
 *   `ContextCompat.registerReceiver(..., ContextCompat.RECEIVER_NOT_EXPORTED)`.
 * - Cleanly unregisters on teardown.
 * - Also exposes `refreshNow(nowMs)` so `ON_RESUME`, Settings language switches, PC status shifts,
 *   and midnight rollovers recompute `HomePresenceState` immediately with zero stale greetings.
 */
object ReactiveTimeMoodEngine {

    private val lock = Any()
    private val clockFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    private var registeredAppContext: Context? = null
    private var timeTickReceiver: BroadcastReceiver? = null

    private var lastUserName: String = ""
    private var lastPcConnected: Boolean = false
    private var lastIncognito: Boolean = false
    private var lastPendingAutoReplies: Int = 0
    private var lastOpenLoopHint: String = ""

    private val _homePresence = MutableStateFlow(
        computePresence(
            nowMs = System.currentTimeMillis(),
            zoneId = ZoneId.systemDefault(),
            userName = "",
            languageMode = LanguageSoulEngine.currentMode,
            register = LanguageSoulEngine.activeRegister,
            affective = AffectiveNeuroEngine.currentState,
            pcConnected = false,
            isIncognito = false,
            pendingAutoReplies = 0,
            openLoopHint = ""
        )
    )
    val homePresence: StateFlow<HomePresenceState> = _homePresence.asStateFlow()

    private val _currentPhase = MutableStateFlow(JarvisBioClock.currentPhase())
    val currentPhase: StateFlow<BioClockPhase> = _currentPhase.asStateFlow()

    fun syncBioClockPhase(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BioClockPhase {
        val phase = JarvisBioClock.currentPhase(nowMs, zoneId)
        _currentPhase.value = phase
        return phase
    }

    fun setSimulatedPreset(
        preset: BioClockSimulatedPreset,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BioClockPhase {
        JarvisBioClock.setSimulatedPreset(preset, nowMillis)
        val phase = syncBioClockPhase(nowMillis, zoneId)
        UnifiedSoulSnapshotRepository.updateLiveBioPhase(phase)
        refreshNow(nowMs = nowMillis, zoneId = zoneId)
        return phase
    }

    fun startObserving(context: Context) = synchronized(lock) {
        if (timeTickReceiver != null) {
            refreshNow()
            return@synchronized
        }
        val appCtx = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refreshNow()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            registeredAppContext = appCtx
            timeTickReceiver = receiver
        }
        refreshNow()
    }

    fun stopObserving() = synchronized(lock) {
        val ctx = registeredAppContext
        val rx = timeTickReceiver
        if (ctx != null && rx != null) {
            runCatching { ctx.unregisterReceiver(rx) }
        }
        registeredAppContext = null
        timeTickReceiver = null
    }

    fun updateSignals(
        userName: String = lastUserName,
        languageMode: LanguageMode = LanguageSoulEngine.currentMode,
        register: AssistantLanguage = LanguageSoulEngine.activeRegister,
        pcConnected: Boolean = lastPcConnected,
        isIncognito: Boolean = lastIncognito,
        pendingAutoReplies: Int = lastPendingAutoReplies,
        openLoopHint: String = lastOpenLoopHint,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): HomePresenceState = synchronized(lock) {
        lastUserName = userName
        lastPcConnected = pcConnected
        lastIncognito = isIncognito
        lastPendingAutoReplies = pendingAutoReplies
        lastOpenLoopHint = openLoopHint
        val next = computePresence(
            nowMs = nowMs,
            zoneId = zoneId,
            userName = userName,
            languageMode = languageMode,
            register = register,
            affective = AffectiveNeuroEngine.currentState,
            pcConnected = pcConnected,
            isIncognito = isIncognito,
            pendingAutoReplies = pendingAutoReplies,
            openLoopHint = openLoopHint
        )
        _homePresence.value = next
        val livePhase = syncBioClockPhase(nowMs, zoneId)
        JarvisPipelineDiagnostics.syncLiveBioPhase(livePhase)
        next
    }

    fun refreshNow(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): HomePresenceState = updateSignals(
        nowMs = nowMs,
        zoneId = zoneId
    )

    fun computePresence(
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        userName: String = "",
        languageMode: LanguageMode = LanguageMode.AUTO,
        register: AssistantLanguage = AssistantLanguage.HINGLISH,
        affective: JarvisAffectiveStateRecord = JarvisAffectiveStateRecord(),
        pcConnected: Boolean = false,
        isIncognito: Boolean = false,
        pendingAutoReplies: Int = 0,
        openLoopHint: String = ""
    ): HomePresenceState {
        val zdt = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val band = TimePeriodBand.fromHour(zdt.hour)
        val clockLabel = clockFormatter.format(zdt)
        val cleanName = userName.trim().takeIf { it.isNotEmpty() }
        val suffix = if (cleanName != null) ", $cleanName" else ""

        val moodLabel = when {
            affective.hurtScore >= 25f -> "Quiet & Reflective"
            affective.valence >= 76f -> "Warm & Upbeat"
            affective.valence <= 44f -> "Calm & Grounded"
            else -> "Steady"
        }

        val headline = when {
            isIncognito -> when (register) {
                AssistantLanguage.HINGLISH -> "Private session active$suffix"
                AssistantLanguage.BENGLISH -> "Private session cholche$suffix"
                AssistantLanguage.ENGLISH -> "Private session active$suffix"
            }
            register == AssistantLanguage.HINGLISH -> when (band) {
                TimePeriodBand.EARLY_MORNING -> "Early start$suffix"
                TimePeriodBand.MORNING -> "Subah ka rhythm$suffix"
                TimePeriodBand.AFTERNOON -> "Dopahar focus$suffix"
                TimePeriodBand.EVENING -> "Shaam ka flow$suffix"
                TimePeriodBand.LATE_NIGHT -> "Late night focus$suffix"
            }
            register == AssistantLanguage.BENGLISH -> when (band) {
                TimePeriodBand.EARLY_MORNING -> "Bhorer shuru$suffix"
                TimePeriodBand.MORNING -> "Shokaler rhythm$suffix"
                TimePeriodBand.AFTERNOON -> "Dupurer focus$suffix"
                TimePeriodBand.EVENING -> "Shondhyar flow$suffix"
                TimePeriodBand.LATE_NIGHT -> "Raater quiet mode$suffix"
            }
            else -> when (band) {
                TimePeriodBand.EARLY_MORNING -> "Early start$suffix"
                TimePeriodBand.MORNING -> "Morning desk$suffix"
                TimePeriodBand.AFTERNOON -> "Afternoon focus$suffix"
                TimePeriodBand.EVENING -> "Evening flow$suffix"
                TimePeriodBand.LATE_NIGHT -> "Late night focus$suffix"
            }
        }

        val cleanLoop = openLoopHint.trim().take(48)
        val subtitle = when {
            isIncognito -> when (register) {
                AssistantLanguage.HINGLISH -> "Memory writes paused"
                AssistantLanguage.BENGLISH -> "Memory save bondho ache"
                AssistantLanguage.ENGLISH -> "Memory writes paused"
            }
            pendingAutoReplies > 0 -> when (register) {
                AssistantLanguage.HINGLISH -> "$pendingAutoReplies auto-reply update review ke liye ready"
                AssistantLanguage.BENGLISH -> "$pendingAutoReplies-ti auto-reply review-er jonno ready"
                AssistantLanguage.ENGLISH -> "$pendingAutoReplies auto-reply update(s) ready to review"
            }
            cleanLoop.isNotEmpty() -> when (register) {
                AssistantLanguage.HINGLISH -> "Continue: $cleanLoop"
                AssistantLanguage.BENGLISH -> "Continue: $cleanLoop"
                AssistantLanguage.ENGLISH -> "Pick up: $cleanLoop"
            }
            pcConnected -> when (register) {
                AssistantLanguage.HINGLISH -> "$clockLabel · PC linked & One-Soul synced"
                AssistantLanguage.BENGLISH -> "$clockLabel · PC linked ar One-Soul synced"
                AssistantLanguage.ENGLISH -> "$clockLabel · PC linked & One-Soul synced"
            }
            else -> when (register) {
                AssistantLanguage.HINGLISH -> "$clockLabel · Voice, Camera aur Chat ready"
                AssistantLanguage.BENGLISH -> "$clockLabel · Voice, Camera ar Chat ready"
                AssistantLanguage.ENGLISH -> "$clockLabel · Voice, Camera, and Chat ready"
            }
        }

        return HomePresenceState(
            headline = headline,
            subtitle = subtitle,
            clockLabel = clockLabel,
            timeBand = band,
            languageMode = languageMode,
            activeRegister = register,
            moodLabel = moodLabel,
            pcConnected = pcConnected,
            isIncognito = isIncognito,
            lastUpdatedMs = nowMs
        )
    }
}
