package com.jarvis.assistant.automation

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class InstalledAppEntry(
    val label: String,
    val packageName: String,
    val componentClassName: String = "",
    val isWorkProfile: Boolean = false
)

data class AppMatchResult(
    val entry: InstalledAppEntry,
    val score: Int,
    val reason: String
)

/**
 * Pure-Kotlin Smart App Discovery & Fuzzy Launcher Matcher.
 * Normalizes multilingual commands ("youtube kholo", "insta app", "gpay"), expands
 * acronyms & categories, tolerates typos via Levenshtein similarity, and always selects
 * the single closest launchable candidate automatically.
 */
object AppDiscoveryMatcher {

    private val NOISE_WORDS = setOf(
        "open", "launch", "start", "run", "show", "app", "application",
        "please", "pls", "plz", "the", "my", "kholo", "khol", "khulo",
        "chalu", "karo", "koro", "chalao", "on", "kar", "do", "de",
        "jarvis", "bhai", "android", "wala"
    )

    private data class AliasRule(
        val targets: List<String>,
        val preferredPackages: List<String> = emptyList()
    )

    private val ALIAS_RULES: Map<String, AliasRule> = mapOf(
        "wa" to AliasRule(listOf("whatsapp"), listOf("com.whatsapp", "com.whatsapp.w4b")),
        "watsapp" to AliasRule(listOf("whatsapp"), listOf("com.whatsapp")),
        "whatsap" to AliasRule(listOf("whatsapp"), listOf("com.whatsapp")),
        "whatsapp" to AliasRule(listOf("whatsapp"), listOf("com.whatsapp", "com.whatsapp.w4b")),
        "whatsapp business" to AliasRule(listOf("whatsapp business"), listOf("com.whatsapp.w4b")),
        "wa business" to AliasRule(listOf("whatsapp business"), listOf("com.whatsapp.w4b")),
        "ig" to AliasRule(listOf("instagram"), listOf("com.instagram.android", "com.instagram.lite")),
        "insta" to AliasRule(listOf("instagram"), listOf("com.instagram.android", "com.instagram.lite")),
        "instagram" to AliasRule(listOf("instagram"), listOf("com.instagram.android", "com.instagram.lite")),
        "fb" to AliasRule(listOf("facebook"), listOf("com.facebook.katana", "com.facebook.lite")),
        "facebook" to AliasRule(listOf("facebook"), listOf("com.facebook.katana", "com.facebook.lite")),
        "messenger" to AliasRule(listOf("messenger"), listOf("com.facebook.orca", "com.facebook.mlite")),
        "tg" to AliasRule(listOf("telegram"), listOf("org.telegram.messenger", "org.thunderdog.challegram", "org.telegram.plus")),
        "tele" to AliasRule(listOf("telegram"), listOf("org.telegram.messenger")),
        "telegram" to AliasRule(listOf("telegram"), listOf("org.telegram.messenger", "org.thunderdog.challegram", "org.telegram.plus")),
        "yt" to AliasRule(listOf("youtube"), listOf("com.google.android.youtube")),
        "youtube" to AliasRule(listOf("youtube"), listOf("com.google.android.youtube")),
        "yt music" to AliasRule(listOf("yt music", "youtube music"), listOf("com.google.android.apps.youtube.music")),
        "youtube music" to AliasRule(listOf("yt music", "youtube music"), listOf("com.google.android.apps.youtube.music")),
        "music" to AliasRule(
            listOf("spotify", "yt music", "youtube music", "apple music", "jiosaavn", "wynk", "gaana", "music"),
            listOf("com.spotify.music", "com.google.android.apps.youtube.music", "com.sec.android.app.music", "com.miui.player")
        ),
        "song" to AliasRule(listOf("spotify", "yt music", "music", "jiosaavn", "wynk"), listOf("com.spotify.music")),
        "songs" to AliasRule(listOf("spotify", "yt music", "music", "jiosaavn", "wynk"), listOf("com.spotify.music")),
        "gpay" to AliasRule(listOf("google pay", "gpay"), listOf("com.google.android.apps.nbu.paisa.user")),
        "google pay" to AliasRule(listOf("google pay", "gpay"), listOf("com.google.android.apps.nbu.paisa.user")),
        "tez" to AliasRule(listOf("google pay", "gpay"), listOf("com.google.android.apps.nbu.paisa.user")),
        "upi" to AliasRule(listOf("google pay", "gpay", "phonepe", "paytm", "bhim", "cred"), listOf("com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm")),
        "payment" to AliasRule(listOf("google pay", "gpay", "phonepe", "paytm"), listOf("com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm")),
        "phonepe" to AliasRule(listOf("phonepe"), listOf("com.phonepe.app")),
        "paytm" to AliasRule(listOf("paytm"), listOf("net.one97.paytm")),
        "camera" to AliasRule(
            listOf("camera", "open camera", "gcam"),
            listOf("com.google.android.GoogleCamera", "com.sec.android.app.camera", "com.android.camera", "com.android.camera2", "com.oplus.camera", "com.oneplus.camera", "com.vivo.camera", "com.motorola.camera3")
        ),
        "cam" to AliasRule(
            listOf("camera"),
            listOf("com.google.android.GoogleCamera", "com.sec.android.app.camera", "com.android.camera", "com.oplus.camera", "com.oneplus.camera")
        ),
        "gallery" to AliasRule(
            listOf("gallery", "photos", "google photos", "album"),
            listOf("com.sec.android.gallery3d", "com.miui.gallery", "com.coloros.gallery3d", "com.oneplus.gallery", "com.vivo.gallery", "com.google.android.apps.photos")
        ),
        "photos" to AliasRule(
            listOf("photos", "google photos", "gallery"),
            listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery")
        ),
        "files" to AliasRule(
            listOf("files", "my files", "files by google", "file manager"),
            listOf("com.google.android.apps.nbu.files", "com.sec.android.app.myfiles", "com.mi.android.globalFileexplorer", "com.coloros.filemanager", "com.android.documentsui")
        ),
        "file manager" to AliasRule(
            listOf("file manager", "my files", "files", "files by google"),
            listOf("com.google.android.apps.nbu.files", "com.sec.android.app.myfiles", "com.mi.android.globalFileexplorer", "com.coloros.filemanager")
        ),
        "calc" to AliasRule(
            listOf("calculator"),
            listOf("com.google.android.calculator", "com.sec.android.app.popupcalculator", "com.miui.calculator", "com.coloros.calculator", "com.android.calculator2")
        ),
        "calculator" to AliasRule(
            listOf("calculator"),
            listOf("com.google.android.calculator", "com.sec.android.app.popupcalculator", "com.miui.calculator", "com.coloros.calculator", "com.android.calculator2")
        ),
        "clock" to AliasRule(
            listOf("clock", "alarm"),
            listOf("com.google.android.deskclock", "com.sec.android.app.clockpackage", "com.android.deskclock", "com.coloros.alarmclock")
        ),
        "alarm" to AliasRule(
            listOf("clock", "alarm"),
            listOf("com.google.android.deskclock", "com.sec.android.app.clockpackage", "com.android.deskclock")
        ),
        "calendar" to AliasRule(
            listOf("calendar"),
            listOf("com.google.android.calendar", "com.samsung.android.calendar", "com.xiaomi.calendar")
        ),
        "browser" to AliasRule(
            listOf("chrome", "brave", "samsung internet", "firefox", "edge", "opera", "browser"),
            listOf("com.android.chrome", "com.brave.browser", "com.sec.android.app.sbrowser", "org.mozilla.firefox", "com.microsoft.emmx")
        ),
        "internet" to AliasRule(
            listOf("chrome", "samsung internet", "brave", "firefox", "browser"),
            listOf("com.android.chrome", "com.sec.android.app.sbrowser", "com.brave.browser")
        ),
        "chrome" to AliasRule(listOf("chrome"), listOf("com.android.chrome")),
        "maps" to AliasRule(listOf("maps", "google maps"), listOf("com.google.android.apps.maps")),
        "gmaps" to AliasRule(listOf("maps", "google maps"), listOf("com.google.android.apps.maps")),
        "navigation" to AliasRule(listOf("maps", "google maps"), listOf("com.google.android.apps.maps")),
        "gmail" to AliasRule(listOf("gmail"), listOf("com.google.android.gm")),
        "mail" to AliasRule(listOf("gmail", "outlook", "mail"), listOf("com.google.android.gm", "com.microsoft.office.outlook")),
        "email" to AliasRule(listOf("gmail", "outlook", "mail"), listOf("com.google.android.gm", "com.microsoft.office.outlook")),
        "settings" to AliasRule(listOf("settings"), listOf("com.android.settings")),
        "setting" to AliasRule(listOf("settings"), listOf("com.android.settings")),
        "phone" to AliasRule(
            listOf("jarvis phone", "phone", "dialer"),
            listOf("com.rupam.jarvis.phone", "com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer")
        ),
        "dialer" to AliasRule(
            listOf("jarvis phone", "phone", "dialer"),
            listOf("com.rupam.jarvis.phone", "com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer")
        ),
        "jarvis phone" to AliasRule(listOf("jarvis phone"), listOf("com.rupam.jarvis.phone")),
        "messages" to AliasRule(
            listOf("messages", "messaging"),
            listOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms")
        ),
        "sms" to AliasRule(
            listOf("messages", "messaging"),
            listOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms")
        ),
        "notes" to AliasRule(
            listOf("keep notes", "google keep", "samsung notes", "notes", "mi notes"),
            listOf("com.google.android.keep", "com.samsung.android.app.notes", "com.miui.notes", "com.coloros.note", "com.oplus.notes")
        ),
        "keep" to AliasRule(listOf("keep notes", "google keep"), listOf("com.google.android.keep")),
        "play store" to AliasRule(listOf("google play store", "play store"), listOf("com.android.vending")),
        "playstore" to AliasRule(listOf("google play store", "play store"), listOf("com.android.vending")),
        "cab" to AliasRule(listOf("uber", "ola", "rapido", "indrive"), listOf("com.ubercab", "com.olacabs.customer", "com.rapido.passenger")),
        "taxi" to AliasRule(listOf("uber", "ola", "rapido"), listOf("com.ubercab", "com.olacabs.customer", "com.rapido.passenger")),
        "food" to AliasRule(listOf("zomato", "swiggy", "blinkit", "zepto"), listOf("com.application.zomato", "in.swiggy.android")),
        "shopping" to AliasRule(listOf("amazon", "flipkart", "myntra", "meesho"), listOf("in.amazon.mShop.android.shopping", "com.flipkart.android")),
        "ai" to AliasRule(listOf("chatgpt", "gemini", "perplexity", "claude"), listOf("com.openai.chatgpt", "com.google.android.apps.bard", "ai.perplexity.app.android")),
        "video" to AliasRule(listOf("youtube", "netflix", "prime video", "hotstar", "jiohotstar", "mx player"), listOf("com.google.android.youtube", "com.netflix.mediaclient")),
        "contacts" to AliasRule(listOf("contacts"), listOf("com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts")),
        "recorder" to AliasRule(listOf("recorder", "voice recorder", "sound recorder"), listOf("com.google.android.apps.recorder", "com.sec.android.app.voicenote", "com.android.soundrecorder"))
    )

    fun cleanQuery(raw: String): String {
        val normalized = normalizeText(raw)
        if (normalized.isEmpty()) return ""
        val tokens = normalized.split(' ').filter { it.isNotBlank() && it !in NOISE_WORDS }
        return if (tokens.isNotEmpty()) tokens.joinToString(" ") else normalized
    }

    fun normalizeText(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9.+\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Always selects the single closest installed app match above a safe fuzzy floor.
     */
    fun findClosestMatch(rawQuery: String, installedApps: List<InstalledAppEntry>): AppMatchResult? {
        if (installedApps.isEmpty()) return null
        val rawLower = rawQuery.trim().lowercase(Locale.ROOT)
        if (rawLower.isEmpty()) return null

        // 1. Direct exact package match
        installedApps.firstOrNull { it.packageName.equals(rawLower, ignoreCase = true) }?.let { entry ->
            return AppMatchResult(entry, score = 10_000, reason = "exact_package")
        }

        val cleaned = cleanQuery(rawQuery)
        if (cleaned.isEmpty()) return null
        val compactQuery = cleaned.replace(" ", "")
        val queryTokens = cleaned.split(' ').filter { it.isNotBlank() }

        val aliasRule = ALIAS_RULES[cleaned]
            ?: ALIAS_RULES[compactQuery]
            ?: ALIAS_RULES.entries
                .sortedByDescending { it.key.length }
                .firstOrNull { (k, _) ->
                    k.length >= 3 && (cleaned == k || cleaned.startsWith("$k ") || cleaned.endsWith(" $k"))
                }?.value

        var bestResult: AppMatchResult? = null
        for (entry in installedApps) {
            val evaluated = scoreEntry(
                entry = entry,
                cleanedQuery = cleaned,
                compactQuery = compactQuery,
                queryTokens = queryTokens,
                aliasRule = aliasRule
            )
            if (bestResult == null || evaluated.score > bestResult.score) {
                bestResult = evaluated
            }
        }

        return bestResult?.takeIf { it.score >= MIN_CONFIDENCE_SCORE }
    }

    private fun scoreEntry(
        entry: InstalledAppEntry,
        cleanedQuery: String,
        compactQuery: String,
        queryTokens: List<String>,
        aliasRule: AliasRule?
    ): AppMatchResult {
        val labelNorm = normalizeText(entry.label)
        val labelCompact = labelNorm.replace(" ", "")
        val labelTokens = labelNorm.split(' ').filter { it.isNotBlank() }
        val pkgLower = entry.packageName.lowercase(Locale.ROOT)
        val pkgTokens = pkgLower.split('.').filter { it.length >= 2 && it !in COMMON_PKG_NOISE }

        var score = 0
        var reason = "fuzzy"

        // Exact label match
        if (labelNorm == cleanedQuery || labelCompact == compactQuery) {
            score = max(score, 950)
            reason = "exact_label"
        }

        // Alias / category preferred packages
        if (aliasRule != null) {
            val pkgIdx = aliasRule.preferredPackages.indexOfFirst { it.equals(pkgLower, ignoreCase = true) }
            if (pkgIdx >= 0) {
                val boost = 910 - (pkgIdx * 12)
                if (boost > score) {
                    score = boost
                    reason = "alias_package"
                }
            }
            for ((idx, aliasTarget) in aliasRule.targets.withIndex()) {
                val targetNorm = normalizeText(aliasTarget)
                val targetCompact = targetNorm.replace(" ", "")
                val priorityDecay = idx * 14
                when {
                    labelNorm == targetNorm || labelCompact == targetCompact -> {
                        val s = 885 - priorityDecay
                        if (s > score) {
                            score = s
                            reason = "alias_exact_label"
                        }
                    }
                    labelNorm.startsWith(targetNorm) || labelNorm.contains(" $targetNorm") -> {
                        val s = 820 - priorityDecay
                        if (s > score) {
                            score = s
                            reason = "alias_partial_label"
                        }
                    }
                    pkgTokens.any { it == targetCompact || it.contains(targetCompact) } -> {
                        val s = 770 - priorityDecay
                        if (s > score) {
                            score = s
                            reason = "alias_pkg_token"
                        }
                    }
                }
            }
        }

        // Prefix / whole-token / substring label matches
        if (labelNorm.startsWith(cleanedQuery) || labelCompact.startsWith(compactQuery)) {
            val lenDiffPenalty = abs(labelCompact.length - compactQuery.length).coerceAtMost(25)
            val s = 830 - lenDiffPenalty * 3
            if (s > score) {
                score = s
                reason = "label_prefix"
            }
        }

        if (labelTokens.isNotEmpty() && queryTokens.isNotEmpty()) {
            val exactTokenHits = queryTokens.count { q -> labelTokens.any { it == q } }
            val prefixTokenHits = queryTokens.count { q -> q.length >= 2 && labelTokens.any { it.startsWith(q) } }
            if (exactTokenHits > 0) {
                val coverage = (exactTokenHits * 100) / queryTokens.size
                val s = 540 + (coverage * 2) - abs(labelTokens.size - queryTokens.size) * 12
                if (s > score) {
                    score = s
                    reason = "token_match"
                }
            } else if (prefixTokenHits > 0) {
                val coverage = (prefixTokenHits * 100) / queryTokens.size
                val s = 480 + (coverage * 2) - abs(labelTokens.size - queryTokens.size) * 10
                if (s > score) {
                    score = s
                    reason = "token_prefix"
                }
            }
        }

        if (compactQuery.length >= 3 && (labelCompact.contains(compactQuery) || pkgTokens.any { it.contains(compactQuery) })) {
            val s = if (labelCompact.contains(compactQuery)) 680 else 610
            if (s > score) {
                score = s
                reason = "substring"
            }
        }

        // Initialism / acronym match (e.g. "gp" -> "Google Pay", "ytm" -> "YT Music")
        if (compactQuery.length in 2..5 && labelTokens.size >= compactQuery.length) {
            val initials = labelTokens.joinToString("") { it.first().toString() }
            if (initials.startsWith(compactQuery)) {
                val s = if (initials == compactQuery) 735 else 640
                if (s > score) {
                    score = s
                    reason = "acronym"
                }
            }
        }

        // Typo tolerance via Levenshtein similarity against full label and individual tokens
        if (compactQuery.length >= 3) {
            val distFull = levenshtein(compactQuery, labelCompact)
            val maxLen = max(compactQuery.length, labelCompact.length).coerceAtLeast(1)
            val similarity = ((1.0 - distFull.toDouble() / maxLen) * 100.0).toInt()
            if (similarity >= 58) {
                val s = 380 + similarity * 4
                if (s > score) {
                    score = s
                    reason = "typo_full"
                }
            }

            for (tok in labelTokens) {
                if (tok.length < 3) continue
                val distTok = levenshtein(compactQuery, tok)
                val maxTok = max(compactQuery.length, tok.length)
                val tokSim = ((1.0 - distTok.toDouble() / maxTok) * 100.0).toInt()
                if (tokSim >= 65) {
                    val s = 350 + tokSim * 4 - (labelTokens.size - 1) * 8
                    if (s > score) {
                        score = s
                        reason = "typo_token"
                    }
                }
            }
        }

        // Slight preference for primary profile over duplicate work profile unless query specifies work
        if (entry.isWorkProfile && !cleanedQuery.contains("work")) {
            score -= 10
        }

        return AppMatchResult(entry = entry, score = score, reason = reason)
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private const val MIN_CONFIDENCE_SCORE = 520
    private val COMMON_PKG_NOISE = setOf("com", "org", "net", "in", "android", "google", "app", "apps", "mobile", "client", "sec", "miui")
}
