package com.jarvis.assistant.hyperawareness

import androidx.annotation.Keep
import com.jarvis.assistant.data.AssistantLanguage
import com.jarvis.assistant.data.LanguageMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

@Keep
data class LanguageResolutionResult(
    val mode: LanguageMode,
    val activeRegister: AssistantLanguage,
    val switchedExplicitly: Boolean = false,
    val detectedDominantRegister: AssistantLanguage = activeRegister,
    val reason: String = "active_register"
)

/**
 * JARVIS V6 — 3-Language Native-Human Soul Engine (Hinglish / Banglish / English).
 *
 * Implements Override #1 (Hybrid 3-Language Control — `Auto` + `Strict Lock`):
 * - `LanguageMode.AUTO` (default register: Hinglish): dynamically switches per turn across
 *   Hinglish, Banglish, and English based on the dominant spoken/typed register while
 *   explicitly ignoring 2–3 borrowed English technical/everyday words (e.g. "API", "bug",
 *   "build", "server", "deploy", "code", "meeting") so mid-sentence mixing never triggers
 *   accidental language flips.
 * - `LanguageMode.HINGLISH_LOCK`, `LanguageMode.BANGLISH_LOCK`, `LanguageMode.ENGLISH_LOCK`:
 *   stays 100% locked to the selected register even if another speaker talks in a different
 *   language or mixes words—switching ONLY when Settings changes OR the user explicitly asks
 *   JARVIS to switch (e.g. "Banglish mein baat karo", "Switch to Hinglish", "Speak in English").
 *
 * Also enforces:
 * - Zero robotic/textbook phrases (bans Shuddh-Hindi, Sadhu Bengali, corporate AI English).
 * - Native colloquial micro-fillers per register.
 * - Voice Anti-Essay rule (1–3 crisp spoken sentences unless user asks for deep explanation).
 */
object LanguageSoulEngine {

    private val stateLock = Any()

    private val _modeFlow = MutableStateFlow(LanguageMode.AUTO)
    val modeFlow: StateFlow<LanguageMode> = _modeFlow.asStateFlow()

    private val _activeRegisterFlow = MutableStateFlow(AssistantLanguage.HINGLISH)
    val activeRegisterFlow: StateFlow<AssistantLanguage> = _activeRegisterFlow.asStateFlow()

    val currentMode: LanguageMode
        get() = _modeFlow.value

    val activeRegister: AssistantLanguage
        get() = _activeRegisterFlow.value

    // Borrowed English technical/everyday words ignored during Auto register scoring
    private val BORROWED_ENGLISH_WORDS = setOf(
        "api", "app", "android", "audio", "auto", "backend", "battery", "bluetooth", "branch",
        "browser", "bug", "build", "cache", "call", "camera", "chat", "chrome", "ci", "client",
        "cloud", "code", "commit", "compile", "config", "cpu", "crash", "css", "daemon", "data",
        "database", "debug", "deploy", "desktop", "device", "docker", "download", "driver",
        "email", "error", "file", "fix", "folder", "frame", "frontend", "game", "gemini", "git",
        "github", "gpu", "gradle", "hdmi", "http", "https", "ide", "image", "install", "internet",
        "ip", "java", "json", "keyboard", "kotlin", "lan", "laptop", "latency", "link", "linux",
        "live", "local", "log", "login", "mac", "meeting", "memory", "mic", "mobile", "mode",
        "model", "monitor", "mouse", "music", "network", "node", "note", "offline", "ok", "okay",
        "online", "os", "otp", "package", "patch", "pc", "pdf", "phone", "ping", "plan", "port",
        "power", "pr", "privacy", "project", "prompt", "push", "python", "qr", "ram", "react",
        "reboot", "release", "repo", "restart", "router", "run", "screen", "script", "search",
        "server", "session", "settings", "setup", "share", "shell", "shield", "signal", "socket",
        "software", "sql", "sqlite", "ssl", "status", "stream", "studio", "sync", "system", "tab",
        "task", "terminal", "test", "text", "thread", "time", "timer", "token", "tool", "tunnel",
        "ui", "update", "upload", "upi", "url", "usb", "user", "ux", "version", "video", "vision",
        "voice", "vpn", "vs", "vscode", "web", "websocket", "wifi", "window", "windows", "wss",
        "youtube", "zip", "jarvis", "bro", "sir", "boss", "pls", "please", "sorry", "thanks", "hello", "hi"
    )

    private val HINGLISH_MARKERS = setOf(
        "kya", "hai", "hain", "hoon", "hu", "nahi", "nhi", "mat", "karo", "kar", "karna", "karke",
        "mera", "meri", "mere", "tera", "teri", "tum", "tumhara", "aap", "aapka", "main", "mein",
        "mein", "se", "ko", "ka", "ki", "ke", "par", "pe", "bhai", "yaar", "arey", "arre", "acha",
        "accha", "theek", "thik", "suno", "sun", "bata", "batao", "bol", "bolo", "dekh", "dekho",
        "chalo", "chal", "abhi", "kal", "aaj", "raat", "subah", "shaam", "bahut", "bohot", "thoda",
        "zyada", "jyada", "kaise", "kaisa", "kaisi", "kahan", "kab", "kyun", "kyu", "kyunki",
        "lekin", "magar", "phir", "fir", "waise", "matlab", "samajh", "samjha", "pata", "lagta",
        "laga", "ho", "gaya", "gayi", "gaye", "raha", "rahi", "rahe", "tha", "thi", "hoga",
        "chahiye", "sakta", "sakti", "wala", "wali", "wale", "bhi", "toh", "hi", "ek", "do", "teen",
        "sab", "kuch", "koi", "yahan", "wahan", "idhar", "udhar", "paas", "baad", "pehle", "kaam",
        "din", "neend", "thak", "khush", "gussa", "dukhi", "mast", "sahi", "galat", "bilkul", "pakka"
    )

    private val BANGLISH_MARKERS = setOf(
        "ami", "tumi", "tui", "apni", "amar", "tomar", "tor", "apnar", "amader", "tomader",
        "ki", "keno", "kothay", "kokhon", "kemon", "kivabe", "kibhabe", "ke", "kake", "kar",
        "ache", "achhe", "achi", "achhi", "acho", "achho", "nei", "nai", "na", "noy", "hobe",
        "hocche", "hoye", "hoyeche", "holo", "chilo", "chhilo", "chilam", "korbo", "korchi",
        "korchhi", "koro", "koris", "kore", "korechi", "korlam", "korte", "kora", "jabo", "jacchi",
        "jao", "jawa", "eshechi", "ashbo", "ashchi", "bolo", "bolchi", "bolbo", "bol", "shono",
        "shun", "dekho", "dekhchi", "dekh", "bhalo", "valo", "kharap", "khub", "ektu", "onek",
        "ekhon", "akhon", "ajke", "aajke", "kalke", "raate", "shokale", "dupure", "shondhyay",
        "mane", "darao", "dara", "arey", "ar", "aar", "ebong", "kintu", "tahole", "tobe", "jodi",
        "karon", "tai", "shob", "sob", "kichu", "keu", "ekhane", "okhane", "sathe", "shathe",
        "theke", "jonno", "jnno", "niye", "diye", "hoye", "parbo", "parchi", "pari", "lagche",
        "laglo", "mone", "mon", "dada", "didi", "bhai", "bondhu", "bujhlam", "bujhechi", "bujhte",
        "thak", "thik", "ekdom", "darun", "fatafati", "osadharon", "klanto", "ghum", "kaj", "kaaj",
        "kotha", "bangla", "banglay", "banglish"
    )

    private val ENGLISH_MARKERS = setOf(
        "the", "is", "are", "was", "were", "have", "has", "had", "will", "would", "should",
        "could", "can", "cant", "cannot", "dont", "doesnt", "didnt", "wont", "im", "youre",
        "theyre", "weve", "ive", "you", "and", "for", "of", "to", "in", "on", "at", "by",
        "as", "but", "not", "it", "its", "we", "us", "our", "he", "she", "him", "her", "my",
        "be", "been", "being", "does", "did", "if", "then", "than", "just", "very", "more",
        "most", "some", "any", "all", "both", "each", "that", "this", "these", "those", "with",
        "from", "about", "into", "through", "during", "before", "after", "above", "below",
        "between", "because", "although", "though", "while", "where", "when", "what", "which",
        "who", "whom", "whose", "why", "how", "there", "their", "they", "them", "your", "yours",
        "mine", "ours", "myself", "yourself", "something", "nothing", "everything", "anything",
        "actually", "honestly", "basically", "probably", "definitely", "really", "think",
        "thought", "feel", "feeling", "want", "need", "know", "understand", "explain", "compare",
        "versus", "help", "tell", "show", "give", "make", "let", "life", "better", "best",
        "walk", "works", "working", "trying", "going", "doing", "today", "tomorrow", "yesterday",
        "morning", "evening", "tonight"
    )

    // Explicit language switch requests (honored in BOTH Auto and Strict Lock modes)
    private val EXPLICIT_BANGLISH_SWITCH_REGEX = Regex(
        "(?:\\b(?:switch|change|talk|speak|reply|chat)\\s+(?:to|in)\\s+(?:banglish|benglish|bangla|bengali)\\b|\\b(?:banglish|benglish|bangla|banglay|bengali)\\s+(?:mein|me|te|e)\\s+(?:baat|bol|bolo|kotha|reply)\\b|\\bbanglay\\s+kotha\\s+bolo\\b)",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_HINGLISH_SWITCH_REGEX = Regex(
        "(?:\\b(?:switch|change|talk|speak|reply|chat)\\s+(?:to|in)\\s+(?:hinglish|hindi)\\b|\\b(?:hinglish|hindi)\\s+(?:mein|me|te)\\s+(?:baat|bol|bolo|kotha|reply)\\b)",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_ENGLISH_SWITCH_REGEX = Regex(
        "(?:\\b(?:switch|change|talk|speak|reply|chat)\\s+(?:to|in)\\s+(?:pure\\s+)?english\\b|\\benglish\\s+(?:mein|me|te)\\s+(?:baat|bol|bolo|kotha|reply)\\b)",
        RegexOption.IGNORE_CASE
    )

    // Robotic/textbook phrases banned across all 3 registers
    private val ROBOTIC_TEXTBOOK_PHRASE_REGEX = Regex(
        "(?:main\\s+aapki\\s+kya\\s+sahayata\\s+kar\\s+sakta\\s+hoon|aapka\\s+swagat\\s+hai|kripaya\\s+pratiksha\\s+karein|apnar\\s+ki\\s+shahajyo\\s+korte\\s+pari|as\\s+an\\s+ai\\s+language\\s+model|how\\s+may\\s+i\\s+assist\\s+you\\s+today|certainly[,!]?\\s+i\\s+would\\s+be\\s+happy\\s+to\\s+help|i\\s+am\\s+here\\s+to\\s+assist\\s+you)",
        RegexOption.IGNORE_CASE
    )

    fun configureFromSettings(
        mode: LanguageMode,
        fallbackLanguage: AssistantLanguage = AssistantLanguage.HINGLISH
    ): LanguageResolutionResult = synchronized(stateLock) {
        _modeFlow.value = mode
        val resolved = mode.lockedLanguage ?: when (fallbackLanguage) {
            AssistantLanguage.HINGLISH,
            AssistantLanguage.BENGLISH,
            AssistantLanguage.ENGLISH -> _activeRegisterFlow.value
        }
        _activeRegisterFlow.value = resolved
        LanguageResolutionResult(
            mode = mode,
            activeRegister = resolved,
            switchedExplicitly = false,
            detectedDominantRegister = resolved,
            reason = if (mode.isStrictLock) "settings_strict_lock" else "settings_auto"
        )
    }

    /**
     * Resolves the active register for a user turn under the configured `LanguageMode`:
     * - Explicit switch request ("Banglish mein baat karo", "Switch to Hinglish", "Speak in English")
     *   ALWAYS switches the active register immediately (even in Strict Lock mode).
     * - In Strict Lock mode without explicit switch request: stays 100% locked.
     * - In Auto mode: detects dominant language while ignoring borrowed English technical words.
     */
    fun resolveForTurn(
        userText: String,
        configuredMode: LanguageMode = _modeFlow.value,
        currentRegister: AssistantLanguage = _activeRegisterFlow.value
    ): LanguageResolutionResult = synchronized(stateLock) {
        _modeFlow.value = configuredMode
        val clean = DirectedSpeechGate.stripControlTags(userText).trim()

        // 1. Check explicit switch request first (works in both Auto and Strict Lock)
        val explicitTarget = detectExplicitSwitchRequest(clean)
        if (explicitTarget != null) {
            _activeRegisterFlow.value = explicitTarget
            return LanguageResolutionResult(
                mode = configuredMode,
                activeRegister = explicitTarget,
                switchedExplicitly = true,
                detectedDominantRegister = explicitTarget,
                reason = "explicit_user_language_switch"
            )
        }

        // 2. Strict Lock stays 100% locked unless explicitly asked above
        val locked = configuredMode.lockedLanguage
        if (locked != null) {
            _activeRegisterFlow.value = locked
            return LanguageResolutionResult(
                mode = configuredMode,
                activeRegister = locked,
                switchedExplicitly = false,
                detectedDominantRegister = detectDominantRegister(clean, locked),
                reason = "strict_lock_enforced"
            )
        }

        // 3. Auto mode: detect dominant register ignoring borrowed English technical terms
        val detected = detectDominantRegister(clean, defaultRegister = currentRegister)
        _activeRegisterFlow.value = detected
        return LanguageResolutionResult(
            mode = configuredMode,
            activeRegister = detected,
            switchedExplicitly = false,
            detectedDominantRegister = detected,
            reason = "auto_dominant_register"
        )
    }

    fun detectExplicitSwitchRequest(text: String): AssistantLanguage? {
        if (text.isBlank()) return null
        return when {
            EXPLICIT_BANGLISH_SWITCH_REGEX.containsMatchIn(text) -> AssistantLanguage.BENGLISH
            EXPLICIT_HINGLISH_SWITCH_REGEX.containsMatchIn(text) -> AssistantLanguage.HINGLISH
            EXPLICIT_ENGLISH_SWITCH_REGEX.containsMatchIn(text) -> AssistantLanguage.ENGLISH
            else -> null
        }
    }

    /**
     * Detects dominant spoken/typed register across Hinglish, Banglish, and English while
     * explicitly ignoring borrowed English technical/everyday words so code-switched
     * sentences like "API build fail ho gaya yaar" stay HINGLISH and
     * "Docker build ta fail hoyeche dada" stay BENGLISH.
     */
    fun detectDominantRegister(
        text: String,
        defaultRegister: AssistantLanguage = AssistantLanguage.HINGLISH
    ): AssistantLanguage {
        val clean = text.trim()
        if (clean.isEmpty()) return defaultRegister

        // Script checks: Bengali script -> Banglish; Devanagari -> Hinglish
        if (clean.any { it in '\u0980'..'\u09FF' }) return AssistantLanguage.BENGLISH
        if (clean.any { it in '\u0900'..'\u097F' }) return AssistantLanguage.HINGLISH

        val tokens = clean
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z'\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }

        if (tokens.isEmpty()) return defaultRegister

        var hinglishScore = 0
        var banglishScore = 0
        var englishScore = 0

        for (rawTok in tokens) {
            val tok = rawTok.replace("'", "")
            if (tok in BORROWED_ENGLISH_WORDS) continue
            val isHin = tok in HINGLISH_MARKERS
            val isBan = tok in BANGLISH_MARKERS
            val isEng = tok in ENGLISH_MARKERS

            when {
                isBan && !isHin -> banglishScore += 3
                isHin && !isBan -> hinglishScore += 3
                isBan && isHin -> {
                    banglishScore += 1
                    hinglishScore += 1
                }
                isEng -> englishScore += 2
            }
        }

        return when {
            banglishScore > hinglishScore && banglishScore >= 3 -> AssistantLanguage.BENGLISH
            hinglishScore > banglishScore && hinglishScore >= 3 -> AssistantLanguage.HINGLISH
            // If user wrote clearly native English without Hinglish/Banglish markers
            englishScore >= 4 && hinglishScore == 0 && banglishScore == 0 -> AssistantLanguage.ENGLISH
            // Keep existing register when input is short/ambiguous or purely borrowed tech terms
            else -> defaultRegister
        }
    }

    fun containsRoboticTextbookPhrase(text: String): Boolean {
        if (text.isBlank()) return false
        return ROBOTIC_TEXTBOOK_PHRASE_REGEX.containsMatchIn(text)
    }

    fun naturalMicroFillersFor(register: AssistantLanguage): List<String> = when (register) {
        AssistantLanguage.HINGLISH -> listOf("hmm", "accha", "matlab", "arey", "suno")
        AssistantLanguage.BENGLISH -> listOf("hmm", "accha", "mane", "arey", "darao", "shono")
        AssistantLanguage.ENGLISH -> listOf("hmm", "wait", "honestly", "oh right")
    }

    fun buildRegisterSoulDirective(
        mode: LanguageMode = _modeFlow.value,
        register: AssistantLanguage = _activeRegisterFlow.value,
        isVoiceSurface: Boolean = false
    ): String {
        val fillers = naturalMicroFillersFor(register).joinToString(" / ")
        val registerLabel = when (register) {
            AssistantLanguage.HINGLISH -> "Hinglish"
            AssistantLanguage.BENGLISH -> "Banglish"
            AssistantLanguage.ENGLISH -> "English"
        }
        val modeNote = if (mode.isStrictLock) {
            "STRICT LANGUAGE LOCK ($registerLabel): stay 100% in $registerLabel unless the user explicitly asks to switch languages."
        } else {
            "AUTO 3-LANGUAGE REGISTER (Active: $registerLabel): match the user's dominant register seamlessly; ignore 2-3 borrowed English tech words."
        }
        val styleRule = when (register) {
            AssistantLanguage.HINGLISH ->
                "Speak natural urban colloquial Hinglish (Roman script). ZERO Shuddh-Hindi or robotic translations. Natural fillers: $fillers."
            AssistantLanguage.BENGLISH ->
                "Speak natural urban colloquial Banglish (Roman script, Kolkata/Bengal friend cadence). ZERO Sadhu Bengali or textbook phrasing. Natural fillers: $fillers."
            AssistantLanguage.ENGLISH ->
                "Speak warm, crisp, natural conversational English with contractions. ZERO corporate AI clichés ('Certainly!', 'How may I assist you'). Natural fillers: $fillers."
        }
        val voiceRule = if (isVoiceSurface) {
            " VOICE ANTI-ESSAY: keep replies to 1-3 crisp spoken sentences unless the user explicitly asks for a deep breakdown."
        } else {
            ""
        }
        return "<language_soul>$modeNote $styleRule$voiceRule</language_soul>"
    }

    fun buildOneSoulSyncPayload(): Map<String, String> = synchronized(stateLock) {
        mapOf(
            "language_mode" to _modeFlow.value.wireValue,
            "active_register" to _activeRegisterFlow.value.name
        )
    }

    fun applyRemoteOneSoulSync(languageModeWire: String?, activeRegisterName: String?) = synchronized(stateLock) {
        val parsedMode = LanguageMode.fromWire(languageModeWire)
        _modeFlow.value = parsedMode
        val locked = parsedMode.lockedLanguage
        if (locked != null) {
            _activeRegisterFlow.value = locked
        } else if (!activeRegisterName.isNullOrBlank()) {
            val parsedReg = runCatching { AssistantLanguage.valueOf(activeRegisterName.trim().uppercase(Locale.ROOT)) }
                .getOrNull()
            if (parsedReg != null) {
                _activeRegisterFlow.value = parsedReg
            }
        }
    }

    fun resetToDay0() = synchronized(stateLock) {
        _modeFlow.value = LanguageMode.AUTO
        _activeRegisterFlow.value = AssistantLanguage.HINGLISH
    }
}
