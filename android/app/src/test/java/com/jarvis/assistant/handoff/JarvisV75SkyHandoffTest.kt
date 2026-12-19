package com.jarvis.assistant.handoff

import android.content.Context
import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.automation.PendingTierCConfirmation
import com.jarvis.assistant.automation.PlannedAgentAction
import com.jarvis.assistant.autoreply.UserPersonalizationConfig
import com.jarvis.assistant.hyperawareness.AcousticHardwareStatus
import com.jarvis.assistant.hyperawareness.AcousticMoodSnapshot
import com.jarvis.assistant.hyperawareness.ArbitratorState
import com.jarvis.assistant.hyperawareness.BioClockSimulatedPreset
import com.jarvis.assistant.hyperawareness.CompanionBondStateRecord
import com.jarvis.assistant.hyperawareness.JarvisAffectiveStateRecord
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import com.jarvis.assistant.hyperawareness.LastTurnPipelineSnapshot
import com.jarvis.assistant.hyperawareness.Layer7ShieldContext
import com.jarvis.assistant.hyperawareness.LiveVoiceAwarenessSnapshot
import com.jarvis.assistant.hyperawareness.V5DiagnosticsSummary
import com.jarvis.assistant.ui.sheets.DeveloperVaultSheet
import com.jarvis.assistant.ui.theme.JarvisClayTheme
import com.jarvis.assistant.voice.AssistantPersonality
import com.jarvis.assistant.voice.ProactiveFollowUpMicController
import com.jarvis.assistant.voice.SilentHoldMuteController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * JARVIS V7.5 ("Sky-Mode") Wave 5 Android Verification — Gates 34–37.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rIN")
class JarvisV75SkyHandoffTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisPipelineDiagnostics.clearAll()
        ProactiveFollowUpMicController.clearForTesting(context)
        SilentHoldMuteController.clearForTesting()
        context.getSharedPreferences(OneSoulHandoffRuntime.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    // ------------------------------------------------------------------
    // Gate 34: Live 2-Way One-Soul Sync, Revision Persistence, Echo-Loop
    //          Prevention, Bounded Outbox & PC Activity Snapshot TTL/Idle
    // ------------------------------------------------------------------
    @Test
    fun gate34_one_soul_sync_revisions_echo_prevention_outbox_and_pc_activity_ttl() {
        val nowMs = AtomicLong(1_700_000_000_000L)
        val rt = OneSoulHandoffRuntime.createForTesting(context, clockMs = { nowMs.get() })

        // 1. Canonical outbound payload increments android_revision monotonically
        val p1 = rt.buildCanonicalOneSoulPayload(syncMode = "delta")
        val p2 = rt.buildCanonicalOneSoulPayload(syncMode = "full")
        assertEquals("one_soul_sync", p1.getString("type"))
        assertEquals("android", p1.getString("origin_device"))
        assertTrue(p2.getLong("android_revision") > p1.getLong("android_revision"))

        // 2. Echo-loop prevention rejects origin_device == "android"
        assertTrue(rt.mergeInboundOneSoulSync(p2))
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.oneSoulEchoLoopsPrevented)
        assertEquals(0L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.oneSoulInboundPcMerges)

        // 3. Inbound PC delta sync merges sanitized turns & persists last_applied_pc_revision
        val inboundPc = JSONObject().apply {
            put("type", OneSoulWireTypes.ONE_SOUL_SYNC)
            put("origin_device", "pc")
            put("pc_revision", 5L)
            put("active_language", "HINGLISH")
            put("active_register", "HINGLISH")
            put("current_mood", "warm")
            put("recent_turns", JSONArray().apply {
                put(JSONObject().apply {
                    put("turn_id", "pc_turn_1")
                    put("role", "assistant")
                    put("text", "<ctrl95>*(sighs)* Aapka kaam ready hai.")
                })
                put(JSONObject().apply {
                    put("turn_id", "pc_turn_2")
                    put("role", "user")
                    put("text", "안녕하세요 테스트")
                })
            })
        }
        assertTrue(rt.mergeInboundOneSoulSync(inboundPc))
        assertEquals(5L, rt.state.value.lastAppliedPcRevision)
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.oneSoulInboundPcMerges)

        // Duplicate/stale PC revision must be dropped as echo
        assertTrue(rt.mergeInboundOneSoulSync(inboundPc))
        assertEquals(2L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.oneSoulEchoLoopsPrevented)

        // New instance simulates reboot and retains persisted monotonic revisions
        val restarted = OneSoulHandoffRuntime.createForTesting(context, clockMs = { nowMs.get() })
        assertEquals(5L, restarted.state.value.lastAppliedPcRevision)
        assertTrue(restarted.state.value.androidRevision >= p2.getLong("android_revision"))

        // 4. Outbox stays strictly bounded <= 50 even after 60 offline enqueues
        repeat(60) { i ->
            restarted.enqueueOutbox(
                JSONObject().apply {
                    put("type", OneSoulWireTypes.ONE_SOUL_SYNC)
                    put("seq", i)
                }
            )
        }
        assertEquals(OneSoulHandoffRuntime.MAX_OUTBOX_ITEMS, restarted.outboxDepth())

        // 5. PC activity snapshot TTL (75s) & 90s idle rule
        val freshActive = PcActivitySnapshotState(
            idleSeconds = 45f,
            pcUnlocked = true,
            pcAudioBusy = false,
            pcVoiceEndpointActive = false,
            activeWindowApp = "code.exe",
            receivedAtMs = nowMs.get()
        )
        assertTrue(freshActive.isEligibleForPcRitual(nowMs.get()))

        // 90s idle => away => Phone fallback
        val idleAway = freshActive.copy(idleSeconds = 90f)
        assertFalse(idleAway.isEligibleForPcRitual(nowMs.get()))

        // Stale snapshot (> 75s) => Phone fallback
        assertFalse(freshActive.isEligibleForPcRitual(nowMs.get() + 75_001L))

        // Competing PC audio busy => Phone fallback
        assertFalse(freshActive.copy(pcAudioBusy = true).isEligibleForPcRitual(nowMs.get()))

        // Disconnect clears PC eligibility immediately
        restarted.handleInboundEnvelope(JSONObject().apply {
            put("type", OneSoulWireTypes.PC_ACTIVITY_SNAPSHOT)
            put("idle_seconds", 10.0)
            put("pc_unlocked", true)
            put("pc_audio_busy", false)
            put("pc_voice_endpoint_active", false)
        })
        assertTrue(restarted.state.value.tunnelConnected)
        restarted.onTunnelDisconnected("test_drop")
        assertFalse(restarted.state.value.tunnelConnected)
        assertFalse(restarted.state.value.pcActivity.isEligibleForPcRitual(nowMs.get()))
    }

    // ------------------------------------------------------------------
    // Gate 35: Single-Arbitrator Ritual Routing, Friction/Pattern Signals,
    //          Multi-Script Confirmation Matcher & Unified Latest-Pending Arbiter
    // ------------------------------------------------------------------
    @Test
    fun gate35_ritual_arbitration_multi_script_confirmation_and_latest_pending_only() {
        val nowMs = AtomicLong(1_700_000_100_000L)
        val rt = OneSoulHandoffRuntime.createForTesting(context, clockMs = { nowMs.get() })

        // 1. Offline/ineligible PC cleanly falls back to PHONE
        val phoneFallbackCalled = AtomicBoolean(false)
        val target = rt.routeRitual(
            ritualId = "rit_morning",
            mediaQuery = "lofi focus",
            runOnPhoneFallback = {
                phoneFallbackCalled.set(true)
                true
            }
        )
        assertEquals("PHONE", target)
        assertTrue(phoneFallbackCalled.get())
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.ritualArbitratorPhoneFallbacks)

        // 2. Inbound PC friction skip increments telemetry counter cleanly
        assertTrue(
            rt.handleInboundEnvelope(
                JSONObject().apply {
                    put("type", OneSoulWireTypes.RITUAL_FRICTION_SKIP)
                    put("ritual_id", "rit_morning")
                    put("elapsed_sec", 4.2)
                    put("reason", "USER_CLOSED_EARLY")
                }
            )
        )
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.ritualPcFrictionSkips)

        // 3. Multi-script confirmation matcher (English, Hinglish, Hindi Devanagari, Bengali)
        assertEquals(UnifiedConfirmationDecision.APPROVE, MultiScriptConfirmationMatcher.classify("yes, go ahead"))
        assertEquals(UnifiedConfirmationDecision.APPROVE, MultiScriptConfirmationMatcher.classify("haan kar do"))
        assertEquals(UnifiedConfirmationDecision.APPROVE, MultiScriptConfirmationMatcher.classify("जी हाँ कर दो"))
        assertEquals(UnifiedConfirmationDecision.APPROVE, MultiScriptConfirmationMatcher.classify("হ্যাঁ করে দাও"))

        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("no cancel"))
        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("nahi mat karo"))
        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("नहीं मत करो"))
        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("না করো না"))
        // Safety rule: DENY always wins ambiguous mixed phrase
        assertEquals(UnifiedConfirmationDecision.DENY, MultiScriptConfirmationMatcher.classify("no wait ok"))
        assertEquals(UnifiedConfirmationDecision.NONE, MultiScriptConfirmationMatcher.classify("tell me the weather"))

        // 4. Unified Confirmation Arbiter resolves ONLY the single most recent non-expired pending approval
        val localResolved = AtomicInteger(0)
        val localLastDecision = AtomicReference<Boolean?>(null)
        val localCreatedAt = nowMs.get() - 5_000L
        val localPending = PendingTierCConfirmation(
            action = PlannedAgentAction(action = "tap_element", targetText = "Pay Now"),
            goal = "Pay bill",
            prompt = "Confirm payment?",
            expiresAtMs = localCreatedAt + OneSoulHandoffRuntime.DEFAULT_APPROVAL_TTL_MS
        )
        rt.setLocalBridges(
            onResolveLocalPendingApproval = { approved ->
                localResolved.incrementAndGet()
                localLastDecision.set(approved)
                true
            },
            onGetLocalPendingConfirmation = { localPending }
        )

        // PC approval arrives LATER (newer than localPending)
        nowMs.set(nowMs.get() + 2_000L)
        rt.handleInboundEnvelope(
            JSONObject().apply {
                put("type", OneSoulWireTypes.SKY_APPROVAL_REQUEST)
                put("approval_id", "pc_appr_1")
                put("summary", "Send email draft")
                put("expires_in_sec", 45.0)
            }
        )
        assertNotNull(rt.state.value.pendingPcApproval)

        // Approving now MUST target ONLY pc_appr_1, NEVER localPending!
        assertTrue(rt.resolveLatestPendingApproval("haan kar do"))
        assertNull(rt.state.value.pendingPcApproval)
        assertEquals(0, localResolved.get())

        // Second utterance now resolves the remaining localPending approval
        assertTrue(rt.resolveLatestPendingApproval("nahi cancel"))
        assertEquals(1, localResolved.get())
        assertEquals(false, localLastDecision.get())

        // 5. Cross-device approval resolution clears stale PC pending card
        rt.handleInboundEnvelope(
            JSONObject().apply {
                put("type", OneSoulWireTypes.SKY_APPROVAL_REQUEST)
                put("approval_id", "pc_appr_2")
                put("summary", "Delete temp export")
                put("expires_in_sec", 45.0)
            }
        )
        rt.handleInboundEnvelope(
            JSONObject().apply {
                put("type", OneSoulWireTypes.SKY_APPROVAL_RESOLVED)
                put("approval_id", "pc_appr_2")
                put("resolved_by", "pc")
            }
        )
        assertNull(rt.state.value.pendingPcApproval)
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.approvalCrossDeviceCancels)
    }

    // ------------------------------------------------------------------
    // Gate 36: Streaming OOM-Safe File Receiver Security Hardening
    //          (Blocklist, Allowlist, Multi-Chunk >256KB SHA-256, Anti-../,
    //           Corrupted Base64, Size Cap & Disconnect Orphan Cleanup)
    // ------------------------------------------------------------------
    @Test
    fun gate36_streaming_file_receiver_security_integrity_and_cleanup() {
        val tempRoot = File(context.cacheDir, "w5_file_receiver_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val acks = mutableListOf<Triple<String, String, String>>()
        val receiver = StreamingFileReceiver(
            context = context,
            baseDirOverride = tempRoot,
            ackEmitter = { _, tid, status, reason -> acks.add(Triple(tid, status, reason)) },
            exportPublicDownloads = false
        )

        // 1. Executable blocklist strictly rejects dangerous extensions
        for (ext in listOf("exe", "apk", "ps1", "js", "bat")) {
            val (ok, reason) = receiver.beginTransfer(
                HandoffFileHeader(
                    handoffId = "ho_bad_$ext",
                    transferId = "tx_bad_$ext",
                    filename = "payload.$ext",
                    mimeType = "application/octet-stream",
                    totalBytes = 128L,
                    totalChunks = 1,
                    expectedSha256 = ""
                , createdAtMs = 1000L
                )
            )
            assertFalse("Expected .$ext blocked", ok)
            assertEquals("BLOCKED_EXTENSION", reason)
        }

        // 2. Anti-path traversal sanitizer strips ../ & slashes
        val sanitized = StreamingFileReceiver.sanitizeFilename("../../Windows/System32/notes?.pdf")
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains("\\"))
        assertTrue(sanitized.endsWith(".pdf"))

        // 3. Multi-chunk (> 256KB) verified SHA-256 transfer succeeds
        val totalLen = 300 * 1024
        val raw = ByteArray(totalLen) { idx -> (idx % 251).toByte() }
        val expectedSha = sha256Hex(raw)
        val chunk0 = raw.copyOfRange(0, 200 * 1024)
        val chunk1 = raw.copyOfRange(200 * 1024, totalLen)

        val (began, _) = receiver.beginTransfer(
            HandoffFileHeader(
                handoffId = "ho_good",
                transferId = "tx_good",
                filename = "report.pdf",
                mimeType = "application/pdf",
                totalBytes = raw.size.toLong(),
                totalChunks = 2,
                expectedSha256 = expectedSha,
                createdAtMs = 1000L
            )
        )
        assertTrue(began)
        assertNull(
            receiver.acceptChunk(
                handoffId = "ho_good",
                transferId = "tx_good",
                chunkIndex = 0,
                totalChunks = 2,
                dataB64 = Base64.encodeToString(chunk0, Base64.NO_WRAP)
            )
        )
        val completed = receiver.acceptChunk(
            handoffId = "ho_good",
            transferId = "tx_good",
            chunkIndex = 1,
            totalChunks = 2,
            dataB64 = Base64.encodeToString(chunk1, Base64.NO_WRAP)
        )
        assertNotNull(completed)
        assertEquals(expectedSha, completed!!.sha256)
        assertEquals(totalLen.toLong(), completed.totalBytes)
        assertTrue(File(completed.appPrivatePath).exists())
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.handoffFilesSha256Verified)

        // 4. Corrupted Base64 aborts transfer, deletes temp, emits INVALID_CHUNK
        acks.clear()
        val (corruptBegan, _) = receiver.beginTransfer(
            HandoffFileHeader("ho_cor", "tx_cor", "notes.txt", "text/plain", 16L, 1, "", 1000L)
        )
        assertTrue(corruptBegan)
        assertNull(receiver.acceptChunk("ho_cor", "tx_cor", 0, 1, "%%%NOT_BASE64%%%"))
        assertEquals(0, receiver.activeTransferCount())
        assertTrue(acks.any { it.first == "tx_cor" && it.third == "INVALID_CHUNK" })

        // 5. SHA-256 mismatch aborts transfer, deletes temp, emits SHA256_MISMATCH
        acks.clear()
        val (shaBegan, _) = receiver.beginTransfer(
            HandoffFileHeader(
                handoffId = "ho_sha",
                transferId = "tx_sha",
                filename = "data.json",
                mimeType = "application/json",
                totalBytes = 4L,
                totalChunks = 1,
                expectedSha256 = "0".repeat(64),
                createdAtMs = 1000L
            )
        )
        assertTrue(shaBegan)
        assertNull(receiver.acceptChunk("ho_sha", "tx_sha", 0, 1, Base64.encodeToString("abcd".toByteArray(), Base64.NO_WRAP)))
        assertTrue(acks.any { it.first == "tx_sha" && it.third == "SHA256_MISMATCH" })

        // 6. Declared > 25MB size rejected immediately
        val (tooBig, bigReason) = receiver.beginTransfer(
            HandoffFileHeader(
                handoffId = "ho_big",
                transferId = "tx_big",
                filename = "movie.mp4",
                mimeType = "video/mp4",
                totalBytes = StreamingFileReceiver.MAX_TOTAL_BYTES + 1L,
                totalChunks = 10,
                expectedSha256 = "",
                createdAtMs = 1000L
            )
        )
        assertFalse(tooBig)
        assertEquals("FILE_TOO_LARGE", bigReason)

        // 7. Disconnect cleans orphan active transfers
        receiver.beginTransfer(
            HandoffFileHeader("ho_orp", "tx_orp", "draft.md", "text/markdown", 10L, 2, "", 1000L)
        )
        assertEquals(1, receiver.activeTransferCount())
        assertEquals(1, receiver.cancelAllOnDisconnect())
        assertEquals(0, receiver.activeTransferCount())

        tempRoot.deleteRecursively()
    }

    // ------------------------------------------------------------------
    // Gate 37: Priority Proactive Speech + 10s Auto-Mic (30s cap), Shields,
    //          4 Wave 5 Live-Voice Tools & DeveloperVaultSheet 16 Counters
    // ------------------------------------------------------------------
    @Test
    fun gate37_proactive_arbiter_mic_extension_tools_and_dev_vault_ui() {
        val nowMs = AtomicLong(1_700_000_200_000L)
        val spokenOrder = mutableListOf<String>()
        val capturedUtterance = AtomicReference("")
        val shieldRef = AtomicReference(Layer7ShieldContext())

        val arbiter = ProactiveSpeechMicArbiter(
            context = context,
            shieldProvider = { shieldRef.get() },
            isLiveVoiceActiveProvider = { false },
            isAppForegroundProvider = { true },
            isDeviceLockedProvider = { false },
            clockMs = { nowMs.get() }
        )
        arbiter.setHandlers(
            onSpeakTts = { text, done ->
                spokenOrder.add(text)
                done()
            },
            onOpenFollowUpMic = {},
            onCapturedUtterance = { u -> capturedUtterance.set(u) }
        )

        // 1. SilentHoldMute blocks proactive speech cleanly
        SilentHoldMuteController.triggerVerbalMute(context, "mute")
        assertEquals("SILENT_HOLD_ACTIVE", arbiter.checkShields())
        SilentHoldMuteController.clearForTesting()

        // 2. Priority items drain and deliver captured follow-up utterances
        arbiter.submit(
            ProactiveAnnouncement(
                id = "a_tw",
                priority = ProactiveEventPriority.TASK_WATCHER,
                spokenText = "Aapka download complete ho gaya hai.",
                createdAtMs = nowMs.get(),
                expiresAtMs = nowMs.get() + 60_000L,
                openFollowUpMic = true
            )
        )
        assertTrue(spokenOrder.any { it.contains("download complete") })
        assertEquals(1L, JarvisPipelineDiagnostics.lastTurnSnapshot.value.taskWatcherAnnouncements)

        arbiter.deliverCapturedUtterance("haan open karo")
        assertEquals("haan open karo", capturedUtterance.get())

        // 3. Mid-speech follow-up mic window extension capped strictly at 30.0s
        ProactiveFollowUpMicController.handleProactiveCheckInCompleted(
            context = context,
            spokenText = "Kya main file kholun?",
            isAppInForeground = true,
            isDeviceLocked = false,
            windowMs = 10_000L
        )
        val extended = ProactiveFollowUpMicController.extendListeningWindowForSpeech(extraMs = 60_000L)
        assertTrue(extended)
        val snap = ProactiveFollowUpMicController.snapshot.value
        assertTrue(snap.remainingSeconds <= (ProactiveFollowUpMicController.MAX_EXTENDED_WINDOW_MS / 1000L).toInt())

        // SecurityException / silent-PCM fallback cleanly drops to notification standby
        ProactiveFollowUpMicController.handleMicCaptureFailureFallback(context, "Alert", "silent_pcm")
        assertEquals(
            "fallback:silent_pcm",
            ProactiveFollowUpMicController.snapshot.value.lastStopReason
        )

        // 4. All 4 Wave 5 tools registered in AssistantPersonality with explicit `required`
        val decls = AssistantPersonality.buildFunctionDeclarations(
            hardwareToolsEnabled = true,
            memoryEnabled = true
        )
        val foundTools = mutableMapOf<String, JSONObject>()
        for (i in 0 until decls.length()) {
            val obj = decls.getJSONObject(i)
            foundTools[obj.getString("name")] = obj
        }
        val expectedWave5Tools = listOf(
            "handoff_teleport",
            "arm_pc_task_watcher",
            "disarm_pc_task_watcher",
            "run_pc_chain"
        )
        for (toolName in expectedWave5Tools) {
            val decl = foundTools[toolName]
            assertNotNull("Missing Wave 5 tool declaration: $toolName", decl)
            val params = decl!!.getJSONObject("parameters")
            assertTrue("Tool $toolName missing explicit required array", params.has("required"))
        }

        // 5. DeveloperVaultSheet renders all 16 Wave 5 telemetry counters
        val wave5Snap = LastTurnPipelineSnapshot(
            oneSoulInboundPcMerges = 3L,
            oneSoulConnectAutoPushes = 2L,
            oneSoulEchoLoopsPrevented = 4L,
            oneSoulOutboxFlushes = 5L,
            ritualArbitratorPcRoutes = 6L,
            ritualArbitratorPhoneFallbacks = 7L,
            ritualPcFrictionSkips = 8L,
            pcPatternProposalsQueued = 9L,
            handoffTeleportsReceived = 10L,
            handoffTeleportsSent = 11L,
            handoffFilesSha256Verified = 12L,
            taskWatcherAnnouncements = 13L,
            taskWatcherShieldBlocks = 14L,
            proactiveAutoMicOpens = 15L,
            proactiveAutoMicSpeechExtensions = 16L,
            approvalCrossDeviceCancels = 17L
        )
        composeRule.setContent {
            JarvisClayTheme {
                DeveloperVaultSheet(
                    config = UserPersonalizationConfig(),
                    bondState = CompanionBondStateRecord(),
                    affectiveState = JarvisAffectiveStateRecord(),
                    acousticMood = AcousticMoodSnapshot(),
                    unresolvedImprintCount = 0,
                    arbitratorState = ArbitratorState(),
                    voiceAwareness = LiveVoiceAwarenessSnapshot(),
                    acousticHardwareStatus = AcousticHardwareStatus(),
                    v5Summary = V5DiagnosticsSummary(),
                    simulatedBioClockPreset = BioClockSimulatedPreset.REAL_CLOCK_AUTO,
                    phase4SimResults = emptyList(),
                    live5sTestCountdownSec = 0,
                    lastTurnDiagnostics = wave5Snap,
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("developer_vault_sheet")
            .performScrollToNode(hasTestTag("dev_vault_yt_auto_ad_skip_row"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dev_vault_yt_auto_ad_skip_row").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dev_vault_yt_auto_ad_skip_row").assertIsDisplayed()

        assertTrue(composeRule.onAllNodesWithText("Wave 5 Sync", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Inbound=3 · AutoPush=2 · EchoSkip=4 · Outbox=5 · PcRoute=6 · PhoneFallback=7 · Friction=8 · Patterns=9", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Wave 5 Handoff", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Rx=10 · Tx=11 · Sha256=12 · WatchAnnounce=13 · WatchShield=14 · MicOpen=15 · MicExt=16 · XDevCancel=17", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
