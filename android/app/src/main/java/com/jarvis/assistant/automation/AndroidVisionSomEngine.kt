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
    val reason: String = ""
)

/**
 * Wave 4.5 Privacy-Gated RAM-Only Vision Set-of-Mark Fallback Engine (API 30+).
 * - Never writes screenshots to disk (RAM-only ByteArrayOutputStream + guaranteed `bitmap.recycle()`).
 * - Respects [UniversalScreenGrounder.isPrivacyBlockedPackage].
 * - Resolves model dynamically through [GeminiModelResolver] (zero hardcoded model IDs).
 */
class AndroidVisionSomEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {

    suspend fun locateTargetWithVision(
        goal: String,
        activePackageName: String,
        apiKey: String,
        service: JarvisAccessibilityService? = JarvisAccessibilityService.getInstance()
    ): VisionSomTapTarget {
        if (UniversalScreenGrounder.isPrivacyBlockedPackage(activePackageName)) {
            return VisionSomTapTarget(false, reason = "PRIVACY_FIREWALL_BLOCKED")
        }
        if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return VisionSomTapTarget(false, reason = "SCREENSHOT_API_UNAVAILABLE")
        }
        if (apiKey.trim().length < 16) {
            return VisionSomTapTarget(false, reason = "MISSING_API_KEY")
        }
        val bitmap = captureRamBitmap(service)
            ?: return VisionSomTapTarget(false, reason = "SCREENSHOT_FAILED")

        val jpegBytes = try {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 68, out)
            out.toByteArray()
        } catch (_: Exception) {
            return VisionSomTapTarget(false, reason = "JPEG_ENCODE_FAILED")
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }

        JarvisPipelineDiagnostics.recordAndroidVisionSomFallback()
        val candidateModel = GeminiModelResolver.resolveChatModels(
            context = service,
            apiKey = apiKey,
            forceRefresh = false
        ).firstOrNull() ?: return VisionSomTapTarget(false, reason = "NO_VISION_MODEL_RESOLVED")

        val b64 = android.util.Base64.encodeToString(jpegBytes, android.util.Base64.NO_WRAP)
        val prompt = """
            Locate the best single UI element to tap for goal: "$goal".
            Reply ONLY strict JSON: {"found":true,"x_pct":50,"y_pct":50,"label":"short label"}.
        """.trimIndent()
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
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$candidateModel:generateContent?key=$apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            val body = withContext(Dispatchers.IO) {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string().orEmpty()
                }
            } ?: return VisionSomTapTarget(false, reason = "HTTP_ERROR")
            val text = JSONObject(body)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "")
                .orEmpty()
            val parsed = JSONObject(text)
            if (!parsed.optBoolean("found", false)) {
                VisionSomTapTarget(false, reason = "NOT_FOUND")
            } else {
                VisionSomTapTarget(
                    ok = true,
                    xPct = parsed.optDouble("x_pct", 50.0).toFloat().coerceIn(7f, 93f),
                    yPct = parsed.optDouble("y_pct", 50.0).toFloat().coerceIn(6f, 94f),
                    label = parsed.optString("label", "")
                )
            }
        } catch (_: Exception) {
            VisionSomTapTarget(false, reason = "VISION_PARSE_ERROR")
        }
    }

    private suspend fun captureRamBitmap(service: JarvisAccessibilityService): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine<Bitmap?> { cont ->
                try {
                    service.takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        service.mainExecutor,
                        object : AccessibilityService.TakeScreenshotCallback {
                            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                                val buf = screenshot.hardwareBuffer
                                val bmp = try {
                                    val wrapped = Bitmap.wrapHardwareBuffer(buf, screenshot.colorSpace)
                                    wrapped?.copy(Bitmap.Config.ARGB_8888, false).also {
                                        if (wrapped != null && !wrapped.isRecycled) wrapped.recycle()
                                    }
                                } catch (_: Exception) {
                                    null
                                } finally {
                                    buf.close()
                                }
                                if (cont.isActive) cont.resume(bmp)
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
}
