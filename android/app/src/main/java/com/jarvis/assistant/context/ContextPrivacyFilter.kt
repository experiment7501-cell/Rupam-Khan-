package com.jarvis.assistant.context

import java.util.Locale

/**
 * Privacy & compaction engine for `JarvisContextEngine`.
 *
 * Enforces two strict tiers:
 * 1. Full blanking: Inside banking, UPI, payment wallet, authenticator, or password-manager
 *    apps — or whenever `ScreenVisionGate.isPaused()` is true — `screenSummary` is strictly `""`.
 * 2. Field & token masking: In all other apps, password nodes (`isPassword`), OTPs, PINs,
 *    CVVs, card numbers, Aadhaar numbers, and API tokens are replaced with `[REDACTED]`, and
 *    the compacted summary is strictly capped to `MAX_SCREEN_SUMMARY_CHARS` (~500 chars).
 */
object ContextPrivacyFilter {

    const val MAX_SCREEN_SUMMARY_CHARS = 500
    const val REDACTED_TOKEN = "[REDACTED]"

    private val SENSITIVE_EXACT_PACKAGES: Set<String> = setOf(
        // Indian UPI & Payment apps
        "com.phonepe.app",
        "com.phonepe.app.business",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "com.paytmmall",
        "com.paytm.business",
        "in.org.npci.upiapp",
        "com.dreamplug.androidapp",
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.bharatpe.app",
        "com.postpe.app",
        "com.whatsapp.payments",
        "in.juspay.nammayatri.pay",
        "com.slice.android",
        "com.jupiter.money",
        "com.fi.money",
        "com.naviapp",
        // Global wallets & payment apps
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
        "com.google.android.apps.walletnfcrel",
        "com.samsung.android.spay",
        "com.revolut.revolut",
        "com.wise.android",
        // Major Indian & Global banking apps
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.hdfcbank.payzapp",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.kotak.bank.mobile",
        "com.bankofbaroda.mconnect",
        "com.canarabank.mobility",
        "com.Version1",
        "com.pnb.one",
        "com.unionbank.ecommerce.mobile.android",
        "com.infrasofttech.indianbank",
        "com.idfcfirstbank.optimus",
        "com.indusind.indusmobile",
        "com.yesbank",
        "com.rblbank.mobank",
        "com.federalbank.fedmobile",
        "com.chase.sig.android",
        "com.infonow.bofa",
        "com.wf.wellsfargomobile",
        "com.citi.citimobile",
        "com.capitalone.mobilebanking",
        "com.americanexpress.android.acctsvcs.us",
        // Investment / Trading / Crypto
        "com.zerodha.kite3",
        "com.nextbillion.groww",
        "in.upstox.app",
        "com.msf.angelmobile",
        "io.metamask",
        "com.coinbase.android",
        "com.binance.dev",
        "com.wallet.crypto.trustapp",
        // Authenticators & Password Managers
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.duosecurity.duomobile",
        "com.okta.android.auth",
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "com.lastpass.lpandroid",
        "com.dashlane",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "proton.android.pass",
        "com.nordpass.android.app.password.manager",
        "com.enpass.android",
        // Android system lock / credential confirmers
        "com.android.keychain",
        "com.android.credentialmanager"
    )

    private val SENSITIVE_PACKAGE_SUBSTRINGS: List<String> = listOf(
        ".bank.",
        "mobilebanking",
        "netbanking",
        "banking",
        "upiapp",
        "authenticator",
        "passwordmanager",
        "password.manager",
        "keepass",
        "keychain",
        "bitwarden",
        "1password",
        "lastpass",
        "dashlane",
        "credentialmanager",
        "wallet.crypto"
    )

    private val SENSITIVE_LABEL_KEYWORDS: List<String> = listOf(
        "authenticator",
        "password manager",
        "netbanking",
        "mobile banking",
        "google pay",
        "phonepe",
        "paytm",
        "bhim upi",
        "yono sbi",
        "imobile",
        "hdfc bank",
        "icici bank",
        "axis mobile",
        "kotak bank",
        "bitwarden",
        "1password",
        "lastpass",
        "keepass"
    )

    private val SENSITIVE_FIELD_HINTS: List<String> = listOf(
        "password",
        "passwd",
        "passcode",
        "pin_input",
        "pin_entry",
        "upi_pin",
        "mpin",
        "tpin",
        "otp",
        "cvv",
        "cvc",
        "card_number",
        "cardnumber",
        "account_number",
        "aadhaar",
        "aadhar",
        "secret_key",
        "recovery_phrase",
        "seed_phrase",
        "security_code"
    )

    private val MESSAGING_PACKAGES: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.instagram.android",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "nekox.messenger",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "com.facebook.orca",
        "com.facebook.mlite",
        "org.thoughtcrime.securesms",
        "com.snapchat.android",
        "com.discord",
        "com.slack",
        "com.microsoft.teams",
        "com.twitter.android",
        "com.viber.voip",
        "jp.naver.line.android"
    )

    private val LABELED_SECRET_REGEX = Regex(
        pattern = "(?i)\\b(otp|one[-\\s]?time\\s+password|mpin|upi\\s*pin|pin|cvv|cvc|passcode|password|verification\\s+code|security\\s+code|auth\\s+code)\\b(\\s*(?:is|:|=|#|-)?\\s*)([A-Za-z0-9\\-]{3,16})"
    )

    private val PREFIXED_OTP_DIGIT_REGEX = Regex(
        pattern = "(?i)\\b(\\d{4,8})\\b(?=\\s+(?:is\\s+your|is\\s+the)?\\s*(?:otp|verification|security|login|auth|upi)\\b)"
    )

    private val CARD_NUMBER_REGEX = Regex(
        pattern = "\\b(?:\\d[ -]?){13,19}\\b"
    )

    private val AADHAAR_REGEX = Regex(
        pattern = "\\b\\d{4}\\s\\d{4}\\s\\d{4}\\b"
    )

    private val MASKED_BULLETS_REGEX = Regex(
        pattern = "[•●*]{4,}"
    )

    private val API_TOKEN_REGEX = Regex(
        pattern = "\\b(?:AIza[0-9A-Za-z_\\-]{20,}|sk-[A-Za-z0-9_\\-]{16,}|ghp_[A-Za-z0-9]{20,})\\b"
    )

    private val MULTI_SPACE_REGEX = Regex("\\s+")

    /**
     * Returns true if the foreground package or readable app label belongs to a banking,
     * UPI, payment, trading/crypto, authenticator, or password manager application.
     */
    @JvmStatic
    fun isSensitivePackageOrApp(packageName: String?, appLabel: String = ""): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val label = appLabel.trim().lowercase(Locale.ROOT)
        if (pkg.isNotEmpty()) {
            if (SENSITIVE_EXACT_PACKAGES.any { it.equals(pkg, ignoreCase = true) }) {
                return true
            }
            if (SENSITIVE_PACKAGE_SUBSTRINGS.any { pkg.contains(it) }) {
                return true
            }
        }
        if (label.isNotEmpty() && SENSITIVE_LABEL_KEYWORDS.any { label.contains(it) }) {
            return true
        }
        return false
    }

    /**
     * Returns true if the package is a recognized messaging/chat application.
     */
    @JvmStatic
    fun isMessagingAppPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pkg.isEmpty()) return false
        return pkg in MESSAGING_PACKAGES ||
            pkg.startsWith("com.whatsapp") ||
            pkg.startsWith("org.telegram")
    }

    /**
     * Returns true when a node's view ID or content description indicates a sensitive input field.
     */
    fun isSensitiveFieldHint(resourceId: String, contentDescription: String): Boolean {
        val idLower = resourceId.trim().lowercase(Locale.ROOT)
        val descLower = contentDescription.trim().lowercase(Locale.ROOT)
        if (idLower.isNotEmpty() && SENSITIVE_FIELD_HINTS.any { idLower.contains(it) }) {
            return true
        }
        if (descLower.isNotEmpty() && SENSITIVE_FIELD_HINTS.any { descLower.contains(it) }) {
            return true
        }
        return false
    }

    /**
     * Masks password nodes, sensitive fields, OTPs, PINs, CVVs, card numbers, and tokens.
     */
    fun sanitizeTextSegment(
        raw: String,
        isPasswordNode: Boolean = false,
        resourceId: String = "",
        contentDescription: String = ""
    ): String {
        if (isPasswordNode) return REDACTED_TOKEN
        val trimmed = raw.trim().replace(MULTI_SPACE_REGEX, " ")
        if (trimmed.isEmpty()) return ""
        if (isSensitiveFieldHint(resourceId, contentDescription)) {
            return REDACTED_TOKEN
        }

        var cleaned = trimmed
        cleaned = API_TOKEN_REGEX.replace(cleaned, REDACTED_TOKEN)
        cleaned = MASKED_BULLETS_REGEX.replace(cleaned, REDACTED_TOKEN)
        cleaned = LABELED_SECRET_REGEX.replace(cleaned) { m ->
            "${m.groupValues[1]}: $REDACTED_TOKEN"
        }
        cleaned = PREFIXED_OTP_DIGIT_REGEX.replace(cleaned, REDACTED_TOKEN)
        cleaned = CARD_NUMBER_REGEX.replace(cleaned) { match ->
            val digitsOnly = match.value.count { it.isDigit() }
            if (digitsOnly in 13..19) REDACTED_TOKEN else match.value
        }
        cleaned = AADHAAR_REGEX.replace(cleaned, REDACTED_TOKEN)
        return cleaned.trim()
    }

    /**
     * Builds a compact, privacy-filtered screen summary capped strictly at `maxChars` (~500 chars).
     * Returns `""` when `isScreenVisionPaused` is true or when a banking/UPI/auth app is open.
     */
    fun buildCompactScreenSummary(
        packageName: String,
        appLabel: String,
        rawSnippets: List<ScreenTextItem>,
        isScreenVisionPaused: Boolean,
        maxChars: Int = MAX_SCREEN_SUMMARY_CHARS
    ): String {
        if (isScreenVisionPaused) return ""
        if (isSensitivePackageOrApp(packageName, appLabel)) return ""
        if (rawSnippets.isEmpty()) return ""

        val safeLimit = maxChars.coerceIn(64, MAX_SCREEN_SUMMARY_CHARS)
        val deduped = LinkedHashSet<String>()
        for (item in rawSnippets) {
            val sanitized = sanitizeTextSegment(
                raw = item.text,
                isPasswordNode = item.isPasswordNode,
                resourceId = item.resourceId,
                contentDescription = item.contentDescription
            )
            if (sanitized.isEmpty()) continue
            // Skip tiny 1-char punctuation/icon noise unless it is REDACTED
            if (sanitized != REDACTED_TOKEN && sanitized.length == 1 && !sanitized[0].isLetterOrDigit()) {
                continue
            }
            deduped.add(sanitized)
            if (deduped.size >= 24) break
        }
        if (deduped.isEmpty()) return ""

        val sb = StringBuilder(safeLimit)
        for (segment in deduped) {
            val sep = if (sb.isEmpty()) "" else " | "
            if (sb.length + sep.length + segment.length <= safeLimit) {
                sb.append(sep).append(segment)
            } else {
                val remaining = safeLimit - sb.length - sep.length
                if (remaining >= 12) {
                    sb.append(sep).append(segment.take(remaining - 3).trimEnd()).append("...")
                }
                break
            }
        }
        return sb.toString().take(safeLimit)
    }
}
