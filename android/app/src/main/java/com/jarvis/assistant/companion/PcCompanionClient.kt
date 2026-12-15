package com.jarvis.assistant.companion

import com.jarvis.assistant.data.CompanionStatus
import com.jarvis.assistant.data.CompanionToolSchema
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class PcToolCallOutcome(
    val responseJson: JSONObject,
    val screenshotBase64: String? = null,
    val screenshotMimeType: String = "image/jpeg"
)

/**
 * Pure-Kotlin Local PC Companion Bridge & MCP JSON-RPC 2.0 Client (Phase 2 Production Grade).
 *
 * Matches `/companion/jarvis_os_bridge.py` v4.4 exact HTTP/1.1 Keep-Alive protocol:
 * - `GET /health` -> health, hostname, platform, version, latency
 * - `GET /mcp` and `POST /mcp` (`initialize`, `tools/list`, `tools/call`)
 * - `POST /execute` -> legacy direct OS command fallback
 * - Header: `X-Bridge-Token`
 *
 * Features:
 * - Persistent OkHttp HTTP/1.1 Keep-Alive connection pool with 15s execution timeouts
 * - Automatic background 15-second heartbeat loop with exponential backoff when offline
 * - Automatic extraction & vision relay callback for returned PC screenshots (`image` / `inlineImageBase64`)
 */
class PcCompanionClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val okHttp = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val rpcCounter = AtomicInteger(1)

    private val _status = MutableStateFlow(CompanionStatus())
    val status: StateFlow<CompanionStatus> = _status.asStateFlow()

    @Volatile
    private var heartbeatJob: Job? = null

    @Volatile
    var onPcScreenshotCaptured: ((base64Jpeg: String, sourceTool: String) -> Unit)? = null

    @Volatile
    var onToolsCatalogUpdated: ((List<CompanionToolSchema>) -> Unit)? = null

    fun startAutoConnectHeartbeat(
        urlProvider: () -> String,
        tokenProvider: () -> String,
        enabledProvider: () -> Boolean
    ) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var consecutiveFailures = 0
            while (isActive) {
                if (!enabledProvider()) {
                    _status.update { it.copy(autoConnectActive = false, checking = false) }
                    delay(5_000L)
                    continue
                }
                val url = urlProvider().trim()
                val token = tokenProvider().trim()
                if (url.isBlank()) {
                    delay(5_000L)
                    continue
                }
                _status.update { it.copy(autoConnectActive = true) }
                val prevCount = _status.value.toolCount
                val res = checkHealthAndDiscoverTools(url, token, fetchToolsIfAlreadyConnected = prevCount == 0)
                if (res.connected) {
                    consecutiveFailures = 0
                    delay(HEARTBEAT_INTERVAL_MS)
                } else {
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(5)
                    val backoffMs = (3_000L * (1 shl (consecutiveFailures - 1))).coerceAtMost(30_000L)
                    delay(backoffMs)
                }
            }
        }
    }

    fun stopAutoConnectHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        _status.update { it.copy(autoConnectActive = false, checking = false) }
    }

    suspend fun checkHealthAndDiscoverTools(
        baseUrl: String,
        token: String,
        fetchToolsIfAlreadyConnected: Boolean = true
    ): CompanionStatus = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val prev = _status.value
        _status.value = prev.copy(checking = true, url = cleanBase)

        val startedMs = System.currentTimeMillis()
        val healthReq = Request.Builder()
            .url("$cleanBase/health")
            .header("Connection", "keep-alive")
            .apply {
                if (token.isNotBlank()) header("X-Bridge-Token", token.trim())
            }
            .get()
            .build()

        try {
            okHttp.newCall(healthReq).execute().use { resp ->
                val latency = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    val errText = if (resp.code == 401) {
                        "Unauthorized (HTTP 401) — verify X-Bridge-Token"
                    } else {
                        "Bridge returned HTTP ${resp.code}"
                    }
                    val next = prev.copy(
                        connected = false,
                        checking = false,
                        url = cleanBase,
                        latencyMs = latency,
                        lastError = errText
                    )
                    _status.value = next
                    return@withContext next
                }

                val body = resp.body?.string().orEmpty()
                val parsedHealth = parseHealthJson(body, cleanBase, latency)
                val shouldFetchTools = fetchToolsIfAlreadyConnected || !prev.connected || prev.tools.isEmpty()
                val tools = if (shouldFetchTools) {
                    fetchMcpTools(cleanBase, token)
                } else {
                    prev.tools
                }

                val next = parsedHealth.copy(
                    connected = true,
                    checking = false,
                    toolCount = tools.size,
                    tools = tools,
                    autoConnectActive = prev.autoConnectActive,
                    lastHeartbeatMs = System.currentTimeMillis(),
                    lastError = ""
                )
                _status.value = next
                if (shouldFetchTools && tools.isNotEmpty()) {
                    onToolsCatalogUpdated?.invoke(tools)
                }
                next
            }
        } catch (e: Exception) {
            val next = prev.copy(
                connected = false,
                checking = false,
                url = cleanBase,
                lastError = e.message ?: "PC Companion unreachable"
            )
            _status.value = next
            next
        }
    }

    suspend fun executeTool(
        baseUrl: String,
        token: String,
        toolName: String,
        arguments: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val cleanTool = toolName.removePrefix("pc_").trim()
        _status.update { it.copy(activeToolName = cleanTool) }

        try {
            // 1. Primary MCP JSON-RPC 2.0 `tools/call`
            val mcpPayload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", rpcCounter.getAndIncrement())
                put("method", "tools/call")
                put(
                    "params",
                    JSONObject().apply {
                        put("name", cleanTool)
                        put("arguments", arguments)
                    }
                )
            }

            val mcpReq = Request.Builder()
                .url("$cleanBase/mcp")
                .header("Connection", "keep-alive")
                .apply {
                    if (token.isNotBlank()) header("X-Bridge-Token", token.trim())
                }
                .post(mcpPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            try {
                okHttp.newCall(mcpReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful && raw.isNotBlank()) {
                        val parsed = parseMcpCallOutcome(raw)
                        if (parsed != null) {
                            if (!parsed.screenshotBase64.isNullOrBlank()) {
                                onPcScreenshotCaptured?.invoke(parsed.screenshotBase64, cleanTool)
                            }
                            return@withContext parsed.responseJson
                        }
                    } else if (resp.code == 401) {
                        return@withContext JSONObject()
                            .put("ok", false)
                            .put("error", "PC Companion rejected X-Bridge-Token (HTTP 401).")
                    }
                }
            } catch (e: Exception) {
                JarvisPipelineDiagnostics.recordError("PcCompanionClient", "MCP tools/call failed; falling back to /execute", e)
            }

            // 2. Fallback to `/execute` for legacy companion actions
            val execPayload = JSONObject().apply {
                put("action", cleanTool)
                put("params", arguments)
            }
            val execReq = Request.Builder()
                .url("$cleanBase/execute")
                .header("Connection", "keep-alive")
                .apply {
                    if (token.isNotBlank()) header("X-Bridge-Token", token.trim())
                }
                .post(execPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            try {
                okHttp.newCall(execReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful && raw.trim().startsWith("{")) {
                        val parsed = parseLegacyExecuteOutcome(raw)
                        if (!parsed.screenshotBase64.isNullOrBlank()) {
                            onPcScreenshotCaptured?.invoke(parsed.screenshotBase64, cleanTool)
                        }
                        parsed.responseJson
                    } else {
                        JSONObject()
                            .put("ok", false)
                            .put("error", "PC Companion HTTP ${resp.code}: ${raw.take(180)}")
                    }
                }
            } catch (e: Exception) {
                JSONObject()
                    .put("ok", false)
                    .put("error", "PC Companion unreachable: ${e.message ?: "network error"}")
            }
        } finally {
            _status.update { it.copy(activeToolName = "") }
        }
    }

    private fun fetchMcpTools(cleanBase: String, token: String): List<CompanionToolSchema> {
        val payload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcCounter.getAndIncrement())
            put("method", "tools/list")
            put("params", JSONObject())
        }
        val postReq = Request.Builder()
            .url("$cleanBase/mcp")
            .header("Connection", "keep-alive")
            .apply {
                if (token.isNotBlank()) header("X-Bridge-Token", token.trim())
            }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val postTools = try {
            okHttp.newCall(postReq).execute().use { resp ->
                if (resp.isSuccessful) parseMcpToolsListJson(resp.body?.string().orEmpty())
                else emptyList()
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("PcCompanionClient", "POST /mcp tools/list failed", e)
            emptyList()
        }
        if (postTools.isNotEmpty()) return postTools

        // Fallback to `GET /mcp` manifest exposed by jarvis_os_bridge.py v4.4
        val getReq = Request.Builder()
            .url("$cleanBase/mcp")
            .header("Connection", "keep-alive")
            .apply {
                if (token.isNotBlank()) header("X-Bridge-Token", token.trim())
            }
            .get()
            .build()

        return try {
            okHttp.newCall(getReq).execute().use { resp ->
                if (resp.isSuccessful) parseMcpToolsListJson(resp.body?.string().orEmpty())
                else emptyList()
            }
        } catch (e: Exception) {
            JarvisPipelineDiagnostics.recordError("PcCompanionClient", "GET /mcp tools/list failed", e)
            emptyList()
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun normalizeBaseUrl(raw: String): String {
            val norm = PcBridgeInstallerGenerator.normalizeBridgeUrl(raw)
            return if (norm.ok) norm.url else raw.trim().trimEnd('/').ifEmpty { PcBridgeInstallerGenerator.DEFAULT_BRIDGE_URL }
        }

        fun detectRouteMode(url: String): String {
            val norm = PcBridgeInstallerGenerator.normalizeBridgeUrl(url)
            return when {
                norm.isLoopback -> "same_pc_loopback"
                norm.isPrivateLan -> "native_android_lan"
                else -> "direct"
            }
        }

        fun parseHealthJson(rawJson: String, url: String, latencyMs: Long): CompanionStatus {
            val routeMode = detectRouteMode(url)
            return try {
                val obj = JSONObject(rawJson)
                val capsObj = obj.optJSONObject("capabilities")
                val capsMap = linkedMapOf<String, Boolean>()
                if (capsObj != null) {
                    val keys = capsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        capsMap[k] = capsObj.optBoolean(k, false)
                    }
                }
                val mcpEnabled = obj.optBoolean("mcp", false) || (capsMap["mcp"] == true)
                val lanMode = obj.optBoolean("lanMode", obj.optBoolean("universalLanMode", false))
                val universalUrl = obj.optString("universalUrl", "").trim().ifEmpty {
                    val localIps = obj.optJSONArray("localIps")
                    val firstIp = localIps?.optString(0, "")?.trim().orEmpty()
                    val port = obj.optInt("port", PcBridgeInstallerGenerator.DEFAULT_BRIDGE_PORT)
                    if (lanMode && firstIp.isNotEmpty()) "http://$firstIp:$port" else ""
                }

                CompanionStatus(
                    connected = obj.optBoolean("ok", false) || obj.optString("status") == "ok",
                    checking = false,
                    url = url,
                    version = obj.optString("version", obj.optString("bridgeVersion", "")),
                    platform = obj.optString("platform", obj.optString("os", "")),
                    hostname = obj.optString("hostname", ""),
                    latencyMs = latencyMs,
                    lanMode = lanMode,
                    universalUrl = universalUrl,
                    routeMode = routeMode,
                    capabilities = capsMap,
                    mcpEnabled = mcpEnabled
                )
            } catch (_: Exception) {
                CompanionStatus(
                    connected = true,
                    checking = false,
                    url = url,
                    latencyMs = latencyMs,
                    routeMode = routeMode
                )
            }
        }

        fun parseMcpToolsListJson(rawJson: String): List<CompanionToolSchema> {
            return try {
                val root = JSONObject(rawJson)
                val result = root.optJSONObject("result") ?: root
                val arr: JSONArray = result.optJSONArray("tools") ?: return emptyList()
                buildList {
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val name = t.optString("name", "").trim()
                        if (name.isEmpty()) continue
                        add(
                            CompanionToolSchema(
                                name = name,
                                description = t.optString("description", ""),
                                inputSchemaJson = t.optJSONObject("inputSchema")?.toString() ?: "{}"
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun parseMcpCallResponse(rawJson: String): JSONObject? {
            return parseMcpCallOutcome(rawJson)?.responseJson
        }

        fun parseMcpCallOutcome(rawJson: String): PcToolCallOutcome? {
            return try {
                val root = JSONObject(rawJson)
                val errorObj = root.optJSONObject("error")
                if (errorObj != null) {
                    return PcToolCallOutcome(
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("error", errorObj.optString("message", "MCP error"))
                    )
                }
                val result = root.optJSONObject("result")
                    ?: return PcToolCallOutcome(responseJson = root)

                val isErr = result.optBoolean("isError", false)
                val content = result.optJSONArray("content")
                if (content != null && content.length() > 0) {
                    val textBuilder = StringBuilder()
                    var extractedImageB64: String? = null
                    var extractedMime = "image/jpeg"

                    for (i in 0 until content.length()) {
                        val item = content.optJSONObject(i) ?: continue
                        when (item.optString("type", "text").lowercase()) {
                            "image" -> {
                                val data = item.optString("data", "").trim()
                                if (data.isNotEmpty() && extractedImageB64 == null) {
                                    extractedImageB64 = data
                                    extractedMime = item.optString("mimeType", "image/jpeg").ifBlank { "image/jpeg" }
                                }
                            }
                            else -> {
                                val t = item.optString("text", "").trim()
                                if (t.isNotEmpty()) {
                                    if (textBuilder.isNotEmpty()) textBuilder.append('\n')
                                    textBuilder.append(t)
                                }
                            }
                        }
                    }

                    val respObj = JSONObject()
                        .put("ok", !isErr)
                        .put("message", textBuilder.toString().ifBlank { "Executed on PC" })
                    if (!extractedImageB64.isNullOrBlank()) {
                        respObj.put("imageForwardedToVision", true)
                    }
                    return PcToolCallOutcome(
                        responseJson = respObj,
                        screenshotBase64 = extractedImageB64,
                        screenshotMimeType = extractedMime
                    )
                }

                PcToolCallOutcome(responseJson = result.put("ok", !isErr))
            } catch (_: Exception) {
                null
            }
        }

        fun parseLegacyExecuteOutcome(rawJson: String): PcToolCallOutcome {
            val obj = JSONObject(rawJson)
            val statusOk = obj.optBoolean("ok", false) || obj.optString("status") == "ok"
            val inlineImg = obj.optString("inlineImageBase64", "")
                .ifBlank { obj.optJSONObject("data")?.optString("inlineImageBase64", "").orEmpty() }
                .trim()
                .takeIf { it.isNotEmpty() }

            // Strip giant raw base64 blob from JSON text returned to LLM when forwarded via vision channel
            val sanitized = JSONObject(obj.toString()).apply {
                put("ok", statusOk)
                if (inlineImg != null) {
                    remove("inlineImageBase64")
                    optJSONObject("data")?.remove("inlineImageBase64")
                    put("imageForwardedToVision", true)
                }
            }
            return PcToolCallOutcome(
                responseJson = sanitized,
                screenshotBase64 = inlineImg
            )
        }
    }
}
