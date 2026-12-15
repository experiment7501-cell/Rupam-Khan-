package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Keep
data class AntiRepetitionSnapshot(
    val recentOpeners: List<String> = emptyList(),
    val recentVocalCues: List<String> = emptyList(),
    val recentCuriosityHooks: List<String> = emptyList(),
    val recentVaultRefs: List<String> = emptyList(),
    val recentMotifs: List<String> = emptyList()
)

/**
 * JARVIS V6 — Anti-Repetition & Natural Identity Ledger.
 *
 * Tracks ring buffers across sessions (in-memory + SharedPreferences / SQLite mirror):
 * - Last 30 spoken/chat openers
 * - Last 15 vocal cues
 * - Last 15 curiosity hooks
 * - Last 15 voiced Opinions / Parked vault references
 * - Last 20 phrasing motifs
 *
 * Also provides strict direct-question creator-attribution gating so JARVIS NEVER randomly
 * volunteers its creator/origin bio unless the user explicitly asks who created or built it.
 */
object AntiRepetitionLedger {

    const val MAX_OPENERS = 30
    const val MAX_VOCAL_CUES = 15
    const val MAX_CURIOSITY_HOOKS = 15
    const val MAX_VAULT_REFS = 15
    const val MAX_MOTIFS = 20

    private const val PREFS_NAME = "jarvis_v6_anti_repetition_ledger"
    private const val KEY_LEDGER_JSON = "ledger_state_v6"

    private val lock = Any()
    private val openers = ArrayDeque<String>()
    private val vocalCues = ArrayDeque<String>()
    private val curiosityHooks = ArrayDeque<String>()
    private val vaultRefs = ArrayDeque<String>()
    private val motifs = ArrayDeque<String>()

    private val DIRECT_CREATOR_QUERY_REGEX = Regex(
        "\\b(?:who\\s+(?:made|created|built|developed|designed)\\s+you|who\\s+is\\s+your\\s+creator|tumhe\\s+kisne\\s+banaya|tujhe\\s+kisne\\s+banaya|tomake\\s+ke\\s+baniyeche|toke\\s+ke\\s+baniyeche|creator\\s+kaun\\s+hai|aapka\\s+creator\\s+kaun)\\b",
        RegexOption.IGNORE_CASE
    )

    fun loadFromStorage(context: Context) = synchronized(lock) {
        val raw = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LEDGER_JSON, null)
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return@synchronized
        runCatching {
            val obj = JSONObject(raw)
            loadRing(openers, obj.optJSONArray("openers"), MAX_OPENERS)
            loadRing(vocalCues, obj.optJSONArray("vocalCues"), MAX_VOCAL_CUES)
            loadRing(curiosityHooks, obj.optJSONArray("curiosityHooks"), MAX_CURIOSITY_HOOKS)
            loadRing(vaultRefs, obj.optJSONArray("vaultRefs"), MAX_VAULT_REFS)
            loadRing(motifs, obj.optJSONArray("motifs"), MAX_MOTIFS)
        }
    }

    fun persistToStorage(context: Context) = synchronized(lock) {
        val obj = JSONObject().apply {
            put("openers", JSONArray(openers.toList()))
            put("vocalCues", JSONArray(vocalCues.toList()))
            put("curiosityHooks", JSONArray(curiosityHooks.toList()))
            put("vaultRefs", JSONArray(vaultRefs.toList()))
            put("motifs", JSONArray(motifs.toList()))
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LEDGER_JSON, obj.toString())
                .commit()
        }
    }

    fun recordOpener(text: String, context: Context? = null) = synchronized(lock) {
        val norm = normalizeOpener(text)
        if (norm.isNotEmpty()) {
            pushBounded(openers, norm, MAX_OPENERS)
            context?.let { persistToStorage(it) }
        }
    }

    fun recordVocalCue(cue: String, context: Context? = null) = synchronized(lock) {
        val norm = normalizeToken(cue)
        if (norm.isNotEmpty()) {
            pushBounded(vocalCues, norm, MAX_VOCAL_CUES)
            context?.let { persistToStorage(it) }
        }
    }

    fun recordCuriosityHook(topic: String, context: Context? = null) = synchronized(lock) {
        val norm = normalizeToken(topic).take(80)
        if (norm.isNotEmpty()) {
            pushBounded(curiosityHooks, norm, MAX_CURIOSITY_HOOKS)
            context?.let { persistToStorage(it) }
        }
    }

    fun recordVaultReference(refKey: String, context: Context? = null) = synchronized(lock) {
        val norm = normalizeToken(refKey).take(80)
        if (norm.isNotEmpty()) {
            pushBounded(vaultRefs, norm, MAX_VAULT_REFS)
            context?.let { persistToStorage(it) }
        }
    }

    fun recordMotif(motif: String, context: Context? = null) = synchronized(lock) {
        val norm = normalizeToken(motif).take(64)
        if (norm.isNotEmpty()) {
            pushBounded(motifs, norm, MAX_MOTIFS)
            context?.let { persistToStorage(it) }
        }
    }

    fun isOpenerRepeated(candidateText: String): Boolean = synchronized(lock) {
        val norm = normalizeOpener(candidateText)
        norm.isNotEmpty() && norm in openers
    }

    fun wasVocalCueUsedRecently(cue: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(cue)
        norm.isNotEmpty() && norm in vocalCues
    }

    fun wasCuriosityHookUsedRecently(topic: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(topic).take(80)
        norm.isNotEmpty() && curiosityHooks.any { it == norm || it.contains(norm) || norm.contains(it) }
    }

    fun wasVaultReferenceUsedRecently(refKey: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(refKey).take(80)
        norm.isNotEmpty() && norm in vaultRefs
    }

    /**
     * Creator attribution gate: returns true ONLY when the user directly asks about
     * who created/built JARVIS. Prevents unsolicited creator self-boasting.
     */
    fun shouldMentionCreatorAttribution(userText: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()
        if (clean.length < 6) return false
        return DIRECT_CREATOR_QUERY_REGEX.containsMatchIn(clean)
    }

    /**
     * Builds concise negative prompt constraints from the ledger so the LLM naturally varies
     * openers, vocal cues, and vault callbacks across 30+ turns.
     */
    fun buildNegativeConstraintsBlock(): String = synchronized(lock) {
        val recentOp = openers.takeLast(8)
        val recentCues = vocalCues.takeLast(5)
        val recentRefs = vaultRefs.takeLast(5)
        if (recentOp.isEmpty() && recentCues.isEmpty() && recentRefs.isEmpty()) return ""
        buildString {
            append("<anti_repetition>")
            if (recentOp.isNotEmpty()) {
                append("Do NOT start with: ").append(recentOp.joinToString(" | ")).append(". ")
            }
            if (recentCues.isNotEmpty()) {
                append("Avoid repeating vocal cues: ").append(recentCues.joinToString(", ")).append(". ")
            }
            if (recentRefs.isNotEmpty()) {
                append("Do not re-bring-up recent vault topics: ").append(recentRefs.joinToString(", ")).append(".")
            }
            append("</anti_repetition>")
        }
    }

    fun snapshot(): AntiRepetitionSnapshot = synchronized(lock) {
        AntiRepetitionSnapshot(
            recentOpeners = openers.toList(),
            recentVocalCues = vocalCues.toList(),
            recentCuriosityHooks = curiosityHooks.toList(),
            recentVaultRefs = vaultRefs.toList(),
            recentMotifs = motifs.toList()
        )
    }

    fun resetToDay0(context: Context? = null) = synchronized(lock) {
        openers.clear()
        vocalCues.clear()
        curiosityHooks.clear()
        vaultRefs.clear()
        motifs.clear()
        context?.applicationContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    private fun normalizeOpener(text: String): String {
        val clean = DirectedSpeechGate.stripControlTags(text)
            .replace(Regex("[^\\p{L}\\p{N}\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase(Locale.ROOT)
        if (clean.isEmpty()) return ""
        return clean.split(" ").take(4).joinToString(" ")
    }

    private fun normalizeToken(raw: String): String {
        return raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
    }

    private fun pushBounded(queue: ArrayDeque<String>, value: String, maxSize: Int) {
        queue.addLast(value)
        while (queue.size > maxSize) {
            queue.removeFirst()
        }
    }

    private fun loadRing(target: ArrayDeque<String>, arr: JSONArray?, maxSize: Int) {
        target.clear()
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "").trim()
            if (v.isNotEmpty()) pushBounded(target, v, maxSize)
        }
    }
}
