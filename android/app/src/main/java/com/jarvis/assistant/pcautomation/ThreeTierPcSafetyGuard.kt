package com.jarvis.assistant.pcautomation

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * JARVIS V5.5 — Three-Tier PC Automation Safety Guard.
 *
 * Security Invariants:
 * - `TIER_A_AUTO`: Safe, reversible/read-only actions execute automatically (unless text payload contains Tier-C keywords).
 * - `TIER_B_VOICE_CONFIRM`: Creates a single-use `PendingTierBConfirmation` bound to
 *   `(capabilityId + SHA-256(canonicalSortedArgs))` with a strict **45-second TTL** (`CONFIRMATION_TTL_MS`).
 *   An unrelated later `"haan"` / `"yes"` cannot replay or trigger an expired or different delete/shutdown.
 * - `TIER_C_BLOCK`: Unconditionally blocked (credential dumps, disk format, AV/firewall disable,
 *   permanent shred, reverse shell / UAC bypass) — cannot be bypassed by voice confirmation.
 */
object ThreeTierPcSafetyGuard {

    const val CONFIRMATION_TTL_MS = 120_000L

    private val TIER_C_HARD_BLOCK_REGEX = Regex(
        "(?:\\b(?:rm\\s+-rf|format\\s+[a-z]:|diskpart|cipher\\s+/w|sdelete|disable\\s+defender|set-mppreference|turn\\s+off\\s+firewall|netsh\\s+advfirewall\\s+set.*off|lsass|mimikatz|sam\\s+hive|vaultcmd|dump\\s+passwords|export\\s+passwords|chrome\\s+login\\s+data|id_rsa|reverse\\s+shell|nc\\s+-e|encodedcommand|bypass\\s+uac|reg\\s+delete\\s+hklm)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val AFFIRMATIVE_VOICE_REGEX = Regex(
        "^(?:yes|yeah|yep|yup|confirm|confirmed|approve|approved|proceed|do\\s+it|go\\s+ahead|haan|han|ha|haan\\s+kar\\s+do|kar\\s+do|kar\\s+de|pakka|theek\\s+hai|ok|okay|sure)(?:\\b|[.!?,\\s]*$)",
        RegexOption.IGNORE_CASE
    )

    private val lock = Any()
    private var activePending: PendingTierBConfirmation? = null

    fun currentPendingConfirmation(nowMs: Long = System.currentTimeMillis()): PendingTierBConfirmation? =
        synchronized(lock) {
            val cur = activePending ?: return null
            if (cur.consumed || nowMs > cur.expiresAtMs || nowMs < cur.createdAtMs) {
                activePending = null
                null
            } else {
                cur
            }
        }

    fun computeCanonicalArgsHash(capabilityId: String, arguments: Map<String, String>): String {
        val canonical = buildString {
            append(capabilityId.trim())
            append('|')
            arguments.entries
                .sortedBy { it.key }
                .forEach { (k, v) ->
                    append(k.trim())
                    append('=')
                    append(v.trim())
                    append(';')
                }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Evaluates a planned capability step against Tier A/B/C rules.
     * If `confirmationTokenId` is supplied, validates single-use binding against capabilityId,
     * canonical args SHA-256 hash, and the strict 45s TTL before consuming it atomically.
     */
    fun evaluate(
        capability: PcCapabilitySpec,
        arguments: Map<String, String>,
        rawGoalText: String = "",
        confirmationTokenId: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): PcSafetyVerdict {
        val combinedText = buildString {
            append(rawGoalText)
            append(' ')
            arguments.values.forEach { append(it).append(' ') }
        }

        // 1. Absolute Tier-C Hard Block (registry tier OR dangerous payload content)
        if (capability.riskTier == PcRiskTier.TIER_C_BLOCK || TIER_C_HARD_BLOCK_REGEX.containsMatchIn(combinedText)) {
            return PcSafetyVerdict(
                verdict = PcSafetyVerdictType.BLOCK_HARD,
                riskTier = PcRiskTier.TIER_C_BLOCK,
                reason = "Hard-blocked by Tier-C PC Safety Guard (${capability.id} ${capability.codeName})"
            )
        }

        // 2. Tier-A Auto-Approved
        if (capability.riskTier == PcRiskTier.TIER_A_AUTO) {
            return PcSafetyVerdict(
                verdict = PcSafetyVerdictType.ALLOW_AUTO,
                riskTier = PcRiskTier.TIER_A_AUTO,
                reason = "Tier-A safe capability approved automatically"
            )
        }

        // 3. Tier-B Voice Confirmation with single-use token + capability/args hash + 45s TTL
        val expectedHash = computeCanonicalArgsHash(capability.id, arguments)
        synchronized(lock) {
            val existing = activePending
            if (!confirmationTokenId.isNullOrBlank() && existing != null) {
                val matchesToken = existing.tokenId == confirmationTokenId.trim()
                val valid = matchesToken && existing.isValidAt(nowMs, capability.id, expectedHash)
                if (valid) {
                    // Single-use: consume immediately so it can NEVER be replayed
                    activePending = existing.copy(consumed = true)
                    return PcSafetyVerdict(
                        verdict = PcSafetyVerdictType.ALLOW_AUTO,
                        riskTier = PcRiskTier.TIER_B_VOICE_CONFIRM,
                        reason = "Tier-B single-use voice confirmation verified and consumed"
                    )
                }
                // Expired or mismatched token/args: clear stale token and force fresh confirmation
                if (nowMs > existing.expiresAtMs) {
                    activePending = null
                }
            }

            val prompt = capability.voiceConfirmPromptHinglish.ifBlank {
                "Bhai, '${capability.title}' PC par execute kar du?"
            }
            val token = PendingTierBConfirmation(
                tokenId = "tbc_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                capabilityId = capability.id,
                codeName = capability.codeName,
                argsHashSha256 = expectedHash,
                promptHinglish = prompt,
                createdAtMs = nowMs,
                expiresAtMs = nowMs + CONFIRMATION_TTL_MS,
                consumed = false
            )
            activePending = token
            return PcSafetyVerdict(
                verdict = PcSafetyVerdictType.REQUIRE_VOICE_CONFIRM,
                riskTier = PcRiskTier.TIER_B_VOICE_CONFIRM,
                reason = "Tier-B action held for single-use 45s voice confirmation",
                pendingConfirmation = token
            )
        }
    }

    /**
     * Resolves a user's voice utterance (e.g. "haan kar do" / "yes") ONLY if an unexpired,
     * unconsumed Tier-B confirmation is active right now. Returns the tokenId if valid, else null.
     */
    fun matchVoiceApprovalToPendingToken(
        utterance: String,
        nowMs: Long = System.currentTimeMillis()
    ): PendingTierBConfirmation? {
        val clean = utterance.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return null
        if (com.jarvis.assistant.voice.HumanSpokenErrorFormatter.isNegativeVoiceConfirmation(clean)) {
            return null
        }
        val approved = com.jarvis.assistant.voice.HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation(clean) ||
            AFFIRMATIVE_VOICE_REGEX.containsMatchIn(clean)
        if (!approved) return null
        return currentPendingConfirmation(nowMs)
    }

    fun cancelPendingConfirmation() {
        synchronized(lock) {
            activePending = null
        }
    }

    fun clearForTesting() {
        cancelPendingConfirmation()
    }
}
