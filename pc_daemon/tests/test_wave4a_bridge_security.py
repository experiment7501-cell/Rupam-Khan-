"""
Deterministic offline cross-platform unit tests for Wave 4A:
- CSWSH Origin validation (native Android missing Origin allowed; untrusted origins blocked)
- Constant-time auth, per-client failure rate limiter, payload caps & stdlib WS frame cap
- Secret log redaction filter & shared parity with pc_diagnostics / companion bridge
- OS-independent Windows + POSIX path traversal, UNC, ADS, device prefix, reserved names,
  symlink escape, and archive safety (CVE-2026-3087 + CVE-2025-4517)
- Subprocess shell=False enforcement, tree-kill on timeout, non-hanging pipe teardown,
  and cross-platform CREATE_NO_WINDOW / detached GUI launch helpers
- Targeted Windows [WinError 10054] asyncio exception handler and Windows/worker-thread
  safe shutdown signal registration (`call_soon_threadsafe`)
- Windows-safe atomic JSON persistence with transient PermissionError retries & tmp cleanup
- Companion bridge (`jarvis_os_bridge.py` & `jarvis_pc_daemon.py`) contract & security guards
- 113 PC capabilities parity intact
"""

from __future__ import annotations

import asyncio
import importlib.util
import io
import logging
import os
from pathlib import Path
import signal
import struct
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
PC_DAEMON_DIR = REPO_ROOT / "pc_daemon"
COMPANION_DIR = REPO_ROOT / "companion"
if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

import bridge_security as bs
from handlers import CAPABILITY_SPECS, ExecutionContext
from handlers import filesystem_archive
import jarvis_pc_daemon as daemon
import pc_diagnostics


def _load_companion_module(module_name: str, filename: str):
    path = COMPANION_DIR / filename
    spec = importlib.util.spec_from_file_location(module_name, str(path))
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class Wave4AOriginAndTransportTests(unittest.TestCase):
    def test_cswsh_origin_allowlist_for_native_android_and_local_origins(self) -> None:
        # Native Android ZeroTouchPcTunnel / OkHttp omits Origin header -> ALLOWED
        self.assertTrue(bs.is_trusted_local_origin(None))
        self.assertIn(None, bs.TRUSTED_WS_ORIGINS_ALLOWLIST)
        self.assertNotIn("", bs.TRUSTED_WS_ORIGINS_ALLOWLIST)

        allowed = [
            "http://localhost",
            "https://localhost",
            "http://localhost:5173",
            "https://localhost:47822",
            "http://127.0.0.1",
            "https://127.0.0.1",
            "http://127.0.0.1:8765",
            "http://127.0.0.1:65535",
        ]
        for origin in allowed:
            with self.subTest(allowed=origin):
                self.assertTrue(bs.is_trusted_local_origin(origin))

        rejected = [
            "",
            "   ",
            "null",
            "NULL",
            "*",
            "https://evil.com",
            "http://localhost.evil.com",
            "http://127.0.0.1.evil.com",
            "http://evil-localhost.com",
            "http://localhost:0",
            "http://localhost:99999",
            "http://user@localhost:8080",
            "http://localhost:8080/path",
            "http://localhost:8080?x=1",
            "http://localhost:8080#frag",
            "http://192.168.1.50:8765",
            "file:///etc/passwd",
            "http://localhost:8080\r\nX-Injected: 1",
        ]
        for origin in rejected:
            with self.subTest(rejected=origin):
                self.assertFalse(bs.is_trusted_local_origin(origin))

    def test_constant_time_auth_rate_limiter_and_payload_bounds(self) -> None:
        self.assertTrue(bs.constant_time_token_equals("tok_abc123", "tok_abc123"))
        self.assertFalse(bs.constant_time_token_equals("tok_abc123", "tok_abc124"))
        self.assertFalse(bs.constant_time_token_equals("", ""))
        self.assertFalse(bs.constant_time_token_equals("", "tok_abc123"))

        now = [1000.0]
        limiter = bs.AuthFailureRateLimiter(
            max_failures=3,
            window_sec=30.0,
            lockout_sec=60.0,
            max_clients=32,
            clock_fn=lambda: now[0],
        )
        self.assertFalse(limiter.is_locked("10.0.0.5"))
        self.assertFalse(limiter.record_failure("10.0.0.5"))
        self.assertFalse(limiter.record_failure("10.0.0.5"))
        self.assertTrue(limiter.record_failure("10.0.0.5"))
        self.assertTrue(limiter.is_locked("10.0.0.5"))
        self.assertGreater(limiter.retry_after_sec("10.0.0.5"), 0.0)
        # Other clients unaffected
        self.assertFalse(limiter.is_locked("10.0.0.6"))
        # Auto-unlock after lockout duration
        now[0] += 61.0
        self.assertFalse(limiter.is_locked("10.0.0.5"))
        # Success resets failure counter
        limiter.record_failure("10.0.0.5")
        limiter.record_success("10.0.0.5")
        self.assertFalse(limiter.record_failure("10.0.0.5"))

        self.assertTrue(bs.validate_payload_size(0, 1024))
        self.assertTrue(bs.validate_payload_size(1024, 1024))
        self.assertFalse(bs.validate_payload_size(-1, 1024))
        self.assertFalse(bs.validate_payload_size(1025, 1024))
        self.assertFalse(bs.validate_payload_size(True, 1024))

        self.assertEqual(bs.parse_content_length_header(None, 100), (0, None, 200))
        self.assertEqual(bs.parse_content_length_header("64", 100), (64, None, 200))
        self.assertEqual(bs.parse_content_length_header("-5", 100)[2], 400)
        self.assertEqual(bs.parse_content_length_header("abc", 100)[2], 400)
        self.assertEqual(bs.parse_content_length_header("101", 100)[2], 413)

    def test_stdlib_ws_rejects_oversized_frame_and_untrusted_origin(self) -> None:
        async def _run() -> None:
            # 1. Oversized frame header (length > max_size) closes with 1009 before allocating payload
            reader = asyncio.StreamReader()
            huge_hdr = struct.pack("!BBQ", 0x81, 0x7F, 10 * 1024 * 1024)
            reader.feed_data(huge_hdr)
            reader.feed_eof()

            written = bytearray()

            class _DummyWriter:
                def write(self, data: bytes) -> None:
                    written.extend(data)

                async def drain(self) -> None:
                    pass

                def close(self) -> None:
                    pass

                async def wait_closed(self) -> None:
                    pass

            conn = daemon.StdlibWebSocketConn(reader, _DummyWriter(), max_size=1024)
            msg = await conn.recv()
            self.assertIsNone(msg)
            self.assertTrue(conn.closed)
            self.assertIn(struct.pack("!H", 1009), bytes(written))

            # 2. Untrusted Origin rejected with HTTP 403 in RFC-6455 handshake
            r_evil = asyncio.StreamReader()
            r_evil.feed_data(
                b"GET /ws HTTP/1.1\r\nHost: localhost:47822\r\nOrigin: https://evil.com\r\n"
                b"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
            )
            r_evil.feed_eof()
            evil_out = bytearray()

            class _EvilWriter(_DummyWriter):
                def write(self, data: bytes) -> None:
                    evil_out.extend(data)

            res_evil = await daemon.perform_rfc6455_server_handshake(r_evil, _EvilWriter())
            self.assertIsNone(res_evil)
            self.assertTrue(bytes(evil_out).startswith(b"HTTP/1.1 403"))

            # 3. Missing Origin (native Android client) accepted
            r_android = asyncio.StreamReader()
            r_android.feed_data(
                b"GET /ws HTTP/1.1\r\nHost: 192.168.1.5:47822\r\n"
                b"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
            )
            r_android.feed_eof()
            ok_out = bytearray()

            class _OkWriter(_DummyWriter):
                def write(self, data: bytes) -> None:
                    ok_out.extend(data)

            res_android = await daemon.perform_rfc6455_server_handshake(r_android, _OkWriter())
            self.assertIsNotNone(res_android)
            self.assertTrue(bytes(ok_out).startswith(b"HTTP/1.1 101"))

        asyncio.run(_run())

    def test_daemon_ws_process_request_enforces_origin_rate_limit_and_cap(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = daemon.ensure_pairing_state(Path(tmp), wss_port=0)
            server = daemon.JarvisPcDaemonServer(
                config=cfg,
                workspace_root=Path(tmp),
                dry_run_os_effects=True,
                install_os_hooks=False,
                enable_udp_discovery=False,
                enable_mdns=False,
            )

            class _FakeConn:
                def __init__(self, ip: str) -> None:
                    self.remote_address = (ip, 51234)

            class _FakeReq:
                def __init__(self, headers: dict[str, str]) -> None:
                    self.headers = headers

            async def _run() -> None:
                # Native Android (no Origin) allowed
                self.assertIsNone(await server._ws_process_request(_FakeConn("192.168.1.10"), _FakeReq({})))
                # Trusted local origin allowed
                self.assertIsNone(
                    await server._ws_process_request(
                        _FakeConn("127.0.0.1"),
                        _FakeReq({"Origin": "http://localhost:5173"}),
                    )
                )
                # Evil origin rejected 403
                bad = await server._ws_process_request(
                    _FakeConn("127.0.0.1"),
                    _FakeReq({"Origin": "http://localhost.evil.com"}),
                )
                self.assertIsNotNone(bad)
                self.assertEqual(bad.status_code, 403)
                # Rate-limited IP rejected 429
                for _ in range(10):
                    server._auth_rate_limiter.record_failure("10.0.0.99")
                locked = await server._ws_process_request(_FakeConn("10.0.0.99"), _FakeReq({}))
                self.assertIsNotNone(locked)
                self.assertEqual(locked.status_code, 429)
                # Max concurrent clients cap rejected 503
                server._max_ws_clients = 1
                server._active_clients.add(object())
                busy = await server._ws_process_request(_FakeConn("192.168.1.11"), _FakeReq({}))
                self.assertIsNotNone(busy)
                self.assertEqual(busy.status_code, 503)

            asyncio.run(_run())


class Wave4ASecretRedactionTests(unittest.TestCase):
    def test_redacts_all_secret_types_and_preserves_normal_diagnostics(self) -> None:
        sample = (
            "status=ok port=47822 capabilitiesCount=113 "
            "AIzaSySuperSecretKey1234567890 "
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abcdef "
            "x-goog-api-key: myHeaderSecret999 "
            "x-bridge-token=bridgeTok888 "
            "https://example.com/ws?key=QueryKey777&token=QueryTok666 "
            "pairingKey=PairSecret555 clientMac=deadbeef0123 "
            "sk-1234567890abcdef1234 ghp_1234567890abcdefghij1234 "
            "ya29.a0AfH6SMBx1234567890 "
            "-----BEGIN PRIVATE KEY-----\nMIIEvAIBADANBgkqhkiG\n-----END PRIVATE KEY-----"
        )
        redacted = bs.redact_secrets(sample)
        self.assertEqual(pc_diagnostics.redact_secrets(sample), redacted)
        for leak in (
            "AIzaSySuperSecretKey1234567890",
            "eyJhbGciOiJIUzI1NiJ9.abcdef",
            "myHeaderSecret999",
            "bridgeTok888",
            "QueryKey777",
            "QueryTok666",
            "PairSecret555",
            "deadbeef0123",
            "sk-1234567890abcdef1234",
            "ghp_1234567890abcdefghij1234",
            "ya29.a0AfH6SMBx1234567890",
            "MIIEvAIBADANBgkqhkiG",
        ):
            self.assertNotIn(leak, redacted)
        self.assertIn("status=ok", redacted)
        self.assertIn("port=47822", redacted)
        self.assertIn("capabilitiesCount=113", redacted)

    def test_log_filter_scrubs_formatted_args(self) -> None:
        record = logging.LogRecord(
            name="jarvis.test",
            level=logging.WARNING,
            pathname=__file__,
            lineno=1,
            msg="Connect failed token=%s key=%s",
            args=("super_secret_tok", "AIzaSySecretKey1234567890"),
            exc_info=None,
        )
        flt = bs.SecretRedactingLogFilter()
        self.assertTrue(flt.filter(record))
        rendered = record.getMessage()
        self.assertNotIn("super_secret_tok", rendered)
        self.assertNotIn("AIzaSySecretKey1234567890", rendered)
        self.assertIn("REDACTED", rendered)


class Wave4APathAndArchiveSecurityTests(unittest.TestCase):
    def test_os_independent_lexical_and_symlink_path_validation(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "workspace"
            root.mkdir()
            outside = Path(tmp) / "outside_secret.txt"
            outside.write_text("secret", encoding="utf-8")

            blocked_paths = [
                "../outside_secret.txt",
                "sub/../../outside_secret.txt",
                "..\\..\\etc\\passwd",
                "C:\\Windows\\System32\\cmd.exe",
                "C:secret.txt",
                "d:notes.txt",
                "\\\\attacker\\share\\payload.exe",
                "//attacker/share/payload.exe",
                "\\\\?\\C:\\Windows\\System32\\cmd.exe",
                "\\\\.\\PhysicalDrive0",
                "notes.txt:hidden.exe",
                "docs/file.txt:Zone.Identifier",
                "CON",
                "NUL.txt",
                "COM1 ",
                "aux.",
                "LPT9 .tar.gz",
                "bad\x00file.txt",
                ".env",
                "configs/.env.local",
                "/etc/shadow",
            ]
            for bad in blocked_paths:
                with self.subTest(bad_path=bad):
                    with self.assertRaises(PermissionError):
                        bs.validate_safe_path(bad, allowed_root=root, allow_absolute=False)

            # Symlink escape outside root blocked
            link_path = root / "evil_link.txt"
            try:
                link_path.symlink_to(outside)
            except (OSError, NotImplementedError):
                pass
            else:
                with self.assertRaises(PermissionError):
                    bs.validate_safe_path("evil_link.txt", allowed_root=root, allow_absolute=False)

            # Valid nested files allowed (and "sample.txt" must NOT be falsely rejected by "sam")
            ok_path = bs.validate_safe_path("docs/sample.txt", allowed_root=root, allow_absolute=False)
            self.assertEqual(ok_path, (root / "docs" / "sample.txt").resolve(strict=False))

    def test_archive_zip_slip_cve_2026_3087_and_tar_cve_2025_4517(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            extract_root = Path(tmp) / "extract"
            extract_root.mkdir()

            # Safe member passes
            safe_zip_info = zipfile.ZipInfo("nested/hello.txt")
            target = bs.validate_zip_member(safe_zip_info, extract_root)
            self.assertTrue(target.is_relative_to(extract_root.resolve(strict=False)))

            # Malicious zip members blocked
            for bad_name in (
                "../evil.txt",
                "C:\\evil.txt",
                "D:/evil.txt",
                "/etc/passwd",
                "\\windows\\system32\\evil.dll",
                "notes.txt:stream.exe",
                "NUL.txt",
                "\\\\server\\share\\x",
            ):
                with self.subTest(zip_member=bad_name):
                    with self.assertRaises(PermissionError):
                        bs.validate_zip_member(zipfile.ZipInfo(bad_name), extract_root)

            # Embedded POSIX symlink inside ZIP blocked
            sym_zip = zipfile.ZipInfo("evil_link")
            sym_zip.external_attr = (0o120777 << 16)
            with self.assertRaises(PermissionError):
                bs.validate_zip_member(sym_zip, extract_root)

            # End-to-end handler blocks malicious zip before extracting any file
            zip_path = Path(tmp) / "malicious.zip"
            with zipfile.ZipFile(zip_path, "w") as zf:
                zf.writestr("good.txt", "hello")
                zf.writestr("C:\\Windows\\evil.txt", "boom")
            ctx = ExecutionContext(workspace_root=Path(tmp), dry_run_os_effects=True)
            with self.assertRaises(PermissionError):
                filesystem_archive.handle_fs_unzip_archive(ctx, {"archive": str(zip_path), "destination": "extract"})
            self.assertFalse((extract_root / "good.txt").exists())

            # TAR CVE-2025-4517: symlink, hardlink, char/block device, FIFO blocked
            reg = tarfile.TarInfo("dir/report.txt")
            self.assertTrue(bs.validate_tar_member(reg, extract_root).is_relative_to(extract_root.resolve(strict=False)))

            for kind, name in (
                (tarfile.SYMTYPE, "link_sym"),
                (tarfile.LNKTYPE, "link_hard"),
                (tarfile.CHRTYPE, "dev_chr"),
                (tarfile.BLKTYPE, "dev_blk"),
                (tarfile.FIFOTYPE, "named_pipe"),
            ):
                info = tarfile.TarInfo(name)
                info.type = kind
                info.linkname = "/etc/passwd"
                with self.subTest(tar_type=name):
                    with self.assertRaises(PermissionError):
                        bs.validate_tar_member(info, extract_root)


class Wave4ASubprocessSafetyTests(unittest.TestCase):
    def test_validates_argv_and_cross_platform_flags(self) -> None:
        with self.assertRaises(ValueError):
            bs.run_subprocess_safe("echo hi")  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            bs.run_subprocess_safe([])
        with self.assertRaises(ValueError):
            bs.run_subprocess_safe(["echo", "bad\x00arg"])
        with self.assertRaises(PermissionError):
            bs.run_subprocess_safe(["powershell.exe", "-c", "whoami"], allowed_executables=frozenset({"git"}))

        self.assertIsInstance(bs.windows_no_window_flags(), int)
        gui_kw = bs.detached_gui_popen_kwargs()
        self.assertIs(gui_kw["stdin"], subprocess.DEVNULL)
        self.assertIs(gui_kw["stdout"], subprocess.DEVNULL)
        self.assertIs(gui_kw["stderr"], subprocess.DEVNULL)
        self.assertTrue(gui_kw["close_fds"])
        self.assertFalse(gui_kw["shell"])
        self.assertNotIn("creationflags", gui_kw)

    def test_timeout_triggers_tree_kill_and_non_hanging_pipe_teardown(self) -> None:
        events: list[str] = []

        class _FakeStream:
            def __init__(self, name: str) -> None:
                self.name = name

            def close(self) -> None:
                events.append(f"close:{self.name}")

        class _HangingProc:
            pid = 424242
            returncode = None

            def __init__(self) -> None:
                self.stdin = _FakeStream("stdin")
                self.stdout = _FakeStream("stdout")
                self.stderr = _FakeStream("stderr")
                self.comm_calls = 0

            def communicate(self, input=None, timeout=None):
                self.comm_calls += 1
                events.append(f"communicate:{self.comm_calls}")
                raise subprocess.TimeoutExpired(cmd=["hang"], timeout=timeout or 0.1)

            def wait(self, timeout=None):
                events.append("wait")
                return -9

        seen_kwargs: dict = {}

        def _fake_popen(argv, **kwargs):
            seen_kwargs.update(kwargs)
            return _HangingProc()

        rc, out, err = bs.run_subprocess_safe(
            ["python3", "-c", "pass"],
            timeout_sec=0.1,
            popen_factory=_fake_popen,
            kill_tree_cb=lambda p: events.append(f"kill_tree:{p.pid}"),
            post_kill_comm_timeout_sec=0.1,
            post_kill_wait_timeout_sec=0.1,
        )
        self.assertFalse(seen_kwargs.get("shell"))
        self.assertEqual(rc, -1)
        self.assertIn("timed out", err.lower())
        self.assertEqual(out, "")
        self.assertIn("kill_tree:424242", events)
        self.assertIn("close:stdout", events)
        self.assertIn("close:stderr", events)
        self.assertIn("wait", events)


class Wave4AAsyncioAndAtomicPersistenceTests(unittest.TestCase):
    def test_win10054_handler_silences_only_expected_proactor_reset(self) -> None:
        forwarded: list[dict] = []

        async def _run() -> None:
            loop = asyncio.get_running_loop()
            loop.set_exception_handler(lambda _l, ctx: forwarded.append(ctx))
            handler = bs.install_win10054_exception_handler(loop)

            expected = ConnectionResetError("peer reset")
            expected.winerror = 10054  # type: ignore[attr-defined]
            handler(
                loop,
                {
                    "exception": expected,
                    "message": "Exception in callback _ProactorBasePipeTransport._call_connection_lost()",
                },
            )
            self.assertEqual(len(forwarded), 0)

            other_code = ConnectionResetError("other reset")
            other_code.winerror = 10053  # type: ignore[attr-defined]
            handler(
                loop,
                {
                    "exception": other_code,
                    "message": "Exception in callback _ProactorBasePipeTransport._call_connection_lost()",
                },
            )
            self.assertEqual(len(forwarded), 1)

            handler(loop, {"exception": RuntimeError("real bug"), "message": "task failed"})
            self.assertEqual(len(forwarded), 2)

        asyncio.run(_run())

    def test_safe_shutdown_signals_windows_main_and_worker_threads(self) -> None:
        class _FakeWindowsLoop:
            def __init__(self) -> None:
                self.scheduled: list = []

            def add_signal_handler(self, sig, cb):
                raise NotImplementedError("ProactorEventLoop does not support add_signal_handler")

            def is_closed(self) -> bool:
                return False

            def call_soon_threadsafe(self, cb):
                self.scheduled.append(cb)

        async def _run() -> None:
            # 1. Main thread fallback uses signal.signal and notifies via call_soon_threadsafe
            loop_main = _FakeWindowsLoop()
            ev_main = asyncio.Event()
            captured_handlers: dict[int, object] = {}

            with patch.object(bs.signal, "signal", side_effect=lambda s, h: captured_handlers.__setitem__(s, h)):
                registered = bs.install_safe_shutdown_signals(
                    loop_main,  # type: ignore[arg-type]
                    ev_main,
                    signals_to_bind=(signal.SIGINT, signal.SIGTERM),
                    is_main_thread=True,
                )
            self.assertEqual(registered, [signal.SIGINT, signal.SIGTERM])
            self.assertFalse(ev_main.is_set())
            # Triggering fallback must NOT mutate ev_main directly; it must schedule via call_soon_threadsafe
            cb = captured_handlers[signal.SIGINT]
            cb(signal.SIGINT, None)  # type: ignore[operator]
            self.assertFalse(ev_main.is_set())
            self.assertEqual(len(loop_main.scheduled), 1)
            loop_main.scheduled[0]()
            self.assertTrue(ev_main.is_set())

            # 2. Worker thread skips signal.signal cleanly (never raises ValueError)
            loop_worker = _FakeWindowsLoop()
            ev_worker = asyncio.Event()
            with patch.object(bs.signal, "signal", side_effect=ValueError("must be in main thread")) as mock_sig:
                registered_w = bs.install_safe_shutdown_signals(
                    loop_worker,  # type: ignore[arg-type]
                    ev_worker,
                    signals_to_bind=(signal.SIGINT, signal.SIGTERM),
                    is_main_thread=False,
                )
            self.assertEqual(registered_w, [])
            mock_sig.assert_not_called()

        asyncio.run(_run())

    def test_atomic_write_json_retries_on_winerror5_and_cleans_tmp_on_failure(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "state.json"
            bs.atomic_write_json(target, {"version": 1})

            # Transient PermissionError (e.g. WinError 5 / Defender lock) succeeds on 3rd attempt
            attempts = {"n": 0}
            sleeps: list[float] = []

            def _flaky_replace(src: str, dst: str) -> None:
                attempts["n"] += 1
                if attempts["n"] < 3:
                    raise PermissionError(5, "Access is denied")
                os.replace(src, dst)

            bs.atomic_write_json(
                target,
                {"version": 2, "ok": True},
                max_retries=5,
                retry_delay_sec=0.01,
                sleep_fn=sleeps.append,
                replace_fn=_flaky_replace,
            )
            self.assertEqual(attempts["n"], 3)
            self.assertEqual(len(sleeps), 2)
            self.assertIn('"version": 2', target.read_text(encoding="utf-8"))
            self.assertEqual(list(Path(tmp).glob("*.tmp")), [])

            # Exhausted PermissionError preserves previous valid file & removes orphan .tmp
            def _always_locked(src: str, dst: str) -> None:
                raise PermissionError(32, "Sharing violation")

            with self.assertRaises(PermissionError):
                bs.atomic_write_json(
                    target,
                    {"version": 999},
                    max_retries=3,
                    retry_delay_sec=0.01,
                    sleep_fn=lambda _s: None,
                    replace_fn=_always_locked,
                )
            self.assertIn('"version": 2', target.read_text(encoding="utf-8"))
            self.assertEqual(list(Path(tmp).glob("*.tmp")), [])


class Wave4ACompanionBridgeAndParityTests(unittest.TestCase):
    def test_113_pc_capabilities_preserved(self) -> None:
        self.assertEqual(len(CAPABILITY_SPECS), 113)

    def test_companion_os_bridge_hardened_contracts(self) -> None:
        bridge = _load_companion_module("jarvis_os_bridge_wave4a_test", "jarvis_os_bridge.py")

        # 1. shell=True eliminated from run_custom_script; control operators & non-allowlisted commands blocked
        src = (COMPANION_DIR / "jarvis_os_bridge.py").read_text(encoding="utf-8")
        self.assertNotIn("shell=True", src)
        with self.assertRaises(PermissionError):
            bridge.dispatch_bridge_action("run_custom_script", {"command": "echo hi; rm -rf /"})
        with self.assertRaises(PermissionError):
            bridge.dispatch_bridge_action("run_custom_script", {"command": "bash -c id"})

        # 2. resolve_user_path blocks traversal, UNC, ADS, reserved names, and sensitive OS paths
        for bad in (
            "Desktop/../../etc/passwd",
            "C:\\Windows\\System32\\cmd.exe",
            "\\\\server\\share\\x",
            "notes.txt:hidden.exe",
            "NUL.txt",
        ):
            with self.subTest(bridge_path=bad):
                with self.assertRaises(PermissionError):
                    bridge.resolve_user_path(bad)
        self.assertEqual(bridge.resolve_user_path("Desktop"), Path.home().resolve(strict=False) / "Desktop")

        # 3. _redact_inspect_secrets delegates to shared redactor
        self.assertNotIn("AIzaSyBridgeSecret1234567890", bridge._redact_inspect_secrets("key=AIzaSyBridgeSecret1234567890"))

        # 4. Companion JarvisBridgeHandler CORS never emits wildcard '*' or reflects untrusted Origin
        headers_sent: list[tuple[str, str]] = []

        class _FakeHandler:
            headers = {"Origin": "https://evil.example"}

            def send_header(self, k: str, v: str) -> None:
                headers_sent.append((k, v))

        bridge.JarvisBridgeHandler._send_cors(_FakeHandler())
        self.assertFalse(any(k.lower() == "access-control-allow-origin" for k, _ in headers_sent))
        self.assertFalse(bridge.JarvisBridgeHandler._check_origin(_FakeHandler()))

        class _NativeAndroidHandler:
            headers = {}

        self.assertTrue(bridge.JarvisBridgeHandler._check_origin(_NativeAndroidHandler()))

    def test_companion_pc_daemon_path_and_origin_hardening(self) -> None:
        comp_daemon = _load_companion_module("jarvis_pc_daemon_wave4a_test", "jarvis_pc_daemon.py")
        for bad in ("C:\\Windows\\System32\\cmd.exe", "\\\\evil\\share\\a", "file.txt:ads", "CON.txt", "C:rel"):
            with self.subTest(companion_path=bad):
                self.assertIsNone(comp_daemon._resolve_confined_path(bad))
        self.assertIsNotNone(comp_daemon._resolve_confined_path("jarvis_safe_note.txt"))


if __name__ == "__main__":
    unittest.main()
