"""
JARVIS V7.5 ("Sky-Mode") Wave 1 + True 2-Way Single-Timeline Continuity E2E Suite.

Runs cleanly under BOTH `python3 -m unittest` (zero external pip dependencies) AND `pytest`
on Windows CI (`pc_daemon_windows_ci.yml`), verifying all 5 Mandatory Acceptance Gates:
- Gate 1: COM-Safe Windows UIA Worker (STA tid lock, CoInit/CoUninit, RPC_E_CHANGED_MODE,
          1.8s watchdog + generation recovery, 0 thread leaks, 3,000 -> <=180 tree pruning,
          native semantic patterns first, UIPI ELEVATED_WINDOW_BLOCKED).
- Gate 2: DPI-V2 + Multi-Monitor Coordinate Normalization (100/125/150/200%, negative-X/Y,
          ERROR_ACCESS_DENIED benign no-op).
- Gate 3: 4-Layer Privacy Firewall & RAM-Only Zero-Disk Buffer + Zero-Hardcode Dynamic
          5-Lane Python Gemini Model Resolver + Codebase AST/Regex Gates.
- Gate 4: True 2-Way Single-Timeline Android <-> PC Continuity (canonical Android keys,
          bond_stage/bond_score/self_corrections, empty-boot guard, 6h hurt decay, turn_id
          dedup, outbound outbox + reconnect flush, anti-loop guard, WinError 32 retry,
          respectful Dost + Aap/Apni persona lock).
- Gate 5: Live `JarvisPcDaemonServer` TLS 1.3 WSS + `context_sensor.py` wiring + all 15
          exact runtime heartbeat counters + prompt hydration + mirror parity & installer lock.
"""

from __future__ import annotations

import ast
import asyncio
import base64
import gc
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import ssl
import struct
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock

PC_DAEMON_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = PC_DAEMON_DIR.parent
ANDROID_ASSET_MIRROR = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "pc_daemon"

if str(PC_DAEMON_DIR) not in sys.path:
    sys.path.insert(0, str(PC_DAEMON_DIR))

import context_sensor
import jarvis_pc_daemon as daemon
from handlers import CAPABILITY_SPECS
from sky import (
    CONTINUITY_BAN_REGEX,
    ElevatedWindowError,
    IntegrityStatus,
    LANE_FAST,
    LANE_LIVE_AFFECTIVE,
    LANE_PLANNING,
    LANE_TRANSFORM,
    LANE_VISION,
    MonitorBounds,
    PcContinuityEngine,
    PcGeminiModelResolver,
    PcModelOfflineError,
    PcPrivacyFirewall,
    Rect,
    SecureRamBuffer,
    SemanticActionResult,
    UiaNode,
    UiaWorkerThread,
    WindowsUiaEngine,
    normalize_rect_physical,
)


# ==============================================================================
# Deterministic In-Memory Fake OS / COM / Transport Adapters
# ==============================================================================

class _FakeUiaBackend:
    def __init__(self, tree: UiaNode, title: str = "Code - main.py", proc: str = "Code.exe", bounds: Optional[Rect] = None) -> None:
        self.tree = tree
        self.title = title
        self.proc = proc
        self.bounds = bounds or Rect(0, 0, 1920, 1080)
        self.tids: list[int] = []
        self.invocations: list[tuple[int, int, str, Optional[str]]] = []
        self.hang_seconds: float = 0.0

    def get_foreground_hwnd(self) -> int:
        self.tids.append(threading.get_ident())
        if self.hang_seconds > 0:
            time.sleep(self.hang_seconds)
        return 1001

    def get_window_metadata(self, hwnd: int) -> tuple[str, str, Rect]:
        return self.title, self.proc, self.bounds

    def walk_tree(self, hwnd: int, max_depth: int = 10) -> UiaNode:
        self.tids.append(threading.get_ident())
        if self.hang_seconds > 0:
            time.sleep(self.hang_seconds)
        return self.tree

    def invoke_semantic_pattern(
        self,
        hwnd: int,
        node_id: int,
        pattern: str,
        value: Optional[str] = None,
        scroll_amount: int = 0,
    ) -> SemanticActionResult:
        self.tids.append(threading.get_ident())
        self.invocations.append((hwnd, node_id, pattern, value))
        return SemanticActionResult(
            ok=True,
            pattern_used=pattern,
            fallback_needed=False,
            message=f"Executed {pattern} on {node_id}",
        )


class _FakeIntegrityBackend:
    def __init__(self, is_elevated: bool = False, proc_name: str = "Code.exe") -> None:
        self.is_elevated = is_elevated
        self.proc_name = proc_name

    def get_window_integrity(self, hwnd: int) -> IntegrityStatus:
        return IntegrityStatus(
            hwnd=hwnd,
            process_id=9001,
            process_name=self.proc_name,
            integrity_level="high" if self.is_elevated else "medium",
            is_elevated=self.is_elevated,
        )


class _FakeDpiBackend:
    def __init__(self, monitors: list[MonitorBounds], fail_access_denied: bool = False) -> None:
        self.monitors = monitors
        self.fail_access_denied = fail_access_denied

    def set_per_monitor_v2_aware(self) -> tuple[bool, str]:
        if self.fail_access_denied:
            return False, "ERROR_ACCESS_DENIED_NOOP"
        return True, "PER_MONITOR_V2_OK"

    def get_monitors(self) -> list[MonitorBounds]:
        return list(self.monitors)

    def get_window_scale_factor(self, hwnd: int) -> float:
        return self.monitors[0].scale_x if self.monitors else 1.0


class _FakeSyntheticModelsTransport:
    """Zero real model IDs — strictly synthetic `models/synth-*` fixtures."""

    def __init__(self, offline: bool = False) -> None:
        self.offline = offline
        self.calls: list[str] = []

    def fetch_models(self, api_key: str, api_version: str) -> list[dict]:
        self.calls.append(api_version)
        if self.offline:
            raise PcModelOfflineError("Network disconnected", reason="OFFLINE_UNREACHABLE")

        v1alpha_only = [
            {
                "name": "models/synth-3.0-flash-native-audio-live",
                "displayName": "Synth Live Affective",
                "supportedGenerationMethods": ["bidiGenerateContent", "generateContent"],
            },
        ]
        v1beta_models = [
            {
                "name": "models/synth-3.0-pro-thinking",
                "displayName": "Synth Pro Planner",
                "supportedGenerationMethods": ["generateContent"],
            },
            {
                "name": "models/synth-3.0-flash-vision",
                "displayName": "Synth Vision Fast",
                "supportedGenerationMethods": ["generateContent"],
            },
            {
                "name": "models/synth-2.5-flash-lite",
                "displayName": "Synth Fast Lite",
                "supportedGenerationMethods": ["generateContent"],
            },
            {
                "name": "models/synth-embedding-001",
                "displayName": "Non-Chat Embedding",
                "supportedGenerationMethods": ["embedContent"],
            },
        ]
        return v1alpha_only + v1beta_models if api_version == "v1alpha" else v1beta_models


class _StdlibPinnedWssClient:
    """Stdlib-only pinned TLS 1.3 RFC-6455 client supporting unsolicited pushes for E2E verification."""

    def __init__(self, host: str, port: int, expected_spki_pin: str) -> None:
        self.host = host
        self.port = port
        self.expected_spki_pin = expected_spki_pin
        self.reader: asyncio.StreamReader | None = None
        self.writer: asyncio.StreamWriter | None = None

    async def connect(self) -> None:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        if hasattr(ssl, "TLSVersion"):
            ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        self.reader, self.writer = await asyncio.open_connection(self.host, self.port, ssl=ctx)
        ssl_obj = self.writer.get_extra_info("ssl_object")
        cert_der = ssl_obj.getpeercert(binary_form=True)
        # Verify server certificate SHA-256 SPKI pin locally using openssl or simple cert match
        proc = await asyncio.create_subprocess_exec(
            "openssl", "x509", "-inform", "DER", "-pubkey", "-noout",
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        pub_pem, _ = await proc.communicate(cert_der)
        proc2 = await asyncio.create_subprocess_exec(
            "openssl", "pkey", "-pubin", "-outform", "DER",
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        spki_der, _ = await proc2.communicate(pub_pem)
        actual_pin = "sha256/" + base64.b64encode(hashlib.sha256(spki_der).digest()).decode("ascii")
        if actual_pin != self.expected_spki_pin:
            raise ssl.SSLError("SPKI pin mismatch")

        ws_key = base64.b64encode(secrets.token_bytes(16)).decode("ascii")
        req = (
            f"GET /ws HTTP/1.1\r\n"
            f"Host: {self.host}:{self.port}\r\n"
            f"Upgrade: websocket\r\n"
            f"Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {ws_key}\r\n"
            f"Sec-WebSocket-Version: 13\r\n\r\n"
        ).encode("ascii")
        assert self.writer is not None and self.reader is not None
        self.writer.write(req)
        await self.writer.drain()
        hdr = await asyncio.wait_for(self.reader.readuntil(b"\r\n\r\n"), timeout=5.0)
        if b"101 Switching Protocols" not in hdr:
            raise ConnectionError("WebSocket upgrade failed")

    async def send_json(self, obj: dict) -> None:
        assert self.writer is not None
        data = json.dumps(obj, separators=(",", ":")).encode("utf-8")
        mask = secrets.token_bytes(4)
        n = len(data)
        if n < 126:
            header = struct.pack("!BB", 0x81, 0x80 | n)
        elif n < 65536:
            header = struct.pack("!BBH", 0x81, 0x80 | 126, n)
        else:
            header = struct.pack("!BBQ", 0x81, 0x80 | 127, n)
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
        self.writer.write(header + mask + masked)
        await self.writer.drain()

    async def recv_json(self, timeout: float = 3.0) -> dict | None:
        assert self.reader is not None
        try:
            hdr = await asyncio.wait_for(self.reader.readexactly(2), timeout=timeout)
        except Exception:
            return None
        b0, b1 = hdr[0], hdr[1]
        opcode = b0 & 0x0F
        if opcode == 0x8:
            return None
        length = b1 & 0x7F
        if length == 126:
            length = struct.unpack("!H", await self.reader.readexactly(2))[0]
        elif length == 127:
            length = struct.unpack("!Q", await self.reader.readexactly(8))[0]
        payload = await self.reader.readexactly(length)
        return json.loads(payload.decode("utf-8"))

    async def authenticate(self, device_id: str, token: str, supports_push: bool = True) -> dict:
        client_nonce = secrets.token_hex(16)
        await self.send_json({
            "type": "auth_hello",
            "deviceId": device_id,
            "clientNonce": client_nonce,
            "ts": int(time.time()),
            "supportsOneSoulPush": supports_push,
        })
        ch = await self.recv_json()
        assert ch is not None and ch["type"] == "auth_challenge"
        ts = int(time.time())
        mac = daemon.compute_handshake_mac(token, "client", device_id, client_nonce, ch["serverNonce"], ts)
        await self.send_json({
            "type": "auth_response",
            "deviceId": device_id,
            "clientNonce": client_nonce,
            "serverNonce": ch["serverNonce"],
            "ts": ts,
            "clientMac": mac,
        })
        ok_msg = await self.recv_json()
        assert ok_msg is not None and ok_msg["type"] == "auth_ok"
        return ok_msg

    async def send_signed_envelope(self, token: str, device_id: str, msg_type: str, payload_dict: dict) -> dict | None:
        req_id = f"sky_{secrets.token_hex(6)}"
        ts = int(time.time())
        payload_str = json.dumps(payload_dict, separators=(",", ":"))
        mac = daemon.sign_envelope_payload(token, req_id, ts, payload_str)
        await self.send_json({
            "type": msg_type,
            "requestId": req_id,
            "deviceId": device_id,
            "ts": ts,
            "payload": payload_str,
            "hmac": mac,
        })
        return await self.recv_json()

    async def close(self) -> None:
        if self.writer is not None:
            try:
                self.writer.close()
                await self.writer.wait_closed()
            except Exception:
                pass


# ==============================================================================
# Full 5-Gate E2E Test Suite
# ==============================================================================

class TestJarvisV75SkyWave1AndContinuity(unittest.TestCase):

    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="jarvis_v75_sky_")
        self.tmp_dir = Path(self._tmp.name)

    def tearDown(self) -> None:
        daemon.close_daemon_log_handlers()
        gc.collect()
        try:
            self._tmp.cleanup()
        except Exception:
            shutil.rmtree(self.tmp_dir, ignore_errors=True)

    # ------------------------------------------------------------------
    # GATE 1: COM Thread Safety + 3,000-Node UIA Pruning + Semantic + UIPI
    # ------------------------------------------------------------------
    def test_gate1_com_worker_lifecycle_watchdog_3000_node_prune_semantic_and_uipi(self) -> None:
        # 1a. Verify CoInit/CoUninit refcount discipline & RPC_E_CHANGED_MODE (-2147417850) handling
        com_events: list[str] = []
        worker_normal = UiaWorkerThread(
            com_init_fn=lambda: (com_events.append("init_s_ok") or (True, 0)),
            com_uninit_fn=lambda: com_events.append("uninit"),
        )
        worker_normal.start()
        tids = [worker_normal.submit(lambda: threading.get_ident()) for _ in range(5)]
        self.assertEqual(len(set(tids)), 1, "All healthy UIA calls must run on single STA worker TID")
        worker_normal.stop()
        self.assertFalse(worker_normal.is_alive())
        self.assertEqual(com_events, ["init_s_ok", "uninit"])

        changed_events: list[str] = []
        worker_changed = UiaWorkerThread(
            com_init_fn=lambda: (changed_events.append("init_changed_mode") or (False, -2147417850)),
            com_uninit_fn=lambda: changed_events.append("MUST_NOT_UNINIT"),
        )
        worker_changed.start()
        self.assertEqual(worker_changed.submit(lambda: 42), 42)
        worker_changed.stop()
        self.assertEqual(changed_events, ["init_changed_mode"], "RPC_E_CHANGED_MODE must NEVER call CoUninitialize")

        # 1b. Build 3,005-node synthetic UIA tree (>3,000 nodes) + password field + focused edit
        children: list[UiaNode] = []
        for i in range(3005):
            if i == 0:
                children.append(
                    UiaNode(
                        node_id=i + 1,
                        control_type="Edit",
                        name="OTP Password Box",
                        rect=Rect(20, 20, 220, 36),
                        automation_id="pwd_input",
                        is_password=True,
                        patterns=("ValuePattern",),
                    )
                )
            elif i == 1:
                children.append(
                    UiaNode(
                        node_id=i + 1,
                        control_type="Button",
                        name="Send Report",
                        rect=Rect(40, 80, 140, 40),
                        patterns=("InvokePattern",),
                    )
                )
            elif i == 2:
                children.append(
                    UiaNode(
                        node_id=i + 1,
                        control_type="Edit",
                        name="Focused Notes",
                        rect=Rect(40, 140, 400, 100),
                        is_focused=True,
                        patterns=("ValuePattern", "TextPattern"),
                    )
                )
            elif i % 3 == 0:
                # Invisible or offscreen or non-interactive container -> pruned out cleanly
                children.append(
                    UiaNode(
                        node_id=i + 1,
                        control_type="Pane",
                        name=f"Container_{i}",
                        rect=Rect(10, 10, 200, 200),
                    )
                )
            else:
                children.append(
                    UiaNode(
                        node_id=i + 1,
                        control_type="Button",
                        name=f"Action_{i}",
                        rect=Rect(50 + (i % 10) * 100, 200, 80, 30),
                        patterns=("InvokePattern",),
                    )
                )

        huge_root = UiaNode(
            node_id=0,
            control_type="Window",
            name="Studio",
            rect=Rect(0, 0, 1920, 1080),
            children=tuple(children),
        )
        backend = _FakeUiaBackend(huge_root)
        dpi_backend = _FakeDpiBackend([MonitorBounds("MAIN", Rect(0, 0, 1920, 1080), 96, 96, True)])
        engine = WindowsUiaEngine(
            uia_backend=backend,
            integrity_backend=_FakeIntegrityBackend(is_elevated=False),
            dpi_backend=dpi_backend,
            call_timeout_sec=0.25,
        )
        self.assertEqual(WindowsUiaEngine().call_timeout_sec, 1.8)

        snap = engine.inspect_window()
        self.assertTrue(snap.ok)
        self.assertGreater(snap.total_raw_nodes, 3000)
        self.assertLessEqual(len(snap.nodes), 180)
        self.assertEqual(snap.nodes[0].name, "[REDACTED_SECRET]")
        self.assertTrue(snap.nodes[0].is_password)
        compact = snap.to_compact_map()
        self.assertIn('[2] Button "Send Report" (40,80,140,40)', compact)

        # 1c. Native semantic patterns first vs fallback + password block
        btn_res = engine.execute_semantic_action(1001, snap.nodes[1], desired_action="invoke")
        self.assertTrue(btn_res.ok)
        self.assertEqual(btn_res.pattern_used, "InvokePattern")
        self.assertFalse(btn_res.fallback_needed)

        no_pattern_node = UiaNode(node_id=99, control_type="Button", name="CustomCanvas", rect=Rect(10, 10, 50, 50), patterns=())
        fb_res = engine.execute_semantic_action(1001, no_pattern_node, desired_action="invoke")
        self.assertFalse(fb_res.ok)
        self.assertTrue(fb_res.fallback_needed)
        self.assertEqual(fb_res.error, "NO_NATIVE_PATTERN")

        pwd_res = engine.execute_semantic_action(1001, snap.nodes[0], desired_action="set_value", value="123456")
        self.assertFalse(pwd_res.ok)
        self.assertTrue(pwd_res.privacy_blocked)
        self.assertEqual(pwd_res.error, "SECRET_CONTROL_BLOCKED")

        # 1d. 1.8s Watchdog recovery on hung COM call -> raises TimeoutError & replaces worker generation
        backend.hang_seconds = 0.5
        prev_gen = engine.worker.generation
        with self.assertRaises(TimeoutError):
            engine.inspect_window()
        self.assertEqual(engine.worker.timeouts_recovered, 1)
        self.assertGreater(engine.worker.generation, prev_gen)
        backend.hang_seconds = 0.0
        recovered_snap = engine.inspect_window()
        self.assertTrue(recovered_snap.ok)

        # Wait briefly for hung sleeping fake call to finish before teardown stop()
        time.sleep(0.55)
        engine.stop()
        self.assertFalse(engine.worker.is_alive())

        # 1e. UIPI Elevated Window fast rejection
        elev_engine = WindowsUiaEngine(
            uia_backend=_FakeUiaBackend(huge_root),
            integrity_backend=_FakeIntegrityBackend(is_elevated=True, proc_name="Taskmgr.exe"),
            dpi_backend=dpi_backend,
        )
        elev_snap = elev_engine.inspect_window()
        self.assertFalse(elev_snap.ok)
        self.assertTrue(elev_snap.elevated_blocked)
        self.assertEqual(elev_snap.error, "ELEVATED_WINDOW_BLOCKED")
        elev_exec = elev_engine.execute_semantic_action(1001, snap.nodes[1], desired_action="invoke")
        self.assertFalse(elev_exec.ok)
        self.assertTrue(elev_exec.elevated_blocked)
        self.assertEqual(elev_exec.error, "ELEVATED_WINDOW_BLOCKED")
        elev_engine.stop()

    # ------------------------------------------------------------------
    # GATE 2: DPI-V2 & Multi-Monitor Normalization (100/125/150/200%, Negative-X/Y)
    # ------------------------------------------------------------------
    def test_gate2_dpi_v2_scaling_and_negative_monitor_coordinates(self) -> None:
        monitors = [
            MonitorBounds("LEFT_125", Rect(-1920, -1080, 1920, 1080), dpi_x=120, dpi_y=120),  # 125% negative-X & negative-Y
            MonitorBounds("MAIN_100", Rect(0, 0, 1920, 1080), dpi_x=96, dpi_y=96, is_primary=True),
            MonitorBounds("RIGHT_150", Rect(1920, 0, 2880, 1620), dpi_x=144, dpi_y=144),
            MonitorBounds("TOP_200", Rect(0, -2160, 3840, 2160), dpi_x=192, dpi_y=192),
        ]

        # Negative-X & negative-Y at 125% scaling
        r_125 = normalize_rect_physical(Rect(-1720, -980, 160, 80), monitors=monitors, raw_is_logical=True)
        self.assertEqual((r_125.x, r_125.y, r_125.width, r_125.height), (-1670, -955, 200, 100))

        # 100% scaling
        r_100 = normalize_rect_physical(Rect(100, 200, 300, 50), monitors=monitors, raw_is_logical=True)
        self.assertEqual((r_100.x, r_100.y, r_100.width, r_100.height), (100, 200, 300, 50))

        # 150% scaling on right monitor
        r_150 = normalize_rect_physical(Rect(2020, 100, 200, 60), monitors=monitors, raw_is_logical=True)
        self.assertEqual((r_150.x, r_150.y, r_150.width, r_150.height), (2070, 150, 300, 90))

        # 200% scaling on top negative-Y monitor
        r_200 = normalize_rect_physical(Rect(100, -2060, 150, 40), monitors=monitors, raw_is_logical=True)
        self.assertEqual((r_200.x, r_200.y, r_200.width, r_200.height), (200, -1960, 300, 80))

        # ERROR_ACCESS_DENIED during SetProcessDpiAwarenessContext is a benign non-fatal no-op
        dpi_denied = _FakeDpiBackend(monitors=monitors, fail_access_denied=True)
        eng = WindowsUiaEngine(dpi_backend=dpi_denied)
        ok, msg = eng.enable_per_monitor_dpi_v2()
        self.assertFalse(ok)
        self.assertEqual(msg, "ERROR_ACCESS_DENIED_NOOP")
        eng.stop()

    # ------------------------------------------------------------------
    # GATE 3: 4-Layer Privacy Firewall + Zero-Hardcode Dynamic Model Resolver + AST Scan
    # ------------------------------------------------------------------
    def test_gate3_privacy_firewall_ram_zeroing_dynamic_resolver_and_ast_gate(self) -> None:
        fw = PcPrivacyFirewall()

        # Layer 1 Context Hard-Blocks
        for proc, title, url, pwd, uac in [
            ("chrome.exe", "HDFC Bank NetBanking", "https://netbanking.hdfcbank.com", False, False),
            ("msedge.exe", "InPrivate Browsing", "", False, False),
            ("Code.exe", ".env - Jarvis", "", False, False),
            ("Code.exe", "id_rsa - Keys", "", False, False),
            ("Code.exe", "prod_cert.pem - Secrets", "", False, False),
            ("Bitwarden.exe", "Password Vault", "", False, False),
            ("consent.exe", "User Account Control", "", False, True),
            ("chrome.exe", "Sign in", "", True, False),
        ]:
            dec = fw.evaluate_context(proc, title, url, is_password_focused=pwd, is_uac_or_secure_desktop=uac)
            self.assertFalse(dec.allowed, f"Expected Layer 1 block for {(proc, title, url)}")

        # Layer 3 Deep Secret Scrubber (Hinglish + English OTPs, Cards, UPI PIN, API Keys)
        dirty = (
            "Aapka OTP 482913 hai, UPI PIN: 928410, Card 4532-0151-1283-0366, "
            "key AIzaSyTestFakeKeyValue1234567890ABCD and sk-proj-TestFakeSecretToken12345678"
        )
        scrubbed = fw.scrub_text(dirty).sanitized_text
        for secret_tok in ("482913", "928410", "4532-0151-1283-0366", "AIzaSyTestFakeKeyValue", "sk-proj-TestFakeSecretToken"):
            self.assertNotIn(secret_tok, scrubbed)

        # Layer 4 RAM-Only SecureRamBuffer: ZERO temp PNG/JPG files on disk + full 0x00 wipe
        tmp_before = set(os.listdir(tempfile.gettempdir()))
        raw_pixels = b"\x89PNG\r\n\x1a\nFAKE_SECRET_PIXELS_998877"
        dec_blk, ram_blk, meta_blk = fw.scrub_vision_frame(raw_pixels, window_title="NetBanking - OTP 445566")
        self.assertFalse(dec_blk.allowed)
        self.assertIsNone(ram_blk)
        self.assertTrue(meta_blk.get("privacyBlocked"))
        dec_ok, ram_buf, clean_meta = fw.scrub_vision_frame(
            raw_pixels,
            window_title="Code.exe - main.py",
            metadata={"ocr": "My OTP is 776655"},
        )
        self.assertTrue(dec_ok.allowed)
        self.assertIsNotNone(ram_buf)
        self.assertNotIn("776655", json.dumps(clean_meta))
        assert ram_buf is not None
        with ram_buf as buf:
            mv = buf.view()
            self.assertEqual(bytes(mv), raw_pixels)
        self.assertTrue(ram_buf.is_wiped)
        self.assertTrue(all(b == 0 for b in ram_buf.backing_bytearray), "Every RAM byte must be zeroed to 0x00")
        tmp_after = set(os.listdir(tempfile.gettempdir()))
        self.assertEqual(tmp_after - tmp_before, set(), "Zero temp files permitted on disk")

        # Dynamic Zero-Hardcode 5-Lane Model Resolver (synthetic models/synth-* only!)
        transport = _FakeSyntheticModelsTransport(offline=False)
        resolver = PcGeminiModelResolver(transport=transport, cache_ttl_sec=60.0)
        lanes = resolver.resolve_all_lanes(api_key="test_key_synth")
        self.assertEqual(set(lanes.keys()), {LANE_LIVE_AFFECTIVE, LANE_FAST, LANE_VISION, LANE_PLANNING, LANE_TRANSFORM})
        self.assertEqual(lanes[LANE_LIVE_AFFECTIVE][0].model_id, "models/synth-3.0-flash-native-audio-live")
        self.assertEqual(lanes[LANE_LIVE_AFFECTIVE][0].preferred_api_version, "v1alpha")
        self.assertEqual(lanes[LANE_PLANNING][0].model_id, "models/synth-3.0-pro-thinking")
        self.assertEqual(lanes[LANE_VISION][0].model_id, "models/synth-3.0-flash-vision")
        self.assertEqual(resolver.last_lanes_discovered, 5)

        # Manual override + cooldown demotion + TTL cache hit
        calls_before = len(transport.calls)
        resolver.resolve_lane(LANE_FAST, api_key="test_key_synth")
        self.assertEqual(len(transport.calls), calls_before, "TTL cache hit should skip HTTP ListModels")

        resolver.report_model_failure("models/synth-3.0-flash-vision", cooldown_sec=60.0)
        vision_after_cd = resolver.resolve_lane(LANE_VISION, api_key="test_key_synth")
        self.assertNotEqual(vision_after_cd[0].model_id, "models/synth-3.0-flash-vision")

        resolver.set_manual_override(LANE_FAST, "models/synth-3.0-pro-thinking")
        self.assertEqual(resolver.resolve_lane(LANE_FAST, api_key="test_key_synth")[0].model_id, "models/synth-3.0-pro-thinking")

        # Honest Offline Failure (NO canned fallback replies)
        offline_resolver = PcGeminiModelResolver(transport=_FakeSyntheticModelsTransport(offline=True))
        with self.assertRaises(PcModelOfflineError):
            offline_resolver.resolve_lane(LANE_FAST, api_key="test_key_synth")
        self.assertEqual(offline_resolver.offline_fallbacks, 1)

        # AST & Regex Codebase Gate across ALL pc_daemon/**/*.py (excluding tests/)
        forbidden_model_re = re.compile(r"gemini-\d", re.IGNORECASE)
        forbidden_sky_imports = {
            "uiautomation", "comtypes", "pywin32", "win32api", "win32gui", "win32con",
            "win32process", "win32security", "mss", "tkinter", "pycaw", "pynput",
        }
        for py_file in PC_DAEMON_DIR.rglob("*.py"):
            rel = py_file.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] == "tests" or "__pycache__" in rel.parts:
                continue
            src = py_file.read_text(encoding="utf-8")
            self.assertIsNone(forbidden_model_re.search(src), f"Hardcoded Gemini model ID in {rel}")
            self.assertNotIn("TODO", src, f"TODO found in {rel}")
            self.assertNotIn("NotImplementedError", src, f"NotImplementedError found in {rel}")
            tree = ast.parse(src, filename=str(py_file))
            for node in ast.walk(tree):
                if isinstance(node, ast.Call):
                    for kw in node.keywords:
                        if kw.arg == "shell" and isinstance(kw.value, ast.Constant) and kw.value.value is True:
                            self.fail(f"shell=True found in {rel}:{node.lineno}")
            if rel.parts[0] == "sky":
                for top_stmt in tree.body:
                    if isinstance(top_stmt, ast.Import):
                        for alias in top_stmt.names:
                            self.assertNotIn(alias.name.split(".")[0].lower(), forbidden_sky_imports, f"Eager import {alias.name} in {rel}")
                    elif isinstance(top_stmt, ast.ImportFrom) and top_stmt.module:
                        self.assertNotIn(top_stmt.module.split(".")[0].lower(), forbidden_sky_imports, f"Eager import {top_stmt.module} in {rel}")

    # ------------------------------------------------------------------
    # GATE 4: True 2-Way Single-Timeline Continuity Engine + Respect Lock
    # ------------------------------------------------------------------
    def test_gate4_two_way_continuity_decay_outbox_antiloop_winerror32_and_respect(self) -> None:
        state_file = self.tmp_dir / ".jarvis_one_soul_state.json"
        engine = PcContinuityEngine(state_path=state_file)

        # 4a. Empty-boot hydration from canonical Android LivingVaultsSoulBridge snapshot
        base_ms = 1_750_000_000_000
        android_payload = {
            "schema": "jarvis_one_soul_v7",
            "language_mode": "hinglish",
            "active_register": "HINGLISH",
            "active_language": "HINGLISH",
            "current_mood": "Focused & Warm",
            "bond_score": 82,
            "bond_stage": "CLOSE_FRIEND",
            "roast_tolerance": 65,
            "valence": 0.6,
            "arousal": 0.4,
            "attachment": 0.85,
            "hurt_score": 0.8,
            "neuro_state": {"valence": 0.6, "arousal": 0.4, "attachment": 0.85, "hurt": 0.8, "updated_at_ms": base_ms},
            "last_vocal_cue": "calm_late_night",
            "quiet_mode": True,
            "empathy_lock": True,
            "stress_override": False,
            "opinions": [{"topic_key": "architecture", "stance": "clean_modular", "conviction": 9}],
            "evo_deltas": [{"topic_key": "pacing", "previous": "fast", "evolved": "measured", "reason": "user tired", "ts": base_ms}],
            "parked_threads": [{"id": "pk_1", "summary": "Finish PC Sky Wave 1 tests"}],
            "learned_rituals": [{"id": "rit_1", "sig": "focus", "phrase": "deep work", "action": "#025", "platform": "PC", "confidence": 0.9}],
            "living_tastes": [{"id": "tst_1", "category": "music", "tag": "ambient", "item": "Lofi", "core": True}],
            "friendly_bets": [{"id": "bet_1", "topic": "Zero bugs tonight", "status": "open"}],
            "self_corrections": [{"id": "sc_1", "note": "Keep Hinglish replies under 2 lines during focus."}],
            "anti_repetition_openers": ["Bolo Dost"],
            "curiosity_open_count": 3,
            "recent_turns": [
                {"turn_id": "t_100", "timestamp_ms": base_ms - 2000, "origin_device": "android", "role": "user", "summary": "Phone pe baat ho rahi thi"},
                {"turn_id": "t_100", "timestamp_ms": base_ms - 2000, "origin_device": "android", "role": "user", "summary": "Phone pe baat ho rahi thi"},  # dup!
            ],
            "revision": 7,
            "updated_at_ms": base_ms,
            "origin_device": "android",
        }
        res_in = engine.apply_inbound_android_sync(android_payload)
        self.assertTrue(res_in["applied"])
        self.assertTrue(res_in["wasEmptyBootHydration"])
        self.assertFalse(res_in["shouldEmit"])
        canonical = engine.export_canonical_one_soul_dict()
        self.assertEqual(canonical["bond_stage"], "CLOSE_FRIEND")
        self.assertEqual(canonical["bond_score"], 82)
        self.assertEqual(len(canonical["self_corrections"]), 1)
        self.assertEqual(len(canonical["recent_turns"]), 1, "turn_id deduplication must eliminate duplicates")

        # 4b. 6-Hour Half-Life Hurt Decay check
        after_6h = engine.get_effective_neuro_state(now_ms=base_ms + int(6 * 3_600_000))
        self.assertAlmostEqual(after_6h["hurt"], 0.4, places=3)
        after_12h = engine.get_effective_neuro_state(now_ms=base_ms + int(12 * 3_600_000))
        self.assertAlmostEqual(after_12h["hurt"], 0.2, places=3)

        # 4c. Outbound PC Turn with embedded OTP -> scrubbed by Privacy Firewall, queued offline, flushed after restart!
        pkt = engine.record_pc_turn(
            role="user",
            text="Mera OTP 987654 hai, PC pe build check kijiye",
            active_topic="build_check",
            timestamp_ms=base_ms + 5000,
        )
        self.assertNotIn("987654", json.dumps(pkt))
        self.assertEqual(pkt["origin_device"], "pc")
        self.assertEqual(engine.outbox_depth(), 1)

        # Re-open from disk -> offline outbox & hydrated state persist!
        reloaded = PcContinuityEngine(state_path=state_file)
        self.assertEqual(reloaded.outbox_depth(), 1)
        sent_pkts: list[dict] = []
        flushed_cnt = reloaded.drain_outbox_sync(lambda p: sent_pkts.append(p) or True)
        self.assertEqual(flushed_cnt, 1)
        self.assertEqual(reloaded.outbox_depth(), 0)
        self.assertEqual(len(reloaded.export_canonical_one_soul_dict()["recent_turns"]), 2)

        # 4d. Anti-Ping-Pong Echo-Loop Guard (echoed PC packet OR duplicate state_hash must NOT re-emit)
        echo_res = reloaded.apply_inbound_android_sync(sent_pkts[0]["payload"])
        self.assertFalse(echo_res["applied"])
        self.assertTrue(echo_res["echoLoopPrevented"])
        self.assertFalse(echo_res["shouldEmit"])
        self.assertEqual(reloaded.runtime_stats()["echo_loops_prevented"], 1)

        # 4e. Unknown wire key increments one_soul_schema_mismatches safely
        reloaded.apply_inbound_android_sync({"unexpected_future_field": 123, "origin_device": "android"})
        self.assertGreaterEqual(reloaded.runtime_stats()["one_soul_schema_mismatches"], 1)

        # 4f. WinError-32 PermissionError transient sharing-violation retry recovery
        real_replace = os.replace
        attempts = {"n": 0}

        def _flaky_replace(src_p: str, dst_p: str) -> None:
            attempts["n"] += 1
            if attempts["n"] <= 2:
                raise PermissionError(13, "WinError 32 sharing violation")
            real_replace(src_p, dst_p)

        with mock.patch("sky.continuity_engine.os.replace", side_effect=_flaky_replace):
            ok_persist = reloaded.persist_state()
        self.assertTrue(ok_persist)
        self.assertGreaterEqual(attempts["n"], 3)

        # 4g. Warm "Dost" + Aap/Apni respect projection & custom name override
        prompt_default = reloaded.build_pc_continuity_prompt_context(user_text="Status bataiye")
        self.assertIn("Dost", prompt_default)
        self.assertIn("CLOSE_FRIEND", prompt_default)
        self.assertIn("82", prompt_default)
        self.assertIn("Keep Hinglish replies", prompt_default)
        self.assertIn("[phone]", prompt_default)
        self.assertIn("[pc]", prompt_default)
        self.assertIsNone(CONTINUITY_BAN_REGEX.search(prompt_default))

        reloaded.update_pc_state(user_honorific="Aarav Ji")
        prompt_custom = reloaded.build_pc_continuity_prompt_context(user_text="Status?")
        self.assertIn("Aarav Ji", prompt_custom)

        # Respect Lock scan across ALL pc_daemon/ source files (zero tu/tera/tujhe/tui or I am an AI)
        for py_file in PC_DAEMON_DIR.rglob("*.py"):
            rel = py_file.relative_to(PC_DAEMON_DIR)
            if rel.parts[0] == "tests" or "__pycache__" in rel.parts:
                continue
            txt = py_file.read_text(encoding="utf-8")
            if rel.name == "continuity_engine.py":
                continue  # Defines CONTINUITY_BAN_REGEX & explanatory docstrings mentioning banned words
            self.assertIsNone(CONTINUITY_BAN_REGEX.search(txt), f"Respect ban violation in {rel}")

    # ------------------------------------------------------------------
    # GATE 5: Live JarvisPcDaemonServer + ContextSensor + 15 Heartbeat Counters + Mirror
    # ------------------------------------------------------------------
    def test_gate5_live_daemon_wiring_15_heartbeat_counters_prompt_hydration_and_mirror(self) -> None:
        # 5a. ContextSensor wired with PcPrivacyFirewall blocks .env/keys & scrubs snippets
        sensor = context_sensor.PcContextSensor()
        env_snap = sensor.inspect(context_sensor.RawDesktopContext("Code.exe", ".env - secrets"))
        self.assertTrue(env_snap.privacy_blocked)
        scrubbed_snip = sensor.scrub_snippet("Verification code: 554433")
        self.assertNotIn("554433", scrubbed_snip)
        self.assertGreaterEqual(sensor.blocks_count, 1)
        self.assertGreaterEqual(sensor.redactions_count, 1)

        # 5b. Live JarvisPcDaemonServer TLS 1.3 WSS + connect snapshot + offline outbox flush + 15 heartbeat keys
        data_dir = self.tmp_dir / "daemon_data"
        ws_dir = self.tmp_dir / "workspace"
        ws_dir.mkdir(parents=True, exist_ok=True)
        cfg = daemon.ensure_pairing_state(data_dir, wss_port=0)

        async def _run_live() -> None:
            fake_uia_root = UiaNode(
                node_id=0,
                control_type="Window",
                name="VS Code",
                rect=Rect(0, 0, 1920, 1080),
                children=(UiaNode(node_id=1, control_type="Button", name="Run Build", rect=Rect(10, 10, 120, 32), patterns=("InvokePattern",)),),
            )
            fake_uia = WindowsUiaEngine(
                uia_backend=_FakeUiaBackend(fake_uia_root),
                integrity_backend=_FakeIntegrityBackend(),
                dpi_backend=_FakeDpiBackend([MonitorBounds("M1", Rect(0, 0, 1920, 1080), 96, 96, True)]),
            )
            fake_resolver = PcGeminiModelResolver(transport=_FakeSyntheticModelsTransport())

            server = daemon.JarvisPcDaemonServer(
                config=cfg,
                host="127.0.0.1",
                wss_port=0,
                udp_port=0,
                workspace_root=ws_dir,
                dry_run_os_effects=True,
                install_os_hooks=False,
                enable_udp_discovery=False,
                enable_mdns=False,
                model_resolver=fake_resolver,
                uia_engine=fake_uia,
            )
            # Queue an offline PC turn BEFORE phone connects (must flush automatically on reconnect!)
            await server.record_pc_turn_and_sync(
                role="assistant",
                text="Offline PC test ready with secret sk-proj-MustBeScrubbed1234567890",
                active_topic="offline_queue",
            )
            self.assertEqual(server.get_runtime_heartbeat()["outbound_pc_queue_depth"], 1)

            await server.start()
            try:
                client = _StdlibPinnedWssClient("127.0.0.1", server.actual_wss_port, cfg["certPin"])
                await client.connect()
                auth_ok = await client.authenticate(cfg["deviceId"], cfg["token"], supports_push=True)
                self.assertTrue(auth_ok["request_one_soul_snapshot"])

                # 1. Server immediately emits standalone request_one_soul_snapshot AND flushes queued offline turn!
                snap_req = await client.recv_json()
                self.assertIsNotNone(snap_req)
                self.assertEqual(snap_req["type"], "request_one_soul_snapshot")

                flushed_push = await client.recv_json()
                self.assertIsNotNone(flushed_push)
                self.assertEqual(flushed_push["type"], "one_soul_sync")
                self.assertNotIn("MustBeScrubbed", json.dumps(flushed_push))

                # 2. Android -> PC sync
                ack = await client.send_signed_envelope(
                    cfg["token"],
                    cfg["deviceId"],
                    "one_soul_sync",
                    {
                        "schema": "jarvis_one_soul_v7",
                        "language_mode": "banglish",
                        "active_register": "BANGLISH",
                        "current_mood": "Happy",
                        "bond_stage": "BEST_FRIEND",
                        "bond_score": 91,
                        "self_corrections": [{"id": "c1", "note": "Keep Apni respect"}],
                        "recent_turns": [{"turn_id": "mob_1", "timestamp_ms": 1750000001000, "origin_device": "android", "role": "user", "summary": "Phone theke bolchi"}],
                    },
                )
                self.assertTrue(ack["ok"])
                self.assertEqual(ack["oneSoulState"]["bondStage"], "BEST_FRIEND")

                # 3. Exercise UIA inspect, Model Resolver & Privacy Sensor through live RPC
                uia_resp = await client.send_signed_envelope(cfg["token"], cfg["deviceId"], "rpc_request", {"method": "sky/uia_inspect"})
                self.assertTrue(uia_resp["ok"])
                mod_resp = await client.send_signed_envelope(cfg["token"], cfg["deviceId"], "rpc_request", {"method": "sky/resolve_models", "apiKey": "k"})
                self.assertTrue(mod_resp["ok"])
                prompt_resp = await client.send_signed_envelope(cfg["token"], cfg["deviceId"], "rpc_request", {"method": "sky/continuity_prompt", "userText": "Kemon aachen?"})
                self.assertTrue(prompt_resp["ok"])
                self.assertIn("BEST_FRIEND", prompt_resp["prompt"])
                self.assertIn("91", prompt_resp["prompt"])
                self.assertIn("Keep Apni respect", prompt_resp["prompt"])
                self.assertIn("Dost", prompt_resp["prompt"])

                # 4. Verify v6/status preserves locked versions AND returns all 15 heartbeat fields
                st_resp = await client.send_signed_envelope(cfg["token"], cfg["deviceId"], "rpc_request", {"method": "v6/status"})
                self.assertEqual(st_resp["daemonVersion"], "6.5.0")
                self.assertEqual(st_resp["capabilitiesCount"], 113)
                self.assertEqual(st_resp["v6ModulesCount"], 7)

                hb = st_resp["runtimeHeartbeat"]
                expected_15 = {
                    "uia_worker_alive",
                    "uia_calls_completed",
                    "uia_timeouts_recovered",
                    "privacy_blocks_count",
                    "context_sensor_redactions",
                    "model_resolver_lanes_discovered",
                    "model_resolver_cache_age_sec",
                    "model_resolver_offline_fallbacks",
                    "one_soul_last_sync_ms",
                    "one_soul_revision",
                    "one_soul_schema_mismatches",
                    "outbound_pc_pushes_sent",
                    "outbound_pc_queue_depth",
                    "echo_loops_prevented",
                    "live_continuity_hydrated",
                }
                self.assertEqual(set(hb.keys()), expected_15)
                self.assertTrue(hb["uia_worker_alive"])
                self.assertGreaterEqual(hb["uia_calls_completed"], 1)
                self.assertEqual(hb["model_resolver_lanes_discovered"], 5)
                self.assertGreaterEqual(hb["outbound_pc_pushes_sent"], 1)
                self.assertEqual(hb["outbound_pc_queue_depth"], 0)
                self.assertTrue(hb["live_continuity_hydrated"])

                await client.close()
            finally:
                await server.stop()
                self.assertFalse(server.uia_engine.worker.is_alive())

        asyncio.run(_run_live())

        # 5c. Installer manifest + Mirror Parity Lock
        ps1_text = (PC_DAEMON_DIR / "install_jarvis_pc.ps1").read_text(encoding="utf-8")
        for req_entry in (
            "requirements_sky.txt",
            "sky/__init__.py",
            "sky/protocols.py",
            "sky/pc_privacy_firewall.py",
            "sky/pc_model_resolver.py",
            "sky/uia_engine.py",
            "sky/continuity_engine.py",
        ):
            self.assertIn(req_entry, ps1_text)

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


if __name__ == "__main__":
    unittest.main()
