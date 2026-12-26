package com.jarvis.assistant.wave6a2

import android.content.ComponentCallbacks2
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder
import com.jarvis.assistant.automation.ActiveGoalSession
import com.jarvis.assistant.automation.AgentSteeringMailbox
import com.jarvis.assistant.automation.AmbiguityKind
import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.ClarificationCandidate
import com.jarvis.assistant.automation.ClarificationResumeResult
import com.jarvis.assistant.automation.GestureDispatchBackend
import com.jarvis.assistant.automation.GroundedScreenSnapshot
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.automation.SmartClarificationEngine
import com.jarvis.assistant.automation.SpokenTurnArbitrator
import com.jarvis.assistant.automation.SpokenTurnRoute
import com.jarvis.assistant.automation.SteerIntent
import com.jarvis.assistant.automation.SteeringDirective
import com.jarvis.assistant.automation.SteeringUtteranceResult
import com.jarvis.assistant.automation.UniversalScreenGrounder
import com.jarvis.assistant.diagnostics.DiagnosticSubsystem
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightEvent
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import com.jarvis.assistant.diagnostics.JovinSelfDiagnosticAnalyzer
import com.jarvis.assistant.diagnostics.MemoryTrimCoordinator
import com.jarvis.assistant.diagnostics.SubsystemVerdict
import com.jarvis.assistant.memory.ProceduralMemoryStore
import com.jarvis.assistant.memory.SessionNotetaker
import com.jarvis.assistant.overlay.SystemOverlayMicroPillController
import com.jarvis.assistant.overlay.SystemOverlayMicroPillController.CutoutKind
import com.jarvis.assistant.ui.onboarding.AccessibilityDisclosureConsentStore
import com.jarvis.assistant.voice.EyeFreeAccessibilityNarrator
import com.jarvis.assistant.voice.NativeAudioEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic offline regression & verification suite for Wave 6A-2:
 * - Module 1: ProceduralMemoryStore + SessionNotetaker + Privacy Firewall
 * - Module 2: SmartClarificationEngine + Priority Mutex + SteerIntent + 10-Step Breadcrumb Undo
 * - Module 3: EyeFreeAccessibilityNarrator + Call-Safe Guard + AEC Lock
 * - Module 4: Play Compliance Standalone Disclosure + Real Android 14-17 onTrimMemory Shield
 * - Module 5: Motorola Punch-Hole Classification/Y-Anchor + Zero BLAST Flood + No Truncation/Dup + Local Time
 */
class Wave6a2MemoryHumanComplianceTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("wave6a2_test").toFile()
        JovinFlightRecorder.resetForTesting()
        SmartClarificationEngine.resetForTesting()
        AgentSteeringMailbox.clear()
        ActiveGoalSession.resetForTesting()
        SessionNotetaker.resetForTesting()
        EyeFreeAccessibilityNarrator.resetForTesting()
        MemoryTrimCoordinator.resetForTesting()
        SystemOverlayMicroPillController.resetForTesting()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        SmartClarificationEngine.resetForTesting()
        AgentSteeringMailbox.clear()
        ActiveGoalSession.resetForTesting()
        SessionNotetaker.resetForTesting()
        EyeFreeAccessibilityNarrator.resetForTesting()
        MemoryTrimCoordinator.resetForTesting()
        SystemOverlayMicroPillController.resetForTesting()
    }

    private fun resolveRepoFile(relativeFromAndroid: String): File {
        val candidates = listOf(
            File(relativeFromAndroid),
            File("android/$relativeFromAndroid"),
            File("../$relativeFromAndroid")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativeFromAndroid from cwd=${File(".").absolutePath}")
    }

    // =========================================================================
    // MODULE 1: ProceduralMemoryStore & SessionNotetaker
    // =========================================================================

    @Test
    fun module1_proceduralMemory_positiveOnly_atomic_lru500_corruptRecovery_andPrivacyFirewall() {
        val memFile = File(tempDir, "memory/procedural_memory.json")
        var currentVer = 100L
        var now = 1_000_000L
        val store = ProceduralMemoryStore(
            storageFile = memFile,
            packageVersionProvider = { currentVer },
            clockMs = { now },
            writeAsync = false
        )

        // Failed / unverified writes MUST be rejected (Positive-Only rule)
        assertNull(
            store.recordVerifiedHint(
                packageName = "com.example.shop",
                intentCategory = "open cart",
                screenContextSignature = "sig1",
                targetSemanticHint = "btn_cart",
                actionType = "tap_element",
                verifiedSuccess = false
            )
        )
        assertEquals(0, store.count())

        // Raw coordinates MUST be rejected
        assertNull(
            store.recordVerifiedHint(
                packageName = "com.example.shop",
                intentCategory = "open cart",
                screenContextSignature = "sig1",
                targetSemanticHint = "540,1200",
                actionType = "tap_xy",
                verifiedSuccess = true
            )
        )

        // Privacy firewall: FLAG_SECURE, password, OTP, API key, banking package MUST be rejected
        assertNull(store.recordVerifiedHint("com.example.shop", "pay", "s", "confirm", "tap_element", true, isFlagSecure = true))
        assertNull(store.recordVerifiedHint("com.example.shop", "login", "s", "field", "tap_element", true, isPasswordNode = true))
        assertNull(store.recordVerifiedHint("com.example.mybank", "check", "s", "balance", "tap_element", true))
        assertNull(store.recordVerifiedHint("com.example.shop", "verify", "s", "otp", "tap_element", true, screenContextText = "Enter OTP 482910"))
        assertNull(store.recordVerifiedHint("com.example.shop", "cfg", "s", "AIzaSyD1234567890abcdefghijklmnopQRSTUV", "tap_element", true))
        assertEquals(0, store.count())

        // Verified safe hint saves and persists atomically
        val saved = store.recordVerifiedHint(
            packageName = "com.example.shop",
            intentCategory = "open cart",
            screenContextSignature = "sig_home",
            targetSemanticHint = "btn_cart",
            actionType = "tap_element",
            verifiedSuccess = true
        )
        assertNotNull(saved)
        assertTrue(memFile.exists())

        // Foreground package drift guard: wrong package returns empty
        assertTrue(store.lookupHintsForForeground("com.example.other", "open cart", "sig_home").isEmpty())
        assertEquals(1, store.lookupHintsForForeground("com.example.shop", "open cart", "sig_home").size)

        // Unknown version (-1L) MUST NEVER wipe valid hints!
        currentVer = ProceduralMemoryStore.UNKNOWN_VERSION_CODE
        assertEquals(1, store.lookupHintsForForeground("com.example.shop", "open cart", "sig_home").size)

        // Real version bump (100 -> 101) MUST auto-invalidate!
        currentVer = 101L
        assertTrue(store.lookupHintsForForeground("com.example.shop", "open cart", "sig_home").isEmpty())

        // Fail count >= 2 auto-purges
        currentVer = 101L
        val h2 = store.recordVerifiedHint("com.example.shop", "search", "s1", "btn_search", "tap_element", true)!!
        assertFalse(store.recordHintMiss(h2.id))
        assertTrue(store.recordHintMiss(h2.id))
        assertEquals(0, store.count())

        // Idle decay > 45 days auto-purges
        store.recordVerifiedHint("com.example.shop", "wishlist", "s2", "btn_wish", "tap_element", true, nowMs = now)
        val after46Days = now + 46L * 24L * 60L * 60L * 1000L
        assertTrue(store.lookupHintsForForeground("com.example.shop", "wishlist", "s2", nowMs = after46Days).isEmpty())

        // LRU cap strictly <= 500 under concurrent writes
        val pool = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(4)
        repeat(4) { t ->
            pool.execute {
                try {
                    repeat(150) { i ->
                        store.recordVerifiedHint(
                            packageName = "com.example.app$t",
                            intentCategory = "action_$i",
                            screenContextSignature = "sig_$i",
                            targetSemanticHint = "btn_$i",
                            actionType = "tap_element",
                            verifiedSuccess = true,
                            nowMs = now + t * 1000L + i
                        )
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertTrue("LRU cap must stay <= 500, got ${store.count()}", store.count() <= ProceduralMemoryStore.MAX_ENTRIES)

        // Corrupt JSON self-recovery (deletes corrupt file, logs PROC_MEM_RECOVERED, never crashes)
        val corruptFile = File(tempDir, "corrupt_memory.json").apply { writeText("{broken json[[") }
        JovinFlightRecorder.resetForTesting()
        val recoveredStore = ProceduralMemoryStore(storageFile = corruptFile, writeAsync = false)
        assertEquals(0, recoveredStore.count())
        assertFalse("Corrupt file should be deleted after self-recovery", corruptFile.exists())
        assertTrue(JovinFlightRecorder.snapshotEvents().any { it.event == "PROC_MEM_RECOVERED" })

        // Verify soft-priority boost respects foreground package drift guard
        val els = listOf(
            GroundedUiElement(1, "Home", "", "Button", "btn_home", 100, 100, 0, 0, 200, 200, true, false, false),
            GroundedUiElement(2, "Cart", "", "Button", "btn_cart", 900, 100, 800, 0, 1000, 200, true, false, false)
        )
        val hint = saved!!.copy(packageName = "com.example.shop", targetSemanticHint = "btn_cart")
        val (boosted, missed) = UniversalScreenGrounder.boostElementsWithProceduralHint(els, "com.example.shop", listOf(hint))
        assertEquals(2, boosted.first().id)
        assertNull(missed)
        val (notBoosted, _) = UniversalScreenGrounder.boostElementsWithProceduralHint(els, "com.example.other", listOf(hint))
        assertEquals(1, notBoosted.first().id)

        // Verify noBackupFilesDir is used in production resolveDefaultFile
        val src = resolveRepoFile("app/src/main/java/com/jarvis/assistant/memory/ProceduralMemoryStore.kt").readText()
        assertTrue(src.contains("context.noBackupFilesDir"))
        assertTrue(src.contains("PackageManager.PackageInfoFlags.of(0)"))
        assertTrue(src.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU"))
    }

    @Test
    fun module1_sessionNotetaker_crossApp_cap16_secretRejection_andWipeOnClose() {
        SessionNotetaker.beginSession("sess_1")
        assertTrue(SessionNotetaker.put("product_title", "Wireless Headphones", "com.example.shop"))
        assertEquals("Wireless Headphones", SessionNotetaker.get("product_title"))

        // Secret rejection
        assertFalse(SessionNotetaker.put("otp", "482910", "com.example.shop"))
        assertFalse(SessionNotetaker.put("secret", "AIzaSyD1234567890abcdefghijklmnopQRSTUV", "com.example.shop"))
        assertFalse(SessionNotetaker.put("card", "note", "com.example.shop", isFlagSecure = true))
        assertFalse(SessionNotetaker.put("pwd", "note", "com.example.shop", isPasswordNode = true))

        // Cap at 16 entries
        for (i in 1..20) {
            SessionNotetaker.put("k$i", "val$i", "com.example.shop")
        }
        assertEquals(SessionNotetaker.MAX_ENTRIES, SessionNotetaker.size())

        // 100% wipe when session completes / cancels
        ActiveGoalSession.update(goalId = "sess_1", goalText = "test", status = "COMPLETED")
        assertEquals(0, SessionNotetaker.size())
        assertNull(SessionNotetaker.get("product_title"))
    }

    // =========================================================================
    // MODULE 2: Spoken-Turn Priority Mutex, Clarification, SteerIntent & Undo
    // =========================================================================

    @Test
    fun module2_spokenTurnArbitrator_priorityOrder_andNegationSteerRule() {
        // Unambiguous Emergency Stop wins Priority 1 even when Tier-C / Clarification pending
        listOf("ruko", "stop", "band karo", "cancel", "mat karo", "chhod do", "থামো", "रुको", "बंद करो", "nahi", "rehne do").forEach { stop ->
            assertEquals(
                "Expected EMERGENCY_STOP for '$stop'",
                SpokenTurnRoute.EMERGENCY_STOP,
                SpokenTurnArbitrator.arbitrate(stop, isGoalRunning = true, isTierCPending = true, isClarificationPending = true)
            )
        }

        // CRITICAL NEGATION-STEER RULE: "nahi upar wala", "nahi dusra wala", "no, the second one" MUST NOT hijack Emergency Stop!
        listOf("nahi upar wala", "nahi dusra wala", "no, the second one", "nahi pehla wala").forEach { steer ->
            assertFalse("Must NOT be treated as Emergency Stop: '$steer'", SpokenTurnArbitrator.isUnambiguousEmergencyStop(steer))
            assertEquals(
                SpokenTurnRoute.LIVE_STEER,
                SpokenTurnArbitrator.arbitrate(steer, isGoalRunning = true, isTierCPending = false, isClarificationPending = false)
            )
            assertEquals(
                SpokenTurnRoute.CLARIFICATION_REPLY,
                SpokenTurnArbitrator.arbitrate(steer, isGoalRunning = true, isTierCPending = false, isClarificationPending = true)
            )
        }

        // Tier-C > Clarification > Steer > Filler > Chat
        assertEquals(SpokenTurnRoute.TIER_C_CONFIRMATION, SpokenTurnArbitrator.arbitrate("haan kar do", true, true, true))
        assertEquals(SpokenTurnRoute.CLARIFICATION_REPLY, SpokenTurnArbitrator.arbitrate("dusra wala", true, false, true))
        assertEquals(SpokenTurnRoute.LIVE_STEER, SpokenTurnArbitrator.arbitrate("aur neeche dekho", true, false, false))
        assertEquals(SpokenTurnRoute.AMBIENT_FILLER_IGNORED, SpokenTurnArbitrator.arbitrate("hmm", true, false, false))
        assertEquals(SpokenTurnRoute.AMBIENT_FILLER_IGNORED, SpokenTurnArbitrator.arbitrate("accha", true, false, false))
        assertEquals(SpokenTurnRoute.AMBIENT_FILLER_IGNORED, SpokenTurnArbitrator.arbitrate("ok", true, false, false))
        assertEquals(SpokenTurnRoute.NORMAL_CHAT, SpokenTurnArbitrator.arbitrate("aaj mausam kaisa hai", false, false, false))

        // Steering mailbox honors negation-steer without posting HardStop
        val res = AgentSteeringMailbox.classifyAndRoute("nahi upar wala", confirmationPending = false)
        assertTrue(res is SteeringUtteranceResult.Enqueued && res.directive is SteeringDirective.CourseCorrect)
        assertEquals(SteerIntent.AMBIENT_FILLER, SpokenTurnArbitrator.classifySteerIntent("theek hai"))
    }

    @Test
    fun module2_smartClarificationEngine_all4Cases_multilingualOrdinals_cap1_timeout_andDrift() {
        val now = 5_000_000L

        // Case 1: Missing target/recipient
        val c1 = SmartClarificationEngine.evaluateAmbiguity("sg1", "call karo", nowMs = now)
        assertEquals(AmbiguityKind.MISSING_TARGET_RECIPIENT, c1?.kind)

        // Anti-interrogation cap: max 1 question per subgoal
        assertNull(SmartClarificationEngine.evaluateAmbiguity("sg1", "call karo", nowMs = now))

        // Case 2: Multi-match collision
        val people = listOf(
            ClarificationCandidate("1", "Aarav Verma", detail = "Mobile"),
            ClarificationCandidate("2", "Aarav Patel", detail = "Work"),
            ClarificationCandidate("3", "Rohan Das", detail = "Home")
        )
        val c2 = SmartClarificationEngine.evaluateAmbiguity(
            subgoalKey = "sg2",
            userRequest = "call Aarav",
            matchingScreenOrContactCandidates = people,
            expectedPackageName = "com.example.dialer",
            nowMs = now
        )
        assertEquals(AmbiguityKind.MULTI_MATCH_COLLISION, c2?.kind)

        // Multilingual ordinal + partial token resolution
        assertEquals("1", SmartClarificationEngine.resolveChoiceFromOptions("pehla wala", people)?.id)
        assertEquals("1", SmartClarificationEngine.resolveChoiceFromOptions("প্রথমটা", people)?.id)
        assertEquals("1", SmartClarificationEngine.resolveChoiceFromOptions("पहला", people)?.id)
        assertEquals("2", SmartClarificationEngine.resolveChoiceFromOptions("dusra", people)?.id)
        assertEquals("2", SmartClarificationEngine.resolveChoiceFromOptions("second", people)?.id)
        assertEquals("3", SmartClarificationEngine.resolveChoiceFromOptions("teesra", people)?.id)
        assertEquals("2", SmartClarificationEngine.resolveChoiceFromOptions("Patel", people)?.id)

        // Drift check when foreground package changed during pause
        val resolvedDrift = SmartClarificationEngine.resolveReply("dusra", currentForegroundPackage = "com.example.other", nowMs = now + 5_000L)
        assertTrue(resolvedDrift is ClarificationResumeResult.Resolved)
        assertTrue((resolvedDrift as ClarificationResumeResult.Resolved).driftDetected)
        assertEquals("2", resolvedDrift.selected.id)

        // Case 3: Multiple app handlers
        val apps = listOf(
            ClarificationCandidate("a", "Browser One", packageName = "com.example.b1"),
            ClarificationCandidate("b", "Browser Two", packageName = "com.example.b2")
        )
        val c3 = SmartClarificationEngine.evaluateAmbiguity(
            subgoalKey = "sg3",
            userRequest = "open web",
            matchingAppHandlers = apps,
            hasForegroundContext = false,
            hasDefaultHandler = false,
            nowMs = now
        )
        assertEquals(AmbiguityKind.MULTIPLE_APP_HANDLERS, c3?.kind)

        // 45s timeout clears stale state cleanly
        assertNull(SmartClarificationEngine.expireIfNeeded(now + 44_000L))
        assertNotNull(SmartClarificationEngine.expireIfNeeded(now + 45_001L))
        assertNull(SmartClarificationEngine.currentPending(now + 45_001L))

        // Case 4: Unclear deictic reference
        val c4 = SmartClarificationEngine.evaluateAmbiguity(
            subgoalKey = "sg4",
            userRequest = "isko kholo",
            visibleDistinctCardCount = 4,
            hasActiveSelection = false,
            nowMs = now
        )
        assertEquals(AmbiguityKind.UNCLEAR_DEICTIC_REFERENCE, c4?.kind)
    }

    @Test
    fun module2_navigationBreadcrumb_cap10_andSafeBackUndo() = runBlocking {
        assertTrue(SmartClarificationEngine.isUndoNavigationRequest("Wapas jao"))
        assertTrue(SmartClarificationEngine.isUndoNavigationRequest("Pichli screen pe chalo"))
        assertTrue(SmartClarificationEngine.isUndoNavigationRequest("Go back"))

        for (i in 1..15) {
            ActiveGoalSession.pushBreadcrumb("com.example.app", "Screen $i", i.toLong())
        }
        assertEquals(ActiveGoalSession.MAX_BREADCRUMBS, ActiveGoalSession.breadcrumbs().size)

        var backPressed = false
        val fakeBackend = object : GestureDispatchBackend {
            override suspend fun dispatchPath(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = true
            override suspend fun dispatchPinch(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) = true
            override fun performGlobal(globalAction: Int): Boolean {
                backPressed = true
                return true
            }
            override fun clearAndSetText(targetText: String, newText: String) = true
            override fun semanticClickElement(target: GroundedUiElement, screenWidth: Int, screenHeight: Int) = true
            override fun captureSnapshot(): GroundedScreenSnapshot {
                val title = if (backPressed) "Home Feed" else "Item Details"
                val els = listOf(GroundedUiElement(1, title, "", "TextView", "", 500, 200, 0, 100, 1000, 300, false, false, false))
                return GroundedScreenSnapshot("com.example.app", 1080, 2400, els, UniversalScreenGrounder.computeFingerprint("com.example.app", els))
            }
            override fun launchIntent(intent: android.content.Intent) = true
        }
        val agent = AndroidAutonomousAgent(backend = fakeBackend)
        val undoOutcome = agent.performSafeBackUndo()
        assertTrue(undoOutcome.ok)
        assertTrue(undoOutcome.message.contains("Home Feed"))
    }

    // =========================================================================
    // MODULE 3: EyeFreeAccessibilityNarrator & Hardware AEC Lock
    // =========================================================================

    @Test
    fun module3_eyeFreeNarrator_selfSafeCallGuard_cooldown_talkBackSettle_andAecLock() {
        // Self-safe external call courtesy guard
        assertTrue(EyeFreeAccessibilityNarrator.shouldPauseForExternalCall(AudioManager.MODE_IN_CALL, true))
        assertTrue(EyeFreeAccessibilityNarrator.shouldPauseForExternalCall(AudioManager.MODE_RINGTONE, true))
        assertTrue(EyeFreeAccessibilityNarrator.shouldPauseForExternalCall(AudioManager.MODE_CALL_SCREENING, true, sdkInt = 34))
        assertTrue("External VoIP call must pause", EyeFreeAccessibilityNarrator.shouldPauseForExternalCall(AudioManager.MODE_IN_COMMUNICATION, false))
        assertFalse("Jovin's OWN MODE_IN_COMMUNICATION must NEVER self-mute!", EyeFreeAccessibilityNarrator.shouldPauseForExternalCall(AudioManager.MODE_IN_COMMUNICATION, true))

        // TalkBack settle delay
        assertEquals(350L, EyeFreeAccessibilityNarrator.settleDelayMs(touchExplorationEnabled = true))
        assertEquals(0L, EyeFreeAccessibilityNarrator.settleDelayMs(touchExplorationEnabled = false))

        // >= 2500ms cooldown + duplicate suppression
        val t0 = 10_000L
        assertTrue(EyeFreeAccessibilityNarrator.tryAcceptMilestone("App opened", eyeFreeActive = true, nowMs = t0))
        assertFalse("Must suppress inside 2.5s cooldown", EyeFreeAccessibilityNarrator.tryAcceptMilestone("Screen loaded", eyeFreeActive = true, nowMs = t0 + 1_000L))
        assertFalse("Must suppress duplicate message", EyeFreeAccessibilityNarrator.tryAcceptMilestone("App opened", eyeFreeActive = true, nowMs = t0 + 5_000L))
        assertTrue(EyeFreeAccessibilityNarrator.tryAcceptMilestone("Item details found", eyeFreeActive = true, nowMs = t0 + 5_000L))

        // Plain-human screen explainer filters decorative icons/ads/chrome
        val noisyEls = listOf(
            GroundedUiElement(1, "icon", "", "ImageView", "", 50, 50, 0, 0, 100, 100, false, false, false),
            GroundedUiElement(2, "Sponsored ad banner", "", "TextView", "", 500, 150, 0, 100, 1000, 200, false, false, false),
            GroundedUiElement(3, "Order Summary", "", "TextView", "", 500, 300, 0, 250, 1000, 350, false, false, false),
            GroundedUiElement(4, "Total ₹499", "", "TextView", "", 500, 420, 0, 380, 1000, 460, false, false, false),
            GroundedUiElement(5, "Track Order", "", "Button", "", 500, 600, 200, 550, 800, 650, true, false, false)
        )
        val summary = EyeFreeAccessibilityNarrator.explainScreenSimply(noisyEls, "Shop")
        assertTrue(summary.contains("Order Summary"))
        assertTrue(summary.contains("₹499"))
        assertFalse(summary.contains("Sponsored"))

        // Hardware AEC preservation: VOICE_COMMUNICATION capture paired strictly with USAGE_VOICE_COMMUNICATION + CONTENT_TYPE_SPEECH
        val commProfile = NativeAudioEngine.resolvePlaybackRouteProfile(
            isHeadsetConnected = false,
            hardwareAecAttached = true,
            hardwareCallAecMode = true
        )
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, commProfile.preferredCaptureSource)
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, commProfile.playbackUsage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, commProfile.playbackContentType)

        // Ensure narrator contains ZERO local TextToSpeech or announceForAccessibility calls in active code
        val narratorSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/voice/EyeFreeAccessibilityNarrator.kt").readText()
        val narratorCodeOnly = narratorSrc
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .replace(Regex("//[^\\n]*"), "")
        assertFalse(narratorCodeOnly.contains("TextToSpeech"))
        assertFalse(narratorCodeOnly.contains("announceForAccessibility"))
    }

    // =========================================================================
    // MODULE 4: Play Compliance Disclosure & Real Android 14-17 onTrimMemory
    // =========================================================================

    @Test
    fun module4_playComplianceDisclosure_noDeceptiveFlag_andRealTrimMemoryLevels() {
        val a11yXml = resolveRepoFile("app/src/main/res/xml/jarvis_accessibility_config.xml").readText()
        assertFalse("Must NOT set deceptive android:isAccessibilityTool=\"true\"", a11yXml.contains("isAccessibilityTool=\"true\""))

        val discSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/ui/onboarding/AccessibilityDisclosureScreen.kt").readText()
        assertTrue(discSrc.contains("verticalScroll("))
        assertTrue(discSrc.contains("Modifier") && discSrc.contains("weight(1f)"))
        assertTrue(discSrc.contains("Agree & Open Settings"))
        assertTrue(discSrc.contains("Decline / Not Now"))
        assertTrue(discSrc.contains("DISCLOSURE_AGREED"))
        assertTrue(discSrc.contains("DISCLOSURE_DECLINED"))
        assertTrue(discSrc.contains("DISCLOSURE_SHOWN"))

        assertTrue(AccessibilityDisclosureConsentStore.shouldShowDisclosureBeforeSettings(accessibilityCurrentlyEnabled = false))
        assertFalse(AccessibilityDisclosureConsentStore.shouldShowDisclosureBeforeSettings(accessibilityCurrentlyEnabled = true))

        // Android 14-17 real onTrimMemory levels (20 & 40 only — NO reliance on deprecated levels)
        val uiHooks = AtomicInteger(0)
        val bgHooks = AtomicInteger(0)
        MemoryTrimCoordinator.registerUiHiddenHook { uiHooks.incrementAndGet() }
        MemoryTrimCoordinator.registerBackgroundHook { bgHooks.incrementAndGet() }

        val uiActions = MemoryTrimCoordinator.onTrimMemory("test", ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(uiActions.clearedVisionCaches)
        assertTrue(uiActions.cancelledIdleDecodeJobs)
        assertFalse(uiActions.evictedWarmProcMemCache)
        assertEquals(1, uiHooks.get())
        assertEquals(0, bgHooks.get())

        val bgActions = MemoryTrimCoordinator.onTrimMemory("test", ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertTrue(bgActions.clearedVisionCaches)
        assertTrue(bgActions.evictedWarmProcMemCache)
        assertTrue(bgActions.flushedDiskLogs)
        assertEquals(2, uiHooks.get())
        assertEquals(1, bgHooks.get())

        assertTrue(JovinFlightRecorder.snapshotEvents().count { it.event == "TRIM_MEMORY" } == 2)
    }

    // =========================================================================
    // MODULE 5: Motorola Punch-Hole Fix, BLAST Flood Fix, No Clip/Dup, Local TZ
    // =========================================================================

    @Test
    fun module5_motorolaPunchHole_blastFix_noTruncation_noDup_localTimezone_andAnalyzer() {
        // Motorola Edge 60 Fusion: boundingRectTop.top == 0 with compact 32dp x 32dp circular cutout (96x96px @ 3x)
        val motoGeo = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true,
            screenWidthPx = 1220,
            statusBarTopInsetPx = 110,
            cutoutLeftPx = 562,
            cutoutTopPx = 0,
            cutoutRightPx = 658,
            cutoutBottomPx = 96,
            dp4Px = 12,
            dp8Px = 24,
            dp12Px = 36,
            dp34Px = 102,
            dp84Px = 252
        )
        assertEquals(CutoutKind.CENTER_PUNCH_HOLE, motoGeo.cutoutKind)
        assertFalse(motoGeo.topFlatBezelMerge)
        assertTrue("Motorola punch-hole pill MUST float at y >= 4dp (12px), got ${motoGeo.yOffsetPx}", motoGeo.yOffsetPx >= 12)

        // cutoutPath pathBounds.top > 2dp definitively classifies as CENTER_PUNCH_HOLE and centers Y
        val pathGeo = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true,
            screenWidthPx = 1220,
            statusBarTopInsetPx = 110,
            cutoutLeftPx = 562,
            cutoutTopPx = 0,
            cutoutRightPx = 658,
            cutoutBottomPx = 96,
            dp4Px = 12,
            dp8Px = 24,
            dp12Px = 36,
            dp34Px = 102,
            dp84Px = 252,
            cutoutPathTopPx = 24f,
            cutoutPathCenterYPx = 69f
        )
        assertEquals(CutoutKind.CENTER_PUNCH_HOLE, pathGeo.cutoutKind)
        assertTrue(pathGeo.yOffsetPx >= 12)

        // Wider 96dp x 38dp (288x114px @ 3x) flush notch classifies as WATERDROP_OR_TEARDROP_NOTCH
        val wideDropGeo = SystemOverlayMicroPillController.computeIslandGeometry(
            isPortrait = true,
            screenWidthPx = 1080,
            statusBarTopInsetPx = 114,
            cutoutLeftPx = 396,
            cutoutTopPx = 0,
            cutoutRightPx = 684,
            cutoutBottomPx = 114,
            dp4Px = 12,
            dp8Px = 24,
            dp12Px = 36,
            dp34Px = 102,
            dp84Px = 252
        )
        assertEquals(CutoutKind.WATERDROP_OR_TEARDROP_NOTCH, wideDropGeo.cutoutKind)
        assertEquals(0, wideDropGeo.yOffsetPx)
        assertTrue(wideDropGeo.topFlatBezelMerge)

        // Compact pill width widened (>= 208dp = 624px @ 3x) so "Listening" never clips to "List..."
        assertTrue(motoGeo.compactTargetWidthPx >= 208 * 3)

        // Expanded mode MUST NOT duplicate "Listening"
        val dupState = SystemOverlayMicroPillController.PillState(
            isLiveActive = true,
            isExpanded = true,
            statusLabel = "Listening live..."
        )
        assertEquals("", SystemOverlayMicroPillController.resolveExpandedBodyText(dupState))

        // Zero per-frame requestLayout() inside morph animation + >= 50ms waveform throttle
        val ctrlSrc = resolveRepoFile("app/src/main/java/com/jarvis/assistant/overlay/SystemOverlayMicroPillController.kt").readText()
        assertFalse("Morph animation must NOT call requestLayout() per frame", ctrlSrc.contains("root.requestLayout()"))
        assertTrue(ctrlSrc.contains("WAVEFORM_MIN_FRAME_INTERVAL_MS = 50L"))
        assertTrue(ctrlSrc.contains("setPausedForMorph(true)"))
        assertTrue(ctrlSrc.contains("includeFontPadding = false"))
        assertTrue(ctrlSrc.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.S"))

        // Predictive back enabled in manifest (verified zero onBackPressed overrides)
        val manifest = resolveRepoFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:enableOnBackInvokedCallback=\"true\""))

        // FlightRecorder uses TimeZone.getDefault()
        val sampleMs = 1_700_000_000_000L
        val expectedLocal = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(sampleMs))
        assertEquals(expectedLocal, JovinFlightRecorder.formatTimestampLocal(sampleMs))

        // Dynamic Island analyzer flags BLASTBufferQueue max-frame saturation
        val report = JovinSelfDiagnosticAnalyzer.analyze(
            events = listOf(
                FlightEvent(
                    1L,
                    FlightDomain.DYNAMIC_ISLAND,
                    FlightSeverity.WARN,
                    "BLAST_FRAME_SATURATION",
                    "acquireNextBufferLocked: Already acquired max frames 7"
                )
            )
        )
        val islandSub = report.subsystems.first { it.subsystem == DiagnosticSubsystem.DYNAMIC_ISLAND }
        assertEquals(SubsystemVerdict.RED, islandSub.verdict)
        assertTrue(islandSub.summary.contains("BLASTBufferQueue"))
    }
}
