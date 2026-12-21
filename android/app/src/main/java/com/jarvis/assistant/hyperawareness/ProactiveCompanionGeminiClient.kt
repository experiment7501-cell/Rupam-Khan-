package com.jarvis.assistant.hyperawareness

import android.content.Context
import android.util.Log
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.ModelLane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Lightweight, bounded Gemini REST opener client for Phase 4 Proactive Companion Banter.
 *
 * Guarantees:
 * - Invoked strictly AFTER all 8 Local Safety Gates and `JarvisGlobalArbitrator` P6 pass.
 * - Uses generous mobile-network timeout budget (matching `PROACTIVE_LLM_TIMEOUT_MS >= 8000ms`).
 * - Reuses existing app API key from `JarvisSettingsStore` (zero hardcoded secrets).
 * - Never throws on network errors; returns `null` cleanly for graceful fallback.
 */
object ProactiveCompanionGeminiClient {

    private const val TAG = "ProactiveGeminiClient"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(9_500, TimeUnit.MILLISECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(VoiceHardwareResilienceManager.PROACTIVE_LLM_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * Generates a single proactive banter opener using the Runtime Playful Consciousness Prompt.
     * Returns raw model output (expected to start with `[PROACTIVE_SPEAK]` or `[SKIP_PROACTIVE]`)
     * or `null` if no valid key is configured or the network request fails.
     */
    suspend fun generateBanterOpener(
        context: Context,
        prompt: String,
        apiKeyOverride: String? = null,
        client: OkHttpClient = httpClient
    ): String? = withContext(Dispatchers.IO) {
        // Local-only background policy: never spend chat API quota on background proactive banter.
        return@withContext null
        val rawKey = apiKeyOverride ?: runCatching {
            JarvisSettingsStore.getInstance(context.applicationContext).current.geminiApiKey
        }.getOrDefault("")
        val cleanKey = JarvisSettings.sanitizeGeminiApiKey(rawKey)
        if (!JarvisSettings.isValidGeminiApiKeyFormat(cleanKey)) {
            return@withContext null
        }

        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.85)
                    put("maxOutputTokens", 120)
                }
            )
        }

        val queue = ArrayDeque(
            GeminiModelResolver.resolveBackgroundModels(context.applicationContext, cleanKey)
        )
        val attempted = mutableSetOf<String>()
        var refreshedAfter404 = false

        while (queue.isNotEmpty()) {
            val modelId = queue.removeFirst()
            if (!attempted.add(modelId)) continue
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent"
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            var hitRateLimit429 = false
            var hitNotFound404 = false
            val candidateText = try {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        GeminiModelResolver.recordModelFailure(
                            lane = ModelLane.BACKGROUND,
                            modelId = modelId,
                            httpOrWsCode = resp.code,
                            detail = "Proactive banter HTTP ${resp.code}"
                        )
                        if (resp.code == 429) {
                            hitRateLimit429 = true
                            ProactivePresenceEngine.recordHttp429RateLimit()
                        } else if (resp.code == 404) {
                            hitNotFound404 = true
                        }
                        runCatching {
                            Log.w(TAG, "Proactive banter failed on $modelId: HTTP ${resp.code}")
                        }
                        return@use null
                    }
                    GeminiModelResolver.recordModelSuccess(ModelLane.BACKGROUND, modelId)
                    ProactivePresenceEngine.clearHttp429Backoff()
                    extractTextFromGenerateContentBody(body)
                }
            } catch (ex: Exception) {
                runCatching {
                    Log.w(TAG, "Proactive banter error on $modelId: ${ex.message}")
                }
                null
            }

            if (hitRateLimit429 && queue.isEmpty()) {
                return@withContext null
            }
            if (hitNotFound404 && !refreshedAfter404) {
                refreshedAfter404 = true
                GeminiModelResolver
                    .refreshBackgroundModelsAfter404(context.applicationContext, cleanKey, modelId)
                    .forEach { cand -> if (cand !in attempted) queue.addLast(cand) }
            }
            if (!candidateText.isNullOrBlank()) {
                return@withContext candidateText
            }
        }
        null
    }

    internal fun extractTextFromGenerateContentBody(body: String): String? {
        if (body.isBlank()) return null
        return runCatching {
            val root = JSONObject(body)
            val candidates = root.optJSONArray("candidates") ?: return null
            val first = candidates.optJSONObject(0) ?: return null
            val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: return null
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val partText = parts.optJSONObject(i)?.optString("text").orEmpty()
                if (partText.isNotBlank()) {
                    if (sb.isNotEmpty() && !sb.endsWith(" ")) sb.append(' ')
                    sb.append(partText.trim())
                }
            }
            sb.toString().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
