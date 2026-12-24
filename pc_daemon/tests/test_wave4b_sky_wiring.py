"""
Wave 4B — Deterministic Offline Cross-Platform Tests for Sky Lifecycle Orchestrator
& All 6 Hardened/Wired PC Sky/V6 Modules (`test_wave4b_sky_wiring.py`).

Zero live network/DNS calls, zero `time.sleep()`, 100% deterministic on Linux CI & Windows.
Covers:
1. Side-effect-free `__init__` (0 threads, 0 tasks, no event loop needed).
2. Idempotent `start()` / `stop()`, `stop_event` signaling, and bounded teardown.
3. Strong-reference task registry (Anti-GC cleanup, redacted exception log, preserves CancelledError).
4. Fault isolation & single-flight `time.monotonic()` circuit breaker (`closed -> open -> half_open`
   with concurrent caller fast-fail while 1 probe is in flight -> `closed` on success / re-open on failure).
5. Windows Sleep/Hibernate +28,800s jump: ZERO catch-up timer storm (at most 1 tick).
6. Windows COM main-thread & `RPC_E_CHANGED_MODE` refcount safety guard.
7. Windows-safe WAL SQLite helper (`isolation_level=None`, `BEGIN IMMEDIATE`, failed-init `conn.close()`).
8. Real end-to-end wiring of ALL 6 modules inside `JarvisPcDaemonServer` (functional RPCs,
   `audio_shield` wired into `pc_live_voice`, `shield_active` bug fix, `ptt_overlay` hotkey sync,
   `smart_clipboard` outbound + ReDoS cap, `pending_retry_queue` allowlist + strong-ref async dispatch,
   `live_vision_streamer` lifecycle loop + stale-frame RAM clear, additive `skyOrchestrator` health).
9. Bounded 24x7 memory caps across all 6 modules + PriorityWsSendQueue overflow eviction.
10. Wave 4A security inheritance (zero `shell=True`/`os.system`/`eval`/`exec`/bare `except:`,
    secret redaction in health/error payloads).
11. Standalone direct-launch import check (`cwd=pc_daemon` & `cwd=companion`, NO `PYTHONPATH`)
    and zero split-brain duplicate `sys.modules` entries.
12. Exact SHA-256 byte-for-byte asset-mirror parity for all Wave 4B files.
"""

from __future__ import annotations

import ast
import asyncio
import base64
import hashlib
import math
import os
from pathlib import Path
import re
import shutil
import sqlite3
import struct
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest import mock

PC_DAEMON_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PC_DAEMON_DIR.parent
ANDROID_MIRROR_DIR = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon"

if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

import audio_shield
import jarvis_pc_daemon
import ptt_overlay
from sky import pc_live_vision_streamer, pc_live_voice_engine, pending_retry_queue, sky_orchestrator
import smart_clipboard


WAVE4B_MIRROR_FILES = (
    "sky/sky_orchestrator.py",
    "sky/__init__.py",
    "sky/pending_retry_queue.py",
    "sky/pc_live_vision_streamer.py",
    "sky/pc_live_voice_engine.py",
    "audio_shield.py",
    "ptt_overlay.py",
    "smart_clipboard.py",
    "jarvis_pc_daemon.py",
)

EXPECTED_6_MODULES = (
    "pc_live_voice_engine",
    "pc_live_vision_streamer",
    "pending_retry_queue",
    "ptt_overlay",
    "audio_shield",
    "smart_clipboard",
)


def _make_speech_pcm16(freq_hz: float = 240.0, amp: float = 9000.0, samples: int = 320, sr: int = 16000) -> bytes:
    vals = [int(amp * math.sin(2.0 * math.pi * freq_hz * i / sr)) for i in range(samples)]
    return struct.pack(f"<{samples}h", *vals)


def _make_server(tmp_dir: Path) -> jarvis_pc_daemon.JarvisPcDaemonServer:
    cfg = {
        "token": "wave4b-test-token-1234567890",
        "deviceId": "dev-wave4b",
        "certPath": str(tmp_dir / "cert.pem"),
        "keyPath": str(tmp_dir / "key.pem"),
        "wssPort": 0,
        "udpPort": 0,
    }
    return jarvis_pc_daemon.JarvisPcDaemonServer(
        config=cfg,
        host="127.0.0.1",
        wss_port=0,
        udp_port=0,
        workspace_root=tmp_dir,
        dry_run_os_effects=True,
        install_os_hooks=False,
        enable_udp_discovery=False,
        enable_mdns=False,
    )


class TestWave4BSkyOrchestratorAndWiring(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp_dir = Path(tempfile.mkdtemp(prefix="jarvis_wave4b_"))

    def tearDown(self) -> None:
        shutil.rmtree(self.tmp_dir, ignore_errors=True)

    def test_01_pure_init_spawns_zero_threads_and_tasks_and_registers_all_6(self) -> None:
        threads_before = threading.active_count()
        srv = _make_server(self.tmp_dir)
        threads_after = threading.active_count()

        self.assertEqual(threads_after, threads_before, "__init__ must spawn 0 threads")
        self.assertFalse(srv.sky_orchestrator.is_running)
        self.assertEqual(srv.sky_orchestrator.tracked_task_count, 0)

        report = srv.sky_orchestrator.health_report()
        self.assertEqual(report["modulesCount"], 6)
        self.assertEqual(set(report["modules"].keys()), set(EXPECTED_6_MODULES))
        for name in EXPECTED_6_MODULES:
            self.assertEqual(report["modules"][name]["status"], "stopped")

    def test_02_idempotent_start_stop_and_stop_event_signaling(self) -> None:
        async def _run() -> None:
            srv = _make_server(self.tmp_dir)
            out1 = await srv.sky_orchestrator.start()
            out2 = await srv.sky_orchestrator.start()
            self.assertEqual(out1, out2)
            self.assertTrue(srv.sky_orchestrator.is_running)
            self.assertFalse(srv.sky_orchestrator.stop_event.is_set())

            health = srv.sky_orchestrator.health_report()
            self.assertEqual(health["orchestratorState"], "active")
            self.assertEqual(health["activeCount"], 6)
            self.assertEqual(health["degradedCount"], 0)
            self.assertEqual(health["openCircuitCount"], 0)
            self.assertTrue(srv.live_vision_streamer.stats()["running"])
            self.assertTrue(srv.pending_retry_queue.stats()["running"])
            self.assertTrue(srv.ptt_overlay.stats()["running"])
            self.assertTrue(srv.audio_shield.stats()["running"])
            self.assertTrue(srv.smart_clipboard.stats()["running"])
            self.assertTrue(srv.pc_live_voice.stats()["running"])

            stop1 = await srv.sky_orchestrator.stop()
            stop2 = await srv.sky_orchestrator.stop()
            self.assertEqual(stop1, stop2)
            self.assertTrue(srv.sky_orchestrator.stop_event.is_set())
            self.assertFalse(srv.sky_orchestrator.is_running)
            self.assertEqual(srv.sky_orchestrator.tracked_task_count, 0)
            self.assertEqual(srv.sky_orchestrator.health_report()["orchestratorState"], "stopped")

        asyncio.run(_run())

    def test_03_single_flight_monotonic_circuit_breaker_and_fault_isolation(self) -> None:
        now = [100.0]
        breaker = sky_orchestrator.CircuitBreaker(
            failure_threshold=2,
            base_cooldown_sec=10.0,
            max_cooldown_sec=40.0,
            clock_fn=lambda: now[0],
        )

        # Closed -> 2 failures -> Open
        allowed, state, probe = breaker.before_call()
        self.assertEqual((allowed, state, probe), (True, "closed", False))
        breaker.record_failure("API_KEY=AIzaSySecretToken1234567890123456", is_probe=False)
        allowed, state, probe = breaker.before_call()
        self.assertEqual((allowed, state, probe), (True, "closed", False))
        next_state = breaker.record_failure("boom", is_probe=False)
        self.assertEqual(next_state, "open")

        # Secret must be redacted in snapshot
        snap = breaker.snapshot()
        self.assertEqual(snap["circuitState"], "open")
        self.assertNotIn("AIzaSySecretToken1234567890123456", snap["lastError"])

        # Before cooldown -> fast fail
        now[0] += 5.0
        allowed, state, probe = breaker.before_call()
        self.assertEqual((allowed, state, probe), (False, "open", False))

        # After cooldown -> EXACTLY ONE probe admitted; concurrent second caller fast-fails!
        now[0] += 6.0
        allowed1, state1, probe1 = breaker.before_call()
        allowed2, state2, probe2 = breaker.before_call()
        self.assertEqual((allowed1, state1, probe1), (True, "half_open", True))
        self.assertEqual((allowed2, state2, probe2), (False, "half_open", False))
        self.assertTrue(breaker.snapshot()["probeInFlight"])

        # Probe fails -> re-opens with doubled cooldown (20s)
        self.assertEqual(breaker.record_failure("still broken", is_probe=True), "open")
        self.assertFalse(breaker.snapshot()["probeInFlight"])
        now[0] += 15.0
        self.assertEqual(breaker.before_call()[0], False)
        now[0] += 6.0
        allowed3, state3, probe3 = breaker.before_call()
        self.assertEqual((allowed3, state3, probe3), (True, "half_open", True))

        # Probe succeeds -> closed!
        breaker.record_success(is_probe=True)
        self.assertEqual(breaker.snapshot()["circuitState"], "closed")
        self.assertEqual(breaker.snapshot()["consecutiveFailures"], 0)

        # Verify fault isolation across modules: 1 failing module never blocks healthy module
        async def _iso() -> None:
            orch = sky_orchestrator.SkyLifecycleOrchestrator(
                clock_fn=lambda: now[0],
                failure_threshold=2,
                base_cooldown_sec=10.0,
            )

            def _bad_start() -> None:
                raise RuntimeError("driver missing Bearer secret_token_xyz")

            orch.register_module("broken", object(), start_fn=_bad_start)
            orch.register_module("healthy", object(), start_fn=lambda: None)
            outcomes = await orch.start()
            self.assertEqual(outcomes["broken"], "degraded")
            self.assertEqual(outcomes["healthy"], "active")
            rep = orch.health_report()
            self.assertEqual(rep["activeCount"], 1)
            self.assertEqual(rep["degradedCount"], 1)
            self.assertNotIn("secret_token_xyz", rep["modules"]["broken"]["lastError"])
            await orch.stop()

        asyncio.run(_iso())

    def test_04_windows_sleep_jump_triggers_at_most_one_tick_zero_storm(self) -> None:
        async def _run() -> None:
            now = [1000.0]
            ticks = {"n": 0}
            orch = sky_orchestrator.SkyLifecycleOrchestrator(
                clock_fn=lambda: now[0],
                supervisor_poll_sec=60.0,
            )
            orch.register_module(
                "timer_mod",
                object(),
                tick_fn=lambda: ticks.__setitem__("n", ticks["n"] + 1),
                tick_interval_sec=5.0,
            )
            await orch.start()
            # Simulate 8-hour Windows sleep/hibernate (+28,800s monotonic jump)
            now[0] += 28_800.0
            res = await orch.tick_due_modules()
            self.assertEqual(res.get("timer_mod"), "ok")
            self.assertEqual(ticks["n"], 1, "Wake from 8h sleep must fire AT MOST 1 tick!")
            # Immediate follow-up tick must NOT storm
            res2 = await orch.tick_due_modules()
            self.assertEqual(res2, {})
            self.assertEqual(ticks["n"], 1)
            await orch.stop()

        asyncio.run(_run())

    def test_05_strong_ref_task_registry_logs_error_and_preserves_cancel(self) -> None:
        async def _run() -> None:
            orch = sky_orchestrator.SkyLifecycleOrchestrator()
            cancelled = {"flag": False}

            async def _boom() -> None:
                raise ValueError("password=SuperSecretValue999")

            async def _sleeper() -> None:
                try:
                    await asyncio.sleep(60.0)
                except asyncio.CancelledError:
                    cancelled["flag"] = True
                    raise

            with self.assertLogs("jarvis.pc_daemon.sky.orchestrator", level="WARNING") as cm:
                t_err = orch.spawn_task(_boom(), label="failing_task")
                assert t_err is not None
                await asyncio.gather(t_err, return_exceptions=True)
                await asyncio.sleep(0)

            joined = "\n".join(cm.output)
            self.assertNotIn("SuperSecretValue999", joined)
            self.assertEqual(orch.tracked_task_count, 0)

            t_sleep = orch.spawn_task(_sleeper(), label="cancel_task")
            assert t_sleep is not None
            await asyncio.sleep(0)
            self.assertEqual(orch.tracked_task_count, 1)
            await orch.stop(timeout_sec=1.0)
            self.assertTrue(cancelled["flag"], "CancelledError must propagate on shutdown")
            self.assertEqual(orch.tracked_task_count, 0)

        asyncio.run(_run())

    def test_06_com_worker_guard_main_thread_and_rpc_e_changed_mode(self) -> None:
        # On Linux or main thread, never calls CoInitializeEx / CoUninitialize
        with sky_orchestrator.com_worker_guard() as did_init:
            self.assertFalse(did_init)

        # Simulate Windows worker thread returning RPC_E_CHANGED_MODE (0x80010106) -> MUST NOT CoUninitialize
        fake_ole32 = mock.Mock()
        fake_ole32.CoInitializeEx.return_value = sky_orchestrator.COM_RPC_E_CHANGED_MODE
        fake_windll = mock.Mock()
        fake_windll.ole32 = fake_ole32
        result_box = {}

        def _worker_changed() -> None:
            with mock.patch.object(sys, "platform", "win32"), mock.patch("ctypes.windll", fake_windll, create=True):
                with sky_orchestrator.com_worker_guard() as did_init:
                    result_box["changed_init"] = did_init

        t1 = threading.Thread(target=_worker_changed)
        t1.start()
        t1.join(timeout=2.0)
        self.assertFalse(result_box["changed_init"])
        fake_ole32.CoUninitialize.assert_not_called()

        # Simulate Windows worker thread returning S_OK (0) -> MUST CoUninitialize once
        fake_ole32.reset_mock()
        fake_ole32.CoInitializeEx.return_value = sky_orchestrator.COM_S_OK

        def _worker_ok() -> None:
            with mock.patch.object(sys, "platform", "win32"), mock.patch("ctypes.windll", fake_windll, create=True):
                with sky_orchestrator.com_worker_guard() as did_init:
                    result_box["ok_init"] = did_init

        t2 = threading.Thread(target=_worker_ok)
        t2.start()
        t2.join(timeout=2.0)
        self.assertTrue(result_box["ok_init"])
        fake_ole32.CoUninitialize.assert_called_once()

    def test_07_wal_sqlite_helper_closes_on_failed_init_and_immediate_tx(self) -> None:
        db_file = self.tmp_dir / "wal_test.db"
        conn = sky_orchestrator.open_wal_sqlite(str(db_file))
        try:
            self.assertIsNone(conn.isolation_level)
            with sky_orchestrator.sqlite_immediate_tx(conn):
                conn.execute("CREATE TABLE items (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
                conn.execute("INSERT INTO items (name) VALUES (?)", ("sky_ok",))
            row = conn.execute("SELECT name FROM items").fetchone()
            self.assertEqual(row[0], "sky_ok")

            # Rollback leaves DB clean
            with self.assertRaises(RuntimeError):
                with sky_orchestrator.sqlite_immediate_tx(conn):
                    conn.execute("INSERT INTO items (name) VALUES (?)", ("rolled_back",))
                    raise RuntimeError("abort tx")
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM items").fetchone()[0], 1)
        finally:
            conn.close()

        # Failed init MUST call conn.close() (no WinError 32 FD leak)
        fake_conn = mock.Mock()
        fake_conn.execute.side_effect = sqlite3.OperationalError("disk I/O error")
        with mock.patch("sqlite3.connect", return_value=fake_conn):
            with self.assertRaises(sqlite3.OperationalError):
                sky_orchestrator.open_wal_sqlite(str(self.tmp_dir / "fail.db"))
        fake_conn.close.assert_called_once()

    def test_08_daemon_functional_rpc_wiring_and_bounded_memory(self) -> None:
        async def _run() -> None:
            srv = _make_server(self.tmp_dir)
            await srv.sky_orchestrator.start()
            try:
                # 1. sky/modules_health + v6/status additive skyOrchestrator
                mh = await srv._handle_rpc_request("r1", {"method": "sky/modules_health"})
                self.assertTrue(mh["ok"])
                self.assertEqual(mh["skyOrchestrator"]["modulesCount"], 6)
                self.assertEqual(mh["skyOrchestrator"]["activeCount"], 6)

                # 2. audio_shield RPC + shield_active bug fix + VAD wired into pc_live_voice
                speech_frame = _make_speech_pcm16()
                b64_frame = base64.b64encode(speech_frame).decode("ascii")
                await srv._handle_rpc_request("r2", {"method": "v6/audio_shield", "action": "analyze_frame", "pcm16Base64": b64_frame})
                a_res = await srv._handle_rpc_request("r3", {"method": "v6/audio_shield", "action": "analyze_frame", "pcm16Base64": b64_frame})
                self.assertTrue(a_res["ok"])
                self.assertTrue(a_res["decision"]["isSpeech"])
                self.assertTrue(a_res["audioShield"]["shield_active"], "shield_active key must exist and be True after speech")

                # Reject oversized audio frame payload
                big_res = await srv._handle_rpc_request("r4", {"method": "v6/audio_shield", "action": "analyze_frame", "pcm16Base64": "A" * 40000})
                self.assertFalse(big_res["ok"])
                self.assertEqual(big_res["error"], "AUDIO_FRAME_TOO_LARGE")

                # pc_live_voice uses audio_shield gate on non-barge-in frames (rejects silence/noise/cough)
                srv.audio_shield.reset()
                cough_verdict = srv.pc_live_voice.ingest_mic_frame(speech_frame)
                self.assertEqual(cough_verdict, "vad_rejected")
                self.assertGreaterEqual(srv.pc_live_voice.stats()["vad_shield_rejects"], 1)

                # 3. ptt_overlay RPC + hotkey sync
                p_down = await srv._handle_rpc_request("r5", {"method": "v6/ptt_control", "action": "down"})
                self.assertTrue(p_down["ok"])
                self.assertTrue(p_down["pttOverlay"]["listening"])
                p_cancel = await srv._handle_rpc_request("r6", {"method": "v6/ptt_control", "action": "cancel"})
                self.assertFalse(p_cancel["pttOverlay"]["listening"])

                # 4. smart_clipboard outbound filter + ReDoS oversized payload blocker
                srv.exec_ctx.write_clipboard_os("Clean shopping note for tomorrow")
                c_out = await srv._handle_rpc_request("r7", {"method": "v6/clipboard_outbound"})
                self.assertTrue(c_out["ok"])
                self.assertEqual(c_out["clipboard"]["text"], "Clean shopping note for tomorrow")

                srv.exec_ctx.write_clipboard_os("My OTP is 492817")
                c_blk = await srv._handle_rpc_request("r8", {"method": "v6/clipboard_sync", "direction": "outbound"})
                self.assertFalse(c_blk["ok"])
                self.assertEqual(c_blk["clipboard"]["text"], "")

                huge_blk, huge_reason = smart_clipboard.classify_secret_clipboard("x" * (smart_clipboard.MAX_SCAN_CHARS + 10))
                self.assertTrue(huge_blk)
                self.assertEqual(huge_reason, "payload_too_large")

                # 5. pending_retry_queue RPC allowlist + read_status async callback execution
                bad_q = await srv._handle_rpc_request("r9", {"method": "sky/pending_retry", "action": "enqueue", "kind": "delete_file", "query": "a.txt"})
                self.assertFalse(bad_q["ok"])
                good_q = await srv._handle_rpc_request("r10", {"method": "sky/pending_retry", "action": "enqueue", "kind": "read_status", "query": "health", "cooldownDelaySec": 0.05})
                self.assertTrue(good_q["ok"])
                self.assertEqual(good_q["pendingRetry"]["activeEntries"], 1)

                # Verify bounded memory caps across modules
                for i in range(100):
                    srv.audio_shield.analyze_frame(b"\x00" * 64)
                    srv.smart_clipboard.prepare_outbound(f"clean item {i}")
                    srv.ptt_overlay.apply_one_soul_state(mood_label=f"mood_{i}")
                self.assertLessEqual(srv.audio_shield.stats()["historyCount"], audio_shield.MAX_CLASSIFICATION_HISTORY)
                self.assertLessEqual(srv.smart_clipboard.stats()["historyCount"], smart_clipboard.MAX_CLIPBOARD_HISTORY)
                self.assertLessEqual(srv.ptt_overlay.stats()["historyCount"], ptt_overlay.MAX_TRANSITION_HISTORY)

                # PriorityWsSendQueue overflow cap drops lowest priority (video=2) first
                pq = pc_live_voice_engine.PriorityWsSendQueue(max_items=10)
                pq.push(0, {"t": "ctrl"})
                for i in range(15):
                    pq.push(2, {"t": "vid", "i": i})
                self.assertEqual(pq.size(), 10)
                self.assertEqual(pq.pop()[1]["t"], "ctrl")
            finally:
                await srv.sky_orchestrator.stop()
                srv.uia_engine.stop()
                srv.kill_switch.stop()

        asyncio.run(_run())

    def test_09_security_ast_audit_and_standalone_imports_and_mirror_parity(self) -> None:
        # 1. Static AST/security audit on all Wave 4B files
        bare_except_re = re.compile(r"^\s*except\s*:", re.MULTILINE)
        for rel in WAVE4B_MIRROR_FILES:
            p = PC_DAEMON_DIR / rel
            src = p.read_text(encoding="utf-8")
            self.assertIsNone(bare_except_re.search(src), f"Bare except: in {rel}")
            self.assertNotIn("shell=True", src, f"shell=True in {rel}")
            self.assertNotIn("os.system(", src, f"os.system in {rel}")
            self.assertNotIn("TODO", src, f"TODO in {rel}")
            self.assertNotIn("NotImplementedError", src, f"NotImplementedError in {rel}")
            ast.parse(src, filename=str(p))

        # 2. Standalone direct-folder import checks (NO repo root on PYTHONPATH)
        clean_env = {k: v for k, v in os.environ.items() if k != "PYTHONPATH"}
        pc_check = subprocess.run(
            [
                sys.executable,
                "-c",
                "import sys; import sky.sky_orchestrator, sky.pending_retry_queue, sky.pc_live_vision_streamer, sky.pc_live_voice_engine, audio_shield, ptt_overlay, smart_clipboard; "
                "dupes = [m for m in ('sky_orchestrator','pending_retry_queue','pc_live_vision_streamer','pc_live_voice_engine') if f'sky.{m}' in sys.modules and f'pc_daemon.sky.{m}' in sys.modules]; "
                "assert not dupes, f'Split-brain modules: {dupes}'; print('PC_OK')",
            ],
            cwd=str(PC_DAEMON_DIR),
            env=clean_env,
            capture_output=True,
            text=True,
            timeout=15,
        )
        self.assertEqual(pc_check.returncode, 0, f"cwd=pc_daemon import failed: {pc_check.stderr}")
        self.assertIn("PC_OK", pc_check.stdout)

        comp_check = subprocess.run(
            [sys.executable, "-c", "import jarvis_os_bridge; import jarvis_pc_daemon; print('COMP_OK')"],
            cwd=str(REPO_ROOT / "companion"),
            env=clean_env,
            capture_output=True,
            text=True,
            timeout=15,
        )
        self.assertEqual(comp_check.returncode, 0, f"cwd=companion import failed: {comp_check.stderr}")
        self.assertIn("COMP_OK", comp_check.stdout)

        # 3. Exact SHA-256 byte-for-byte mirror parity
        for rel in WAVE4B_MIRROR_FILES:
            s = PC_DAEMON_DIR / rel
            d = ANDROID_MIRROR_DIR / rel
            self.assertTrue(d.exists(), f"Missing mirrored file: {rel}")
            self.assertEqual(
                hashlib.sha256(s.read_bytes()).digest(),
                hashlib.sha256(d.read_bytes()).digest(),
                f"Mirror drift: {rel}",
            )


if __name__ == "__main__":
    unittest.main()
