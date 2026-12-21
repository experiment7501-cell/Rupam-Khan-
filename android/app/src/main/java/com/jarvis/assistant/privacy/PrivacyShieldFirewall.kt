package com.jarvis.assistant.privacy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.annotation.Keep
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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

    const val PRE_SEND_PRIVACY_LATCH_TIMEOUT_MS = 450L
    const val BLACKOUT_COOLDOWN_MS = 4_000L
    const val OCR_STALE_INFLIGHT_WATCHDOG_MS = 2_000L
    const val OCR_DIAG_LOG_THROTTLE_MS = 30_000L
    const val OCR_MAX_DOWNSCALE_DIM = 960

    private val _isManuallyPaused = MutableStateFlow(false)
    val isManuallyPaused: StateFlow<Boolean> = _isManuallyPaused.asStateFlow()

    private val _blackoutEventsCount = AtomicLong(0L)
    val blackoutEventsCount: Long get() = _blackoutEventsCount.get()

    private val _ocrRuntimeErrorsCount = AtomicLong(0L)
    val ocrRuntimeErrorsCount: Long get() = _ocrRuntimeErrorsCount.get()

    private val ocrInFlight = AtomicBoolean(false)
    private val ocrInFlightStartedAtMs = AtomicLong(0L)
    private val lastOcrTimeoutDiagAtMs = AtomicLong(0L)

    @Volatile
    private var blackoutHoldUntilMs: Long = 0L

    @Volatile
    var lastBlackoutReason: String = ""
        private set

    @Volatile
    var cameraFrameTextExtractor: FrameTextExtractor? = null

    @Volatile
    var ocrEngine: FrameOcrEngine? = null

    @Volatile
    var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    private fun resolveOcrEngine(): FrameOcrEngine {
        ocrEngine?.let { return it }
        return synchronized(this) {
            ocrEngine ?: BundledMlKitFrameOcrEngine(PRE_SEND_PRIVACY_LATCH_TIMEOUT_MS).also {
                ocrEngine = it
            }
        }
    }

    /** Cleanly closes the underlying bundled ML Kit recognizer when vision sessions tear down. */
    fun releaseOcrEngine() {
        synchronized(this) {
            runCatching { ocrEngine?.close() }
            ocrEngine = null
        }
    }

    private fun recordBlackout(reason: String, nowMs: Long = clockMsProvider()) {
        _blackoutEventsCount.incrementAndGet()
        lastBlackoutReason = reason
        blackoutHoldUntilMs = maxOf(blackoutHoldUntilMs, nowMs + BLACKOUT_COOLDOWN_MS)
    }

    fun isBlackoutCooldownActive(nowMs: Long = clockMsProvider()): Boolean = nowMs < blackoutHoldUntilMs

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
        "(?:\\b(?:otp|one[- ]?time\\s+pass(?:word|code)?|verification\\s+code|auth(?:entication)?\\s+code|login\\s+code|security\\s+code|gupniya\\s+code|goponiya\\s+code)\\b[^\\d]{0,20}(\\d{4,8})\\b|\\b(\\d{4,8})\\b[^\\n]{0,24}\\b(?:is\\s+your\\s+otp|otp|verification\\s+code|do\\s+not\\s+share|mat\\s+batana|share\\s+na\\s+kare)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val CARD_CANDIDATE_REGEX = Regex("\\b(?:\\d[ -]?){13,19}\\b")
    private val CVV_OR_UPI_PIN_REGEX = Regex(
        "(?:\\b(?:cvv|cvc|upi\\s*pin|mpin|atm\\s*pin|card\\s*pin|enter\\s+pin)\\b\\s*[:=#-]?\\s*\\d{3,6}|\\b(?:expiry|valid\\s+thru|exp\\s*date|exp)\\b\\s*[:=#-]?\\s*(?:0[1-9]|1[0-2])\\s*[/-]\\s*\\d{2,4})",
        RegexOption.IGNORE_CASE
    )
    private val UPI_HANDLE_OR_PAYMENT_REGEX = Regex(
        "(?:\\b[a-z0-9._\\-]{2,64}@(?:upi|ybl|okaxis|okhdfcbank|okicici|oksbi|paytm|apl|ibl|axl|sbi|icici|hdfcbank)\\b|\\b(?:enter\\s+upi\\s+pin|upi\\s+payment\\s+confirmation|pay\\s+via\\s+upi|paying\\s+₹)\\b)",
        RegexOption.IGNORE_CASE
    )
    private val PASSWORD_OR_API_KEY_REGEX = Regex(
        "(?:AIza[0-9A-Za-z\\-_]{30,}|sk-[A-Za-z0-9]{20,}|ghp_[A-Za-z0-9]{25,}|-----BEGIN\\s+(?:RSA\\s+)?PRIVATE\\s+KEY-----|\\b(?:password|passwd|passphrase|secret\\s*key|api\\s*key|seed\\s*phrase|recovery\\s*phrase)\\b\\s*[:=]\\s*\\S{4,})",
        RegexOption.IGNORE_CASE
    )
    private val GOV_ID_REGEX = Regex(
        "(?:\\b[A-Z]{5}\\d{4}[A-Z]\\b|\\b(?:aadhaar|aadhar|uidai)\\b[^\\d]{0,16}\\d{4}[ -]?\\d{4}[ -]?\\d{4}\\b|\\bpassport\\s*(?:no|number|#)\\s*[:=]?\\s*[A-Z]\\d{7}\\b)",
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
        isFlagSecureWindow: Boolean = false,
        rotationDegrees: Int = 0,
        highRiskContextActive: Boolean = false,
        nowMs: Long = clockMsProvider()
    ): PrivacyFrameInspectionResult {
        val hasPasswordNode = regions.any { it.isPasswordField }
        val preCheck = checkPreCaptureAllowed(
            packageName = packageName,
            windowTitleOrUrl = windowTitleOrUrl,
            isFlagSecureWindow = isFlagSecureWindow,
            hasFocusedPasswordField = hasPasswordNode
        )
        if (preCheck.action != PrivacyShieldAction.ALLOW) {
            if (preCheck.action == PrivacyShieldAction.BLOCK_PRE_CAPTURE) {
                recordBlackout(preCheck.reason, nowMs)
            }
            return preCheck
        }

        // Hysteresis cooldown hold (3-5s): prevent blurry transition frames from flickering through after a hit
        if (nowMs < blackoutHoldUntilMs) {
            return PrivacyFrameInspectionResult(
                action = PrivacyShieldAction.HARD_DROP_FRAME,
                redactedBitmap = null,
                canPersistToStorage = false,
                reason = "layer3_blackout_cooldown_hold"
            )
        }

        var nonHighRiskOcrSkipped = false
        val effectiveRegions = if (regions.isEmpty() && bitmap != null) {
            // Single-flight guard with stale in-flight watchdog so a wedged ML Kit task NEVER deadlocks frames
            val prevStarted = ocrInFlightStartedAtMs.get()
            if (ocrInFlight.get() && prevStarted > 0L && (nowMs - prevStarted) > OCR_STALE_INFLIGHT_WATCHDOG_MS) {
                ocrInFlight.set(false)
                ocrInFlightStartedAtMs.set(0L)
            }
            if (!ocrInFlight.compareAndSet(false, true)) {
                nonHighRiskOcrSkipped = !highRiskContextActive
                recordOcrTimeoutSkippedThrottled(nowMs, "OCR busy (single-flight skip)")
                if (highRiskContextActive) {
                    recordBlackout("layer3_ocr_busy_fail_closed_high_risk", nowMs)
                    return PrivacyFrameInspectionResult(
                        action = PrivacyShieldAction.HARD_DROP_FRAME,
                        redactedBitmap = null,
                        canPersistToStorage = false,
                        reason = "layer3_ocr_busy_fail_closed_high_risk"
                    )
                }
                emptyList()
            } else {
                ocrInFlightStartedAtMs.set(nowMs)
                try {
                    // Always pass an independent downscaled immutable copy; NEVER call recycle() on it
                    // in `finally` because a timed-out ML Kit task may still hold a native reference.
                    val ocrBitmap = prepareSafeOcrBitmapCopy(bitmap)
                    val legacyExtractor = cameraFrameTextExtractor
                    if (legacyExtractor != null) {
                        legacyExtractor.extractRegions(ocrBitmap)
                    } else {
                        resolveOcrEngine().extractRegions(ocrBitmap, rotationDegrees)
                    }
                } catch (err: Throwable) {
                    _ocrRuntimeErrorsCount.incrementAndGet()
                    nonHighRiskOcrSkipped = !highRiskContextActive
                    recordOcrTimeoutSkippedThrottled(
                        nowMs,
                        "Bundled OCR inspection timeout/error (highRisk=$highRiskContextActive)",
                        err
                    )
                    if (highRiskContextActive) {
                        recordBlackout("layer3_ocr_error_fail_closed_high_risk", nowMs)
                        return PrivacyFrameInspectionResult(
                            action = PrivacyShieldAction.HARD_DROP_FRAME,
                            redactedBitmap = null,
                            canPersistToStorage = false,
                            reason = "layer3_ocr_error_fail_closed_high_risk"
                        )
                    }
                    emptyList()
                } finally {
                    ocrInFlightStartedAtMs.set(0L)
                    ocrInFlight.set(false)
                }
            }
        } else {
            regions
        }

        val otpBounds = mutableListOf<Rect>()
        for (region in effectiveRegions) {
            if (region.isPasswordField) {
                recordBlackout("layer3_password_field_hard_drop", nowMs)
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
                recordBlackout("layer3_secret_card_cvv_pin_upi_id_or_key_hard_drop", nowMs)
                return PrivacyFrameInspectionResult(
                    action = PrivacyShieldAction.HARD_DROP_FRAME,
                    redactedBitmap = null,
                    canPersistToStorage = false,
                    reason = "layer3_secret_card_cvv_pin_upi_id_or_key_hard_drop"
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
            recordBlackout("layer3_otp_masked_in_frame", nowMs)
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
            reason = if (nonHighRiskOcrSkipped) "layer3_ocr_timeout_allow_non_high_risk" else "layer3_clean"
        )
    }

    private fun recordOcrTimeoutSkippedThrottled(
        nowMs: Long,
        message: String,
        throwable: Throwable? = null
    ) {
        runCatching<Unit> { JarvisPipelineDiagnostics.recordOcrTimeoutSkipped() }
        val prev = lastOcrTimeoutDiagAtMs.get()
        if ((nowMs - prev) >= OCR_DIAG_LOG_THROTTLE_MS &&
            lastOcrTimeoutDiagAtMs.compareAndSet(prev, nowMs)
        ) {
            runCatching<Unit> {
                JarvisPipelineDiagnostics.recordError(
                    component = "PrivacyShieldFirewall",
                    message = message,
                    throwable = throwable
                )
            }
        }
    }

    private fun prepareSafeOcrBitmapCopy(source: Bitmap): Bitmap {
        return try {
            val w = source.width
            val h = source.height
            if (w <= 0 || h <= 0) return source
            val maxDim = maxOf(w, h)
            if (maxDim > OCR_MAX_DOWNSCALE_DIM) {
                val scale = OCR_MAX_DOWNSCALE_DIM.toFloat() / maxDim.toFloat()
                val targetW = (w * scale).toInt().coerceAtLeast(1)
                val targetH = (h * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
                if (scaled.isMutable) {
                    scaled.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    scaled
                }
            } else {
                source.copy(Bitmap.Config.ARGB_8888, false) ?: source
            }
        } catch (_: Throwable) {
            source
        }
    }

    fun containsHardDropSecret(text: String): Boolean {
        if (text.isBlank()) return false
        if (CVV_OR_UPI_PIN_REGEX.containsMatchIn(text)) return true
        if (UPI_HANDLE_OR_PAYMENT_REGEX.containsMatchIn(text)) return true
        if (PASSWORD_OR_API_KEY_REGEX.containsMatchIn(text)) return true
        if (GOV_ID_REGEX.containsMatchIn(text)) return true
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
        _blackoutEventsCount.set(0L)
        _ocrRuntimeErrorsCount.set(0L)
        ocrInFlight.set(false)
        ocrInFlightStartedAtMs.set(0L)
        lastOcrTimeoutDiagAtMs.set(0L)
        blackoutHoldUntilMs = 0L
        lastBlackoutReason = ""
        cameraFrameTextExtractor = null
        releaseOcrEngine()
        clockMsProvider = { System.currentTimeMillis() }
    }

    internal fun simulateStuckOcrInFlightForTesting(startedAtMs: Long) {
        ocrInFlightStartedAtMs.set(startedAtMs)
        ocrInFlight.set(true)
    }

    internal fun isOcrInFlightForTesting(): Boolean = ocrInFlight.get()
}
