package com.jarvis.assistant.hyperawareness

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

enum class PsycheSessionMode(val wireValue: String) {
    STANDBY("STANDBY"),
    LIVE_VOICE("LIVE_VOICE"),
    TEXT_CHAT("TEXT_CHAT")
}

data class RealTimePsycheState(
    val mode: PsycheSessionMode = PsycheSessionMode.STANDBY,
    val isPulseLoopRunning: Boolean = false,
    val valenceNorm: Float = 0.20f,     // [-1.0, +1.0] mapped smoothly from elastic Valence
    val arousalNorm: Float = 0.02f,     // [-1.0, +1.0] mapped smoothly from elastic Arousal
    val dominanceNorm: Float = 0.08f,   // [-1.0, +1.0] relational agency/groundedness
    val warmthOffsetNorm: Float = 0.0f, // Subtle OU drift + organic unevenness
    val energyOffsetNorm: Float = 0.0f,
    val organicUnevenness: Float = 0.0f,
    val bioClockPhase: BioClockPhase = BioClockPhase.SHARP_DAY,
    val sadnessLockActive: Boolean = false,
    val lastTickAtMs: Long = 0L,
    val activeTickCount: Long = 0L,
    val lazyReconcileCount: Long = 0L
)

/**
 * JARVIS V7 Wave 3 — Battery-Safe `RealTimePsychePulse` & Ornstein-Uhlenbeck Drift Engine.
 *
 * Strictly enforces:
 * 1. **Active-Session-Only 1 Hz Ticker**: Starts a lightweight in-memory 1 Hz loop ONLY while
 *    an active `LIVE_VOICE` or `TEXT_CHAT` session is open (`startActiveSession`).
 * 2. **ZERO Background / Standby Loops**: When stopped/idle/backgrounded (`stopToStandby`), ZERO
 *    coroutines or timers run (`isPulseLoopRunning == false`, zero wakeup/battery cost). Lazy
 *    timestamp delta computation (`reconcileLazyElapsed`) reconciles exact elapsed decay on demand.
 * 3. **Bounded Ornstein-Uhlenbeck Drift + Organic Unevenness**: Uses injectable `clockMs` and
 *    `random` for 100% deterministic CI verification without `Thread.sleep`.
 * 4. **Fluid Baseline Setup**: Never freezes JARVIS's live mood at session setup.
 */
object RealTimePsychePulse {

    const val ACTIVE_PULSE_INTERVAL_MS = 1_000L
    private const val OU_THETA = 0.14f
    private const val OU_SIGMA = 0.032f
    private const val MAX_OU_OFFSET = 0.18f

    private val lock = Any()
    private val defaultScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var randomProvider: Random = Random.Default

    private var activePulseJob: Job? = null

    private val _stateFlow = MutableStateFlow(RealTimePsycheState())
    val stateFlow: StateFlow<RealTimePsycheState> = _stateFlow.asStateFlow()

    val currentState: RealTimePsycheState
        get() = _stateFlow.value

    /**
     * Neutral, emotionally fluid setup baseline so Gemini Live `setup` NEVER freezes mood.
     */
    fun buildFluidSessionSetupBaseline(
        bioPhase: BioClockPhase,
        bondStageNumber: Int
    ): String {
        val stageTone = when (bondStageNumber.coerceIn(1, 5)) {
            1 -> "easygoing, attentive, warm new-friend openness"
            2 -> "relaxed buddy ease and light natural warmth"
            else -> "close, perceptually alive best-friend fluidity"
        }
        return "Begin grounded, attentive, and emotionally fluid (${bioPhase.displayLabel}; $stageTone). " +
            "Let each live turn naturally shift your warmth, stillness, and tempo rather than locking into one static mood."
    }

    /**
     * Starts an active foreground session pulse (`1 Hz` in-memory tick). Never runs in STANDBY.
     */
    fun startActiveSession(
        mode: PsycheSessionMode,
        initialAffective: JarvisAffectiveStateRecord = JarvisAffectiveStateRecord(),
        clockMs: () -> Long = { System.currentTimeMillis() },
        random: Random = Random.Default,
        scope: CoroutineScope = defaultScope,
        launchTicker: Boolean = true
    ): RealTimePsycheState {
        require(mode != PsycheSessionMode.STANDBY) { "STANDBY must never launch active 1 Hz ticker" }
        synchronized(lock) {
            clockMsProvider = clockMs
            randomProvider = random
            activePulseJob?.cancel()
            val now = clockMsProvider()
            val bioPhase = JarvisBioClock.currentPhase(now)
            val vNorm = neuroToUnit(initialAffective.valence)
            val aNorm = neuroToUnit(initialAffective.arousal)
            val dNorm = if (initialAffective.hurtScore >= 25f) -0.18f else 0.08f
            val started = RealTimePsycheState(
                mode = mode,
                isPulseLoopRunning = launchTicker,
                valenceNorm = vNorm,
                arousalNorm = aNorm,
                dominanceNorm = dNorm,
                warmthOffsetNorm = 0f,
                energyOffsetNorm = 0f,
                organicUnevenness = 0f,
                bioClockPhase = bioPhase,
                sadnessLockActive = initialAffective.dominantDrive == DominantInternalDrive.DEEP_EMPATHY,
                lastTickAtMs = now,
                activeTickCount = 0L,
                lazyReconcileCount = _stateFlow.value.lazyReconcileCount
            )
            _stateFlow.value = started

            if (launchTicker) {
                activePulseJob = scope.launch {
                    while (isActive) {
                        delay(ACTIVE_PULSE_INTERVAL_MS)
                        if (_stateFlow.value.mode == PsycheSessionMode.STANDBY) break
                        stepTickLockedIfActive(clockMsProvider())
                    }
                }
            } else {
                activePulseJob = null
            }
            return started
        }
    }

    /**
     * Immediately stops all coroutines/timers and transitions to zero-battery STANDBY mode.
     */
    fun stopToStandby(nowMs: Long = clockMsProvider()): RealTimePsycheState = synchronized(lock) {
        activePulseJob?.cancel()
        activePulseJob = null
        val updated = _stateFlow.value.copy(
            mode = PsycheSessionMode.STANDBY,
            isPulseLoopRunning = false,
            lastTickAtMs = nowMs
        )
        _stateFlow.value = updated
        updated
    }

    /**
     * Deterministic manual tick (1 second or `elapsedMs` in active mode) for live updates and CI tests.
     * In STANDBY mode, performs lazy reconciliation without touching `activeTickCount`.
     */
    fun stepActivePulse(nowMs: Long = clockMsProvider()): RealTimePsycheState = synchronized(lock) {
        if (_stateFlow.value.mode == PsycheSessionMode.STANDBY) {
            return reconcileLazyElapsedLocked(nowMs)
        }
        return stepTickLockedIfActive(nowMs)
    }

    /**
     * Battery-safe lazy computation used during STANDBY / background gaps: zero loops, pure timestamp math.
     */
    fun reconcileLazyElapsed(nowMs: Long = clockMsProvider()): RealTimePsycheState = synchronized(lock) {
        reconcileLazyElapsedLocked(nowMs)
    }

    /**
     * Synchronizes live psyche state when an utterance / neuro turn completes.
     */
    fun onTurnAffectiveUpdate(
        affectiveState: JarvisAffectiveStateRecord,
        sadnessLockActive: Boolean,
        targetValenceNorm: Float? = null,
        targetArousalNorm: Float? = null,
        targetDominanceNorm: Float? = null,
        nowMs: Long = clockMsProvider()
    ): RealTimePsycheState = synchronized(lock) {
        val bioPhase = JarvisBioClock.currentPhase(nowMs)
        val cur = _stateFlow.value
        val vTarget = (targetValenceNorm ?: neuroToUnit(affectiveState.valence)).coerceIn(-1.0f, 1.0f)
        val aTarget = (targetArousalNorm ?: neuroToUnit(affectiveState.arousal)).coerceIn(-1.0f, 1.0f)
        val dTarget = (targetDominanceNorm ?: if (sadnessLockActive) -0.15f else 0.08f).coerceIn(-1.0f, 1.0f)
        val updated = cur.copy(
            valenceNorm = vTarget,
            arousalNorm = aTarget,
            dominanceNorm = dTarget,
            bioClockPhase = bioPhase,
            sadnessLockActive = sadnessLockActive,
            lastTickAtMs = nowMs
        )
        _stateFlow.value = updated
        updated
    }

    fun neuroToUnit(score0To100: Float): Float {
        return ((score0To100.coerceIn(0f, 100f) - 50f) / 50f).coerceIn(-1f, 1f)
    }

    fun unitToNeuro(unitMinus1ToPlus1: Float): Float {
        return ((unitMinus1ToPlus1.coerceIn(-1f, 1f) * 50f) + 50f).coerceIn(0f, 100f)
    }

    fun computeBioPhaseEquilibrium(bioPhase: BioClockPhase): Pair<Float, Float> {
        return when (bioPhase) {
            BioClockPhase.COZY_MORNING -> 62f to 49f
            BioClockPhase.SHARP_DAY -> 60f to 51f
            BioClockPhase.HIGH_ENERGY_EVENING -> 64f to 54f
            BioClockPhase.LATE_NIGHT_SOFT -> 59f to 46f
        }
    }

    private fun stepTickLockedIfActive(nowMs: Long): RealTimePsycheState {
        val cur = _stateFlow.value
        if (cur.mode == PsycheSessionMode.STANDBY) return cur
        val dtSec = ((nowMs - cur.lastTickAtMs).coerceIn(100L, 10_000L)) / 1000.0f
        val bioPhase = JarvisBioClock.currentPhase(nowMs)
        val (eqV, eqA) = computeBioPhaseEquilibrium(bioPhase)
        val eqVNorm = neuroToUnit(eqV)
        val eqANorm = neuroToUnit(eqA)

        // When Sadness Empathy Lock is active, freeze upbeat drift & hold steady grounded empathy
        val nextV: Float
        val nextA: Float
        val nextWarmthOffset: Float
        val nextEnergyOffset: Float
        val nextUnevenness: Float

        if (cur.sadnessLockActive) {
            nextV = cur.valenceNorm.coerceIn(-0.85f, -0.55f)
            nextA = cur.arousalNorm.coerceIn(-0.70f, -0.45f)
            nextWarmthOffset = 0f
            nextEnergyOffset = 0f
            nextUnevenness = 0f
        } else {
            val z1 = sampleGaussian(randomProvider)
            val z2 = sampleGaussian(randomProvider)
            val sqrtDt = sqrt(dtSec)
            nextWarmthOffset = (cur.warmthOffsetNorm - OU_THETA * cur.warmthOffsetNorm * dtSec + OU_SIGMA * sqrtDt * z1)
                .coerceIn(-MAX_OU_OFFSET, MAX_OU_OFFSET)
            nextEnergyOffset = (cur.energyOffsetNorm - OU_THETA * cur.energyOffsetNorm * dtSec + OU_SIGMA * sqrtDt * z2)
                .coerceIn(-MAX_OU_OFFSET, MAX_OU_OFFSET)

            // Mean-reversion of live trajectory smoothly toward BioPhase equilibrium + balanced OU fluctuation
            nextV = (cur.valenceNorm + (eqVNorm - cur.valenceNorm) * (0.04f * dtSec) + nextWarmthOffset * 0.08f)
                .coerceIn(-1f, 1f)
            nextA = (cur.arousalNorm + (eqANorm - cur.arousalNorm) * (0.05f * dtSec) + nextEnergyOffset * 0.08f)
                .coerceIn(-1f, 1f)
            nextUnevenness = ((nextWarmthOffset * 0.6f + nextEnergyOffset * 0.4f) / MAX_OU_OFFSET)
                .coerceIn(-1f, 1f)
        }

        val nextState = cur.copy(
            valenceNorm = nextV,
            arousalNorm = nextA,
            warmthOffsetNorm = nextWarmthOffset,
            energyOffsetNorm = nextEnergyOffset,
            organicUnevenness = nextUnevenness,
            bioClockPhase = bioPhase,
            lastTickAtMs = nowMs,
            activeTickCount = cur.activeTickCount + 1L
        )
        _stateFlow.value = nextState
        return nextState
    }

    private fun reconcileLazyElapsedLocked(nowMs: Long): RealTimePsycheState {
        val cur = _stateFlow.value
        val elapsedMs = (nowMs - cur.lastTickAtMs).coerceAtLeast(0L)
        if (cur.lastTickAtMs <= 0L || elapsedMs == 0L) {
            return cur
        }
        val bioPhase = JarvisBioClock.currentPhase(nowMs)
        val (eqV, eqA) = computeBioPhaseEquilibrium(bioPhase)
        val eqVNorm = neuroToUnit(eqV)
        val eqANorm = neuroToUnit(eqA)
        val elapsedMinutes = elapsedMs / 60_000.0f
        val pull = (1.0f - kotlin.math.exp((-0.08f * elapsedMinutes).toDouble()).toFloat()).coerceIn(0f, 1f)

        val reconciled = cur.copy(
            valenceNorm = (cur.valenceNorm + (eqVNorm - cur.valenceNorm) * pull).coerceIn(-1f, 1f),
            arousalNorm = (cur.arousalNorm + (eqANorm - cur.arousalNorm) * pull).coerceIn(-1f, 1f),
            warmthOffsetNorm = (cur.warmthOffsetNorm * (1f - pull)).coerceIn(-MAX_OU_OFFSET, MAX_OU_OFFSET),
            energyOffsetNorm = (cur.energyOffsetNorm * (1f - pull)).coerceIn(-MAX_OU_OFFSET, MAX_OU_OFFSET),
            bioClockPhase = bioPhase,
            sadnessLockActive = if (elapsedMinutes >= 30f) false else cur.sadnessLockActive,
            lastTickAtMs = nowMs,
            lazyReconcileCount = cur.lazyReconcileCount + 1L
        )
        _stateFlow.value = reconciled
        return reconciled
    }

    private fun sampleGaussian(rng: Random): Float {
        val u1 = rng.nextDouble(1e-6, 1.0)
        val u2 = rng.nextDouble(0.0, 1.0)
        val z = sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
        return z.toFloat().coerceIn(-2.5f, 2.5f)
    }

    fun resetForTesting() {
        synchronized(lock) {
            activePulseJob?.cancel()
            activePulseJob = null
            clockMsProvider = { System.currentTimeMillis() }
            randomProvider = Random.Default
            _stateFlow.value = RealTimePsycheState()
        }
    }
}
