package com.jarvis.assistant.pcautomation

import java.util.concurrent.atomic.AtomicBoolean

/**
 * JARVIS V5.5 — Single-Executor Device Election Lock & Emergency Kill-Switch State.
 *
 * Ensures only one active execution lane (Live Voice, Chat, or Replay Macro) owns the PC desktop
 * at a time using a TTL-bounded lease, preventing overlapping mouse/keyboard/window races,
 * and provides an instant thread-safe emergency kill-switch abort flag.
 */
object DeviceElectionLock {

    const val DEFAULT_LEASE_TTL_MS = 30_000L

    data class LeaseRecord(
        val ownerId: String,
        val acquiredAtMs: Long,
        val expiresAtMs: Long
    )

    private val lock = Any()
    private var activeLease: LeaseRecord? = null
    private val killSwitchEngaged = AtomicBoolean(false)

    fun isKillSwitchEngaged(): Boolean = killSwitchEngaged.get()

    fun engageKillSwitch() {
        killSwitchEngaged.set(true)
        synchronized(lock) {
            activeLease = null
        }
        ThreeTierPcSafetyGuard.cancelPendingConfirmation()
    }

    fun releaseKillSwitch() {
        killSwitchEngaged.set(false)
    }

    fun currentOwner(nowMs: Long = System.currentTimeMillis()): String? = synchronized(lock) {
        val lease = activeLease ?: return null
        if (nowMs > lease.expiresAtMs) {
            activeLease = null
            null
        } else {
            lease.ownerId
        }
    }

    fun tryAcquireLease(
        ownerId: String,
        ttlMs: Long = DEFAULT_LEASE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (killSwitchEngaged.get()) return false
        val cleanOwner = ownerId.trim().ifEmpty { "jarvis_android" }
        synchronized(lock) {
            val cur = activeLease
            if (cur != null && nowMs <= cur.expiresAtMs && cur.ownerId != cleanOwner) {
                return false
            }
            activeLease = LeaseRecord(
                ownerId = cleanOwner,
                acquiredAtMs = nowMs,
                expiresAtMs = nowMs + ttlMs.coerceIn(1_000L, 120_000L)
            )
            return true
        }
    }

    fun renewLease(
        ownerId: String,
        ttlMs: Long = DEFAULT_LEASE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (killSwitchEngaged.get()) return false
        synchronized(lock) {
            val cur = activeLease ?: return false
            if (cur.ownerId != ownerId) return false
            activeLease = cur.copy(expiresAtMs = nowMs + ttlMs.coerceIn(1_000L, 120_000L))
            return true
        }
    }

    fun releaseLease(ownerId: String) {
        synchronized(lock) {
            if (activeLease?.ownerId == ownerId) {
                activeLease = null
            }
        }
    }

    fun clearForTesting() {
        killSwitchEngaged.set(false)
        synchronized(lock) {
            activeLease = null
        }
    }
}
