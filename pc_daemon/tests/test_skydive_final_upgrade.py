"""
Final Skydive-Class Upgrade & Gap-Closure Verification Tests (PC Daemon).

Covers:
1. FloatingSkyOverlay <= 6000ms hard watchdog TTL clamp, Mode A/B accent/label rules,
   coords_are_physical no-double-scaling vs logical DPI scaling, queue loop dispatch for
   show_visual_spotlight / clear_visual_spotlight, and epoch-gated clear.
2. PcLiveVisionStreamer force_first_frame keyframe emission, 0-frame static suppression
   ("skipped_static"), and active_window_rect_fn crop_rect pass-through.
3. CrossAppPlanActVerifyEngine 8-step check-in pause, <1ms Pre-Action Focus Guard via
   active_window_cache, abort_epoch preserving partial verified state for live pivot,
   and Mode A spotlight emission.
4. Strict allowlist/denylist matrix for is_safe_benign_popup_dismiss.
5. build_sky_feedback_message gentle quiet tone compatibility without legacy dead keys.
"""

from __future__ import annotations

import asyncio
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))
PC_DAEMON_DIR = REPO_ROOT / "pc_daemon"
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from pc_daemon.sky.cross_app_chainer import (  # noqa: E402
    CrossAppPlanActVerifyEngine,
    MAX_AUTONOMOUS_CHECKIN_STEPS,
    StepOutcome,
    is_safe_benign_popup_dismiss,
)
from pc_daemon.sky.floating_overlay import (  # noqa: E402
    FloatingSkyOverlay,
    build_sky_feedback_message,
)
from pc_daemon.sky.pc_live_vision_streamer import PcLiveVisionStreamer  # noqa: E402


class _FakeOverlayBackend:
    def __init__(self) -> None:
        self.renders = []
        self.hidden = 0

    def apply_non_activating_styles(self, hwnd: int) -> int:
        return 0x08000088

    def get_active_hwnd(self) -> int:
        return 1

    def is_window_valid(self, hwnd: int) -> bool:
        return True

    def get_monitor_work_area(self, hwnd: int):
        from pc_daemon.sky.protocols import OverlayWorkArea, Rect

        return OverlayWorkArea("D1", Rect(0, 0, 1920, 1040), dpi_x=96, dpi_y=96, is_primary=True)

    def render_hud(self, payload, x: int, y: int, width: int, height: int) -> None:
        self.renders.append((dict(payload), (x, y, width, height)))

    def hide_hud(self) -> None:
        self.hidden += 1


class _FakeCropCaptureBackend:
    def __init__(self, frames) -> None:
        self._frames = list(frames)
        self._idx = 0
        self.crop_rects = []

    def capture_jpeg(self, max_width: int, quality: int, crop_rect=None):
        self.crop_rects.append(crop_rect)
        if not self._frames:
            return None
        frame = self._frames[min(self._idx, len(self._frames) - 1)]
        self._idx += 1
        return frame


class _FakeActiveWindowCache:
    def __init__(self, process_name: str, window_title: str = "Editor") -> None:
        self.process_name = process_name
        self.window_title = window_title

    def get(self, *, force_refresh: bool = False, now_ms=None):
        return SimpleNamespace(process_name=self.process_name, window_title=self.window_title)


class TestSkydiveFinalUpgrade(unittest.TestCase):
    def test_spotlight_clamp_mode_dpi_and_overlay_loop_dispatch(self) -> None:
        backend = _FakeOverlayBackend()
        overlay = FloatingSkyOverlay(backend=backend)
        overlay.start()
        try:
            # TTL clamped strictly to <= 6000ms; physical coords NOT double-scaled at 150% DPI
            p_phys = overlay.show_visual_spotlight(
                {"left": 100, "top": 200, "right": 300, "bottom": 260},
                label="Click Save Button Now Extra Words",
                ttl_ms=30_000,
                dpi_scale=1.5,
                mode="auto_act",
                task_epoch=4,
                coords_are_physical=True,
            )
            self.assertEqual(p_phys["ttl_ms"], 6000)
            self.assertEqual(p_phys["rect"], {"left": 100, "top": 200, "right": 300, "bottom": 260})
            self.assertEqual(p_phys["mode"], "auto_act")
            self.assertEqual(p_phys["label"], "Click Save Button")
            self.assertTrue(p_phys["coords_are_physical"])
            self.assertTrue(overlay.flush_queue_for_sync())
            self.assertTrue(any(r[0].get("type") == "visual_spotlight" for r in backend.renders))

            # Logical coords still scale cleanly when coords_are_physical=False (compat)
            p_log = overlay.show_visual_spotlight(
                {"left": 100, "top": 100, "right": 200, "bottom": 140},
                label="Tap Continue Here",
                ttl_ms=100,
                dpi_scale=1.5,
                mode="guide_me",
                task_epoch=5,
                coords_are_physical=False,
            )
            self.assertEqual(p_log["ttl_ms"], 500)
            self.assertEqual(p_log["rect"]["left"], 150)
            self.assertEqual(p_log["mode"], "guide_me")
            self.assertEqual(p_log["accent"], "#14B8A6")

            # Older epoch clear must NOT dismiss newer epoch spotlight
            self.assertFalse(overlay.clear_visual_spotlight_for_epoch(4))
            self.assertIsNotNone(overlay.active_visual_spotlight())
            self.assertTrue(overlay.clear_visual_spotlight_for_epoch(5))
            self.assertTrue(overlay.flush_queue_for_sync())
            self.assertIsNone(overlay.active_visual_spotlight())
        finally:
            overlay.stop()

    def test_build_sky_feedback_message_gentle_quiet_tone(self) -> None:
        msg_quiet = build_sky_feedback_message(
            {"user_label": "Dost", "active_language": "HINGLISH", "hurt_normalized": 0.45},
            action_kind="transform_done",
        )
        self.assertEqual(msg_quiet, "Ho gaya.")
        msg_flag = build_sky_feedback_message(
            {"user_label": "Dost", "active_language": "HINGLISH", "gentle_quiet_tone": True},
            action_kind="transform_done",
        )
        self.assertEqual(msg_flag, "Ho gaya.")

    def test_live_vision_forces_first_cropped_keyframe_then_skips_static(self) -> None:
        now = [0.0]
        sent = []
        same_frame = (b"\xff\xd8" + b"\x11" * 200, "hash_static")
        diff_frame = (b"\xff\xd8" + b"\xEE" * 200, "hash_moved")
        cap = _FakeCropCaptureBackend([same_frame, same_frame, diff_frame])
        streamer = PcLiveVisionStreamer(
            capture_backend=cap,
            send_frame_fn=lambda data, mime: sent.append((data, mime)),
            active_window_rect_fn=lambda: (40, 50, 800, 600),
            clock_fn=lambda: now[0],
        )

        async def _run():
            streamer.activate_for_task(duration_sec=20.0, force_first_frame=True)
            s1 = await streamer.tick_once()
            now[0] += 1.5
            s2 = await streamer.tick_once()
            now[0] += 1.5
            s3 = await streamer.tick_once()
            return s1, s2, s3

        s1, s2, s3 = asyncio.run(_run())
        self.assertEqual(s1, "sent")
        self.assertEqual(s2, "skipped_static")
        self.assertEqual(s3, "sent")
        self.assertEqual(len(sent), 2)
        self.assertEqual(cap.crop_rects[0], (40, 50, 800, 600))
        self.assertEqual(streamer.stats()["pc_live_vision_frames_skipped_static"], 1)

    def test_chainer_8_step_checkin_focus_guard_abort_epoch_and_spotlight(self) -> None:
        spotlights = []
        cache = _FakeActiveWindowCache(process_name="notepad.exe")
        engine = CrossAppPlanActVerifyEngine(
            active_window_cache=cache,
            spotlight_cb=spotlights.append,
        )

        # 1. 10-step chain pauses cleanly after MAX_AUTONOMOUS_CHECKIN_STEPS (8)
        ten_steps = [
            {
                "step_id": f"s{i}",
                "action": "sky_execute_shortcut",
                "arguments": {"shortcut": "ctrl+s", "rect": {"left": 10, "top": 20, "right": 60, "bottom": 50}},
                "process_name": "notepad.exe",
                "window_title": "Notes - Notepad",
            }
            for i in range(10)
        ]

        res_paused = asyncio.run(
            engine.execute_chain(
                steps=ten_steps,
                step_executor_override=lambda step, dec, attempt: StepOutcome(ok=True, message="Saved", verified=True),
                allow_extended_steps=False,
            )
        )
        self.assertFalse(res_paused.ok)
        self.assertEqual(res_paused.status, "PAUSED")
        self.assertEqual(res_paused.error, "CHECKIN_REQUIRED_AFTER_8_STEPS")
        self.assertEqual(res_paused.completed_steps, MAX_AUTONOMOUS_CHECKIN_STEPS)
        self.assertGreaterEqual(len(spotlights), 1)
        self.assertTrue(spotlights[0]["coords_are_physical"])
        self.assertEqual(spotlights[0]["mode"], "auto_act")

        # 2. abort_epoch preserves partial verified state for live pivot
        snap = engine.abort_epoch(res_paused.completed_steps + 50, reason="USER_REDIRECT")
        self.assertEqual(snap["taskEpoch"], res_paused.completed_steps + 50)
        self.assertTrue(snap["partialCompletedSteps"])
        self.assertEqual(snap["lastVerifiedState"], "Saved")

        # 3. <1ms Pre-Action Focus Guard stops wrong-window shortcut/typing
        cache.process_name = "chrome.exe"
        res_focus = asyncio.run(
            engine.execute_chain(
                steps=[
                    {
                        "step_id": "s1",
                        "action": "sky_execute_shortcut",
                        "arguments": {"shortcut": "ctrl+a"},
                        "process_name": "notepad.exe",
                        "window_title": "Notes",
                    }
                ],
                step_executor_override=lambda step, dec, attempt: StepOutcome(ok=True, message="Typed", verified=True),
            )
        )
        self.assertFalse(res_focus.ok)
        self.assertEqual(res_focus.status, "PAUSED")
        self.assertEqual(res_focus.error, "FOCUS_CHANGED_PRE_ACTION")

    def test_benign_popup_dismiss_allowlist_and_denylist(self) -> None:
        self.assertTrue(is_safe_benign_popup_dismiss("Cookie Preferences", "Accept cookies", "privacy banner"))
        self.assertTrue(is_safe_benign_popup_dismiss("Subscribe to Newsletter", "Not now", "promo"))
        self.assertTrue(is_safe_benign_popup_dismiss("Website Consent", "Reject all", "cookies"))
        # Strict denylist blocks
        self.assertFalse(is_safe_benign_popup_dismiss("App Permission", "Allow access", "camera"))
        self.assertFalse(is_safe_benign_popup_dismiss("User Account Control", "Dismiss", "security administrator"))
        self.assertFalse(is_safe_benign_popup_dismiss("HDFC Bank OTP", "Close", "upi payment cookie"))
        self.assertFalse(is_safe_benign_popup_dismiss("Cookie Banner", "Delete", "cookies"))
        self.assertFalse(is_safe_benign_popup_dismiss("Checkout", "Confirm order", "newsletter"))
        self.assertFalse(is_safe_benign_popup_dismiss("Generic Dialog", "OK", ""))


if __name__ == "__main__":
    unittest.main()
