package com.jarvis.assistant.autopilot

import android.content.Context
import android.database.Cursor
import android.provider.ContactsContract
import org.json.JSONObject
import java.util.Locale

data class OutboundContactCandidate(
    val id: String,
    val displayName: String,
    val phoneNumber: String,
    val phoneLabel: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("displayName", displayName)
            put("phoneNumber", phoneNumber)
            if (phoneLabel.isNotEmpty()) {
                put("phoneLabel", phoneLabel)
            }
        }
    }
}

data class ParsedOutboundCallIntent(
    val targetContactQuery: String,
    val resolvedContactName: String,
    val resolvedPhoneNumber: String,
    val conversationGoal: String,
    val explicitLanguageOverride: String,
    val multipleNumbersFound: List<String> = emptyList(),
    val matchedCandidates: List<OutboundContactCandidate> = emptyList()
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
        explicitLang: String? = null,
        explicitPhone: String? = null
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

        val cleanExplicitPhone = explicitPhone?.trim() ?: ""
        val cleanExplicitDigits = cleanExplicitPhone.replace(Regex("[^0-9+]"), "")

        // Authoritative path: if caller phone number is already resolved, NEVER run a wildcard
        // name scan that could resolve to a completely different contact (such as "Suman").
        if (cleanExplicitDigits.replace(Regex("[^0-9]"), "").length >= 4) {
            val verifiedNameForPhone = resolveContactDisplayNameForPhone(context, cleanExplicitPhone)
            val queryLooksNumeric = contactQuery.replace(Regex("[^0-9]"), "").length >= 4
            val finalName = when {
                contactQuery.isNotEmpty() && !queryLooksNumeric -> {
                    // Prefer the verified phonebook display name only if it actually matches the phone;
                    // if explicitTarget already exists and PhoneLookup returned nothing, keep explicitTarget.
                    if (verifiedNameForPhone.isNotEmpty() &&
                        isSamePersonOrExactMatch(contactQuery, verifiedNameForPhone)
                    ) {
                        verifiedNameForPhone
                    } else if (verifiedNameForPhone.isNotEmpty() && contactQuery.length < 2) {
                        verifiedNameForPhone
                    } else {
                        contactQuery
                    }
                }
                verifiedNameForPhone.isNotEmpty() -> verifiedNameForPhone
                else -> cleanExplicitPhone
            }
            return ParsedOutboundCallIntent(
                targetContactQuery = contactQuery,
                resolvedContactName = finalName,
                resolvedPhoneNumber = cleanExplicitPhone,
                conversationGoal = goalText,
                explicitLanguageOverride = detectedLangOverride,
                multipleNumbersFound = listOf(cleanExplicitPhone),
                matchedCandidates = emptyList()
            )
        }

        val candidates = resolveContactCandidatesFromPhonebook(context, contactQuery)
        val primary = candidates.firstOrNull()
        return ParsedOutboundCallIntent(
            targetContactQuery = contactQuery,
            resolvedContactName = primary?.displayName?.ifEmpty { contactQuery } ?: contactQuery,
            resolvedPhoneNumber = primary?.phoneNumber ?: "",
            conversationGoal = goalText,
            explicitLanguageOverride = detectedLangOverride,
            multipleNumbersFound = candidates.map { it.phoneNumber },
            matchedCandidates = candidates
        )
    }

    @JvmStatic
    fun resolveContactDisplayNameForPhone(context: Context, phoneNumberRaw: String): String {
        val cleanPhone = phoneNumberRaw.trim()
        val targetDigits = normalizeTrailingDigits(cleanPhone)
        if (targetDigits.length < 4) return ""

        var cursor: Cursor? = null
        return try {
            val uri = android.net.Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                android.net.Uri.encode(cleanPhone)
            )
            cursor = context.contentResolver.query(
                uri,
                arrayOf(
                    ContactsContract.PhoneLookup.DISPLAY_NAME,
                    ContactsContract.PhoneLookup.NUMBER
                ),
                null,
                null,
                null
            )
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)?.trim() ?: ""
                    val rowNumber = cursor.getString(1)?.trim() ?: ""
                    val rowDigits = normalizeTrailingDigits(rowNumber)
                    if (name.isNotEmpty() && (rowDigits.isEmpty() || rowDigits == targetDigits)) {
                        return name
                    }
                }
            }
            ""
        } catch (_: Exception) {
            ""
        } finally {
            try {
                cursor?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun normalizeTrailingDigits(raw: String): String {
        val digits = raw.replace(Regex("[^0-9]"), "")
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    private fun isSamePersonOrExactMatch(a: String, b: String): Boolean {
        val na = a.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        val nb = b.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        if (na.isEmpty() || nb.isEmpty()) return false
        return na == nb || nb.startsWith(na) || na.startsWith(nb)
    }

    @JvmStatic
    internal fun extractExplicitLanguageFromCommand(text: String): String {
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

    @JvmStatic
    internal fun extractContactAndGoalFromText(text: String): Pair<String, String> {
        val clean = text
            .replace(
                Regex("\\b(in|using)\\s+(bengali|bangla|english|hindi|marathi|tamil|telugu|gujarati|punjabi|kannada|malayalam|odia|assamese)\\b", RegexOption.IGNORE_CASE),
                ""
            )
            .trim()

        // Strip leading wake word ("Jarvis, ...") if present
        val withoutWake = clean
            .replace(Regex("^(?:hey\\s+)?(?:jarvis|जार्विस|জার্ভিস)[,\\s]+", RegexOption.IGNORE_CASE), "")
            .trim()

        // English / Hinglish pattern with goal: "Call <Contact> and talk about / tell / ask <Goal>"
        val enRegex = Regex(
            "^(?:please\\s+)?(?:call|phone|dial)\\s+(.+?)\\s+(?:and\\s+)?(?:talk\\s+about|speak\\s+about|tell\\s+(?:him|her|them)?|ask\\s+(?:him|her|them)?|discuss|say\\s+that|bolo|batao)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )
        val enMatch = enRegex.find(withoutWake)
        if (enMatch != null) {
            return enMatch.groupValues[1].trim() to enMatch.groupValues[2].trim()
        }

        // Hindi / Hinglish pattern with goal: "<Contact> को कॉल करके बोलो / बात करो <Goal>"
        val hiRegex = Regex(
            "^(.+?)\\s+(?:को|ko)\\s+(?:कॉल|call|फोन|phone)\\s+(?:करके|kar\\s*ke|लगा\\s*के|laga\\s*ke|करो|karo|लगाओ|lagao)\\s+(?:और\\s+|aur\\s+)?(?:बोलो|बताओ|पूछो|बात\\s+करो|bolo|batao|pucho|baat\\s+karo)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )
        val hiMatch = hiRegex.find(withoutWake)
        if (hiMatch != null) {
            return hiMatch.groupValues[1].trim() to hiMatch.groupValues[2].trim()
        }

        // Bengali pattern with goal: "<Contact>-কে কল করে বলো <Goal>"
        val bnGoalRegex = Regex(
            "^(.+?)(?:-?কে|\\s+কে|\\s+ke)\\s+(?:কল|call|ফোন|phone)\\s+(?:করে|করো|kore|koro)\\s+(?:বলো|কথা\\s+বলো|জিজ্ঞেস\\s+করো|bolo|kotha\\s+bolo)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        )
        val bnGoalMatch = bnGoalRegex.find(withoutWake)
        if (bnGoalMatch != null) {
            return bnGoalMatch.groupValues[1].trim() to bnGoalMatch.groupValues[2].trim()
        }

        // Direct Hindi / Hinglish call without explicit topic: "<Contact> ko call karo / phone lagao / baat karo"
        val hiSimpleRegex = Regex(
            "^(.+?)\\s+(?:को|ko)\\s+(?:कॉल|call|फोन|phone)\\s+(?:करो|कर\\s*दो|लगाओ|लगा\\s*दो|मिलाओ|करके\\s+बात\\s+करो|karo|kar\\s*do|lagao|laga\\s*do|milao|karke\\s+baat\\s+karo)(?:\\s+(?:और|aur)\\s+(?:बात\\s+करो|baat\\s+karo))?$",
            RegexOption.IGNORE_CASE
        )
        val hiSimpleMatch = hiSimpleRegex.find(withoutWake)
        if (hiSimpleMatch != null) {
            return hiSimpleMatch.groupValues[1].trim() to ""
        }

        // Direct Bengali call without explicit topic: "<Contact>-কে কল করো / ফোন করো"
        val bnSimpleRegex = Regex(
            "^(.+?)(?:-?কে|\\s+কে|\\s+ke)\\s+(?:কল|call|ফোন|phone)\\s+(?:করো|করে\\s+কথা\\s+বলো|লাগাও|koro|kore\\s+kotha\\s+bolo|lagao)$",
            RegexOption.IGNORE_CASE
        )
        val bnSimpleMatch = bnSimpleRegex.find(withoutWake)
        if (bnSimpleMatch != null) {
            return bnSimpleMatch.groupValues[1].trim() to ""
        }

        // Simple English fallback: "Call <Contact>" or "Call <Contact> and talk"
        val simpleCall = Regex(
            "^(?:please\\s+)?(?:call|dial|phone)\\s+(.+?)(?:\\s+and\\s+(?:talk|speak)(?:\\s+to\\s+(?:him|her|them))?)?$",
            RegexOption.IGNORE_CASE
        ).find(withoutWake)
        if (simpleCall != null) {
            return simpleCall.groupValues[1].trim() to ""
        }

        // Never treat an unmatched conversational sentence as a phonebook search query
        return "" to ""
    }

    private fun resolveContactCandidatesFromPhonebook(
        context: Context,
        query: String
    ): List<OutboundContactCandidate> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        // If query is already a phone number
        val digits = trimmed.replace(Regex("[^0-9+]"), "")
        if (digits.replace(Regex("[^0-9]"), "").length >= 10) {
            val normalized = PreCallGeoLanguageResolver.normalizePhoneNumber(digits)
            val resolvedName = resolveContactDisplayNameForPhone(context, normalized)
            return listOf(
                OutboundContactCandidate(
                    id = "direct-$normalized",
                    displayName = resolvedName.ifEmpty { normalized },
                    phoneNumber = normalized,
                    phoneLabel = ""
                )
            )
        }

        // Reject tiny 1-character queries that would match unrelated contacts arbitrarily
        if (trimmed.length < 2) return emptyList()

        var cursor: Cursor? = null
        val seenNormalized = LinkedHashSet<String>()
        val scoredCandidates = mutableListOf<Pair<Int, OutboundContactCandidate>>()
        val needleLower = trimmed.lowercase(Locale.ROOT)
        val firstToken = needleLower.split(Regex("\\s+")).firstOrNull { it.length >= 2 } ?: needleLower

        return try {
            cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                    ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY
                ),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$firstToken%"),
                "${ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY} DESC"
            )
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)?.trim() ?: ""
                    val num = cursor.getString(1)?.trim() ?: ""
                    val typeInt = cursor.getInt(2)
                    val customLabel = cursor.getString(3)?.trim() ?: ""
                    if (name.isEmpty() || num.isEmpty()) continue

                    val score = scorePhonebookNameMatch(needleLower, name.lowercase(Locale.ROOT))
                    if (score < 68) continue

                    val norm = PreCallGeoLanguageResolver.normalizePhoneNumber(num)
                    if (norm.isNotEmpty() && seenNormalized.add(norm)) {
                        val labelStr = try {
                            ContactsContract.CommonDataKinds.Phone
                                .getTypeLabel(context.resources, typeInt, customLabel)
                                ?.toString()
                                ?.trim() ?: ""
                        } catch (_: Exception) {
                            ""
                        }
                        scoredCandidates.add(
                            score to OutboundContactCandidate(
                                id = "$name-$norm",
                                displayName = name,
                                phoneNumber = norm,
                                phoneLabel = labelStr
                            )
                        )
                    }
                }
            }
            scoredCandidates
                .sortedByDescending { it.first }
                .map { it.second }
        } catch (_: Exception) {
            emptyList()
        } finally {
            try {
                cursor?.close()
            } catch (_: Exception) {
            }
        }
    }

    @JvmStatic
    internal fun scorePhonebookNameMatch(needleLower: String, nameLower: String): Int {
        if (needleLower.isEmpty() || nameLower.isEmpty()) return 0
        if (nameLower == needleLower) return 100
        val nameTokens = nameLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val needleTokens = needleLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (nameLower.startsWith(needleLower)) {
            val lenRatio = needleLower.length.toFloat() / nameLower.length.toFloat()
            val matchesLeadingWholeToken = nameTokens.firstOrNull() == needleLower
            return if (matchesLeadingWholeToken || lenRatio >= 0.55f) 94 else 88
        }
        if (needleTokens.size == 1) {
            val tok = needleTokens[0]
            if (nameTokens.any { it == tok }) return 92
            if (tok.length >= 3 && nameTokens.any { it.startsWith(tok) }) return 82
            return 0
        }
        var matched = 0
        for (nt in needleTokens) {
            if (nameTokens.any { it == nt || (nt.length >= 3 && it.startsWith(nt)) }) {
                matched++
            }
        }
        if (matched == 0) return 0
        val coverage = (matched * 100) / needleTokens.size
        return if (coverage >= 60) (70 + (coverage * 22) / 100) else 0
    }
}
