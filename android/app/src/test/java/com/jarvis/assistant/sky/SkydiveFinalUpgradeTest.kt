package com.jarvis.assistant.sky

import com.jarvis.assistant.automation.AndroidAutonomousAgent
import com.jarvis.assistant.automation.GroundedScreenSnapshot
import com.jarvis.assistant.automation.GroundedUiElement
import com.jarvis.assistant.automation.ScreenFingerprint
import com.jarvis.assistant.automation.TaskEpochCoordinator
import com.jarvis.assistant.vision.VisionFrameArbitrator
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests covering the final Skydive-class Android upgrade:
 * - TaskEpochCoordinator monotonic epochs, <1ms stale rejection, one-shot <=60 token pivot note
 * - SkyVisualSpotlightPayload <= 6000ms hard watchdog clamp & SpotlightMode wire round-trip
 * - VisionFrameArbitrator forced first keyframe + 0-frame static suppression
 * - AndroidAutonomousAgent.isSafeBenignPopupDismiss strict allowlist/denylist matrix
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rIN")
class SkydiveFinalUpgradeTest {

    @Before
    fun setUp() {
        TaskEpochCoordinator.resetForTesting()
        VisionFrameArbitrator.resetForTesting()
    }

    @After
    fun tearDown() {
        TaskEpochCoordinator.resetForTesting()
        VisionFrameArbitrator.resetForTesting()
    }

    @Test
    fun taskEpochCoordinator_enforcesMonotonicAbortAndOneShotPivotNote() {
        val e1 = TaskEpochCoordinator.beginNewEpoch()
        assertTrue(TaskEpochCoordinator.isCurrent(e1))
        TaskEpochCoordinator.recordVerifiedStep(e1, "open_youtube", "com.google.android.youtube")
        TaskEpochCoordinator.recordVerifiedStep(e1, "search_track", "com.google.android.youtube")

        val snap = TaskEpochCoordinator.abortAndPivot(reason = "USER_REDIRECT")
        assertTrue(snap.nextEpoch > e1)
        assertFalse(TaskEpochCoordinator.isCurrent(e1))
        assertTrue(TaskEpochCoordinator.isCurrent(snap.nextEpoch))

        val note = TaskEpochCoordinator.consumeOneShotPivotContextNote()
        assertNotNull(note)
        assertTrue(note!!.startsWith("[LIVE_PIVOT_CONTEXT]"))
        assertTrue(note.contains("open_youtube"))
        // Rough token safety ceiling: <= 60 tokens (<= 280 chars for ASCII)
        assertTrue("Pivot note too long: ${note.length}", note.length <= 280)

        // Strictly one-shot: auto-cleared immediately after 1 consume
        assertNull(TaskEpochCoordinator.consumeOneShotPivotContextNote())
    }

    @Test
    fun visualSpotlightPayload_clampsTtlTo6SecondsAndPreservesMode() {
        val raw = SkyVisualSpotlightPayload(
            spotlightId = "sp_1",
            left = 10,
            top = 20,
            right = 110,
            bottom = 80,
            label = "Tap here",
            ttlMs = 30_000L,
            mode = SpotlightMode.GUIDE_ME,
            taskEpoch = 7L,
            coordsArePhysical = true
        )
        val json: JSONObject = raw.toJson()
        assertEquals(6_000L, json.getLong("ttl_ms"))
        assertEquals("guide_me", json.getString("mode"))
        assertEquals(7L, json.getLong("task_epoch"))
        assertTrue(json.getBoolean("coords_are_physical"))

        val parsed = SkyVisualSpotlightPayload.fromJson(json)
        assertEquals(SpotlightMode.GUIDE_ME, parsed.mode)
        assertEquals(6_000L, parsed.ttlMs)
        assertEquals(7L, parsed.taskEpoch)
        assertEquals(SpotlightMode.AUTO_ACT, SpotlightMode.fromWire("unknown"))
    }

    @Test
    fun visionFrameArbitrator_emitsImmediateKeyframeThenSuppressesStaticFrames() {
        VisionFrameArbitrator.requestImmediateKeyframe()
        assertTrue(VisionFrameArbitrator.shouldEmitFrameForDiff(0.0f))
        // Immediately subsequent static frames are suppressed (0 frames)
        assertFalse(VisionFrameArbitrator.shouldEmitFrameForDiff(0.0f))
        assertFalse(VisionFrameArbitrator.shouldEmitFrameForDiff(0.01f))
        // Meaningful change emits
        assertTrue(VisionFrameArbitrator.shouldEmitFrameForDiff(0.15f))

        // Privacy blackout always suppresses even if keyframe requested
        VisionFrameArbitrator.reportSecureWindowBlackout("FLAG_SECURE")
        VisionFrameArbitrator.requestImmediateKeyframe()
        assertFalse(VisionFrameArbitrator.shouldEmitFrameForDiff(1.0f))
    }

    @Test
    fun benignPopupDismiss_strictlyAllowsCookiesAndBlocksSensitiveDialogs() {
        val agent = AndroidAutonomousAgent()
        fun snap(pkg: String, vararg labels: String): GroundedScreenSnapshot {
            val els = labels.mapIndexed { idx, lbl ->
                GroundedUiElement(
                    id = idx + 1,
                    text = lbl,
                    contentDescription = "",
                    className = "android.widget.Button",
                    viewId = "btn_$idx",
                    centerX = 100,
                    centerY = 100,
                    left = 50,
                    top = 70,
                    right = 150,
                    bottom = 130,
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false
                )
            }
            return GroundedScreenSnapshot(
                packageName = pkg,
                widthPx = 1080,
                heightPx = 2400,
                elements = els,
                fingerprint = ScreenFingerprint(pkg, "", els.size, "fp", 0L)
            )
        }

        val cookieSnap = snap("com.android.chrome", "We use cookies to improve experience", "Accept cookies")
        assertTrue(agent.isSafeBenignPopupDismiss(cookieSnap, cookieSnap.elements[1]))

        val newsletterSnap = snap("com.android.chrome", "Subscribe to newsletter", "Not now")
        assertTrue(agent.isSafeBenignPopupDismiss(newsletterSnap, newsletterSnap.elements[1]))

        val permSnap = snap("com.android.permissioncontroller", "Allow camera permission?", "Allow")
        assertFalse(agent.isSafeBenignPopupDismiss(permSnap, permSnap.elements[1]))

        val bankSnap = snap("com.hdfc.bank", "UPI payment OTP verification", "Close")
        assertFalse(agent.isSafeBenignPopupDismiss(bankSnap, bankSnap.elements[1]))

        val deleteSnap = snap("com.example.app", "Cookie banner", "Delete")
        assertFalse(agent.isSafeBenignPopupDismiss(deleteSnap, deleteSnap.elements[1]))
    }
}
