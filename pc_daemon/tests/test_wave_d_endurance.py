"""JARVIS V7.5 Wave D — Endurance, Diagnostics, Mirror Parity, ASCII & Single-Instance Tests."""

from __future__ import annotations

import hashlib
import logging
from pathlib import Path
import re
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

from jarvis_pc_daemon import DAEMON_VERSION
import pc_diagnostics
from sky.instance_guard import InstanceGuard


class TestWaveDEnduranceAndHardening(unittest.TestCase):
    def setUp(self) -> None:
        pc_diagnostics.clear_diagnostics_for_testing()
        self.tmp_dir = Path(tempfile.mkdtemp(prefix="jarvis_wave_d_"))

    def tearDown(self) -> None:
        shutil.rmtree(self.tmp_dir, ignore_errors=True)

    def test_01_daemon_version_is_7_5_0(self) -> None:
        self.assertEqual(DAEMON_VERSION, "7.5.0")

    def test_02_diagnostics_redact_secrets_dedup_and_ring_cap_50(self) -> None:
        redacted = pc_diagnostics.redact_secrets(
            "api_key=AIzaSyTestSecretKey1234567890 Bearer abcDEF123456 token=super_secret_pw"
        )
        self.assertNotIn("AIzaSyTestSecretKey1234567890", redacted)
        self.assertNotIn("super_secret_pw", redacted)
        self.assertIn("REDACTED", redacted)

        self.assertTrue(pc_diagnostics.log_non_fatal("TestComp", "same error", now_monotonic=100.0))
        self.assertFalse(pc_diagnostics.log_non_fatal("TestComp", "same error", now_monotonic=102.0))
        self.assertTrue(pc_diagnostics.log_non_fatal("TestComp", "same error", now_monotonic=115.0))

        for i in range(60):
            pc_diagnostics.log_non_fatal("CapComp", f"err-{i}", now_monotonic=200.0 + i * 20.0)
        entries = pc_diagnostics.get_recent_diagnostics()
        self.assertEqual(len(entries), 50)
        self.assertEqual(entries[0]["message"], "err-59")

    def test_03_safe_utf8_rotating_handler_and_orphan_temp_cleanup(self) -> None:
        log_path = self.tmp_dir / "daemon.log"
        handler = pc_diagnostics.SafeUtf8RotatingFileHandler(str(log_path), maxBytes=4096, backupCount=2)
        try:
            logger = logging.getLogger("jarvis.wave_d.utf8_test")
            logger.addHandler(handler)
            logger.setLevel(logging.INFO)
            logger.info("Unicode test: নমস্কার नमस्ते 🚀")
            handler.flush()
            logger.removeHandler(handler)
        finally:
            handler.close()

        content = log_path.read_text(encoding="utf-8")
        self.assertIn("নমস্কার", content)
        self.assertIn("नमस्ते", content)

        stale_tmp = self.tmp_dir / "old_state.tmp"
        fresh_tmp = self.tmp_dir / "new_state.tmp"
        stale_tmp.write_text("old", encoding="utf-8")
        fresh_tmp.write_text("new", encoding="utf-8")
        now_ts = time.time()
        # Backdate stale file > 24h
        import os

        os.utime(stale_tmp, (now_ts - 90_000, now_ts - 90_000))
        removed = pc_diagnostics.cleanup_orphan_temp_files(self.tmp_dir, max_age_sec=86_400.0, now_ts=now_ts)
        self.assertEqual(removed, 1)
        self.assertFalse(stale_tmp.exists())
        self.assertTrue(fresh_tmp.exists())

    def test_04_sleep_wake_jump_detector(self) -> None:
        self.assertFalse(pc_diagnostics.detect_sleep_wake_jump(1000.0, 10.0, 1005.0, 15.0))
        self.assertTrue(pc_diagnostics.detect_sleep_wake_jump(1000.0, 10.0, 1120.0, 15.0))

    def test_05_instance_guard_blocks_duplicate_process(self) -> None:
        pid_file = self.tmp_dir / "jarvis_daemon.pid.json"
        pid_file.write_text(
            '{"pid": 999999, "create_time": 100.0, "manual_enabled": true}',
            encoding="utf-8",
        )
        guard = InstanceGuard(
            pid_file=pid_file,
            install_dir=self.tmp_dir,
            mutex_name=f"Local\\JARVIS_WaveD_Test_{int(time.time() * 1000)}",
            pid_alive_fn=lambda pid, ct: pid == 999999,
        )
        self.assertFalse(guard.acquire())

    def test_06_zero_bare_except_across_pc_daemon(self) -> None:
        bare_except_re = re.compile(r"^\s*except\s*:", re.MULTILINE)
        offenders = []
        for py_file in sorted(PC_DAEMON_DIR.rglob("*.py")):
            if "__pycache__" in py_file.parts:
                continue
            text = py_file.read_text(encoding="utf-8", errors="ignore")
            if bare_except_re.search(text):
                offenders.append(str(py_file.relative_to(PC_DAEMON_DIR)))
        self.assertEqual(offenders, [], f"Found bare except: in {offenders}")

    def test_07_installer_is_strictly_ascii_with_localsubnet_and_pc_diagnostics(self) -> None:
        ps1 = PC_DAEMON_DIR / "install_jarvis_pc.ps1"
        raw = ps1.read_bytes()
        non_ascii = [b for b in raw if b > 0x7F]
        self.assertEqual(non_ascii, [], f"Found non-ASCII bytes in install_jarvis_pc.ps1: {len(non_ascii)}")
        text = raw.decode("ascii")
        self.assertIn("-RemoteAddress LocalSubnet", text)
        self.assertIn('"pc_diagnostics.py"', text)

    def test_08_pc_daemon_mirror_parity_is_exact(self) -> None:
        mismatches = []
        for src in sorted(PC_DAEMON_DIR.rglob("*")):
            if not src.is_file():
                continue
            rel = src.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] == "tests" or "__pycache__" in rel.parts or src.suffix == ".pyc":
                continue
            dst = ANDROID_ASSET_MIRROR / rel
            if not dst.exists():
                mismatches.append(f"MISSING:{rel}")
                continue
            if hashlib.sha256(src.read_bytes()).digest() != hashlib.sha256(dst.read_bytes()).digest():
                mismatches.append(f"DIFF:{rel}")
        self.assertEqual(mismatches, [], f"PC daemon asset mirror mismatches: {mismatches}")


if __name__ == "__main__":
    unittest.main()
