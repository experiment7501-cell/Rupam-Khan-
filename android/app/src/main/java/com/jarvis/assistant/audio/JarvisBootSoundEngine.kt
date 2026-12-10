package com.jarvis.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Offline Procedural Studio PCM Audio Synthesis Engine for J.A.R.V.I.S.
 *
 * Faithful 1:1 native Android DSP port of the original "Tactile Clay & Quartz"
 * acoustic signature (zero external MP3/WAV dependencies, zero network calls,
 * click-free cosine envelopes, off-main-thread synthesis & safe AudioTrack cleanup):
 *
 * - Beat 1 (0.03s – 1.52s): Tactile wooden mallet thock (124Hz -> 58Hz pitch drop,
 *   310Hz LP) + warm C2 (65.41Hz) sine & C3 (130.81Hz) triangle acoustic bass bloom
 *   through a dynamically sweeping low-pass filter (95Hz -> 260Hz -> 110Hz).
 * - Beat 2 (0.18s – 1.84s): Warm detuned Cmaj9 felt-Rhodes harmonic bed
 *   (G3 196.00Hz -3.5c, D4 293.66Hz +3.5c, E4 329.63Hz -2.5c, B4 493.88Hz +3.0c)
 *   through a sweeping low-pass filter (680Hz -> 1650Hz -> 820Hz).
 * - Beat 3 (0.82s – 1.99s): Crystalline ascending rosewood marimba / quartz bell
 *   chime (C5 523.25Hz -> G5 783.99Hz -> D6 1174.66Hz + whisper G6 1567.98Hz shimmer)
 *   with natural 1:2:4 bar partials + damped cross-coupled stereo room reflections
 *   (88ms L / 142ms R, 340Hz–2600Hz) and a transparent soft-knee -9dB studio limiter.
 */
object JarvisBootSoundEngine {

    private const val SAMPLE_RATE = 44_100
    private const val TWO_PI = 2.0 * PI

    private val audioScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    private val cachedLaunchIntroPcm: ShortArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        synthesizeLaunchIntroStereoPcm()
    }

    private val cachedWakeChimePcm: ShortArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        synthesizeWakeChimeStereoPcm()
    }

    private val cachedTimerAlarmPcm: ShortArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        synthesizeTimerAlarmStereoPcm()
    }

    /**
     * Warm up the cached PCM buffer on a background worker thread so t = 0ms playback is instantaneous.
     */
    fun preloadAsync() {
        audioScope.launch {
            runCatching { cachedLaunchIntroPcm }
        }
    }

    /**
     * Plays the 2.20s Tactile Clay & Quartz cold-launch signature on Dispatchers.Default.
     * Plays over USAGE_MEDIA whenever media volume is audible (even if phone ringer is on Vibrate).
     */
    fun playLaunchIntroSignature(context: Context) {
        if (!shouldPlaySonification(context)) return
        stopActivePlayback()

        activeJob = audioScope.launch {
            runCatching {
                val pcm = cachedLaunchIntroPcm
                if (!isActive) return@runCatching
                playStereoPcmBlocking(pcm)
            }
        }
    }

    /**
     * Crisp rising dual-harmonic wake-phrase acknowledgement chime (D5 -> A5 -> E6 shimmer).
     */
    fun playWakeChime(context: Context) {
        if (!shouldPlaySonification(context)) return
        audioScope.launch {
            runCatching {
                playStereoPcmBlocking(cachedWakeChimePcm)
            }
        }
    }

    /**
     * Pleasant 3-pulse ascending chime (G5 -> C6) for timer/alarm alerts.
     */
    fun playTimerAlarmChime(context: Context) {
        if (!shouldPlaySonification(context)) return
        audioScope.launch {
            runCatching {
                playStereoPcmBlocking(cachedTimerAlarmPcm)
            }
        }
    }

    fun stopActivePlayback() {
        activeJob?.cancel()
        activeJob = null
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    private fun shouldPlaySonification(context: Context): Boolean {
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return true
            // Intro and app chimes play over STREAM_MUSIC (USAGE_MEDIA).
            // Never block media sound just because the phone's call ringer is on Vibrate/Silent!
            val musicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val systemVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            val notificationVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            musicVol > 0 || systemVol > 0 || notificationVol > 0
        }.getOrDefault(true)
    }

    private fun playStereoPcmBlocking(pcm: ShortArray) {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        val streamBufBytes = max(minBuf * 2, 16_384)
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(streamBufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return
        }

        activeTrack = track
        try {
            runCatching { track.setVolume(1.0f) }
            track.play()

            val chunkShorts = 4096
            var offset = 0
            while (offset < pcm.size && activeTrack === track) {
                val toWrite = min(chunkShorts, pcm.size - offset)
                val written = track.write(pcm, offset, toWrite)
                if (written <= 0) break
                offset += written
            }

            // Allow hardware buffer tail (~180ms) to finish draining before stopping track
            val drainEndAt = System.currentTimeMillis() + 200L
            while (System.currentTimeMillis() < drainEndAt && activeTrack === track) {
                Thread.sleep(20L)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            // Safe no-op on headless/emulator devices lacking audio hardware
        } finally {
            if (activeTrack === track) {
                activeTrack = null
            }
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    /**
     * Synthesizes the complete 2.20-second stereo Tactile Clay & Quartz launch signature.
     * Pure deterministic floating-point DSP -> zero allocations inside inner loop.
     */
    internal fun synthesizeLaunchIntroStereoPcm(): ShortArray {
        val durationSec = 2.20
        val totalFrames = (SAMPLE_RATE * durationSec).toInt()
        val left = DoubleArray(totalFrames)
        val right = DoubleArray(totalFrames)

        // Room reflection send bus (fed by Beat 3 crystalline marimba/quartz notes)
        val roomSendL = DoubleArray(totalFrames)
        val roomSendR = DoubleArray(totalFrames)

        // ---------------------------------------------------------------------
        // BEAT 1A: Tactile Clay Wooden Mallet Thock (0.03s – 0.23s)
        // Pitch drop 124Hz -> 58Hz, 310Hz 1-pole LP, 14ms attack -> 0.32 peak
        // ---------------------------------------------------------------------
        run {
            val startIdx = (0.03 * SAMPLE_RATE).toInt()
            val endIdx = min(totalFrames, (0.23 * SAMPLE_RATE).toInt())
            var phase = 0.0
            var lpState = 0.0
            val lpAlpha = onePoleLowPassAlpha(310.0)
            for (i in startIdx until endIdx) {
                val t = (i - startIdx) / SAMPLE_RATE.toDouble()
                val freq = if (t < 0.085) {
                    expInterp(124.0, 58.0, t / 0.085)
                } else {
                    58.0
                }
                phase += TWO_PI * freq / SAMPLE_RATE
                val env = when {
                    t < 0.014 -> raisedCosine(t / 0.014) * 0.32
                    t < 0.18 -> expInterp(0.32, 0.0001, (t - 0.014) / 0.166)
                    else -> 0.0
                }
                val raw = sin(phase) * env
                lpState += lpAlpha * (raw - lpState)
                left[i] += lpState
                right[i] += lpState
            }
        }

        // ---------------------------------------------------------------------
        // BEAT 1B: Warm C2 (65.41Hz) + C3 (130.81Hz) Acoustic Sub Bloom (0.05s – 1.52s)
        // Sweeping LP filter: 95Hz -> 260Hz (@0.58s) -> 110Hz (@1.45s)
        // ---------------------------------------------------------------------
        run {
            val startIdx = (0.05 * SAMPLE_RATE).toInt()
            val endIdx = min(totalFrames, (1.52 * SAMPLE_RATE).toInt())
            var phaseC2 = 0.0
            var phaseC3 = 0.0
            var lp1 = 0.0
            var lp2 = 0.0
            for (i in startIdx until endIdx) {
                val absT = i / SAMPLE_RATE.toDouble()
                val tC2 = absT - 0.05
                val tC3 = absT - 0.06

                phaseC2 += TWO_PI * 65.41 / SAMPLE_RATE
                val envC2 = when {
                    tC2 < 0.19 -> raisedCosine(tC2 / 0.19) * 0.34
                    tC2 < 0.60 -> linearInterp(0.34, 0.30, (tC2 - 0.19) / 0.41)
                    tC2 < 1.43 -> expInterp(0.30, 0.0001, (tC2 - 0.60) / 0.83)
                    else -> 0.0
                }
                var sample = sin(phaseC2) * envC2

                if (tC3 >= 0.0 && tC3 < 1.36) {
                    phaseC3 += TWO_PI * 130.81 / SAMPLE_RATE
                    val envC3 = when {
                        tC3 < 0.22 -> raisedCosine(tC3 / 0.22) * 0.18
                        else -> expInterp(0.18, 0.0001, (tC3 - 0.22) / 1.14)
                    }
                    sample += triangleWave(phaseC3) * envC3
                }

                val cutoff = when {
                    absT < 0.58 -> expInterp(95.0, 260.0, ((absT - 0.05) / 0.53).coerceIn(0.0, 1.0))
                    absT < 1.45 -> expInterp(260.0, 110.0, ((absT - 0.58) / 0.87).coerceIn(0.0, 1.0))
                    else -> 110.0
                }
                val alpha = onePoleLowPassAlpha(cutoff)
                lp1 += alpha * (sample - lp1)
                lp2 += alpha * (lp1 - lp2)
                left[i] += lp2
                right[i] += lp2
            }
        }

        // ---------------------------------------------------------------------
        // BEAT 2: Warm Felt-Rhodes Cmaj9 Harmonic Bed (0.18s – 1.84s)
        // G3 (-3.5c), D4 (+3.5c), E4 (-2.5c), B4 (+3.0c) + sweeping LP (680->1650->820Hz)
        // ---------------------------------------------------------------------
        run {
            data class ChordVoice(val freq: Double, val peak: Double, val panL: Double, val panR: Double)
            val voices = arrayOf(
                ChordVoice(detuneFreq(196.00, -3.5), 0.072, 0.56, 0.44), // G3
                ChordVoice(detuneFreq(293.66, 3.5), 0.064, 0.44, 0.56),  // D4 (maj9)
                ChordVoice(detuneFreq(329.63, -2.5), 0.062, 0.54, 0.46), // E4 (maj3)
                ChordVoice(detuneFreq(493.88, 3.0), 0.048, 0.46, 0.54)   // B4 (maj7)
            )
            val phases = DoubleArray(voices.size)
            val startIdx = (0.18 * SAMPLE_RATE).toInt()
            val endIdx = min(totalFrames, (1.84 * SAMPLE_RATE).toInt())
            var lpL = 0.0
            var lpR = 0.0
            for (i in startIdx until endIdx) {
                val absT = i / SAMPLE_RATE.toDouble()
                val t = absT - 0.18
                val envShape = when {
                    t < 0.44 -> raisedCosine(t / 0.44)
                    t < 0.87 -> linearInterp(1.0, 0.88, (t - 0.44) / 0.43)
                    t < 1.62 -> expInterp(0.88, 0.0001, (t - 0.87) / 0.75)
                    else -> 0.0
                }
                var sumL = 0.0
                var sumR = 0.0
                for (v in voices.indices) {
                    phases[v] += TWO_PI * voices[v].freq / SAMPLE_RATE
                    val s = sin(phases[v]) * voices[v].peak * envShape
                    sumL += s * voices[v].panL * 2.0
                    sumR += s * voices[v].panR * 2.0
                }
                val cutoff = when {
                    absT < 0.92 -> expInterp(680.0, 1650.0, ((absT - 0.18) / 0.74).coerceIn(0.0, 1.0))
                    absT < 1.76 -> expInterp(1650.0, 820.0, ((absT - 0.92) / 0.84).coerceIn(0.0, 1.0))
                    else -> 820.0
                }
                val alpha = onePoleLowPassAlpha(cutoff)
                lpL += alpha * (sumL - lpL)
                lpR += alpha * (sumR - lpR)
                left[i] += lpL
                right[i] += lpR
            }
        }

        // ---------------------------------------------------------------------
        // BEAT 3: Crystalline Bell-Marimba / Quartz Harmonic Lock-In (0.82s -> 1.99s)
        // Warm C5 (523.25Hz) -> G5 (783.99Hz) -> D6 (1174.66Hz) + whisper G6 (1567.98Hz)
        // Natural 1:2:4 rosewood marimba / tuned quartz bar harmonic partials
        // ---------------------------------------------------------------------
        fun addQuartzMarimbaNote(
            freq: Double,
            offsetSec: Double,
            decaySec: Double,
            peakGain: Double,
            panOffset: Double // -0.15..+0.15 subtle stereo staging
        ) {
            val startIdx = (offsetSec * SAMPLE_RATE).toInt()
            val endIdx = min(totalFrames, ((offsetSec + decaySec + 0.03) * SAMPLE_RATE).toInt())
            val gainL = 1.0 - panOffset
            val gainR = 1.0 + panOffset
            val omega1 = TWO_PI * freq / SAMPLE_RATE
            val omega2 = omega1 * 2.0
            val omega4 = omega1 * 4.0

            for (i in startIdx until endIdx) {
                val t = (i - startIdx) / SAMPLE_RATE.toDouble()

                // Fundamental pure warm sine (fast 9ms attack, two-stage natural decay)
                val fundEnv = when {
                    t < 0.009 -> raisedCosine(t / 0.009) * peakGain
                    t < 0.14 -> expInterp(peakGain, peakGain * 0.36, (t - 0.009) / 0.131)
                    t < decaySec -> expInterp(peakGain * 0.36, 0.0001, (t - 0.14) / max(0.05, decaySec - 0.14))
                    else -> 0.0
                }
                val fund = sin(omega1 * (i - startIdx)) * fundEnv

                // Soft 2nd harmonic warmth (bell/marimba shimmer)
                val octDecay = decaySec * 0.48
                val octEnv = when {
                    t < 0.008 -> raisedCosine(t / 0.008) * (peakGain * 0.20)
                    t < octDecay -> expInterp(peakGain * 0.20, 0.0001, (t - 0.008) / max(0.02, octDecay - 0.008))
                    else -> 0.0
                }
                val octave = sin(omega2 * (i - startIdx)) * octEnv

                // Crisp 4th harmonic partial (classic rosewood marimba / quartz mallet bar overtone)
                val overEnv = when {
                    t < 0.004 -> raisedCosine(t / 0.004) * (peakGain * 0.22)
                    t < 0.085 -> expInterp(peakGain * 0.22, 0.0001, (t - 0.004) / 0.081)
                    else -> 0.0
                }
                val overtone = sin(omega4 * (i - startIdx)) * overEnv

                val dry = fund + octave + overtone
                left[i] += dry * gainL
                right[i] += dry * gainR

                // Send fundamental -> Room A (L) and octave shimmer -> Room B (R)
                roomSendL[i] += fund
                roomSendR[i] += octave + fund * 0.45
            }
        }

        // Warm crystalline ascending C5 -> G5 bell-marimba + open-fifth D6/G6 quartz resolution
        addQuartzMarimbaNote(freq = 523.25, offsetSec = 0.82, decaySec = 0.86, peakGain = 0.165, panOffset = -0.10) // C5
        addQuartzMarimbaNote(freq = 783.99, offsetSec = 0.92, decaySec = 0.96, peakGain = 0.180, panOffset = 0.08)  // G5
        addQuartzMarimbaNote(freq = 1174.66, offsetSec = 1.03, decaySec = 0.98, peakGain = 0.115, panOffset = -0.05) // D6
        addQuartzMarimbaNote(freq = 1567.98, offsetSec = 1.11, decaySec = 0.85, peakGain = 0.058, panOffset = 0.12) // G6 whisper

        // ---------------------------------------------------------------------
        // Cross-Coupled Damped Stereo Room Reflections (88ms L / 142ms R, 340–2600Hz)
        // ---------------------------------------------------------------------
        val delaySamplesA = (0.088 * SAMPLE_RATE).toInt()
        val delaySamplesB = (0.142 * SAMPLE_RATE).toInt()
        val bufA = DoubleArray(delaySamplesA)
        val bufB = DoubleArray(delaySamplesB)
        var idxA = 0
        var idxB = 0
        var dampLpL = 0.0
        var dampLpR = 0.0
        var hpPrevInL = 0.0
        var hpPrevOutL = 0.0
        var hpPrevInR = 0.0
        var hpPrevOutR = 0.0
        val roomLpAlpha = onePoleLowPassAlpha(2600.0)
        val roomHpR = exp(-TWO_PI * 340.0 / SAMPLE_RATE)

        for (i in 0 until totalFrames) {
            val outA = bufA[idxA]
            val outB = bufB[idxB]

            bufA[idxA] = roomSendL[i] + outB * 0.20
            bufB[idxB] = roomSendR[i] + outA * 0.22

            idxA = (idxA + 1) % delaySamplesA
            idxB = (idxB + 1) % delaySamplesB

            dampLpL += roomLpAlpha * (outA - dampLpL)
            dampLpR += roomLpAlpha * (outB - dampLpR)

            val hpL = roomHpR * (hpPrevOutL + dampLpL - hpPrevInL)
            hpPrevInL = dampLpL
            hpPrevOutL = hpL

            val hpR = roomHpR * (hpPrevOutR + dampLpR - hpPrevInR)
            hpPrevInR = dampLpR
            hpPrevOutR = hpR

            left[i] += hpL * 0.20
            right[i] += hpR * 0.20
        }

        // ---------------------------------------------------------------------
        // Master Envelope (35ms attack, smooth 480ms tail) + Transparent Soft-Knee Limiter
        // Headroom balanced to ~44% normalized flagship level (never harsh or clipping)
        // ---------------------------------------------------------------------
        val pcm = ShortArray(totalFrames * 2)
        val masterGainScale = 0.68 // Refined flagship headroom (~42% RMS, transparent soft peak limit)
        for (i in 0 until totalFrames) {
            val t = i / SAMPLE_RATE.toDouble()
            val masterEnv = when {
                t < 0.035 -> raisedCosine(t / 0.035) * 0.84
                t < 1.68 -> 0.84
                t < 2.16 -> 0.84 * (1.0 - raisedCosine((t - 1.68) / 0.48))
                else -> 0.0
            }
            val lLimited = softLimit(left[i] * masterEnv * masterGainScale)
            val rLimited = softLimit(right[i] * masterEnv * masterGainScale)
            pcm[i * 2] = (lLimited * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            pcm[i * 2 + 1] = (rLimited * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return pcm
    }

    internal fun synthesizeWakeChimeStereoPcm(): ShortArray {
        val totalFrames = (SAMPLE_RATE * 0.36).toInt()
        val mono = DoubleArray(totalFrames)

        fun addTone(freq: Double, startSec: Double, durationSec: Double, peak: Double) {
            val startIdx = (startSec * SAMPLE_RATE).toInt()
            val endIdx = min(totalFrames, ((startSec + durationSec) * SAMPLE_RATE).toInt())
            var phase = 0.0
            for (i in startIdx until endIdx) {
                val t = (i - startIdx) / SAMPLE_RATE.toDouble()
                val f = expInterp(freq, freq * 1.06, t / durationSec)
                phase += TWO_PI * f / SAMPLE_RATE
                val env = if (t < 0.025) {
                    raisedCosine(t / 0.025) * peak
                } else {
                    expInterp(peak, 0.0001, (t - 0.025) / max(0.01, durationSec - 0.025))
                }
                mono[i] += sin(phase) * env
            }
        }

        addTone(587.33, 0.0, 0.16, 0.14)    // D5
        addTone(880.00, 0.075, 0.22, 0.16)  // A5
        addTone(1318.50, 0.12, 0.18, 0.07)  // E6 shimmer

        val pcm = ShortArray(totalFrames * 2)
        for (i in 0 until totalFrames) {
            val s = (softLimit(mono[i] * 1.25) * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            pcm[i * 2] = s
            pcm[i * 2 + 1] = s
        }
        return pcm
    }

    internal fun synthesizeTimerAlarmStereoPcm(): ShortArray {
        val totalFrames = (SAMPLE_RATE * 0.86).toInt()
        val mono = DoubleArray(totalFrames)
        for (pulse in 0 until 3) {
            val startSec = pulse * 0.28
            val startIdx = (startSec * SAMPLE_RATE).toInt()
            val endIdx = min(totalFrames, ((startSec + 0.25) * SAMPLE_RATE).toInt())
            var phase = 0.0
            for (i in startIdx until endIdx) {
                val t = (i - startIdx) / SAMPLE_RATE.toDouble()
                val freq = if (t < 0.10) 784.0 else 1046.5 // G5 -> C6
                phase += TWO_PI * freq / SAMPLE_RATE
                val env = if (t < 0.02) {
                    raisedCosine(t / 0.02) * 0.18
                } else {
                    expInterp(0.18, 0.0001, (t - 0.02) / 0.23)
                }
                mono[i] += triangleWave(phase) * env
            }
        }
        val pcm = ShortArray(totalFrames * 2)
        for (i in 0 until totalFrames) {
            val s = (softLimit(mono[i] * 1.15) * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            pcm[i * 2] = s
            pcm[i * 2 + 1] = s
        }
        return pcm
    }

    private fun raisedCosine(u: Double): Double {
        val c = u.coerceIn(0.0, 1.0)
        return 0.5 * (1.0 - cos(PI * c))
    }

    private fun linearInterp(a: Double, b: Double, u: Double): Double {
        val c = u.coerceIn(0.0, 1.0)
        return a + (b - a) * c
    }

    private fun expInterp(a: Double, b: Double, u: Double): Double {
        val c = u.coerceIn(0.0, 1.0)
        val safeA = max(1e-5, a)
        val safeB = max(1e-5, b)
        return safeA * exp(ln(safeB / safeA) * c)
    }

    private fun detuneFreq(freq: Double, cents: Double): Double {
        return freq * 2.0.pow(cents / 1200.0)
    }

    private fun onePoleLowPassAlpha(cutoffHz: Double): Double {
        val rc = 1.0 / (TWO_PI * max(20.0, cutoffHz))
        val dt = 1.0 / SAMPLE_RATE
        return dt / (rc + dt)
    }

    private fun triangleWave(phase: Double): Double {
        val norm = ((phase / TWO_PI) % 1.0 + 1.0) % 1.0
        return when {
            norm < 0.25 -> norm * 4.0
            norm < 0.75 -> 2.0 - norm * 4.0
            else -> norm * 4.0 - 4.0
        }
    }

    private fun softLimit(x: Double): Double {
        // Transparent -9dB soft-knee studio limiter preserving warm dynamics
        val threshold = 0.55
        val absX = kotlin.math.abs(x)
        if (absX <= threshold) return x
        val sign = if (x >= 0.0) 1.0 else -1.0
        val excess = (absX - threshold) / (1.0 - threshold)
        return sign * (threshold + (1.0 - threshold) * tanh(excess * 0.85))
    }
}
