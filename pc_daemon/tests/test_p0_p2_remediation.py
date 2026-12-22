"""
P0-P2 Remediation & Windows PC-Only Top-Center Mini Status Pill Regression Suite.

Verifies:
1. Active-only Top-Center Mini Status Pill states (`idle` hidden, `listening` #22C55E,
   `speaking` #3B82F6, `working` #C4623F, `guide` #14B8A6) and `format_pill_label()`.
2. Win32 window-style separation:
   - `WS_EX_TRANSPARENT` strictly PRESENT on `SPOTLIGHT_EX_STYLE_MASK`.
   - `WS_EX_TRANSPARENT` strictly ABSENT on `PILL_EX_STYLE_MASK` so `X` Stop is clickable.
   - `MA_NOACTIVATE == 3` so clicking `X` triggers `ABORT_EPOCH` without stealing focus.
3. `_Win32MiniStatusPillWindow.simulate_click_local()` ignores body clicks and fires
   `trigger_pill_stop()` -> `ABORT_EPOCH` + clears spotlight + hides pill on `X` rect click.
4. `_Win32SystemTrayIcon` guarantees idempotent `NIM_DELETE` teardown on `FloatingSkyOverlay.stop()`.
5. `JarvisPcDaemonServer._route_pc_live_voice_tool` handles `sky_uia_inspect`, `sky_uia_act`,
   `sky_visual_spotlight`, `sky_execute_chain`, and `sky_abort_epoch` directly with zero
   fallthrough to `dispatch_capability`, and `_on_pc_live_voice_state_change` drives pill states.
"""

from __future__ import annotations

import asyncio
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))
PC_DAEMON_DIR = REPO_ROOT / "pc_daemon"
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from pc_daemon.jarvis_pc_daemon import JarvisPcDaemonServer  # noqa: E402
from pc_daemon.sky.floating_overlay import (  # noqa: E402
    DEFAULT_PILL_HEIGHT,
    DEFAULT_PILL_WIDTH,
    FloatingSkyOverlay,
    MA_NOACTIVATE,
    PILL_ACCENTS,
    PILL_EX_STYLE_MASK,
    PILL_STATE_GUIDE,
    PILL_STATE_IDLE,
    PILL_STATE_LISTENING,
    PILL_STATE_SPEAKING,
    PILL_STATE_WORKING,
    PILL_STOP_BUTTON_WIDTH,
    SPOTLIGHT_EX_STYLE_MASK,
    WS_EX_NOACTIVATE,
    WS_EX_TOPMOST,
    WS_EX_TOOLWINDOW,
    WS_EX_TRANSPARENT,
    _Win32MiniStatusPillWindow,
    _Win32SystemTrayIcon,
    compute_top_center_pill_bounds,
    format_pill_label,
)
from pc_daemon.sky.protocols import OverlayWorkArea, Rect  # noqa: E402


class _FakeOverlayBackend:
    def __init__(self) -> None:
        self.renders = []
        self.hidden = 0

    def apply_non_activating_styles(self, hwnd: int) -> int:
        return WS_EX_NOACTIVATE | WS_EX_TOPMOST | WS_EX_TOOLWINDOW

    def get_active_hwnd(self) -> int:
        return 101

    def is_window_valid(self, hwnd: int) -> bool:
        return True

    def get_monitor_work_area(self, hwnd: int) -> OverlayWorkArea:
        return OverlayWorkArea("D1", Rect(0, 0, 1920, 1040), dpi_x=144, dpi_y=144, is_primary=True)

    def render_hud(self, payload, x: int, y: int, width: int, height: int) -> None:
        self.renders.append((dict(payload), (x, y, width, height)))

    def hide_hud(self) -> None:
        self.hidden += 1


class TestP0P2RemediationAndMiniPill(unittest.TestCase):
    def test_pill_states_accents_and_labels(self) -> None:
        self.assertEqual(PILL_ACCENTS[PILL_STATE_LISTENING], "#22C55E")
        self.assertEqual(PILL_ACCENTS[PILL_STATE_SPEAKING], "#3B82F6")
        self.assertEqual(PILL_ACCENTS[PILL_STATE_WORKING], "#C4623F")
        self.assertEqual(PILL_ACCENTS[PILL_STATE_GUIDE], "#14B8A6")

        self.assertEqual(format_pill_label(PILL_STATE_IDLE, "ignored"), "")
        self.assertEqual(format_pill_label(PILL_STATE_LISTENING), "Listening...")
        self.assertEqual(format_pill_label(PILL_STATE_LISTENING, "Listening 10s..."), "Listening 10s...")
        self.assertEqual(format_pill_label(PILL_STATE_SPEAKING), "Speaking...")
        self.assertEqual(format_pill_label(PILL_STATE_GUIDE), "Guide: Click highlighted item")
        self.assertEqual(format_pill_label(PILL_STATE_GUIDE, "Tap Submit"), "Guide: Tap Submit")
        self.assertEqual(format_pill_label(PILL_STATE_WORKING, "Opening Chrome"), "Working: Opening Chrome")
        long_label = format_pill_label(PILL_STATE_WORKING, "Navigating deeply into settings menu right now")
        self.assertTrue(long_label.startswith("Working: "))
        self.assertTrue(long_label.endswith("..."))

    def test_window_style_separation_and_dpi_top_center_bounds(self) -> None:
        self.assertEqual(MA_NOACTIVATE, 3)
        self.assertTrue(bool(SPOTLIGHT_EX_STYLE_MASK & WS_EX_TRANSPARENT))
        self.assertTrue(bool(SPOTLIGHT_EX_STYLE_MASK & WS_EX_NOACTIVATE))
        self.assertFalse(bool(PILL_EX_STYLE_MASK & WS_EX_TRANSPARENT))
        self.assertTrue(bool(PILL_EX_STYLE_MASK & WS_EX_NOACTIVATE))
        self.assertTrue(bool(PILL_EX_STYLE_MASK & WS_EX_TOPMOST))
        self.assertTrue(bool(PILL_EX_STYLE_MASK & WS_EX_TOOLWINDOW))

        wa = OverlayWorkArea("D1", Rect(0, 0, 1920, 1040), dpi_x=144, dpi_y=144, is_primary=True)
        x, y, w, h, close_rect = compute_top_center_pill_bounds(wa)
        self.assertEqual(w, int(round(DEFAULT_PILL_WIDTH * 1.5)))
        self.assertEqual(h, int(round(DEFAULT_PILL_HEIGHT * 1.5)))
        self.assertEqual(x, (1920 - w) // 2)
        self.assertGreaterEqual(y, 6)
        self.assertEqual(close_rect[2], w)
        self.assertGreaterEqual(close_rect[2] - close_rect[0], PILL_STOP_BUTTON_WIDTH)

    def test_pill_close_hit_test_and_abort_epoch_without_body_click(self) -> None:
        aborts = []
        pill = _Win32MiniStatusPillWindow(on_stop_cb=lambda: aborts.append("stop"))
        pill._visible = True
        pill._close_rect_local = (242, 0, 276, 40)

        # Clicking pill body must NOT trigger stop
        self.assertFalse(pill.simulate_click_local(80, 20))
        self.assertEqual(aborts, [])

        # Clicking inside X Stop button triggers stop
        self.assertTrue(pill.simulate_click_local(260, 20))
        self.assertEqual(aborts, ["stop"])

        # Hidden pill ignores clicks completely
        pill._visible = False
        self.assertFalse(pill.simulate_click_local(260, 20))
        self.assertEqual(aborts, ["stop"])

        # Full FloatingSkyOverlay integration: spotlight drives pill -> X stop aborts epoch & clears both
        backend = _FakeOverlayBackend()
        overlay = FloatingSkyOverlay(backend=backend)
        epoch_calls = []
        overlay.set_abort_epoch_callback(lambda epoch, reason: epoch_calls.append((epoch, reason)))
        overlay.start()
        try:
            self.assertFalse(overlay.is_pill_visible())
            self.assertEqual(overlay.pill_state(), PILL_STATE_IDLE)

            overlay.show_visual_spotlight(
                {"left": 100, "top": 100, "right": 240, "bottom": 160},
                label="Confirm",
                mode="guide_me",
                task_epoch=9,
            )
            self.assertTrue(overlay.is_pill_visible())
            self.assertEqual(overlay.pill_state(), PILL_STATE_GUIDE)
            self.assertEqual(overlay.pill_snapshot()["exStyle"], PILL_EX_STYLE_MASK)
            self.assertEqual(overlay.spotlight_ex_style, SPOTLIGHT_EX_STYLE_MASK)
            self.assertFalse(overlay.pill_snapshot()["clickThrough"])
            self.assertTrue(overlay.pill_snapshot()["noActivate"])

            res = overlay.trigger_pill_stop(reason="PILL_X_CLICK")
            self.assertTrue(res["aborted"])
            self.assertEqual(res["taskEpoch"], 9)
            self.assertFalse(overlay.is_pill_visible())
            self.assertEqual(overlay.pill_state(), PILL_STATE_IDLE)
            self.assertIsNone(overlay.active_visual_spotlight())
            self.assertEqual(epoch_calls, [(9, "PILL_X_CLICK")])
            self.assertTrue(overlay.flush_queue_for_sync())
        finally:
            overlay.stop()

    def test_system_tray_idempotent_nim_delete_on_overlay_stop(self) -> None:
        recorded_calls = []

        def _fake_shell_notify(message: int, hwnd: int = 0) -> bool:
            recorded_calls.append((message, hwnd))
            return True

        with patch.object(_Win32SystemTrayIcon, "_call_shell_notify", side_effect=_fake_shell_notify):
            tray = _Win32SystemTrayIcon()
            self.assertTrue(tray.ensure_added(hwnd=1234))
            self.assertTrue(tray.ensure_added(hwnd=1234))
            self.assertTrue(tray.status()["added"])
            tray.update_tooltip("JARVIS PC — Listening...")
            self.assertEqual(tray.status()["tooltip"], "JARVIS PC — Listening...")
            self.assertTrue(tray.remove())
            self.assertFalse(tray.remove())
            st = tray.status()
            self.assertFalse(st["added"])
            self.assertTrue(st["deleted"])
            self.assertEqual(st["delete_calls"], 1)
            self.assertEqual(
                recorded_calls,
                [
                    (_Win32SystemTrayIcon.NIM_ADD, 1234),
                    (_Win32SystemTrayIcon.NIM_MODIFY, 1234),
                    (_Win32SystemTrayIcon.NIM_DELETE, 1234),
                ],
            )

            recorded_calls.clear()
            overlay = FloatingSkyOverlay(backend=_FakeOverlayBackend())
            overlay.start()
            self.assertTrue(overlay.flush_queue_for_sync())
            overlay.stop()
            # Calling stop twice must keep NIM_DELETE idempotent
            overlay.stop()
            t_stat = overlay.tray_status()
            self.assertFalse(t_stat["added"])
            self.assertTrue(t_stat["deleted"])
            self.assertEqual(t_stat["delete_calls"], 1)
            self.assertEqual(
                [msg for msg, _hwnd in recorded_calls],
                [_Win32SystemTrayIcon.NIM_ADD, _Win32SystemTrayIcon.NIM_DELETE],
            )

    def test_daemon_live_voice_routes_all_five_sky_rpcs_and_drives_pill(self) -> None:
        daemon = object.__new__(JarvisPcDaemonServer)
        daemon.abort_token = MagicMock()
        daemon.abort_token.is_cancelled.return_value = False
        daemon.kill_switch = MagicMock()
        daemon.kill_switch.is_aborted.return_value = False
        daemon._loop = None
        daemon.secure_key_vault = MagicMock()
        daemon.secure_key_vault.get_api_key.return_value = ""
        daemon.pc_live_voice = SimpleNamespace(state="IDLE")
        daemon.live_vision_streamer = MagicMock()
        daemon.floating_overlay = FloatingSkyOverlay(backend=_FakeOverlayBackend())

        fake_node = SimpleNamespace(node_id=7, name="Submit Button")
        fake_snap = SimpleNamespace(ok=True, hwnd=55, nodes=[fake_node], to_dict=lambda: {"ok": True, "hwnd": 55, "nodes": [{"nodeId": 7, "name": "Submit Button"}]})
        daemon.uia_engine = MagicMock()
        daemon.uia_engine.inspect_window.return_value = fake_snap
        daemon.uia_engine.execute_semantic_action.return_value = SimpleNamespace(
            ok=True,
            pattern_used="InvokePattern",
            fallback_needed=False,
            privacy_blocked=False,
            elevated_blocked=False,
            error="",
            message="Invoked",
            data={},
        )

        daemon.cross_app_chainer = MagicMock()
        async def _fake_chain(**kwargs):
            return SimpleNamespace(to_dict=lambda: {"ok": True, "status": "COMPLETED", "goal": kwargs.get("goal", "")})
        daemon.cross_app_chainer.execute_chain = _fake_chain
        daemon.cross_app_chainer.abort_epoch.return_value = {"taskEpoch": 12, "aborted": True}

        # 1. sky_uia_inspect
        r_insp = daemon._route_pc_live_voice_tool("sky_uia_inspect", {"hwnd": 55})
        self.assertTrue(r_insp["ok"])
        self.assertEqual(r_insp["tool"], "sky_uia_inspect")

        # 2. sky_uia_act
        r_act = daemon._route_pc_live_voice_tool("sky_uia_act", {"hwnd": 55, "name": "submit", "action": "invoke"})
        self.assertTrue(r_act["ok"])
        self.assertEqual(r_act["tool"], "sky_uia_act")
        self.assertEqual(r_act["patternUsed"], "InvokePattern")

        # 3. sky_visual_spotlight (also activates pill)
        r_spot = daemon._route_pc_live_voice_tool("sky_visual_spotlight", {"rect": {"left": 10, "top": 20, "right": 120, "bottom": 60}, "label": "Next", "mode": "guide_me", "task_epoch": 12})
        self.assertTrue(r_spot["ok"])
        self.assertEqual(r_spot["tool"], "sky_visual_spotlight")
        self.assertTrue(daemon.floating_overlay.is_pill_visible())
        self.assertEqual(daemon.floating_overlay.pill_state(), PILL_STATE_GUIDE)

        # 4. sky_execute_chain
        r_chain = daemon._route_pc_live_voice_tool("sky_execute_chain", {"goal": "Open notes"})
        self.assertTrue(r_chain["ok"])
        self.assertEqual(r_chain["tool"], "sky_execute_chain")

        # 5. sky_abort_epoch
        r_abort = daemon._route_pc_live_voice_tool("sky_abort_epoch", {"task_epoch": 12, "reason": "BARGE_IN"})
        self.assertTrue(r_abort["ok"])
        self.assertEqual(r_abort["tool"], "sky_abort_epoch")
        self.assertIsNone(daemon.floating_overlay.active_visual_spotlight())
        self.assertEqual(daemon.floating_overlay.pill_state(), PILL_STATE_IDLE)

        # Voice state callbacks drive the Top-Center Mini Status Pill cleanly
        daemon._on_pc_live_voice_state_change("CONTINUOUS_LIVE")
        self.assertTrue(daemon.floating_overlay.is_pill_visible())
        self.assertEqual(daemon.floating_overlay.pill_state(), PILL_STATE_LISTENING)
        daemon._on_pc_live_voice_state_change("PROCESSING_AND_SPEAKING")
        self.assertEqual(daemon.floating_overlay.pill_state(), PILL_STATE_SPEAKING)
        daemon._on_pc_live_voice_state_change("FOLLOW_UP_10S")
        self.assertEqual(daemon.floating_overlay.pill_snapshot()["label"], "Listening 10s...")
        daemon._on_pc_live_voice_state_change("IDLE")
        self.assertFalse(daemon.floating_overlay.is_pill_visible())

    def test_win32_wndproc_and_hook_callbacks_always_return_int(self) -> None:
        from pc_daemon.sky.floating_overlay import (
            _WM_MOUSEACTIVATE,
            _WM_NCDESTROY,
            _pill_wnd_proc,
            _spotlight_wnd_proc,
            coerce_win32_lresult,
        )
        from pc_daemon.sky.hotkey_hub import wrap_hook_callback_int

        self.assertEqual(coerce_win32_lresult(None), 0)
        self.assertEqual(coerce_win32_lresult("bad"), 0)
        self.assertEqual(coerce_win32_lresult(3), 3)

        # WNDPROC callbacks never return None under normal, WM_MOUSEACTIVATE, or error inputs
        res_spot = _spotlight_wnd_proc(0, _WM_NCDESTROY, 0, 0)
        self.assertIsInstance(res_spot, int)
        res_pill_ma = _pill_wnd_proc(0, _WM_MOUSEACTIVATE, 0, 0)
        self.assertIs(type(res_pill_ma), int)
        self.assertEqual(res_pill_ma, MA_NOACTIVATE)
        res_pill_err = _pill_wnd_proc(None, None, None, None)  # type: ignore[arg-type]
        self.assertIs(type(res_pill_err), int)
        self.assertEqual(res_pill_err, 0)

        # Hook wrapper guarantees explicit int when upstream SystemHook._handler returns None or raises
        none_hook = wrap_hook_callback_int(lambda n, w, l: None)
        self.assertIs(type(none_hook(0, 0, 0)), int)
        self.assertEqual(none_hook(0, 0, 0), 0)

        def _boom(*_a):
            raise RuntimeError("hook teardown race")

        err_hook = wrap_hook_callback_int(_boom)
        self.assertIs(type(err_hook(0, 0, 0)), int)
        self.assertEqual(err_hook(0, 0, 0), 0)

        pass_hook = wrap_hook_callback_int(lambda n, w, l: 42)
        self.assertEqual(pass_hook(0, 0, 0), 42)


if __name__ == "__main__":
    unittest.main()
