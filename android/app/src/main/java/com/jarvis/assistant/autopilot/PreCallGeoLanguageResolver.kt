package com.jarvis.assistant.autopilot

import android.content.Context
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import org.json.JSONObject
import java.util.Locale

data class PreCallRegionResolution(
    val rawPhoneNumber: String,
    val normalizedNumber: String,
    val countryIso: String,
    val telecomCircle: String,
    val languageCode: String,
    val languageLabel: String,
    val resolutionSource: String, // "EXPLICIT_OVERRIDE" | "LEARNED_CONTACT_DB" | "TELECOM_CIRCLE_GEO"
    val preferredSimSlot: Int = 0,
    val isBilingualCircle: Boolean = false,
    val preWarmedVoiceProfile: String = "jarvis-original-neural-${languageCode.lowercase(Locale.ROOT)}"
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("rawPhoneNumber", rawPhoneNumber)
            put("normalizedNumber", normalizedNumber)
            put("countryIso", countryIso)
            put("telecomCircle", telecomCircle)
            put("languageCode", languageCode)
            put("resolvedLanguageCode", languageCode)
            put("languageLabel", languageLabel)
            put("resolutionSource", resolutionSource)
            put("preferredSimSlot", preferredSimSlot)
            put("isBilingualCircle", isBilingualCircle)
            put("preWarmedVoiceProfile", preWarmedVoiceProfile)
        }
    }
}

/**
 * Offline-First Pre-Call Geo-Location & Telecom Circle Language Resolver.
 *
 * Timing: Executed immediately when an incoming call starts RINGING or before DIALING an outbound
 * call — strictly BEFORE the call reaches STATE_ACTIVE.
 *
 * Combines Google's libphonenumber (PhoneNumberOfflineGeocoder) with an embedded Indian Telecom
 * Circle Mobile Series & STD Code Lookup Table so regional language resolution completes in < 2ms
 * 100% offline.
 */
object PreCallGeoLanguageResolver {

    private val phoneUtil: PhoneNumberUtil by lazy { PhoneNumberUtil.getInstance() }
    private val offlineGeocoder: PhoneNumberOfflineGeocoder by lazy {
        PhoneNumberOfflineGeocoder.getInstance()
    }

    /**
     * Resolves the geographic telecom circle and opening language prior to call pickup.
     *
     * Priority Hierarchy:
     * 1. Explicit User Override (Outbound calls where user explicitly requested a language)
     * 2. Learned Contact Preference (from SQLCipher Caller Intelligence DB)
     * 3. Telecom Circle / Region Auto-Mapping (with Hindi default for bilingual circles like
     *    Mumbai/Maharashtra & Assam unless contact prefers regional)
     */
    @JvmStatic
    fun resolvePreCallRegionAndLanguage(
        context: Context,
        phoneNumberRaw: String,
        explicitLanguageOverride: String? = null
    ): PreCallRegionResolution {
        val normalized = normalizePhoneNumber(phoneNumberRaw)
        val db = JarvisAutonomousDatabase.getInstance(context.applicationContext)
        val contactMemory = db.getContactLanguagePreference(normalized)

        val (countryIso, circleName) = detectCountryAndTelecomCircle(phoneNumberRaw, normalized)
        val effectiveCircle = contactMemory?.telecomCircle?.ifEmpty { circleName } ?: circleName
        val rememberedSim = contactMemory?.lastUsedSimSlot ?: 0
        val bilingual = isBilingualTelecomCircle(effectiveCircle)

        // Priority 1: Explicit User Override
        val explicitCode = normalizeLanguageInput(explicitLanguageOverride)
        if (explicitCode.isNotEmpty()) {
            return PreCallRegionResolution(
                rawPhoneNumber = phoneNumberRaw,
                normalizedNumber = normalized,
                countryIso = countryIso,
                telecomCircle = effectiveCircle,
                languageCode = explicitCode,
                languageLabel = languageLabelForCode(explicitCode),
                resolutionSource = "EXPLICIT_OVERRIDE",
                preferredSimSlot = rememberedSim,
                isBilingualCircle = bilingual
            )
        }

        // Priority 2: Learned Contact Preference in Caller Intelligence DB
        val learnedCode = normalizeLanguageInput(contactMemory?.confirmedLanguageCode)
        if (learnedCode.isNotEmpty()) {
            return PreCallRegionResolution(
                rawPhoneNumber = phoneNumberRaw,
                normalizedNumber = normalized,
                countryIso = countryIso,
                telecomCircle = effectiveCircle,
                languageCode = learnedCode,
                languageLabel = languageLabelForCode(learnedCode),
                resolutionSource = "LEARNED_CONTACT_DB",
                preferredSimSlot = rememberedSim,
                isBilingualCircle = bilingual
            )
        }

        // Priority 3: Telecom Circle / Region Auto-Mapping
        val circleLangCode = mapTelecomCircleToLanguage(countryIso, effectiveCircle)
        return PreCallRegionResolution(
            rawPhoneNumber = phoneNumberRaw,
            normalizedNumber = normalized,
            countryIso = countryIso,
            telecomCircle = effectiveCircle,
            languageCode = circleLangCode,
            languageLabel = languageLabelForCode(circleLangCode),
            resolutionSource = "TELECOM_CIRCLE_GEO",
            preferredSimSlot = rememberedSim,
            isBilingualCircle = bilingual
        )
    }

    @JvmStatic
    fun normalizePhoneNumber(raw: String?): String {
        val trimmed = raw?.trim() ?: ""
        if (trimmed.isEmpty()) return ""
        val digitsOnly = trimmed.replace(Regex("[^0-9+]"), "")
        val pureDigits = digitsOnly.removePrefix("+")
        return when {
            pureDigits.length == 12 && pureDigits.startsWith("91") -> "+$pureDigits"
            pureDigits.length == 11 && pureDigits.startsWith("0") -> "+91${pureDigits.substring(1)}"
            pureDigits.length == 10 && pureDigits[0] in '6'..'9' -> "+91$pureDigits"
            digitsOnly.startsWith("+") -> digitsOnly
            pureDigits.isNotEmpty() -> "+$pureDigits"
            else -> trimmed
        }
    }

    @JvmStatic
    fun normalizeLanguageInput(raw: String?): String {
        val lower = raw?.trim()?.lowercase(Locale.ROOT) ?: return ""
        if (lower.isEmpty()) return ""
        return when {
            lower.startsWith("bn") || lower.contains("bengali") || lower.contains("bangla") || lower.contains("বাংলা") -> "bn-IN"
            lower.startsWith("mr") || lower.contains("marathi") || lower.contains("मराठी") -> "mr-IN"
            lower.startsWith("ta") || lower.contains("tamil") || lower.contains("தமிழ்") -> "ta-IN"
            lower.startsWith("te") || lower.contains("telugu") || lower.contains("తెలుగు") -> "te-IN"
            lower.startsWith("gu") || lower.contains("gujarati") || lower.contains("ગુજરાતી") -> "gu-IN"
            lower.startsWith("pa") || lower.contains("punjabi") || lower.contains("ਪੰਜਾਬੀ") -> "pa-IN"
            lower.startsWith("kn") || lower.contains("kannada") || lower.contains("ಕನ್ನಡ") -> "kn-IN"
            lower.startsWith("ml") || lower.contains("malayalam") || lower.contains("മലയാളം") -> "ml-IN"
            lower.startsWith("or") || lower.startsWith("od") || lower.contains("odia") || lower.contains("oriya") -> "or-IN"
            lower.startsWith("as") || lower.contains("assamese") -> "as-IN"
            lower.startsWith("en") || lower.contains("english") -> "en-IN"
            lower.startsWith("hi") || lower.contains("hindi") || lower.contains("hinglish") || lower.contains("हिंदी") -> "hi-IN"
            else -> ""
        }
    }

    @JvmStatic
    fun languageLabelForCode(code: String): String {
        val lower = code.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("bn") -> "Bengali"
            lower.startsWith("mr") -> "Marathi"
            lower.startsWith("ta") -> "Tamil"
            lower.startsWith("te") -> "Telugu"
            lower.startsWith("gu") -> "Gujarati"
            lower.startsWith("pa") -> "Punjabi"
            lower.startsWith("kn") -> "Kannada"
            lower.startsWith("ml") -> "Malayalam"
            lower.startsWith("or") -> "Odia"
            lower.startsWith("as") -> "Assamese"
            lower.startsWith("en") -> "English"
            else -> "Hindi"
        }
    }

    /**
     * Maps detected telecom circle & country to opening language.
     * Enforces Confirmed User Decision: Default to Hindi in bilingual circles (Mumbai, Maharashtra,
     * Assam) unless the contact has a learned regional preference or explicit override.
     */
    private fun mapTelecomCircleToLanguage(countryIso: String, telecomCircle: String): String {
        if (!countryIso.equals("IN", ignoreCase = true)) {
            return "en-US"
        }
        val lowerCircle = telecomCircle.lowercase(Locale.ROOT)
        return when {
            lowerCircle.contains("west bengal") || lowerCircle.contains("kolkata") -> "bn-IN"
            lowerCircle.contains("tamil nadu") || lowerCircle.contains("chennai") -> "ta-IN"
            lowerCircle.contains("andhra") || lowerCircle.contains("telangana") || lowerCircle.contains("hyderabad") -> "te-IN"
            lowerCircle.contains("karnataka") || lowerCircle.contains("bengaluru") || lowerCircle.contains("bangalore") -> "kn-IN"
            lowerCircle.contains("kerala") || lowerCircle.contains("kochi") -> "ml-IN"
            lowerCircle.contains("gujarat") || lowerCircle.contains("ahmedabad") -> "gu-IN"
            lowerCircle.contains("punjab") || lowerCircle.contains("chandigarh") -> "pa-IN"
            lowerCircle.contains("odisha") || lowerCircle.contains("orissa") || lowerCircle.contains("bhubaneswar") -> "or-IN"
            // Bilingual circles (Maharashtra/Mumbai & Assam): Default to Hindi unless contact prefers regional
            lowerCircle.contains("maharashtra") || lowerCircle.contains("mumbai") || lowerCircle.contains("pune") -> "hi-IN"
            lowerCircle.contains("assam") || lowerCircle.contains("north east") || lowerCircle.contains("guwahati") -> "hi-IN"
            else -> "hi-IN"
        }
    }

    private fun isBilingualTelecomCircle(telecomCircle: String): Boolean {
        val lower = telecomCircle.lowercase(Locale.ROOT)
        return lower.contains("maharashtra") ||
            lower.contains("mumbai") ||
            lower.contains("pune") ||
            lower.contains("assam") ||
            lower.contains("north east") ||
            lower.contains("guwahati")
    }

    private fun detectCountryAndTelecomCircle(raw: String, normalized: String): Pair<String, String> {
        val clean = normalized.ifEmpty { raw }
        if (clean.isEmpty()) return "IN" to "India (Default)"

        val rawTrimmed = raw.trim()
        val pureDigits = rawTrimmed.replace(Regex("[^0-9]"), "")
        val hasExplicitLeadingZero = rawTrimmed.startsWith("0") && !rawTrimmed.startsWith("00")

        // 1. Check Indian numbers (+91 or 10-digit Indian format) against Embedded Telecom Circle Table first
        val nationalTenDigits = when {
            clean.startsWith("+91") && clean.length == 13 -> clean.substring(3)
            clean.length == 10 && clean[0] in '6'..'9' -> clean
            hasExplicitLeadingZero && pureDigits.length == 11 -> pureDigits.substring(1)
            else -> ""
        }

        if (nationalTenDigits.length == 10) {
            val isMobileFormat = !hasExplicitLeadingZero && nationalTenDigits[0] in '6'..'9'
            if (isMobileFormat) {
                val circleFromMobilePrefix = lookupIndianMobileSeriesCircle(nationalTenDigits)
                if (circleFromMobilePrefix != null) {
                    return "IN" to circleFromMobilePrefix
                }
            } else {
                // Landline number (e.g. 033-xxxx-xxxx, 080-xxxx-xxxx, or non-6..9 first digit)
                val circleFromStd = lookupIndianStdCodeCircle(nationalTenDigits)
                if (circleFromStd != null) {
                    return "IN" to circleFromStd
                }
            }
        }

        // 2. Query Google libphonenumber + PhoneNumberOfflineGeocoder
        try {
            val parsed = phoneUtil.parse(clean, "IN")
            val regionIso = phoneUtil.getRegionCodeForNumber(parsed) ?: "IN"
            val geoDesc = offlineGeocoder.getDescriptionForNumber(parsed, Locale.ENGLISH)?.trim() ?: ""
            if (geoDesc.isNotEmpty() && !geoDesc.equals("India", ignoreCase = true)) {
                return regionIso to geoDesc
            }
            if (!regionIso.equals("IN", ignoreCase = true)) {
                return regionIso to (geoDesc.ifEmpty { "International ($regionIso)" })
            }
        } catch (_: Exception) {
        }

        return if (clean.startsWith("+") && !clean.startsWith("+91")) {
            "INTL" to "International"
        } else {
            "IN" to "Delhi / North India"
        }
    }

    private fun lookupIndianMobileSeriesCircle(tenDigits: String): String? {
        if (tenDigits.length < 4 || tenDigits[0] !in '6'..'9') return null
        val p4 = tenDigits.substring(0, 4)
        val p3 = tenDigits.substring(0, 3)

        if (WEST_BENGAL_KOLKATA_PREFIXES.contains(p4) || WEST_BENGAL_KOLKATA_PREFIXES.contains(p3)) {
            return "West Bengal / Kolkata"
        }
        if (MAHARASHTRA_MUMBAI_PREFIXES.contains(p4) || MAHARASHTRA_MUMBAI_PREFIXES.contains(p3)) {
            return "Maharashtra / Mumbai"
        }
        if (TAMIL_NADU_CHENNAI_PREFIXES.contains(p4) || TAMIL_NADU_CHENNAI_PREFIXES.contains(p3)) {
            return "Tamil Nadu / Chennai"
        }
        if (ANDHRA_TELANGANA_PREFIXES.contains(p4) || ANDHRA_TELANGANA_PREFIXES.contains(p3)) {
            return "Andhra Pradesh / Telangana"
        }
        if (KARNATAKA_PREFIXES.contains(p4) || KARNATAKA_PREFIXES.contains(p3)) {
            return "Karnataka"
        }
        if (KERALA_PREFIXES.contains(p4) || KERALA_PREFIXES.contains(p3)) {
            return "Kerala"
        }
        if (GUJARAT_PREFIXES.contains(p4) || GUJARAT_PREFIXES.contains(p3)) {
            return "Gujarat"
        }
        if (PUNJAB_PREFIXES.contains(p4) || PUNJAB_PREFIXES.contains(p3)) {
            return "Punjab"
        }
        if (ODISHA_PREFIXES.contains(p4) || ODISHA_PREFIXES.contains(p3)) {
            return "Odisha"
        }
        if (ASSAM_NE_PREFIXES.contains(p4) || ASSAM_NE_PREFIXES.contains(p3)) {
            return "Assam / North East"
        }
        if (HINDI_BELT_PREFIXES.contains(p4) || HINDI_BELT_PREFIXES.contains(p3)) {
            return "Delhi NCR / North India"
        }
        return null
    }

    private fun lookupIndianStdCodeCircle(tenDigits: String): String? {
        return when {
            tenDigits.startsWith("33") || tenDigits.startsWith("32") || tenDigits.startsWith("34") || tenDigits.startsWith("35") ->
                "West Bengal / Kolkata"
            tenDigits.startsWith("22") || tenDigits.startsWith("20") || tenDigits.startsWith("25") ->
                "Maharashtra / Mumbai"
            tenDigits.startsWith("44") || tenDigits.startsWith("42") || tenDigits.startsWith("43") ->
                "Tamil Nadu / Chennai"
            tenDigits.startsWith("40") || tenDigits.startsWith("86") || tenDigits.startsWith("89") ->
                "Andhra Pradesh / Telangana"
            tenDigits.startsWith("80") || tenDigits.startsWith("82") || tenDigits.startsWith("83") ->
                "Karnataka"
            tenDigits.startsWith("47") || tenDigits.startsWith("48") || tenDigits.startsWith("49") ->
                "Kerala"
            tenDigits.startsWith("79") || tenDigits.startsWith("26") || tenDigits.startsWith("28") ->
                "Gujarat"
            tenDigits.startsWith("17") || tenDigits.startsWith("16") || tenDigits.startsWith("18") ->
                "Punjab"
            tenDigits.startsWith("67") || tenDigits.startsWith("66") ->
                "Odisha"
            tenDigits.startsWith("36") || tenDigits.startsWith("37") || tenDigits.startsWith("38") ->
                "Assam / North East"
            tenDigits.startsWith("11") || tenDigits.startsWith("12") || tenDigits.startsWith("52") || tenDigits.startsWith("61") ->
                "Delhi NCR / North India"
            else -> null
        }
    }

    /**
     * Builds the instant localized opening greeting spoken the millisecond STATE_ACTIVE triggers.
     */
    @JvmStatic
    fun buildLocalizedInstantOpening(
        config: UserPersonalizationConfig,
        direction: String,
        languageCode: String,
        callerOrCalleeName: String,
        conversationGoal: String = ""
    ): String {
        val isOutbound = direction.equals("OUTBOUND", ignoreCase = true)
        val lang = languageCode.lowercase(Locale.ROOT)
        val userTitleEn = config.formattedUserTitle
        val userTitleHi = config.formattedHindiUserTitle
        val assistantEn = config.assistantName.trim().ifEmpty { "JARVIS" }
        val assistantHi = if (assistantEn.equals("JARVIS", ignoreCase = true)) "जार्विस" else assistantEn
        val cleanGoal = conversationGoal.trim()

        if (isOutbound) {
            return when {
                lang.startsWith("bn") ->
                    if (cleanGoal.isNotEmpty()) {
                        "নমস্কার, আমি জার্ভিস বলছি $userTitleEn-এর পক্ষ থেকে। আপনার সাথে একটি বিষয়ে কথা বলার জন্য কল করেছি: $cleanGoal।"
                    } else {
                        "নমস্কার, আমি জার্ভিস বলছি $userTitleEn-এর পক্ষ থেকে। উনি আপনাকে কল করে কথা বলতে বলেছেন, বলুন কেমন আছেন?"
                    }
                lang.startsWith("mr") ->
                    if (cleanGoal.isNotEmpty()) {
                        "नमस्कार, मी $userTitleEn यांच्या वतीने $assistantHi बोलत आहे. एका महत्त्वाच्या विषयावर बोलण्यासाठी कॉल केला आहे: $cleanGoal."
                    } else {
                        "नमस्कार, मी $userTitleEn यांच्या वतीने $assistantHi बोलत आहे. त्यांनी तुमच्याशी बोलण्यासाठी कॉल करायला सांगितले आहे."
                    }
                lang.startsWith("ta") ->
                    if (cleanGoal.isNotEmpty()) {
                        "வணக்கம், நான் $userTitleEn சார்பாக $assistantEn பேசுகிறேன். ஒரு முக்கிய விஷயமாகப் பேச அழைத்துள்ளேன்: $cleanGoal."
                    } else {
                        "வணக்கம், நான் $userTitleEn சார்பாக $assistantEn பேசுகிறேன். உங்களிடம் பேசச் சொல்லி அவர் என்னை அழைக்கச் சொன்னார்."
                    }
                lang.startsWith("te") ->
                    if (cleanGoal.isNotEmpty()) {
                        "నమస్కారం, నేను $userTitleEn తరపున $assistantEn మాట్లాడుతున్నాను. ఒక ముఖ్యమైన విషయం గురించి మాట్లాడటానికి కాల్ చేశాను: $cleanGoal."
                    } else {
                        "నమస్కారం, నేను $userTitleEn తరపున $assistantEn మాట్లాడుతున్నాను. మీతో మాట్లాడమని వారు నాకు కాల్ చేయమన్నారు."
                    }
                lang.startsWith("gu") ->
                    if (cleanGoal.isNotEmpty()) {
                        "નમસ્તે, હું $userTitleEn તરફથી $assistantEn બોલું છું. આપની સાથે એક વિષય પર વાત કરવા કોલ કર્યો છે: $cleanGoal."
                    } else {
                        "નમસ્તે, હું $userTitleEn તરફથી $assistantEn બોલું છું. તેમણે આપની સાથે વાત કરવા માટે કોલ કરવા કહ્યું છે."
                    }
                lang.startsWith("pa") ->
                    if (cleanGoal.isNotEmpty()) {
                        "ਸਤਿ ਸ਼੍ਰੀ ਅਕਾਲ, ਮੈਂ $userTitleEn ਵੱਲੋਂ $assistantEn ਬੋਲ ਰਿਹਾ ਹਾਂ। ਤੁਹਾਡੇ ਨਾਲ ਇੱਕ ਗੱਲ ਕਰਨ ਲਈ ਕਾਲ ਕੀਤੀ ਹੈ: $cleanGoal."
                    } else {
                        "ਸਤਿ ਸ਼੍ਰੀ ਅਕਾਲ, ਮੈਂ $userTitleEn ਵੱਲੋਂ $assistantEn ਬੋਲ ਰਿਹਾ ਹਾਂ। ਉਨ੍ਹਾਂ ਨੇ ਤੁਹਾਡੇ ਨਾਲ ਗੱਲ ਕਰਨ ਲਈ ਕਾਲ ਕਰਨ ਨੂੰ ਕਿਹਾ ਹੈ।"
                    }
                lang.startsWith("kn") ->
                    "ನಮಸ್ಕಾರ, ನಾನು $userTitleEn ಪರವಾಗಿ $assistantEn ಮಾತನಾಡುತ್ತಿದ್ದೇನೆ. ${if (cleanGoal.isNotEmpty()) cleanGoal else "ನಿಮ್ಮೊಂದಿಗೆ ಮಾತನಾಡಲು ಅವರು ಕರೆ ಮಾಡಲು ತಿಳಿಸಿದ್ದಾರೆ."}"
                lang.startsWith("ml") ->
                    "നമസ്കാരം, ഞാൻ $userTitleEn-ന് വേണ്ടി $assistantEn ആണ് സംസാരിക്കുന്നത്. ${if (cleanGoal.isNotEmpty()) cleanGoal else "താങ്കളോട് സംസാരിക്കാൻ അദ്ദേഹം എന്നെ ചുമതലപ്പെടുത്തിയിട്ടുണ്ട്."}"
                lang.startsWith("or") ->
                    "ନମସ୍କାର, ମୁଁ $userTitleEn ଙ୍କ ପକ୍ଷରୁ $assistantEn କହୁଛି। ${if (cleanGoal.isNotEmpty()) cleanGoal else "ଆପଣଙ୍କ ସହ କଥା ହେବା ପାଇଁ ସେ କଲ୍ କରିବାକୁ କହିଛନ୍ତି।"}"
                lang.startsWith("as") ->
                    "নমস্কাৰ, মই $userTitleEn-ৰ হৈ $assistantEn কৈছোঁ। ${if (cleanGoal.isNotEmpty()) cleanGoal else "তেখেতে আপোনাৰ সৈতে কথা পাতিবলৈ মোক কল কৰিবলৈ কৈছে।"}"
                lang.startsWith("en") ->
                    if (cleanGoal.isNotEmpty()) {
                        "Hello, I am $assistantEn calling on behalf of $userTitleEn regarding: $cleanGoal."
                    } else {
                        "Hello, I am $assistantEn calling on behalf of $userTitleEn. They asked me to reach out and speak with you—how are you doing today?"
                    }
                else ->
                    if (cleanGoal.isNotEmpty()) {
                        "नमस्ते, मैं $userTitleHi की तरफ से उनका असिस्टेंट $assistantHi बात कर रहा हूँ। आपसे इस विषय में बात करने के लिए कॉल किया है: $cleanGoal।"
                    } else {
                        "नमस्ते, मैं $userTitleHi की तरफ से उनका असिस्टेंट $assistantHi बात कर रहा हूँ। उन्होंने आपको कॉल करके बात करने के लिए कहा था, बताइए आप कैसे हैं?"
                    }
            }
        }

        // Inbound Call Opening in Pre-Resolved Regional Language
        return when {
            lang.startsWith("bn") ->
                "নমস্কার, আমি জার্ভিস বলছি রূপম স্যারের পক্ষ থেকে। উনি এখন ব্যস্ত আছেন, বলুন আমি কীভাবে সাহায্য করতে পারি?".replace(
                    "রূপম স্যারের",
                    "$userTitleEn-এর"
                )
            lang.startsWith("mr") ->
                "नमस्कार, मी $userTitleEn यांच्या वतीने $assistantHi बोलत आहे. ते सध्या व्यस्त आहेत, सांगा मी तुमची कशी मदत करू शकतो?"
            lang.startsWith("ta") ->
                "வணக்கம், நான் $userTitleEn சார்பாக $assistantEn பேசுகிறேன். அவர் இப்போது சற்று வேலையாக இருக்கிறார், நான் உங்களுக்கு எப்படி உதவ முடியும்?"
            lang.startsWith("te") ->
                "నమస్కారం, నేను $userTitleEn తరపున $assistantEn మాట్లాడుతున్నాను. వారు ప్రస్తుతం బిజీగా ఉన్నారు, నేను మీకు ఎలా సహాయం చేయగలను?"
            lang.startsWith("gu") ->
                "નમસ્તે, હું $userTitleEn તરફથી $assistantEn બોલું છું. તેઓ હાલ વ્યસ્ત છે, જણાવો હું આપની શું મદદ કરી શકું?"
            lang.startsWith("pa") ->
                "ਸਤਿ ਸ਼੍ਰੀ ਅਕਾਲ, ਮੈਂ $userTitleEn ਵੱਲੋਂ $assistantEn ਬੋਲ ਰਿਹਾ ਹਾਂ। ਉਹ ਹੁਣੇ ਰੁੱਝੇ ਹੋਏ ਹਨ, ਦੱਸੋ ਮੈਂ ਤੁਹਾਡੀ ਕੀ ਮਦਦ ਕਰ ਸਕਦਾ ਹਾਂ?"
            lang.startsWith("kn") ->
                "ನಮಸ್ಕಾರ, ನಾನು $userTitleEn ಪರವಾಗಿ $assistantEn ಮಾತನಾಡುತ್ತಿದ್ದೇನೆ. ಅವರು ಈಗ ಬ್ಯುಸಿಯಾಗಿದ್ದಾರೆ, ನಾನು ನಿಮಗೆ ಹೇಗೆ ಸಹಾಯ ಮಾಡಲಿ?"
            lang.startsWith("ml") ->
                "നമസ്കാരം, ഞാൻ $userTitleEn-ന് വേണ്ടി $assistantEn ആണ് സംസാരിക്കുന്നത്. അദ്ദേഹം ഇപ്പോൾ തിരക്കിലാണ്, ഞാൻ എങ്ങനെ സഹായിക്കണം?"
            lang.startsWith("or") ->
                "ନମସ୍କାର, ମୁଁ $userTitleEn ଙ୍କ ପକ୍ଷରୁ $assistantEn କହୁଛି। ସେ ବର୍ତ୍ତମାନ ବ୍ୟସ୍ତ ଅଛନ୍ତି, କୁହନ୍ତୁ ମୁଁ କିପରି ସାହାଯ୍ୟ କରିପାରିବି?"
            lang.startsWith("as") ->
                "নমস্কাৰ, মই $userTitleEn-ৰ হৈ $assistantEn কৈছোঁ। তেখেত এতিয়া ব্যস্ত আছে, কওকচোন মই কেনেকৈ সহায় কৰিব পাৰোঁ?"
            lang.startsWith("en") ->
                config.buildOpeningCallGreeting("en-IN")
            else ->
                config.buildOpeningCallGreeting("hi-IN")
        }
    }

    private val WEST_BENGAL_KOLKATA_PREFIXES = setOf(
        "9830", "9831", "9832", "9836", "9874", "9903", "9007", "9051", "9163", "9432",
        "9433", "9434", "9732", "9733", "9734", "9735", "9800", "9804", "8910", "8981",
        "8017", "8240", "7003", "7044", "6289", "6290", "6291", "6294", "6295", "6296"
    )

    private val MAHARASHTRA_MUMBAI_PREFIXES = setOf(
        "9820", "9821", "9819", "9833", "9822", "9823", "9422", "9423", "9766", "9920",
        "9921", "9922", "9923", "9867", "9869", "9870", "9890", "9892", "8879", "7045"
    )

    private val TAMIL_NADU_CHENNAI_PREFIXES = setOf(
        "9840", "9841", "9842", "9843", "9442", "9443", "9444", "9445", "9789", "9940",
        "9941", "9942", "9943", "9944", "9884", "8939", "7358"
    )

    private val ANDHRA_TELANGANA_PREFIXES = setOf(
        "9848", "9849", "9866", "9440", "9441", "9948", "9949", "9959", "9963", "9989",
        "9000", "8008", "7702"
    )

    private val KARNATAKA_PREFIXES = setOf(
        "9844", "9845", "9880", "9886", "9448", "9449", "9900", "9901", "9902", "9980",
        "9986", "9740", "9741", "8095"
    )

    private val KERALA_PREFIXES = setOf(
        "9846", "9847", "9895", "9446", "9447", "9946", "9947", "9995", "9744", "9745",
        "9746", "8086"
    )

    private val GUJARAT_PREFIXES = setOf(
        "9824", "9825", "9879", "9426", "9427", "9428", "9429", "9924", "9925", "9978",
        "9979", "9724", "9725"
    )

    private val PUNJAB_PREFIXES = setOf(
        "9814", "9815", "9872", "9876", "9417", "9463", "9914", "9915", "9888", "9780"
    )

    private val ODISHA_PREFIXES = setOf(
        "9437", "9438", "9439", "9861", "9937", "9938", "9776", "9777", "7008"
    )

    private val ASSAM_NE_PREFIXES = setOf(
        "9435", "9864", "9954", "9957", "9706", "9707", "7002"
    )

    private val HINDI_BELT_PREFIXES = setOf(
        "9810", "9811", "9818", "9871", "9873", "9891", "9899", "9910", "9958", "9971",
        "9999", "9412", "9415", "9431", "9414", "9425", "9826", "9827", "9829", "9835",
        "9837", "9838", "9839"
    )
}
