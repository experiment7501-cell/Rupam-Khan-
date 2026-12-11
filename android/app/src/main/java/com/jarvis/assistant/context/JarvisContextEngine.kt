package com.jarvis.assistant.context

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.data.ContactRecord
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.data.MemoryItem
import com.jarvis.assistant.data.MemoryRecallEngine
import com.jarvis.assistant.data.NavigationGuideItem
import com.jarvis.assistant.data.UnicodeFancyFontNormalizer
import com.jarvis.assistant.vision.ScreenVisionGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Centralized, low-overhead `JarvisContextEngine` (Phase 1: Unified Context Engine & Presence Awareness).
 *
 * Fuses:
 * - Debounced off-main-thread live screen context & foreground app identity from `JarvisAccessibilityService`
 * - On-demand hardware & OS telemetry (Battery, Screen/Lock, DND, Ringer, In-Call, Network)
 * - Reactive Availability Persona & Quiet Hours state from `UserConfigRepository`
 * - Dynamic Memory Bank & Navigation Guide recall from `JarvisVaultDatabase`
 * - 4-state `UserPresenceState` classifier & Active-Chat Guard for Auto-Reply
 *
 * Strict privacy & battery guarantees:
 * - Zero Accessibility node traversal on the main thread (dedicated daemon worker, 400 ms debounce).
 * - Immediate blanking of `screenSummary` when switching into banking/UPI/auth apps or when `ScreenVisionGate` pauses.
 * - Never auto-sends screen text to Gemini in the background — `[UNIFIED_LIVE_CONTEXT]` is built strictly on demand.
 */
class JarvisContextEngine private constructor(private val appContext: Context) {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val workerExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "jarvis-context-worker").apply {
            priority = Thread.NORM_PRIORITY - 1
            isDaemon = true
        }
    }

    private val stateLock = Any()
    private val pendingCaptureFuture = AtomicReference<ScheduledFuture<*>?>(null)
    private val lastCaptureCompletedAtMs = AtomicLong(0L)
    private val lastInteractionAtMs = AtomicLong(0L)
    private val lastTypedAtMs = AtomicLong(0L)
    private val appLabelCache = HashMap<String, String>()
    private val observersStarted = AtomicBoolean(false)

    @Volatile
    private var cachedMemories: List<MemoryItem> = emptyList()

    @Volatile
    private var cachedGuides: List<NavigationGuideItem> = emptyList()

    @Volatile
    private var cachedContacts: List<ContactRecord> = emptyList()

    @Volatile
    private var cachedUserConfig: UserPersonalizationConfig = UserPersonalizationConfig()

    @Volatile
    private var testingOverridesActive: Boolean = false

    private val _contextSnapshot = MutableStateFlow(
        JarvisContextSnapshot(
            timestampMs = System.currentTimeMillis()
        )
    )
    val contextSnapshot: StateFlow<JarvisContextSnapshot> = _contextSnapshot.asStateFlow()

    init {
        startReactiveObservers()
    }

    private fun startReactiveObservers() {
        if (!observersStarted.compareAndSet(false, true)) return

        engineScope.launch(Dispatchers.IO) {
            runCatching {
                val initialDevice = readLiveDeviceStateSafe()
                synchronized(stateLock) {
                    if (!testingOverridesActive) {
                        val cur = _contextSnapshot.value
                        _contextSnapshot.value = cur.copy(
                            deviceState = initialDevice,
                            userPresenceState = computeUserPresenceState(
                                isScreenOn = initialDevice.isScreenOn,
                                isDeviceLocked = initialDevice.isDeviceLocked,
                                activeChatPresence = cur.activeChatPresence,
                                lastInteractionAtMs = lastInteractionAtMs.get(),
                                lastTypedAtMs = lastTypedAtMs.get(),
                                nowMs = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }

            runCatching {
                val userRepo = UserConfigRepository.getInstance(appContext)
                if (!testingOverridesActive) {
                    cachedUserConfig = userRepo.currentConfig
                    applyAvailabilityConfigIfNotOverridden(userRepo.currentConfig)
                }
                engineScope.launch {
                    userRepo.configFlow.collectLatest { cfg ->
                        if (testingOverridesActive) return@collectLatest
                        cachedUserConfig = cfg
                        applyAvailabilityConfigIfNotOverridden(cfg)
                    }
                }
            }

            runCatching {
                val vault = JarvisVaultDatabase.getInstance(appContext)
                synchronized(stateLock) {
                    if (!testingOverridesActive) {
                        cachedMemories = vault.memories.value
                        cachedGuides = vault.navigationGuides.value
                        cachedContacts = vault.contacts.value
                        refreshDynamicRecallsLocked(queryHint = "")
                    }
                }
                engineScope.launch {
                    vault.memories.collectLatest { items ->
                        if (testingOverridesActive) return@collectLatest
                        cachedMemories = items
                        refreshDynamicRecallsLocked(queryHint = "")
                    }
                }
                engineScope.launch {
                    vault.navigationGuides.collectLatest { guides ->
                        if (testingOverridesActive) return@collectLatest
                        cachedGuides = guides
                        refreshDynamicRecallsLocked(queryHint = "")
                    }
                }
                engineScope.launch {
                    vault.contacts.collectLatest { contacts ->
                        if (testingOverridesActive) return@collectLatest
                        cachedContacts = contacts
                    }
                }
            }

            engineScope.launch {
                ScreenVisionGate.state.collectLatest { gate ->
                    synchronized(stateLock) {
                        val cur = _contextSnapshot.value
                        if (gate.isPaused != cur.isScreenVisionPaused || (gate.isPaused && cur.screenSummary.isNotEmpty())) {
                            _contextSnapshot.value = cur.copy(
                                isScreenVisionPaused = gate.isPaused,
                                screenSummary = if (gate.isPaused) "" else cur.screenSummary,
                                timestampMs = System.currentTimeMillis()
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applyAvailabilityConfigIfNotOverridden(cfg: UserPersonalizationConfig) {
        val availability = buildAvailabilityContext(cfg)
        synchronized(stateLock) {
            if (testingOverridesActive) return
            _contextSnapshot.value = _contextSnapshot.value.copy(
                availabilityContext = availability,
                timestampMs = System.currentTimeMillis()
            )
        }
    }

    /**
     * Called when `JarvisAccessibilityService` binds, unbinds, or is destroyed.
     * Clears stale screen summaries gracefully whenever Accessibility is disconnected.
     */
    fun setAccessibilityConnected(connected: Boolean) {
        val now = System.currentTimeMillis()
        if (!connected) {
            pendingCaptureFuture.getAndSet(null)?.cancel(false)
        }
        synchronized(stateLock) {
            val cur = _contextSnapshot.value
            val device = readLiveDeviceStateSafe()
            if (!connected) {
                _contextSnapshot.value = cur.copy(
                    accessibilityConnected = false,
                    activeAppPackage = "",
                    activeAppName = "",
                    screenSummary = "",
                    isSensitiveAppForeground = false,
                    activeChatPresence = ActiveChatPresence(),
                    deviceState = device,
                    userPresenceState = computeUserPresenceState(
                        isScreenOn = device.isScreenOn,
                        isDeviceLocked = device.isDeviceLocked,
                        activeChatPresence = ActiveChatPresence(),
                        lastInteractionAtMs = lastInteractionAtMs.get(),
                        lastTypedAtMs = lastTypedAtMs.get(),
                        nowMs = now
                    ),
                    timestampMs = now
                )
            } else {
                _contextSnapshot.value = cur.copy(
                    accessibilityConnected = true,
                    deviceState = device,
                    timestampMs = now
                )
            }
        }
    }

    /**
     * Non-blocking O(1) entry point invoked from `JarvisAccessibilityService.onAccessibilityEvent`.
     * Immediately updates interaction/typing timestamps and blanks sensitive apps, then schedules
     * a debounced (`DEBOUNCE_WINDOW_MS = 400L`) off-main-thread node capture on `workerExecutor`.
     */
    fun handleAccessibilityEvent(
        eventType: Int,
        packageName: String?,
        isEditableSource: Boolean,
        hasTextChange: Boolean,
        captureProvider: ScreenCaptureProvider?
    ) {
        val now = System.currentTimeMillis()
        val pkg = packageName?.trim().orEmpty()

        val isInteractionEvent =
            eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (isInteractionEvent) {
            lastInteractionAtMs.set(now)
        }

        val isMessagingPkg = ContextPrivacyFilter.isMessagingAppPackage(pkg)
        if (hasTextChange || (isEditableSource && eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED && isMessagingPkg)) {
            if (isMessagingPkg) {
                lastTypedAtMs.set(now)
            }
        }

        // Security-first instant blanking on package switch into sensitive banking/UPI/auth apps
        // so private content never lingers even during the 400 ms debounce window.
        if (pkg.isNotEmpty()) {
            val resolvedLabel = resolveAppLabelCached(pkg)
            val isSensitive = ContextPrivacyFilter.isSensitivePackageOrApp(pkg, resolvedLabel)
            val cur = _contextSnapshot.value
            val packageChanged = cur.activeAppPackage != pkg
            if (isSensitive || packageChanged) {
                synchronized(stateLock) {
                    val latest = _contextSnapshot.value
                    val nextChat = if (packageChanged) {
                        ActiveChatPresence(
                            packageName = if (isMessagingPkg) pkg else "",
                            appName = if (isMessagingPkg) resolvedLabel else "",
                            isChatAppForeground = isMessagingPkg,
                            hasFocusedEditableInput = isMessagingPkg && isEditableSource,
                            lastTypedAtMs = if (isMessagingPkg && hasTextChange) now else 0L,
                            lastInteractionAtMs = now
                        )
                    } else {
                        latest.activeChatPresence.copy(
                            hasFocusedEditableInput = latest.activeChatPresence.hasFocusedEditableInput ||
                                (isMessagingPkg && isEditableSource),
                            lastTypedAtMs = if (isMessagingPkg && hasTextChange) now else latest.activeChatPresence.lastTypedAtMs,
                            lastInteractionAtMs = now
                        )
                    }
                    _contextSnapshot.value = latest.copy(
                        accessibilityConnected = true,
                        activeAppPackage = pkg,
                        activeAppName = resolvedLabel,
                        screenSummary = if (isSensitive || ScreenVisionGate.isPaused()) "" else if (packageChanged) "" else latest.screenSummary,
                        isSensitiveAppForeground = isSensitive,
                        isScreenVisionPaused = ScreenVisionGate.isPaused(),
                        activeChatPresence = nextChat,
                        lastInteractionAtMs = lastInteractionAtMs.get(),
                        userPresenceState = computeUserPresenceState(
                            isScreenOn = latest.deviceState.isScreenOn,
                            isDeviceLocked = latest.deviceState.isDeviceLocked,
                            activeChatPresence = nextChat,
                            lastInteractionAtMs = lastInteractionAtMs.get(),
                            lastTypedAtMs = lastTypedAtMs.get(),
                            nowMs = now
                        ),
                        timestampMs = now
                    )
                }
            }
            // Do not even schedule tree walk when inside a sensitive banking/UPI/auth app or paused.
            if (isSensitive || ScreenVisionGate.isPaused()) {
                pendingCaptureFuture.getAndSet(null)?.cancel(false)
                return
            }
        }

        if (captureProvider == null || workerExecutor.isShutdown) return

        val elapsedSinceLast = now - lastCaptureCompletedAtMs.get()
        val delayMs = if (elapsedSinceLast >= DEBOUNCE_WINDOW_MS) {
            IMMEDIATE_COALESCE_DELAY_MS
        } else {
            (DEBOUNCE_WINDOW_MS - elapsedSinceLast).coerceIn(IMMEDIATE_COALESCE_DELAY_MS, DEBOUNCE_WINDOW_MS)
        }

        val scheduled = runCatching {
            workerExecutor.schedule(
                {
                    try {
                        if (ScreenVisionGate.isPaused()) return@schedule
                        val raw = captureProvider.capture() ?: return@schedule
                        ingestRawScreenCapture(raw)
                    } catch (_: Throwable) {
                        // Never crash Accessibility background worker
                    } finally {
                        lastCaptureCompletedAtMs.set(System.currentTimeMillis())
                    }
                },
                delayMs,
                TimeUnit.MILLISECONDS
            )
        }.getOrNull()

        if (scheduled != null) {
            pendingCaptureFuture.getAndSet(scheduled)?.cancel(false)
        }
    }

    /**
     * Processes a raw screen capture produced off the main thread, applies `ContextPrivacyFilter`,
     * updates active chat presence + `UserPresenceState`, and refreshes dynamic recalls.
     */
    fun ingestRawScreenCapture(capture: RawScreenCapture) {
        val now = if (capture.capturedAtMs > 0L) capture.capturedAtMs else System.currentTimeMillis()
        val pkg = capture.packageName.trim()
        val appLabel = capture.appLabel.trim().ifEmpty { resolveAppLabelCached(pkg) }
        val paused = ScreenVisionGate.isPaused()
        val isSensitive = ContextPrivacyFilter.isSensitivePackageOrApp(pkg, appLabel)

        val summary = ContextPrivacyFilter.buildCompactScreenSummary(
            packageName = pkg,
            appLabel = appLabel,
            rawSnippets = capture.snippets,
            isScreenVisionPaused = paused,
            maxChars = ContextPrivacyFilter.MAX_SCREEN_SUMMARY_CHARS
        )

        val isMessaging = ContextPrivacyFilter.isMessagingAppPackage(pkg)
        val rawChatTitle = if (isMessaging && !isSensitive) capture.chatHeaderTitle.trim() else ""
        val normalizedChatTitle = if (rawChatTitle.isNotEmpty()) {
            normalizeChatLabel(rawChatTitle)
        } else {
            ""
        }
        val openThread = isMessaging && !isSensitive &&
            (capture.isOpenChatThread || rawChatTitle.isNotEmpty() || capture.hasFocusedEditableInput)

        if (isMessaging && capture.hasFocusedEditableInput) {
            lastTypedAtMs.set(now)
        }

        val device = readLiveDeviceStateSafe()

        synchronized(stateLock) {
            val prev = _contextSnapshot.value
            val effectiveTypedAt = if (isMessaging && capture.hasFocusedEditableInput) {
                now
            } else if (isMessaging && prev.activeChatPresence.packageName == pkg) {
                prev.activeChatPresence.lastTypedAtMs
            } else {
                0L
            }
            val chatPresence = ActiveChatPresence(
                packageName = if (isMessaging) pkg else "",
                appName = if (isMessaging) appLabel else "",
                chatTitleRaw = rawChatTitle,
                chatTitleNormalized = normalizedChatTitle,
                isChatAppForeground = isMessaging,
                isOpenThreadDetected = openThread,
                hasFocusedEditableInput = isMessaging && capture.hasFocusedEditableInput,
                lastTypedAtMs = effectiveTypedAt,
                lastInteractionAtMs = lastInteractionAtMs.get()
            )
            val presence = computeUserPresenceState(
                isScreenOn = device.isScreenOn,
                isDeviceLocked = device.isDeviceLocked,
                activeChatPresence = chatPresence,
                lastInteractionAtMs = lastInteractionAtMs.get(),
                lastTypedAtMs = effectiveTypedAt.coerceAtLeast(if (isMessaging) lastTypedAtMs.get() else 0L),
                nowMs = now
            )

            val availability = buildAvailabilityContext(cachedUserConfig)
            val querySeed = buildContextRecallQuery(appLabel, pkg, summary, "")
            val memories = recallRelevantMemories(cachedMemories, querySeed, MAX_SNAPSHOT_MEMORIES)
            val guides = recallRelevantGuides(cachedGuides, appLabel, pkg, "", MAX_SNAPSHOT_GUIDES)

            _contextSnapshot.value = prev.copy(
                accessibilityConnected = true,
                activeAppPackage = pkg,
                activeAppName = appLabel,
                screenSummary = summary,
                isSensitiveAppForeground = isSensitive,
                isScreenVisionPaused = paused,
                deviceState = device,
                availabilityContext = availability,
                userPresenceState = presence,
                activeChatPresence = chatPresence,
                relevantMemories = memories,
                relevantGuides = guides,
                lastInteractionAtMs = lastInteractionAtMs.get(),
                timestampMs = now
            )
        }
    }

    /**
     * Refreshes hardware & OS telemetry (battery, screen/lock, DND, ringer, call, network)
     * and Quiet Hours status on demand, returning the updated `JarvisContextSnapshot`.
     */
    fun refreshLiveTelemetryNow(nowMs: Long = System.currentTimeMillis()): JarvisContextSnapshot {
        val device = readLiveDeviceStateSafe()
        val availability = buildAvailabilityContext(cachedUserConfig)
        synchronized(stateLock) {
            val cur = _contextSnapshot.value
            val presence = computeUserPresenceState(
                isScreenOn = device.isScreenOn,
                isDeviceLocked = device.isDeviceLocked,
                activeChatPresence = cur.activeChatPresence,
                lastInteractionAtMs = lastInteractionAtMs.get(),
                lastTypedAtMs = lastTypedAtMs.get(),
                nowMs = nowMs
            )
            val updated = cur.copy(
                isScreenVisionPaused = ScreenVisionGate.isPaused(),
                screenSummary = if (ScreenVisionGate.isPaused() || cur.isSensitiveAppForeground) "" else cur.screenSummary,
                deviceState = device,
                availabilityContext = availability,
                userPresenceState = presence,
                timestampMs = nowMs
            )
            _contextSnapshot.value = updated
            return updated
        }
    }

    /**
     * Active-Chat Auto-Reply Guard.
     *
     * Returns `true` (skip auto-reply) when:
     * 1. Accessibility is connected AND the phone is unlocked & screen is on
     *    (`userPresenceState != UserPresenceState.IDLE_OR_LOCKED`, including
     *    `ACTIVELY_TYPING_IN_CHAT`, `ACTIVELY_USING_PHONE`, AND `PASSIVE_VIEWING`
     *    while the matching chat remains open in the foreground).
     * 2. The foreground app matches `incomingPackage`.
     * 3. The foreground screen is an open chat thread whose header matches `incomingSenderName`
     *    (normalized with `UnicodeFancyFontNormalizer` and cross-checked against saved contacts).
     */
    fun shouldSkipAutoReplyForActiveChat(
        incomingPackage: String,
        incomingSenderName: String,
        nowMs: Long = System.currentTimeMillis(),
        refreshHardwareTelemetry: Boolean = true
    ): Boolean {
        val snapshot = if (refreshHardwareTelemetry) {
            refreshLiveTelemetryNow(nowMs)
        } else {
            _contextSnapshot.value
        }
        return evaluateActiveChatGuard(
            snapshot = snapshot,
            incomingPackage = incomingPackage,
            incomingSenderName = incomingSenderName,
            contacts = cachedContacts
        )
    }

    /**
     * Explicit query-time builder for Voice, Chat, and Macro Agent prompts.
     * NEVER invoked automatically in the background.
     *
     * Enforces strict prompt budget:
     * - `screenSummary` strictly capped to `<= 500` chars (and omitted in sensitive/paused states).
     * - `relevantMemories` capped to 3–5 entries (`maxMemories` coerced to 1..5).
     * - `relevantGuides` capped to 1–5 entries (`maxGuides` coerced to 1..5).
     */
    fun buildCompactPromptBlock(
        queryHint: String = "",
        includeMemories: Boolean = true,
        maxMemories: Int = DEFAULT_PROMPT_MEMORIES,
        maxGuides: Int = DEFAULT_PROMPT_GUIDES,
        refreshHardwareTelemetry: Boolean = true
    ): String {
        val snap = if (refreshHardwareTelemetry) {
            refreshLiveTelemetryNow()
        } else {
            _contextSnapshot.value
        }

        val memLimit = maxMemories.coerceIn(1, MAX_SNAPSHOT_MEMORIES)
        val guideLimit = maxGuides.coerceIn(1, MAX_SNAPSHOT_GUIDES)

        val querySeed = buildContextRecallQuery(
            appLabel = snap.activeAppName,
            packageName = snap.activeAppPackage,
            screenSummary = snap.screenSummary,
            queryHint = queryHint
        )
        val memories = if (includeMemories) {
            recallRelevantMemories(cachedMemories, querySeed, memLimit)
        } else {
            emptyList()
        }
        val guides = recallRelevantGuides(
            allGuides = cachedGuides,
            activeAppName = snap.activeAppName,
            activeAppPackage = snap.activeAppPackage,
            queryHint = queryHint,
            maxResults = guideLimit
        )

        val sb = StringBuilder(900)
        sb.append("[UNIFIED_LIVE_CONTEXT]\n")
        val appLine = when {
            !snap.accessibilityConnected -> "Unavailable (Accessibility unbound)"
            snap.activeAppName.isNotBlank() && snap.activeAppPackage.isNotBlank() ->
                "${snap.activeAppName} (${snap.activeAppPackage})"
            snap.activeAppPackage.isNotBlank() -> snap.activeAppPackage
            else -> "Unknown"
        }
        sb.append("- Active App: ").append(appLine).append('\n')
        sb.append("- User Presence: ").append(snap.userPresenceState.displayLabel)
            .append(" (").append(snap.userPresenceState.wireValue).append(")\n")

        if (snap.activeChatPresence.isOpenThreadDetected && !snap.isSensitiveAppForeground) {
            val chatTitle = snap.activeChatPresence.chatTitleRaw.ifBlank { "Open thread" }
            sb.append("- Active Chat Thread: ").append(chatTitle)
                .append(" in ").append(snap.activeChatPresence.appName.ifBlank { snap.activeChatPresence.packageName })
                .append(if (snap.activeChatPresence.hasFocusedEditableInput) " [typing]" else " [viewing]")
                .append('\n')
        }

        val avail = snap.availabilityContext
        sb.append("- Availability Persona: ").append(avail.statusLabel)
        if (avail.customNote.isNotBlank()) {
            sb.append(" (Note: ").append(avail.customNote.take(80)).append(')')
        }
        sb.append(" | Quiet Hours: ").append(if (avail.isQuietHoursActive) "ACTIVE" else "Off")
        sb.append(" | Auto-Reply: ").append(if (avail.effectiveAutoReplyActive) "ON" else "Off")
        sb.append('\n')

        val dev = snap.deviceState
        sb.append("- Device State: ")
        sb.append(if (dev.batteryPercent >= 0) "Battery ${dev.batteryPercent}%" else "Battery ?")
        if (dev.isCharging) sb.append(" (charging)")
        sb.append(", Screen=").append(if (!dev.isScreenOn) "Off" else if (dev.isDeviceLocked) "Locked" else "Unlocked")
        sb.append(", Ringer=").append(dev.ringerModeLabel)
        if (dev.isDndActive) sb.append(", DND=ON")
        if (dev.inVoiceOrMediaCall) sb.append(", InCall=YES")
        sb.append(", Net=").append(dev.networkType)
        sb.append('\n')

        when {
            snap.isSensitiveAppForeground -> {
                sb.append("- Screen Summary: [REDACTED - Sensitive banking/UPI/auth app]\n")
            }
            snap.isScreenVisionPaused -> {
                sb.append("- Screen Summary: [PAUSED - Automation gate active]\n")
            }
            snap.screenSummary.isNotBlank() -> {
                sb.append("- Screen Summary: ")
                    .append(snap.screenSummary.take(ContextPrivacyFilter.MAX_SCREEN_SUMMARY_CHARS))
                    .append('\n')
            }
        }

        if (memories.isNotEmpty()) {
            sb.append("- Contextual Memories:\n")
            memories.forEach { m ->
                sb.append("  * [").append(m.category.wireValue).append("] ")
                    .append(m.fact.take(140)).append('\n')
            }
        }

        if (guides.isNotEmpty()) {
            sb.append("- Relevant Navigation Guides:\n")
            guides.forEach { g ->
                sb.append("  * ").append(g.appName)
                if (g.trigger.isNotBlank()) sb.append(" (").append(g.trigger.take(60)).append(')')
                sb.append(": ").append(g.steps.take(160)).append('\n')
            }
        }

        return sb.toString().trimEnd()
    }

    /**
     * Convenience helper for Macro / Automation Agent tools to inspect live context + guides as JSON.
     */
    fun getCompactContextJson(queryHint: String = ""): org.json.JSONObject {
        val snap = refreshLiveTelemetryNow()
        val guides = recallRelevantGuides(
            allGuides = cachedGuides,
            activeAppName = snap.activeAppName,
            activeAppPackage = snap.activeAppPackage,
            queryHint = queryHint,
            maxResults = MAX_SNAPSHOT_GUIDES
        )
        val memories = recallRelevantMemories(
            allMemories = cachedMemories,
            query = buildContextRecallQuery(snap.activeAppName, snap.activeAppPackage, snap.screenSummary, queryHint),
            maxResults = MAX_SNAPSHOT_MEMORIES
        )
        return snap.copy(
            relevantGuides = guides,
            relevantMemories = memories
        ).toCompactJson()
    }

    private fun refreshDynamicRecallsLocked(queryHint: String) {
        synchronized(stateLock) {
            val cur = _contextSnapshot.value
            val querySeed = buildContextRecallQuery(
                appLabel = cur.activeAppName,
                packageName = cur.activeAppPackage,
                screenSummary = cur.screenSummary,
                queryHint = queryHint
            )
            val memories = recallRelevantMemories(cachedMemories, querySeed, MAX_SNAPSHOT_MEMORIES)
            val guides = recallRelevantGuides(
                allGuides = cachedGuides,
                activeAppName = cur.activeAppName,
                activeAppPackage = cur.activeAppPackage,
                queryHint = queryHint,
                maxResults = MAX_SNAPSHOT_GUIDES
            )
            _contextSnapshot.value = cur.copy(
                relevantMemories = memories,
                relevantGuides = guides
            )
        }
    }

    private fun buildAvailabilityContext(
        cfg: UserPersonalizationConfig,
        hourOfDay24: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    ): JarvisAvailabilityContext {
        val combinedNote = listOf(cfg.customBusyMessage.trim(), cfg.returnTimeNote.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" | ")
        return JarvisAvailabilityContext(
            status = cfg.availabilityStatus,
            statusLabel = cfg.availabilityStatus.displayLabel,
            customNote = combinedNote,
            isQuietHoursActive = cfg.isWithinQuietHours(hourOfDay24),
            autoReplyEnabled = cfg.autoReplyEnabled,
            effectiveAutoReplyActive = cfg.effectiveAutoReplyActive,
            userName = cfg.userName,
            userHonorific = cfg.userHonorific
        )
    }

    private fun resolveAppLabelCached(packageName: String): String {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return ""
        synchronized(appLabelCache) {
            appLabelCache[pkg]?.let { return it }
        }
        val label = runCatching {
            val pm = appContext.packageManager
            val appInfo = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(appInfo)?.toString()?.trim().orEmpty()
        }.getOrDefault("").ifBlank {
            friendlyFallbackAppName(pkg)
        }
        synchronized(appLabelCache) {
            if (appLabelCache.size > 120) appLabelCache.clear()
            appLabelCache[pkg] = label
        }
        return label
    }

    private fun readLiveDeviceStateSafe(): JarvisDeviceState {
        var batteryPct = -1
        var isCharging = false
        runCatching {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0) {
                batteryPct = (level * 100) / scale
            }
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }

        val isScreenOn = runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: true
        }.getOrDefault(true)

        val isLocked = runCatching {
            val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked ?: false
        }.getOrDefault(false)

        val isDndActive = runCatching {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }.getOrDefault(false)

        var ringerLabel = "Normal"
        var inCall = false
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                ringerLabel = when (am.ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> "Silent"
                    AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
                    else -> "Normal"
                }
                val mode = am.mode
                inCall = mode == AudioManager.MODE_IN_CALL ||
                    mode == AudioManager.MODE_IN_COMMUNICATION ||
                    mode == AudioManager.MODE_RINGTONE
            }
        }

        val networkType = runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                when {
                    caps == null -> "Offline"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    else -> "Connected"
                }
            } else {
                "Unknown"
            }
        }.getOrDefault("Unknown")

        return JarvisDeviceState(
            batteryPercent = batteryPct,
            isCharging = isCharging,
            isScreenOn = isScreenOn,
            isDeviceLocked = isLocked,
            isDndActive = isDndActive,
            ringerModeLabel = ringerLabel,
            inVoiceOrMediaCall = inCall,
            networkType = networkType
        )
    }

    /**
     * Deterministic testing hook to inject device state and presence timestamps without mocking OS services.
     */
    internal fun applyTestingState(
        deviceState: JarvisDeviceState? = null,
        availabilityContext: JarvisAvailabilityContext? = null,
        memories: List<MemoryItem>? = null,
        guides: List<NavigationGuideItem>? = null,
        contacts: List<ContactRecord>? = null,
        lastInteractionMs: Long? = null,
        lastTypedMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        testingOverridesActive = true
        if (memories != null) cachedMemories = memories
        if (guides != null) cachedGuides = guides
        if (contacts != null) cachedContacts = contacts
        if (lastInteractionMs != null) lastInteractionAtMs.set(lastInteractionMs)
        if (lastTypedMs != null) lastTypedAtMs.set(lastTypedMs)

        synchronized(stateLock) {
            val cur = _contextSnapshot.value
            val nextDevice = deviceState ?: cur.deviceState
            val nextAvail = availabilityContext ?: cur.availabilityContext
            val nextPresence = computeUserPresenceState(
                isScreenOn = nextDevice.isScreenOn,
                isDeviceLocked = nextDevice.isDeviceLocked,
                activeChatPresence = cur.activeChatPresence,
                lastInteractionAtMs = lastInteractionAtMs.get(),
                lastTypedAtMs = lastTypedAtMs.get(),
                nowMs = nowMs
            )
            val querySeed = buildContextRecallQuery(cur.activeAppName, cur.activeAppPackage, cur.screenSummary, "")
            _contextSnapshot.value = cur.copy(
                deviceState = nextDevice,
                availabilityContext = nextAvail,
                userPresenceState = nextPresence,
                relevantMemories = recallRelevantMemories(cachedMemories, querySeed, MAX_SNAPSHOT_MEMORIES),
                relevantGuides = recallRelevantGuides(cachedGuides, cur.activeAppName, cur.activeAppPackage, "", MAX_SNAPSHOT_GUIDES),
                lastInteractionAtMs = lastInteractionAtMs.get(),
                timestampMs = nowMs
            )
        }
    }

    private fun shutdownInternal() {
        pendingCaptureFuture.getAndSet(null)?.cancel(true)
        runCatching { engineScope.cancel() }
        runCatching { workerExecutor.shutdownNow() }
    }

    companion object {
        const val DEBOUNCE_WINDOW_MS = 400L
        private const val IMMEDIATE_COALESCE_DELAY_MS = 80L
        const val ACTIVE_TYPING_WINDOW_MS = 15_000L
        const val ACTIVE_INTERACTION_WINDOW_MS = 20_000L
        const val MAX_SNAPSHOT_MEMORIES = 5
        const val MAX_SNAPSHOT_GUIDES = 5
        const val DEFAULT_PROMPT_MEMORIES = 4
        const val DEFAULT_PROMPT_GUIDES = 3

        @Volatile
        private var instance: JarvisContextEngine? = null

        @JvmStatic
        fun getInstance(context: Context): JarvisContextEngine {
            return instance ?: synchronized(this) {
                instance ?: JarvisContextEngine(context.applicationContext).also { instance = it }
            }
        }

        @JvmStatic
        fun getInstanceOrNull(): JarvisContextEngine? = instance

        @JvmStatic
        fun onAccessibilityBound(context: Context, connected: Boolean) {
            runCatching {
                getInstance(context).setAccessibilityConnected(connected)
            }
        }

        @JvmStatic
        fun onAccessibilityEventSignal(
            context: Context,
            eventType: Int,
            packageName: String?,
            isEditableSource: Boolean,
            hasTextChange: Boolean,
            captureProvider: ScreenCaptureProvider?
        ) {
            runCatching {
                getInstance(context).handleAccessibilityEvent(
                    eventType = eventType,
                    packageName = packageName,
                    isEditableSource = isEditableSource,
                    hasTextChange = hasTextChange,
                    captureProvider = captureProvider
                )
            }
        }

        /**
         * Pure, deterministic 4-state `UserPresenceState` classifier.
         */
        @JvmStatic
        fun computeUserPresenceState(
            isScreenOn: Boolean,
            isDeviceLocked: Boolean,
            activeChatPresence: ActiveChatPresence,
            lastInteractionAtMs: Long,
            lastTypedAtMs: Long,
            nowMs: Long = System.currentTimeMillis()
        ): UserPresenceState {
            if (!isScreenOn || isDeviceLocked) {
                return UserPresenceState.IDLE_OR_LOCKED
            }
            val recentTyping = lastTypedAtMs > 0L && (nowMs - lastTypedAtMs) in 0L..ACTIVE_TYPING_WINDOW_MS
            if (activeChatPresence.isChatAppForeground &&
                (activeChatPresence.hasFocusedEditableInput || recentTyping)
            ) {
                return UserPresenceState.ACTIVELY_TYPING_IN_CHAT
            }
            val recentInteraction = lastInteractionAtMs > 0L &&
                (nowMs - lastInteractionAtMs) in 0L..ACTIVE_INTERACTION_WINDOW_MS
            if (recentInteraction) {
                return UserPresenceState.ACTIVELY_USING_PHONE
            }
            return UserPresenceState.PASSIVE_VIEWING
        }

        /**
         * Pure Active-Chat Auto-Reply Guard evaluator.
         *
         * Keeps skipping auto-reply for the currently open matching chat thread even when
         * `userPresenceState` transitions to `PASSIVE_VIEWING`, as long as the screen is on
         * and unlocked (`!IDLE_OR_LOCKED`) and that exact chat remains in the foreground.
         */
        @JvmStatic
        fun evaluateActiveChatGuard(
            snapshot: JarvisContextSnapshot,
            incomingPackage: String,
            incomingSenderName: String,
            contacts: List<ContactRecord> = emptyList()
        ): Boolean {
            if (!snapshot.accessibilityConnected) return false
            if (snapshot.userPresenceState == UserPresenceState.IDLE_OR_LOCKED) return false
            if (!snapshot.deviceState.isScreenOn || snapshot.deviceState.isDeviceLocked) return false

            val chat = snapshot.activeChatPresence
            if (!chat.isChatAppForeground || !chat.isOpenThreadDetected) return false

            val fgPkg = chat.packageName.ifBlank { snapshot.activeAppPackage }.trim().lowercase(Locale.ROOT)
            val inPkg = incomingPackage.trim().lowercase(Locale.ROOT)
            if (fgPkg.isEmpty() || inPkg.isEmpty() || fgPkg != inPkg) return false

            val activeTitleNorm = chat.chatTitleNormalized.ifBlank {
                normalizeChatLabel(chat.chatTitleRaw)
            }
            val senderNorm = normalizeChatLabel(incomingSenderName)
            if (activeTitleNorm.isEmpty() || senderNorm.isEmpty()) return false

            if (activeTitleNorm == senderNorm) return true

            val activeFirst = extractFirstMatchToken(chat.chatTitleRaw)
            val senderFirst = extractFirstMatchToken(incomingSenderName)

            // Match multi-word title vs single-word sender or vice versa (e.g. "Pravat Das" vs "❖PRavat❖")
            if (activeFirst.length >= 2 && senderFirst.length >= 2 && activeFirst == senderFirst) {
                val activeTokens = activeTitleNorm.split(' ').filter { it.isNotBlank() }
                val senderTokens = senderNorm.split(' ').filter { it.isNotBlank() }
                if (activeTokens.size == 1 || senderTokens.size == 1 || (activeTokens.first() == senderTokens.first() && activeTokens.last() == senderTokens.last())) {
                    return true
                }
            }

            if (activeTitleNorm.length >= 3 && senderNorm.length >= 3) {
                if (activeTitleNorm.contains(senderNorm) || senderNorm.contains(activeTitleNorm)) {
                    return true
                }
            }

            // Cross-check against saved contacts/nicknames so alias vs full name matches seamlessly
            if (contacts.isNotEmpty()) {
                val matchedContact = contacts.firstOrNull { c ->
                    val names = buildList {
                        add(normalizeChatLabel(c.name))
                        c.nicknameList().forEach { add(normalizeChatLabel(it)) }
                    }.filter { it.isNotBlank() }
                    names.any { it == senderNorm || (senderFirst.length >= 2 && it == senderFirst) }
                }
                if (matchedContact != null) {
                    val contactCandidates = buildList {
                        add(normalizeChatLabel(matchedContact.name))
                        matchedContact.nicknameList().forEach { add(normalizeChatLabel(it)) }
                    }.filter { it.isNotBlank() }
                    if (contactCandidates.any { it == activeTitleNorm || (activeFirst.length >= 2 && it.startsWith(activeFirst)) }) {
                        return true
                    }
                }
            }

            return false
        }

        internal fun normalizeChatLabel(raw: String): String {
            return UnicodeFancyFontNormalizer.normalizeAndStripDecorations(raw)
                .trim()
                .lowercase(Locale.ROOT)
        }

        internal fun extractFirstMatchToken(raw: String): String {
            val normalized = normalizeChatLabel(raw)
            if (normalized.isEmpty()) return ""
            return normalized.split(' ')
                .firstOrNull { tok -> tok.any { ch -> ch.isLetter() } }
                .orEmpty()
        }

        internal fun buildContextRecallQuery(
            appLabel: String,
            packageName: String,
            screenSummary: String,
            queryHint: String
        ): String {
            return listOf(
                queryHint.trim(),
                appLabel.trim(),
                packageName.substringAfterLast('.').trim(),
                screenSummary.take(180).trim()
            ).filter { it.isNotBlank() }.joinToString(" ")
        }

        internal fun recallRelevantMemories(
            allMemories: List<MemoryItem>,
            query: String,
            maxResults: Int = MAX_SNAPSHOT_MEMORIES
        ): List<MemoryItem> {
            if (allMemories.isEmpty()) return emptyList()
            val limit = maxResults.coerceIn(1, MAX_SNAPSHOT_MEMORIES)
            return MemoryRecallEngine.recallTopK(allMemories, query, limit)
        }

        internal fun recallRelevantGuides(
            allGuides: List<NavigationGuideItem>,
            activeAppName: String,
            activeAppPackage: String,
            queryHint: String,
            maxResults: Int = MAX_SNAPSHOT_GUIDES
        ): List<NavigationGuideItem> {
            if (allGuides.isEmpty()) return emptyList()
            val limit = maxResults.coerceIn(1, MAX_SNAPSHOT_GUIDES)
            val appLower = activeAppName.trim().lowercase(Locale.ROOT)
            val pkgTail = activeAppPackage.substringAfterLast('.').trim().lowercase(Locale.ROOT)
            val queryTokens = queryHint.lowercase(Locale.ROOT)
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 3 }
                .toSet()

            val scored = allGuides.map { guide ->
                var score = 0
                val gApp = guide.appName.trim().lowercase(Locale.ROOT)
                val gTrigger = guide.trigger.trim().lowercase(Locale.ROOT)
                val gSteps = guide.steps.trim().lowercase(Locale.ROOT)

                if (appLower.isNotEmpty() && (gApp.contains(appLower) || appLower.contains(gApp))) {
                    score += 10
                }
                if (pkgTail.length >= 3 && gApp.contains(pkgTail)) {
                    score += 6
                }
                for (tok in queryTokens) {
                    if (gApp.contains(tok)) score += 5
                    if (gTrigger.contains(tok)) score += 4
                    if (gSteps.contains(tok)) score += 2
                }
                guide to score
            }

            val relevant = scored
                .filter { it.second > 0 }
                .sortedWith(compareByDescending<Pair<NavigationGuideItem, Int>> { it.second }
                    .thenByDescending { it.first.updatedAtMs })
                .take(limit)
                .map { it.first }

            return relevant
        }

        private fun friendlyFallbackAppName(packageName: String): String {
            return when (packageName.lowercase(Locale.ROOT)) {
                "com.whatsapp" -> "WhatsApp"
                "com.whatsapp.w4b" -> "WhatsApp Business"
                "com.instagram.android" -> "Instagram"
                "org.telegram.messenger", "org.telegram.messenger.web" -> "Telegram"
                "com.google.android.apps.messaging" -> "Messages"
                "com.google.android.youtube" -> "YouTube"
                "com.android.chrome" -> "Chrome"
                "com.phonepe.app" -> "PhonePe"
                "com.google.android.apps.nbu.paisa.user" -> "Google Pay"
                "net.one97.paytm" -> "Paytm"
                else -> packageName.substringAfterLast('.').replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            }
        }

        /**
         * Resets singleton state cleanly for Robolectric test isolation.
         */
        @JvmStatic
        fun resetForTesting() {
            synchronized(this) {
                instance?.shutdownInternal()
                instance = null
            }
        }
    }
}
