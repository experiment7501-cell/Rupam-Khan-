package com.jarvis.assistant.vision

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class ScreenVisionGateState(
    val isPaused: Boolean = false,
    val activeReasons: List<String> = emptyList(),
    val activeCount: Int = 0,
    val pausedSinceMs: Long = 0L,
    val lastResumedAtMs: Long = 0L,
    val generationId: Long = 0L
)

/**
 * Re-entrant thread-safe gate coordinating Screen Vision streaming (`MediaProjection` +
 * `AccessibilityService.takeScreenshot()` + `GeminiLiveClient` video lane) with UI/messaging
 * automations so screen capture never contends for Accessibility binder locks or leaks stale frames.
 */
object ScreenVisionGate {

    private const val DEFAULT_SETTLE_MS = 140L
    private const val DEFAULT_COOLDOWN_MS = 380L

    private val gateScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val activeLocks = LinkedHashMap<Long, String>()
    private val tokenGenerator = AtomicLong(0L)
    private val generationGenerator = AtomicLong(0L)
    private val streamActiveFlag = AtomicBoolean(false)

    private var cooldownJob: Job? = null
    private var inCooldown: Boolean = false

    private val _state = MutableStateFlow(ScreenVisionGateState())
    val state: StateFlow<ScreenVisionGateState> = _state.asStateFlow()

    @JvmStatic
    fun isPaused(): Boolean = _state.value.isPaused

    @JvmStatic
    fun currentGeneration(): Long = generationGenerator.get()

    @JvmStatic
    fun isScreenVisionStreamActive(): Boolean = streamActiveFlag.get()

    @JvmStatic
    fun setScreenVisionStreamActive(active: Boolean) {
        streamActiveFlag.set(active)
    }

    @JvmStatic
    fun acquirePause(reason: String): Long {
        val cleanReason = reason.trim().ifBlank { "Automation active" }
        synchronized(lock) {
            cooldownJob?.cancel()
            cooldownJob = null
            inCooldown = false

            val token = tokenGenerator.incrementAndGet()
            val nextGen = generationGenerator.incrementAndGet()
            val now = System.currentTimeMillis()
            val prevState = _state.value
            activeLocks[token] = cleanReason

            _state.value = prevState.copy(
                isPaused = true,
                activeReasons = activeLocks.values.toList(),
                activeCount = activeLocks.size,
                pausedSinceMs = if (prevState.isPaused && prevState.pausedSinceMs > 0L) {
                    prevState.pausedSinceMs
                } else {
                    now
                },
                generationId = nextGen
            )
            return token
        }
    }

    @JvmStatic
    @JvmOverloads
    fun releasePause(token: Long, cooldownMs: Long = DEFAULT_COOLDOWN_MS) {
        synchronized(lock) {
            activeLocks.remove(token)

            if (activeLocks.isNotEmpty()) {
                val cur = _state.value
                _state.value = cur.copy(
                    isPaused = true,
                    activeReasons = activeLocks.values.toList(),
                    activeCount = activeLocks.size
                )
                return
            }

            cooldownJob?.cancel()
            cooldownJob = null

            val effectiveCooldown = if (streamActiveFlag.get()) cooldownMs.coerceAtLeast(0L) else 0L
            if (effectiveCooldown <= 0L) {
                inCooldown = false
                val nextGen = generationGenerator.incrementAndGet()
                _state.value = ScreenVisionGateState(
                    isPaused = false,
                    activeReasons = emptyList(),
                    activeCount = 0,
                    pausedSinceMs = 0L,
                    lastResumedAtMs = System.currentTimeMillis(),
                    generationId = nextGen
                )
                return
            }

            inCooldown = true
            val cur = _state.value
            _state.value = cur.copy(
                isPaused = true,
                activeReasons = listOf("Settling UI"),
                activeCount = 0
            )
            val scheduledGen = generationGenerator.get()
            cooldownJob = gateScope.launch {
                delay(effectiveCooldown)
                synchronized(lock) {
                    if (activeLocks.isEmpty() && inCooldown && generationGenerator.get() == scheduledGen) {
                        inCooldown = false
                        cooldownJob = null
                        val nextGen = generationGenerator.incrementAndGet()
                        _state.value = ScreenVisionGateState(
                            isPaused = false,
                            activeReasons = emptyList(),
                            activeCount = 0,
                            pausedSinceMs = 0L,
                            lastResumedAtMs = System.currentTimeMillis(),
                            generationId = nextGen
                        )
                    }
                }
            }
        }
    }

    suspend fun <T> withAutomationGate(
        reason: String,
        settleMs: Long = DEFAULT_SETTLE_MS,
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
        block: suspend () -> T
    ): T {
        val token = acquirePause(reason)
        return try {
            if (settleMs > 0L && streamActiveFlag.get()) {
                delay(settleMs)
            }
            block()
        } finally {
            releasePause(token, cooldownMs)
        }
    }

    @JvmStatic
    fun forceReset() {
        synchronized(lock) {
            cooldownJob?.cancel()
            cooldownJob = null
            inCooldown = false
            activeLocks.clear()
            val nextGen = generationGenerator.incrementAndGet()
            _state.value = ScreenVisionGateState(
                isPaused = false,
                activeReasons = emptyList(),
                activeCount = 0,
                pausedSinceMs = 0L,
                lastResumedAtMs = System.currentTimeMillis(),
                generationId = nextGen
            )
        }
    }
}
