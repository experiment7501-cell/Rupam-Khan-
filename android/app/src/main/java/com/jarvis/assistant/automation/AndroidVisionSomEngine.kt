package com.jarvis.assistant.automation

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import androidx.annotation.Keep
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.voice.GeminiModelResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

@Keep
data class VisionSomTapTarget(
    val ok: Boolean,
    val xPct: Float = 50f,
    val yPct: Float = 50f,
    val label: String = "",
    val reason: String = "",
    val pxX: Int = -1,
    val pxY: Int = -1,
    val hasExactPixelBounds: Boolean = false
)

/**
 * Wave 4.5 Privacy-Gated RAM-Only Vision Set-of-Mark Fallback Engine (API 30+).
 * - Never writes screenshots to disk (RAM-only ByteArrayOutputStream + guaranteed `bitmap.recycle()`).
 * - Respects [UniversalScreenGrounder.isPrivacyBlockedPackage].
 * - Resolves model dynamically through [GeminiModelResolver] (zero hardcoded model IDs).
 */
class AndroidVisionSomEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
        .build(),
    private val screenshotRateLimiter: ScreenshotRateLimiter = ScreenshotRateLimiter(minIntervalMs = MIN_THROTTLE_MS),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    @Volatile
    private var lastCachedJpegBytes: ByteArray? = null
    @Volatile
    private var lastCachedWidth: Int = 1080
    @Volatile
    private var lastCachedHeight: Int = 2400
    @Volatile
    private var lastCachedAtMs: Long = 0L

    private val trimHook: () -> Unit = { clearCacheForMemoryTrim() }

    init {
        com.jarvis.assistant.diagnostics.MemoryTrimCoordinator.registerUiHiddenHook(trimHook)
    }

    /** Immediately drops cached Vision screenshot bytes on Android 14-17 TRIM_MEMORY_UI_HIDDEN. */
    fun clearCacheForMemoryTrim() {
        lastCachedJpegBytes = null
        lastCachedAtMs = 0L
    }

    suspend fun locateTargetWithVision(
        goal: String,
        activePackageName: String,
        apiKey: String,
        service: JarvisAccessibilityService? = JarvisAccessibilityService.getInstance(),
        clickableHints: List<GroundedUiElement> = emptyList()
    ): VisionSomTapTarget {
        if (UniversalScreenGrounder.isPrivacyBlockedPackage(activePackageName) ||
            hasSensitiveOrPasswordHints(clickableHints)
        ) {
            return VisionSomTapTarget(false, reason = "SENSITIVE_OR_SECURE_SCREEN")
        }
        if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return VisionSomTapTarget(false, reason = "SCREENSHOT_API_UNAVAILABLE")
        }
        if (apiKey.trim().length < 16) {
            return VisionSomTapTarget(false, reason = "MISSING_API_KEY")
        }
        if (GeminiModelResolver.isChatQuotaBlockedNow(clockMs())) {
            return VisionSomTapTarget(false, reason = "QUOTA_EXCEEDED_429")
        }
        val candidates = GeminiModelResolver.resolveForegroundToolModels(
            context = service,
            apiKey = apiKey,
            forceRefresh = false
        ).filter { !com.jarvis.assistant.voice.ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes(it, clockMs()) }
            .take(2)
        if (candidates.isEmpty()) {
            return VisionSomTapTarget(false, reason = "NO_VISION_MODEL_RESOLVED")
        }

        val safeMarks = clickableHints
            .filter { it.isClickable && !it.isPassword && it.right > it.left && it.bottom > it.top }
            .take(MAX_SOM_TAGS)

        val now = clockMs()
        val cachedBytes = lastCachedJpegBytes
        val reuseCached = cachedBytes != null && (now - lastCachedAtMs) in 0L until MIN_THROTTLE_MS && safeMarks.isEmpty()

        val jpegBytes: ByteArray
        val bitmapW: Int
        val bitmapH: Int
        if (reuseCached && cachedBytes != null) {
            jpegBytes = cachedBytes
            bitmapW = lastCachedWidth
            bitmapH = lastCachedHeight
        } else {
            val waitMs = screenshotRateLimiter.remainingWaitMs()
            if (waitMs > 0L) {
                kotlinx.coroutines.delay(waitMs)
            }
            if (!screenshotRateLimiter.tryAcquire()) {
                return VisionSomTapTarget(false, reason = "SCREENSHOT_RATE_LIMITED")
            }

            val captureResult = captureRamBitmapWithStatus(service)
            if (captureResult.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.VISION_SOM,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG,
                    event = "VISION_RATE_LIMITED",
                    message = "takeScreenshot throttled by Android interval guard"
                )
                return VisionSomTapTarget(false, reason = "SCREENSHOT_RATE_LIMITED")
            }
            val rawSoftwareBitmap = captureResult.bitmap ?: run {
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.VISION_SOM,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.ERROR,
                    event = "VISION_CAPTURE_FAILED",
                    message = "takeScreenshot returned null bitmap (err=${captureResult.errorCode})",
                    meta = mapOf("error_code" to captureResult.errorCode.toString())
                )
                return VisionSomTapTarget(false, reason = "SCREENSHOT_FAILED")
            }

            // Critical Android FLAG_SECURE / UPI / banking check strictly on software ARGB_8888 copy.
            if (isBitmapLikelyRedactedOrBlack(rawSoftwareBitmap)) {
                if (!rawSoftwareBitmap.isRecycled) rawSoftwareBitmap.recycle()
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.VISION_SOM,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                    event = "VISION_FLAG_SECURE_PAUSE",
                    message = "Redacted/FLAG_SECURE screen detected; paused VisionSoM capture"
                )
                return VisionSomTapTarget(false, reason = "SENSITIVE_OR_SECURE_SCREEN")
            }

            val scaledBitmap = downscaleBitmapIfNeeded(rawSoftwareBitmap, MAX_BITMAP_EDGE_PX).also {
                if (it !== rawSoftwareBitmap && !rawSoftwareBitmap.isRecycled) rawSoftwareBitmap.recycle()
            }
            bitmapW = scaledBitmap.width.coerceAtLeast(1)
            bitmapH = scaledBitmap.height.coerceAtLeast(1)
            val taggedBitmap = if (safeMarks.isNotEmpty()) {
                annotateSomTagsOnBitmap(scaledBitmap, safeMarks).also {
                    if (it !== scaledBitmap && !scaledBitmap.isRecycled) scaledBitmap.recycle()
                }
            } else {
                scaledBitmap
            }

            jpegBytes = try {
                val out = ByteArrayOutputStream()
                taggedBitmap.compress(Bitmap.CompressFormat.JPEG, 68, out)
                out.toByteArray()
            } catch (_: Exception) {
                return VisionSomTapTarget(false, reason = "JPEG_ENCODE_FAILED")
            } finally {
                if (!taggedBitmap.isRecycled) taggedBitmap.recycle()
            }
            if (safeMarks.isEmpty()) {
                lastCachedJpegBytes = jpegBytes
                lastCachedWidth = bitmapW
                lastCachedHeight = bitmapH
                lastCachedAtMs = clockMs()
            }
        }

        val b64 = android.util.Base64.encodeToString(jpegBytes, android.util.Base64.NO_WRAP)
        val marksLegend = if (safeMarks.isNotEmpty()) {
            safeMarks.mapIndexed { idx, el ->
                "[${idx + 1}] ${el.label.ifBlank { el.className.substringAfterLast('.') }.take(28)}"
            }.joinToString("; ")
        } else {
            ""
        }
        val prompt = if (marksLegend.isNotEmpty()) {
            """
                Locate the best single UI element to tap for goal: "$goal".
                Set-of-Mark tags drawn on image: $marksLegend
                Reply ONLY strict JSON: {"found":true,"mark_id":1,"x_pct":50,"y_pct":50,"label":"short label"}.
            """.trimIndent()
        } else {
            """
                Locate the best single UI element to tap for goal: "$goal".
                Reply ONLY strict JSON: {"found":true,"x_pct":50,"y_pct":50,"label":"short label"}.
            """.trimIndent()
        }
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", prompt))
                            .put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject().put("mimeType", "image/jpeg").put("data", b64)
                                )
                            )
                    )
                )
            )
            put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.1))
        }
        JarvisPipelineDiagnostics.recordAndroidVisionSomFallback()
        var failReason = "HTTP_ERROR"
        for (candidateModel in candidates) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$candidateModel:generateContent?key=$apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                val body = withContext(Dispatchers.IO) {
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            val code = resp.code
                            failReason = when (code) {
                                429 -> "QUOTA_EXCEEDED_429"
                                404 -> "MODEL_404"
                                503 -> "SERVICE_BUSY_503"
                                else -> "HTTP_ERROR_$code"
                            }
                            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                                domain = com.jarvis.assistant.diagnostics.FlightDomain.VISION_SOM,
                                severity = if (code == 429) {
                                    com.jarvis.assistant.diagnostics.FlightSeverity.WARN
                                } else {
                                    com.jarvis.assistant.diagnostics.FlightSeverity.ERROR
                                },
                                event = "VISION_HTTP_ERROR",
                                message = "VisionSoM HTTP $code on $candidateModel",
                                meta = mapOf("model" to candidateModel, "http_status" to code.toString())
                            )
                            if (code == 429 || code == 404 || code == 503) {
                                GeminiModelResolver.recordModelFailure(
                                    lane = com.jarvis.assistant.voice.ModelLane.BACKGROUND,
                                    modelId = candidateModel,
                                    httpOrWsCode = code,
                                    detail = "VisionSoM HTTP $code",
                                    cooldownMsOverride = if (code == 429) {
                                        com.jarvis.assistant.voice.ModelHealthAndQuotaTracker.DEFAULT_429_COOLDOWN_MS
                                    } else {
                                        null
                                    }
                                )
                            }
                            null
                        } else {
                            resp.body?.string().orEmpty()
                        }
                    }
                } ?: continue

                val text = JSONObject(body)
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    .orEmpty()
                val parsed = JSONObject(text)
                GeminiModelResolver.recordModelSuccess(com.jarvis.assistant.voice.ModelLane.BACKGROUND, candidateModel)
                if (!parsed.optBoolean("found", false)) {
                    return VisionSomTapTarget(false, reason = "NOT_FOUND")
                }
                val markIdx = parsed.optInt("mark_id", 0) - 1
                val chosenEl = if (markIdx in safeMarks.indices) safeMarks[markIdx] else null
                val resolvedX = if (chosenEl != null) {
                    (chosenEl.centerX.toFloat() / bitmapW) * 100f
                } else {
                    parsed.optDouble("x_pct", 50.0).toFloat()
                }.coerceIn(7f, 93f)
                val resolvedY = if (chosenEl != null) {
                    (chosenEl.centerY.toFloat() / bitmapH) * 100f
                } else {
                    parsed.optDouble("y_pct", 50.0).toFloat()
                }.coerceIn(6f, 94f)
                return VisionSomTapTarget(
                    ok = true,
                    xPct = resolvedX,
                    yPct = resolvedY,
                    label = chosenEl?.label?.ifBlank { parsed.optString("label", "") } ?: parsed.optString("label", ""),
                    pxX = chosenEl?.centerX ?: -1,
                    pxY = chosenEl?.centerY ?: -1,
                    hasExactPixelBounds = chosenEl != null
                )
            } catch (_: Exception) {
                failReason = "VISION_PARSE_ERROR"
            }
        }
        return VisionSomTapTarget(false, reason = failReason)
    }

    /**
     * Draws lightweight compact Terracotta numeric tags (`[1]`, `[2]`, ...) over clickable
     * non-password Accessibility bounds strictly in RAM (zero disk writes, zero extra API calls).
     */
    fun annotateSomTagsOnBitmap(src: Bitmap, elements: List<GroundedUiElement>): Bitmap {
        val safe = elements
            .filter { it.isClickable && !it.isPassword && it.right > it.left && it.bottom > it.top }
            .take(MAX_SOM_TAGS)
        if (safe.isEmpty()) return src
        val mutable = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
        val canvas = android.graphics.Canvas(mutable)
        val badgePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#E6D96B43")
            style = android.graphics.Paint.Style.FILL
        }
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 22f
            isFakeBoldText = true
            textAlign = android.graphics.Paint.Align.CENTER
        }
        safe.forEachIndexed { idx, el ->
            val cx = el.centerX.toFloat().coerceIn(18f, (mutable.width - 18).toFloat())
            val cy = el.top.toFloat().coerceIn(18f, (mutable.height - 18).toFloat())
            canvas.drawCircle(cx, cy, 16f, badgePaint)
            canvas.drawText("${idx + 1}", cx, cy + 8f, textPaint)
        }
        return mutable
    }

    private data class ScreenshotCaptureResult(
        val bitmap: Bitmap?,
        val errorCode: Int = 0
    )

    companion object {
        const val MAX_SOM_TAGS = 32
        const val MIN_THROTTLE_MS = 1_100L
        const val MAX_BITMAP_EDGE_PX = 1_080
        const val BLACK_FRAME_THRESHOLD_PCT = 92
        private val SENSITIVE_HINT_REGEX = Regex(
            "\\b(?:otp|pin|mpin|upi\\s+pin|password|passcode|cvv|card\\s+number|netbanking)\\b",
            RegexOption.IGNORE_CASE
        )

        /** Pre-screenshot check: refuse VisionSoM capture if password/OTP/UPI hints are on screen. */
        fun hasSensitiveOrPasswordHints(hints: List<GroundedUiElement>): Boolean =
            hints.any { el ->
                el.isPassword || SENSITIVE_HINT_REGEX.containsMatchIn("${el.text} ${el.contentDescription}")
            }

        /** Downscales any oversized screenshot strictly preserving aspect ratio to <= [maxEdgePx]. */
        fun downscaleBitmapIfNeeded(src: Bitmap, maxEdgePx: Int = MAX_BITMAP_EDGE_PX): Bitmap {
            val w = src.width
            val h = src.height
            val longest = maxOf(w, h)
            if (longest <= maxEdgePx || w <= 0 || h <= 0) return src
            val scale = maxEdgePx.toFloat() / longest.toFloat()
            val newW = (w * scale).toInt().coerceAtLeast(1)
            val newH = (h * scale).toInt().coerceAtLeast(1)
            return runCatching { Bitmap.createScaledBitmap(src, newW, newH, true) }.getOrDefault(src)
        }

        /**
         * Post-capture redacted/solid-black frame detector for `FLAG_SECURE` windows:
         * ensures we read from a software ARGB_8888 copy (never crashing on `Config.HARDWARE`)
         * and flags frames where `>= 92%` of sampled pixels are pure black / dark redaction.
         */
        fun isBitmapLikelyRedactedOrBlack(bitmap: Bitmap): Boolean {
            val safeBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                bitmap.config == Bitmap.Config.HARDWARE
            ) {
                runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return true
            } else {
                bitmap
            }
            try {
                val w = safeBmp.width
                val h = safeBmp.height
                if (w <= 0 || h <= 0) return true
                val stepX = (w / 10).coerceAtLeast(1)
                val stepY = (h / 10).coerceAtLeast(1)
                var total = 0
                var dark = 0
                var y = stepY / 2
                while (y < h) {
                    var x = stepX / 2
                    while (x < w) {
                        val px = safeBmp.getPixel(x, y)
                        val r = (px shr 16) and 0xFF
                        val g = (px shr 8) and 0xFF
                        val b = px and 0xFF
                        if (r <= 6 && g <= 6 && b <= 6) dark++
                        total++
                        x += stepX
                    }
                    y += stepY
                }
                return total > 0 && dark * 100 >= total * BLACK_FRAME_THRESHOLD_PCT
            } finally {
                if (safeBmp !== bitmap && !safeBmp.isRecycled) {
                    safeBmp.recycle()
                }
            }
        }
    }

    private suspend fun captureRamBitmapWithStatus(service: JarvisAccessibilityService): ScreenshotCaptureResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenshotCaptureResult(bitmap = null, errorCode = -1)
        }
        return withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine<ScreenshotCaptureResult> { cont ->
                try {
                    service.takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        service.mainExecutor,
                        object : AccessibilityService.TakeScreenshotCallback {
                            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                                val buf: android.hardware.HardwareBuffer? = screenshot.hardwareBuffer
                                val bmp = if (buf == null) {
                                    null
                                } else {
                                    var wrapped: Bitmap? = null
                                    try {
                                        wrapped = Bitmap.wrapHardwareBuffer(buf, screenshot.colorSpace)
                                        wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    } catch (_: Exception) {
                                        null
                                    } finally {
                                        if (wrapped != null && !wrapped.isRecycled) {
                                            wrapped.recycle()
                                        }
                                        runCatching { buf.close() }
                                    }
                                }
                                if (cont.isActive) cont.resume(ScreenshotCaptureResult(bitmap = bmp))
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) cont.resume(ScreenshotCaptureResult(bitmap = null, errorCode = errorCode))
                            }
                        }
                    )
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(ScreenshotCaptureResult(bitmap = null, errorCode = -1))
                }
            }
        } ?: ScreenshotCaptureResult(bitmap = null, errorCode = -1)
    }
}
