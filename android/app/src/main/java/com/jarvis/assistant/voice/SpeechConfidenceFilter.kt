package com.jarvis.assistant.voice

import java.util.Locale

/**
 * Pure JVM-testable Hinglish / Benglish / English filler-noise, music-lyric, and
 * background-media utterance admission filter ported from the pre-Wave-1
 * `src/lib/speechConfidence.ts` voice intelligence module.
 *
 * Guarantees:
 * - Zero Android framework dependencies (100% JVM unit-testable).
 * - Background songs, TV lyrics, YouTube/Reels boilerplate, and pure filler bursts
 *   are rejected cleanly.
 * - Real short urgent commands ("stop", "ruko", "band karo", "haan call karo", etc.)
 *   always pass immediately.
 * - Negation ALWAYS overrides confirmation (Engineering Law 6).
 */
object SpeechConfidenceFilter {

    private val PURE_FILLER_NOISE_RE = Regex(
        "^(?:uh+|um+|er+|err+|ah+|eh+|oh+|hm+|hmm+|mm+|shh+|tsk+|mhm+)[\\s.!?,।]*$",
        RegexOption.IGNORE_CASE
    )

    private val MUSIC_LYRIC_NOISE_RE = Regex(
        "^(?:\\[music\\]|\\(music\\)|♪+|music|(?:(?:la+|na+|da+|oh+|ah+|mm+|hm+|yeah+|ooh+)\\s+){1,8}(?:la+|na+|da+|oh+|ah+|mm+|hm+|yeah+|ooh+))[\\s.!?,।]*$",
        RegexOption.IGNORE_CASE
    )

    private val URGENT_STOP_CONTROL_RE = Regex(
        "(?:^(?:stop|ruko|roko|band\\s+karo|band\\s+kar\\s+do|chup|quiet|cancel|abort|pause|thamao|bondho\\s+koro|रोको|रुको|बंद\\s+करो|চুপ|থামাও|বন্ধ\\s+করো)[\\s.!?,।]*$|" +
            "\\b(?:stop\\s+(?:it|now|jarvis|listening|speaking|talking)|ruko\\s+jarvis|band\\s+karo\\s+jarvis|chup\\s+ho\\s+jao)\\b)",
        RegexOption.IGNORE_CASE
    )

    // Wake phrase matcher supporting English, Hinglish Roman, Hindi Devanagari, and Bengali script
    val WAKE_PHRASE_MULTILINGUAL_RE = Regex(
        "(?:\\b(?:hey\\s+jarvis|hi\\s+jarvis|hello\\s+jarvis|ok(?:ay)?\\s+jarvis|yo\\s+jarvis|oye\\s+jarvis|suno\\s+jarvis|hey\\s+javis|hey\\s+jarwis|jarvis|jarvish|jarves|jarvice|jarwis|javis)\\b|" +
            "(?:^|[\\s,.:;!?-])(?:हे\\s+जार्विस|हाय\\s+जार्विस|सुनो\\s+जार्विस|ओए\\s+जार्विस|जार्विस|जार्विश|जर्विस|হে\\s+জার্ভিস|হাই\\s+জার্ভিস|জার্ভিস)(?=$|[\\s,.:;!?-]))[\\s,.:;!?-]*(.*)",
        RegexOption.IGNORE_CASE
    )

    private val STRONG_DEVICE_INTENT_RE = Regex(
        "(?:\\b(?:jarvis|jarvish|jarves|jarwis|whatsapp|instagram|insta|telegram|tele|youtube|yt|hotstar|jiohotstar|jiocinema|sonyliv|zee5|vlc|spotify|netflix|prime|mx\\s*player|chrome|bgmi|flashlight|torch|brightness|battery|screenshot|bluetooth|wifi|dnd|timer|alarm|fullscreen|full\\s*screen|subtitle|subtitles|captions|pip|scroll|swipe|unmute|rewind|replay|dubara|vc|video\\s+call|reels|reel|kholo|khol|karo|kardo|bhejo|bhej|bajao|lagao|band|chalu|chalao|ghatao|badhao|dikhao|padho|sunao|dhundo|dabao|likho|roko|ruko|koro|kore\\s+dao|agla|pichla|awaz|awaaz|tez|dheere|neeche|niche|upar|wapas|samay|mausam)\\b|" +
            "(?:^|[\\s,.:;!?-])(?:खोलो|करो|कर\\s*दो|भेजो|बजाओ|लगाओ|बंद|चालू|बोलो|बताओ|रोको|आवाज|वॉल्यूम|कॉल|वीडियो|व्हाट्सएप|यूट्यूब|इंस्टाग्राम|टेलीग्राम|टेलिग्राम|हॉटस्टार|जियोहॉटस्टार|वीएलसी|रील|रील्स|स्टेटस|अगला|पिछला|स्क्रॉल|स्किप|फॉरवर्ड|रिवाइंड|प्ले|पॉज|म्यूट|अनम्यूट|कम|ज्यादा|तेज|धीरे|बढ़ाओ|घटाओ|चलाओ|दिखाओ|सुनो|पढ़ो|मैसेज|सर्च|ढूंढो|टाइमर|अलार्म|टॉर्च|फ्लैशलाइट|ब्राइटनेस|बैटरी|स्क्रीनशॉट|कैमरा|बैक|होम|समय|मौसम|হ্যালো|কল|খোলো|করো|পাঠাও|থামাও|বাড়াও|কমাও|ভিডিও|হোয়াটসঅ্যাপ|ইনস্টাগ্রাম|টেলিগ্রাম|ইউটিউব|হটস্টার|রিল|স্ট্যাটাস|বন্ধ|চালু|পজ|প্লে|মিউট|ভলিউম|আওয়াজ|পরের|আগের|স্ক্রল|মেসেজ|সার্চ|সময়|আবহাওয়া|ফ্ল্যাশলাইট|টর্চ|ব্রাইটনেস|স্ক্রিনশট|ব্যাটারি)(?=$|[\\s,.:;!?-]))",
        RegexOption.IGNORE_CASE
    )

    private val COMMAND_COHERENCE_RE = Regex(
        "(?:\\b(?:jarvis|jarvish|jarves|jarwis|call|phone|video|vc|whatsapp|instagram|insta|telegram|tele|sms|message|msg|reply|youtube|yt|hotstar|jiohotstar|jiocinema|sonyliv|zee5|vlc|spotify|netflix|prime|mx\\s*player|status|reel|reels|story|stories|shorts|subtitle|subtitles|caption|captions|pip|speed|quality|aage|piche|peeche|alarm|timer|camera|photo|chrome|bgmi|settings|flashlight|torch|volume|awaz|awaaz|sound|tez|dheere|slow|fast|brightness|battery|screenshot|screen|open|close|play|pause|stop|resume|mute|unmute|next|previous|prev|agla|pichla|skip|forward|rewind|replay|dubara|repeat|like|unlike|share|save|search|find|dhundo|batao|send|set|turn|scroll|swipe|niche|neeche|upar|back|home|fullscreen|full\\s*screen|exit|wapas|click|tap|dabao|type|likho|lock|unlock|dnd|wifi|bluetooth|music|song|gana|gaana|kholo|khol|karo|kardo|bhejo|bhej|bajao|lagao|band|chalu|chalao|ghatao|badhao|kam|zyada|jyada|dikhao|padho|sunao|suno|roko|ruko|time|samay|weather|mausam)\\b|" +
            "(?:^|[\\s,.:;!?-])(?:खोलो|करो|कर\\s*दो|भेजो|बजाओ|लगाओ|बंद|चालू|बोलो|बताओ|रोको|आवाज|वॉल्यूम|कॉल|वीडियो|व्हाट्सएप|यूट्यूब|इंस्टाग्राम|टेलीग्राम|टेलिग्राम|हॉटस्टार|जियोहॉटस्टार|वीएलसी|रील|रील्स|स्टेटस|अगला|पिछला|स्क्रॉल|स्किप|फॉरवर्ड|रिवाइंड|प्ले|पॉज|म्यूट|अनम्यूट|कम|ज्यादा|तेज|धीरे|बढ़ाओ|घटाओ|चलाओ|दिखाओ|सुनो|पढ़ो|मैसेज|सर्च|ढूंढो|टाइमर|अलार्म|टॉर्च|फ्लैशलाइट|ब्राइटनेस|बैटरी|स्क्रीनशॉट|कैमरा|बैक|होम|समय|मौसम|হ্যালো|কল|খোলো|করো|পাঠাও|থামাও|বাড়াও|কমাও|ভিডিও|হোয়াটসঅ্যাপ|ইনস্টাগ্রাম|টেলিগ্রাম|ইউটিউব|হটস্টার|রিল|স্ট্যাটাস|বন্ধ|চালু|পজ|প্লে|মিউট|ভলিউম|আওয়াজ|পরের|আগের|স্ক্রল|মেসেজ|সার্চ|সময়|আবহাওয়া|ফ্ল্যাশলাইট|টর্চ|ব্রাইটনেস|স্ক্রিনশট|ব্যাটারি)(?=$|[\\s,.:;!?-]))",
        RegexOption.IGNORE_CASE
    )

    private val ENGLISH_IMPERATIVE_LEAD_RE = Regex(
        "^(?:please\\s+)?(?:open|close|play|pause|stop|mute|unmute|call|video\\s+call|message|text|send|set|turn\\s+(?:on|off|up|down)|increase|decrease|lower|raise|skip|forward|rewind|replay|scroll|swipe|go\\s+back|navigate\\s+back|lock|unlock|take\\s+a?\\s*screenshot|check\\s+(?:my\\s+)?battery)\\b",
        RegexOption.IGNORE_CASE
    )

    private val MEDIA_PHRASE_FALSE_POSITIVE_RE = Regex(
        "\\b(?:welcome\\s+back|come\\s+back|call\\s+me|subscribe\\s+(?:to|now)|like\\s+(?:and|&)\\s+(?:share|subscribe|comment)|thank\\s+you\\s+for\\s+watching)\\b",
        RegexOption.IGNORE_CASE
    )

    private val DIRECT_SHORT_QUESTION_RE = Regex(
        "(?:^(?:what|who|when|where|why|how|which|tell\\s+me|kya|kaise|kaun|kab|kaha|kitna|kitne|batao|bata|bolo|ki\\s+korbo|kothay|kemon)\\b|" +
            "(?:^|\\s)(?:क्या|कैसे|कौन|कब|कहां|कहाँ|कितना|कितने|बताओ|की|কি|কেমন|কখন|কোথায়|কত|বলো)(?=$|\\s))",
        RegexOption.IGNORE_CASE
    )

    private val NEGATIVE_CANCEL_RE = Regex(
        "(?:^(?:no|nope|nah|cancel|stop|abort|don't|dont|never\\s*mind|leave\\s+it|nahi|nai|naa|mat\\s+karo|mat\\s+band\\s+karo|rehne\\s+do|chhod\\s+do|ruko|thak|bondho\\s+koro\\s+na|lagbe\\s+na|না|থাক|নাহ|नहीं|मत\\s+करो|रहने\\s+दो)[\\s.!?,।]*$|" +
            "\\b(?:no\\s+don't|no\\s+cancel|nahi\\s+karna|mat\\s+karo|mat\\s+bhejo|rehne\\s+do|cancel\\s+karo|cancel\\s+it|don't\\s+close|do\\s+not\\s+close|don't\\s+clear)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val AFFIRMATIVE_CONFIRM_RE = Regex(
        "^(?:please\\s+)?(?:yes|yeah|yep|yup|sure|confirm|confirmed|go\\s+ahead|proceed|do\\s+it|ok|okay|alright|haan|haa|ha|han|ji|hanji|haan\\s+ji|bilkul|theek\\s+hai|thik\\s+hai|kar\\s+do|kardo|karo|band\\s+kar\\s+do|band\\s+karo|clear\\s+kar\\s+do|clear\\s+karo|close\\s+kar\\s+do|close\\s+karo|bhej\\s+do|bhejo|call\\s+karo|chalao|hyan|ha\\s+koro|koro|kore\\s+dao|bondho\\s+koro|bondho\\s+kore\\s+dao|thik\\s+ache|হ্যাঁ|হ্যাঁ\\s+করো|করে\\s+দাও|বন্ধ\\s+করো|हाँ|हां|जी|हाँ\\s+जी|ठीक\\s+है|कर\\s+दो|बंद\\s+कर\\s+दो|क्लियर\\s+कर\\s+दो|भेज\\s+दो)[\\s.!?,।]*$",
        RegexOption.IGNORE_CASE
    )

    private val AFFIRMATIVE_INLINE_RE = Regex(
        "(?:\\b(?:yes|yeah|yep|confirm|go\\s+ahead|proceed|haan|hanji|bilkul|kardo|kar\\s+do|band\\s+kar\\s+do|clear\\s+kar\\s+do|close\\s+kar\\s+do|bhej\\s+do|hyan|kore\\s+dao|bondho\\s+koro|bondho\\s+kore\\s+dao)\\b|" +
            "(?:^|[\\s,.:;!?-])(?:হ্যাঁ|বন্ধ\\s+করো|हाँ|हां|कर\\s+दो|बंद\\s+कर\\s+दो)(?=$|[\\s,.:;!?-]))",
        RegexOption.IGNORE_CASE
    )

    private val MEANINGFUL_CHAR_RE = Regex("[a-zA-Z0-9\\u0900-\\u097F\\u0980-\\u09FF]")
    private val MULTI_WS_RE = Regex("\\s+")

    fun countMeaningfulChars(text: String): Int = MEANINGFUL_CHAR_RE.findAll(text).count()

    fun isLikelyBackgroundMusicHallucination(text: String): Boolean {
        val cleaned = text.replace(MULTI_WS_RE, " ").trim()
        if (cleaned.isEmpty()) return true
        return PURE_FILLER_NOISE_RE.matches(cleaned) || MUSIC_LYRIC_NOISE_RE.matches(cleaned)
    }

    fun isUrgentStopOrControlCommand(text: String): Boolean {
        val cleaned = text.replace(MULTI_WS_RE, " ").trim()
        if (cleaned.isEmpty()) return false
        return URGENT_STOP_CONTROL_RE.containsMatchIn(cleaned)
    }

    fun isCoherentVoiceCommand(text: String): Boolean {
        val cleaned = text.replace(MULTI_WS_RE, " ").trim()
        if (cleaned.isEmpty()) return false
        return COMMAND_COHERENCE_RE.containsMatchIn(cleaned) ||
            WAKE_PHRASE_MULTILINGUAL_RE.containsMatchIn(cleaned)
    }

    fun isNegativeCancelUtterance(text: String): Boolean {
        val cleaned = text.replace(MULTI_WS_RE, " ").trim()
        if (cleaned.isEmpty()) return false
        return NEGATIVE_CANCEL_RE.containsMatchIn(cleaned)
    }

    fun isAffirmativeConfirmationUtterance(text: String): Boolean {
        val cleaned = text.replace(MULTI_WS_RE, " ").trim()
        if (cleaned.isEmpty()) return false
        // Law 6: Negation ALWAYS overrides confirmation ("haan mat bhejo" -> CANCEL)
        if (NEGATIVE_CANCEL_RE.containsMatchIn(cleaned)) return false
        return AFFIRMATIVE_CONFIRM_RE.matches(cleaned) ||
            (cleaned.length <= 56 && AFFIRMATIVE_INLINE_RE.containsMatchIn(cleaned))
    }

    /**
     * Wake-word-free universal utterance admission gate:
     * - Rejects empty filler bursts and music-lyric hallucinations (`"uh"`, `"hmm"`, `"la la la"`, `"[music]"`).
     * - Immediately accepts urgent stop/control commands (`"stop"`, `"ruko"`, `"band karo"`, `"haan call karo"`).
     * - In quiet rooms, accepts commands, questions, and natural speech (>= 2 meaningful chars).
     * - While media is playing or ambient noise is high, rejects YouTube/Reels boilerplate and long
     *   monologues (> 14 words) lacking an explicit JARVIS wake prefix.
     */
    fun shouldAcceptBackgroundUtterance(
        text: String,
        mediaActive: Boolean = false,
        isHighNoise: Boolean = false,
        confidence: Float = 1.0f,
        hasExplicitConfidence: Boolean = false,
        withinRecentInteraction: Boolean = false,
        rawTranscript: String = ""
    ): Boolean {
        val cleaned = text.replace(MULTI_WS_RE, " ").trim()
        if (cleaned.isEmpty() || isLikelyBackgroundMusicHallucination(cleaned)) {
            return false
        }

        // Urgent stop/cancel/control commands ALWAYS pass immediately even under media/noise
        if (isUrgentStopOrControlCommand(cleaned)) {
            return true
        }

        val noisyOrMedia = mediaActive || isHighNoise
        val raw = rawTranscript.ifBlank { cleaned }.trim()
        val hasExplicitJarvisName = WAKE_PHRASE_MULTILINGUAL_RE.containsMatchIn(raw)
        val words = cleaned.split(MULTI_WS_RE).filter { it.isNotEmpty() }
        val wordCount = words.size
        val hasActionIntent = COMMAND_COHERENCE_RE.containsMatchIn(cleaned)
        val hasAffirmOrCancel =
            isAffirmativeConfirmationUtterance(cleaned) || NEGATIVE_CANCEL_RE.containsMatchIn(cleaned)

        if (!noisyOrMedia) {
            if (countMeaningfulChars(cleaned) < 2) return false
            if (wordCount <= 1 &&
                !hasExplicitJarvisName &&
                !hasActionIntent &&
                !hasAffirmOrCancel &&
                hasExplicitConfidence &&
                confidence < 0.52f
            ) {
                return false
            }
            return true
        }

        if (hasExplicitJarvisName) {
            return true
        }

        if (withinRecentInteraction && hasAffirmOrCancel) {
            return true
        }

        if (MEDIA_PHRASE_FALSE_POSITIVE_RE.containsMatchIn(cleaned)) {
            return false
        }

        if (wordCount > 14) {
            return false
        }

        val hasStrongDeviceCue = STRONG_DEVICE_INTENT_RE.containsMatchIn(cleaned)
        val startsWithCommandVerb = ENGLISH_IMPERATIVE_LEAD_RE.containsMatchIn(cleaned)

        val acceptedMediaCommand =
            hasStrongDeviceCue ||
                (hasActionIntent && wordCount <= 5) ||
                (startsWithCommandVerb && wordCount <= 8)

        if (!acceptedMediaCommand) {
            val isShortDirectQuestion =
                DIRECT_SHORT_QUESTION_RE.containsMatchIn(cleaned) &&
                    wordCount in 2..8 &&
                    (!hasExplicitConfidence || confidence >= 0.76f)
            if (!isShortDirectQuestion) {
                return false
            }
        }

        if (wordCount == 1 && hasExplicitConfidence && confidence < 0.68f) {
            return false
        }

        return true
    }

    /**
     * Convenience wrapper for user-input live transcript admission: rejects pure filler bursts
     * and music-lyric hallucinations while passing real queries, confirmations, and urgent commands.
     */
    fun shouldAdmitUserTranscript(text: String, mediaActive: Boolean = false): Boolean {
        val normalized = text.replace(MULTI_WS_RE, " ").trim()
        if (normalized.isEmpty()) return false
        if (isUrgentStopOrControlCommand(normalized)) return true
        if (isLikelyBackgroundMusicHallucination(normalized)) return false
        if (isAffirmativeConfirmationUtterance(normalized) || isNegativeCancelUtterance(normalized)) return true
        if (mediaActive) {
            return shouldAcceptBackgroundUtterance(
                text = normalized,
                mediaActive = true
            )
        }
        return countMeaningfulChars(normalized.lowercase(Locale.ROOT)) >= 2
    }
}
