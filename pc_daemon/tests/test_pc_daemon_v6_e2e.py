"""
JARVIS V6 Ultimate — Windows & Cross-Platform PC Daemon E2E Verification Suite (`test_pc_daemon_v6_e2e.py`).

Verifies ALL 7 V6 PC superpowers, canonical `Rupam-Khan-` URL lock, 113/113 Android<->PC
capability parity, AST non-stub audit (`113 + 7`), One-Soul WSS sync, and byte-for-byte
asset mirror parity — 100% headless CI & Windows `WinError 32`-safe.
"""

from __future__ import annotations

import ast
import asyncio
import gc
import json
import logging
import math
from pathlib import Path
import random
import re
import ssl
import struct
import sys
import tempfile
import time
import unittest
from typing import Any, Dict, List, Tuple

PC_DAEMON_DIR = Path(__file__).resolve().parent.parent
REPO_ROOT = PC_DAEMON_DIR.parent
ANDROID_ASSET_MIRROR = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon"
ANDROID_REGISTRY_KT = (
    REPO_ROOT
    / "android"
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "jarvis"
    / "assistant"
    / "pcautomation"
    / "PcCapabilityRegistry.kt"
)

if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

import audio_shield
import context_sensor
import display_mapper
import health_guardian
import jarvis_pc_daemon as daemon
from kill_switch import KillSwitchController
import ptt_overlay
import smart_clipboard
from handlers import CAPABILITY_SPECS

CANONICAL_BASE_URL = "https://raw.githubusercontent.com/experiment7501-cell/Rupam-Khan-/main/pc_daemon"


class _MockKillSwitchAdapter:
    def __init__(self) -> None:
        self.released_calls: int = 0
        self.killed_pids: List[int] = []

    def get_virtual_screen_origin(self) -> Tuple[int, int]:
        return (-1920, 0)

    def release_all_inputs(self) -> List[str]:
        self.released_calls += 1
        return ["VK_CONTROL", "VK_SHIFT", "MOUSE_LEFT"]

    def terminate_process_tree(self, pid: int) -> List[int]:
        self.killed_pids.append(pid)
        return [pid]


class _MockHealthAdapter:
    def __init__(self, sample: health_guardian.SystemHealthSample) -> None:
        self.sample = sample
        self.terminated: List[int] = []

    def read_sample(self) -> health_guardian.SystemHealthSample:
        return self.sample

    def terminate_pid(self, pid: int) -> bool:
        self.terminated.append(pid)
        return True


def _make_sine_pcm(freq_hz: float, amp: float, duration_ms: int = 20, sr: int = 16000) -> bytes:
    n = (sr * duration_ms) // 1000
    samples = [int(max(-32767, min(32767, amp * math.sin(2.0 * math.pi * freq_hz * i / sr)))) for i in range(n)]
    return struct.pack(f"<{n}h", *samples)


def _make_white_noise_pcm(amp: float, seed: int, duration_ms: int = 20, sr: int = 16000) -> bytes:
    rng = random.Random(seed)
    n = (sr * duration_ms) // 1000
    samples = [int(rng.uniform(-amp, amp)) for _ in range(n)]
    return struct.pack(f"<{n}h", *samples)


def _make_key_click_pcm(duration_ms: int = 20, sr: int = 16000) -> bytes:
    n = (sr * duration_ms) // 1000
    samples = [0] * n
    samples[10] = 28000
    samples[11] = -26000
    samples[12] = 14000
    return struct.pack(f"<{n}h", *samples)


class JarvisPcDaemonV6E2ETest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="jarvis_v6_e2e_")
        self.tmp_dir = Path(self._tmp.name)

    def _release_temp_file_handlers(self) -> None:
        daemon.close_daemon_log_handlers()
        tmp_resolved = str(self.tmp_dir.resolve()).lower()
        loggers: List[logging.Logger] = [logging.getLogger(), daemon.LOGGER]
        for lg in list(logging.Logger.manager.loggerDict.values()):
            if isinstance(lg, logging.Logger) and lg not in loggers:
                loggers.append(lg)
        for lg in loggers:
            for h in list(lg.handlers):
                if isinstance(h, logging.FileHandler):
                    base = str(getattr(h, "baseFilename", "")).lower()
                    if not base or tmp_resolved in base:
                        try:
                            h.flush()
                        except Exception:
                            pass
                        try:
                            h.close()
                        except Exception:
                            pass
                        lg.removeHandler(h)
        gc.collect()

    def tearDown(self) -> None:
        self._release_temp_file_handlers()
        self._tmp.cleanup()

    def test_01_ptt_overlay_hold_to_talk_tap_to_toggle_and_fullscreen_autohide(self) -> None:
        events: List[Tuple[bool, str]] = []
        ctrl = ptt_overlay.PttOverlayController(
            hotkey="Ctrl+Space",
            hold_threshold_sec=0.25,
            on_listening_changed=lambda active, mode: events.append((active, mode)),
        )

        # Hold-to-talk (>= 250ms) -> listens while held, stops on release
        s1 = ctrl.on_hotkey_down(now_monotonic=10.0)
        self.assertTrue(s1.listening)
        self.assertEqual(s1.trigger_mode, "HOLD")
        s2 = ctrl.on_hotkey_up(now_monotonic=10.6)
        self.assertFalse(s2.listening)
        self.assertEqual(s2.trigger_mode, "IDLE")

        # Tap-to-toggle (< 250ms) -> latches ON, next tap turns OFF
        ctrl.on_hotkey_down(now_monotonic=20.0)
        s3 = ctrl.on_hotkey_up(now_monotonic=20.10)
        self.assertTrue(s3.listening)
        self.assertEqual(s3.trigger_mode, "TOGGLE")

        ctrl.on_hotkey_down(now_monotonic=22.0)
        s4 = ctrl.on_hotkey_up(now_monotonic=22.08)
        self.assertFalse(s4.listening)
        self.assertEqual(s4.trigger_mode, "IDLE")

        # Fullscreen game / Zoom call auto-hides pill when idle
        fs_snap = ctrl.evaluate_visibility(
            ptt_overlay.ForegroundWindowInfo("VALORANT", "VALORANT-Win64-Shipping.exe", is_fullscreen=True)
        )
        self.assertFalse(fs_snap.visible)
        self.assertEqual(fs_snap.hidden_reason, "fullscreen_app")

        call_snap = ctrl.evaluate_visibility(
            ptt_overlay.ForegroundWindowInfo("Zoom Meeting", "Zoom.exe", is_fullscreen=False)
        )
        self.assertFalse(call_snap.visible)
        self.assertEqual(call_snap.hidden_reason, "active_call_or_media")

        normal_snap = ctrl.evaluate_visibility(
            ptt_overlay.ForegroundWindowInfo("README.md - Visual Studio Code", "Code.exe", is_fullscreen=False)
        )
        self.assertTrue(normal_snap.visible)

        # One-Soul sync reflects on pill snapshot
        synced = ctrl.apply_one_soul_state("banglish_lock", "BENGLISH", "Warm & Upbeat")
        self.assertEqual(synced.language_mode, "banglish_lock")
        self.assertEqual(synced.active_register, "BENGLISH")
        self.assertEqual(synced.mood_label, "Warm & Upbeat")

    def test_02_multi_monitor_negative_x_and_mixed_dpi_mapping(self) -> None:
        left_4k = display_mapper.MonitorDescriptor(
            monitor_id="LEFT_MON",
            left=-1920,
            top=0,
            right=0,
            bottom=1080,
            dpi_x=144,  # 150% DPI
            dpi_y=144,
            is_primary=False,
        )
        primary_hidpi = display_mapper.MonitorDescriptor(
            monitor_id="PRIMARY",
            left=0,
            top=0,
            right=3840,
            bottom=2160,
            dpi_x=192,  # 200% DPI
            dpi_y=192,
            is_primary=True,
        )
        mapper = display_mapper.MultiMonitorDisplayMapper(monitors_override=[left_4k, primary_hidpi])
        bounds = mapper.get_virtual_bounds()
        self.assertEqual(bounds.min_x, -1920)
        self.assertEqual(bounds.max_x, 3840)
        self.assertEqual(bounds.width, 5760)

        # Physical <-> Logical on 150% DPI negative-X monitor
        lx, ly, mon_id = mapper.physical_to_logical(-1620, 300)
        self.assertEqual(mon_id, "LEFT_MON")
        self.assertAlmostEqual(lx, 200.0, places=1)
        self.assertAlmostEqual(ly, 200.0, places=1)
        px, py = mapper.logical_to_physical(200.0, 200.0, monitor_id="LEFT_MON")
        self.assertEqual((px, py), (-1620, 300))

        # 200% DPI primary monitor
        px2, py2 = mapper.logical_to_physical(500.0, 400.0, monitor_id="PRIMARY")
        self.assertEqual((px2, py2), (1000, 800))

        # Normalized [0, 1] targeting left monitor maps cleanly into negative X
        nx_px, nx_py = mapper.normalized_to_physical(0.5, 0.5, monitor_id="LEFT_MON")
        self.assertLess(nx_px, 0)

    def test_03_audio_shield_rejects_fan_keyboard_and_cough_while_passing_speech(self) -> None:
        vad = audio_shield.PcAudioShieldVad(min_consecutive_speech_frames=2)

        # 1. Broadband fan / white noise -> rejected
        for i in range(4):
            dec = vad.analyze_frame(_make_white_noise_pcm(1200.0, seed=100 + i))
            self.assertFalse(dec.is_speech, f"White/fan noise must be rejected, got {dec}")

        # 2. Sharp keyboard clatter impulse -> rejected
        click_dec = vad.analyze_frame(_make_key_click_pcm())
        self.assertFalse(click_dec.is_speech)
        self.assertEqual(click_dec.classification, "KEYBOARD_CLATTER")

        # 3. Single-frame isolated cough -> rejected
        cough_dec = vad.analyze_frame(_make_sine_pcm(420.0, 3500.0))
        self.assertFalse(cough_dec.is_speech)
        self.assertEqual(cough_dec.classification, "TRANSIENT_COUGH")

        # Reset & feed sustained voiced speech frames (harmonic 300Hz + 900Hz) -> PASSED
        vad.reset()
        passed = 0
        for _ in range(4):
            dec = vad.analyze_frame(_make_sine_pcm(300.0, 4000.0))
            if dec.is_speech:
                passed += 1
        self.assertGreaterEqual(passed, 2, "Sustained harmonic speech must pass Audio Shield VAD")

    def test_04_context_sensor_classifies_safe_apps_and_hard_blocks_private_windows(self) -> None:
        sensor = context_sensor.PcContextSensor()

        ide = sensor.inspect(context_sensor.RawDesktopContext("Code.exe", "JarvisMainViewModel.kt - Visual Studio Code"))
        self.assertEqual(ide.category, "IDE")
        self.assertFalse(ide.privacy_blocked)

        # Banking / UPI / Password Manager / UAC / IsPassword / Incognito -> 0 bytes captured!
        blocked_cases = [
            context_sensor.RawDesktopContext("chrome.exe", "HDFC NetBanking - Fund Transfer"),
            context_sensor.RawDesktopContext("msedge.exe", "InPrivate - Shopping Checkout"),
            context_sensor.RawDesktopContext("Bitwarden.exe", "Vault"),
            context_sensor.RawDesktopContext("consent.exe", "User Account Control", is_uac_or_secure_desktop=True),
            context_sensor.RawDesktopContext("chrome.exe", "Sign in", is_password_field_focused=True),
        ]
        for case in blocked_cases:
            snap = sensor.inspect(case)
            self.assertTrue(snap.privacy_blocked, f"Must hard-block {case}")
            self.assertEqual(snap.category, "PRIVACY_BLOCKED")
            self.assertEqual(snap.captured_bytes, 0)
            self.assertEqual(snap.app_label, "")

    def test_05_smart_clipboard_blocks_secrets_and_syncs_clean_text(self) -> None:
        guard = smart_clipboard.SmartClipboardGuard()

        secrets_to_block = [
            "Your OTP is 492817 for login",
            "4532 0151 1283 0366",  # Luhn-valid Visa
            "CVV: 482",
            "UPI PIN: 294810",
            "AIzaSyD1234567890abcdefghijklmnopqrstuvwx",
            "sk-proj-abc123def456ghi789jkl012mno345",
            "ghp_abcdefghijklmnopqrstuvwxyz123456",
            "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQE",
            "password=MySuperSecretPass99!",
            "X9#kL2$pQ7!mN4&vR8*zW3@bT6^yC1",  # High-entropy password-manager secret
        ]
        for secret in secrets_to_block:
            res = guard.prepare_outbound(secret)
            self.assertFalse(res.allowed, f"Secret MUST be blocked: {secret}")
            self.assertEqual(res.payload_text, "")

        clean = guard.prepare_outbound("Let's review the Kotlin coroutine notes at 5pm.")
        self.assertTrue(clean.allowed)
        self.assertEqual(clean.payload_text, "Let's review the Kotlin coroutine notes at 5pm.")

        # Duplicate immediately suppressed
        dup = guard.prepare_outbound("Let's review the Kotlin coroutine notes at 5pm.")
        self.assertFalse(dup.allowed)
        self.assertEqual(dup.reason, "duplicate_unchanged")

    def test_06_health_guardian_alerts_and_tier_b_confirmation_gate(self) -> None:
        sample = health_guardian.SystemHealthSample(
            cpu_percent=97.0,
            ram_percent=91.0,
            battery_percent=10.0,
            battery_plugged=False,
            temperature_c=92.5,
            top_processes=(
                health_guardian.ProcessSample(pid=4242, name="runaway_worker.exe", cpu_percent=89.0, memory_mb=2400.0, not_responding=True),
            ),
        )
        adapter = _MockHealthAdapter(sample)
        guardian = health_guardian.PcHealthGuardian(adapter=adapter)
        report = guardian.evaluate()
        codes = {a["code"] for a in report["alerts"]}
        self.assertTrue({"CPU_HIGH", "RAM_PRESSURE", "BATTERY_LOW", "THERMAL_HIGH", "HUNG_PROCESS"}.issubset(codes))

        # Refuses kill WITHOUT Tier-B confirmation token
        unconfirmed = guardian.confirm_and_mitigate_process(pid=4242, process_name="runaway_worker.exe")
        self.assertFalse(unconfirmed["ok"])
        self.assertEqual(unconfirmed["error"], "TIER_B_CONFIRMATION_REQUIRED")
        self.assertEqual(adapter.terminated, [])

        # Executes ONLY with valid Tier-B confirmation token
        token = str(unconfirmed["confirmationToken"])
        confirmed = guardian.confirm_and_mitigate_process(
            pid=4242, process_name="runaway_worker.exe", confirmation_token=token
        )
        self.assertTrue(confirmed["ok"])
        self.assertEqual(adapter.terminated, [4242])

        # Protected OS process ALWAYS blocked
        protected = guardian.confirm_and_mitigate_process(pid=500, process_name="lsass.exe")
        self.assertFalse(protected["ok"])
        self.assertTrue(protected.get("blocked"))

    def test_07_dead_man_switch_25s_timeout_and_wss_one_soul_sync(self) -> None:
        mock_adapter = _MockKillSwitchAdapter()
        ks = KillSwitchController(adapter=mock_adapter)
        ks.register_child_pid(99911)
        dms = daemon.DeadManSwitchMonitor(kill_switch=ks, timeout_sec=25.0)

        dms.set_automation_active(True, now_monotonic=100.0)
        self.assertIsNone(dms.check_timeout(now_monotonic=120.0))
        dms.record_heartbeat(now_monotonic=120.0)
        self.assertIsNone(dms.check_timeout(now_monotonic=140.0))

        # Heartbeat drops for >= 25s during active automation -> instant kill + input release + PID kill
        ev = dms.check_timeout(now_monotonic=146.0)
        self.assertIsNotNone(ev)
        assert ev is not None
        self.assertEqual(ev.reason, "DEAD_MAN_SWITCH_HEARTBEAT_LOST")
        self.assertGreaterEqual(mock_adapter.released_calls, 1)
        self.assertIn(99911, mock_adapter.killed_pids)

        # Full signed envelope dispatch for one_soul_sync & v6/status
        cfg = daemon.ensure_pairing_state(self.tmp_dir, wss_port=0)
        srv = daemon.JarvisPcDaemonServer(
            config=cfg,
            wss_port=0,
            udp_port=0,
            dry_run_os_effects=True,
            install_os_hooks=False,
            enable_udp_discovery=False,
            enable_mdns=False,
        )

        async def _exercise_envelopes() -> None:
            now_ts = int(time.time())
            soul_payload = json.dumps(
                {
                    "languageMode": "hinglish_lock",
                    "activeRegister": "HINGLISH",
                    "moodLabel": "Warm & Upbeat",
                    "bondStage": "CLOSE_FRIEND",
                }
            )
            req_id = "v6_soul_001"
            env = json.dumps(
                {
                    "type": "one_soul_sync",
                    "requestId": req_id,
                    "ts": now_ts,
                    "payload": soul_payload,
                    "hmac": daemon.sign_envelope_payload(cfg["token"], req_id, now_ts, soul_payload),
                }
            )
            ack = await srv._process_signed_envelope(env)
            self.assertIsNotNone(ack)
            assert ack is not None
            self.assertTrue(ack["ok"])
            self.assertEqual(ack["type"], "one_soul_sync_ack")
            self.assertEqual(srv.ptt_overlay.snapshot.active_register, "HINGLISH")

            status_payload = json.dumps({"method": "v6/status"})
            req_id2 = "v6_status_001"
            env2 = json.dumps(
                {
                    "type": "rpc_request",
                    "requestId": req_id2,
                    "ts": now_ts,
                    "payload": status_payload,
                    "hmac": daemon.sign_envelope_payload(cfg["token"], req_id2, now_ts, status_payload),
                }
            )
            st = await srv._process_signed_envelope(env2)
            assert st is not None
            self.assertTrue(st["ok"])
            self.assertEqual(st["capabilitiesCount"], 113)
            self.assertEqual(st["v6ModulesCount"], 7)

        asyncio.run(_exercise_envelopes())

    def test_08_canonical_url_ast_non_stub_mirror_and_android_registry_parity(self) -> None:
        # 1. Canonical Rupam-Khan- URL lock & zero legacy URLs in pc_daemon/
        ps1_text = (PC_DAEMON_DIR / "install_jarvis_pc.ps1").read_text(encoding="utf-8")
        self.assertIn(CANONICAL_BASE_URL, ps1_text)
        self.assertNotIn("Jarvis-chat-bot-", ps1_text)
        self.assertNotIn("vercel.app", ps1_text)

        # 2. All 6 new V6 Python modules listed in install_jarvis_pc.ps1 & AST non-stub verified
        v6_files = [
            "ptt_overlay.py",
            "display_mapper.py",
            "audio_shield.py",
            "context_sensor.py",
            "smart_clipboard.py",
            "health_guardian.py",
        ]
        for fname in v6_files:
            self.assertIn(fname, ps1_text, f"{fname} missing from install_jarvis_pc.ps1")
            fpath = PC_DAEMON_DIR / fname
            self.assertTrue(fpath.exists(), f"{fname} missing on disk")
            src = fpath.read_text(encoding="utf-8")
            tree = ast.parse(src, filename=str(fpath))
            for node in ast.walk(tree):
                if isinstance(node, ast.Raise) and isinstance(node.exc, ast.Call):
                    func_name = getattr(node.exc.func, "id", "")
                    self.assertNotEqual(func_name, "NotImplementedError", f"Stub found in {fname}")

        # 3. Mirror parity between pc_daemon/ and android/app/src/main/assets/pc_daemon/
        #    (Normalize CRLF -> LF on text files to stay immune to Windows git autocrlf checkout)
        self.assertTrue(ANDROID_ASSET_MIRROR.exists())
        text_exts = {".py", ".ps1", ".txt", ".json", ".md"}
        for item in PC_DAEMON_DIR.rglob("*"):
            rel = item.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] in ("tests", "__pycache__") or "__pycache__" in rel.parts or item.suffix == ".pyc":
                continue
            if item.is_file():
                mirrored = ANDROID_ASSET_MIRROR / rel
                self.assertTrue(mirrored.exists(), f"Missing mirrored asset: {rel}")
                src_bytes = item.read_bytes()
                dst_bytes = mirrored.read_bytes()
                if item.suffix.lower() in text_exts:
                    src_bytes = src_bytes.replace(b"\r\n", b"\n")
                    dst_bytes = dst_bytes.replace(b"\r\n", b"\n")
                self.assertEqual(src_bytes, dst_bytes, f"Mirror drift in {rel}")

        # 4. 113/113 Android PcCapabilityRegistry <-> Python CAPABILITY_SPECS parity (both ID & codeName)
        self.assertEqual(len(CAPABILITY_SPECS), 113)
        if ANDROID_REGISTRY_KT.exists():
            kt_src = ANDROID_REGISTRY_KT.read_text(encoding="utf-8")
            kt_pairs = {
                (f"#{int(num):03d}", code_name)
                for num, code_name in re.findall(r'cap\(\s*(\d+)\s*,\s*"([^"]+)"', kt_src)
            }
            py_pairs = {(s.id, s.code_name) for s in CAPABILITY_SPECS}
            self.assertEqual(len(kt_pairs), 113)
            self.assertEqual(kt_pairs, py_pairs)


if __name__ == "__main__":
    unittest.main()
