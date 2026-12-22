package com.jarvis.assistant.automation

import androidx.annotation.Keep
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.voice.GeminiModelResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

@Keep
data class PlannedAgentAction(
    val action: String, // tap_element | tap_xy | scroll | next_reel | prev_reel | clear_and_type | pinch_zoom | back | home | done
    val targetId: Int = 0,
    val targetText: String = "",
    val direction: String = "down",
    val xPct: Float = 50f,
    val yPct: Float = 50f,
    val text: String = "",
    val zoomIn: Boolean = true,
    val rationale: String = ""
)

@Keep
data class PendingTierCConfirmation(
    val action: PlannedAgentAction,
    val goal: String,
    val prompt: String,
    val expiresAtMs: Long
)

@Keep
data class AutonomousAgentOutcome(
    val ok: Boolean,
    val status: String, // COMPLETED | AWAITING_CONFIRMATION | CANCELLED | BLOCKED | EXHAUSTED
    val message: String,
    val stepsExecuted: Int = 0,
    val pendingConfirmation: PendingTierCConfirmation? = null
)

/**
 * Dynamic LLM step planner interface enabling real online Gemini planning and deterministic CI tests.
 */
interface AgentActionPlanner {
    suspend fun planNextAction(
        goal: String,
        screen: GroundedScreenSnapshot,
        history: List<String>,
        apiKey: String
    ): PlannedAgentAction?
}

/**
 * Real online dynamic Gemini action planner resolving models via [GeminiModelResolver]
 * (zero hardcoded model IDs).
 */
class GeminiAgentActionPlanner(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) : AgentActionPlanner {

    override suspend fun planNextAction(
        goal: String,
        screen: GroundedScreenSnapshot,
        history: List<String>,
        apiKey: String
    ): PlannedAgentAction? {
        if (apiKey.trim().length < 16 || screen.privacyBlocked) return null
        val modelId = GeminiModelResolver.resolveChatModels(
            context = null,
            apiKey = apiKey,
            forceRefresh = false
        ).firstOrNull() ?: return null

        val prompt = """
            You are an Android UI navigation planner.
            Goal: "$goal"
            Current Screen Tree:
            ${screen.toPromptTree()}
            Prior Actions: ${history.joinToString(" -> ").ifBlank { "none" }}
            Choose ONE next action as strict JSON:
            {"action":"tap_element|tap_xy|scroll|next_reel|prev_reel|clear_and_type|pinch_zoom|back|home|done","target_id":0,"target_text":"","direction":"down","x_pct":50,"y_pct":50,"text":"","zoom_in":true,"rationale":"short"}
        """.trimIndent()
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.1))
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=$apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            val body = withContext(Dispatchers.IO) {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code == 429 || resp.code == 404) {
                            GeminiModelResolver.recordModelFailure(
                                lane = com.jarvis.assistant.voice.ModelLane.CHAT,
                                modelId = modelId,
                                httpOrWsCode = resp.code,
                                detail = "Agent planner HTTP ${resp.code}",
                                cooldownMsOverride = if (resp.code == 429) 60_000L else null
                            )
                        }
                        null
                    } else {
                        resp.body?.string().orEmpty()
                    }
                }
            } ?: return null
            val text = JSONObject(body)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "")
                .orEmpty()
            val obj = JSONObject(text)
            PlannedAgentAction(
                action = obj.optString("action", "").trim().lowercase(),
                targetId = obj.optInt("target_id", 0),
                targetText = obj.optString("target_text", ""),
                direction = obj.optString("direction", "down"),
                xPct = obj.optDouble("x_pct", 50.0).toFloat(),
                yPct = obj.optDouble("y_pct", 50.0).toFloat(),
                text = obj.optString("text", ""),
                zoomIn = obj.optBoolean("zoom_in", true),
                rationale = obj.optString("rationale", "")
            ).takeIf { it.action.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Wave 4.5 Zero-Guidance Dynamic Android Autonomous Agent.
 *
 * Critical Guard #1 — Non-Blocking Tier-C Confirmation State Machine:
 * NEVER blocks inside a Live Voice tool call waiting for user speech!
 * When hitting Pay / Place Order / Buy Now / Checkout / Send / Delete / Uninstall,
 * it saves [PendingTierCConfirmation] with `expiresAtMs = now + 45_000L` and
 * IMMEDIATELY returns `status = "AWAITING_CONFIRMATION"` with a warm `"Aap"` prompt
 * so Gemini Live speaks & listens normally. The next yes/no turn calls [resolvePendingConfirmation].
 */
class AndroidAutonomousAgent(
    gestureEngine: UniversalGestureEngine? = null,
    private val backend: GestureDispatchBackend = RealAccessibilityGestureBackend(),
    private val planner: AgentActionPlanner = GeminiAgentActionPlanner(),
    private val visionEngine: AndroidVisionSomEngine = AndroidVisionSomEngine(),
    private val skillCache: ProceduralSkillCache = ProceduralSkillCache(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val gestureEngine: UniversalGestureEngine =
        gestureEngine ?: UniversalGestureEngine(backend = backend)
    private val lock = Any()
    @Volatile
    private var pendingConfirmation: PendingTierCConfirmation? = null

    fun currentPendingConfirmation(): PendingTierCConfirmation? {
        val now = clockMs()
        return synchronized(lock) {
            val cur = pendingConfirmation
            if (cur != null && now > cur.expiresAtMs) {
                pendingConfirmation = null
                null
            } else {
                cur
            }
        }
    }

    fun isTierCRiskyAction(action: PlannedAgentAction, targetLabel: String = ""): Boolean {
        val hay = "${action.targetText} $targetLabel ${action.rationale}".lowercase()
        return TIER_C_REGEX.containsMatchIn(hay)
    }

    fun isSafeBenignPopupDismiss(screen: GroundedScreenSnapshot, element: GroundedUiElement): Boolean {
        val lbl = element.label.trim()
        if (lbl.isEmpty() || element.isPassword) return false
        val context = "${screen.packageName} ${screen.elements.take(12).joinToString(" ") { it.label }} $lbl"
        if (DANGEROUS_POPUP_DENY_REGEX.containsMatchIn(context)) return false
        if (!SAFE_POPUP_BUTTON_REGEX.matches(lbl)) return false
        return SAFE_POPUP_CONTEXT_REGEX.containsMatchIn(context)
    }

    suspend fun runGoal(
        goal: String,
        appHint: String = "",
        apiKey: String = "",
        maxSteps: Int = 5,
        taskEpoch: Long = 0L,
        allowExtendedSteps: Boolean = false
    ): AutonomousAgentOutcome {
        JarvisPipelineDiagnostics.recordAndroidAutonomousGoalRun()
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            return AutonomousAgentOutcome(false, "BLOCKED", "Goal khaali tha.")
        }
        val effEpoch = if (taskEpoch > 0L) taskEpoch else TaskEpochCoordinator.beginNewEpoch()

        // Tier-0 direct intent accelerator (Maps navigation / Flipkart / Amazon / Meesho / Myntra)
        val tier0 = gestureEngine.tryTier0DirectIntent(cleanGoal)
        if (tier0 != null && tier0.ok) {
            return AutonomousAgentOutcome(true, "COMPLETED", tier0.message, stepsExecuted = 1)
        }

        val history = mutableListOf<String>()
        val executedActions = mutableListOf<PlannedAgentAction>()
        var zeroLieRetries = 0
        val cachedSteps = skillCache.lookup(cleanGoal, appHint)
        val stepLimit = maxSteps.coerceIn(1, 8)

        if (cachedSteps == null && GeminiModelResolver.isChatQuotaBlockedNow(clockMs())) {
            return AutonomousAgentOutcome(
                ok = false,
                status = "QUOTA_BLOCKED",
                message = "${GroundedToolResult.HARD_FACT_GUARD_TAG} Abhi API quota limit active hai, isliye multi-step screen agent start nahi ho saka. Basic YouTube/app commands bina API ke kaam karte rahenge.",
                stepsExecuted = 0
            )
        }

        for (step in 0 until stepLimit) {
            if (!TaskEpochCoordinator.isCurrent(effEpoch)) {
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "CANCELLED",
                    message = "Theek hai, turant rok diya.",
                    stepsExecuted = step
                )
            }
            if (!allowExtendedSteps && step >= MAX_AUTONOMOUS_CHECKIN_STEPS) {
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "CHECKIN_REQUIRED",
                    message = "8 steps complete ho gaye — kya main aage continue karoon?",
                    stepsExecuted = step
                )
            }
            val before = backend.captureSnapshot()
            if (before.blockReason == "ACCESSIBILITY_OFFLINE") {
                TaskEpochCoordinator.completeEpoch(effEpoch)
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "BLOCKED",
                    message = "Accessibility permission is OFF — please turn on JARVIS Accessibility in Settings so I can tap and navigate apps.",
                    stepsExecuted = step
                )
            }
            if (before.privacyBlocked) {
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "BLOCKED",
                    message = "Is sensitive screen pe automation block rakhi hai.",
                    stepsExecuted = step
                )
            }

            // Strictly allowlisted benign cookie/newsletter banner auto-dismiss
            val safeDismissBtn = before.elements.firstOrNull { it.isClickable && isSafeBenignPopupDismiss(before, it) }
            if (safeDismissBtn != null && history.none { it.startsWith("auto_dismiss:") }) {
                val dismissAct = PlannedAgentAction(
                    action = "tap_element",
                    targetId = safeDismissBtn.id,
                    targetText = safeDismissBtn.label,
                    rationale = "benign_popup_dismiss"
                )
                val disRes = executeSingleAction(dismissAct, before, effEpoch)
                if (disRes.ok) {
                    history.add("auto_dismiss:${safeDismissBtn.label.take(18)}")
                    TaskEpochCoordinator.recordVerifiedStep(effEpoch, "dismiss_popup", before.packageName)
                    continue
                }
            }

            val planned = cachedSteps?.getOrNull(step)
                ?: planner.planNextAction(cleanGoal, before, history, apiKey)
                ?: findLocalAccessibilityFallbackAction(cleanGoal, before, history)
                ?: run {
                    // Tier 3: Vision SoM fallback ONLY when Accessibility is online & quota is NOT blocked
                    if (GeminiModelResolver.isChatQuotaBlockedNow(clockMs())) {
                        TaskEpochCoordinator.completeEpoch(effEpoch)
                        return AutonomousAgentOutcome(
                            ok = false,
                            status = "QUOTA_BLOCKED",
                            message = "API quota limit hit — wait 1 minute and try again.",
                            stepsExecuted = step
                        )
                    }
                    val vis = visionEngine.locateTargetWithVision(
                        goal = cleanGoal,
                        activePackageName = before.packageName,
                        apiKey = apiKey,
                        clickableHints = before.elements
                    )
                    if (vis.ok) {
                        PlannedAgentAction("tap_xy", targetText = vis.label, xPct = vis.xPct, yPct = vis.yPct, rationale = "vision_som")
                    } else {
                        TaskEpochCoordinator.completeEpoch(effEpoch)
                        val honestMsg = when (vis.reason) {
                            "SCREENSHOT_API_UNAVAILABLE", "SCREENSHOT_FAILED" ->
                                "Could not inspect screen via Accessibility or screenshot. Check Accessibility permission in Settings."
                            "MISSING_API_KEY" -> "API key is missing — add your key in Settings to use multi-step planning."
                            "QUOTA_EXCEEDED_429" -> "API quota limit hit — wait 1 minute and try again."
                            else -> "Could not verify the next safe step on this screen (${vis.reason})."
                        }
                        return AutonomousAgentOutcome(
                            ok = false,
                            status = "EXHAUSTED",
                            message = honestMsg,
                            stepsExecuted = step
                        )
                    }
                }

            if (planned.action == "done") {
                skillCache.putVerified(cleanGoal, appHint.ifBlank { before.packageName }, executedActions)
                return AutonomousAgentOutcome(true, "COMPLETED", "Kaam complete ho gaya.", stepsExecuted = step)
            }

            val matchedLabel = when {
                planned.targetId > 0 -> before.findById(planned.targetId)?.label.orEmpty()
                planned.targetText.isNotBlank() -> before.findByQuery(planned.targetText)?.label.orEmpty()
                else -> ""
            }

            // Non-Blocking Tier-C Confirmation State Machine (45s TTL)
            if (isTierCRiskyAction(planned, matchedLabel)) {
                val label = matchedLabel.ifBlank { planned.targetText.ifBlank { "ye action" } }
                val prompt = "Confirm kar dijiye: kya main '$label' pe proceed karoon? Haan ya nahi bata dijiye."
                val pending = PendingTierCConfirmation(
                    action = planned,
                    goal = cleanGoal,
                    prompt = prompt,
                    expiresAtMs = clockMs() + TIER_C_TTL_MS
                )
                synchronized(lock) { pendingConfirmation = pending }
                JarvisPipelineDiagnostics.recordAndroidTierCConfirmBlock()
                return AutonomousAgentOutcome(
                    ok = true,
                    status = "AWAITING_CONFIRMATION",
                    message = prompt,
                    stepsExecuted = step,
                    pendingConfirmation = pending
                )
            }

            val res = executeSingleAction(planned, before, effEpoch)
            history.add("${planned.action}:${if (res.ok) "ok" else "fail"}")
            if (res.ok) {
                executedActions.add(planned)
                val after = backend.captureSnapshot()
                JarvisPipelineDiagnostics.recordAndroidPostActionVerification()
                val changed = UniversalScreenGrounder.hasScreenChanged(before.fingerprint, after.fingerprint)
                if (changed) {
                    TaskEpochCoordinator.recordVerifiedStep(
                        epoch = effEpoch,
                        stepSummary = "${planned.action}:${matchedLabel.ifBlank { planned.targetText }.take(16)}",
                        screenState = after.packageName
                    )
                }
                if (!changed && planned.action in listOf("tap_element", "tap_xy", "scroll")) {
                    zeroLieRetries++
                    JarvisPipelineDiagnostics.recordAndroidZeroLieRetry()
                    if (cachedSteps != null) {
                        skillCache.invalidate(cleanGoal, appHint)
                    }
                    if (zeroLieRetries > 2) {
                        TaskEpochCoordinator.completeEpoch(effEpoch)
                        return AutonomousAgentOutcome(
                            ok = false,
                            status = "EXHAUSTED",
                            message = "Action ka screen pe asar confirm nahi hua, isliye ruk gaya.",
                            stepsExecuted = step + 1
                        )
                    }
                }
            }
        }
        TaskEpochCoordinator.completeEpoch(effEpoch)
        if (executedActions.isNotEmpty()) {
            skillCache.putVerified(cleanGoal, appHint, executedActions)
            return AutonomousAgentOutcome(true, "COMPLETED", "Steps chal gaye.", stepsExecuted = executedActions.size)
        }
        return AutonomousAgentOutcome(false, "EXHAUSTED", "Action verify nahi ho paya.")
    }

    suspend fun resolvePendingConfirmation(approved: Boolean): AutonomousAgentOutcome {
        val pending = synchronized(lock) {
            val cur = pendingConfirmation
            pendingConfirmation = null
            cur
        } ?: return AutonomousAgentOutcome(false, "CANCELLED", "Abhi koi pending confirmation nahi hai.")

        if (clockMs() > pending.expiresAtMs) {
            return AutonomousAgentOutcome(false, "CANCELLED", "Confirmation time expire ho gaya tha, kuch nahi kiya.")
        }
        if (!approved) {
            return AutonomousAgentOutcome(true, "CANCELLED", "Theek hai, cancel kar diya.")
        }
        val snap = backend.captureSnapshot()
        if (snap.privacyBlocked) {
            return AutonomousAgentOutcome(false, "BLOCKED", "Privacy screen pe action block hai.")
        }
        val res = executeSingleAction(pending.action, snap)
        return AutonomousAgentOutcome(
            ok = res.ok,
            status = if (res.ok) "COMPLETED" else "EXHAUSTED",
            message = if (res.ok) "Confirmed, kar diya." else res.message,
            stepsExecuted = if (res.ok) 1 else 0
        )
    }

    private suspend fun executeSingleAction(
        action: PlannedAgentAction,
        screen: GroundedScreenSnapshot,
        taskEpoch: Long = 0L
    ): GestureExecutionResult {
        if (!TaskEpochCoordinator.isCurrent(taskEpoch)) {
            return GestureExecutionResult(false, action.action, "Aborted by newer command.")
        }
        return when (action.action) {
            "tap_element" -> {
                val target = if (action.targetId > 0) {
                    screen.findById(action.targetId)
                } else {
                    screen.findByQuery(action.targetText)
                }
                if (target != null) {
                    val xPct = (target.centerX.toFloat() / screen.widthPx.coerceAtLeast(1)) * 100f
                    val yPct = (target.centerY.toFloat() / screen.heightPx.coerceAtLeast(1)) * 100f
                    gestureEngine.tapNormalized(xPct, yPct)
                } else {
                    GestureExecutionResult(false, "tap_element", "Target element nahi mila.")
                }
            }
            "tap_xy" -> gestureEngine.tapNormalized(action.xPct, action.yPct)
            "scroll" -> gestureEngine.smartScroll(action.direction)
            "next_reel" -> gestureEngine.flickReelOrShort(next = true)
            "prev_reel" -> gestureEngine.flickReelOrShort(next = false)
            "pinch_zoom" -> gestureEngine.pinchZoom(action.zoomIn)
            "clear_and_type" -> gestureEngine.smartTypeText(action.text, action.targetText)
            "back" -> gestureEngine.performBack()
            "home" -> gestureEngine.performHome()
            else -> GestureExecutionResult(false, action.action, "Unsupported action.")
        }
    }

    /**
     * Tier 2 zero-API-call Accessibility node matcher executed BEFORE ever escalating to Vision SoM.
     */
    internal fun findLocalAccessibilityFallbackAction(
        goal: String,
        screen: GroundedScreenSnapshot,
        history: List<String>
    ): PlannedAgentAction? {
        if (screen.elements.isEmpty()) return null
        val g = goal.trim().lowercase()
        val tokens = g.split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
        val clickable = screen.elements.filter { it.isClickable && !it.isPassword && it.label.isNotBlank() }
        val bestHit = clickable.firstOrNull { el ->
            val lbl = el.label.lowercase()
            tokens.any { tok -> lbl == tok || (tok.length >= 4 && lbl.contains(tok)) }
        }
        if (bestHit != null && history.none { it.startsWith("tap_element:") && it.contains("ok") }) {
            return PlannedAgentAction(
                action = "tap_element",
                targetId = bestHit.id,
                targetText = bestHit.label,
                rationale = "tier2_a11y_local"
            )
        }
        if (history.none { it.startsWith("scroll:") } &&
            screen.elements.any { it.isScrollable } &&
            Regex("\\b(scroll|find|search|neeche|down|show|dekho)\\b").containsMatchIn(g)
        ) {
            return PlannedAgentAction(action = "scroll", direction = "down", rationale = "tier2_a11y_scroll")
        }
        return null
    }

    companion object {
        const val TIER_C_TTL_MS = 45_000L
        const val MAX_AUTONOMOUS_CHECKIN_STEPS = 8
        private val TIER_C_REGEX = Regex(
            "\\b(?:pay|pay\\s+now|place\\s+order|buy\\s+now|checkout|proceed\\s+to\\s+pay|send\\s+money|send\\s+message|delete|remove\\s+permanently|uninstall|confirm\\s+order|transfer)\\b",
            RegexOption.IGNORE_CASE
        )
        private val SAFE_POPUP_CONTEXT_REGEX = Regex(
            "\\b(?:cookie|cookies|consent|privacy\\s+banner|newsletter|subscribe|promo|notification\\s+prompt)\\b",
            RegexOption.IGNORE_CASE
        )
        private val SAFE_POPUP_BUTTON_REGEX = Regex(
            "^\\s*(?:accept\\s+cookies|accept\\s+all\\s+cookies|reject\\s+all|reject\\s+cookies|not\\s+now|no\\s+thanks|dismiss|close|skip)\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val DANGEROUS_POPUP_DENY_REGEX = Regex(
            "\\b(?:permission|allow\\s+access|camera|microphone|location|uac|security|bank|upi|otp|payment|checkout|pay\\s+now|buy\\s+now|transfer|delete|remove\\s+permanently|uninstall|confirm|submit|send\\s+money)\\b",
            RegexOption.IGNORE_CASE
        )
        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "into", "karo", "kar", "par", "mein", "please", "open", "tap", "click", "app"
        )
    }
}
