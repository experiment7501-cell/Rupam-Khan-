package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.autoreply.AutoReplyGuardrailEngine
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.voice.LiveTranscriptSanitizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.util.Locale
import java.util.UUID

/**
 * Single Unified Memory Facade (Refinement 1 + Persistent 12-Hour Core Cooldown Across Restarts).
 *
 * Unifies:
 * 1) Permanent Core/Manual memories in `JarvisVaultDatabase` (never auto-decayed or auto-expired).
 * 2) Auto-Episodic memories in encrypted SQLite `v15` `episodic_memories` (salience decay, emotional tone,
 *    deduplication/superseding, strict Ambient Human Guard zero-save & Phase 3 Zero-Leak secret filtering).
 *
 * Cooldown Continuity (Gate 7 — `12h` via injectable [Clock]):
 * - Episodic memories enforce BOTH `episodic_memories.last_mentioned_at_ms` AND `proactive_checkin_history`.
 * - Core memories persist mention timestamps inside `v15` encrypted `proactive_checkin_history` under
 *   deterministic normalized `topic_hash` so Core cooldowns survive app kills, restarts, and reboots.
 * - `pinEpisodicToCore()` preserves recent `last_mentioned_at_ms` under the new Core `topic_hash` so
 *   pinning never resets the 12-hour cooldown.
 * - `deleteMemoryAtomically()` deletes from backing storage AND invokes active proactive reference purge
 *   immediately so deleted facts are NEVER spoken again.
 */
class UnifiedMemoryRepository(
    context: Context,
    private val clock: Clock = Clock.systemDefaultZone()
) {
    private val appContext = context.applicationContext
    internal val appContextForDb: Context
        get() = appContext
    private val vaultDb: JarvisVaultDatabase = JarvisVaultDatabase.getInstance(appContext)
    private val autonomousDb: JarvisAutonomousDatabase = JarvisAutonomousDatabase.getInstance(appContext)

    private val _unifiedMemories = MutableStateFlow<List<UnifiedMemoryEntry>>(emptyList())
    val unifiedMemories: StateFlow<List<UnifiedMemoryEntry>> = _unifiedMemories.asStateFlow()

    @Volatile
    private var onMemoryDeletedListener: ((memoryId: String, topicHash: String, fact: String) -> Unit)? = null

    init {
        refresh()
    }

    fun setOnMemoryDeletedListener(listener: ((String, String, String) -> Unit)?) {
        onMemoryDeletedListener = listener
    }

    fun nowMs(): Long = clock.millis()

    @Synchronized
    fun refresh(): List<UnifiedMemoryEntry> {
        val now = nowMs()
        val topicCooldowns = autonomousDb.getTopicHashLastMentionedMap()
        val coreItems = vaultDb.queryMemories()
        val episodicItems = autonomousDb.getAllEpisodicMemories(nowMs = now, includeExpired = false)

        val merged = mutableListOf<UnifiedMemoryEntry>()

        for (core in coreItems) {
            val topicHash = MemoryTopicHasher.forCoreMemory(core.id, core.fact)
            val persistedMention = topicCooldowns[topicHash] ?: 0L
            merged.add(
                UnifiedMemoryEntry(
                    id = core.id,
                    tier = UnifiedMemoryTier.CORE,
                    fact = core.fact,
                    categoryLabel = core.category.label,
                    sourceBadge = "Core · P${core.importance}",
                    topicHash = topicHash,
                    emotionalTone = EpisodicEmotionalTone.NEUTRAL,
                    salienceScore = (0.70f + (core.importance * 0.06f)).coerceIn(0.70f, 1.0f),
                    importance = core.importance,
                    lastMentionedAtMillis = persistedMention,
                    createdAtMillis = core.createdAtMs,
                    expiresAtMillis = null,
                    coreCategoryWire = core.category.wireValue,
                    episodicCategory = null
                )
            )
        }

        val coreNormalizedFacts = coreItems.map { MemoryTopicHasher.normalizeFactKey(it.fact) }.toSet()

        for (ep in episodicItems) {
            // Wave 4.5 Memory Hygiene Gate: drop legacy poisoned control-token/foreign-noise rows on read
            if (!LiveTranscriptSanitizer.isMemoryWorthyText(ep.factSummary, minCleanLength = 4)) continue
            val normFact = MemoryTopicHasher.normalizeFactKey(ep.factSummary)
            // Never surface a decaying episodic duplicate if an identical Core memory already exists
            if (normFact.isNotEmpty() && normFact in coreNormalizedFacts) continue
            val topicHash = MemoryTopicHasher.forEpisodicMemory(ep.id, ep.factSummary)
            val historyMention = topicCooldowns[topicHash] ?: 0L
            val effectiveLastMentioned = maxOf(ep.lastMentionedAtMillis, historyMention)
            merged.add(
                UnifiedMemoryEntry(
                    id = ep.id,
                    tier = UnifiedMemoryTier.EPISODIC,
                    fact = ep.factSummary,
                    categoryLabel = ep.category.badgeLabel,
                    sourceBadge = "${ep.category.badgeLabel} · Auto",
                    topicHash = topicHash,
                    emotionalTone = ep.emotionalTone,
                    salienceScore = ep.effectiveSalienceAt(now),
                    importance = 3,
                    lastMentionedAtMillis = effectiveLastMentioned,
                    createdAtMillis = ep.createdAtMillis,
                    expiresAtMillis = ep.expiresAtMillis,
                    coreCategoryWire = mapEpisodicToCoreCategory(ep.category).wireValue,
                    episodicCategory = ep.category
                )
            )
        }

        val sorted = merged.sortedWith(
            compareByDescending<UnifiedMemoryEntry> { it.tier == UnifiedMemoryTier.CORE }
                .thenByDescending { it.salienceScore }
                .thenByDescending { it.createdAtMillis }
        )
        _unifiedMemories.value = sorted
        return sorted
    }

    /**
     * Safely captures an Auto-Episodic memory with:
     * - Hard Privacy Rule: blocks writes during `AMBIENT_HUMAN_CONVERSATION_GUARD` unless explicit remember command.
     * - Phase 3 Zero-Leak Guard: blocks OTPs, passwords, PINs, card/bank secrets, API keys.
     * - Automatic deduplication against existing Core & Episodic entries.
     */
    @Synchronized
    fun captureEpisodicMemory(
        factSummary: String,
        category: EpisodicMemoryCategory = EpisodicMemoryCategory.UNFINISHED_THREAD,
        emotionalTone: EpisodicEmotionalTone = EpisodicEmotionalTone.NEUTRAL,
        salienceScore: Float = 0.78f,
        sourceType: EpisodicSourceType = EpisodicSourceType.DIRECT_CHAT,
        rawTranscriptForPrivacyCheck: String = factSummary,
        ttlDays: Int? = 14
    ): EpisodicMemoryRecord? {
        val clean = LiveTranscriptSanitizer.sanitize(factSummary.trim(), isUserInput = true).cleanText.take(240)
        if (clean.length < 6) return null

        // Wave 4.5 4-step Memory Hygiene Gate (rejects <ctrl>, emotion_*, stage noise, foreign scripts, filler)
        if (!LiveTranscriptSanitizer.isMemoryWorthyText(factSummary, minCleanLength = 6)) {
            return null
        }

        // Hard Privacy Rule: NEVER save ambient human conversation chatter
        if (sourceType == EpisodicSourceType.DIRECT_CHAT &&
            !ConversationalHyperAwarenessEngine.canPersistToEpisodicMemory(rawTranscriptForPrivacyCheck)
        ) {
            return null
        }

        // Phase 3 Zero-Leak Outbound & Secret Filter
        if (containsBlockedPrivateSecret(clean)) {
            return null
        }

        // Deduplicate against permanent Core Memory Bank
        val normNew = MemoryTopicHasher.normalizeFactKey(clean)
        val existingCore = vaultDb.queryMemories().any {
            MemoryTopicHasher.normalizeFactKey(it.fact) == normNew
        }
        if (existingCore) {
            return null
        }

        val now = nowMs()
        val expiresAt = ttlDays?.let { now + it.coerceIn(1, 90) * 24L * 3600_000L }
        val saved = autonomousDb.upsertEpisodicMemory(
            EpisodicMemoryRecord(
                id = "ep_${UUID.randomUUID().toString().take(10)}",
                category = category,
                factSummary = clean,
                emotionalTone = emotionalTone,
                salienceScore = salienceScore.coerceIn(0.1f, 1.0f),
                sourceType = sourceType,
                lastMentionedAtMillis = 0L,
                mentionCount = 0,
                createdAtMillis = now,
                expiresAtMillis = expiresAt
            )
        )
        refresh()
        return saved
    }

    /**
     * Gate 7 & V2.5 Top-K Memory Selector:
     * - Deterministic Top-K retrieval (max 10-12 facts per LLM call) over unlimited long-term storage.
     * - Dynamic cooldown: 3 hours for active episodic threads/gags, 12 hours for Core memories
     *   (surviving restarts and Pin-to-Core carryover).
     */
    @Synchronized
    fun getEligibleGroundedMemoriesForProactive(
        nowMs: Long = nowMs(),
        limit: Int = DEFAULT_PROACTIVE_TOP_K,
        queryHint: String = ""
    ): List<UnifiedMemoryEntry> {
        val all = refresh()
        val topicCooldowns = autonomousDb.getTopicHashLastMentionedMap()
        val recentCheckIns = autonomousDb.getRecentProactiveCheckIns(JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS)
        val recentByHash = HashMap<String, Long>()
        for (rec in recentCheckIns) {
            val base = MemoryTopicHasher.stripVibePrefix(rec.topicHash)
            if (base.isNotEmpty()) {
                val prev = recentByHash[base]
                if (prev == null || rec.timestampMillis > prev) {
                    recentByHash[base] = rec.timestampMillis
                }
            }
        }

        val queryTokens = queryHint
            .lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 }
            .toSet()

        val eligible = all.filter { entry ->
            val cooldownMs = effectiveCooldownMsFor(entry)
            val persistedTs = topicCooldowns[entry.topicHash] ?: 0L
            val recentTs = recentByHash[entry.topicHash] ?: 0L
            val latestMention = maxOf(entry.lastMentionedAtMillis, persistedTs, recentTs)
            val withinCooldown = latestMention > 0L && (nowMs - latestMention) in 0L until cooldownMs
            !withinCooldown
        }

        return eligible
            .sortedWith(
                compareByDescending<UnifiedMemoryEntry> { entry ->
                    val relevanceBoost = if (queryTokens.isEmpty()) {
                        0f
                    } else {
                        val lowerFact = entry.fact.lowercase(Locale.ROOT)
                        val hits = queryTokens.count { tok -> lowerFact.contains(tok) }
                        (hits * 0.18f).coerceAtMost(0.54f)
                    }
                    entry.salienceScore + relevanceBoost
                }
                    .thenByDescending { it.createdAtMillis }
            )
            .take(limit.coerceIn(1, MAX_TOP_K_PER_LLM_CALL))
    }

    /**
     * Returns all unexpired rows from encrypted v16 `episodic_memories` for zero-token
     * `CompanionVibeSelector` MoodGuard evaluation.
     */
    @Synchronized
    fun getAllUnexpiredEpisodicMemories(nowMs: Long = nowMs()): List<EpisodicMemoryRecord> {
        return autonomousDb.getAllEpisodicMemories(nowMs = nowMs, includeExpired = false)
            .filter { LiveTranscriptSanitizer.isMemoryWorthyText(it.factSummary, minCleanLength = 4) }
    }

    /**
     * Returns true iff at least one unexpired `episodic_memories` row exists outside the 3-hour
     * dynamic active-thread mention cooldown.
     */
    @Synchronized
    fun hasEligibleUnexpiredEpisodicMemory(nowMs: Long = nowMs()): Boolean {
        val unexpired = autonomousDb.getAllEpisodicMemories(nowMs = nowMs, includeExpired = false)
        if (unexpired.isEmpty()) return false
        val topicCooldowns = autonomousDb.getTopicHashLastMentionedMap()
        return unexpired.any { ep ->
            val baseHash = MemoryTopicHasher.forEpisodicMemory(ep.id, ep.factSummary)
            val persistedTs = topicCooldowns[baseHash] ?: 0L
            val latestMention = maxOf(ep.lastMentionedAtMillis, persistedTs)
            latestMention <= 0L || (nowMs - latestMention) >= ACTIVE_THREAD_COOLDOWN_MS
        }
    }

    /**
     * Persists the proactive mention timestamp in encrypted `v15` SQLite for BOTH Core and Episodic
     * memories so 12-hour cooldowns survive app restarts, process kills, and device reboots.
     * Stores optional `[VIBE_PREFIX]|<topicHash>` inside the existing `topic_hash` field (zero migration).
     */
    @Synchronized
    fun recordProactiveMention(
        entry: UnifiedMemoryEntry,
        contextTrigger: String,
        openerText: String,
        outcome: ProactiveCheckInOutcome = ProactiveCheckInOutcome.PENDING,
        nowMs: Long = nowMs(),
        vibe: CompanionVibe? = null
    ): ProactiveCheckInRecord {
        if (entry.tier == UnifiedMemoryTier.EPISODIC) {
            autonomousDb.markEpisodicMemoryMentioned(entry.id, nowMs)
        }
        val storedTopicHash = MemoryTopicHasher.encodeWithVibePrefix(entry.topicHash, vibe)
        val recorded = autonomousDb.recordProactiveCheckIn(
            ProactiveCheckInRecord(
                id = "chk_${UUID.randomUUID().toString().take(10)}",
                topicHash = storedTopicHash,
                contextTrigger = contextTrigger,
                openerText = openerText,
                userOutcome = outcome,
                timestampMillis = nowMs
            )
        )
        refresh()
        return recorded
    }

    /**
     * 1-tap "Pin to Core" on Auto-Episodic memory:
     * - Copies fact into permanent Core Vault (`JarvisVaultDatabase`).
     * - Carries over any recent `last_mentioned_at_ms` into `proactive_checkin_history` under the new
     *   Core `topic_hash` so pinning NEVER resets the 12-hour cooldown and causes an immediate repeat.
     * - Deletes the decaying episodic duplicate cleanly.
     */
    @Synchronized
    fun pinEpisodicToCore(episodicId: String, nowMs: Long = nowMs()): MemoryItem? {
        val episodic = autonomousDb.getEpisodicMemoryById(episodicId) ?: return null
        val oldHash = MemoryTopicHasher.forEpisodicMemory(episodic.id, episodic.factSummary)
        val oldPersistedTs = autonomousDb.getLastMentionedAtForTopicHash(oldHash) ?: 0L
        val recentMentionTs = maxOf(episodic.lastMentionedAtMillis, oldPersistedTs)

        val coreCategory = mapEpisodicToCoreCategory(episodic.category)
        val pinned = vaultDb.upsertMemory(
            fact = episodic.factSummary,
            category = coreCategory,
            importance = 4
        )
        val newCoreHash = MemoryTopicHasher.forCoreMemory(pinned.id, pinned.fact)

        // Carry over active 12h cooldown under the new Core topic_hash
        if (recentMentionTs > 0L && (nowMs - recentMentionTs) < MEMORY_MENTION_COOLDOWN_MS) {
            autonomousDb.recordProactiveCheckIn(
                ProactiveCheckInRecord(
                    id = "pin_${UUID.randomUUID().toString().take(10)}",
                    topicHash = newCoreHash,
                    contextTrigger = "pin_to_core_cooldown_carryover",
                    openerText = "",
                    userOutcome = ProactiveCheckInOutcome.PIN_COOLDOWN_CARRYOVER,
                    timestampMillis = recentMentionTs
                )
            )
        }

        autonomousDb.deleteEpisodicMemory(episodic.id)
        refresh()
        return pinned
    }

    /**
     * 1-tap Atomic Delete: removes from backing storage (Core Vault or v15 Episodic DB) AND
     * immediately purges any active proactive Whisper Card / cached reference so deleted facts
     * are NEVER spoken again.
     */
    @Synchronized
    fun deleteMemoryAtomically(entry: UnifiedMemoryEntry): Boolean {
        when (entry.tier) {
            UnifiedMemoryTier.CORE -> vaultDb.deleteMemory(entry.id)
            UnifiedMemoryTier.EPISODIC -> autonomousDb.deleteEpisodicMemory(entry.id)
        }
        autonomousDb.deletePromisesOrGagsMatchingFact(entry.fact)
        autonomousDb.deleteCuriosityItemsMatchingFact(entry.fact)
        autonomousDb.deleteEmotionalImprintsByLinkedMemoryId(entry.id)
        autonomousDb.deleteEmotionalImprintsMatchingFact(entry.fact)
        autonomousDb.deleteV45EntriesForMemory(entry.id, entry.fact)
        autonomousDb.deleteV5EntriesForMemory(entry.id, entry.fact)
        autonomousDb.deletePcAutomationEntriesForMemory(entry.id, entry.fact)
        UnifiedConversationMemory.purgeTurnsMatchingFact(entry.fact)
        runCatching { onMemoryDeletedListener?.invoke(entry.id, entry.topicHash, entry.fact) }
        ProactivePresenceEngine.purgeActiveReferenceForMemory(entry.id, entry.topicHash, entry.fact)
        refresh()
        return true
    }

    /** Wipes all Auto-Episodic memories while preserving permanent Core memories untouched. */
    @Synchronized
    fun clearAllEpisodicMemories(): Int {
        val currentEpisodic = _unifiedMemories.value.filter { it.tier == UnifiedMemoryTier.EPISODIC }
        val deleted = autonomousDb.clearAllEpisodicMemories()
        autonomousDb.clearAllPromisesAndGags()
        autonomousDb.clearAllCuriosityQueue()
        autonomousDb.clearAllV45Tables()
        autonomousDb.clearAllV5Tables(preserveIdentityManifest = true)
        for (item in currentEpisodic) {
            autonomousDb.deleteEmotionalImprintsByLinkedMemoryId(item.id)
            autonomousDb.deleteEmotionalImprintsMatchingFact(item.fact)
            UnifiedConversationMemory.purgeTurnsMatchingFact(item.fact)
            runCatching { onMemoryDeletedListener?.invoke(item.id, item.topicHash, item.fact) }
            ProactivePresenceEngine.purgeActiveReferenceForMemory(item.id, item.topicHash, item.fact)
        }
        refresh()
        return deleted
    }

    fun getRecentCheckIns(limit: Int = JarvisAutonomousDatabase.MAX_CHECKIN_HISTORY_ROWS): List<ProactiveCheckInRecord> =
        autonomousDb.getRecentProactiveCheckIns(limit)

    fun updateCheckInOutcome(checkInId: String, outcome: ProactiveCheckInOutcome) {
        autonomousDb.updateProactiveCheckInOutcome(checkInId, outcome)
    }

    companion object {
        const val MEMORY_MENTION_COOLDOWN_MS = 12L * 60L * 60L * 1000L // 12 hours (Core & Pin-to-Core carryover)
        const val ACTIVE_THREAD_COOLDOWN_MS = 3L * 60L * 60L * 1000L // 3 hours dynamic (Active episodic threads & gags)
        const val DEFAULT_PROACTIVE_TOP_K = 10
        const val MAX_TOP_K_PER_LLM_CALL = 12

        fun effectiveCooldownMsFor(entry: UnifiedMemoryEntry): Long {
            return if (entry.tier == UnifiedMemoryTier.EPISODIC) {
                ACTIVE_THREAD_COOLDOWN_MS
            } else {
                MEMORY_MENTION_COOLDOWN_MS
            }
        }

        private val SECRET_MEMORY_BLOCK_REGEX = Regex(
            "(?:\\b(?:otp|pin|cvv|password|passcode|mpin|upi\\s+pin|secret\\s+key|card\\s+number|netbanking|atm\\s+pin)\\b|\\b\\d{4}[-\\s]?\\d{4}[-\\s]?\\d{4}[-\\s]?\\d{4}\\b)",
            RegexOption.IGNORE_CASE
        )

        @Volatile
        private var INSTANCE: UnifiedMemoryRepository? = null

        fun getInstance(context: Context, clock: Clock = Clock.systemDefaultZone()): UnifiedMemoryRepository {
            val appCtx = context.applicationContext
            val existing = INSTANCE
            if (existing != null && existing.appContext === appCtx) return existing
            return synchronized(this) {
                INSTANCE?.takeIf { it.appContext === appCtx }
                    ?: UnifiedMemoryRepository(appCtx, clock).also { INSTANCE = it }
            }
        }

        /** Resets cached singleton (used by Robolectric app-restart tests). */
        fun resetInstanceForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }

        internal fun containsBlockedPrivateSecret(text: String): Boolean {
            if (AutoReplyGuardrailEngine.containsSensitiveLeak(text)) return true
            if (PromiseAndGagSanitizer.containsBlockedSecret(text)) return true
            return SECRET_MEMORY_BLOCK_REGEX.containsMatchIn(text)
        }

        internal fun mapEpisodicToCoreCategory(category: EpisodicMemoryCategory): MemoryCategory = when (category) {
            EpisodicMemoryCategory.PREFERENCE -> MemoryCategory.PREFERENCES
            EpisodicMemoryCategory.PROJECT_HOBBY,
            EpisodicMemoryCategory.MILESTONE -> MemoryCategory.FACTS
            EpisodicMemoryCategory.PERSONAL_LIFE -> MemoryCategory.USER_PROFILE
            EpisodicMemoryCategory.MOOD_ENERGY,
            EpisodicMemoryCategory.UNFINISHED_THREAD -> MemoryCategory.SAVED
        }
    }
}
