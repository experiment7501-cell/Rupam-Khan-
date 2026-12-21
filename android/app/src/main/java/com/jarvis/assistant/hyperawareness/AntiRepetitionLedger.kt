package com.jarvis.assistant.hyperawareness

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.autoreply.JarvisAutonomousDatabase
import com.jarvis.assistant.data.AssistantLanguage
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Keep
data class AntiRepetitionSnapshot(
    val recentOpeners: List<String> = emptyList(),
    val recentVocalCues: List<String> = emptyList(),
    val recentCuriosityHooks: List<String> = emptyList(),
    val recentVaultRefs: List<String> = emptyList(),
    val recentMotifs: List<String> = emptyList(),
    val recentFillers: List<String> = emptyList(),
    val recentRecapEchoes: List<String> = emptyList(),
    val recentSelfCorrections: List<String> = emptyList(),
    val recentTotRecalls: List<String> = emptyList()
)

/**
 * JARVIS V7 Wave 3 — 40-Turn Encrypted SQLite-Backed Anti-Repetition & Natural Identity Ledger.
 *
 * Tracks 40-turn rolling memory across Hinglish, Banglish, and English:
 * - Last 40 spoken/chat openers (`OPENER`)
 * - Last 40 fillers / conversational connectors (`FILLER`)
 * - Last 40 vocal expressives/cues (`VOCAL_CUE`)
 * - Last 40 curiosity hooks (`CURIOSITY_HOOK`)
 * - Last 40 voiced vault callbacks (`VAULT_REF`)
 * - Last 40 phrasing motifs (`MOTIF`)
 * - Last 40 user-recap echoes (`RECAP_ECHO`)
 *
 * Mirrored to additive AES-256-GCM encrypted SQLite (`anti_repetition_ledger`, v20) and wiped
 * atomically on Day-0 reset. Also filters banned chatbot & toxic silver-lining clichés across
 * Hinglish, Banglish, and English.
 */
object AntiRepetitionLedger {

    const val MAX_OPENERS = 40
    const val MAX_FILLERS = 40
    const val MAX_VOCAL_CUES = 40
    const val MAX_CURIOSITY_HOOKS = 40
    const val MAX_VAULT_REFS = 40
    const val MAX_MOTIFS = 40
    const val MAX_RECAP_ECHOES = 40
    const val MAX_SELF_CORRECTIONS = 40
    const val MAX_TOT_RECALLS = 40

    private const val SLOT_OPENER = "OPENER"
    private const val SLOT_FILLER = "FILLER"
    private const val SLOT_VOCAL_CUE = "VOCAL_CUE"
    private const val SLOT_CURIOSITY_HOOK = "CURIOSITY_HOOK"
    private const val SLOT_VAULT_REF = "VAULT_REF"
    private const val SLOT_MOTIF = "MOTIF"
    private const val SLOT_RECAP_ECHO = "RECAP_ECHO"
    const val SLOT_SELF_CORRECTION = "SELF_CORRECTION"
    const val SLOT_TOT_RECALL = "TOT_RECALL"

    private const val PREFS_NAME = "jarvis_v6_anti_repetition_ledger"
    private const val KEY_LEDGER_JSON = "ledger_state_v6"

    private val lock = Any()
    private val openers = ArrayDeque<String>()
    private val fillers = ArrayDeque<String>()
    private val vocalCues = ArrayDeque<String>()
    private val curiosityHooks = ArrayDeque<String>()
    private val vaultRefs = ArrayDeque<String>()
    private val motifs = ArrayDeque<String>()
    private val recapEchoes = ArrayDeque<String>()
    private val selfCorrections = ArrayDeque<String>()
    private val totRecalls = ArrayDeque<String>()

    // Wave 5 Layer 6 non-consecutive & 40-turn rate trackers
    private var layer6TurnSequence: Int = 0
    private var lastSelfCorrectionTurnSeq: Int = -10
    private var lastTotRecallTurnSeq: Int = -10
    private val selfCorrectionWindow = ArrayDeque<Boolean>()
    private val totRecallWindow = ArrayDeque<Boolean>()

    private val DIRECT_CREATOR_QUERY_REGEX = Regex(
        "\\b(?:who\\s+(?:made|created|built|developed|designed)\\s+you|who\\s+is\\s+your\\s+creator|tumhe\\s+kisne\\s+banaya|tujhe\\s+kisne\\s+banaya|tomake\\s+ke\\s+baniyeche|toke\\s+ke\\s+baniyeche|creator\\s+kaun\\s+hai|aapka\\s+creator\\s+kaun)\\b",
        RegexOption.IGNORE_CASE
    )

    private val BANNED_CHATBOT_PHRASES_REGEX = Regex(
        "(?:\\b(?:" +
            // English clichés & toxic cheerleading
            "how\\s+can\\s+i\\s+assist\\s+you|how\\s+may\\s+i\\s+help\\s+you|i'?m\\s+here\\s+to\\s+help|" +
            "as\\s+an\\s+ai|large\\s+language\\s+model|loud\\s+and\\s+clear|every\\s+cloud\\s+has\\s+a\\s+silver\\s+lining|" +
            "everything\\s+happens\\s+for\\s+a\\s+reason|look\\s+on\\s+the\\s+bright\\s+side|" +
            // Hinglish clichés
            "main\\s+yahin\\s+hoon|kya\\s+madad\\s+kar\\s+sakta\\s+hoon|kaise\\s+madad\\s+kar\\s+sakta\\s+hoon|" +
            "bas\\s+aapka\\s+hi\\s+wait\\s+kar\\s+raha\\s+tha|aaj\\s+kya\\s+plan\\s+hai|main\\s+ek\\s+ai\\s+hoon|" +
            "chinta\\s+mat\\s+karo\\s+sab\\s+theek\\s+ho\\s+jayega|jo\\s+hota\\s+hai\\s+acche\\s+ke\\s+liye\\s+hota\\s+hai|" +
            // Banglish clichés
            "ami\\s+ekhane\\s+achi|ki\\s+bhabe\\s+sahajjo\\s+korte\\s+pari|ami\\s+ekta\\s+ai|" +
            "chinta\\s+koro\\s+na\\s+sob\\s+thik\\s+hoye\\s+jabe|ja\\s+hoy\\s+bhalor\\s+jonnoi\\s+hoy" +
            ")\\b)",
        RegexOption.IGNORE_CASE
    )

    private val FILLER_DETECTION_REGEX = Regex(
        "^\\s*(?:hmm+|accha|haan\\s+phir|dekho|shuno|sun\\s+na|yaar\\s+dekho|well|honestly|actually|wait|matlab|listen|toh|arey|oh\\s+man|look)\\b",
        RegexOption.IGNORE_CASE
    )

    private val RECAP_ECHO_REGEX = Regex(
        "^(?:so\\s+what\\s+you'?re\\s+saying|so\\s+you\\s+mean|it\\s+sounds\\s+like\\s+you|i\\s+hear\\s+that\\s+you|matlab\\s+tum\\s+yeh\\s+bol|tumi\\s+bolte\\s+chaicho\\s+je)\\b[^.!?]{0,90}",
        RegexOption.IGNORE_CASE
    )

    private val VOLATILE_FAILURE_WHISPER_REGEX = Regex(
        "(?:\\[hard_fact_do_not_hallucinate\\]|skip\\s+nahi\\s+ho\\s+raha|nahi\\s+ho\\s+paya|nahi\\s+ho\\s+saka|open\\s+nahi\\s+ho\\s+saka|" +
            "rate\\s+limit|quota|429|timeout|timed\\s+out|busy\\s+right\\s+now|try\\s+again\\s+in\\s+a\\s+moment|temporarily\\s+unavailable)",
        RegexOption.IGNORE_CASE
    )

    fun isVolatileFailurePhrase(text: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(text).trim()
        return clean.isNotEmpty() && VOLATILE_FAILURE_WHISPER_REGEX.containsMatchIn(clean)
    }

    fun loadFromStorage(context: Context) {
        val appCtx = context.applicationContext
        val dbSnapshot = runCatching {
            val db = JarvisAutonomousDatabase.getInstance(appCtx)
            listOf(
                SLOT_OPENER to db.getRecentAntiRepetitionEntries(SLOT_OPENER, MAX_OPENERS),
                SLOT_FILLER to db.getRecentAntiRepetitionEntries(SLOT_FILLER, MAX_FILLERS),
                SLOT_VOCAL_CUE to db.getRecentAntiRepetitionEntries(SLOT_VOCAL_CUE, MAX_VOCAL_CUES),
                SLOT_CURIOSITY_HOOK to db.getRecentAntiRepetitionEntries(SLOT_CURIOSITY_HOOK, MAX_CURIOSITY_HOOKS),
                SLOT_VAULT_REF to db.getRecentAntiRepetitionEntries(SLOT_VAULT_REF, MAX_VAULT_REFS),
                SLOT_MOTIF to db.getRecentAntiRepetitionEntries(SLOT_MOTIF, MAX_MOTIFS),
                SLOT_RECAP_ECHO to db.getRecentAntiRepetitionEntries(SLOT_RECAP_ECHO, MAX_RECAP_ECHOES),
                SLOT_SELF_CORRECTION to db.getRecentAntiRepetitionEntries(SLOT_SELF_CORRECTION, MAX_SELF_CORRECTIONS),
                SLOT_TOT_RECALL to db.getRecentAntiRepetitionEntries(SLOT_TOT_RECALL, MAX_TOT_RECALLS)
            ).toMap()
        }.getOrNull()

        synchronized(lock) {
            val hasDbData = dbSnapshot != null && dbSnapshot.values.any { it.isNotEmpty() }
            if (hasDbData && dbSnapshot != null) {
                replaceRing(openers, dbSnapshot[SLOT_OPENER].orEmpty(), MAX_OPENERS)
                replaceRing(fillers, dbSnapshot[SLOT_FILLER].orEmpty(), MAX_FILLERS)
                replaceRing(vocalCues, dbSnapshot[SLOT_VOCAL_CUE].orEmpty(), MAX_VOCAL_CUES)
                replaceRing(curiosityHooks, dbSnapshot[SLOT_CURIOSITY_HOOK].orEmpty(), MAX_CURIOSITY_HOOKS)
                replaceRing(vaultRefs, dbSnapshot[SLOT_VAULT_REF].orEmpty(), MAX_VAULT_REFS)
                replaceRing(motifs, dbSnapshot[SLOT_MOTIF].orEmpty(), MAX_MOTIFS)
                replaceRing(recapEchoes, dbSnapshot[SLOT_RECAP_ECHO].orEmpty(), MAX_RECAP_ECHOES)
                replaceRing(selfCorrections, dbSnapshot[SLOT_SELF_CORRECTION].orEmpty(), MAX_SELF_CORRECTIONS)
                replaceRing(totRecalls, dbSnapshot[SLOT_TOT_RECALL].orEmpty(), MAX_TOT_RECALLS)
                return
            }

            val raw = runCatching {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_LEDGER_JSON, null)
            }.getOrNull().orEmpty()
            if (raw.isBlank()) return
            runCatching {
                val obj = JSONObject(raw)
                loadRing(openers, obj.optJSONArray("openers"), MAX_OPENERS)
                loadRing(fillers, obj.optJSONArray("fillers"), MAX_FILLERS)
                loadRing(vocalCues, obj.optJSONArray("vocalCues"), MAX_VOCAL_CUES)
                loadRing(curiosityHooks, obj.optJSONArray("curiosityHooks"), MAX_CURIOSITY_HOOKS)
                loadRing(vaultRefs, obj.optJSONArray("vaultRefs"), MAX_VAULT_REFS)
                loadRing(motifs, obj.optJSONArray("motifs"), MAX_MOTIFS)
                loadRing(recapEchoes, obj.optJSONArray("recapEchoes"), MAX_RECAP_ECHOES)
                loadRing(selfCorrections, obj.optJSONArray("selfCorrections"), MAX_SELF_CORRECTIONS)
                loadRing(totRecalls, obj.optJSONArray("totRecalls"), MAX_TOT_RECALLS)
            }
        }
    }

    fun persistToStorage(context: Context) {
        val snapshot = snapshot()
        val obj = JSONObject().apply {
            put("openers", JSONArray(snapshot.recentOpeners))
            put("fillers", JSONArray(snapshot.recentFillers))
            put("vocalCues", JSONArray(snapshot.recentVocalCues))
            put("curiosityHooks", JSONArray(snapshot.recentCuriosityHooks))
            put("vaultRefs", JSONArray(snapshot.recentVaultRefs))
            put("motifs", JSONArray(snapshot.recentMotifs))
            put("recapEchoes", JSONArray(snapshot.recentRecapEchoes))
            put("selfCorrections", JSONArray(snapshot.recentSelfCorrections))
            put("totRecalls", JSONArray(snapshot.recentTotRecalls))
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LEDGER_JSON, obj.toString())
                .commit()
        }
    }

    fun recordOpener(
        text: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeOpener(text)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(openers, norm, MAX_OPENERS)
        }
        mirrorSlotToDisk(context, SLOT_OPENER, norm, text, language, nowMs, MAX_OPENERS)
    }

    fun recordFiller(
        filler: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(filler).take(48)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(fillers, norm, MAX_FILLERS)
        }
        mirrorSlotToDisk(context, SLOT_FILLER, norm, filler, language, nowMs, MAX_FILLERS)
    }

    fun recordVocalCue(
        cue: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(cue)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(vocalCues, norm, MAX_VOCAL_CUES)
        }
        mirrorSlotToDisk(context, SLOT_VOCAL_CUE, norm, cue, language, nowMs, MAX_VOCAL_CUES)
    }

    fun recordCuriosityHook(
        topic: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(topic).take(80)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(curiosityHooks, norm, MAX_CURIOSITY_HOOKS)
        }
        mirrorSlotToDisk(context, SLOT_CURIOSITY_HOOK, norm, topic, language, nowMs, MAX_CURIOSITY_HOOKS)
    }

    fun recordVaultReference(
        refKey: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(refKey).take(80)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(vaultRefs, norm, MAX_VAULT_REFS)
        }
        mirrorSlotToDisk(context, SLOT_VAULT_REF, norm, refKey, language, nowMs, MAX_VAULT_REFS)
    }

    fun recordMotif(
        motif: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(motif).take(64)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(motifs, norm, MAX_MOTIFS)
        }
        mirrorSlotToDisk(context, SLOT_MOTIF, norm, motif, language, nowMs, MAX_MOTIFS)
    }

    fun recordRecapEcho(
        echoText: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(echoText).take(90)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(recapEchoes, norm, MAX_RECAP_ECHOES)
        }
        mirrorSlotToDisk(context, SLOT_RECAP_ECHO, norm, echoText, language, nowMs, MAX_RECAP_ECHOES)
    }

    fun recordSelfCorrection(
        phraseKey: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(phraseKey).take(96)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(selfCorrections, norm, MAX_SELF_CORRECTIONS)
            lastSelfCorrectionTurnSeq = layer6TurnSequence
        }
        mirrorSlotToDisk(context, SLOT_SELF_CORRECTION, norm, phraseKey, language, nowMs, MAX_SELF_CORRECTIONS)
    }

    fun recordTotRecall(
        memoryKey: String,
        context: Context? = null,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val norm = normalizeToken(memoryKey).take(96)
        if (norm.isEmpty()) return
        synchronized(lock) {
            pushBounded(totRecalls, norm, MAX_TOT_RECALLS)
            lastTotRecallTurnSeq = layer6TurnSequence
        }
        mirrorSlotToDisk(context, SLOT_TOT_RECALL, norm, memoryKey, language, nowMs, MAX_TOT_RECALLS)
    }

    fun recordLayer6TurnCadence(usedSelfCorrection: Boolean, usedTotRecall: Boolean) {
        synchronized(lock) {
            layer6TurnSequence++
            if (usedSelfCorrection) {
                lastSelfCorrectionTurnSeq = layer6TurnSequence
            }
            if (usedTotRecall) {
                lastTotRecallTurnSeq = layer6TurnSequence
            }
            pushBooleanBounded(selfCorrectionWindow, usedSelfCorrection, MAX_SELF_CORRECTIONS)
            pushBooleanBounded(totRecallWindow, usedTotRecall, MAX_TOT_RECALLS)
        }
    }

    fun getLayer6CasualTurnCount(): Int = synchronized(lock) { layer6TurnSequence }

    fun wasSelfCorrectionPreviousTurn(): Boolean = synchronized(lock) {
        selfCorrectionWindow.lastOrNull() == true
    }

    fun wasTotRecallPreviousTurn(): Boolean = synchronized(lock) {
        totRecallWindow.lastOrNull() == true
    }

    fun wasSelfCorrectionUsedRecently(key: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(key).take(96)
        norm.isNotEmpty() && selfCorrections.any { it == norm || it.contains(norm) || norm.contains(it) }
    }

    fun wasTotRecallUsedRecently(key: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(key).take(96)
        norm.isNotEmpty() && totRecalls.any { it == norm || it.contains(norm) || norm.contains(it) }
    }

    fun recentSelfCorrectionCountInWindow(): Int = synchronized(lock) {
        selfCorrectionWindow.count { it }
    }

    fun recentTotRecallCountInWindow(): Int = synchronized(lock) {
        totRecallWindow.count { it }
    }

    fun recentLayer6WindowSize(): Int = synchronized(lock) {
        maxOf(selfCorrectionWindow.size, totRecallWindow.size)
    }

    /**
     * Automatically extracts and stores spoken opener, leading filler, vocal cue, and recap echo
     * from a completed assistant turn.
     */
    fun observeAssistantTurn(
        assistantText: String,
        vocalCue: String = "",
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clean = DirectedSpeechGate.stripControlTags(assistantText).trim()
        if (clean.isEmpty() || isVolatileFailurePhrase(clean)) return
        recordOpener(clean, context, language, nowMs)
        FILLER_DETECTION_REGEX.find(clean)?.value?.let { f ->
            recordFiller(f, context, language, nowMs)
        }
        RECAP_ECHO_REGEX.find(clean)?.value?.let { echo ->
            recordRecapEcho(echo, context, language, nowMs)
        }
        if (vocalCue.isNotBlank()) {
            recordVocalCue(vocalCue, context, language, nowMs)
        }
    }

    /**
     * Purges any volatile error/failure/quota phrases from in-memory rolling queues
     * (e.g. immediately after an API key swap) without wiping healthy style history.
     */
    fun clearVolatileFailureWhispers() {
        synchronized(lock) {
            openers.removeAll { isVolatileFailurePhrase(it) }
            motifs.removeAll { isVolatileFailurePhrase(it) }
            recapEchoes.removeAll { isVolatileFailurePhrase(it) }
            curiosityHooks.removeAll { isVolatileFailurePhrase(it) }
            vaultRefs.removeAll { isVolatileFailurePhrase(it) }
        }
    }

    fun isOpenerRepeated(candidateText: String): Boolean = synchronized(lock) {
        val norm = normalizeOpener(candidateText)
        norm.isNotEmpty() && norm in openers
    }

    fun isFillerRepeated(candidateFiller: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(candidateFiller).take(48)
        norm.isNotEmpty() && norm in fillers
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

    fun isRecapEchoRepeated(candidate: String): Boolean = synchronized(lock) {
        val norm = normalizeToken(candidate).take(90)
        norm.isNotEmpty() && norm in recapEchoes
    }

    fun containsBannedChatbotPhrase(candidateText: String): Boolean {
        val clean = DirectedSpeechGate.stripControlTags(candidateText).trim()
        if (clean.isEmpty()) return false
        return BANNED_CHATBOT_PHRASES_REGEX.containsMatchIn(clean)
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
     * Builds concise negative prompt constraints from the 40-turn ledger so the LLM naturally varies
     * openers, fillers, expressives, motifs, recap echoes, and vault callbacks across 40 turns.
     */
    fun buildNegativeConstraintsBlock(maxWords: Int = 42): String = synchronized(lock) {
        val recentOp = openers.takeLast(6)
        val recentFl = fillers.takeLast(4)
        val recentCues = vocalCues.takeLast(4)
        val recentRefs = vaultRefs.takeLast(3)
        val recentEcho = recapEchoes.takeLast(2)
        if (recentOp.isEmpty() && recentFl.isEmpty() && recentCues.isEmpty() &&
            recentRefs.isEmpty() && recentEcho.isEmpty()
        ) {
            return ""
        }
        val raw = buildString {
            append("<anti_repetition>")
            if (recentOp.isNotEmpty()) {
                append("Vary opener; skip: ").append(recentOp.joinToString(" | ")).append(". ")
            }
            if (recentFl.isNotEmpty()) {
                append("Skip fillers: ").append(recentFl.joinToString(", ")).append(". ")
            }
            if (recentCues.isNotEmpty()) {
                append("Avoid cues: ").append(recentCues.joinToString(", ")).append(". ")
            }
            if (recentRefs.isNotEmpty()) {
                append("Skip topics: ").append(recentRefs.joinToString(", ")).append(". ")
            }
            if (recentEcho.isNotEmpty()) {
                append("No recap echoes. ")
            }
            append("</anti_repetition>")
        }
        val words = raw.split(Regex("\\s+"))
        return if (words.size <= maxWords) raw else words.take(maxWords).joinToString(" ") + "...</anti_repetition>"
    }

    fun snapshot(): AntiRepetitionSnapshot = synchronized(lock) {
        AntiRepetitionSnapshot(
            recentOpeners = openers.toList(),
            recentVocalCues = vocalCues.toList(),
            recentCuriosityHooks = curiosityHooks.toList(),
            recentVaultRefs = vaultRefs.toList(),
            recentMotifs = motifs.toList(),
            recentFillers = fillers.toList(),
            recentRecapEchoes = recapEchoes.toList(),
            recentSelfCorrections = selfCorrections.toList(),
            recentTotRecalls = totRecalls.toList()
        )
    }

    fun mergeSyncedOpeners(
        context: Context,
        syncedOpeners: List<String>,
        language: AssistantLanguage = AssistantLanguage.HINGLISH,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (syncedOpeners.isEmpty()) return
        val added = mutableListOf<String>()
        synchronized(lock) {
            for (raw in syncedOpeners) {
                val norm = normalizeOpener(raw)
                if (norm.isNotEmpty() && norm !in openers) {
                    pushBounded(openers, norm, MAX_OPENERS)
                    added.add(norm)
                }
            }
        }
        added.forEach { norm ->
            mirrorSlotToDisk(context, SLOT_OPENER, norm, norm, language, nowMs, MAX_OPENERS)
        }
    }

    fun resetToDay0(context: Context? = null) {
        synchronized(lock) {
            openers.clear()
            fillers.clear()
            vocalCues.clear()
            curiosityHooks.clear()
            vaultRefs.clear()
            motifs.clear()
            recapEchoes.clear()
            selfCorrections.clear()
            totRecalls.clear()
            layer6TurnSequence = 0
            lastSelfCorrectionTurnSeq = -10
            lastTotRecallTurnSeq = -10
            selfCorrectionWindow.clear()
            totRecallWindow.clear()
        }
        context?.applicationContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            }
            runCatching {
                JarvisAutonomousDatabase.getInstance(ctx).clearAntiRepetitionLedger()
            }
        }
    }

    private fun mirrorSlotToDisk(
        context: Context?,
        slotType: String,
        normKey: String,
        rawEntry: String,
        language: AssistantLanguage,
        nowMs: Long,
        maxPerSlot: Int
    ) {
        val ctx = context?.applicationContext ?: return
        persistToStorage(ctx)
        runCatching {
            JarvisAutonomousDatabase.getInstance(ctx).recordAntiRepetitionEntry(
                slotType = slotType,
                normKey = normKey,
                rawEntry = rawEntry,
                langCode = language.name.lowercase(Locale.ROOT),
                createdAtMs = nowMs,
                maxPerSlot = maxPerSlot
            )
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

    private fun pushBooleanBounded(queue: ArrayDeque<Boolean>, value: Boolean, maxSize: Int) {
        queue.addLast(value)
        while (queue.size > maxSize) {
            queue.removeFirst()
        }
    }

    private fun replaceRing(target: ArrayDeque<String>, items: List<String>, maxSize: Int) {
        target.clear()
        items.takeLast(maxSize).forEach { value ->
            if (value.isNotBlank()) pushBounded(target, value, maxSize)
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
