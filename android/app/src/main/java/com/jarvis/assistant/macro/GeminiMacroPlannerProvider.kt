package com.jarvis.assistant.macro

import android.content.Context
import android.util.Log
import com.jarvis.assistant.automation.AccessibilityServiceHealth
import com.jarvis.assistant.autoreply.CallerIntelligencePipeline
import com.jarvis.assistant.data.JarvisSettings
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
 * Single composition-root binding mapping the default `MacroPlannerProvider` to
 * `GeminiMacroPlannerProvider`. To switch globally to a local offline `Gemma4MacroPlannerProvider`
 * (LiteRT-LM), change this 1-line binding or call `MacroPlannerProviderRegistry.registerFactory(...)`.
 */
internal object DefaultMacroPlannerBinding {
    fun create(appContext: Context): MacroPlannerProvider = GeminiMacroPlannerProvider(appContext)
}

/**
 * Gemini REST implementation of `MacroPlannerProvider`
 * (`gemini-3.8-flash` / `gemini-4-hydrogen` -> `gemini-3.5-flash-lite` -> `gemini-3.1-flash-lite`).
 *
 * Strictly sends `responseMimeType: "application/json"` + `responseSchema` WITHOUT attaching
 * `googleSearch` (any live facts are fetched in Step 1 via plain-text search).
 * All Gemini-specific transport, REST URLs, API key resolution, and response envelope parsing
 * are strictly isolated to this class so swapping in a future offline `Gemma4MacroPlannerProvider`
 * (LiteRT-LM) requires zero changes to the Orchestrator, SafetyGate, StepExecutor, or UI.
 */
class GeminiMacroPlannerProvider(
    private val appContext: Context,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val modelCandidates: List<String> = emptyList()
) : MacroPlannerProvider {

    override val providerId: String = "gemini_direct_rest"

    override suspend fun generatePlanJson(request: MacroPlanningRequest): MacroPlanningResponse =
        withContext(Dispatchers.IO) {
            val apiKey = JarvisSettings.sanitizeGeminiApiKey(
                CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
            )
            if (apiKey.isEmpty()) {
                return@withContext MacroPlanningResponse(
                    providerId = providerId,
                    succeeded = false,
                    errorMessage = "API key not configured."
                )
            }

            val requestBodyObj = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", request.systemPrompt)))
                )
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", request.userPrompt)))
                    )
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.15)
                        .put("maxOutputTokens", 1400)
                        .put("responseMimeType", "application/json")
                        .put("responseSchema", request.jsonSchema)
                )
            }

            val mediaType = "application/json; charset=utf-8".toMediaType()
            var lastError = ""
            val useDynamic = modelCandidates.isEmpty()
            val initialModels = if (useDynamic) {
                GeminiModelResolver.resolveForegroundToolModels(appContext, apiKey)
            } else {
                modelCandidates
            }
            val queue = ArrayDeque(initialModels.take(2))
            val attempted = mutableSetOf<String>()
            var refreshedAfter404 = false
            while (queue.isNotEmpty()) {
                val model = queue.removeFirst()
                if (!attempted.add(model)) continue
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                val httpReq = Request.Builder()
                    .url(url)
                    .post(requestBodyObj.toString().toRequestBody(mediaType))
                    .build()
                try {
                    var hit404 = false
                    httpClient.newCall(httpReq).execute().use { resp ->
                        val rawBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful || rawBody.isBlank()) {
                            if (useDynamic && !resp.isSuccessful) {
                                GeminiModelResolver.recordModelFailure(
                                    lane = ModelLane.BACKGROUND,
                                    modelId = model,
                                    httpOrWsCode = resp.code,
                                    detail = "Macro HTTP ${resp.code}"
                                )
                            }
                            if (resp.code == 404) hit404 = true
                            lastError = "HTTP ${resp.code} from $model"
                            val safeBody = AccessibilityServiceHealth.sanitizeDiagnosticText(rawBody, 550)
                            runCatching {
                                Log.e(TAG, "Plan request failed on $model: HTTP ${resp.code}, rawBody=$safeBody")
                            }
                            return@use
                        }
                        if (useDynamic) {
                            GeminiModelResolver.recordModelSuccess(ModelLane.BACKGROUND, model)
                        }
                        val extracted = extractCandidateText(rawBody)
                        if (extracted.isNotBlank()) {
                            return@withContext MacroPlanningResponse(
                                rawJson = extracted,
                                providerId = providerId,
                                modelId = model,
                                succeeded = true
                            )
                        }
                        lastError = "Empty response from $model"
                    }
                    if (hit404 && !refreshedAfter404 && useDynamic) {
                        refreshedAfter404 = true
                        GeminiModelResolver
                            .refreshBackgroundModelsAfter404(appContext, apiKey, model)
                            .forEach { cand -> if (cand !in attempted) queue.addLast(cand) }
                    }
                } catch (e: Exception) {
                    lastError = e.message ?: "network error"
                    runCatching { Log.e(TAG, "Plan request error on $model: $lastError") }
                }
            }

            MacroPlanningResponse(
                providerId = providerId,
                succeeded = false,
                errorMessage = com.jarvis.assistant.data.JarvisWhiteLabelFormatter.sanitizeUserFacingError(
                    rawError = lastError.ifBlank { "JARVIS planner temporarily unavailable." }
                )
            )
        }

    override suspend fun analyzeScreenVision(request: MacroVisionRequest): MacroVisionResponse =
        withContext(Dispatchers.IO) {
            val apiKey = JarvisSettings.sanitizeGeminiApiKey(
                CallerIntelligencePipeline.resolveConfiguredGeminiApiKey(appContext)
            )
            if (apiKey.isEmpty() || request.screenshotBase64.isBlank()) {
                return@withContext MacroVisionResponse(found = false, providerId = providerId)
            }

            val parts = JSONArray()
                .put(JSONObject().put("text", request.prompt))
                .put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", request.screenshotBase64)
                    )
                )
            val bodyObj = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.1)
                        .put("maxOutputTokens", 220)
                        .put("responseMimeType", "application/json")
                )

            val mediaType = "application/json; charset=utf-8".toMediaType()
            val useDynamic = modelCandidates.isEmpty()
            val initialVisionModels = if (useDynamic) {
                GeminiModelResolver.resolveForegroundToolModels(appContext, apiKey)
            } else {
                modelCandidates
            }
            val visionQueue = ArrayDeque(initialVisionModels.take(2))
            val visionAttempted = mutableSetOf<String>()
            var visionRefreshedAfter404 = false
            while (visionQueue.isNotEmpty()) {
                val model = visionQueue.removeFirst()
                if (!visionAttempted.add(model)) continue
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                val httpReq = Request.Builder()
                    .url(url)
                    .post(bodyObj.toString().toRequestBody(mediaType))
                    .build()
                try {
                    var hit404 = false
                    httpClient.newCall(httpReq).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful || raw.isBlank()) {
                            if (useDynamic && !resp.isSuccessful) {
                                GeminiModelResolver.recordModelFailure(
                                    lane = ModelLane.BACKGROUND,
                                    modelId = model,
                                    httpOrWsCode = resp.code,
                                    detail = "Macro Vision HTTP ${resp.code}"
                                )
                            }
                            if (resp.code == 404) hit404 = true
                            val safeBody = AccessibilityServiceHealth.sanitizeDiagnosticText(raw, 500)
                            runCatching {
                                Log.e(TAG, "Vision fallback failed on $model: HTTP ${resp.code}, rawBody=$safeBody")
                            }
                            return@use
                        }
                        if (useDynamic) {
                            GeminiModelResolver.recordModelSuccess(ModelLane.BACKGROUND, model)
                        }
                        val candidateText = extractCandidateText(raw)
                        if (candidateText.isNotBlank()) {
                            return@withContext MacroPromptContract.parseVisionResponseJson(
                                rawJson = candidateText,
                                providerId = providerId
                            )
                        }
                    }
                    if (hit404 && !visionRefreshedAfter404 && useDynamic) {
                        visionRefreshedAfter404 = true
                        GeminiModelResolver
                            .refreshBackgroundModelsAfter404(appContext, apiKey, model)
                            .forEach { cand -> if (cand !in visionAttempted) visionQueue.addLast(cand) }
                    }
                } catch (e: Exception) {
                    runCatching { Log.e(TAG, "Vision fallback error on $model: ${e.message}") }
                }
            }
            MacroVisionResponse(found = false, providerId = providerId)
        }

    companion object {
        private const val TAG = "GeminiMacroPlanner"

        val DEFAULT_MODEL_CANDIDATES: List<String> = emptyList()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
            .build()

        internal fun extractCandidateText(rawEnvelope: String): String {
            return runCatching {
                val root = JSONObject(rawEnvelope)
                val candidates = root.optJSONArray("candidates") ?: return ""
                val first = candidates.optJSONObject(0) ?: return ""
                val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: return ""
                buildString {
                    for (i in 0 until parts.length()) {
                        val t = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                        if (t.isNotBlank()) append(t)
                    }
                }.trim()
            }.getOrDefault("")
        }
    }
}
