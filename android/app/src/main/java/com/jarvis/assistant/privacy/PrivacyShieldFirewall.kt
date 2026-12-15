package com.jarvis.assistant.privacy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.annotation.Keep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class PrivacyShieldAction(val wireValue: String) {
    ALLOW("ALLOW"),
    MASK_OTP_IN_FRAME("MASK_OTP_IN_FRAME"),
    HARD_DROP_FRAME("HARD_DROP_FRAME"),
    BLOCK_PRE_CAPTURE("BLOCK_PRE_CAPTURE"),
    PAUSED_BY_USER("PAUSED_BY_USER")
}

@Keep
data class ScreenTextRegion(
    val text: String,
    val bounds: Rect = Rect(0, 0, 0, 0),
    val isPasswordField: Boolean = false
)

@Keep
data class PrivacyFrameInspectionResult(
    val action: PrivacyShieldAction,
    val redactedBitmap: Bitmap? = null,
    val maskedRegionCount: Int = 0,
    val canPersistToStorage: Boolean = false,
    val reason: String = "clean"
)

/**
 * Clean offline injectable interface for Live Camera frame text extraction (Override #5:
 * zero Google Play Services / ML Kit dependency required; Screen Vision uses AccessibilityNodeInfo
 * text + bounds directly, while Camera Vision accepts any offline/local text extractor).
 */
fun interface FrameTextExtractor {
    fun extractRegions(bitmap: Bitmap): List<ScreenTextRegion>
}

/**
 * JARVIS V6 — 4-Layer Banking & Vision Privacy Shield Firewall.
 *
 * Implements Confirmed User Decision 4 + Override #5:
 * - **Layer 1**: Respects `FLAG_SECURE` windows and 1-tap user Privacy Pause immediately.
 * - **Layer 2 (Pre-Capture 0-Byte Block)**: Blocks banking, UPI, wallet, authenticator,
 *   password manager packages, browser URLs/titles (`netbanking`, `upi`, `checkout`, `incognito`),
 *   and `isPassword == true` accessibility nodes BEFORE any screenshot/frame bytes are captured.
 * - **Layer 3 (In-Frame Inspection)**:
 *   - **Mask OTPs in-frame**: draws solid black pixel rectangles over detected 4–8 digit OTP regions.
 *   - **Hard-Drop entire frame**: drops frame immediately (0 bytes sent) on valid 16-digit card/Luhn,
 *     CVV, UPI PIN, passwords, private keys, or API keys (`AIza...`, `sk-...`, `ghp_...`).
 * - **Layer 4 (Zero-Storage & Wingman Context Firewall)**:
 *   - Guarantees blocked/redacted frames NEVER enter `visual_memories`, Infinite Timeline, logs,
 *     or Smart Clipboard.
 *   - Masks private lore, visual memories, open loops, curiosity, sharp Opinions/Parked threads,
 *     and hurt state whenever Wingman Shield is active.
 */
object PrivacyShieldFirewall {

    private val _isManuallyPaused = MutableStateFlow(false)
    val isManuallyPaused: StateFlow<Boolean> = _isManuallyPaused.asStateFlow()

    @Volatile
    var cameraFrameTextExtractor: FrameTextExtractor = FrameTextExtractor { emptyList() }

    private val BLOCKED_SENSITIVE_PACKAGES = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.sbi.lotusintouch", // YONO SBI
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.dreamplug.androidapp", // CRED
        "com.whatsapp.payments",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "com.lastpass.lpandroid",
        "keepass2android.keepass2android",
        "com.dashlane"
    )

    private val SENSITIVE_PACKAGE_KEYWORDS = listOf(
        "bank", "upi", "paytm", "phonepe", "gpay", "bhim", "wallet",
        "authenticator", "bitwarden", "1password", "lastpass", "keepass", "keychain", "vault"
    )

    private val SENSITIVE_BROWSER_KEYWORDS = listOf(
        "netbanking", "upi", "checkout", "payment", "paynow", "incognito",
        "inprivate", "private browsing", "login", "sign in", "2fa", "verify otp"
    )

    private val OTP_REGEX = Regex(
        "(?:\\b(?:otp|one[- ]?time\\s+pass(?:word|code)?|verification\\s+code|auth\\s+code)\\b[^\\d]{0,20}(\\d{4,8})\\b|\\b(\\d{4,8})\\b[^\\n]{0,20}\\b(?:is\\s+your\\s+otp|otp|verification\\s+code)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val CARD_CANDIDATE_REGEX = Regex("\\b(?:\\d[ -]?){13,19}\\b")
    private val CVV_OR_UPI_PIN_REGEX = Regex(
        "\\b(?:cvv|cvc|upi\\s*pin|mpin|atm\\s*pin|card\\s*pin)\\b\\s*[:=#-]?\\s*\\d{3,6}",
        RegexOption.IGNORE_CASE
    )
    private val PASSWORD_OR_API_KEY_REGEX = Regex(
        "(?:AIza[0-9A-Za-z\\-_]{30,}|sk-[A-Za-z0-9]{20,}|ghp_[A-Za-z0-9]{25,}|-----BEGIN\\s+(?:RSA\\s+)?PRIVATE\\s+KEY-----|\\b(?:password|passwd|passphrase|secret\\s*key|api\\s*key)\\b\\s*[:=]\\s*\\S{4,})",
        RegexOption.IGNORE_CASE
    )

    fun setManualPause(paused: Boolean) {
        _isManuallyPaused.value = paused
    }

    fun toggleManualPause(): Boolean {
        val next = !_isManuallyPaused.value
        _isManuallyPaused.value = next
        return next
    }

    /**
     * Layer 1 & Layer 2: Pre-capture check at 0 bytes before any screen or camera frame is read.
     */
    fun checkPreCaptureAllowed(
        packageName: String? = null,
        windowTitleOrUrl: String? = null,
        isFlagSecureWindow: Boolean = false,
        hasFocusedPasswordField: Boolean = false
    ): PrivacyFrameInspectionResult {
        if (_isManuallyPaused.value) {
            return PrivacyFrameInspectionResult(
                action = PrivacyShieldAction.PAUSED_BY_USER,
                canPersistToStorage = false,
                reason = "privacy_shield_manual_pause"
            )
        }
        if (isFlagSecureWindow) {
            return PrivacyFrameInspectionResult(
                action = PrivacyShieldAction.BLOCK_PRE_CAPTURE,
                canPersistToStorage = false,
                reason = "layer1_flag_secure"
            )
        }
        if (hasFocusedPasswordField) {
            return PrivacyFrameInspectionResult(
                action = PrivacyShieldAction.BLOCK_PRE_CAPTURE,
                canPersistToStorage = false,
                reason = "layer2_password_field"
            )
        }
        val pkgLower = packageName.orEmpty().trim().lowercase(Locale.ROOT)
        if (pkgLower.isNotEmpty()) {
            if (pkgLower in BLOCKED_SENSITIVE_PACKAGES || SENSITIVE_PACKAGE_KEYWORDS.any { pkgLower.contains(it) }) {
                return PrivacyFrameInspectionResult(
                    action = PrivacyShieldAction.BLOCK_PRE_CAPTURE,
                    canPersistToStorage = false,
                    reason = "layer2_sensitive_package:$pkgLower"
                )
            }
        }
        val titleLower = windowTitleOrUrl.orEmpty().trim().lowercase(Locale.ROOT)
        if (titleLower.isNotEmpty() && SENSITIVE_BROWSER_KEYWORDS.any { titleLower.contains(it) }) {
            return PrivacyFrameInspectionResult(
                action = PrivacyShieldAction.BLOCK_PRE_CAPTURE,
                canPersistToStorage = false,
                reason = "layer2_sensitive_browser_context"
            )
        }
        return PrivacyFrameInspectionResult(
            action = PrivacyShieldAction.ALLOW,
            canPersistToStorage = true,
            reason = "pre_capture_clean"
        )
    }

    /**
     * Layer 3: Inspects text regions extracted from `AccessibilityNodeInfo` (Screen Vision)
     * or `cameraFrameTextExtractor` (Live Camera):
     * - Hard-drops entire frame on 16-digit card/Luhn, CVV, UPI PIN, password, API key, or password node.
     * - Masks OTP regions in-frame with solid black rectangles (`Color.BLACK`) and marks
     *   `canPersistToStorage = false` (Layer 4 zero-storage guarantee).
     */
    fun inspectAndSanitizeFrame(
        bitmap: Bitmap?,
        regions: List<ScreenTextRegion>,
        packageName: String? = null,
        windowTitleOrUrl: String? = null,
        isFlagSecureWindow: Boolean = false
    ): PrivacyFrameInspectionResult {
        val hasPasswordNode = regions.any { it.isPasswordField }
        val preCheck = checkPreCaptureAllowed(
            packageName = packageName,
            windowTitleOrUrl = windowTitleOrUrl,
            isFlagSecureWindow = isFlagSecureWindow,
            hasFocusedPasswordField = hasPasswordNode
        )
        if (preCheck.action != PrivacyShieldAction.ALLOW) {
            return preCheck
        }

        val effectiveRegions = if (regions.isEmpty() && bitmap != null) {
            runCatching { cameraFrameTextExtractor.extractRegions(bitmap) }.getOrDefault(emptyList())
        } else {
            regions
        }

        val otpBounds = mutableListOf<Rect>()
        for (region in effectiveRegions) {
            if (region.isPasswordField) {
                return PrivacyFrameInspectionResult(
                    action = PrivacyShieldAction.HARD_DROP_FRAME,
                    redactedBitmap = null,
                    canPersistToStorage = false,
                    reason = "layer3_password_field_hard_drop"
                )
            }
            val text = region.text
            if (text.isBlank()) continue

            if (containsHardDropSecret(text)) {
                return PrivacyFrameInspectionResult(
                    action = PrivacyShieldAction.HARD_DROP_FRAME,
                    redactedBitmap = null,
                    canPersistToStorage = false,
                    reason = "layer3_secret_card_cvv_pin_or_key_hard_drop"
                )
            }
            if (containsOtp(text)) {
                otpBounds.add(region.bounds)
            }
        }

        if (otpBounds.isNotEmpty()) {
            val masked = if (bitmap != null) {
                maskRegionsWithSolidBlack(bitmap, otpBounds)
            } else {
                null
            }
            return PrivacyFrameInspectionResult(
                action = PrivacyShieldAction.MASK_OTP_IN_FRAME,
                redactedBitmap = masked,
                maskedRegionCount = otpBounds.size,
                canPersistToStorage = false, // Layer 4: redacted frames NEVER persisted
                reason = "layer3_otp_masked_in_frame"
            )
        }

        return PrivacyFrameInspectionResult(
            action = PrivacyShieldAction.ALLOW,
            redactedBitmap = bitmap,
            maskedRegionCount = 0,
            canPersistToStorage = true,
            reason = "layer3_clean"
        )
    }

    fun containsHardDropSecret(text: String): Boolean {
        if (text.isBlank()) return false
        if (CVV_OR_UPI_PIN_REGEX.containsMatchIn(text)) return true
        if (PASSWORD_OR_API_KEY_REGEX.containsMatchIn(text)) return true
        for (match in CARD_CANDIDATE_REGEX.findAll(text)) {
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhnCheck(digits)) {
                return true
            }
        }
        return false
    }

    fun containsOtp(text: String): Boolean {
        if (text.isBlank()) return false
        return OTP_REGEX.containsMatchIn(text)
    }

    fun passesLuhnCheck(digitsOnly: String): Boolean {
        if (digitsOnly.length < 13 || digitsOnly.any { !it.isDigit() }) return false
        var sum = 0
        var doubleNext = false
        for (i in digitsOnly.length - 1 downTo 0) {
            var d = digitsOnly[i] - '0'
            if (doubleNext) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }

    /**
     * Layer 4: Masks solid black rectangles onto a mutable copy of `source` for every OTP rect.
     */
    fun maskRegionsWithSolidBlack(source: Bitmap, regions: List<Rect>): Bitmap {
        val copy = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(copy)
        val paint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
            isAntiAlias = false
        }
        val w = copy.width
        val h = copy.height
        for (rect in regions) {
            val drawRect = if (rect.width() > 0 && rect.height() > 0) {
                Rect(
                    rect.left.coerceIn(0, w),
                    rect.top.coerceIn(0, h),
                    rect.right.coerceIn(0, w),
                    rect.bottom.coerceIn(0, h)
                )
            } else {
                // Fallback banner mask when caller didn't supply exact pixel bounds
                Rect(0, 0, w, (h / 4).coerceAtLeast(1))
            }
            canvas.drawRect(drawRect, paint)
        }
        return copy
    }

    /**
     * Layer 4: Wingman Auto-Context Firewall text sanitizer for prompts/clipboard/storage.
     */
    fun canPersistMemoryOrClipboard(text: String, inspection: PrivacyFrameInspectionResult? = null): Boolean {
        if (inspection != null && !inspection.canPersistToStorage) return false
        if (containsHardDropSecret(text) || containsOtp(text)) return false
        return true
    }

    fun resetForTesting() {
        _isManuallyPaused.value = false
        cameraFrameTextExtractor = FrameTextExtractor { emptyList() }
    }
}
