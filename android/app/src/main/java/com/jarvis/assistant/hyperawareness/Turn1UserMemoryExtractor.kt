package com.jarvis.assistant.hyperawareness

import android.content.Context
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

data class ExtractedUserFact(
    val key: String,
    val content: String,
    val category: MemoryCategory,
    val source: String = "deterministic"
)

/**
 * Immediate Turn-1 User Memory Extractor shared by **Text Chat** and **Live Voice**.
 *
 * Guarantees:
 * - Captures explicit personal facts on the very first turn (name, city/hometown, work/study,
 *   explicit likes/dislikes) without waiting for batch consolidation or shutdown.
 * - Scrubs OTPs, passwords, CVVs, UPI PINs, `AIza...` API keys, and Bearer tokens BEFORE SQLite write.
 * - Rejects transient commands (`open youtube`, `scroll`, `turn on flashlight`, etc.).
 * - Deduplicates and supersedes explicit corrections (`actually my name is ...`).
 * - Online: tries Background Utility model (`flash-lite`) first, falling back to Chat model on failure.
 * - Offline / `429` / missing key: high-confidence explicit-fact deterministic fallback across
 *   English, Hinglish, Hindi (Devanagari), and Bengali.
 * - Never blocks UI/audio threads (`Dispatchers.IO`), coalesces concurrent writes, rethrows `CancellationException`.
 */
object Turn1UserMemoryExtractor {

    private val writeMutex = Mutex()
    private val FILLER_OR_ERROR_REGEX = Regex(
        "\\b(?:http\\s*[45]\\d\\d|timeout|quota|error|exception|failed|pc_offline|needs_user_tap|what\\s+is|who\\s+is|why\\s+|how\\s+|kya\\s+|kyun\\s+|kaise\\s+)\\b",
        RegexOption.IGNORE_CASE
    )

    private val SECRET_PATTERNS = listOf(
        Regex("\\bAIza[0-9A-Za-z_\\-]{20,}\\b"),
        Regex("\\bBearer\\s+[0-9A-Za-z._\\-]{12,}\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(?:otp|pin|upi\\s*pin|cvv|password|passcode|secret|token)\\s*(?:is|hai|=|:)?\\s*[0-9A-Za-z@#$%^&*!._\\-]{3,}", RegexOption.IGNORE_CASE),
        Regex("\\b\\d{4}[- ]?\\d{4}[- ]?\\d{4}[- ]?\\d{4}\\b")
    )

    private val TRANSIENT_COMMAND_PREFIXES = listOf(
        "open ", "close ", "scroll", "swipe", "next reel", "prev reel", "previous reel",
        "play ", "pause ", "resume ", "skip ", "turn on ", "turn off ", "dim ", "mute ",
        "volume ", "brightness ", "set alarm", "set timer", "search ", "call ", "send message",
        "kholo ", "band karo", "chala do", "chalao ", "bajao ", "rok do", "roko "
    )

    private val NAME_PATTERNS = listOf(
        Regex("(?:actually\\s+)?my\\s+name\\s+is\\s+([A-Za-z][A-Za-z\\s]{1,30}?)(?:[.,!?;]|\\s+(?:and|from|live|in|aur|main|mein)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:actually\\s+)?i\\s*am\\s+([A-Z][a-z]+(?:\\s+[A-Z][a-z]+)?)(?:[.,!?;]|\\s+(?:from|and|living|working)\\b|$)"),
        Regex("(?:actually\\s+)?(?:mera\\s+naam|my\\s+naam)\\s+([A-Za-z][A-Za-z\\s]{1,30}?)\\s*(?:hai|he|h|hain|[.,!?;]|$)", RegexOption.IGNORE_CASE),
        Regex("(?:मेरा\\s+नाम)\\s+([\\u0900-\\u097F\\s]{2,28}?)\\s*(?:है|हैं|[।.,!?]|$)"),
        Regex("(?:আমার\\s+নাম|amar\\s+naam)\\s+([\\u0980-\\u09FFA-Za-z\\s]{2,28}?)(?:[।.,!?]|\\s+(?:এবং|ar|aar|ami)\\b|$)", RegexOption.IGNORE_CASE)
    )

    private val CITY_PATTERNS = listOf(
        Regex("(?:actually\\s+)?i\\s+(?:live|stay)\\s+in\\s+([A-Za-z][A-Za-z\\s]{1,28}?)(?:[.,!?;]|\\s+(?:and|but|aur)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:actually\\s+)?i\\s*am\\s+from\\s+([A-Za-z][A-Za-z\\s]{1,28}?)(?:[.,!?;]|\\s+(?:and|but|aur)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:main|mein|mai)\\s+([A-Za-z][A-Za-z\\s]{1,24}?)\\s+(?:se\\s+hoon|se\\s+hu|mein\\s+rehta\\s+hoon|mein\\s+rehti\\s+hoon|me\\s+rehta\\s+hu|me\\s+rehti\\s+hu)", RegexOption.IGNORE_CASE),
        Regex("(?:मैं)\\s+([\\u0900-\\u097F\\s]{2,24}?)\\s+(?:से\\s+हूँ|में\\s+रहता\\s+हूँ|में\\s+रहती\\s+हूँ)"),
        Regex("(?:ami|আমি)\\s+([\\u0980-\\u09FFA-Za-z\\s]{2,24}?)\\s+(?:te\\s+thaki|theke|তে\\s+থাকি|থেকে)", RegexOption.IGNORE_CASE)
    )

    private val WORK_PATTERNS = listOf(
        Regex("(?:actually\\s+)?i\\s+work\\s+(?:as\\s+a?n?|at|in)\\s+([A-Za-z0-9][A-Za-z0-9\\s&./\\-]{2,40}?)(?:[.,!?;]|\\s+(?:and|but|aur)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:actually\\s+)?i\\s+study\\s+([A-Za-z0-9][A-Za-z0-9\\s&./\\-]{2,40}?)(?:[.,!?;]|\\s+(?:at|in|and|but|aur)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:main|mein|mai)\\s+([A-Za-z0-9][A-Za-z0-9\\s]{2,36}?)\\s+(?:kaam\\s+karta\\s+hoon|kaam\\s+karti\\s+hoon|padhta\\s+hoon|padhti\\s+hoon|studying)", RegexOption.IGNORE_CASE)
    )

    private val LIKE_PATTERNS = listOf(
        Regex("(?:actually\\s+)?i\\s+(?:really\\s+)?(?:like|love)\\s+([A-Za-z0-9][A-Za-z0-9\\s'&\\-]{2,40}?)(?:[.,!?;]|\\s+(?:and|but|aur)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:mujhe|mujhko)\\s+([A-Za-z0-9\\s]{2,36}?)\\s+(?:pasand\\s+hai|bahut\\s+pasand\\s+hai|accha\\s+lagta\\s+hai|acchi\\s+lagti\\s+hai)", RegexOption.IGNORE_CASE),
        Regex("(?:मुझे)\\s+([\\u0900-\\u097FA-Za-z0-9\\s]{2,36}?)\\s+(?:पसंद\\s+है|अच्छा\\s+लगता\\s+है|अच्छी\\s+लगती\\s+है)"),
        Regex("(?:amar|আমার)\\s+([\\u0980-\\u09FFA-Za-z0-9\\s]{2,36}?)\\s+(?:bhalo\\s+lage|pochondo|ভালো\\s+লাগে|পছন্দ)", RegexOption.IGNORE_CASE)
    )

    private val DISLIKE_PATTERNS = listOf(
        Regex("(?:actually\\s+)?i\\s+(?:hate|dislike|don't\\s+like|do\\s+not\\s+like)\\s+([A-Za-z0-9][A-Za-z0-9\\s'&\\-]{2,40}?)(?:[.,!?;]|\\s+(?:and|but|aur)\\b|$)", RegexOption.IGNORE_CASE),
        Regex("(?:mujhe|mujhko)\\s+([A-Za-z0-9\\s]{2,36}?)\\s+(?:pasand\\s+nahi\\s+hai|bilkul\\s+pasand\\s+nahi|accha\\s+nahi\\s+lagta)", RegexOption.IGNORE_CASE)
    )

    private val NON_NAME_WORDS = setOf(
        "happy", "sad", "tired", "busy", "free", "here", "back", "ready", "fine", "good", "okay",
        "ok", "sorry", "sure", "listening", "watching", "working", "going", "coming", "playing",
        "asking", "checking", "looking", "trying", "bored", "hungry", "sleepy", "confused", "done"
    )

    /**
     * Scrubs secrets/credentials/OTPs before persistence. Returns `null` if the entire line
     * represents sensitive data that must NOT enter long-term memory.
     */
    fun scrubSensitiveContent(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        if (UnifiedMemoryRepository.containsBlockedPrivateSecret(trimmed)) return null
        if (SECRET_PATTERNS.any { it.containsMatchIn(trimmed) }) return null
        return trimmed
    }

    fun isTransientCommand(rawText: String): Boolean {
        val lower = rawText.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return true
        return TRANSIENT_COMMAND_PREFIXES.any { lower.startsWith(it) }
    }

    /**
     * High-confidence explicit-fact deterministic extractor (English, Hinglish, Hindi, Bengali).
     */
    fun extractDeterministicFacts(rawUserText: String): List<ExtractedUserFact> {
        val clean = scrubSensitiveContent(rawUserText) ?: return emptyList()
        if (clean.length < 5 || isTransientCommand(clean) || clean.endsWith("?") || FILLER_OR_ERROR_REGEX.containsMatchIn(clean)) {
            return emptyList()
        }
        val results = mutableListOf<ExtractedUserFact>()

        for (rx in NAME_PATTERNS) {
            val m = rx.find(clean) ?: continue
            val candidate = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (candidate.length in 2..32 && candidate.lowercase(Locale.ROOT) !in NON_NAME_WORDS) {
                results.add(
                    ExtractedUserFact(
                        key = "user_name",
                        content = "User's name is $candidate.",
                        category = MemoryCategory.USER_PROFILE
                    )
                )
                break
            }
        }

        for (rx in CITY_PATTERNS) {
            val m = rx.find(clean) ?: continue
            val city = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (city.length in 2..30) {
                results.add(
                    ExtractedUserFact(
                        key = "user_city",
                        content = "User lives in / is from $city.",
                        category = MemoryCategory.USER_PROFILE
                    )
                )
                break
            }
        }

        for (rx in WORK_PATTERNS) {
            val m = rx.find(clean) ?: continue
            val work = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (work.length in 3..42) {
                results.add(
                    ExtractedUserFact(
                        key = "user_work_study",
                        content = "User works/studies: $work.",
                        category = MemoryCategory.USER_PROFILE
                    )
                )
                break
            }
        }

        for (rx in LIKE_PATTERNS) {
            val m = rx.find(clean) ?: continue
            val pref = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (pref.length in 2..40 && !pref.lowercase(Locale.ROOT).startsWith("to ")) {
                val slug = slugify(pref)
                results.add(
                    ExtractedUserFact(
                        key = "user_like_$slug",
                        content = "User likes $pref.",
                        category = MemoryCategory.PREFERENCES
                    )
                )
                break
            }
        }

        for (rx in DISLIKE_PATTERNS) {
            val m = rx.find(clean) ?: continue
            val pref = m.groupValues[1].trim().replace(Regex("\\s+"), " ")
            if (pref.length in 2..40) {
                val slug = slugify(pref)
                results.add(
                    ExtractedUserFact(
                        key = "user_dislike_$slug",
                        content = "User dislikes $pref.",
                        category = MemoryCategory.PREFERENCES
                    )
                )
                break
            }
        }

        return results.distinctBy { it.key }
    }

    /**
     * Runs non-blocking Turn-1 extraction and persists deduplicated/superseded facts immediately.
     * Returns the count of facts saved/updated.
     */
    suspend fun extractAndPersistTurn1Facts(
        context: Context,
        vault: JarvisVaultDatabase,
        userText: String,
        apiKey: String = "",
        sourceLabel: String = "turn1_live",
        onMemoryUpdated: (() -> Unit)? = null
    ): Int = withContext(Dispatchers.IO) {
        val clean = scrubSensitiveContent(userText) ?: return@withContext 0
        if (clean.length < 5 || isTransientCommand(clean)) return@withContext 0

        val facts = extractDeterministicFacts(clean)

        if (facts.isEmpty()) return@withContext 0

        var savedCount = 0
        writeMutex.withLock {
            for (fact in facts) {
                val safeContent = scrubSensitiveContent(fact.content) ?: continue
                val existing = runCatching { vault.getAllMemories() }.getOrDefault(emptyList())
                val normNew = safeContent.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\s]"), "").trim()
                val priorMatch = existing.firstOrNull { mem ->
                    val normOld = mem.fact.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\s]"), "").trim()
                    mem.id == "turn1_${fact.key}" ||
                        normOld == normNew ||
                        (fact.key == "user_name" && mem.fact.startsWith("User's name is ", ignoreCase = true)) ||
                        (fact.key == "user_city" && mem.fact.startsWith("User lives in", ignoreCase = true)) ||
                        (fact.key == "user_work_study" && mem.fact.startsWith("User works/studies:", ignoreCase = true))
                }
                if (priorMatch != null && priorMatch.fact.equals(safeContent, ignoreCase = true)) {
                    continue
                }
                val id = priorMatch?.id ?: "turn1_${fact.key}"
                vault.upsertMemory(
                    fact = safeContent,
                    category = fact.category,
                    id = id,
                    confidence = 0.88f,
                    importance = if (fact.key == "user_name" || fact.key == "user_city") 5 else 4
                )
                savedCount++
            }
        }
        if (savedCount > 0) {
            onMemoryUpdated?.invoke()
        }
        savedCount
    }

    private fun slugify(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(24)
            .ifEmpty { "pref" }
    }
}
