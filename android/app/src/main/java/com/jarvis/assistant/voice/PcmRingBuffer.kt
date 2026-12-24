package com.jarvis.assistant.voice

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Bounded lock-protected circular PCM16 ring buffer with strict 2-byte sample alignment.
 *
 * - Producer (`GeminiLiveClient` WebSocket callback thread) decodes Base64 off the writer thread
 *   and calls [write] without touching `AudioTrack`.
 * - Consumer (`THREAD_PRIORITY_URGENT_AUDIO` writer thread) wakes immediately via [Condition]
 *   and reads strictly even-byte PCM frames (`length and 1 == 0`).
 * - Maintains an internal 1-byte carry accumulator so odd-length network chunks never cause
 *   half-sample crackling or channel/endian swap.
 */
class PcmRingBuffer(
    val capacityBytes: Int = DEFAULT_CAPACITY_BYTES
) {
    init {
        require(capacityBytes >= 4096 && (capacityBytes and 1) == 0) {
            "PcmRingBuffer capacityBytes must be an even integer >= 4096"
        }
    }

    private val buffer = ByteArray(capacityBytes)
    private val lock = ReentrantLock()
    private val dataOrEndSignal = lock.newCondition()

    private var readPos = 0
    private var writePos = 0
    private var count = 0
    private var carryByte: Byte? = null
    private var turnComplete = false
    private var closed = false
    private var totalOverflowDroppedBytes: Long = 0L

    val bufferedBytes: Int
        get() = lock.withLock { count }

    val overflowDroppedBytes: Long
        get() = lock.withLock { totalOverflowDroppedBytes }

    val isTurnComplete: Boolean
        get() = lock.withLock { turnComplete }

    fun write(chunk: ByteArray): Int {
        if (chunk.isEmpty()) return 0
        lock.withLock {
            if (closed) return 0
            // New incoming audio belongs to an active turn until the next turnComplete marker
            turnComplete = false

            val prev = carryByte
            val alignedLen: Int
            val totalAvailable = chunk.size + if (prev != null) 1 else 0
            alignedLen = totalAvailable and 1.inv()
            val hasNewCarry = (totalAvailable and 1) == 1

            if (alignedLen == 0) {
                if (hasNewCarry) {
                    carryByte = chunk[chunk.lastIndex]
                }
                return 0
            }

            // If incoming single burst exceeds full ring capacity, keep newest tail aligned to 2 bytes
            val usableStartOffset = if (alignedLen > capacityBytes) {
                val trim = ((alignedLen - capacityBytes) + 1) and 1.inv()
                totalOverflowDroppedBytes += trim.toLong()
                trim
            } else {
                0
            }
            val bytesToInsert = alignedLen - usableStartOffset

            val freeSpace = capacityBytes - count
            if (bytesToInsert > freeSpace) {
                val dropNeeded = ((bytesToInsert - freeSpace) + 1) and 1.inv()
                val actualDrop = minOf(dropNeeded, count)
                readPos = (readPos + actualDrop) % capacityBytes
                count -= actualDrop
                totalOverflowDroppedBytes += actualDrop.toLong()
            }

            var logicalIdx = usableStartOffset
            while (logicalIdx < alignedLen) {
                val b: Byte = if (prev != null) {
                    if (logicalIdx == 0) prev else chunk[logicalIdx - 1]
                } else {
                    chunk[logicalIdx]
                }
                buffer[writePos] = b
                writePos = (writePos + 1) % capacityBytes
                count++
                logicalIdx++
            }

            carryByte = if (hasNewCarry) chunk[chunk.lastIndex] else null
            dataOrEndSignal.signalAll()
            return bytesToInsert
        }
    }

    fun markTurnComplete() {
        lock.withLock {
            turnComplete = true
            dataOrEndSignal.signalAll()
        }
    }

    /**
     * Waits without Thread.sleep polling until either:
     * - at least [preRollBytes] are buffered, OR
     * - [turnComplete] is signaled while any audio (> 0 bytes) is buffered (prevents short 1-word reply stalls), OR
     * - [maxWaitMs] elapses with data ready or buffer is closed.
     */
    fun awaitPreRollReady(preRollBytes: Int, maxWaitMs: Long = 120L): Boolean {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs.coerceAtLeast(1L))
        lock.withLock {
            while (!closed) {
                if (shouldStartPlayback(count, preRollBytes, turnComplete)) {
                    return true
                }
                if (count == 0 && turnComplete) {
                    return false
                }
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) {
                    return count > 0
                }
                try {
                    dataOrEndSignal.awaitNanos(remainingNanos)
                } catch (_: InterruptedException) {
                    return false
                }
            }
            return false
        }
    }

    /**
     * Reads up to [maxBytes] (always even-byte aligned) into [dest].
     * Waits up to [waitTimeoutMs] if buffer is currently empty.
     */
    fun readBlocking(dest: ByteArray, offset: Int = 0, maxBytes: Int = dest.size - offset, waitTimeoutMs: Long = 35L): Int {
        val evenMax = (minOf(maxBytes, dest.size - offset)) and 1.inv()
        if (evenMax <= 0) return 0
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitTimeoutMs.coerceAtLeast(1L))
        lock.withLock {
            while (!closed && count < 2) {
                if (turnComplete) {
                    return 0
                }
                val remaining = deadlineNanos - System.nanoTime()
                if (remaining <= 0L) {
                    return 0
                }
                try {
                    dataOrEndSignal.awaitNanos(remaining)
                } catch (_: InterruptedException) {
                    return 0
                }
            }
            if (closed || count < 2) return 0
            val toRead = minOf(evenMax, count) and 1.inv()
            val firstPart = minOf(toRead, capacityBytes - readPos)
            System.arraycopy(buffer, readPos, dest, offset, firstPart)
            val secondPart = toRead - firstPart
            if (secondPart > 0) {
                System.arraycopy(buffer, 0, dest, offset + firstPart, secondPart)
            }
            readPos = (readPos + toRead) % capacityBytes
            count -= toRead
            return toRead
        }
    }

    fun clearCarryByte() {
        lock.withLock {
            carryByte = null
        }
    }

    fun clear() {
        lock.withLock {
            readPos = 0
            writePos = 0
            count = 0
            carryByte = null
            turnComplete = false
            dataOrEndSignal.signalAll()
        }
    }

    fun close() {
        lock.withLock {
            closed = true
            readPos = 0
            writePos = 0
            count = 0
            carryByte = null
            dataOrEndSignal.signalAll()
        }
    }

    fun reopen() {
        lock.withLock {
            closed = false
            readPos = 0
            writePos = 0
            count = 0
            carryByte = null
            turnComplete = false
            totalOverflowDroppedBytes = 0L
        }
    }

    companion object {
        /** 512 KB (~10.92 seconds @ 24kHz 16-bit mono) bounded burst-safe ring buffer. */
        const val DEFAULT_CAPACITY_BYTES: Int = 524_288

        /**
         * Starts playback immediately when `bufferedBytes >= preRollBytes` OR when a short
         * 1-word turn (`"Haan"`, `"Hmm"`) completes with any audio buffered.
         */
        fun shouldStartPlayback(
            bufferedBytes: Int,
            preRollBytes: Int,
            turnComplete: Boolean
        ): Boolean {
            if (bufferedBytes <= 1) return false
            return bufferedBytes >= preRollBytes || turnComplete
        }
    }
}

/**
 * Pure monotonic unsigned-32-bit-safe playback drain & truncation progress tracker.
 * Eliminates blind `Thread.sleep()` end-of-speech delays and computes word-boundary truncation
 * progress when barge-in interrupts JARVIS mid-utterance.
 */
class MonotonicFrameDrainTracker(
    private val sampleRateHz: Int = NativeAudioEngine.PLAYBACK_SAMPLE_RATE,
    private val bytesPerFrame: Int = 2,
    private val drainCeilingMarginMs: Long = DEFAULT_DRAIN_CEILING_MARGIN_MS,
    channelCount: Int = 1
) {
    private val effectiveBytesPerFrame: Int = if (channelCount > 1 && bytesPerFrame == 2) {
        channelCount * 2
    } else {
        bytesPerFrame.coerceAtLeast(2)
    }
    private var utteranceWrittenFrames: Long = 0L
    private var utteranceBaseHeadFrames: Long = 0L
    private var lastRawUnsignedHead: Long = 0L
    private var wrapAccumulatedFrames: Long = 0L
    private var utteranceStartedAtMs: Long = 0L

    @Synchronized
    fun currentWrittenFrames(): Long = utteranceWrittenFrames

    @Synchronized
    fun resetForNewUtterance(currentRawHeadPosition: Int, nowMs: Long = System.currentTimeMillis()) {
        val unsignedHead = currentRawHeadPosition.toLong() and 0xFFFF_FFFFL
        lastRawUnsignedHead = unsignedHead
        wrapAccumulatedFrames = 0L
        utteranceBaseHeadFrames = unsignedHead
        utteranceWrittenFrames = 0L
        utteranceStartedAtMs = nowMs
    }

    @Synchronized
    fun onFramesWritten(bytesWritten: Int, nowMs: Long = System.currentTimeMillis()) {
        if (bytesWritten <= 0) return
        if (utteranceStartedAtMs == 0L) {
            utteranceStartedAtMs = nowMs
        }
        utteranceWrittenFrames += (bytesWritten / effectiveBytesPerFrame).toLong()
    }

    @Synchronized
    fun updateMonotonicHeadPosition(rawHeadPosition: Int): Long {
        val unsignedHead = rawHeadPosition.toLong() and 0xFFFF_FFFFL
        if (unsignedHead < lastRawUnsignedHead) {
            // 32-bit unsigned playbackHeadPosition wrapped around 0x1_0000_0000
            wrapAccumulatedFrames += 0x1_0000_0000L
        }
        lastRawUnsignedHead = unsignedHead
        return (wrapAccumulatedFrames + unsignedHead - utteranceBaseHeadFrames).coerceAtLeast(0L)
    }

    @Synchronized
    fun currentPlayedFraction(rawHeadPosition: Int): Float {
        if (utteranceWrittenFrames <= 0L) return 0f
        val playedFrames = updateMonotonicHeadPosition(rawHeadPosition)
        return (playedFrames.toFloat() / utteranceWrittenFrames.toFloat()).coerceIn(0f, 1f)
    }

    @Synchronized
    fun currentWrittenDurationMs(): Long {
        if (utteranceWrittenFrames <= 0L || sampleRateHz <= 0) return 0L
        return (utteranceWrittenFrames * 1000L) / sampleRateHz
    }

    @Synchronized
    fun isDrainComplete(
        ringBufferedBytes: Int,
        turnComplete: Boolean,
        rawHeadPosition: Int,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!turnComplete || ringBufferedBytes > 1 || utteranceWrittenFrames <= 0L) {
            return false
        }
        val playedFrames = updateMonotonicHeadPosition(rawHeadPosition)
        if (playedFrames >= utteranceWrittenFrames) {
            return true
        }
        val elapsedMs = if (utteranceStartedAtMs > 0L) (nowMs - utteranceStartedAtMs).coerceAtLeast(0L) else 0L
        val ceilingMs = currentWrittenDurationMs() + drainCeilingMarginMs
        return elapsedMs >= ceilingMs
    }

    companion object {
        const val DEFAULT_DRAIN_CEILING_MARGIN_MS = 250L
    }
}
