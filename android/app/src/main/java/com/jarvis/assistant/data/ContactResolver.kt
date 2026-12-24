package com.jarvis.assistant.data

import kotlin.math.min

enum class ContactMatchKind {
    ALIAS,
    EXACT,
    PREFIX,
    PHONETIC,
    FUZZY,
    PHONE
}

data class ContactMatchResult(
    val contact: ContactRecord,
    val score: Double,
    val reason: String,
    val matchKind: ContactMatchKind = ContactMatchKind.EXACT
)

/**
 * Pure-Kotlin, JVM-testable Smart Contact & Spoken Nickname Resolver.
 * Priority order:
 * 1. Exact spoken alias / comma-separated nickname match
 * 2. Exact normalized full name / phone match
 * 3. Indic phonetic softKey & consonant skeleton match (handles Hinglish/Benglish transliteration variants
 *    like Prabhat/Provat, Bikash/Vikas, Shubham/Subham, Didi/Di)
 * 4. Prefix, substring (including email/organization), and Damerau-Levenshtein fuzzy match
 */
object ContactResolver {

    private val HONORIFIC_NOISE = setOf(
        "bhai", "bhaiya", "dada", "da", "didi", "di", "ji", "jee",
        "sir", "madam", "mam", "bro", "brother", "sis", "sister",
        "call", "phone", "message", "msg", "ko", "ke", "ka", "ki"
    )

    fun normalizeDigits(phone: String): String {
        val digits = phone.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    fun normalizeText(raw: String): String {
        val normalized = UnicodeFancyFontNormalizer.normalizeAndStripDecorations(raw)
        return normalized
            .lowercase()
            .replace(Regex("[^a-z0-9\\s\\u0900-\\u097F\\u0980-\\u09FF]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun stripHonorifics(raw: String): String {
        val tokens = normalizeText(raw).split(" ").filter { it.isNotBlank() }
        if (tokens.size <= 1) return tokens.joinToString(" ")
        val filtered = tokens.filterNot { it in HONORIFIC_NOISE }
        return if (filtered.isEmpty()) tokens.joinToString(" ") else filtered.joinToString(" ")
    }

    /**
     * Normalizes common South Asian Romanization variants:
     * ph -> f, bh -> b, dh -> d, kh -> k, gh -> g, sh -> s, th -> t, chh -> c,
     * v/w -> b (handles Benglish/Hinglish Prabhat/Provat, Bikash/Vikas),
     * ee/ii -> i, oo/uu -> u, aa -> a, z -> j, double letters collapsed.
     */
    fun phoneticSoftKey(raw: String): String {
        var s = stripHonorifics(raw)
        s = s.replace("chh", "c")
            .replace("ph", "f")
            .replace("sh", "s")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("zh", "j")
            .replace("aa", "a")
            .replace("ee", "i")
            .replace("ii", "i")
            .replace("oo", "u")
            .replace("uu", "u")
            .replace('v', 'b')
            .replace('w', 'b')
            .replace('z', 'j')
            .replace('y', 'i')
        val collapsed = StringBuilder()
        var prev = '\u0000'
        for (ch in s) {
            if (ch == ' ') continue
            if (ch != prev) {
                collapsed.append(ch)
                prev = ch
            }
        }
        return collapsed.toString()
    }

    fun consonantSkeleton(raw: String): String {
        val soft = phoneticSoftKey(raw)
        if (soft.length <= 2) return soft
        val first = soft.first()
        val rest = soft.drop(1).filter { it !in setOf('a', 'e', 'i', 'o', 'u', 'h') }
        return first + rest
    }

    fun damerauLevenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, d[i - 2][j - 2] + cost)
                }
                d[i][j] = best
            }
        }
        return d[a.length][b.length]
    }

    fun resolve(
        query: String,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>
    ): List<ContactMatchResult> {
        val cleanQuery = normalizeText(query)
        if (cleanQuery.isBlank()) return emptyList()

        // Direct phone digits match
        val queryDigits = normalizeDigits(query)
        if (queryDigits.length >= 7) {
            val byPhone = contacts.filter { normalizeDigits(it.phone) == queryDigits }
            if (byPhone.isNotEmpty()) {
                return byPhone.map { ContactMatchResult(it, 1.0, "exact_phone", ContactMatchKind.PHONE) }
            }
        }

        val strippedQuery = stripHonorifics(cleanQuery)
        val softQuery = phoneticSoftKey(cleanQuery)
        val consQuery = consonantSkeleton(cleanQuery)
        val rawLowerQuery = query.trim().lowercase()

        val candidates = linkedMapOf<String, ContactMatchResult>()

        fun consider(contact: ContactRecord, score: Double, reason: String, kind: ContactMatchKind) {
            val key = contact.id.ifBlank { normalizeDigits(contact.phone) }
            val existing = candidates[key]
            if (existing == null || score > existing.score) {
                candidates[key] = ContactMatchResult(contact, score, reason, kind)
            }
        }

        // 1. Spoken alias lookup
        for (alias in aliases) {
            val normAlias = normalizeText(alias.alias)
            val strippedAlias = stripHonorifics(alias.alias)
            val aliasMatched = normAlias == cleanQuery ||
                strippedAlias == strippedQuery ||
                (softQuery.length >= 3 && phoneticSoftKey(alias.alias) == softQuery)
            if (aliasMatched) {
                val targetDigits = normalizeDigits(alias.phone)
                val linked = contacts.firstOrNull {
                    (targetDigits.length >= 7 && normalizeDigits(it.phone) == targetDigits) ||
                        normalizeText(it.name) == normalizeText(alias.targetName)
                } ?: if (alias.phone.isNotBlank()) {
                    ContactRecord(
                        id = alias.id,
                        name = alias.targetName.ifBlank { alias.alias },
                        phone = alias.phone,
                        nickname = alias.alias,
                        source = "alias"
                    )
                } else {
                    null
                }
                if (linked != null) {
                    val exact = normAlias == cleanQuery
                    consider(linked, if (exact) 0.99 else 0.94, "spoken_alias", ContactMatchKind.ALIAS)
                }
            }
        }

        // 2. Contact name, multi-nickname, phone fragment, email, organization & phonetic scoring
        for (contact in contacts) {
            val nameNorm = normalizeText(contact.name)
            val nameStripped = stripHonorifics(contact.name)
            val nicknameEntries = contact.nicknameList()
            val nickNorms = nicknameEntries.map { normalizeText(it) }.filter { it.isNotEmpty() }
            val nickStrippedList = nicknameEntries.map { stripHonorifics(it) }.filter { it.isNotEmpty() }
            val emailLower = contact.email.trim().lowercase()
            val orgNorm = normalizeText(contact.organization)
            val phoneDigits = contact.phone.filter { it.isDigit() }

            when {
                nickNorms.any { it == cleanQuery } || nickStrippedList.any { it == strippedQuery } ->
                    consider(contact, 0.98, "exact_nickname", ContactMatchKind.ALIAS)

                nameNorm == cleanQuery || nameStripped == strippedQuery ->
                    consider(contact, 0.96, "exact_name", ContactMatchKind.EXACT)

                queryDigits.length >= 4 && phoneDigits.contains(queryDigits) ->
                    consider(contact, 0.93, "phone_fragment", ContactMatchKind.PHONE)

                nickNorms.any { softQuery.length >= 3 && phoneticSoftKey(it) == softQuery } ->
                    consider(contact, 0.91, "phonetic_nickname", ContactMatchKind.PHONETIC)

                nameNorm.split(" ").any { it == strippedQuery } ||
                    nickNorms.any { it.split(" ").any { tok -> tok == strippedQuery } } ->
                    consider(contact, 0.90, "token_match", ContactMatchKind.EXACT)

                softQuery.length >= 3 && phoneticSoftKey(nameNorm) == softQuery ->
                    consider(contact, 0.89, "phonetic_name", ContactMatchKind.PHONETIC)

                nameNorm.split(" ").any { softQuery.length >= 3 && phoneticSoftKey(it) == softQuery } ->
                    consider(contact, 0.86, "phonetic_token", ContactMatchKind.PHONETIC)

                consQuery.length >= 3 && (
                    consonantSkeleton(nameNorm) == consQuery ||
                        nameNorm.split(" ").any { it.length >= 3 && consonantSkeleton(it) == consQuery } ||
                        nickNorms.any { consonantSkeleton(it) == consQuery }
                    ) ->
                    consider(contact, 0.84, "consonant_skeleton", ContactMatchKind.PHONETIC)

                // Law 5: Never match loose short substrings (e.g. "ram" inside "Ramesh").
                // Only allow prefix match on >= 4-char queries or exact token matches on org/email local-part.
                (strippedQuery.length >= 4 && (
                    nameNorm.split(" ").any { it.startsWith(strippedQuery) } ||
                        nickNorms.any { n -> n.split(" ").any { it.startsWith(strippedQuery) } }
                    )) ||
                    (emailLower.isNotEmpty() && emailLower.substringBefore('@') == rawLowerQuery) ||
                    (orgNorm.isNotEmpty() && orgNorm.split(" ").any { it == strippedQuery }) ->
                    consider(contact, 0.80, "prefix_or_org_token", ContactMatchKind.PREFIX)

                else -> {
                    val nameTokens = nameNorm.split(" ").filter { it.length >= 3 }
                    val nickTokens = nickNorms.flatMap { it.split(" ") }.filter { it.length >= 3 }
                    val candidateStrings = (listOf(nameNorm) + nickNorms + nameTokens + nickTokens)
                        .map { it.trim() }
                        .filter { it.length >= 3 }
                        .distinct()
                    var bestDist = Int.MAX_VALUE
                    var sim = 0.0
                    for (candidate in candidateStrings) {
                        val cSoft = phoneticSoftKey(candidate)
                        val dist = damerauLevenshtein(cSoft, softQuery)
                        val maxLen = maxOf(softQuery.length, cSoft.length, 3)
                        val candidateSim = 1.0 - (dist.toDouble() / maxLen.toDouble())
                        if (dist < bestDist || (dist == bestDist && candidateSim > sim)) {
                            bestDist = dist
                            sim = candidateSim
                        }
                    }

                    val queryTokens = strippedQuery.split(" ").filter { it.length >= 3 }
                    val allCandidateTokens = (nameTokens + nickTokens).map { phoneticSoftKey(it) }.filter { it.length >= 3 }
                    val multiTokenMatch = queryTokens.size >= 2 &&
                        allCandidateTokens.isNotEmpty() &&
                        queryTokens.all { qt ->
                            val qSoft = phoneticSoftKey(qt)
                            allCandidateTokens.any { ct ->
                                val d = damerauLevenshtein(qSoft, ct)
                                val m = maxOf(qSoft.length, ct.length, 3)
                                d <= 1 || (d <= 2 && 1.0 - d.toDouble() / m.toDouble() >= 0.65)
                            }
                        }

                    // Law 5: Prevent short 3-char queries (like "ram") from fuzzy-matching longer unrelated names.
                    val minFuzzyQueryLen = if (bestDist <= 1) 4 else 5
                    if ((softQuery.length >= minFuzzyQueryLen && bestDist <= 2 && sim >= 0.72) || multiTokenMatch) {
                        val effectiveSim = if (bestDist <= 2 && sim >= 0.72) sim else 0.85
                        consider(
                            contact,
                            (0.60 + effectiveSim * 0.25).coerceAtMost(0.83),
                            "fuzzy_phonetic",
                            ContactMatchKind.FUZZY
                        )
                    }
                }
            }
        }

        return candidates.values.sortedByDescending { it.score }
    }

    /**
     * Explicit disambiguation helper (Law 5): returns a single contact ONLY when unambiguously
     * best-matched, otherwise returns all tied/close candidates so callers ask the user instead
     * of silently picking the first hit.
     */
    fun resolveWithDisambiguation(
        query: String,
        contacts: List<ContactRecord>,
        aliases: List<ContactAliasRecord>
    ): ContactResolutionOutcome {
        val ranked = resolve(query, contacts, aliases)
        if (ranked.isEmpty()) return ContactResolutionOutcome.NoMatch
        if (ranked.size == 1) return ContactResolutionOutcome.Unique(ranked.first())
        val top = ranked[0]
        val second = ranked[1]
        return if (top.score >= 0.96 && top.score - second.score >= 0.04) {
            ContactResolutionOutcome.Unique(top)
        } else if (top.score - second.score < 0.08) {
            ContactResolutionOutcome.Ambiguous(ranked.filter { top.score - it.score < 0.08 }.take(5))
        } else {
            ContactResolutionOutcome.Unique(top)
        }
    }
}

sealed class ContactResolutionOutcome {
    data class Unique(val match: ContactMatchResult) : ContactResolutionOutcome()
    data class Ambiguous(val candidates: List<ContactMatchResult>) : ContactResolutionOutcome()
    data object NoMatch : ContactResolutionOutcome()
}
