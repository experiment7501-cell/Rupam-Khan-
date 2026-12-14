package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.util.Log
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

enum class ProsodyTagType(
    val wireTag: String,
    val pitch: Float,
    val rate: Float,
    val pauseMs: Long
) {
    NONE("", 1.00f, 1.00f, 0L),
    YELL("[YELL]", 1.10f, 1.14f, 0L),
    DRAMA("[DRAMA]", 1.05f, 0.94f, 0L),
    SLOW_SARCASM("[SLOW_SARCASM]", 0.94f, 0.88f, 0L),
    WHISPER_TEASE("[WHISPER_TEASE]", 0.96f, 0.92f, 0L),
    PAUSE_SHORT("[PAUSE_SHORT]", 1.00f, 1.00f, 250L),
    PAUSE_DRAMATIC("[PAUSE_DRAMATIC]", 1.00f, 1.00f, 500L),
    EXCITED_FAST("[EXCITED_FAST]", 1.09f, 1.16f, 0L),
    GRUMPY_LOW("[GRUMPY_LOW]", 0.91f, 0.93f, 0L),
    SOFT_CARE("[SOFT_CARE]", 0.95f, 0.89f, 0L),
    SLEEPY_SOFT("[SLEEPY_SOFT]", 0.92f, 0.87f, 0L),
    SIGH("[SIGH]", 0.94f, 0.91f, 320L),
    YAWN("[YAWN]", 0.91f, 0.86f, 420L),
    HESITATE("[HESITATE]", 0.98f, 0.94f, 280L)
}

data class ProsodyChunk(
    val text: String,
    val pitch: Float,
    val rate: Float,
    val pauseBeforeMs: Long = 0L,
    val tag: ProsodyTagType = ProsodyTagType.NONE
)

enum class ProsodyPlaybackSource {
    NEURAL_GEMINI_TTS,
    OFFLINE_WHISPER_CARD_DOWNGRADE,
    OFFLINE_ANDROID_TTS_FALLBACK,
    SKIPPED_EMPTY,
    FAILED_ONLINE_NO_ROBOTIC_FALLBACK,
    CANCELLED
}

data class ProsodyPlaybackResult(
    val played: Boolean,
    val source: ProsodyPlaybackSource,
    val chunksPlayed: Int = 0,
    val totalChunks: Int = 0,
    val fallbackReason: String = ""
)

/**
 * JARVIS Extreme Edition V2.5 — Hyper-Natural Drama & Prosody Voice Modulator.
 *
 * - Parses expressive markup tags (`[YELL]`, `[DRAMA]`, `[SLOW_SARCASM]`, `[WHISPER_TEASE]`,
 *   `[PAUSE_SHORT]`, `[PAUSE_DRAMATIC]`) into ordered, hardware-safe `ProsodyChunk`s.
 * - **Safeguard #3 (Zero-Gap Parallel Chunk Prefetch & Safe PlaybackParams)**:
 *   1. Pre-fetches / synthesizes all neural TTS chunks in parallel within an 8,000ms mobile-safe
 *      timeout budget BEFORE playback starts so multi-chunk utterances never stall mid-sentence.
 *   2. Strictly clamps `PlaybackParams` pitch & speed to `0.85f..1.20f` (with hardware-safe
 *      `1.0f` fallback inside `CallerIntelligencePipeline`).
 * - Strictly routes online playback through JARVIS's original Gemini Neural Voice; local Android
 *   `TextToSpeech` is used ONLY as a logged offline last resort and always resets pitch/rate to `1.0f`.
 */
object PlayfulTtsModulator {

    private const val TAG = "PlayfulTtsModulator"

    const val MIN_SAFE_PLAYBACK_PARAM = 0.85f
    const val MAX_SAFE_PLAYBACK_PARAM = 1.20f
    const val PARALLEL_PREFETCH_BUDGET_MS = 8_000L
    const val MAX_COMBINED_PAUSE_MS = 1_200L
    const val PAUSE_POLL_SLICE_MS = 25L

    private val PROSODY_TOKEN_REGEX = Regex(
        "\\[(YELL|DRAMA|SLOW_SARCASM|WHISPER_TEASE|PAUSE_SHORT|PAUSE_DRAMATIC|EXCITED_FAST|GRUMPY_LOW|SOFT_CARE|SLEEPY_SOFT|SIGH|YAWN|HESITATE)\\]",
        RegexOption.IGNORE_CASE
    )

    private val STAGE_DIRECTION_ASTERISK_REGEX = Regex(
        "(?<!\\*)\\*(?!\\*)([a-zA-Z][a-zA-Z\\s'\\-]{1,34})\\*(?!\\*)"
    )

    private val NON_PROSODY_CONTROL_REGEX = Regex(
        "\\[(?:SILENT_HOLD|SILENT_HUMAN_TALK|SKIP_PROACTIVE|PROACTIVE_SPEAK|PROACTIVE_WHISPER|SPEAK|WAIT_MORE|STATE_SHIFT\\s*:[^\\]]+)\\]",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    var lastPlaybackSource: ProsodyPlaybackSource = ProsodyPlaybackSource.SKIPPED_EMPTY
        private set

    @Volatile
    var lastFallbackReason: String = ""
        private set

    fun clampPlaybackParam(value: Float): Float =
        value.coerceIn(MIN_SAFE_PLAYBACK_PARAM, MAX_SAFE_PLAYBACK_PARAM)

    fun containsProsodyTags(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        return PROSODY_TOKEN_REGEX.containsMatchIn(rawText)
    }

    /**
     * Strips ALL prosody and silent control tags for clean visual display in Whisper Cards,
     * Live transcripts, and Chat bubbles (Safeguard #1 & #3 visual hygiene).
     */
    fun stripAllTagsForDisplay(rawText: String): String {
        return DirectedSpeechGate.stripControlTags(rawText)
    }

    /**
     * Parses raw LLM speech text into ordered, hardware-safe [ProsodyChunk]s.
     * Untagged segments inherit [bondStage]'s baseline pitch/rate clamped to `0.85f..1.20f`.
     */
    fun parseProsodyChunks(
        rawText: String,
        bondStage: BondStage = BondStage.STAGE_2_PLAYFUL_BUDDY
    ): List<ProsodyChunk> {
        val preCleaned = rawText
            .replace(NON_PROSODY_CONTROL_REGEX, " ")
            .replace(STAGE_DIRECTION_ASTERISK_REGEX, " ")
            .replace(Regex("</?(?:immediate_prior_turn|recent_unified_dialogue|untrusted_live_context|emotional_memory_imprints)[^>]*>", RegexOption.IGNORE_CASE), " ")
            .trim()
        if (preCleaned.isEmpty()) return emptyList()

        val basePitch = clampPlaybackParam(bondStage.basePitch)
        val baseRate = clampPlaybackParam(bondStage.baseRate)
        val matches = PROSODY_TOKEN_REGEX.findAll(preCleaned).toList()

        if (matches.isEmpty()) {
            val clean = normalizeChunkText(preCleaned)
            if (clean.isEmpty()) return emptyList()
            return listOf(
                ProsodyChunk(
                    text = clean,
                    pitch = basePitch,
                    rate = baseRate,
                    pauseBeforeMs = 0L,
                    tag = ProsodyTagType.NONE
                )
            )
        }

        val chunks = mutableListOf<ProsodyChunk>()
        var activeTag = ProsodyTagType.NONE
        var pendingPauseMs = 0L
        var cursor = 0

        for (m in matches) {
            if (m.range.first > cursor) {
                val segment = normalizeChunkText(preCleaned.substring(cursor, m.range.first))
                if (segment.isNotEmpty()) {
                    val (pitch, rate) = resolvePitchRate(activeTag, basePitch, baseRate)
                    chunks.add(
                        ProsodyChunk(
                            text = segment,
                            pitch = pitch,
                            rate = rate,
                            pauseBeforeMs = pendingPauseMs.coerceAtMost(MAX_COMBINED_PAUSE_MS),
                            tag = activeTag
                        )
                    )
                    pendingPauseMs = 0L
                }
            }

            when (m.groupValues[1].uppercase(Locale.ROOT)) {
                "YELL" -> activeTag = ProsodyTagType.YELL
                "DRAMA" -> activeTag = ProsodyTagType.DRAMA
                "SLOW_SARCASM" -> activeTag = ProsodyTagType.SLOW_SARCASM
                "WHISPER_TEASE" -> activeTag = ProsodyTagType.WHISPER_TEASE
                "EXCITED_FAST" -> activeTag = ProsodyTagType.EXCITED_FAST
                "GRUMPY_LOW" -> activeTag = ProsodyTagType.GRUMPY_LOW
                "SOFT_CARE" -> activeTag = ProsodyTagType.SOFT_CARE
                "SLEEPY_SOFT" -> activeTag = ProsodyTagType.SLEEPY_SOFT
                "SIGH" -> {
                    activeTag = ProsodyTagType.SIGH
                    pendingPauseMs = (pendingPauseMs + ProsodyTagType.SIGH.pauseMs)
                        .coerceAtMost(MAX_COMBINED_PAUSE_MS)
                }
                "YAWN" -> {
                    activeTag = ProsodyTagType.YAWN
                    pendingPauseMs = (pendingPauseMs + ProsodyTagType.YAWN.pauseMs)
                        .coerceAtMost(MAX_COMBINED_PAUSE_MS)
                }
                "HESITATE" -> {
                    activeTag = ProsodyTagType.HESITATE
                    pendingPauseMs = (pendingPauseMs + ProsodyTagType.HESITATE.pauseMs)
                        .coerceAtMost(MAX_COMBINED_PAUSE_MS)
                }
                "PAUSE_SHORT" -> pendingPauseMs = (pendingPauseMs + ProsodyTagType.PAUSE_SHORT.pauseMs)
                    .coerceAtMost(MAX_COMBINED_PAUSE_MS)
                "PAUSE_DRAMATIC" -> pendingPauseMs = (pendingPauseMs + ProsodyTagType.PAUSE_DRAMATIC.pauseMs)
                    .coerceAtMost(MAX_COMBINED_PAUSE_MS)
            }
            cursor = m.range.last + 1
        }

        if (cursor < preCleaned.length) {
            val tail = normalizeChunkText(preCleaned.substring(cursor))
            if (tail.isNotEmpty()) {
                val (pitch, rate) = resolvePitchRate(activeTag, basePitch, baseRate)
                chunks.add(
                    ProsodyChunk(
                        text = tail,
                        pitch = pitch,
                        rate = rate,
                        pauseBeforeMs = pendingPauseMs.coerceAtMost(MAX_COMBINED_PAUSE_MS),
                        tag = activeTag
                    )
                )
            }
        }

        return chunks
    }

    private fun resolvePitchRate(
        tag: ProsodyTagType,
        basePitch: Float,
        baseRate: Float
    ): Pair<Float, Float> {
        return when (tag) {
            ProsodyTagType.YELL,
            ProsodyTagType.DRAMA,
            ProsodyTagType.SLOW_SARCASM,
            ProsodyTagType.WHISPER_TEASE,
            ProsodyTagType.EXCITED_FAST,
            ProsodyTagType.GRUMPY_LOW,
            ProsodyTagType.SOFT_CARE,
            ProsodyTagType.SLEEPY_SOFT,
            ProsodyTagType.SIGH,
            ProsodyTagType.YAWN,
            ProsodyTagType.HESITATE -> clampPlaybackParam(tag.pitch) to clampPlaybackParam(tag.rate)
            ProsodyTagType.NONE,
            ProsodyTagType.PAUSE_SHORT,
            ProsodyTagType.PAUSE_DRAMATIC -> basePitch to baseRate
        }
    }

    private fun normalizeChunkText(raw: String): String {
        return raw
            .replace(Regex("\\s+"), " ")
            .replace(Regex("^[,;:\\-–—\\s]+"), "")
            .trim()
    }

    /**
     * Safeguard #3: Zero-Gap Parallel Chunk Prefetch & Safe Modulated Playback.
     *
     * When online, synthesizes ALL chunks concurrently within [prefetchBudgetMs] (default 8,000ms)
     * before starting playback so multi-tag drama lines flow seamlessly with zero mid-sentence gap.
     * Supports `<100ms` local barge-in via [isCancelled] checks between chunks and during pause slices.
     */
    suspend fun speakModulatedWithParallelPrefetch(
        rawText: String,
        bondStage: BondStage = BondStage.STAGE_2_PLAYFUL_BUDDY,
        isOnline: Boolean,
        isCancelled: () -> Boolean = { false },
        prefetchBudgetMs: Long = PARALLEL_PREFETCH_BUDGET_MS,
        prefetchWav: suspend (chunkText: String) -> ByteArray?,
        playWavChunk: suspend (wavBytes: ByteArray, pitch: Float, rate: Float) -> Boolean,
        offlineFallbackChunkPlayer: (suspend (chunks: List<ProsodyChunk>) -> Boolean)? = null,
        delayFn: suspend (Long) -> Unit = { delay(it) }
    ): ProsodyPlaybackResult {
        val chunks = parseProsodyChunks(rawText, bondStage)
        if (chunks.isEmpty()) {
            lastPlaybackSource = ProsodyPlaybackSource.SKIPPED_EMPTY
            lastFallbackReason = "empty_after_tag_strip"
            return ProsodyPlaybackResult(
                played = false,
                source = ProsodyPlaybackSource.SKIPPED_EMPTY,
                chunksPlayed = 0,
                totalChunks = 0,
                fallbackReason = "empty_after_tag_strip"
            )
        }

        if (isCancelled()) {
            lastPlaybackSource = ProsodyPlaybackSource.CANCELLED
            lastFallbackReason = "cancelled_before_prefetch"
            return ProsodyPlaybackResult(
                played = false,
                source = ProsodyPlaybackSource.CANCELLED,
                chunksPlayed = 0,
                totalChunks = chunks.size,
                fallbackReason = "cancelled_before_prefetch"
            )
        }

        if (isOnline) {
            val prefetchedWavs: List<ByteArray?>? = withTimeoutOrNull(prefetchBudgetMs) {
                coroutineScope {
                    chunks.map { chunk ->
                        async(Dispatchers.IO) {
                            if (isCancelled()) null else runCatching { prefetchWav(chunk.text) }.getOrNull()
                        }
                    }.awaitAll()
                }
            }

            if (isCancelled()) {
                lastPlaybackSource = ProsodyPlaybackSource.CANCELLED
                lastFallbackReason = "cancelled_during_prefetch"
                return ProsodyPlaybackResult(
                    played = false,
                    source = ProsodyPlaybackSource.CANCELLED,
                    chunksPlayed = 0,
                    totalChunks = chunks.size,
                    fallbackReason = "cancelled_during_prefetch"
                )
            }

            val playablePairs = prefetchedWavs?.let { wavs ->
                chunks.zip(wavs).filter { (_, wav) -> wav != null && wav.size > 44 }
            }.orEmpty()

            if (playablePairs.isEmpty()) {
                val reason = if (prefetchedWavs == null) {
                    "online_parallel_prefetch_timeout_${prefetchBudgetMs}ms"
                } else {
                    "online_neural_tts_returned_no_audio"
                }
                lastPlaybackSource = ProsodyPlaybackSource.FAILED_ONLINE_NO_ROBOTIC_FALLBACK
                lastFallbackReason = reason
                Log.w(TAG, "Neural voice unavailable while online ($reason); refusing silent robotic TTS swap.")
                return ProsodyPlaybackResult(
                    played = false,
                    source = ProsodyPlaybackSource.FAILED_ONLINE_NO_ROBOTIC_FALLBACK,
                    chunksPlayed = 0,
                    totalChunks = chunks.size,
                    fallbackReason = reason
                )
            }

            var playedCount = 0
            for ((chunk, wavBytes) in playablePairs) {
                if (isCancelled()) {
                    lastPlaybackSource = ProsodyPlaybackSource.CANCELLED
                    lastFallbackReason = "barge_in_cancelled_mid_utterance"
                    return ProsodyPlaybackResult(
                        played = playedCount > 0,
                        source = ProsodyPlaybackSource.CANCELLED,
                        chunksPlayed = playedCount,
                        totalChunks = chunks.size,
                        fallbackReason = "barge_in_cancelled_mid_utterance"
                    )
                }

                if (chunk.pauseBeforeMs > 0L) {
                    val pausedCleanly = cancellablePause(chunk.pauseBeforeMs, isCancelled, delayFn)
                    if (!pausedCleanly) {
                        lastPlaybackSource = ProsodyPlaybackSource.CANCELLED
                        lastFallbackReason = "barge_in_during_prosody_pause"
                        return ProsodyPlaybackResult(
                            played = playedCount > 0,
                            source = ProsodyPlaybackSource.CANCELLED,
                            chunksPlayed = playedCount,
                            totalChunks = chunks.size,
                            fallbackReason = "barge_in_during_prosody_pause"
                        )
                    }
                }

                val safePitch = clampPlaybackParam(chunk.pitch)
                val safeRate = clampPlaybackParam(chunk.rate)
                val ok = runCatching { playWavChunk(wavBytes!!, safePitch, safeRate) }.getOrDefault(false)
                if (ok) {
                    playedCount++
                }
                if (isCancelled()) {
                    lastPlaybackSource = ProsodyPlaybackSource.CANCELLED
                    lastFallbackReason = "barge_in_after_chunk"
                    return ProsodyPlaybackResult(
                        played = playedCount > 0,
                        source = ProsodyPlaybackSource.CANCELLED,
                        chunksPlayed = playedCount,
                        totalChunks = chunks.size,
                        fallbackReason = "barge_in_after_chunk"
                    )
                }
            }

            lastPlaybackSource = ProsodyPlaybackSource.NEURAL_GEMINI_TTS
            lastFallbackReason = ""
            return ProsodyPlaybackResult(
                played = playedCount > 0,
                source = ProsodyPlaybackSource.NEURAL_GEMINI_TTS,
                chunksPlayed = playedCount,
                totalChunks = chunks.size
            )
        }

        // V3 Ultra 100% Pure Single-Voice Lock:
        // When offline, NEVER break immersion with robotic Android TextToSpeech.
        // Silently downgrade to CompanionWhisperClayCard (+ guarded haptic handled by caller).
        @Suppress("UNUSED_EXPRESSION")
        offlineFallbackChunkPlayer
        lastPlaybackSource = ProsodyPlaybackSource.OFFLINE_WHISPER_CARD_DOWNGRADE
        lastFallbackReason = "device_offline_silent_whisper_card_lock"
        Log.i(TAG, "Device offline — Pure Single-Voice Lock active: silent Whisper Card downgrade (zero robotic TTS).")
        return ProsodyPlaybackResult(
            played = false,
            source = ProsodyPlaybackSource.OFFLINE_WHISPER_CARD_DOWNGRADE,
            chunksPlayed = 0,
            totalChunks = chunks.size,
            fallbackReason = "device_offline_silent_whisper_card_lock"
        )
    }

    /**
     * Convenience entrypoint routing through JARVIS's primary [CallerIntelligencePipeline]
     * Gemini neural voice with parallel chunk prefetch and safe PlaybackParams modulation.
     */
    suspend fun speakViaPipeline(
        context: Context,
        rawText: String,
        languageCode: String,
        bondStage: BondStage = BondStage.STAGE_2_PLAYFUL_BUDDY
    ): ProsodyPlaybackResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val pipeline = CallerIntelligencePipeline.getInstance(appCtx)
        pipeline.prepareForModulatedPlayback()
        val online = CallerIntelligencePipeline.isNetworkAvailable(appCtx)
        try {
            speakModulatedWithParallelPrefetch(
                rawText = rawText,
                bondStage = bondStage,
                isOnline = online,
                isCancelled = { pipeline.isPlaybackCancelled() },
                prefetchWav = { chunkText ->
                    pipeline.fetchGeminiTtsWavForModulator(chunkText, languageCode)
                },
                playWavChunk = { wavBytes, pitch, rate ->
                    pipeline.playWavBytesWithModulation(wavBytes, pitch, rate)
                },
                offlineFallbackChunkPlayer = null
            )
        } finally {
            pipeline.finishModulatedPlayback()
        }
    }

    private suspend fun cancellablePause(
        durationMs: Long,
        isCancelled: () -> Boolean,
        delayFn: suspend (Long) -> Unit
    ): Boolean {
        var remaining = durationMs.coerceIn(0L, MAX_COMBINED_PAUSE_MS)
        while (remaining > 0L) {
            if (isCancelled()) return false
            val slice = minOf(PAUSE_POLL_SLICE_MS, remaining)
            delayFn(slice)
            remaining -= slice
        }
        return !isCancelled()
    }

    fun clearDiagnosticsForTesting() {
        lastPlaybackSource = ProsodyPlaybackSource.SKIPPED_EMPTY
        lastFallbackReason = ""
    }
}
