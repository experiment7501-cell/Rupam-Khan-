package com.jarvis.assistant.macro

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.jarvis.assistant.JarvisAccessibilityService
import com.jarvis.assistant.automation.NativeDeviceController
import com.jarvis.assistant.context.ContextPrivacyFilter
import com.jarvis.assistant.data.ContactResolver
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.vision.ScreenVisionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume

data class AccessibilityScreenState(
    val packageName: String = "",
    val elementLabels: List<String> = emptyList(),
    val screenWidth: Int = 1080,
    val screenHeight: Int = 2400
) {
    val signature: String
        get() = "$packageName|${elementLabels.take(12).joinToString("|")}"

    fun matchesText(query: String): Boolean {
        val clean = query.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        if (packageName.lowercase(Locale.ROOT).contains(clean)) return true
        return elementLabels.any { it.lowercase(Locale.ROOT).contains(clean) }
    }
}

data class BackendActionOutcome(
    val success: Boolean,
    val message: String,
    val needsVisionFallback: Boolean = false
)

data class VisionLocatorResult(
    val found: Boolean,
    val xNormalized: Float = -1f,
    val yNormalized: Float = -1f,
    val verifiedPostCondition: Boolean = false,
    val summary: String = ""
)

data class StepExecutionResult(
    val success: Boolean,
    val attempts: Int,
    val verificationSummary: String,
    val usedVisionFallback: Boolean
)

/**
 * Abstracted execution backend enabling deterministic Robolectric testing of closed-loop
 * Accessibility-first verification, exponential backoff retries, and Vision fallback escalation.
 */
interface MacroStepBackend {
    suspend fun inspectAccessibilityScreen(): AccessibilityScreenState
    suspend fun launchApp(targetApp: String): BackendActionOutcome
    suspend fun resolveExpectedPackage(targetApp: String): String?
    suspend fun clickByAccessibilityText(query: String): BackendActionOutcome
    suspend fun tapNormalizedCoordinates(xNorm: Float, yNorm: Float): BackendActionOutcome
    suspend fun inputText(targetApp: String, targetQuery: String, payload: String): BackendActionOutcome
    suspend fun scrollScreen(direction: String): BackendActionOutcome
    suspend fun draftMessageWithoutSending(
        platform: String,
        recipient: String,
        phone: String,
        message: String
    ): BackendActionOutcome

    suspend fun sendMessageAfterConfirmation(
        platform: String,
        recipient: String,
        phone: String,
        message: String
    ): BackendActionOutcome

    suspend fun captureScreenshotBase64(): String?
    suspend fun locateOrVerifyWithVision(
        screenshotBase64: String,
        step: MacroStep,
        mode: String
    ): VisionLocatorResult
}

/**
 * Closed-Loop Sequential Step Executor:
 * - Executes each `MacroStep` via Accessibility / Native Android intents first.
 * - Verifies `expectedPostCondition` via Accessibility node inspection first (`<50ms`, zero cost).
 * - Waits with exponential backoff if an app is still loading.
 * - Escalates to Screenshot + `MacroPlannerProvider` Vision fallback ONLY when UI nodes are
 *   unlabelled/custom-rendered AND foreground app is NOT banking/UPI/auth (`ContextPrivacyFilter`).
 * - Retries failed or unverified steps up to `maxRetries` (default 2 retries = 3 total attempts).
 */
class MacroStepExecutor(
    private val backend: MacroStepBackend,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
    private val postActionSettleMs: Long = DEFAULT_POST_ACTION_SETTLE_MS
) {

    suspend fun executeStepClosedLoop(
        step: MacroStep,
        onAttemptChanged: (attempt: Int, statusText: String) -> Unit = { _, _ -> }
    ): StepExecutionResult {
        val totalAttempts = (maxRetries.coerceAtLeast(0)) + 1
        var usedVision = false
        var lastSummary = ""

        for (attempt in 1..totalAttempts) {
            if (attempt > 1) {
                val backoff = baseBackoffMs * (1L shl (attempt - 2))
                onAttemptChanged(attempt, "Retrying (${attempt - 1}/$maxRetries): ${step.buildCompactLabel()}")
                if (backoff > 0L) delay(backoff)
            } else {
                onAttemptChanged(attempt, step.buildCompactLabel())
            }

            val beforeState = runCatching { backend.inspectAccessibilityScreen() }
                .getOrDefault(AccessibilityScreenState())

            val outcome = executePrimaryAction(step)
            var actionSucceeded = outcome.success
            lastSummary = outcome.message

            // If Accessibility couldn't find an unlabelled/custom-rendered node on FIND_AND_TAP,
            // escalate to Vision fallback ONLY if foreground app is NOT banking/UPI/auth.
            if (!actionSucceeded &&
                step.actionType == MacroActionType.FIND_AND_TAP &&
                outcome.needsVisionFallback
            ) {
                val currentScreen = runCatching { backend.inspectAccessibilityScreen() }
                    .getOrDefault(beforeState)
                val sensitiveFg = ContextPrivacyFilter.isSensitivePackageOrApp(
                    currentScreen.packageName,
                    step.targetApp
                )
                if (!sensitiveFg) {
                    val screenshot = runCatching { backend.captureScreenshotBase64() }.getOrNull()
                    if (!screenshot.isNullOrBlank()) {
                        val vision = runCatching {
                            backend.locateOrVerifyWithVision(screenshot, step, "locate")
                        }.getOrNull()
                        if (vision != null && vision.found &&
                            vision.xNormalized in 0f..1000f &&
                            vision.yNormalized in 0f..1000f
                        ) {
                            usedVision = true
                            val tapOutcome = backend.tapNormalizedCoordinates(
                                vision.xNormalized,
                                vision.yNormalized
                            )
                            actionSucceeded = tapOutcome.success
                            lastSummary = if (tapOutcome.success) {
                                "Vision-assisted tap succeeded (${vision.summary.ifBlank { step.targetQuery }})"
                            } else {
                                tapOutcome.message
                            }
                        }
                    }
                }
            }

            if (!actionSucceeded) {
                continue
            }

            if (postActionSettleMs > 0L) {
                delay(postActionSettleMs)
            }

            val verified = verifyPostCondition(step, beforeState)
            if (verified.first) {
                return StepExecutionResult(
                    success = true,
                    attempts = attempt,
                    verificationSummary = verified.second.ifBlank { lastSummary },
                    usedVisionFallback = usedVision || verified.third
                )
            }
            lastSummary = verified.second.ifBlank { lastSummary }
        }

        return StepExecutionResult(
            success = false,
            attempts = totalAttempts,
            verificationSummary = lastSummary.ifBlank { "Step could not be verified after $totalAttempts attempts." },
            usedVisionFallback = usedVision
        )
    }

    private suspend fun executePrimaryAction(step: MacroStep): BackendActionOutcome {
        return when (step.actionType) {
            MacroActionType.OPEN_APP -> {
                val app = step.targetApp.ifBlank { step.targetQuery }
                backend.launchApp(app)
            }

            MacroActionType.FIND_AND_TAP -> {
                val query = step.targetQuery.ifBlank { step.payload }
                backend.clickByAccessibilityText(query)
            }

            MacroActionType.INPUT_TEXT -> {
                backend.inputText(step.targetApp, step.targetQuery, step.payload)
            }

            MacroActionType.SCROLL -> {
                val dir = step.targetQuery.ifBlank { "down" }
                backend.scrollScreen(dir)
            }

            MacroActionType.READ_SCREEN -> {
                val screen = backend.inspectAccessibilityScreen()
                if (ContextPrivacyFilter.isSensitivePackageOrApp(screen.packageName, step.targetApp)) {
                    BackendActionOutcome(
                        success = true,
                        message = "Screen reading skipped for privacy inside sensitive banking/UPI app."
                    )
                } else {
                    val summary = screen.elementLabels.take(10).joinToString(" | ")
                    BackendActionOutcome(
                        success = true,
                        message = if (summary.isBlank()) {
                            "Screen inspected (${screen.packageName.ifBlank { "active app" }})."
                        } else {
                            "Read screen: ${summary.take(240)}"
                        }
                    )
                }
            }

            MacroActionType.DRAFT_MESSAGE -> {
                backend.draftMessageWithoutSending(
                    platform = step.targetApp.ifBlank { "WhatsApp" },
                    recipient = step.resolvedRecipient.ifBlank { step.targetQuery },
                    phone = step.resolvedPhone,
                    message = step.payload
                )
            }

            MacroActionType.SEND_MESSAGE -> {
                backend.sendMessageAfterConfirmation(
                    platform = step.targetApp.ifBlank { "WhatsApp" },
                    recipient = step.resolvedRecipient.ifBlank { step.targetQuery },
                    phone = step.resolvedPhone,
                    message = step.payload
                )
            }

            MacroActionType.WAIT_FOR_UI -> {
                val waitTarget = step.expectedPostCondition.ifBlank { step.targetQuery.ifBlank { step.targetApp } }
                val polls = 6
                val pollStepMs = (baseBackoffMs / 2L).coerceAtLeast(50L)
                for (i in 0 until polls) {
                    val state = backend.inspectAccessibilityScreen()
                    if (waitTarget.isBlank() || state.matchesText(waitTarget)) {
                        return BackendActionOutcome(true, "UI ready: $waitTarget")
                    }
                    if (i < polls - 1) delay(pollStepMs)
                }
                BackendActionOutcome(false, "Timed out waiting for '$waitTarget'.")
            }
        }
    }

    private suspend fun verifyPostCondition(
        step: MacroStep,
        beforeState: AccessibilityScreenState
    ): Triple<Boolean, String, Boolean> {
        if (step.actionType == MacroActionType.READ_SCREEN || step.actionType == MacroActionType.WAIT_FOR_UI) {
            return Triple(true, "Verified via Accessibility.", false)
        }

        val expectedPkg = if (step.targetApp.isNotBlank()) {
            backend.resolveExpectedPackage(step.targetApp)
        } else {
            null
        }

        for (pass in 1..2) {
            val afterState = runCatching { backend.inspectAccessibilityScreen() }
                .getOrDefault(AccessibilityScreenState())

            if (matchesAccessibilityPostCondition(step, expectedPkg, beforeState, afterState)) {
                return Triple(
                    true,
                    "Verified via Accessibility (${afterState.packageName.ifBlank { step.targetApp.ifBlank { "UI updated" } }}).",
                    false
                )
            }
            if (pass == 1 && baseBackoffMs > 0L) {
                delay(baseBackoffMs)
            }
        }

        val latest = runCatching { backend.inspectAccessibilityScreen() }
            .getOrDefault(AccessibilityScreenState())
        val isSensitive = ContextPrivacyFilter.isSensitivePackageOrApp(latest.packageName, step.targetApp)
        val looksUnlabelled = latest.elementLabels.size <= 2
        if (!isSensitive && looksUnlabelled && step.expectedPostCondition.isNotBlank()) {
            val screenshot = runCatching { backend.captureScreenshotBase64() }.getOrNull()
            if (!screenshot.isNullOrBlank()) {
                val vision = runCatching {
                    backend.locateOrVerifyWithVision(screenshot, step, "verify")
                }.getOrNull()
                if (vision != null && vision.verifiedPostCondition) {
                    return Triple(
                        true,
                        "Verified via Screen Vision: ${vision.summary.ifBlank { step.expectedPostCondition }}",
                        true
                    )
                }
            }
        }

        return Triple(
            false,
            "Post-condition '${step.expectedPostCondition.ifBlank { step.targetApp }}' not yet verified.",
            false
        )
    }

    private fun matchesAccessibilityPostCondition(
        step: MacroStep,
        expectedPkg: String?,
        beforeState: AccessibilityScreenState,
        afterState: AccessibilityScreenState
    ): Boolean {
        val afterPkgLower = afterState.packageName.lowercase(Locale.ROOT)
        val expectedPkgLower = expectedPkg?.lowercase(Locale.ROOT).orEmpty()

        return when (step.actionType) {
            MacroActionType.OPEN_APP -> {
                if (expectedPkgLower.isNotBlank() && afterPkgLower == expectedPkgLower) return true
                val appToken = step.targetApp.trim().lowercase(Locale.ROOT)
                if (appToken.length >= 3 && (afterPkgLower.contains(appToken.replace(" ", "")) || afterState.matchesText(appToken))) {
                    return true
                }
                afterPkgLower.isNotBlank() && afterPkgLower != beforeState.packageName.lowercase(Locale.ROOT)
            }

            MacroActionType.DRAFT_MESSAGE,
            MacroActionType.SEND_MESSAGE -> {
                if (expectedPkgLower.isNotBlank() && afterPkgLower == expectedPkgLower) return true
                if (step.payload.isNotBlank() && afterState.matchesText(step.payload.take(20))) return true
                if (step.resolvedRecipient.isNotBlank() && afterState.matchesText(step.resolvedRecipient)) return true
                afterState.signature != beforeState.signature
            }

            MacroActionType.INPUT_TEXT -> {
                if (step.payload.isNotBlank() && afterState.matchesText(step.payload.take(24))) return true
                if (expectedPkgLower.isNotBlank() && afterPkgLower == expectedPkgLower) return true
                afterState.signature != beforeState.signature
            }

            MacroActionType.FIND_AND_TAP,
            MacroActionType.SCROLL -> {
                if (step.expectedPostCondition.isNotBlank() && afterState.matchesText(step.expectedPostCondition)) {
                    return true
                }
                afterState.signature != beforeState.signature
            }

            MacroActionType.READ_SCREEN,
            MacroActionType.WAIT_FOR_UI -> true
        }
    }

    companion object {
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_BASE_BACKOFF_MS = 600L
        const val DEFAULT_POST_ACTION_SETTLE_MS = 350L
    }
}

/**
 * Production Android implementation of `MacroStepBackend` reusing `NativeDeviceController`,
 * `JarvisAccessibilityService`, `ScreenVisionGate`, and the decoupled `MacroPlannerProvider`
 * for on-demand Vision fallback (zero direct Gemini SDK or REST coupling).
 */
class AndroidMacroStepBackend(
    private val appContext: Context,
    private val deviceController: NativeDeviceController = NativeDeviceController(appContext),
    private val plannerProvider: MacroPlannerProvider = MacroPlannerProviderRegistry.resolve(appContext)
) : MacroStepBackend {

    override suspend fun inspectAccessibilityScreen(): AccessibilityScreenState = withContext(Dispatchers.IO) {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return@withContext AccessibilityScreenState()
        val snap = runCatching { a11y.inspectCurrentScreen() }.getOrNull()
            ?: return@withContext AccessibilityScreenState(packageName = a11y.foregroundPackageName.orEmpty())
        val labels = snap.elements.mapNotNull { el ->
            val raw = el.text?.takeIf { it.isNotBlank() } ?: el.desc?.takeIf { it.isNotBlank() }
            if (raw.isNullOrBlank()) null
            else ContextPrivacyFilter.sanitizeTextSegment(
                raw = raw,
                isPasswordNode = el.password,
                resourceId = el.id.orEmpty(),
                contentDescription = el.desc.orEmpty()
            ).takeIf { it.isNotBlank() }
        }.distinct().take(45)
        AccessibilityScreenState(
            packageName = snap.packageName.orEmpty(),
            elementLabels = labels,
            screenWidth = snap.screenWidth.coerceAtLeast(1),
            screenHeight = snap.screenHeight.coerceAtLeast(1)
        )
    }

    override suspend fun launchApp(targetApp: String): BackendActionOutcome = withContext(Dispatchers.IO) {
        ScreenVisionGate.withAutomationGate("Macro: Opening $targetApp") {
            val (ok, msg) = deviceController.launchApp(targetApp)
            BackendActionOutcome(success = ok, message = msg)
        }
    }

    override suspend fun resolveExpectedPackage(targetApp: String): String? = withContext(Dispatchers.IO) {
        deviceController.resolvePackageForAppName(targetApp)
    }

    override suspend fun clickByAccessibilityText(query: String): BackendActionOutcome = withContext(Dispatchers.IO) {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return@withContext BackendActionOutcome(
                success = false,
                message = "JARVIS Accessibility Service is not enabled."
            )
        ScreenVisionGate.withAutomationGate("Macro: Tapping $query") {
            val res = a11y.clickByTextDetailed(query)
            BackendActionOutcome(
                success = res.success,
                message = res.message,
                needsVisionFallback = !res.success
            )
        }
    }

    override suspend fun tapNormalizedCoordinates(xNorm: Float, yNorm: Float): BackendActionOutcome =
        withContext(Dispatchers.IO) {
            val a11y = JarvisAccessibilityService.getInstance()
                ?: return@withContext BackendActionOutcome(false, "JARVIS Accessibility Service is not enabled.")
            ScreenVisionGate.withAutomationGate("Macro: Vision tap") {
                val res = a11y.tapAtCoordinates(xNorm, yNorm, true)
                BackendActionOutcome(res.success, res.message)
            }
        }

    override suspend fun inputText(
        targetApp: String,
        targetQuery: String,
        payload: String
    ): BackendActionOutcome = withContext(Dispatchers.IO) {
        val appLower = targetApp.trim().lowercase(Locale.ROOT)
        val queryLower = targetQuery.trim().lowercase(Locale.ROOT)

        if (appLower.contains("youtube") && (queryLower.contains("search") || queryLower.contains("play") || queryLower.isBlank())) {
            val (ok, msg) = ScreenVisionGate.withAutomationGate("Macro: YouTube $payload") {
                deviceController.searchAndPlayYouTube(payload)
            }
            return@withContext BackendActionOutcome(ok, msg)
        }

        if (appLower.contains("note") || appLower.contains("keep") || queryLower.contains("save note")) {
            val (ok, msg) = ScreenVisionGate.withAutomationGate("Macro: Saving note") {
                deviceController.saveExternalNote(
                    title = if (queryLower.contains("save note")) "JARVIS Task" else targetQuery.take(48),
                    content = payload,
                    preferredAppName = targetApp
                )
            }
            return@withContext BackendActionOutcome(ok, msg)
        }

        val a11y = JarvisAccessibilityService.getInstance()
            ?: return@withContext BackendActionOutcome(false, "JARVIS Accessibility Service is not enabled.")
        ScreenVisionGate.withAutomationGate("Macro: Typing text") {
            val shouldSubmit = queryLower.contains("search")
            val res = a11y.typeTextDetailed(payload, shouldSubmit, targetQuery.ifBlank { null })
            BackendActionOutcome(res.success, res.message)
        }
    }

    override suspend fun scrollScreen(direction: String): BackendActionOutcome = withContext(Dispatchers.IO) {
        val a11y = JarvisAccessibilityService.getInstance()
            ?: return@withContext BackendActionOutcome(false, "JARVIS Accessibility Service is not enabled.")
        ScreenVisionGate.withAutomationGate("Macro: Scrolling $direction") {
            val ok = a11y.performSwipe(direction.ifBlank { "down" }, 1)
            BackendActionOutcome(ok, if (ok) "Scrolled $direction." else "Scroll failed.")
        }
    }

    override suspend fun draftMessageWithoutSending(
        platform: String,
        recipient: String,
        phone: String,
        message: String
    ): BackendActionOutcome = withContext(Dispatchers.IO) {
        val resolved = resolvePhoneIfMissing(recipient, phone)
        val finalRecipient = resolved.first
        val finalPhone = resolved.second
        val cleanPlatform = platform.trim().lowercase(Locale.ROOT)

        ScreenVisionGate.withAutomationGate("Macro: Drafting message on $platform") {
            when {
                cleanPlatform.contains("whatsapp") || cleanPlatform == "wa" -> {
                    val digits = finalPhone.filter { it.isDigit() }
                    val intlDigits = if (digits.length == 10) "91$digits" else digits
                    val encoded = URLEncoder.encode(message, "UTF-8")
                    val uri = if (intlDigits.length >= 10) {
                        Uri.parse("https://api.whatsapp.com/send?phone=$intlDigits&text=$encoded")
                    } else {
                        Uri.parse("https://api.whatsapp.com/send?text=$encoded")
                    }
                    // Strictly DO NOT call armWhatsAppAutoSend — leaves draft ready for review
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        setPackage("com.whatsapp")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val launched = startBackgroundSafe(intent)
                    if (launched) {
                        BackendActionOutcome(true, "Drafted WhatsApp message for ${finalRecipient.ifBlank { finalPhone }}.")
                    } else {
                        val (ok, msg) = deviceController.launchApp("whatsapp")
                        BackendActionOutcome(ok, msg)
                    }
                }

                cleanPlatform.contains("sms") || cleanPlatform.contains("messages") -> {
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(finalPhone)}")).apply {
                        putExtra("sms_body", message)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val launched = startBackgroundSafe(intent)
                    BackendActionOutcome(
                        launched,
                        if (launched) "Drafted SMS for ${finalRecipient.ifBlank { finalPhone }}." else "Could not open SMS composer."
                    )
                }

                else -> {
                    val (launchOk, launchMsg) = deviceController.launchApp(platform.ifBlank { "WhatsApp" })
                    if (!launchOk) return@withAutomationGate BackendActionOutcome(false, launchMsg)
                    delay(700L)
                    val a11y = JarvisAccessibilityService.getInstance()
                    if (a11y != null && message.isNotBlank()) {
                        val typed = a11y.typeTextDetailed(message, false, null)
                        BackendActionOutcome(
                            true,
                            if (typed.success) "Drafted message in $platform." else "Opened $platform for drafting."
                        )
                    } else {
                        BackendActionOutcome(true, launchMsg)
                    }
                }
            }
        }
    }

    override suspend fun sendMessageAfterConfirmation(
        platform: String,
        recipient: String,
        phone: String,
        message: String
    ): BackendActionOutcome = withContext(Dispatchers.IO) {
        val resolved = resolvePhoneIfMissing(recipient, phone)
        val finalRecipient = resolved.first
        val finalPhone = resolved.second
        val normalizedPlatform = when (platform.trim().lowercase(Locale.ROOT)) {
            "whatsapp", "wa", "whatsapp business" -> "whatsapp"
            "telegram", "tg" -> "telegram"
            "instagram", "ig", "insta" -> "instagram"
            "facebook", "fb", "messenger" -> "facebook"
            "sms", "messages" -> "sms"
            else -> "whatsapp"
        }
        ScreenVisionGate.withAutomationGate("Macro: Sending message on $normalizedPlatform") {
            val grounded = deviceController.sendPlatformMessageGrounded(
                platform = normalizedPlatform,
                recipientName = finalRecipient,
                phoneNumber = finalPhone,
                message = message,
                mode = "auto"
            )
            BackendActionOutcome(grounded.ok, grounded.message)
        }
    }

    override suspend fun captureScreenshotBase64(): String? = withContext(Dispatchers.IO) {
        val a11y = JarvisAccessibilityService.getInstance() ?: return@withContext null
        val fgPkg = a11y.foregroundPackageName.orEmpty()
        if (ContextPrivacyFilter.isSensitivePackageOrApp(fgPkg, "")) {
            return@withContext null
        }
        withTimeoutOrNull(4_500L) {
            suspendCancellableCoroutine { cont ->
                a11y.captureScreenshotBase64(true) { base64, _, _, _ ->
                    if (cont.isActive) {
                        cont.resume(base64)
                    }
                }
            }
        }
    }

    override suspend fun locateOrVerifyWithVision(
        screenshotBase64: String,
        step: MacroStep,
        mode: String
    ): VisionLocatorResult = withContext(Dispatchers.IO) {
        val request = MacroVisionRequest(
            screenshotBase64 = screenshotBase64,
            prompt = MacroPromptContract.buildVisionPrompt(step, mode),
            targetApp = step.targetApp,
            targetQuery = step.targetQuery,
            expectedPostCondition = step.expectedPostCondition,
            mode = mode
        )
        val response = runCatching { plannerProvider.analyzeScreenVision(request) }.getOrNull()
            ?: return@withContext VisionLocatorResult(found = false)
        VisionLocatorResult(
            found = response.found,
            xNormalized = response.xNormalized,
            yNormalized = response.yNormalized,
            verifiedPostCondition = response.verifiedPostCondition,
            summary = response.summary
        )
    }

    private fun resolvePhoneIfMissing(recipient: String, phone: String): Pair<String, String> {
        if (phone.isNotBlank()) return recipient to phone
        val vault = JarvisVaultDatabase.getInstance(appContext)
        val match = if (recipient.isNotBlank()) {
            ContactResolver.resolve(recipient, vault.contacts.value, vault.contactAliases.value)
                .firstOrNull()?.contact
        } else {
            null
        }
        return if (match != null) {
            match.name to match.phone
        } else {
            recipient to recipient.filter { it.isDigit() || it == '+' }
        }
    }

    private fun startBackgroundSafe(intent: Intent): Boolean {
        val a11y = JarvisAccessibilityService.getInstance()
        if (a11y != null) {
            val started = runCatching {
                a11y.startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) return true
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val opts = ActivityOptions.makeBasic().apply {
                    setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                }
                appContext.startActivity(intent, opts.toBundle())
            } else {
                appContext.startActivity(intent)
            }
            true
        }.getOrDefault(false)
    }
}
