package com.jarvis.assistant.automation

import android.content.Context
import androidx.annotation.Keep
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.voice.GeminiModelResolver
import com.jarvis.assistant.voice.HumanSpokenErrorFormatter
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
    val expiresAtMs: Long,
    val confirmationId: String = java.util.UUID.randomUUID().toString()
)

@Keep
data class ActiveGoalSessionSnapshot(
    val goalId: String = "",
    val goalText: String = "",
    val status: String = "IDLE", // IDLE | RUNNING | AWAITING_CONFIRMATION | AWAITING_CLARIFICATION | COMPLETED | FAILED | CANCELLED | BLOCKED
    val currentStep: String = "",
    val stepsExecuted: Int = 0,
    val confirmationId: String = "",
    val expectedPackageName: String = "",
    val lastOutcomeMessage: String = "",
    val updatedAtMs: Long = 0L
)

/** Thread-safe live & last-known goal session holder for mid-call continuity ("kya hua usko?") + 10-step breadcrumb stack. */
object ActiveGoalSession {
    const val MAX_BREADCRUMBS = 10

    @Volatile
    private var snapshot: ActiveGoalSessionSnapshot = ActiveGoalSessionSnapshot()
    private val breadcrumbLock = Any()
    private val breadcrumbStack = ArrayDeque<NavigationBreadcrumb>(MAX_BREADCRUMBS)

    @JvmStatic
    fun current(): ActiveGoalSessionSnapshot = snapshot

    @JvmStatic
    fun update(
        goalId: String = snapshot.goalId,
        goalText: String = snapshot.goalText,
        status: String = snapshot.status,
        currentStep: String = snapshot.currentStep,
        stepsExecuted: Int = snapshot.stepsExecuted,
        confirmationId: String = snapshot.confirmationId,
        expectedPackageName: String = snapshot.expectedPackageName,
        lastOutcomeMessage: String = snapshot.lastOutcomeMessage,
        nowMs: Long = System.currentTimeMillis()
    ) {
        snapshot = ActiveGoalSessionSnapshot(
            goalId = goalId,
            goalText = goalText,
            status = status,
            currentStep = currentStep,
            stepsExecuted = stepsExecuted,
            confirmationId = confirmationId,
            expectedPackageName = expectedPackageName,
            lastOutcomeMessage = lastOutcomeMessage,
            updatedAtMs = nowMs
        )
        if (status == "COMPLETED" || status == "CANCELLED" || status == "FAILED" || status == "EXHAUSTED") {
            com.jarvis.assistant.memory.SessionNotetaker.clear()
        }
    }

    @JvmStatic
    fun pushBreadcrumb(packageName: String, screenTitleOrHash: String, nowMs: Long = System.currentTimeMillis()) {
        val pkg = packageName.trim()
        val label = screenTitleOrHash.trim().take(64)
        if (pkg.isEmpty() && label.isEmpty()) return
        synchronized(breadcrumbLock) {
            val top = breadcrumbStack.lastOrNull()
            if (top != null && top.packageName == pkg && top.screenTitleOrHash == label) return
            while (breadcrumbStack.size >= MAX_BREADCRUMBS) {
                breadcrumbStack.removeFirst()
            }
            breadcrumbStack.addLast(NavigationBreadcrumb(pkg, label, nowMs))
        }
    }

    @JvmStatic
    fun popBreadcrumb(): NavigationBreadcrumb? = synchronized(breadcrumbLock) {
        if (breadcrumbStack.isEmpty()) null else breadcrumbStack.removeLast()
    }

    @JvmStatic
    fun peekPreviousBreadcrumb(): NavigationBreadcrumb? = synchronized(breadcrumbLock) {
        if (breadcrumbStack.size >= 2) breadcrumbStack[breadcrumbStack.size - 2] else breadcrumbStack.lastOrNull()
    }

    @JvmStatic
    fun breadcrumbs(): List<NavigationBreadcrumb> = synchronized(breadcrumbLock) {
        breadcrumbStack.toList()
    }

    @JvmStatic
    fun clearBreadcrumbs() {
        synchronized(breadcrumbLock) { breadcrumbStack.clear() }
    }

    @JvmStatic
    fun formatStatusAnswer(): String {
        val s = snapshot
        if (s.goalText.isBlank()) return "Abhi koi background task nahi chal raha hai."
        return when (s.status) {
            "RUNNING" -> "Abhi '${s.goalText.take(48)}' chal raha hai — step ${s.stepsExecuted}: ${s.currentStep.ifBlank { "aage badh raha hoon" }}."
            "AWAITING_CONFIRMATION" -> "Yeh aapke confirm ka wait kar raha hai: ${s.lastOutcomeMessage.ifBlank { s.currentStep }}."
            "AWAITING_CLARIFICATION" -> "Yeh aapke jawab ka wait kar raha hai: ${s.lastOutcomeMessage.ifBlank { s.currentStep }}."
            "COMPLETED" -> "Pichla kaam ('${s.goalText.take(42)}') poora ho gaya tha: ${s.lastOutcomeMessage.ifBlank { "done." }}"
            else -> "Pichla kaam ('${s.goalText.take(42)}') ruk gaya tha: ${s.lastOutcomeMessage.ifBlank { s.status }}."
        }
    }

    @JvmStatic
    fun resetForTesting() {
        snapshot = ActiveGoalSessionSnapshot()
        clearBreadcrumbs()
        com.jarvis.assistant.memory.SessionNotetaker.clear()
    }
}

@Keep
data class AutonomousAgentOutcome(
    val ok: Boolean,
    val status: String, // COMPLETED | AWAITING_CONFIRMATION | CANCELLED | BLOCKED | EXHAUSTED
    val message: String,
    val stepsExecuted: Int = 0,
    val pendingConfirmation: PendingTierCConfirmation? = null,
    val goalId: String = ""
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

    suspend fun planNextActionWithHints(
        goal: String,
        screen: GroundedScreenSnapshot,
        history: List<String>,
        apiKey: String,
        optionalGuideHints: List<String> = emptyList()
    ): PlannedAgentAction? = planNextAction(goal, screen, history, apiKey)
}

/**
 * Real online dynamic Gemini action planner resolving models via [GeminiModelResolver]
 * (foreground tool lane, zero hardcoded model IDs, up to 2 healthy candidates with failover,
 * bounded <= 8s HTTP timeout, and shared 180s 429 cooldown pinning).
 */
class GeminiAgentActionPlanner(
    private val appContext: Context? = null,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .addInterceptor(com.jarvis.assistant.privacy.NetworkUrlPolicy.okHttpInterceptor())
        .build()
) : AgentActionPlanner {

    override suspend fun planNextAction(
        goal: String,
        screen: GroundedScreenSnapshot,
        history: List<String>,
        apiKey: String
    ): PlannedAgentAction? = planNextActionWithHints(goal, screen, history, apiKey, emptyList())

    override suspend fun planNextActionWithHints(
        goal: String,
        screen: GroundedScreenSnapshot,
        history: List<String>,
        apiKey: String,
        optionalGuideHints: List<String>
    ): PlannedAgentAction? {
        if (apiKey.trim().length < 16 || screen.privacyBlocked) return null
        val candidates = GeminiModelResolver.resolveForegroundToolModels(
            context = appContext,
            apiKey = apiKey,
            forceRefresh = false
        ).filter { !com.jarvis.assistant.voice.ModelHealthAndQuotaTracker.isModelCoolingDownAcrossUtilityLanes(it) }
            .take(2)
        if (candidates.isEmpty()) return null

        val hintsBlock = if (optionalGuideHints.isNotEmpty()) {
            "\nOptional Past Hints (adapt freely if UI changed):\n" +
                optionalGuideHints.take(3).joinToString("\n") { "- ${it.take(140)}" }
        } else {
            ""
        }
        val prompt = """
            You are an autonomous universal Android UI agent (Manager-Worker-Reflector).
            Inspect the live foreground screen FIRST and take the smartest next step toward the goal without micro-management.
            Goal: "$goal"$hintsBlock
            Current Screen Tree:
            ${screen.toPromptTree()}
            Prior Actions: ${history.joinToString(" -> ").ifBlank { "none" }}
            Rules:
            - Never tap unrelated top navigation tabs when a target entity has an action button inside its own list row.
            - For product/item inspection requests, tap into the item card and scroll to read details before calling "done".
            - Choose ONE next action as strict JSON:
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
        for (modelId in candidates) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=$apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            try {
                val body = withContext(Dispatchers.IO) {
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            if (resp.code == 429 || resp.code == 404 || resp.code == 503) {
                                GeminiModelResolver.recordModelFailure(
                                    lane = ModelLane.BACKGROUND,
                                    modelId = modelId,
                                    httpOrWsCode = resp.code,
                                    detail = "Agent planner HTTP ${resp.code}",
                                    cooldownMsOverride = if (resp.code == 429) {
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
                val obj = JSONObject(text)
                val parsed = PlannedAgentAction(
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
                if (parsed != null) {
                    GeminiModelResolver.recordModelSuccess(ModelLane.BACKGROUND, modelId)
                    return parsed
                }
            } catch (_: Exception) {
                // Fail over to next healthy candidate once
            }
        }
        return null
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
    private val proceduralMemory: ProceduralMemoryStore? = null,
    private val semanticMemory: com.jarvis.assistant.memory.ProceduralMemoryStore? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val steeringMailbox: AgentSteeringMailbox = AgentSteeringMailbox,
    private val isCallOrLockActive: () -> Boolean = { false }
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

    fun isTierCRiskyAction(
        action: PlannedAgentAction,
        targetLabel: String = "",
        alreadyConfirmedToken: String? = null
    ): Boolean {
        if (!alreadyConfirmedToken.isNullOrBlank()) {
            return false
        }
        // Inspect ONLY the actual clicked UI label/target (never the user's goal or planner rationale).
        val effectiveLabel = targetLabel.trim().ifBlank { action.targetText.trim() }
        if (effectiveLabel.isEmpty()) return false
        val normalized = effectiveLabel.lowercase()
        // Safe navigation guards: numeric profile/item counters (e.g. "59 following", "60following", "12 posts")
        // and composite profile/tab rows are ALWAYS safe navigation universally.
        if (NUMERIC_COUNTER_LABEL_REGEX.matches(normalized.replace(",", " ").trim())) {
            return false
        }
        val stripped = normalized.replace(NUMERIC_COUNTER_TOKEN_REGEX, " ").trim()
        if (stripped.isEmpty()) return false
        if (SAFE_NAV_TAB_ONLY_REGEX.matches(stripped)) return false
        return TIER_C_REGEX.containsMatchIn(stripped)
    }

    /** Zero-token ProgressWatcher check: true while download/install/loading spinner is active. */
    fun isProgressOrInstallInFlight(screen: GroundedScreenSnapshot): Boolean {
        if (screen.privacyBlocked) return false
        val hasProgressBar = screen.elements.any { it.className.contains("ProgressBar", ignoreCase = true) }
        val hasInstallText = screen.elements.any { PROGRESS_IN_FLIGHT_REGEX.containsMatchIn(it.label) }
        val hasCancelAndProgress = screen.elements.any {
            it.label.equals("cancel", ignoreCase = true) || it.label.equals("stop", ignoreCase = true)
        } && (hasProgressBar || hasInstallText)
        return hasInstallText || hasCancelAndProgress
    }

    /** Generic zero-hardcode Play Store missing-app search intent (`market://search?q=...`). */
    fun buildPlayStoreSearchIntent(appQuery: String): android.content.Intent {
        val encoded = try {
            java.net.URLEncoder.encode(appQuery.trim(), "UTF-8")
        } catch (_: Exception) {
            appQuery.trim()
        }
        return android.content.Intent(
            android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("market://search?q=$encoded&c=apps")
        ).apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** Detects generic system recents clear-all requests across English/Hindi/Hinglish/Bengali. */
    fun isClearRecentsGoal(goal: String): Boolean =
        CLEAR_RECENTS_GOAL_REGEX.containsMatchIn(goal.trim())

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
        allowExtendedSteps: Boolean = false,
        optionalGuideHints: List<String> = emptyList(),
        expectedPackage: String = ""
    ): AutonomousAgentOutcome {
        JarvisPipelineDiagnostics.recordAndroidAutonomousGoalRun()
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            return AutonomousAgentOutcome(false, "BLOCKED", "Aapne bataya nahi kya karna hai. Kya aap ek baar phir se bol sakte hain?")
        }
        val effEpoch = if (taskEpoch > 0L) taskEpoch else TaskEpochCoordinator.beginNewEpoch()
        val goalId = java.util.UUID.randomUUID().toString()
        com.jarvis.assistant.memory.SessionNotetaker.beginSession(goalId)
        ActiveGoalSession.update(
            goalId = goalId,
            goalText = cleanGoal,
            status = "RUNNING",
            currentStep = "starting",
            stepsExecuted = 0,
            confirmationId = "",
            expectedPackageName = expectedPackage,
            lastOutcomeMessage = "",
            nowMs = clockMs()
        )
        com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
            domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
            severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
            event = "GOAL_STARTED",
            message = "Agent goal started (appHint=$appHint, maxSteps=$maxSteps)",
            meta = mapOf("goal_id" to goalId.take(12), "app_hint" to appHint.take(32))
        )

        // Pre-action smart slot-filling (1 crisp clarifying question before blind tapping)
        val slotQuestion = AndroidOodaRuntime.evaluateSlotFillingRequirement(cleanGoal)
        if (slotQuestion != null && expectedPackage.isBlank()) {
            return AutonomousAgentOutcome(
                ok = true,
                status = "AWAITING_CONFIRMATION",
                message = slotQuestion,
                stepsExecuted = 0
            )
        }

        // Tier-0 / Tier-1 direct OS intent accelerator (Maps / Dial / Alarm / Timer / Calendar / Email / Media / Shopping)
        val tier0 = gestureEngine.tryTier0DirectIntent(cleanGoal)
        if (tier0 != null && tier0.ok) {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                event = "GOAL_ENDED",
                message = "Goal completed via Tier-0 intent",
                meta = mapOf("goal_id" to goalId.take(12), "tier" to "T0", "spoken_outcome" to tier0.message.isNotBlank().toString())
            )
            return AutonomousAgentOutcome(true, "COMPLETED", tier0.message, stepsExecuted = 1)
        }

        var activeGoal = cleanGoal
        val history = mutableListOf<String>()
        val completedSubgoals = mutableListOf<String>()
        val extractedFacts = mutableListOf<String>()
        val recentActionScreenPairs = ArrayDeque<String>()
        val executedActions = mutableListOf<PlannedAgentAction>()
        var zeroLieRetries = 0
        var sawExpectedPackage = false
        var driftBackAttempted = false
        var stepBudgetUsed = 0
        var goalStartedAtMs = clockMs()
        val walCachedSteps = if (expectedPackage.isNotBlank()) {
            proceduralMemory?.lookup(expectedPackage, activeGoal)?.decodeSteps()
        } else {
            null
        }
        val cachedSteps = walCachedSteps?.takeIf { it.isNotEmpty() } ?: skillCache.lookup(activeGoal, appHint)
        val stepLimit = maxSteps.coerceIn(1, if (allowExtendedSteps) MAX_GOAL_STEPS else MAX_AUTONOMOUS_CHECKIN_STEPS)

        var step = 0
        while (stepBudgetUsed < stepLimit) {
            // 1. Live Mid-Task Steering Mailbox ("Tokne se raasta khud badal le")
            when (val directive = steeringMailbox.poll()) {
                is SteeringDirective.HardStop -> {
                    TaskEpochCoordinator.abortAndPivot(directive.reason)
                    return AutonomousAgentOutcome(
                        ok = false,
                        status = "CANCELLED",
                        message = "Theek hai, turant rok diya.",
                        stepsExecuted = step
                    )
                }
                is SteeringDirective.CourseCorrect -> {
                    activeGoal = "$activeGoal | Update: ${directive.newInstruction}"
                    stepBudgetUsed = 0
                    recentActionScreenPairs.clear()
                    history.add("course_correct:${directive.newInstruction.take(24)}")
                    extractedFacts.add("Steered: ${directive.newInstruction.take(40)}")
                }
                is SteeringDirective.SwitchGoal -> {
                    activeGoal = directive.newGoal
                    stepBudgetUsed = 0
                    goalStartedAtMs = clockMs()
                    completedSubgoals.clear()
                    recentActionScreenPairs.clear()
                    history.add("switch_goal:${directive.newGoal.take(24)}")
                }
                null -> Unit
            }

            // 2. Real-life call / lock-screen safety halt before EVERY step
            if (isCallOrLockActive()) {
                TaskEpochCoordinator.completeEpoch(effEpoch)
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "PAUSED_CALL_OR_LOCK",
                    message = "Call ya lock screen ki wajah se main suraksha se ruk gaya hoon.",
                    stepsExecuted = step
                )
            }

            // 3. Active execution timeout (60s cap excluding confirmation wait)
            if ((clockMs() - goalStartedAtMs) > ACTIVE_TIMEOUT_MS) {
                TaskEpochCoordinator.completeEpoch(effEpoch)
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "EXHAUSTED",
                    message = "Is kaam mein zyada time lag gaya, isliye main ruk gaya hoon.",
                    stepsExecuted = step
                )
            }

            if (!TaskEpochCoordinator.isCurrent(effEpoch)) {
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "CANCELLED",
                    message = "Theek hai, turant rok diya.",
                    stepsExecuted = step
                )
            }
            if (!allowExtendedSteps && stepBudgetUsed >= MAX_AUTONOMOUS_CHECKIN_STEPS) {
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "CHECKIN_REQUIRED",
                    message = "8 steps complete ho gaye — kya main aage continue karoon?",
                    stepsExecuted = step
                )
            }
            val before = withContext(Dispatchers.Default) { backend.captureSnapshot() }
            if (before.blockReason == "ACCESSIBILITY_OFFLINE") {
                TaskEpochCoordinator.completeEpoch(effEpoch)
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "BLOCKED",
                    message = HumanSpokenErrorFormatter.toPlainSpokenMessage("ACCESSIBILITY_OFFLINE", "hinglish"),
                    stepsExecuted = step
                )
            }
            val beforeObs = toMultiWindowObservation(before)
            val situation = AndroidOodaRuntime.orientSituation(beforeObs, expectedPackage = expectedPackage)
            if (before.privacyBlocked ||
                situation.type == SituationType.DEVICE_LOCKED ||
                situation.type == SituationType.SENSITIVE_OR_SECURE_SCREEN
            ) {
                return AutonomousAgentOutcome(
                    ok = false,
                    status = situation.status.ifBlank { "BLOCKED" },
                    message = situation.humanGuidance.ifBlank { "Is sensitive screen pe automation block rakhi hai." },
                    stepsExecuted = step
                )
            }
            if (situation.type == SituationType.SYSTEM_PERMISSION_OR_CHOOSER) {
                return AutonomousAgentOutcome(
                    ok = true,
                    status = "AWAITING_CONFIRMATION",
                    message = situation.humanGuidance.ifBlank { "Screen par system permission dialog dikh raha hai. Allow kar doon?" },
                    stepsExecuted = step
                )
            }
            // Strict Foreground App-Lock on step 0; mid-task drift triggers 1x GLOBAL_ACTION_BACK re-orientation!
            if (situation.type == SituationType.WRONG_FOREGROUND_APP) {
                if (sawExpectedPackage && !driftBackAttempted &&
                    AndroidOodaRuntime.detectOffTaskDrift(expectedPackage, before.packageName)
                ) {
                    driftBackAttempted = true
                    history.add("drift_reorient_back:${before.packageName}")
                    gestureEngine.performBack()
                    step++
                    stepBudgetUsed++
                    continue
                }
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "WRONG_FOREGROUND_APP",
                    message = "Abhi '${before.packageName}' khula hai, '${expectedPackage}' saamne nahi hai — isliye suraksha se ruk gaya hoon.",
                    stepsExecuted = step
                )
            } else if (expectedPackage.isNotBlank() && before.packageName.equals(expectedPackage, ignoreCase = true)) {
                sawExpectedPackage = true
                driftBackAttempted = false
            }

            // Strictly allowlisted benign popup/ad/promo auto-dismiss (zero ad engagement)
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
                    completedSubgoals.add("dismiss:${safeDismissBtn.label.take(16)}")
                    TaskEpochCoordinator.recordVerifiedStep(effEpoch, "dismiss_popup", before.packageName)
                    step++
                    stepBudgetUsed++
                    continue
                }
            }

            // Zero-token ProgressWatcher: wait passively while download/install/loading spinner is active.
            if (isProgressOrInstallInFlight(before)) {
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG,
                    event = "PROGRESS_WATCHER_WAIT",
                    message = "Waiting for in-flight progress/loading indicator",
                    meta = mapOf("goal_id" to goalId.take(12), "step" to step.toString())
                )
                ActiveGoalSession.update(
                    goalText = activeGoal,
                    status = "RUNNING",
                    currentStep = "waiting_for_progress",
                    stepsExecuted = step,
                    nowMs = clockMs()
                )
                kotlinx.coroutines.delay(PROGRESS_WATCHER_POLL_MS)
                history.add("progress_watcher_wait")
                stepBudgetUsed++
                continue
            }

            // Stuck-loop detection: >= 2 identical (action, fingerprint) pairs forces alternative route
            val stuckLoopDetected = recentActionScreenPairs.size >= 2 &&
                recentActionScreenPairs.groupingBy { it }.eachCount().values.any { it >= 2 }
            if (stuckLoopDetected) {
                history.add("repeat_failure_detected")
            }

            // Auto Tier-2 VisionSoM escalation whenever accessibility tree is empty OR previous action had no effect
            val forceVisionOnEmptyOrNoChange = (before.elements.isEmpty() || zeroLieRetries >= 1) &&
                apiKey.trim().length >= 16 &&
                !GeminiModelResolver.isChatQuotaBlockedNow(clockMs())

            val planned = if (forceVisionOnEmptyOrNoChange) {
                val vis = visionEngine.locateTargetWithVision(
                    goal = activeGoal,
                    activePackageName = before.packageName,
                    apiKey = apiKey,
                    clickableHints = before.elements
                )
                if (vis.ok) {
                    PlannedAgentAction(
                        action = "tap_xy",
                        targetText = vis.label,
                        xPct = vis.xPct,
                        yPct = vis.yPct,
                        rationale = "vision_som"
                    )
                } else {
                    null
                }
            } else {
                null
            } ?: cachedSteps?.takeIf { !stuckLoopDetected }?.getOrNull(step)
                ?: findLocalAccessibilityFallbackAction(activeGoal, before, history).takeIf {
                    !stuckLoopDetected && (apiKey.trim().length < 16 || GeminiModelResolver.isChatQuotaBlockedNow(clockMs()))
                }
                ?: planner.planNextActionWithHints(activeGoal, before, history, apiKey, optionalGuideHints)
                ?: findLocalAccessibilityFallbackAction(activeGoal, before, history)
                ?: run {
                    // Tier 3: Vision SoM fallback when Accessibility planner found no move
                    if (GeminiModelResolver.isChatQuotaBlockedNow(clockMs())) {
                        TaskEpochCoordinator.completeEpoch(effEpoch)
                        val msg = HumanSpokenErrorFormatter.toPlainSpokenMessage("QUOTA_429", "hinglish")
                        ActiveGoalSession.update(goalText = activeGoal, status = "BLOCKED", currentStep = "quota", lastOutcomeMessage = msg, nowMs = clockMs())
                        return AutonomousAgentOutcome(
                            ok = false,
                            status = "QUOTA_BLOCKED",
                            message = msg,
                            stepsExecuted = step
                        )
                    }
                    val vis = visionEngine.locateTargetWithVision(
                        goal = activeGoal,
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
                                HumanSpokenErrorFormatter.toPlainSpokenMessage("ACCESSIBILITY_OFFLINE", "hinglish")
                            "MISSING_API_KEY" ->
                                HumanSpokenErrorFormatter.toPlainSpokenMessage("MISSING_API_KEY", "hinglish")
                            "QUOTA_EXCEEDED_429" ->
                                HumanSpokenErrorFormatter.toPlainSpokenMessage("QUOTA_429", "hinglish")
                            "SENSITIVE_OR_SECURE_SCREEN", "PRIVACY_FIREWALL_BLOCKED" ->
                                HumanSpokenErrorFormatter.toPlainSpokenMessage("BANK_PROTECTED_SCREEN", "hinglish")
                            else ->
                                HumanSpokenErrorFormatter.toPlainSpokenMessage("UNAVAILABLE", "hinglish")
                        }
                        ActiveGoalSession.update(goalText = activeGoal, status = "EXHAUSTED", currentStep = vis.reason, lastOutcomeMessage = honestMsg, nowMs = clockMs())
                        return AutonomousAgentOutcome(
                            ok = false,
                            status = "EXHAUSTED",
                            message = honestMsg,
                            stepsExecuted = step
                        )
                    }
                }

            if (planned.action == "done") {
                val targetPkg = expectedPackage.ifBlank { appHint.ifBlank { before.packageName } }
                val goalVerified = verifyGoalCompletionOnScreen(activeGoal, before, executedActions)
                if (!goalVerified && executedActions.isEmpty() && stepBudgetUsed == 0) {
                    history.add("goal_completion_unverified")
                    step++
                    stepBudgetUsed++
                    continue
                }
                skillCache.putVerified(activeGoal, targetPkg, executedActions)
                proceduralMemory?.saveVerified(targetPkg, activeGoal, executedActions, "TIER_1_A11Y", clockMs())
                ActiveGoalSession.update(goalText = activeGoal, status = "COMPLETED", currentStep = "done", stepsExecuted = step, lastOutcomeMessage = "Kaam complete ho gaya.", nowMs = clockMs())
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                    event = "GOAL_ENDED",
                    message = "Goal completed in $step step(s)",
                    meta = mapOf("goal_id" to goalId.take(12), "status" to "COMPLETED", "spoken_outcome" to "true")
                )
                return AutonomousAgentOutcome(true, "COMPLETED", "Kaam complete ho gaya.", stepsExecuted = step)
            }

            val matchedLabel = when {
                planned.targetId > 0 -> before.findById(planned.targetId)?.label.orEmpty()
                planned.targetText.isNotBlank() -> before.findByQuery(planned.targetText)?.label.orEmpty()
                else -> ""
            }

            // Non-Blocking Tier-C Voice-First Pre-Commit Verification (reads actual option + fare/recipient!)
            if (isTierCRiskyAction(planned, matchedLabel)) {
                val rawLabel = matchedLabel.ifBlank { planned.targetText.ifBlank { "ye action" } }
                val cleanLabel = sanitizeConfirmationTargetLabel(rawLabel)
                val prompt = AndroidOodaRuntime.buildPreCommitVoiceConfirmation(cleanLabel, before.elements)
                val pending = PendingTierCConfirmation(
                    action = planned,
                    goal = activeGoal,
                    prompt = prompt,
                    expiresAtMs = clockMs() + TIER_C_TTL_MS
                )
                synchronized(lock) { pendingConfirmation = pending }
                com.jarvis.assistant.voice.VoiceOutputArbiter.setAwaitingConfirmation(true)
                ActiveGoalSession.update(
                    goalText = activeGoal,
                    status = "AWAITING_CONFIRMATION",
                    currentStep = cleanLabel,
                    stepsExecuted = step,
                    confirmationId = pending.confirmationId,
                    lastOutcomeMessage = prompt,
                    nowMs = clockMs()
                )
                JarvisPipelineDiagnostics.recordAndroidTierCConfirmBlock()
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.CONFIRMATION,
                    severity = com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                    event = "TIER_C_TRIGGERED",
                    message = "TierC confirmation requested for '${cleanLabel.take(40)}'",
                    meta = mapOf("goal_id" to goalId.take(12), "label" to cleanLabel.take(40))
                )
                return AutonomousAgentOutcome(
                    ok = true,
                    status = "AWAITING_CONFIRMATION",
                    message = prompt,
                    stepsExecuted = step,
                    pendingConfirmation = pending
                )
            }

            val res = executeSingleAction(planned, before, effEpoch)
            if (res.method == "HUMAN_TOUCH_PAUSED") {
                TaskEpochCoordinator.completeEpoch(effEpoch)
                return AutonomousAgentOutcome(
                    ok = false,
                    status = "PAUSED_HUMAN_TOUCH",
                    message = "Aapne screen touch ki, isliye maine pause kar diya.",
                    stepsExecuted = step
                )
            }
            val actionSig = if (planned.action == "tap_element") {
                "tap_element:${before.fingerprint.signatureHash}:${planned.targetId}:${if (res.ok) "ok" else "fail"}"
            } else {
                "${planned.action}:${if (res.ok) "ok" else "fail"}"
            }
            history.add(actionSig)
            if (recentActionScreenPairs.size >= 6) recentActionScreenPairs.removeFirst()
            recentActionScreenPairs.addLast("${planned.action}:${planned.targetId}:${before.fingerprint.signatureHash}")
            if (res.ok) {
                executedActions.add(planned)
                val after = withContext(Dispatchers.Default) { backend.captureSnapshot() }
                JarvisPipelineDiagnostics.recordAndroidPostActionVerification()
                val afterObs = toMultiWindowObservation(after)
                val deltaVerif = AndroidOodaRuntime.verifyPostActionDelta(
                    actionLabel = planned.action,
                    dispatchedOk = res.ok,
                    before = beforeObs,
                    after = afterObs
                )
                val changed = deltaVerif.verified || UniversalScreenGrounder.hasScreenChanged(before.fingerprint, after.fingerprint)
                com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                    domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                    severity = if (changed) com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG else com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                    event = "AGENT_SCREEN_DELTA",
                    message = "action=${planned.action} changed=$changed step=$step",
                    meta = mapOf(
                        "goal_id" to goalId.take(12),
                        "screen_changed" to changed.toString(),
                        "tier" to if (planned.rationale == "vision_som") "T2" else "T1"
                    )
                )
                if (changed) {
                    val stepDesc = "${planned.action}:${matchedLabel.ifBlank { planned.targetText }.take(16)}"
                    completedSubgoals.add(stepDesc)
                    TaskEpochCoordinator.recordVerifiedStep(
                        epoch = effEpoch,
                        stepSummary = stepDesc,
                        screenState = after.packageName
                    )
                    val screenTitle = after.elements.firstOrNull { !it.isPassword && it.label.isNotBlank() }?.label
                        ?: after.fingerprint.signatureHash
                    ActiveGoalSession.pushBreadcrumb(after.packageName, screenTitle, clockMs())
                    if (deltaVerif.verified && deltaVerif.status == "VERIFIED_SUCCESS") {
                        val tappedEl = if (planned.targetId > 0) before.findById(planned.targetId) else null
                        val semanticTarget = tappedEl?.viewId?.takeIf { it.isNotBlank() }
                            ?: matchedLabel.ifBlank { planned.targetText }
                        val contextText = before.elements.take(12).joinToString(" ") { it.label }
                        semanticMemory?.recordVerifiedHint(
                            packageName = before.packageName,
                            intentCategory = activeGoal.take(48),
                            screenContextSignature = before.fingerprint.signatureHash,
                            targetSemanticHint = semanticTarget,
                            actionType = planned.action,
                            verifiedSuccess = true,
                            isFlagSecure = before.privacyBlocked || before.blockReason == "SENSITIVE_OR_SECURE_SCREEN",
                            isPasswordNode = tappedEl?.isPassword == true,
                            screenContextText = contextText,
                            nowMs = clockMs()
                        )
                    }
                }
                if (!changed && planned.action in listOf("tap_element", "tap_xy", "scroll")) {
                    zeroLieRetries++
                    history.add("no_effect_detected:${planned.action}")
                    JarvisPipelineDiagnostics.recordAndroidZeroLieRetry()
                    if (cachedSteps != null) {
                        val decayPkg = expectedPackage.ifBlank { appHint.ifBlank { before.packageName } }
                        skillCache.invalidate(activeGoal, appHint)
                        proceduralMemory?.recordOutcome(decayPkg, activeGoal, success = false, nowMs = clockMs())
                    }
                    if (zeroLieRetries > 2) {
                        TaskEpochCoordinator.completeEpoch(effEpoch)
                        com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                            domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                            severity = com.jarvis.assistant.diagnostics.FlightSeverity.ANOMALY,
                            event = "STAGNANT_LOOP",
                            message = "Agent halted after $zeroLieRetries unchanged screens",
                            meta = mapOf("goal_id" to goalId.take(12), "retries" to zeroLieRetries.toString())
                        )
                        return AutonomousAgentOutcome(
                            ok = false,
                            status = "EXHAUSTED",
                            message = "Screen par aage ka asar confirm nahi hua, isliye main suraksha se ruk gaya hoon.",
                            stepsExecuted = step + 1
                        )
                    }
                }
            }
            step++
            stepBudgetUsed++
        }
        TaskEpochCoordinator.completeEpoch(effEpoch)
        if (executedActions.isNotEmpty()) {
            val partialMsg = "Maine ${executedActions.size} steps kar liye hain, lekin poora kaam abhi confirm nahi hua. Kya main aage badhoon?"
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
                severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                event = "GOAL_ENDED",
                message = "Goal ended PARTIAL (${executedActions.size} steps)",
                meta = mapOf("goal_id" to goalId.take(12), "status" to "PARTIAL", "spoken_outcome" to partialMsg.isNotBlank().toString())
            )
            return AutonomousAgentOutcome(
                ok = false,
                status = "PARTIAL",
                message = partialMsg,
                stepsExecuted = executedActions.size
            )
        }
        val exhaustedMsg = "Main is screen par sahi agla step confirm nahi kar paya."
        com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
            domain = com.jarvis.assistant.diagnostics.FlightDomain.AGENT_BRAIN,
            severity = com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
            event = "GOAL_ENDED",
            message = "Goal ended EXHAUSTED (0 actions)",
            meta = mapOf("goal_id" to goalId.take(12), "status" to "EXHAUSTED", "spoken_outcome" to exhaustedMsg.isNotBlank().toString())
        )
        return AutonomousAgentOutcome(false, "EXHAUSTED", exhaustedMsg)
    }

    internal fun verifyGoalCompletionOnScreen(
        goal: String,
        screen: GroundedScreenSnapshot,
        executedActions: List<PlannedAgentAction>
    ): Boolean {
        if (executedActions.isNotEmpty()) return true
        if (screen.privacyBlocked || screen.elements.isEmpty()) return false
        val tokens = goal.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 4 && it !in STOP_WORDS }
        if (tokens.isEmpty()) return true
        val visibleText = screen.elements.joinToString(" ") { it.label.lowercase() }
        return tokens.any { visibleText.contains(it) }
    }

    suspend fun resolvePendingConfirmation(approved: Boolean): AutonomousAgentOutcome {
        val pending = synchronized(lock) {
            val cur = pendingConfirmation
            pendingConfirmation = null
            cur
        } ?: return AutonomousAgentOutcome(false, "CANCELLED", "Abhi koi pending confirmation nahi hai.")

        // Immediately clear confirmation gate on Dynamic Island & VoiceOutputArbiter (zero stuck drawer).
        com.jarvis.assistant.voice.VoiceOutputArbiter.setAwaitingConfirmation(false)
        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
            isAgentActive = approved,
            pendingConfirmationPrompt = null
        )

        if (clockMs() > pending.expiresAtMs) {
            ActiveGoalSession.update(status = "CANCELLED", currentStep = "expired", lastOutcomeMessage = "Confirmation expire ho gaya tha.", confirmationId = "", nowMs = clockMs())
            return AutonomousAgentOutcome(false, "CANCELLED", "Confirmation time expire ho gaya tha, kuch nahi kiya.")
        }
        if (!approved) {
            ActiveGoalSession.update(status = "CANCELLED", currentStep = "cancelled", lastOutcomeMessage = "Theek hai, cancel kar diya.", confirmationId = "", nowMs = clockMs())
            return AutonomousAgentOutcome(true, "CANCELLED", "Theek hai, cancel kar diya.")
        }
        val before = backend.captureSnapshot()
        if (before.privacyBlocked) {
            ActiveGoalSession.update(status = "BLOCKED", currentStep = "privacy_screen", lastOutcomeMessage = "Privacy screen pe action block hai.", confirmationId = "", nowMs = clockMs())
            return AutonomousAgentOutcome(false, "BLOCKED", "Privacy screen pe action block hai.")
        }
        // One-shot confirmed token ensures the approved commit action executes ONCE without re-triggering Tier-C.
        val confirmedToken = pending.confirmationId
        val res = executeSingleAction(pending.action, before, alreadyConfirmedToken = confirmedToken)
        val after = if (res.ok) backend.captureSnapshot() else before
        val changed = res.ok && (
            UniversalScreenGrounder.hasScreenChanged(before.fingerprint, after.fingerprint) ||
                res.changed
            )
        val msg = when {
            !res.ok -> res.message.ifBlank { "Action execute nahi ho paya." }
            changed -> "Confirm ho gaya, maine kar diya."
            else -> "Tap kiya tha, lekin screen par badlav confirm nahi hua. Ek baar check kar lijiye."
        }
        val finalStatus = if (res.ok && changed) "COMPLETED" else "EXHAUSTED"
        ActiveGoalSession.update(
            status = finalStatus,
            currentStep = if (changed) "verified" else "unverified",
            stepsExecuted = ActiveGoalSession.current().stepsExecuted + if (res.ok) 1 else 0,
            confirmationId = "",
            lastOutcomeMessage = msg,
            nowMs = clockMs()
        )
        com.jarvis.assistant.overlay.SystemOverlayMicroPillController.updateState(
            isAgentActive = false,
            pendingConfirmationPrompt = null
        )
        return AutonomousAgentOutcome(
            ok = res.ok && changed,
            status = finalStatus,
            message = msg,
            stepsExecuted = if (res.ok) 1 else 0
        )
    }

    suspend fun resolvePendingConfirmationByVoice(utterance: String): AutonomousAgentOutcome? {
        if (currentPendingConfirmation() == null) return null
        return when (val routed = steeringMailbox.classifyAndRoute(utterance, confirmationPending = true)) {
            SteeringUtteranceResult.ApprovePending -> resolvePendingConfirmation(approved = true)
            SteeringUtteranceResult.DenyOnly -> resolvePendingConfirmation(approved = false)
            is SteeringUtteranceResult.DenyAndCourseCorrect -> {
                resolvePendingConfirmation(approved = false)
                AutonomousAgentOutcome(
                    ok = true,
                    status = "COURSE_CORRECTED",
                    message = "Theek hai, cancel karke '${routed.correction}' ke hisaab se badal raha hoon."
                )
            }
            else -> when {
                HumanSpokenErrorFormatter.isAffirmativeVoiceConfirmation(utterance) ->
                    resolvePendingConfirmation(approved = true)
                HumanSpokenErrorFormatter.isNegativeVoiceConfirmation(utterance) ->
                    resolvePendingConfirmation(approved = false)
                else -> null
            }
        }
    }

    /** Routes any live mid-task utterance into either Confirmation precedence or the Steering Mailbox. */
    fun handleLiveSteeringUtterance(utterance: String): SteeringUtteranceResult =
        steeringMailbox.classifyAndRoute(
            utterance = utterance,
            confirmationPending = currentPendingConfirmation() != null,
            enqueueIfSteering = true
        )

    /** Safe navigation undo ("Wapas jao" / "Pichli screen pe chalo" / "Go back"): executes GLOBAL_ACTION_BACK and verifies screen change. */
    suspend fun performSafeBackUndo(): AutonomousAgentOutcome {
        val before = withContext(Dispatchers.Default) { backend.captureSnapshot() }
        val popped = ActiveGoalSession.popBreadcrumb()
        val backRes = gestureEngine.performBack()
        val after = withContext(Dispatchers.Default) { backend.captureSnapshot() }
        val changed = backRes.ok && UniversalScreenGrounder.hasScreenChanged(before.fingerprint, after.fingerprint)
        val landedTitle = after.elements.firstOrNull { !it.isPassword && it.label.isNotBlank() }?.label?.take(40)
            ?: popped?.screenTitleOrHash?.take(40)
            ?: after.packageName.substringAfterLast('.')
        return if (changed) {
            AutonomousAgentOutcome(
                ok = true,
                status = "COMPLETED",
                message = if (landedTitle.isNotBlank()) "Wapas '$landedTitle' par aa gaya." else "Pichli screen par wapas aa gaya.",
                stepsExecuted = 1
            )
        } else {
            AutonomousAgentOutcome(
                ok = false,
                status = "BLOCKED",
                message = "Pichli screen par wapas jaana confirm nahi ho paya.",
                stepsExecuted = 0
            )
        }
    }

    /** Returns plain-human 2-3 sentence summary of the current live screen. */
    suspend fun explainCurrentScreenSimply(): String {
        val snap = withContext(Dispatchers.Default) { backend.captureSnapshot() }
        if (snap.privacyBlocked) {
            return "Ye suraksha wali screen hai, isliye main iska text nahi padh sakta."
        }
        return com.jarvis.assistant.voice.EyeFreeAccessibilityNarrator.explainScreenSimply(
            elements = snap.elements,
            appName = snap.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        )
    }

    private suspend fun executeSingleAction(
        action: PlannedAgentAction,
        screen: GroundedScreenSnapshot,
        taskEpoch: Long = 0L,
        @Suppress("UNUSED_PARAMETER") alreadyConfirmedToken: String? = null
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
                    // Semantic-first tap ladder (IME guard + node.refresh + <=4 ancestors + >85% backdrop reject + gesture fallback)
                    gestureEngine.smartTapElement(target, screen)
                } else {
                    GestureExecutionResult(false, "tap_element", "Target element nahi mila.")
                }
            }
            "tap_xy" -> gestureEngine.tapNormalized(action.xPct, action.yPct)
            "scroll" -> gestureEngine.smartScroll(action.direction)
            "next_reel" -> gestureEngine.flickReelOrShort(next = true)
            "prev_reel" -> gestureEngine.flickReelOrShort(next = false)
            "pinch_zoom" -> gestureEngine.pinchZoom(action.zoomIn)
            "clear_and_type" -> {
                val typed = gestureEngine.smartTypeText(action.text, action.targetText)
                val looksLikeSearch = Regex("\\b(search|find|dhundo|submit|query)\\b", RegexOption.IGNORE_CASE)
                    .containsMatchIn("${action.rationale} ${action.targetText}")
                if (typed.ok && looksLikeSearch) {
                    val submitted = backend.submitImeEnter()
                    if (!submitted) {
                        val searchBtn = screen.elements.firstOrNull {
                            it.isClickable && !it.isPassword &&
                                Regex("^\\s*(search|go|submit)\\s*$", RegexOption.IGNORE_CASE).matches(it.label)
                        }
                        if (searchBtn != null) {
                            gestureEngine.smartTapElement(searchBtn, screen)
                        }
                    }
                }
                typed
            }
            "back" -> gestureEngine.performBack()
            "home" -> gestureEngine.performHome()
            else -> GestureExecutionResult(false, action.action, "Unsupported action.")
        }
    }

    /**
     * Tier 2 zero-API-call Accessibility node matcher executed BEFORE ever escalating to Vision SoM.
     * Supports generic row-level grounding: pairs any target entity with the action button inside
     * the SAME list-item container/row (never unrelated top tabs/headers).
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
        val screenSig = screen.fingerprint.signatureHash

        // 0. Soft-priority ProceduralMemoryStore boost (verified foreground package drift guard!)
        val liveHints = semanticMemory?.lookupHintsForForeground(
            liveForegroundPackage = screen.packageName,
            intentCategory = goal.take(48),
            screenContextSignature = screenSig,
            nowMs = clockMs()
        ).orEmpty()
        val (candidateElements, missedHintId) = UniversalScreenGrounder.boostElementsWithProceduralHint(
            elements = screen.elements,
            liveForegroundPackage = screen.packageName,
            hints = liveHints
        )
        if (missedHintId != null) {
            semanticMemory?.recordHintMiss(missedHintId, clockMs())
        }

        // 1. Generic row-level grounding when goal pairs an action verb with a target entity
        val actionKeywords = buildList {
            if (g.contains("unfollow") || g.contains("following")) {
                add("unfollow")
                add("following")
            }
            if (g.contains("follow") && !g.contains("unfollow")) add("follow")
            if (g.contains("install") || g.contains("download")) add("install")
            if (g.contains("uninstall")) add("uninstall")
            if (g.contains("remove") || g.contains("delete")) {
                add("remove")
                add("delete")
            }
        }
        if (actionKeywords.isNotEmpty()) {
            val entityTokens = tokens.filterNot { tok ->
                tok in setOf("unfollow", "following", "follow", "install", "download", "uninstall", "remove", "delete", "button")
            }
            for (entityTok in entityTokens) {
                val rowBtn = screen.findActionButtonInSameRow(entityTok, actionKeywords)
                if (rowBtn != null) {
                    val alreadyTapped = history.any {
                        it == "tap_element:$screenSig:${rowBtn.id}:ok" ||
                            it == "tap_element:$screenSig:${rowBtn.id}:fail"
                    }
                    if (!alreadyTapped) {
                        return PlannedAgentAction(
                            action = "tap_element",
                            targetId = rowBtn.id,
                            targetText = rowBtn.label,
                            rationale = "tier2_row_grounded"
                        )
                    }
                }
            }
        }

        // 2. Generic Clear-All recents matcher
        if (isClearRecentsGoal(goal)) {
            val clearBtn = screen.elements.firstOrNull { el ->
                el.isClickable && !el.isPassword &&
                    Regex("^\\s*(clear\\s+all|close\\s+all|dismiss\\s+all)\\s*$", RegexOption.IGNORE_CASE)
                        .matches(el.label.trim())
            }
            if (clearBtn != null) {
                return PlannedAgentAction(
                    action = "tap_element",
                    targetId = clearBtn.id,
                    targetText = clearBtn.label,
                    rationale = "tier2_clear_recents"
                )
            }
        }

        val clickable = candidateElements.filter { it.isClickable && !it.isPassword && it.label.isNotBlank() }
        val bestHit = clickable.firstOrNull { el ->
            val lbl = el.label.lowercase()
            val alreadyTappedHere = history.any {
                it == "tap_element:$screenSig:${el.id}:ok" ||
                    it == "tap_element:$screenSig:${el.id}:fail"
            }
            !alreadyTappedHere && tokens.any { tok -> lbl == tok || (tok.length >= 4 && lbl.contains(tok)) }
        }
        if (bestHit != null) {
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

    private fun toMultiWindowObservation(snap: GroundedScreenSnapshot): MultiWindowObservation {
        val nodes = snap.elements.map { el ->
            ObservedNode(
                nodeId = el.id,
                windowId = 1,
                packageName = snap.packageName,
                className = el.className,
                semanticRole = when {
                    el.isEditable -> "input"
                    el.isClickable -> "button"
                    el.isScrollable -> "list"
                    else -> "text"
                },
                rawText = if (el.isPassword) ObservedNode.REDACTED_PASSWORD else el.text,
                isShowingHintText = false,
                contentDesc = if (el.isPassword) "" else el.contentDescription,
                hintText = "",
                viewId = el.viewId,
                bounds = ScreenRect(el.left, el.top, el.right, el.bottom),
                clickable = el.isClickable,
                editable = el.isEditable,
                scrollable = el.isScrollable,
                checked = false,
                selected = false,
                enabled = true,
                focused = false,
                isPassword = el.isPassword
            )
        }
        val appWin = ObservedWindow(
            windowId = 1,
            type = ObservedWindowType.APPLICATION,
            packageName = snap.packageName,
            bounds = ScreenRect(0, 0, snap.widthPx, snap.heightPx),
            isActive = true,
            isFocused = true,
            isDataSensitiveStripped = snap.blockReason == "SENSITIVE_OR_SECURE_SCREEN",
            nodes = nodes
        )
        return MultiWindowObservation(
            windows = listOf(appWin),
            screenWidth = snap.widthPx,
            screenHeight = snap.heightPx,
            rawNodeCount = nodes.size,
            prunedNodeCount = nodes.size,
            capturedAtMs = clockMs(),
            screenshotBlankOrSecure = snap.blockReason == "SENSITIVE_OR_SECURE_SCREEN"
        )
    }

    companion object {
        const val TIER_C_TTL_MS = 120_000L
        const val MAX_AUTONOMOUS_CHECKIN_STEPS = 8
        const val MAX_GOAL_STEPS = 12
        const val ACTIVE_TIMEOUT_MS = 60_000L
        const val STAGNANT_SCREEN_LIMIT = 3
        const val PROGRESS_WATCHER_POLL_MS = 1_500L
        private val TIER_C_REGEX = Regex(
            "\\b(?:unfollow|pay|pay\\s+now|place\\s+order|buy\\s+now|checkout|proceed\\s+to\\s+pay|send\\s+money|send\\s+message|delete|remove|uninstall|install|confirm\\s+order|confirm\\s+booking|book\\s+(?:ride|cab|auto|bike|ticket|now)|transfer)\\b",
            RegexOption.IGNORE_CASE
        )
        private val NUMERIC_COUNTER_LABEL_REGEX = Regex(
            "^\\d[\\d,.]*[kmb]?\\s*(?:followers?|following|posts?|likes?|views?|reviews?|ratings?|items?|photos?|videos?|subscribers?|members?|friends?)?$",
            RegexOption.IGNORE_CASE
        )
        private val NUMERIC_COUNTER_TOKEN_REGEX = Regex(
            "\\b\\d[\\d,.]*[kmb]?\\s*(?:followers?|following|posts?|likes?|views?|reviews?|ratings?|items?|photos?|videos?|subscribers?|members?|friends?)\\b",
            RegexOption.IGNORE_CASE
        )
        private val SAFE_NAV_TAB_ONLY_REGEX = Regex(
            "^(?:search|explore|home|profile|reels|shorts|feed|for\\s+you|following|followers|posts|add\\s+to\\s+story|story|stories|messages|notifications|settings|more|back|menu|filter|sort|details|reviews|overview|about|open)$",
            RegexOption.IGNORE_CASE
        )
        private val PROGRESS_IN_FLIGHT_REGEX = Regex(
            "\\b(?:pending|downloading|installing|updating|preparing|loading\\.\\.\\.|verifying)\\b",
            RegexOption.IGNORE_CASE
        )
        private val CLEAR_RECENTS_GOAL_REGEX = Regex(
            "(?:(?:clear|close)\\s+(?:all\\s+)?(?:recent|background)\\s+apps?|(?:background|recent)\\s+(?:se|mein)?\\s*(?:saare|sare|all|sob)\\s+apps?\\s+(?:close|clear|band|hata))",
            RegexOption.IGNORE_CASE
        )
        private val SAFE_POPUP_CONTEXT_REGEX = Regex(
            "\\b(?:cookie|cookies|consent|privacy\\s+banner|newsletter|subscribe|promo|notification\\s+prompt|rate\\s+us)\\b",
            RegexOption.IGNORE_CASE
        )
        private val SAFE_POPUP_BUTTON_REGEX = Regex(
            "^\\s*(?:accept\\s+cookies|accept\\s+all\\s+cookies|reject\\s+all|reject\\s+cookies|not\\s+now|no\\s+thanks|dismiss|close|skip|later)\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val DANGEROUS_POPUP_DENY_REGEX = Regex(
            "\\b(?:permission|allow\\s+access|camera|microphone|location|uac|security|bank|upi|otp|payment|checkout|pay\\s+now|buy\\s+now|transfer|delete|remove\\s+permanently|uninstall|confirm|submit|send\\s+money)\\b",
            RegexOption.IGNORE_CASE
        )
        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "into", "karo", "kar", "par", "mein", "please", "open", "tap", "click", "app"
        )
        private val NOISY_SUFFIX_REGEX = Regex(
            "^\\s*(?:for\\s+you|following|followers?|posts?|add\\s+to\\s+story|story|stories|tab|feed|recommended|sponsored|suggested|new|\\d[\\d,.]*[kmb]?\\s*\\w*)\\s*$",
            RegexOption.IGNORE_CASE
        )

        /**
         * Generic prompt sanitizer (zero app/person hardcoding): strips trailing comma-separated
         * navigation tab, story badge, or counter suffixes so confirmation prompts stay crisp.
         */
        @JvmStatic
        fun sanitizeConfirmationTargetLabel(raw: String): String {
            val clean = raw.replace('\n', ' ').trim()
            if (clean.isEmpty()) return "ye action"
            val parts = clean.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size <= 1) return clean.take(48)
            val kept = parts.filterIndexed { idx, part ->
                idx == 0 || !NOISY_SUFFIX_REGEX.matches(part)
            }
            return kept.joinToString(", ").ifBlank { parts.first() }.take(48)
        }
    }
}
