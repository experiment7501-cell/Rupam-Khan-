"""
Wave 5C-1 — Deterministic Offline Tests for:
1. 3-Way Parity Guard (pc_daemon/ <-> install_jarvis_pc.ps1 $DaemonFiles <-> android/app/src/main/assets/pc_daemon/)
   plus strict PowerShell 5.1 / 7-bit ASCII / Zero-Tailscale / irm-safe UAC / PT15S interactive boot / live health checks.
2. Safe <1ms Global Controls (VK_LCONTROL/VK_RCONTROL + VK_SPACE tap vs hold Walkie-Talkie, bare key rejection,
   double-Esc <=400ms vs >400ms, active-job-only top-left <=4px 150ms dwell kill switch).
3. Glass Command Pill states (IDLE/LISTENING/WORKING/APPROVAL/STOPPED), DurableJob Approve/Cancel wiring,
   single-Tk-thread QR popup queue, auto Windows Light/Dark theme detection, ui_preferences.json,
   pythonw None-stream UTF-8 logging with secret redaction, and System Tray live wiring.
4. PC Jovin Real-Human Persona (creator=Rupam Khan vs dynamic user profile default='Sir', zero Jarvis self-ID,
   anti-call-center, ok=true && verified=true grounding) and public README.md Jovin rebrand.
"""

from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[2]
PC_DAEMON_DIR = REPO_ROOT / "pc_daemon"
MIRROR_DIR = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon"

if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from pc_daemon import jarvis_pc_daemon as daemon
from pc_daemon.kill_switch import KillSwitchController, TRIGGER_KEY_TO_VK
from pc_daemon.sky.continuity_engine import PC_CLOSE_FRIEND_RESPECT_PROMPT, PcContinuityEngine
from pc_daemon.sky.durable_job_engine import DurableJobEngine
from pc_daemon.sky.floating_overlay import (
    FloatingSkyOverlay,
    PILL_STATE_APPROVAL,
    PILL_STATE_IDLE,
    PILL_STATE_LISTENING,
    PILL_STATE_STOPPED,
    PILL_STATE_WORKING,
    format_pill_label,
)
from pc_daemon.sky.hotkey_hub import (
    GlobalHotkeyHub,
    VK_LCONTROL,
    VK_RCONTROL,
    VK_SPACE,
    vk_code_to_key_name,
)
from pc_daemon.sky.pc_live_voice_engine import HUMAN_COMPANION_AND_RESPECT_LOCK
from pc_daemon.sky.protocols import AbortToken
from pc_daemon.sky.tray_and_theme import (
    JovinSystemTrayController,
    THEME_DARK,
    THEME_LIGHT,
    UiPreferences,
    build_qr_matrix,
    detect_windows_theme,
    get_glass_pill_palette,
    launch_chrome_for_jovin_cdp,
    load_ui_preferences,
    save_ui_preferences,
    validate_hotkey_combo,
)


def _sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _parse_daemon_files_from_ps1(ps1_text: str) -> set[str]:
    m = re.search(r"\$DaemonFiles\s*=\s*@\((.*?)\)", ps1_text, re.S)
    assert m is not None, "Could not locate $DaemonFiles array in install_jarvis_pc.ps1"
    return set(re.findall(r'"([^"]+)"', m.group(1)))


class _FakeKillAdapter:
    def __init__(self, origin=(0, 0)):
        self.origin = origin
        self.released = 0
        self.killed = []

    def get_virtual_screen_origin(self):
        return self.origin

    def release_all_inputs(self):
        self.released += 1
        return ["VK_CONTROL_UP"]

    def terminate_process_tree(self, pid: int):
        self.killed.append(pid)
        return [pid]


class Wave5c1InstallerAndParityTests(unittest.TestCase):
    def test_3way_runtime_parity_daemonfiles_and_sha256_mirror(self) -> None:
        ps1_path = PC_DAEMON_DIR / "install_jarvis_pc.ps1"
        ps1_text = ps1_path.read_text(encoding="ascii")
        listed = _parse_daemon_files_from_ps1(ps1_text)

        # Every non-test runtime .py / .ps1 / .txt in pc_daemon/ must appear in $DaemonFiles
        runtime_files = set()
        for p in PC_DAEMON_DIR.rglob("*"):
            if not p.is_file():
                continue
            rel = p.relative_to(PC_DAEMON_DIR).as_posix()
            if rel.startswith("tests/") or "__pycache__" in p.parts or p.suffix == ".pyc":
                continue
            if rel == "install_jarvis_pc.ps1":
                continue
            if p.suffix in (".py", ".ps1", ".txt"):
                runtime_files.add(rel)

        self.assertEqual(
            sorted(runtime_files - listed),
            [],
            "Runtime pc_daemon files missing from install_jarvis_pc.ps1 $DaemonFiles",
        )
        self.assertEqual(
            sorted(listed - runtime_files),
            [],
            "Stale entries in install_jarvis_pc.ps1 $DaemonFiles",
        )

        # Wave 5B-1 + 5C-1 modules must explicitly be included
        for required in (
            "sky/cdp_browser_engine.py",
            "sky/conditional_watchers.py",
            "sky/desktop_guards.py",
            "sky/durable_job_engine.py",
            "sky/execution_ladder.py",
            "sky/procedural_memory.py",
            "sky/winrt_ocr_backend.py",
            "sky/tray_and_theme.py",
        ):
            self.assertIn(required, listed)

        # 100% SHA-256 mirror parity between pc_daemon/ and android/app/src/main/assets/pc_daemon/
        src_map = {
            p.relative_to(PC_DAEMON_DIR).as_posix(): _sha256_file(p)
            for p in PC_DAEMON_DIR.rglob("*")
            if p.is_file()
            and not p.relative_to(PC_DAEMON_DIR).as_posix().startswith("tests/")
            and "__pycache__" not in p.parts
            and p.suffix != ".pyc"
        }
        mir_map = {
            p.relative_to(MIRROR_DIR).as_posix(): _sha256_file(p)
            for p in MIRROR_DIR.rglob("*")
            if p.is_file() and "__pycache__" not in p.parts and p.suffix != ".pyc"
        }
        self.assertEqual(sorted(set(src_map) - set(mir_map)), [], "Files missing in Android pc_daemon mirror")
        self.assertEqual(sorted(set(mir_map) - set(src_map)), [], "Stale extra files in Android pc_daemon mirror")
        mismatched = sorted(k for k in src_map if src_map[k] != mir_map[k])
        self.assertEqual(mismatched, [], f"SHA-256 mismatch in mirror: {mismatched}")

    def test_powershell_scripts_ascii_security_boot_and_health_guards(self) -> None:
        for name in ("install_jarvis_pc.ps1", "toggle_jarvis_pc.ps1", "uninstall_jarvis_pc.ps1"):
            raw = (PC_DAEMON_DIR / name).read_bytes()
            non_ascii = [b for b in raw if b > 127]
            self.assertEqual(non_ascii, [], f"Non-ASCII byte(s) found in {name}")

        install_txt = (PC_DAEMON_DIR / "install_jarvis_pc.ps1").read_text(encoding="ascii")
        # PowerShell 5.1 hardening
        self.assertIn("Invoke-NativeSafe", install_txt)
        self.assertIn('$ErrorActionPreference = "Continue"', install_txt)
        self.assertIn("WindowsApps", install_txt)
        self.assertIn("Invoke-DownloadWithRetry", install_txt)
        self.assertIn("-MaxAttempts 3", install_txt)
        # Firewall & zero Tailscale
        self.assertIn("Private,Public,Domain", install_txt)
        self.assertIn("-RemoteAddress LocalSubnet", install_txt)
        self.assertIn("Jovin_PC_Daemon_WSS_TCP", install_txt)
        self.assertIn("Jovin_PC_Daemon_Discovery_UDP", install_txt)
        self.assertIn("-EncodedCommand", install_txt)
        self.assertNotIn("-File $PSCommandPath", install_txt)
        self.assertNotIn("tailscale", install_txt.lower())
        # Interactive PT15S boot task + zero double-launch + no 72h limit
        self.assertIn("-LogonType Interactive", install_txt)
        self.assertIn('"PT15S"', install_txt)
        self.assertIn("-ExecutionTimeLimit ([TimeSpan]::Zero)", install_txt)
        self.assertIn("--boot-delay 15", install_txt)
        self.assertIn("Jovin.lnk", install_txt)
        # Live health verification + -ResetPair + QR
        self.assertIn("Test-LocalTcpPort", install_txt)
        self.assertIn("Show-DaemonLogTail", install_txt)
        self.assertIn("[switch]$ResetPair", install_txt)
        self.assertIn("--reset-pair", install_txt)
        self.assertIn("--show-qr", install_txt)
        self.assertIn("--print-qr", install_txt)

        # Requirements include tray, Pillow, qrcode
        req_sky = (PC_DAEMON_DIR / "requirements_sky.txt").read_text(encoding="utf-8")
        req_main = (PC_DAEMON_DIR / "requirements.txt").read_text(encoding="utf-8")
        for req in (req_main, req_sky):
            self.assertIn("pystray", req)
            self.assertIn("Pillow", req)
            self.assertIn("qrcode", req)

        # Uninstall cleans Jovin and legacy artifacts
        uninst = (PC_DAEMON_DIR / "uninstall_jarvis_pc.ps1").read_text(encoding="ascii")
        self.assertIn("Jovin_PC_Daemon_AutoStart", uninst)
        self.assertIn("Jovin_PC_Daemon_WSS_TCP", uninst)
        self.assertIn("Jovin.lnk", uninst)
        self.assertIn("JARVIS Sky-Mode.lnk", uninst)


class Wave5c1GlobalControlsTests(unittest.TestCase):
    def test_raw_left_right_ctrl_space_tap_vs_hold_and_bare_key_rejection(self) -> None:
        self.assertEqual(vk_code_to_key_name(VK_LCONTROL), "ctrl")
        self.assertEqual(vk_code_to_key_name(VK_RCONTROL), "ctrl")
        self.assertEqual(vk_code_to_key_name(VK_SPACE), "space")

        for bad in ("space", "a", "enter", "", "ctrl+esc"):
            ok, _, _ = validate_hotkey_combo(bad)
            self.assertFalse(ok, f"Expected combo '{bad}' to be rejected")

        now = [1.0]
        hub = GlobalHotkeyHub(abort_token=AbortToken(), clock_fn=lambda: now[0])
        events = []
        hub.add_tap_toggle_listener(lambda: events.append("tap"))
        hub.add_hold_ptt_active_listener(lambda: events.append("hold_active"))
        hub.add_hold_ptt_release_listener(lambda ms: events.append(("hold_release", round(ms))))

        with self.assertRaises(ValueError):
            hub.set_summon_combo(("space",))

        # 1. Left Ctrl + Space quick tap (<300ms) -> tap toggle
        hub.handle_win32_vk_event(VK_LCONTROL, True, timestamp=1.0)
        hub.handle_win32_vk_event(VK_SPACE, True, timestamp=1.01)
        hub.handle_win32_vk_event(VK_SPACE, True, timestamp=1.10)  # OS repeat ignored!
        res_tap = hub.handle_win32_vk_event(VK_SPACE, False, timestamp=1.16)
        hub.handle_win32_vk_event(VK_LCONTROL, False, timestamp=1.17)
        self.assertEqual(res_tap, "HOTKEY_TAP_LIVE_TOGGLE")
        self.assertEqual(events, ["tap"])

        # 2. Right Ctrl + Space press & hold (>=300ms) -> Walkie-Talkie start & release
        events.clear()
        hub.handle_win32_vk_event(VK_RCONTROL, True, timestamp=2.0)
        hub.handle_win32_vk_event(VK_SPACE, True, timestamp=2.01)
        # Repeat after 350ms promotes to HOLD_PTT_ACTIVE once
        r1 = hub.handle_win32_vk_event(VK_SPACE, True, timestamp=2.36)
        r2 = hub.handle_win32_vk_event(VK_SPACE, True, timestamp=2.42)
        r_rel = hub.handle_win32_vk_event(VK_SPACE, False, timestamp=2.71)
        hub.handle_win32_vk_event(VK_RCONTROL, False, timestamp=2.72)
        self.assertEqual(r1, "HOTKEY_HOLD_PTT_ACTIVE")
        self.assertIsNone(r2)
        self.assertEqual(r_rel, "HOTKEY_HOLD_PTT_RELEASE")
        self.assertEqual(events[0], "hold_active")
        self.assertEqual(events[1][0], "hold_release")
        self.assertGreaterEqual(events[1][1], 690)

    def test_double_esc_400ms_and_active_job_top_left_dwell(self) -> None:
        fake_ms = [1000]
        adapter = _FakeKillAdapter(origin=(0, 0))
        fired = []
        ks = KillSwitchController(
            adapter=adapter,
            on_triggered=fired.append,
            double_tap_window_ms=400,
            corner_tolerance_px=4,
            corner_dwell_ms=150,
            clock_ms=lambda: fake_ms[0],
        )

        # Idle immunity for top-left mouse corner (zero false kills!)
        self.assertFalse(ks.handle_mouse_move(0, 0, injected=False))
        fake_ms[0] += 500
        self.assertFalse(ks.handle_mouse_move(0, 0, injected=False))
        self.assertEqual(len(fired), 0)

        # Active job top-left dwell: requires >=150ms sustained dwell inside <=4px
        ks.begin_automation_action()
        self.assertFalse(ks.handle_mouse_move(2, 2, injected=False))
        fake_ms[0] += 80
        self.assertFalse(ks.handle_mouse_move(2, 2, injected=False))
        # Moving away resets dwell timer
        self.assertFalse(ks.handle_mouse_move(50, 50, injected=False))
        self.assertFalse(ks.handle_mouse_move(1, 3, injected=False))
        fake_ms[0] += 140
        self.assertFalse(ks.handle_mouse_move(1, 3, injected=False))
        fake_ms[0] += 20
        self.assertTrue(ks.handle_mouse_move(1, 3, injected=False))
        self.assertEqual(fired[-1].reason, "MOUSE_CORNER_SLAM")

        # Double-Esc >400ms does NOT trigger; <=400ms triggers immediately
        fake_ms[0] += 4000
        ks.clear_abort_if_cooldown_expired()
        self.assertFalse(ks.handle_key_event(TRIGGER_KEY_TO_VK["Escape"], injected=False))
        fake_ms[0] += 450  # >400ms
        self.assertFalse(ks.handle_key_event(TRIGGER_KEY_TO_VK["Escape"], injected=False))
        fake_ms[0] += 320  # <=400ms
        self.assertTrue(ks.handle_key_event(TRIGGER_KEY_TO_VK["Escape"], injected=False))
        self.assertEqual(fired[-1].reason, "KEY_DOUBLE_TAP")


class Wave5c1PillTrayThemeAndPersonaTests(unittest.TestCase):
    def test_glass_pill_states_durable_job_callbacks_and_qr_queue(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            jobs = DurableJobEngine(Path(tmp) / "jobs.sqlite3")
            rec = jobs.create_job(kind="chain", goal="Test approval", total_steps=1, initial_status="PAUSED_FOR_APPROVAL")
            overlay = FloatingSkyOverlay(enable_tk=False)
            overlay.set_durable_job_callbacks(
                approve_cb=lambda jid: jobs.transition_status(jid, "QUEUED", message="Approved"),
                cancel_cb=lambda jid, rsn: jobs.transition_status(jid, "CANCELLED", error_code=rsn, message="Cancelled"),
            )

            self.assertEqual(overlay.pill_state(), PILL_STATE_IDLE)
            overlay.set_pill_state(PILL_STATE_LISTENING)
            self.assertEqual(overlay.pill_state(), PILL_STATE_LISTENING)
            overlay.set_pill_state(PILL_STATE_WORKING, detail="Opening notes")
            self.assertEqual(overlay.pill_state(), PILL_STATE_WORKING)

            overlay.show_durable_job_approval(rec.job_id, "Send email to Bob?")
            self.assertEqual(overlay.pill_state(), PILL_STATE_APPROVAL)
            self.assertIn("Jovin: Approve?", format_pill_label(PILL_STATE_APPROVAL, "Send email to Bob?"))

            overlay.trigger_pill_approve()
            self.assertEqual(jobs.get_job(rec.job_id).status, "QUEUED")

            overlay.show_durable_job_approval(rec.job_id, "Delete temp?")
            overlay.trigger_pill_cancel_job(reason="USER_STOP")
            self.assertEqual(jobs.get_job(rec.job_id).status, "CANCELLED")
            self.assertEqual(overlay.pill_state(), PILL_STATE_STOPPED)
            self.assertEqual(format_pill_label(PILL_STATE_STOPPED), "Jovin • Stopped")

            qr_req = overlay.show_pairing_qr("jarvis-pair://v1?deviceId=pc1", cert_pin="sha256/abc", device_name="PC1")
            self.assertEqual(len(overlay.qr_popup_requests), 1)
            self.assertEqual(qr_req["device_name"], "PC1")
            jobs.close()

    def test_theme_prefs_qr_matrix_and_pythonw_logging(self) -> None:
        self.assertEqual(detect_windows_theme(registry_reader=lambda: 0), THEME_DARK)
        self.assertEqual(detect_windows_theme(registry_reader=lambda: 1), THEME_LIGHT)
        self.assertEqual(detect_windows_theme(registry_reader=lambda: None), THEME_DARK)
        self.assertNotEqual(get_glass_pill_palette(THEME_DARK)["bg"], get_glass_pill_palette(THEME_LIGHT)["bg"])

        with tempfile.TemporaryDirectory() as tmp:
            tdir = Path(tmp)
            prefs = UiPreferences(walkie_talkie_hotkey="alt+space", theme_override="auto", paused=False)
            save_ui_preferences(tdir, prefs)
            loaded = load_ui_preferences(tdir)
            self.assertEqual(loaded.walkie_talkie_hotkey, "alt+space")

            # Corrupt/bare hotkey falls back safely to ctrl+space
            (tdir / "ui_preferences.json").write_text(json.dumps({"walkie_talkie_hotkey": "space"}), encoding="utf-8")
            self.assertEqual(load_ui_preferences(tdir).walkie_talkie_hotkey, "ctrl+space")

            # pythonw None-stream safe logging + secret redaction under logs/daemon.log
            orig_out, orig_err = sys.stdout, sys.stderr
            try:
                sys.stdout = None
                sys.stderr = None
                log_path = daemon.configure_daemon_logging(tdir)
                self.assertEqual(log_path.parent.name, "logs")
                self.assertEqual(log_path.name, "daemon.log")
                daemon.LOGGER.warning("Probe key AIzaSyFAKEKEY1234567890ABCDEF should scrub")
                daemon.close_daemon_log_handlers()
                content = log_path.read_text(encoding="utf-8")
                self.assertNotIn("AIzaSyFAKEKEY1234567890ABCDEF", content)
            finally:
                daemon.close_daemon_log_handlers()
                if sys.stdout is not orig_out and sys.stdout is not None:
                    sys.stdout.close()
                if sys.stderr is not orig_err and sys.stderr is not None:
                    sys.stderr.close()
                sys.stdout, sys.stderr = orig_out, orig_err

            # Non-destructive Chrome CDP launcher uses isolated profile + shell=False
            with patch("pc_daemon.sky.tray_and_theme.subprocess.Popen") as mock_popen:
                mock_popen.return_value.pid = 7777
                cdp_res = launch_chrome_for_jovin_cdp(tdir, port=9222, exe_path="/usr/bin/chrome")
                self.assertTrue(cdp_res["ok"])
                cmd_called = mock_popen.call_args.args[0]
                self.assertFalse(mock_popen.call_args.kwargs["shell"])
                self.assertTrue(any("--remote-debugging-port=9222" in a for a in cmd_called))
                self.assertTrue(any("ChromeCdpProfile" in a for a in cmd_called))

        # Tray menu items
        tray = JovinSystemTrayController()
        labels = tray.menu_labels()
        self.assertTrue(any("Show Pairing QR Code" in lbl for lbl in labels))
        self.assertTrue(any("Open Chrome for Jovin Control (CDP)" in lbl for lbl in labels))
        self.assertTrue(any("Quit Jovin" in lbl for lbl in labels))

        # QR matrix builder (when qrcode package installed)
        mat = build_qr_matrix("jarvis-pair://v1?deviceId=test")
        if mat is not None:
            self.assertGreater(len(mat), 15)
            self.assertEqual(len(mat), len(mat[0]))

    def test_daemon_live_tray_and_kill_switch_cancel_durable_job(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tdir = Path(tmp)
            cfg = {
                "deviceId": "pc_w5c1_test",
                "deviceName": "TestPC",
                "token": "t" * 44,
                "certPin": "sha256/testpin",
                "wssPort": 47822,
                "udpPort": 47821,
                "killSwitchKey": "Escape",
                "dataDir": str(tdir),
            }
            srv = daemon.JarvisPcDaemonServer(
                config=cfg,
                workspace_root=tdir,
                dry_run_os_effects=True,
                install_os_hooks=False,
                enable_udp_discovery=False,
                enable_mdns=False,
            )
            try:
                job = srv.durable_jobs.create_job(kind="chain", goal="Test emergency stop", initial_status="RUNNING")
                self.assertEqual(srv.floating_overlay.pill_state(), PILL_STATE_WORKING)

                srv._on_wave6_emergency_stop()
                self.assertEqual(srv.durable_jobs.get_job(job.job_id).status, "CANCELLED")
                self.assertEqual(srv.floating_overlay.pill_state(), PILL_STATE_STOPPED)
                self.assertIn("Stopped", srv.system_tray.tooltip)

                hk_res = srv.update_walkie_talkie_hotkey("ctrl+shift+space")
                self.assertTrue(hk_res["ok"])
                self.assertEqual(load_ui_preferences(tdir).walkie_talkie_hotkey, "ctrl+shift+space")
                bad_res = srv.update_walkie_talkie_hotkey("space")
                self.assertFalse(bad_res["ok"])

                qr_req = srv.show_pairing_qr_popup()
                self.assertIn("jarvis-pair://v1?", qr_req["pair_uri"])
                self.assertEqual(len(srv.floating_overlay.qr_popup_requests), 1)
            finally:
                srv.durable_jobs.close()
                srv.procedural_memory.close()

    def test_jovin_persona_creator_separation_and_readme_rebrand(self) -> None:
        for prompt in (HUMAN_COMPANION_AND_RESPECT_LOCK, PC_CLOSE_FRIEND_RESPECT_PROMPT):
            self.assertIn("Jovin", prompt)
            self.assertIn("Rupam Khan", prompt)
            self.assertIn("Sir", prompt)
            self.assertIn("ok=true", prompt)
            self.assertIn("verified=true", prompt)
            self.assertNotIn("I am Jarvis", prompt)
            self.assertNotIn("My name is Jarvis", prompt)

        # Continuity prompt with unset user profile defaults to Sir, never leaks Rupam as the user
        with tempfile.TemporaryDirectory() as tmp:
            ce = PcContinuityEngine(state_path=Path(tmp) / "one_soul.json")
            rendered = ce.build_pc_continuity_prompt_context(user_text="Main kaun hoon?")
            self.assertIn("Active Companion Addressing: Sir", rendered)
            self.assertIn("Jovin", rendered)
            self.assertIn("Rupam Khan", rendered)

        readme = (REPO_ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("## What is Jovin?", readme)
        self.assertIn("Rupam Khan", readme)
        self.assertIn("https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon/install_jarvis_pc.ps1", readme)
        self.assertNotIn("## What is JARVIS", readme)
        self.assertNotIn("## What Makes JARVIS", readme)


if __name__ == "__main__":
    unittest.main()
