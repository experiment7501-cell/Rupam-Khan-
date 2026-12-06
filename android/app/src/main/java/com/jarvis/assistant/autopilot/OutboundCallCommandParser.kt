package com.jarvis.assistant.autopilot

import android.content.Context
import android.database.Cursor
import android.provider.ContactsContract
import org.json.JSONObject
import java.util.Locale

data class ParsedOutboundCallIntent(
    val targetContactQuery: String,
    val resolvedContactName: String,
    val resolvedPhoneNumber: String,
    val conversationGoal: String,
    val explicitLanguageOverride: String,
    val multipleNumbersFound: List<String> = emptyList()
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("targetContactQuery", targetContactQuery)
            put("resolvedContactName", resolvedContactName)
            put("resolvedPhoneNumber", resolvedPhoneNumber)
            put("conversationGoal", conversationGoal)
            put("explicitLanguageOverride", explicitLanguageOverride)
        }
    }
}

/**
 * Natural-Language Outbound AI Call Command Parser & Contact Resolver.
 * Parses commands in English, Hindi, Hinglish, and Bengali such as:
 * - "Call Rahul and talk about tomorrow's 5 PM meeting"
 * - "Call Mom and ask about dinner in Bengali"
 * - "राहुल को कॉल करके बोलो मैं शाम 4 बजे ऑफिस पहुँचूँगा"
 */
object OutboundCallCommandParser {

    @JvmStatic
    fun parseAndResolveOutboundCommand(
        context: Context,
        rawCommand: String,
        explicitTarget: String? = null,
        explicitGoal: String? = null,
        explicitLang: String? = null
    ): ParsedOutboundCallIntent {
        val text = rawCommand.trim()
        val detectedLangOverride = PreCallGeoLanguageResolver.normalizeLanguageInput(
            explicitLang?.ifEmpty { extractExplicitLanguageFromCommand(text) }
        )

        var contactQuery = explicitTarget?.trim() ?: ""
        var goalText = explicitGoal?.trim() ?: ""

        if (contactQuery.isEmpty() || goalText.isEmpty()) {
            val extracted = extractContactAndGoalFromText(text)
            if (contactQuery.isEmpty()) contactQuery = extracted.first
            if (goalText.isEmpty()) goalText = extracted.second
        }

        val (resolvedName, primaryNumber, allNumbers) = resolveContactFromPhonebook(context, contactQuery)
        return ParsedOutboundCallIntent(
            targetContactQuery = contactQuery,
            resolvedContactName = resolvedName.ifEmpty { contactQuery },
            resolvedPhoneNumber = primaryNumber,
            conversationGoal = goalText.ifEmpty { "General check-in on behalf of user" },
            explicitLanguageOverride = detectedLangOverride,
            multipleNumbersFound = allNumbers
        )
    }

    private fun extractExplicitLanguageFromCommand(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        val patterns = listOf(
            "in bengali" to "bn-IN",
            "in bangla" to "bn-IN",
            "বাংলায়" to "bn-IN",
            "बंगाली में" to "bn-IN",
            "in english" to "en-IN",
            "अंग्रेजी में" to "en-IN",
            "इंग्लिश में" to "en-IN",
            "in hindi" to "hi-IN",
            "हिंदी में" to "hi-IN",
            "in marathi" to "mr-IN",
            "मराठी में" to "mr-IN",
            "in tamil" to "ta-IN",
            "in telugu" to "te-IN",
            "in gujarati" to "gu-IN",
            "in punjabi" to "pa-IN",
            "in kannada" to "kn-IN",
            "in malayalam" to "ml-IN",
            "in odia" to "or-IN",
            "in assamese" to "as-IN"
        )
        for ((phrase, code) in patterns) {
            if (lower.contains(phrase)) return code
        }
        return ""
    }

    private fun extractContactAndGoalFromText(text: String): Pair<String, String> {
        val clean = text
            .replace(
                Regex("\\b(in|using)\\s+(bengali|bangla|english|hindi|marathi|tamil|telugu|gujarati|punjabi|kannada|malayalam|odia|assamese)\\b", RegexOption.IGNORE_CASE),
                ""
            )
            .trim()

        // English / Hinglish pattern: "Call <Contact> and talk about / tell / ask <Goal>"
        val enRegex = Regex(
            "^(?:please\\s+)?(?:call|phone|dial)\\s+(.+?)\\s+(?:and\\s+)?(?:talk\\s+about|speak\\s+about|tell\\s+(?:him|her|them)?|ask\\s+(?:him|her|them)?|discuss|say\\s+that|bolo|batao)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )
        val enMatch = enRegex.find(clean)
        if (enMatch != null) {
            return enMatch.groupValues[1].trim() to enMatch.groupValues[2].trim()
        }

        // Hindi / Hinglish pattern: "<Contact> को कॉल करके बोलो / बात करो <Goal>"
        val hiRegex = Regex(
            "^(.+?)\\s+(?:को|ko)\\s+(?:कॉल|call|फोन|phone)\\s+(?:करके|kar\\s*ke|लगा\\s*के)\\s+(?:बोलो|बताओ|पूछो|बात\\s+करो|bolo|batao|pucho|baat\\s+karo)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )
        val hiMatch = hiRegex.find(clean)
        if (hiMatch != null) {
            return hiMatch.groupValues[1].trim() to hiMatch.groupValues[2].trim()
        }

        // Simple fallback: "Call <Contact>"
        val simpleCall = Regex("^(?:call|dial|phone)\\s+(.+)$", RegexOption.IGNORE_CASE).find(clean)
        if (simpleCall != null) {
            return simpleCall.groupValues[1].trim() to ""
        }

        return clean to ""
    }

    private fun resolveContactFromPhonebook(
        context: Context,
        query: String
    ): Triple<String, String, List<String>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Triple("", "", emptyList())

        // If query is already a phone number
        val digits = trimmed.replace(Regex("[^0-9+]"), "")
        if (digits.length >= 10) {
            return Triple(trimmed, PreCallGeoLanguageResolver.normalizePhoneNumber(digits), listOf(digits))
        }

        var cursor: Cursor? = null
        val matchedNumbers = mutableListOf<String>()
        var bestName = ""
        return try {
            cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY
                ),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$trimmed%"),
                "${ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY} DESC"
            )
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)?.trim() ?: ""
                    val num = cursor.getString(1)?.trim() ?: ""
                    if (num.isNotEmpty()) {
                        if (bestName.isEmpty()) bestName = name
                        val norm = PreCallGeoLanguageResolver.normalizePhoneNumber(num)
                        if (!matchedNumbers.contains(norm)) {
                            matchedNumbers.add(norm)
                        }
                    }
                }
            }
            Triple(bestName, matchedNumbers.firstOrNull() ?: "", matchedNumbers)
        } catch (_: Exception) {
            Triple(trimmed, "", emptyList())
        } finally {
            try {
                cursor?.close()
            } catch (_: Exception) {
            }
        }
    }
}
