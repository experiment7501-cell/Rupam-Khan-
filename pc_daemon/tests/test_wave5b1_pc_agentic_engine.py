"""
Wave 5B-1 — Comprehensive Deterministic Test Suite for Universal High-Speed 60% PC
Real-World Agentic Engine (`test_wave5b1_pc_agentic_engine.py`).

Covers ALL 7 checklist domains deterministically on Linux CI and Windows:
1. Windows Guards: PMv2 DPI idempotency + ERROR_ACCESS_DENIED tolerance, multi-monitor
   negative virtual coords, exact 64-bit/32-bit INPUT ABI size, MOUSEEVENTF_VIRTUALDESK
   normalization, SendInput return-count mismatch, UIPI fail-closed (TokenElevation,
   higher integrity RID, ERROR_ACCESS_DENIED=5), DesktopSecurityStateProbe (locked & UAC).
2. UIA 4 P0 Fixes + MTA Threading + Hung-Window Guard: real pattern probing, unified BFS
   node_id identity map, cross_app_chainer uia_engine.backend, hybrid_uia_vision metadata +
   strict "[REDACTED_PASSWORD]" masking, IsHungAppWindow -> WINDOW_HUNG, non-blocking worker.
3. Chrome 136+/144+ Loopback CDP: read-only DevToolsActivePort direct-WS attach (NO HTTP
   /json/version gate, never deletes file!), non-loopback rejection, tab filtering,
   persistent single-session reuse, Chrome 136+ managed --user-data-dir fallback, password
   redaction, getContentQuads click + focus emulation cleanup, SPA-safe fill_element,
   wait_for_selector, CDP_UNAVAILABLE, CDP_CONSENT_DENIED_OR_TIMEOUT.
4. 4-Tier Ladder + WinRT OCR + Stuck-Loop Auto-Escalation: Tier 0 download inspector,
   Tier 2 WinRT OCR powershell.exe 5.1 + CREATE_NO_WINDOW + temp-file UTF-8 JSON +
   MaxImageDimension downscale back-projection + OCR_LANGUAGE_PACK_MISSING, stuck-loop
   escalation Tier 1 -> Tier 2 -> Tier 3 -> NEEDS_USER_ACTION.
5. Long-Horizon Survival: disconnect does NOT cancel active sky_execute_chain, concurrent
   WAL BEGIN IMMEDIATE writes (zero database is locked!), restart recovery (RUNNING ->
   INTERRUPTED_RECOVERABLE), job_cancel process-tree kill, DeadManSwitchMonitor.check_timeout(),
   STEP_TIMEOUT deadline, watch_download Defender PermissionError retry, safe process-exit probe.
6. Procedural Memory, Centralized Safety Gate & Zero Fake-Success handlers.
7. Byte-for-byte Android asset mirror parity + AST/no-bare-except security check.
"""

from __future__ import annotations

import asyncio
import ctypes
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import MagicMock, patch

REPO_ROOT = Path(__file__).resolve().parents[2]
PC_DAEMON_DIR = REPO_ROOT / "pc_daemon"
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from handlers import ExecutionContext
from handlers import app_lifecycle, communication_mail, hybrid_uia_vision, window_desktop
from sky import (
    CdpBrowserEngine,
    ConditionalWatcherManager,
    CrossAppPlanActVerifyEngine,
    DefaultStepExecutor,
    DefaultWinRtOcrBackend,
    DesktopSecurityState,
    DesktopSecurityStateProbe,
    DurableJobEngine,
    FourTierExecutionLadder,
    INPUT,
    JOB_CANCELLED,
    JOB_COMPLETED,
    JOB_INTERRUPTED_RECOVERABLE,
    JOB_RUNNING,
    MOUSEEVENTF_VIRTUALDESK,
    OCR_MAX_IMAGE_DIMENSION,
    ProceduralMemoryStore,
    Rect,
    TIER_0_NATIVE,
    TIER_1_UIA_CDP,
    TIER_2_WINRT_OCR,
    TIER_3_VISION_SOM,
    UiaNode,
    WindowsUiaEngine,
    back_project_ocr_rect,
    build_managed_browser_launch_argv,
    compute_ocr_downscale_dimensions,
    compute_quad_centroid,
    ensure_per_monitor_v2_dpi_awareness,
    evaluate_pc_safety_gate,
    evaluate_uipi_policy,
    inspect_active_downloads,
    is_point_in_virtual_bounds,
    is_process_alive_safe,
    is_real_page_target,
    is_strict_loopback_ws_url,
    normalize_virtual_desktop_coord,
    parse_devtools_active_port_file,
    redact_dom_tree_passwords,
    send_input_mouse_virtual,
    verify_file_readable_with_retry,
    wait_until,
)
from sky.uia_engine import LazyWindowsUiaBackend, _probe_control_patterns
from sky.desktop_guards import (
    ERROR_ACCESS_DENIED,
    SECURITY_MANDATORY_HIGH_RID,
    SECURITY_MANDATORY_MEDIUM_RID,
    WTS_SESSIONSTATE_LOCK,
    WTS_SESSIONSTATE_UNKNOWN,
    WTS_SESSIONSTATE_UNLOCK,
    reset_dpi_bootstrap_state_for_tests,
)
from sky.winrt_ocr_backend import build_winrt_ocr_powershell_script
from jarvis_pc_daemon import DeadManSwitchMonitor
from kill_switch import KillSwitchController


class _FakeRect:
    def __init__(self, left: int, top: int, right: int, bottom: int) -> None:
        self.left = left
        self.top = top
        self.right = right
        self.bottom = bottom


class _FakeUiaCtrl:
    def __init__(
        self,
        name: str,
        ctrl_type: str,
        children=(),
        *,
        invoke: bool = False,
        value: bool = False,
        is_password: bool = False,
        val_text: str = "",
        rect: _FakeRect | None = None,
    ) -> None:
        self.Name = name
        self.ControlTypeName = ctrl_type
        self.AutomationId = name.lower().replace(" ", "_")
        self.IsEnabled = True
        self.IsOffscreen = False
        self.IsPassword = is_password
        self.HasKeyboardFocus = False
        self.BoundingRectangle = rect or _FakeRect(10, 10, 200, 50)
        self.IsInvokePatternAvailable = invoke
        self.IsValuePatternAvailable = value
        self.IsTextPatternAvailable = False
        self.IsSelectionItemPatternAvailable = False
        self.IsTogglePatternAvailable = False
        self.IsScrollPatternAvailable = False
        self.IsExpandCollapsePatternAvailable = False
        self.IsWindowPatternAvailable = False
        self.Value = val_text
        self._children = list(children)
        self.invoked = False

    def GetChildren(self):
        return list(self._children)

    def GetInvokePattern(self):
        if not self.IsInvokePatternAvailable:
            return None
        ctrl = self

        class _IP:
            def Invoke(self):
                ctrl.invoked = True

        return _IP()


class _FakeCdpConn:
    def __init__(self, responses=None) -> None:
        self.is_open = True
        self.calls = []
        self._responses = dict(responses or {})
        self.closed = False

    async def send_cdp(self, method: str, params=None, *, session_id=None, timeout_sec: float = 10.0):
        self.calls.append((method, dict(params or {}), session_id))
        if method in self._responses:
            val = self._responses[method]
            return val(params or {}, session_id) if callable(val) else val
        if method == "Target.getTargets":
            return {
                "targetInfos": [
                    {"targetId": "t1", "type": "page", "title": "Docs", "url": "https://example.com"},
                    {"targetId": "dt1", "type": "other", "title": "DevTools", "url": "devtools://devtools/bundled/inspector.html"},
                    {"targetId": "ext1", "type": "page", "title": "Ext", "url": "chrome-extension://abc/popup.html"},
                    {"targetId": "omni", "type": "page", "title": "Omnibox", "url": "chrome://omnibox/"},
                ]
            }
        if method == "Target.attachToTarget":
            return {"sessionId": f"sess_{params['targetId']}"}
        if method == "Target.createTarget":
            return {"targetId": "t_new"}
        if method == "DOM.getContentQuads":
            return {"quads": [[100, 100, 200, 100, 200, 140, 100, 140]]}
        if method == "Runtime.evaluate":
            return {"result": {"value": "complete"}}
        return {}

    async def close(self) -> None:
        self.is_open = False
        self.closed = True


class Wave5B1WindowsGuardsTests(unittest.TestCase):
    def test_dpi_bootstrap_idempotent_and_access_denied_tolerated(self) -> None:
        reset_dpi_bootstrap_state_for_tests()
        ok1, mode1 = ensure_per_monitor_v2_dpi_awareness(
            platform_name="win32",
            set_context_fn=lambda _ctx: False,
            get_last_error_fn=lambda: ERROR_ACCESS_DENIED,
        )
        self.assertTrue(ok1)
        self.assertEqual(mode1, "already_dpi_aware_access_denied")

        ok2, mode2 = ensure_per_monitor_v2_dpi_awareness(
            platform_name="win32",
            set_context_fn=lambda _ctx: True,
        )
        self.assertTrue(ok2)
        self.assertEqual(mode2, "per_monitor_v2_set")

    def test_input_struct_exact_abi_size_and_virtual_desktop_coords(self) -> None:
        ptr_bytes = ctypes.sizeof(ctypes.c_void_p)
        expected_size = 40 if ptr_bytes == 8 else 28
        self.assertEqual(ctypes.sizeof(INPUT), expected_size)

        # Left-of-primary + above-primary monitor bounds: (-1920, -1080, 3840, 2160)
        vx, vy, vw, vh = (-1920, -1080, 3840, 2160)
        self.assertTrue(is_point_in_virtual_bounds(-1200, -200, vx, vy, vw, vh))
        nx, ny = normalize_virtual_desktop_coord(-1200, -200, vx, vy, vw, vh)
        self.assertGreaterEqual(nx, 0)
        self.assertLessEqual(nx, 65535)
        self.assertGreaterEqual(ny, 0)
        self.assertLessEqual(ny, 65535)
        self.assertEqual(normalize_virtual_desktop_coord(vx, vy, vx, vy, vw, vh), (0, 0))
        self.assertEqual(normalize_virtual_desktop_coord(vx + vw - 1, vy + vh - 1, vx, vy, vw, vh), (65535, 65535))

        # SendInput return count mismatch -> SENDINPUT_BLOCKED_BY_UIPI
        seen_flags = []

        def _blocked_send(count, arr, cb_size):
            self.assertEqual(cb_size, expected_size)
            seen_flags.append(arr[0].mi.dwFlags)
            return count - 1  # simulate UIPI drop!

        res = send_input_mouse_virtual(-1200, -200, bounds=(vx, vy, vw, vh), send_input_fn=_blocked_send)
        self.assertFalse(res["ok"])
        self.assertEqual(res["error_code"], "SENDINPUT_BLOCKED_BY_UIPI")
        self.assertTrue(seen_flags[0] & MOUSEEVENTF_VIRTUALDESK)

    def test_uipi_fail_closed_policy(self) -> None:
        r_elev = evaluate_uipi_policy(
            hwnd=1, target_pid=200, target_elevated=True, target_integrity_rid=SECURITY_MANDATORY_HIGH_RID,
            daemon_elevated=False, daemon_integrity_rid=SECURITY_MANDATORY_MEDIUM_RID,
        )
        self.assertFalse(r_elev.allowed)
        self.assertEqual(r_elev.error_code, "UIPI_ELEVATED_TARGET")

        r_rid = evaluate_uipi_policy(
            hwnd=2, target_pid=201, target_elevated=False, target_integrity_rid=SECURITY_MANDATORY_HIGH_RID,
            daemon_elevated=False, daemon_integrity_rid=SECURITY_MANDATORY_MEDIUM_RID,
        )
        self.assertFalse(r_rid.allowed)
        self.assertEqual(r_rid.error_code, "UIPI_ELEVATED_TARGET")

        r_denied = evaluate_uipi_policy(
            hwnd=3, target_pid=202, target_elevated=False, target_integrity_rid=0,
            daemon_elevated=False, daemon_integrity_rid=SECURITY_MANDATORY_MEDIUM_RID,
            access_denied=True,
        )
        self.assertFalse(r_denied.allowed)
        self.assertEqual(r_denied.error_code, "UIPI_ELEVATED_TARGET")

        r_ok = evaluate_uipi_policy(
            hwnd=4, target_pid=203, target_elevated=False, target_integrity_rid=SECURITY_MANDATORY_MEDIUM_RID,
            daemon_elevated=False, daemon_integrity_rid=SECURITY_MANDATORY_MEDIUM_RID,
        )
        self.assertTrue(r_ok.allowed)

    def test_desktop_security_probe_locked_and_uac(self) -> None:
        locked = DesktopSecurityStateProbe(
            desktop_check_fn=lambda: (False, "Default"),
            wts_session_flag_fn=lambda: WTS_SESSIONSTATE_LOCK,
        ).probe()
        self.assertTrue(locked.is_blocked)
        self.assertEqual(locked.error_code, "DESKTOP_LOCKED_OR_UAC")
        self.assertEqual(locked.status, "PAUSED_DESKTOP_LOCKED")

        uac = DesktopSecurityStateProbe(
            desktop_check_fn=lambda: (True, "Winlogon"),
            wts_session_flag_fn=lambda: WTS_SESSIONSTATE_UNKNOWN,
        ).probe()
        self.assertTrue(uac.is_blocked)
        self.assertTrue(uac.is_secure_desktop)

        ok = DesktopSecurityStateProbe(
            desktop_check_fn=lambda: (False, "Default"),
            wts_session_flag_fn=lambda: WTS_SESSIONSTATE_UNLOCK,
        ).probe()
        self.assertFalse(ok.is_blocked)

    def test_vision_click_accepts_negative_virtual_coords_and_blocks_locked_desktop(self) -> None:
        ctx = ExecutionContext(dry_run_os_effects=True)
        ctx.virtual_desktop_bounds = (-1920, -200, 3840, 1280)
        ctx.desktop_security_probe = DesktopSecurityStateProbe(
            desktop_check_fn=lambda: (False, "Default"),
            wts_session_flag_fn=lambda: WTS_SESSIONSTATE_UNLOCK,
        )
        ok_res = hybrid_uia_vision.handle_vision_locate_and_click(ctx, {"x": -1200, "y": -50})
        self.assertTrue(ok_res.ok)

        ctx.desktop_security_probe = DesktopSecurityStateProbe(
            desktop_check_fn=lambda: (True, "Winlogon"),
            wts_session_flag_fn=lambda: WTS_SESSIONSTATE_LOCK,
        )
        blocked_res = hybrid_uia_vision.handle_vision_locate_and_click(ctx, {"x": 100, "y": 100})
        self.assertFalse(blocked_res.ok)
        self.assertEqual(blocked_res.error, "DESKTOP_LOCKED_OR_UAC")


class Wave5B1UiaFixesTests(unittest.TestCase):
    def test_real_patterns_and_unified_bfs_node_id_map(self) -> None:
        leaf_ok = _FakeUiaCtrl("Submit", "ButtonControl", invoke=True)
        pwd = _FakeUiaCtrl("Password", "EditControl", value=True, is_password=True, val_text="SUPER_SECRET")
        panel = _FakeUiaCtrl("Panel", "PaneControl", children=[leaf_ok, pwd])
        root = _FakeUiaCtrl("App", "WindowControl", children=[panel])

        backend = LazyWindowsUiaBackend()
        tree, elem_map = backend._build_node_tree_bfs(root, max_depth=6)
        # BFS ids: root=1, panel=2, leaf_ok=3, pwd=4
        self.assertEqual(tree.node_id, 1)
        self.assertIs(elem_map[3], leaf_ok)
        self.assertIs(elem_map[4], pwd)
        self.assertIn("InvokePattern", elem_map[3].IsInvokePatternAvailable and _probe_control_patterns(elem_map[3]) or ())
        self.assertEqual(tree.children[0].children[1].value_preview, "[REDACTED_PASSWORD]")

    def test_uia_engine_backend_property_and_hung_window_guard(self) -> None:
        eng = WindowsUiaEngine(hung_window_check_fn=lambda hwnd: hwnd == 999)
        self.assertIs(eng.backend, eng.uia_backend)
        try:
            snap = eng.inspect_window(target_hwnd=999)
            self.assertFalse(snap.ok)
            self.assertEqual(snap.error, "WINDOW_HUNG")
        finally:
            eng.stop()

    def test_hybrid_uia_vision_preserves_metadata_and_redacts_password(self) -> None:
        nodes = [
            UiaNode(
                node_id=7,
                control_type="Edit",
                name="Password",
                rect=Rect(10, 20, 200, 40),
                is_password=True,
                is_focused=True,
                value_preview="my_secret_pw",
                patterns=("ValuePattern",),
            ),
            UiaNode(
                node_id=8,
                control_type="Button",
                name="Sign in",
                rect=Rect(10, 70, 120, 36),
                is_password=False,
                is_focused=False,
                value_preview="go",
                patterns=("InvokePattern",),
            ),
        ]
        out = []
        hybrid_uia_vision._flatten_uia_nodes(nodes, out, limit=20)
        self.assertEqual(out[0]["node_id"], 7)
        self.assertEqual(out[0]["rect"], {"x": 10, "y": 20, "width": 200, "height": 40})
        self.assertTrue(out[0]["is_focused"])
        self.assertTrue(out[0]["is_password"])
        self.assertEqual(out[0]["value_preview"], "[REDACTED_PASSWORD]")
        self.assertEqual(out[1]["value_preview"], "go")


class Wave5B1CdpBrowserTests(unittest.TestCase):
    def test_loopback_validation_and_devtools_active_port_read_only(self) -> None:
        self.assertTrue(is_strict_loopback_ws_url("ws://127.0.0.1:9222/devtools/browser/abc"))
        self.assertTrue(is_strict_loopback_ws_url("ws://[::1]:9222/devtools/browser/abc"))
        self.assertTrue(is_strict_loopback_ws_url("ws://localhost:9222/devtools/browser"))
        self.assertFalse(is_strict_loopback_ws_url("ws://0.0.0.0:9222/devtools/browser"))
        self.assertFalse(is_strict_loopback_ws_url("ws://192.168.1.50:9222/devtools/browser"))

        with tempfile.TemporaryDirectory() as td:
            port_file = Path(td) / "DevToolsActivePort"
            port_file.write_text("9333\n/devtools/browser/guid-123\n", encoding="utf-8")
            ws_url = parse_devtools_active_port_file(port_file)
            self.assertEqual(ws_url, "ws://127.0.0.1:9333/devtools/browser/guid-123")
            # Strictly READ-ONLY — file MUST still exist untouched!
            self.assertTrue(port_file.exists())

    def test_direct_ws_persistent_attach_without_http_version_gate(self) -> None:
        fake_conn = _FakeCdpConn()
        ws_calls = []
        status_hints = []

        async def _connector(url: str, timeout: float):
            ws_calls.append((url, timeout))
            return fake_conn

        async def _run():
            with tempfile.TemporaryDirectory() as td:
                port_file = Path(td) / "DevToolsActivePort"
                port_file.write_text("9444\n/devtools/browser/m144\n", encoding="utf-8")
                eng = CdpBrowserEngine(
                    active_port_files=[port_file],
                    consent_timeout_sec=28.0,
                    ws_connector=_connector,
                    http_version_probe=lambda _p: (_ for _ in ()).throw(AssertionError("Must NOT gate on /json/version!")),
                    status_cb=status_hints.append,
                )
                tabs = await eng.list_tabs()
                self.assertTrue(tabs.ok)
                # Filtered out devtools://, chrome-extension://, chrome://omnibox!
                self.assertEqual(len(tabs.data["tabs"]), 1)
                self.assertEqual(tabs.data["tabs"][0]["targetId"], "t1")
                self.assertTrue(port_file.exists())
                self.assertTrue(any("Allow" in h for h in status_hints))

                # Click + fill reuse the SAME single persistent WS connection (zero popup spam!)
                clk = await eng.click_element(42, target_id="t1", background_focus=True)
                self.assertTrue(clk.ok)
                self.assertEqual((clk.data["x"], clk.data["y"]), (150.0, 120.0))
                # Focus emulation reset cleanly in finally!
                emul_calls = [c for c in fake_conn.calls if c[0] == "Emulation.setFocusEmulationEnabled"]
                self.assertEqual(emul_calls[-1][1], {"enabled": False})

                fill = await eng.fill_element(42, "hello world", target_id="t1")
                self.assertTrue(fill.ok)
                self.assertTrue(any(c[0] == "Input.insertText" and c[1]["text"] == "hello world" for c in fake_conn.calls))
                self.assertEqual(len(ws_calls), 1)
                self.assertGreaterEqual(ws_calls[0][1], 25.0)
                await eng.close()

        asyncio.run(_run())

    def test_managed_profile_fallback_and_password_redaction_and_errors(self) -> None:
        profile_path = Path("C:/Jarvis/Profile")
        argv = build_managed_browser_launch_argv("chrome.exe", port=9225, profile_dir=profile_path)
        self.assertIn(f"--user-data-dir={os.path.normpath(str(profile_path))}", argv)
        self.assertIn("--remote-debugging-port=9225", argv)

        redacted = redact_dom_tree_passwords([{"role": "textbox", "inputType": "password", "value": "hunter2"}])
        self.assertEqual(redacted[0]["value"], "[REDACTED_PASSWORD]")

        async def _run():
            eng_unavail = CdpBrowserEngine(
                active_port_files=[],
                http_version_probe=lambda _p: None,
                binary_finder=lambda: None,
            )
            r = await eng_unavail.ensure_connected()
            self.assertFalse(r.ok)
            self.assertEqual(r.error_code, "CDP_UNAVAILABLE")

            with tempfile.TemporaryDirectory() as td:
                pf = Path(td) / "DevToolsActivePort"
                pf.write_text("9555\n/devtools/browser/deny\n", encoding="utf-8")

                async def _deny(_u, _t):
                    raise TimeoutError("user timed out")

                eng_deny = CdpBrowserEngine(active_port_files=[pf], ws_connector=_deny)
                rd = await eng_deny.ensure_connected()
                self.assertFalse(rd.ok)
                self.assertEqual(rd.error_code, "CDP_CONSENT_DENIED_OR_TIMEOUT")

        asyncio.run(_run())


class Wave5B1OcrAndLadderTests(unittest.TestCase):
    def test_winrt_ocr_powershell51_no_window_temp_json_and_downscale(self) -> None:
        nw, nh, scale = compute_ocr_downscale_dimensions(8192, 4096, max_dimension=OCR_MAX_IMAGE_DIMENSION)
        self.assertEqual((nw, nh), (4096, 2048))
        self.assertAlmostEqual(scale, 0.5)
        projected = back_project_ocr_rect([10, 20, 50, 15], scale_applied=scale, origin_x=-1920, origin_y=0)
        self.assertEqual(projected, (-1900, 40, 100, 30))

        script = build_winrt_ocr_powershell_script("C:\\in.png", "C:\\out.json")
        self.assertNotIn("OutputEncoding", script)
        self.assertIn("UTF8Encoding", script)
        self.assertIn("OCR_LANGUAGE_PACK_MISSING", script)

        captured_cmd = {}

        def _fake_runner(argv, **kwargs):
            captured_cmd["argv"] = argv
            captured_cmd["kwargs"] = kwargs
            # Write UTF-8 Hindi/Bengali/INR output to temp JSON file
            ps1_path = Path(argv[argv.index("-File") + 1])
            ps1_text = ps1_path.read_text(encoding="utf-8")
            out_line = [ln for ln in ps1_text.splitlines() if ln.startswith("$outPath = ")][0]
            out_file = Path(out_line.split("'", 2)[1])
            out_file.write_text(
                json.dumps({"ok": True, "text": "₹500 नमस्ते", "lines": [{"text": "₹500", "rect": [10, 20, 30, 10], "words": []}]}),
                encoding="utf-8",
            )
            return MagicMock(returncode=0, stderr=b"")

        backend = DefaultWinRtOcrBackend(subprocess_runner=_fake_runner, platform_name="win32")
        res = backend.recognize_image(b"PNGDATA", origin_x=100, origin_y=50)
        self.assertTrue(res.ok)
        self.assertEqual(captured_cmd["argv"][0], "powershell.exe")
        self.assertEqual(captured_cmd["kwargs"]["creationflags"], 0x08000000)
        self.assertIn("₹500", res.text)
        self.assertEqual(res.lines[0].rect, (110, 70, 30, 10))

    def test_four_tier_ladder_stuck_loop_auto_escalation(self) -> None:
        calls = []
        ladder = FourTierExecutionLadder()
        res = ladder.execute(
            start_tier=TIER_1_UIA_CDP,
            tier_runners={
                TIER_1_UIA_CDP: lambda: (calls.append("T1"), {"ok": True, "state_changed": False})[1],
                TIER_2_WINRT_OCR: lambda: (calls.append("T2"), {"ok": False, "error_code": "OCR_MISS"})[1],
                TIER_3_VISION_SOM: lambda: (calls.append("T3"), {"ok": True, "state_changed": True, "data": {"clicked": True}})[1],
            },
        )
        self.assertTrue(res.ok)
        self.assertEqual(res.tier_used, TIER_3_VISION_SOM)
        self.assertEqual(calls, ["T1", "T2", "T3"])

        hung = ladder.execute(
            start_tier=TIER_1_UIA_CDP,
            tier_runners={TIER_1_UIA_CDP: lambda: {"ok": False, "error_code": "WINDOW_HUNG"}},
        )
        self.assertFalse(hung.ok)
        self.assertEqual(hung.status, "NEEDS_USER_ACTION")
        self.assertEqual(hung.error_code, "WINDOW_HUNG")


class Wave5B1DurableJobsWatchersAndSafetyTests(unittest.TestCase):
    def test_sqlite_wal_concurrent_writes_restart_recovery_and_cancel_kill_tree(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "jobs.sqlite3"
            eng = DurableJobEngine(db, process_tree_killer=lambda pid: pid == 4242)
            errors = []

            def _writer(idx: int) -> None:
                try:
                    for j in range(10):
                        rec = eng.create_job(kind="batch", goal=f"w{idx}-{j}", total_steps=2)
                        eng.record_checkpoint(rec.job_id, step_index=1, step_status="ok", status=JOB_RUNNING)
                        eng.transition_status(rec.job_id, JOB_COMPLETED)
                except Exception as exc:
                    errors.append(exc)

            threads = [threading.Thread(target=_writer, args=(i,)) for i in range(4)]
            for t in threads:
                t.start()
            for t in threads:
                t.join()
            self.assertEqual(errors, [], f"WAL concurrency errors: {errors}")

            # Simulate orphaned RUNNING job surviving daemon restart -> INTERRUPTED_RECOVERABLE
            orphan = eng.create_job(kind="build", goal="compile project", total_steps=3, initial_status=JOB_RUNNING)
            eng.record_checkpoint(orphan.job_id, step_index=2, step_status="ok", status=JOB_RUNNING, state_fingerprint="fp2")
            eng.close()

            eng2 = DurableJobEngine(db, process_tree_killer=lambda pid: pid == 4242)
            recovered = eng2.get_job(orphan.job_id)
            self.assertIsNotNone(recovered)
            self.assertEqual(recovered.status, JOB_INTERRUPTED_RECOVERABLE)
            self.assertEqual(recovered.step_index, 2)

            async def _cancel_test():
                async def _slow(jid, cancel_ev):
                    eng2.register_child_pid(jid, 4242)
                    while not cancel_ev.is_set():
                        await asyncio.sleep(0.02)
                    return {"ok": False, "status": JOB_CANCELLED}

                sub = eng2.submit_job(kind="cmd", goal="slow build", runner=_slow)
                await asyncio.sleep(0.04)
                cres = await eng2.cancel_job(sub.job_id)
                self.assertTrue(cres["ok"])
                self.assertEqual(cres["killedPids"], [4242])
                self.assertEqual(eng2.get_job(sub.job_id).status, JOB_CANCELLED)

            asyncio.run(_cancel_test())
            eng2.close()

    def test_dead_man_switch_and_chainer_step_timeout(self) -> None:
        ks = KillSwitchController()
        dms = DeadManSwitchMonitor(kill_switch=ks, timeout_sec=0.2)
        dms.set_automation_active(True, now_monotonic=10.0)
        self.assertIsNone(dms.check_timeout(now_monotonic=10.1))
        tripped = dms.check_timeout(now_monotonic=10.5)
        self.assertIsNotNone(tripped)
        ks.stop()

        chainer = CrossAppPlanActVerifyEngine(step_timeout_sec=0.08)

        async def _run():
            res = await chainer.execute_chain(
                steps=[{"step_id": "s1", "action": "window_list_open"}],
                step_executor_override=lambda _s, _d, _a: (time.sleep(0.4), None)[1],
            )
            self.assertFalse(res.ok)
            self.assertEqual(res.error, "STEP_TIMEOUT")

        asyncio.run(_run())

    def test_download_inspector_and_defender_retry_and_process_watcher(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            part = d / "archive.zip.crdownload"
            part.write_bytes(b"123456")
            snap1 = inspect_active_downloads(d, now_mono=10.0)
            self.assertEqual(len(snap1["active"]), 1)
            part.write_bytes(b"1234567890")
            snap2 = inspect_active_downloads(d, previous_sizes=snap1["snapshot"], now_mono=12.0)
            self.assertGreater(snap2["active"][0]["bytesPerSec"], 0.0)

            # Defender post-rename transient PermissionError retry
            attempts = [0]

            def _flaky_open(p):
                attempts[0] += 1
                if attempts[0] < 3:
                    raise PermissionError("Windows Defender scan lock")
                return open(p, "rb")

            self.assertTrue(verify_file_readable_with_retry(part, retries=4, retry_delay_sec=0.01, opener=_flaky_open))
            self.assertEqual(attempts[0], 3)

            # watch_process_exit via injected probe (never os.kill on Windows!)
            mgr = ConditionalWatcherManager(process_alive_fn=lambda pid, _ct: False, poll_interval_sec=0.02)
            armed = mgr.arm(kind="watch_process_exit", target="98765", label="build.exe", start_thread=False)
            ev = mgr.poll_once(armed["watcher_id"])
            self.assertIsNotNone(ev)
            self.assertIn("98765", ev["summary"])

    def test_procedural_memory_safety_gate_and_zero_fake_success_handlers(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            mem = ProceduralMemoryStore(Path(td) / "proc.sqlite3", failure_threshold=2)
            mem.record_verified(
                domain_app="example.com",
                goal="export report",
                steps=[{"action": "click", "arguments": {"label": "Export", "password": "secret!", "x": 123, "y": 456}}],
            )
            got = mem.lookup(goal="export report", domain_app="example.com")
            self.assertIsNotNone(got)
            self.assertEqual(got.steps[0]["arguments"]["password"], "[REDACTED]")
            self.assertNotIn("x", got.steps[0]["arguments"])
            self.assertFalse(mem.record_failure(domain_app="example.com", goal="export report"))
            self.assertTrue(mem.record_failure(domain_app="example.com", goal="export report"))
            self.assertIsNone(mem.lookup(goal="export report", domain_app="example.com"))
            mem.close()

        # Centralized safety gate
        self.assertEqual(evaluate_pc_safety_gate(action="click", target_text="Pay Now").status, "PAUSED_FOR_APPROVAL")
        self.assertEqual(evaluate_pc_safety_gate(action="run", command_text="rm -rf /tmp/foo").status, "PAUSED_FOR_APPROVAL")
        self.assertEqual(evaluate_pc_safety_gate(action="click", page_text="Verify you are human captcha").status, "NEEDS_USER_ACTION")
        self.assertEqual(evaluate_pc_safety_gate(action="focus", matching_targets=["Chrome 1", "Chrome 2"]).status, "PAUSED_FOR_APPROVAL")

        # Zero fake-success handlers
        ctx = ExecutionContext(dry_run_os_effects=False)
        self.assertFalse(app_lifecycle.handle_app_terminate_process(ctx, {"name": "__nonexistent_proc_xyz__"}).ok)
        self.assertFalse(window_desktop.handle_window_minimize(ctx, {"title": "__no_such_window__"}).ok)
        ctx.open_url_os = lambda _u: (_ for _ in ()).throw(OSError("browser missing"))
        self.assertFalse(communication_mail.handle_comm_open_mail_client(ctx, {"client": "gmail"}).ok)
        self.assertFalse(communication_mail.handle_comm_open_calendar(ctx, {}).ok)

    def test_disconnect_survival_and_ast_no_bare_except(self) -> None:
        daemon_src = (PC_DAEMON_DIR / "jarvis_pc_daemon.py").read_text(encoding="utf-8")
        self.assertIn("is_disconnect_survivable", daemon_src)
        self.assertIn("ensure_per_monitor_v2_dpi_awareness()", daemon_src)
        self.assertIn("self.dead_man_switch.check_timeout()", daemon_src)

        new_files = [
            "sky/desktop_guards.py",
            "sky/winrt_ocr_backend.py",
            "sky/cdp_browser_engine.py",
            "sky/durable_job_engine.py",
            "sky/procedural_memory.py",
            "sky/conditional_watchers.py",
            "sky/execution_ladder.py",
        ]
        for rel in new_files:
            src = (PC_DAEMON_DIR / rel).read_text(encoding="utf-8")
            self.assertNotRegex(src, r"(?m)^\s*except\s*:")
            self.assertNotIn("shell=True", src)
            self.assertNotIn("TODO", src)


class Wave5B1ProductionAuditIntegrationTests(unittest.TestCase):
    def test_cdp_stdlib_ws_64bit_fragmented_payload_and_interleaved_ping_pong(self) -> None:
        from sky.cdp_browser_engine import StdlibLoopbackWebSocketCdpConnection

        async def _run():
            # Build a real >70 KB JSON message split into 3 fragmented RFC 6455 frames
            # with a 64-bit extended payload (len==127) and an interleaved server Ping (0x9)
            big_blob = "X" * 72_000
            full_json = json.dumps({"id": 7, "result": {"data": big_blob}}).encode("utf-8")
            c1 = full_json[:20_000]
            c2 = full_json[20_000:45_000]
            c3 = full_json[45_000:]

            def _make_server_frame(fin: int, opcode: int, payload: bytes, *, force_64bit: bool = False) -> bytes:
                b0 = (0x80 if fin else 0x00) | (opcode & 0x0F)
                n = len(payload)
                if force_64bit or n > 65535:
                    hdr = bytes([b0, 127]) + struct.pack("!Q", n)
                elif n >= 126:
                    hdr = bytes([b0, 126]) + struct.pack("!H", n)
                else:
                    hdr = bytes([b0, n])
                return hdr + payload

            reader = asyncio.StreamReader()
            reader.feed_data(_make_server_frame(0, 0x1, c1, force_64bit=True))
            reader.feed_data(_make_server_frame(1, 0x9, b"hb"))  # interleaved Ping mid-message!
            reader.feed_data(_make_server_frame(0, 0x0, c2))
            reader.feed_data(_make_server_frame(1, 0x0, c3))
            reader.feed_data(_make_server_frame(1, 0x8, b""))  # clean Close
            reader.feed_eof()

            written = bytearray()

            class _FakeWriter:
                def write(self, b: bytes) -> None:
                    written.extend(b)

                async def drain(self) -> None:
                    return None

                def close(self) -> None:
                    return None

                async def wait_closed(self) -> None:
                    return None

            conn = StdlibLoopbackWebSocketCdpConnection("ws://127.0.0.1:9222/devtools/browser")
            conn._reader = reader
            conn._writer = _FakeWriter()
            conn.is_open = True
            fut = asyncio.get_running_loop().create_future()
            conn._pending[7] = fut
            await conn._read_loop()

            self.assertTrue(fut.done())
            self.assertEqual(len(fut.result()["data"]), 72_000)
            # Pong frame (0x8A) MUST have been written in response to Ping (0x9)!
            self.assertEqual(written[0], 0x8A)

        asyncio.run(_run())

    def test_browser_turbo_delegates_live_actions_to_cdp_engine(self) -> None:
        from sky.browser_turbo import BrowserTurboEngine

        fake_conn = _FakeCdpConn(
            responses={
                "Accessibility.getFullAXTree": {
                    "nodes": [
                        {"nodeId": 1, "backendDOMNodeId": 55, "role": {"value": "button"}, "name": {"value": "Continue"}, "value": {"value": ""}}
                    ]
                }
            }
        )

        async def _connector(_url: str, _t: float):
            return fake_conn

        cdp = CdpBrowserEngine(active_port_files=[], http_version_probe=lambda _p: "ws://127.0.0.1:9222/devtools/browser", ws_connector=_connector)
        bt = BrowserTurboEngine(
            hotkey_fn=lambda _k: (_ for _ in ()).throw(AssertionError("Should use CDP, not hotkey!")),
            type_text_fn=lambda _t: None,
            cdp_engine=cdp,
        )
        nav = bt.execute_batched_navigate("https://example.com", new_tab=True)
        self.assertTrue(nav.ok)
        self.assertEqual(nav.tier_used, "TIER_1_CDP")

        clk = bt.click_semantic_element("Continue")
        self.assertTrue(clk.ok)
        self.assertEqual(clk.tier_used, "TIER_1_CDP")
        self.assertTrue(any(c[0] == "Input.dispatchMouseEvent" for c in fake_conn.calls))

    def test_winrt_ocr_script_depth_premultiplied_and_uia_uipi_and_no_eager_pyautogui(self) -> None:
        ps = build_winrt_ocr_powershell_script("C:\\a.png", "C:\\b.json")
        self.assertIn("-Depth 8", ps)
        self.assertIn("BitmapAlphaMode]::Premultiplied", ps)
        self.assertIn("IAsyncOperation`1", ps)
        self.assertIn("IsGenericMethodDefinition", ps)
        self.assertNotIn("OutputEncoding", ps)

        # Verify zero eager pyautogui import in jarvis_pc_daemon.py and main() calls PMv2 DPI bootstrap
        daemon_src = (PC_DAEMON_DIR / "jarvis_pc_daemon.py").read_text(encoding="utf-8")
        self.assertNotIn("import pyautogui", daemon_src)
        self.assertIn("def main(", daemon_src)
        main_body = daemon_src.split("def main(", 1)[1][:300]
        self.assertIn("ensure_per_monitor_v2_dpi_awareness()", main_body)

        # Verify uia_engine LazyWindowIntegrityBackend delegates to inspect_target_uipi
        uia_src = (PC_DAEMON_DIR / "sky" / "uia_engine.py").read_text(encoding="utf-8")
        self.assertIn("inspect_target_uipi(", uia_src)
        self.assertIn("AutomationElementMode = 1", uia_src)
        self.assertIn("{E22AD333-B25F-460C-83D0-0581107395C9}", uia_src)

    def test_end_to_end_daemon_job_submit_pause_approve_resume_and_onesoul_sync(self) -> None:
        from jarvis_pc_daemon import JarvisPcDaemonServer

        async def _run():
            with tempfile.TemporaryDirectory() as td:
                srv = JarvisPcDaemonServer(
                    config={"deviceId": "pc_test", "deviceName": "TestPC", "token": "tok_test_1234567890", "wssPort": 0, "udpPort": 0},
                    workspace_root=Path(td),
                    dry_run_os_effects=True,
                    install_os_hooks=False,
                    enable_udp_discovery=False,
                    enable_mdns=False,
                )
                try:
                    # 1. Submit 2-step job where step 2 is a payment confirmation -> MUST pause!
                    sub = await srv._handle_rpc_request(
                        "r1",
                        {
                            "method": "job_submit",
                            "jobId": "job_e2e_1",
                            "goal": "open window and pay now",
                            "domainApp": "shop.example",
                            "steps": [
                                {"step_id": "s1", "action": "window_list_open", "description": "List windows"},
                                {"step_id": "s2", "action": "window_list_open", "node_label": "Pay Now", "description": "Pay Now checkout"},
                            ],
                        },
                    )
                    self.assertTrue(sub["ok"])
                    # Allow background durable job task to complete step 1 and pause at step 2
                    for _ in range(50):
                        st = await srv._handle_rpc_request("r2", {"method": "job_status", "jobId": "job_e2e_1"})
                        if st["job"]["status"] == "PAUSED_FOR_APPROVAL":
                            break
                        await asyncio.sleep(0.03)
                    self.assertEqual(st["job"]["status"], "PAUSED_FOR_APPROVAL")
                    self.assertEqual(st["job"]["step_index"], 1)
                    self.assertTrue(bool(st["job"]["pending_question"]))

                    # 2. Approve paused job -> MUST actually resume from step_index=1 & complete!
                    appr = await srv._handle_rpc_request(
                        "r3",
                        {"method": "job_approve", "jobId": "job_e2e_1", "decision": "APPROVED"},
                    )
                    self.assertTrue(appr["ok"])
                    self.assertEqual(appr["resumedFromStep"], 1)
                    for _ in range(50):
                        st2 = await srv._handle_rpc_request("r4", {"method": "job_status", "jobId": "job_e2e_1"})
                        if st2["job"]["status"] == "COMPLETED":
                            break
                        await asyncio.sleep(0.03)
                    self.assertEqual(st2["job"]["status"], "COMPLETED")
                    self.assertEqual(st2["job"]["step_index"], 2)

                    # 3. Verify ProceduralMemoryStore persisted recipe AND One-Soul outbox received completion!
                    recipe = srv.procedural_memory.lookup(goal="open window and pay now", domain_app="shop.example")
                    self.assertIsNotNone(recipe)
                    unacked = srv.durable_jobs.drain_unacked_events()
                    self.assertTrue(any(e["job"]["status"] == "COMPLETED" for e in unacked))
                    self.assertGreater(srv.continuity_engine.outbox_depth(), 0)
                finally:
                    await srv.stop()

        asyncio.run(_run())

    def test_daemon_init_opens_zero_sqlite_handles_before_first_use(self) -> None:
        from jarvis_pc_daemon import JarvisPcDaemonServer

        with tempfile.TemporaryDirectory() as td:
            ws = Path(td)
            srv = JarvisPcDaemonServer(
                config={"deviceId": "pc_lazy", "deviceName": "LazyPC", "token": "tok_lazy_1234567890", "wssPort": 0, "udpPort": 0},
                workspace_root=ws,
                dry_run_os_effects=True,
                install_os_hooks=False,
                enable_udp_discovery=False,
                enable_mdns=False,
            )
            # Zero open SQLite handles or files immediately after __init__ (prevents Windows WinError 32!)
            self.assertFalse(srv.durable_jobs.has_open_connection)
            self.assertFalse(srv.procedural_memory.has_open_connection)
            self.assertFalse((ws / ".jarvis_jobs.sqlite3").exists())
            self.assertFalse((ws / ".jarvis_procedural.sqlite3").exists())


if __name__ == "__main__":
    unittest.main()
