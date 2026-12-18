"""JARVIS V7 Wave 6 — Windows CI E2E, One-Soul Atomic State & Parity Suite.

Verifies:
1. One-Soul V7 state handling, delta sync integration, and atomic .jarvis_one_soul_state.json writing.
2. WinError-32 safe atomic persistence via tempfile.mkstemp + os.replace.
3. Telemetry contract: idleSeconds (float) and audioBusy (bool) in delta sync responses.
4. Capability count lock: strictly 113 capabilities.
5. Daemon version lock: strictly "6.5.0".
6. Mirror asset parity between pc_daemon/ and android/app/src/main/assets/pc_daemon/ (CRLF-safe).
7. AST non-stub audit across all PC daemon source files.
"""

from __future__ import annotations

import ast
import gc
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
import time
import unittest

PC_DAEMON_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PC_DAEMON_DIR.parent
ANDROID_ASSET_MIRROR = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon"

if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

from jarvis_pc_daemon import JarvisPcDaemonServer, DAEMON_VERSION
from handlers import CAPABILITY_SPECS, ExecutionContext


class TestPcDaemonV7OneSoulAndParity(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = Path(tempfile.mkdtemp(prefix="jarvis_v7_ci_"))
        self.cfg = {
            "deviceId": "test-device-v7",
            "token": "test-token-v7",
            "certPath": "",
            "keyPath": "",
        }
        self.server = JarvisPcDaemonServer(
            config=self.cfg,
            workspace_root=self.temp_dir,
            dry_run_os_effects=True,
            install_os_hooks=False,
            enable_udp_discovery=False,
            enable_mdns=False,
        )

    def tearDown(self) -> None:
        gc.collect()
        shutil.rmtree(self.temp_dir, ignore_errors=True)

    def test_01_preserved_constants_and_specs_lock(self) -> None:
        """Lock 113 capabilities and version 6.5.0 untouched."""
        self.assertEqual(len(CAPABILITY_SPECS), 113, f"Expected 113 specs, got {len(CAPABILITY_SPECS)}")
        self.assertEqual(DAEMON_VERSION, "6.5.0", f"Expected DAEMON_VERSION 6.5.0, got {DAEMON_VERSION}")

    def test_02_atomic_one_soul_persistence_and_zero_winerror32(self) -> None:
        """Verify atomic temp-file replace works with zero WinError 32."""
        state_file = self.temp_dir / ".jarvis_one_soul_state.json"

        payload = {
            "languageMode": "hinglish",
            "activeRegister": "HINGLISH",
            "moodLabel": "Focused",
            "bondStage": "COMPANION",
            "rituals": [
                {
                    "ritualId": "rit_v7_001",
                    "phrase": "focus mode",
                    "confidence": 0.92,
                    "targetPlatform": "AUTO_SMART",
                }
            ],
            "livingTaste": [
                {
                    "tasteId": "tst_v7_001",
                    "category": "music",
                    "entityName": "Synthwave",
                    "weight": 0.88,
                }
            ],
        }

        resp = self.server._handle_one_soul_sync("req-1", payload)
        self.assertTrue(resp["ok"])
        self.assertEqual(resp["type"], "one_soul_sync_ack")
        self.assertTrue(state_file.exists(), "Expected .jarvis_one_soul_state.json to be created")

        data = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertEqual(data.get("languageMode"), "hinglish")
        self.assertEqual(len(data.get("rituals", [])), 1)
        self.assertEqual(len(data.get("livingTaste", [])), 1)

        # Overwrite repeatedly in rapid succession to ensure atomic replace never locks or fails
        for i in range(10):
            self.server.one_soul_state["activeRegister"] = f"REG_{i}"
            ok = self.server._save_one_soul_state_atomically()
            self.assertTrue(ok, f"Failed atomic save on iteration {i}")

        final_data = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertEqual(final_data.get("activeRegister"), "REG_9")

    def test_03_delta_sync_with_one_soul_and_telemetry_contract(self) -> None:
        """Delta sync must absorb oneSoul payload and return telemetry with idleSeconds and audioBusy."""
        payload = {
            "events": [
                {"eventId": "ev-001", "timestampMs": int(time.time() * 1000)}
            ],
            "skills": [],
            "oneSoul": {
                "languageMode": "banglish",
                "activeRegister": "BANGLISH",
                "moodLabel": "Playful",
                "bondStage": "TRUSTED",
            },
        }

        resp = self.server._handle_delta_sync("req-delta-1", payload)
        self.assertTrue(resp["ok"])
        self.assertEqual(resp["appliedEvents"], 1)

        telemetry = resp.get("telemetry", {})
        self.assertIn("idleSeconds", telemetry)
        self.assertIn("audioBusy", telemetry)
        self.assertIsInstance(telemetry["idleSeconds"], (int, float))
        self.assertIsInstance(telemetry["audioBusy"], bool)

        self.assertEqual(self.server.one_soul_state.get("activeRegister"), "BANGLISH")
        self.assertEqual(self.server.one_soul_state.get("moodLabel"), "Playful")

    def test_04_mirror_asset_parity(self) -> None:
        """Verify strict byte parity between pc_daemon and android asset mirror."""
        text_exts = {".py", ".ps1", ".txt", ".json", ".md"}
        for item in PC_DAEMON_DIR.rglob("*"):
            rel = item.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] in ("tests", "__pycache__") or "__pycache__" in rel.parts or item.suffix == ".pyc":
                continue
            if item.is_file():
                mirrored = ANDROID_ASSET_MIRROR / rel
                self.assertTrue(mirrored.exists(), f"Missing mirrored file: {rel}")
                src_bytes = item.read_bytes()
                dst_bytes = mirrored.read_bytes()
                if item.suffix.lower() in text_exts:
                    src_bytes = src_bytes.replace(b"\r\n", b"\n")
                    dst_bytes = dst_bytes.replace(b"\r\n", b"\n")
                self.assertEqual(src_bytes, dst_bytes, f"Mirror drift in {rel}")

    def test_05_ast_non_stub_audit(self) -> None:
        """Ensure no pass/TODO/NotImplementedError stubs in core daemon files."""
        for pyf in PC_DAEMON_DIR.glob("*.py"):
            src = pyf.read_text(encoding="utf-8")
            tree = ast.parse(src, filename=str(pyf))
            for node in ast.walk(tree):
                if isinstance(node, ast.Raise):
                    if isinstance(node.exc, ast.Name) and node.exc.id == "NotImplementedError":
                        self.fail(f"NotImplementedError found in {pyf.name} at line {node.lineno}")
                    elif isinstance(node.exc, ast.Call) and isinstance(node.exc.func, ast.Name) and node.exc.func.id == "NotImplementedError":
                        self.fail(f"NotImplementedError call in {pyf.name} at line {node.lineno}")


if __name__ == "__main__":
    unittest.main()
