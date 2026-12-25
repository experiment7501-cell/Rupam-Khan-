"""
JARVIS V5.6 — Zero-Touch Direct Local E2EE PC Automation Daemon (`jarvis_pc_daemon.py`).

Production Architecture:
- 100% Direct Local LAN (Home Wi-Fi Router OR Phone Mobile Hotspot). ZERO Tailscale/Ngrok/Cloudflare/Relays.
- True TLS 1.3 WSS server (`ECDSA P-256` ephemeral-once local certificate + IP-agnostic SHA-256 SPKI `certPin`).
- Mutual HMAC-SHA256 challenge-response handshake (`<= 30s` anti-replay + single-use nonce tracking) matching
  Android `PcTunnelCrypto.kt` & `ZeroTouchPcTunnel.kt` byte-for-byte.
- 4-Layer Discovery Responder:
  * Layer 1: Direct WSS on last-known LAN IP
  * Layer 2: PC-to-Gateway Signed UDP Knock on port 47821 (Mobile Hotspot + Router)
  * Layer 3: mDNS / DNS-SD advertisement (`_jarvis-pc._tcp.local.`) via `zeroconf`
  * Layer 4: Signed UDP Discovery Ping responder on port 47821
- 108 Real Modular Capability Handlers (`handlers/` #001..#108) + Speculative Batch (`tools/batch`)
  + Idempotent Delta Sync (`sync_request` / `sync_response`).
- Independent OS-Level Single-Key & Mouse Extreme Kill-Switch (`kill_switch.py`) pushing signed
  `KILL_SWITCH_TRIGGERED` WSS events immediately to Android.
- Safe headless `pythonw.exe` logging: guards `sys.stdout is None` / `sys.stderr is None` with a
  `RotatingFileHandler` under `%LOCALAPPDATA%\\JarvisPcDaemon\\daemon.log`.
"""

from __future__ import annotations

DAEMON_VERSION = "7.5.0"

import argparse
import asyncio
import base64
import hashlib
import hmac
import ipaddress
import json
import logging
from logging.handlers import RotatingFileHandler
import os
import sys

# Guard `pythonw.exe` None-streams immediately at module load before any heavy import or print
if sys.stdout is None:
    sys.stdout = open(os.devnull, "w", encoding="utf-8", errors="replace")
if sys.stderr is None:
    sys.stderr = open(os.devnull, "w", encoding="utf-8", errors="replace")

from pathlib import Path
import platform
import secrets
import socket
import ssl
import struct
import subprocess
import tempfile
import threading
import time
import urllib.parse
from typing import Any, Dict, List, Optional, Sequence, Set, Tuple

# Ensure sibling modules (`handlers`, `kill_switch`, and V6 modules) resolve regardless of working directory
SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from audio_shield import PcAudioShieldVad
from bridge_security import (
    AuthFailureRateLimiter,
    DEFAULT_MAX_CONCURRENT_WS_CLIENTS,
    DEFAULT_MAX_WS_PAYLOAD_BYTES,
    DEFAULT_OPEN_HANDSHAKE_TIMEOUT_SEC,
    TRUSTED_WS_ORIGINS_ALLOWLIST,
    attach_secret_redaction_filter,
    atomic_write_bytes,
    atomic_write_json,
    constant_time_token_equals,
    install_safe_shutdown_signals,
    install_win10054_exception_handler,
    is_trusted_local_origin,
    redact_secrets,
    validate_payload_size,
    validate_safe_path,
    windows_no_window_flags,
)
from context_sensor import PcContextSensor
from display_mapper import MultiMonitorDisplayMapper
from handlers import CAPABILITY_SPECS, ExecutionContext, dispatch_capability
from handlers.base import get_local_lan_ips
from health_guardian import PcHealthGuardian
from kill_switch import KillSwitchController, KillSwitchEvent
from pc_diagnostics import SafeUtf8RotatingFileHandler, cleanup_orphan_temp_files, log_non_fatal
from ptt_overlay import PttOverlayController
from sky import (
    AbortToken,
    ApprovalCoordinator,
    CdpBrowserEngine,
    ChainStepSpec,
    ConditionalWatcherManager,
    CrossAppPlanActVerifyEngine,
    DEFAULT_APPROVAL_TIMEOUT_SEC,
    DebouncedTaskWatcher,
    DefaultStepExecutor,
    DesktopSecurityStateProbe,
    DurableJobEngine,
    FloatingSkyOverlay,
    FourTierExecutionLadder,
    GlobalHotkeyHub,
    HumanInputYieldMonitor,
    InstanceGuard,
    JovinSystemTrayController,
    PcActivitySensor,
    PcContinuityEngine,
    PcGeminiModelResolver,
    PcLiveVisionStreamer,
    PcLiveVoiceEngine,
    PcModelOfflineError,
    PcOneSoulHandoffEngine,
    PcPendingRetryQueue,
    PcPrivacyFirewall,
    PcRitualBridge,
    PcWasapiDuckController,
    ProceduralMemoryStore,
    Rect,
    RiskGateClassifier,
    SecureKeyVault,
    SkyLifecycleOrchestrator,
    TIER_1_UIA_CDP,
    UiPreferences,
    UnifiedUndoStack,
    UntrustedUiSanitizer,
    VisionSomEngine,
    VoiceEndpointArbitrator,
    WindowsShortcutTurbo,
    WindowsUiaEngine,
    YouTubeSmartEngine,
    ZeroCopyTransformService,
    ensure_per_monitor_v2_dpi_awareness,
    evaluate_pc_safety_gate,
    inspect_active_downloads,
    launch_chrome_for_jovin_cdp,
    load_ui_preferences,
    save_ui_preferences,
    validate_hotkey_combo,
)
from smart_clipboard import SmartClipboardGuard

SKY_SCHEMA_VERSION = "7.5.6"
SKY_CAPABILITIES_18 = (
    "sky_uia_inspect",
    "sky_uia_act",
    "sky_vision_som_act",
    "sky_zero_copy_transform",
    "sky_cross_app_chain",
    "sky_handoff_teleport",
    "sky_task_watcher_arm",
    "sky_undo_last_action",
    "sky_pc_activity_snapshot",
    "sky_execute_ritual",
    "sky_youtube_play_smart",
    "sky_youtube_control",
    "sky_execute_shortcut",
    "sky_mouse_keyboard_act",
    "sky_resume_yielded_chain",
    "sky_pc_live_voice_control",
    "sky_voice_endpoint_handoff",
    "sky_visual_spotlight",
)

V6_SUPERPOWER_MODULES = (
    "ptt_overlay",
    "display_mapper",
    "audio_shield",
    "context_sensor",
    "smart_clipboard",
    "health_guardian",
    "dead_man_switch",
)

try:
    import websockets  # type: ignore
except ImportError:  # pragma: no cover - stdlib TLS 1.3 RFC-6455 fallback handles minimal environments
    websockets = None  # type: ignore

try:
    from cryptography import x509  # type: ignore
    from cryptography.hazmat.primitives import hashes, serialization  # type: ignore
    from cryptography.hazmat.primitives.asymmetric import ec  # type: ignore
    from cryptography.x509.oid import NameOID  # type: ignore
    HAS_CRYPTOGRAPHY = True
except ImportError:  # pragma: no cover
    HAS_CRYPTOGRAPHY = False

try:
    from zeroconf import ServiceInfo, Zeroconf  # type: ignore
    HAS_ZEROCONF = True
except ImportError:  # pragma: no cover
    HAS_ZEROCONF = False

try:
    import qrcode  # type: ignore
    HAS_QRCODE = True
except ImportError:  # pragma: no cover
    HAS_QRCODE = False


DEFAULT_WSS_PORT = 47822
DEFAULT_UDP_PORT = 47821
MAX_ANTI_REPLAY_SKEW_SEC = 30
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

LOGGER = logging.getLogger("jarvis.pc_daemon")
attach_secret_redaction_filter(LOGGER)


# ==============================================================================
# 1. Headless pythonw.exe Null-Stream & RotatingFileHandler Logging Guard
# ==============================================================================

def default_data_dir() -> Path:
    if sys.platform == "win32":
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "JarvisPcDaemon"
    return Path.home() / ".local" / "share" / "JarvisPcDaemon"


def close_daemon_log_handlers(target_logger: Optional[logging.Logger] = None) -> None:
    """
    Safely flushes, closes, and removes all FileHandler and RotatingFileHandler
    instances from root, daemon, or specified loggers so underlying file descriptors
    are released immediately (critical on Windows to avoid WinError 32 file locks).
    """
    targets: List[logging.Logger] = [logging.getLogger(), LOGGER]
    if target_logger and target_logger not in targets:
        targets.append(target_logger)

    for lg in targets:
        for h in list(lg.handlers):
            if isinstance(h, (logging.FileHandler, RotatingFileHandler)):
                try:
                    h.flush()
                except Exception:
                    pass
                try:
                    h.close()
                except Exception:
                    pass
                lg.removeHandler(h)


def configure_daemon_logging(data_dir: Path, verbose: bool = False) -> Path:
    """
    Safely configures logging even when launched via `pythonw.exe` where
    `sys.stdout` and `sys.stderr` are `None` (preventing AttributeError crashes).
    """
    data_dir.mkdir(parents=True, exist_ok=True)
    logs_dir = data_dir / "logs"
    logs_dir.mkdir(parents=True, exist_ok=True)
    log_path = logs_dir / "daemon.log"

    if sys.stdout is None:
        sys.stdout = open(os.devnull, "w", encoding="utf-8", errors="replace")
    if sys.stderr is None:
        sys.stderr = open(os.devnull, "w", encoding="utf-8", errors="replace")

    cleanup_orphan_temp_files(data_dir)

    root = logging.getLogger()
    root.setLevel(logging.DEBUG if verbose else logging.INFO)
    attach_secret_redaction_filter(root)

    # Cleanly flush, close, and remove existing handlers before creating a new SafeUtf8RotatingFileHandler
    close_daemon_log_handlers(root)
    for h in list(root.handlers):
        try:
            h.flush()
        except Exception:
            pass
        try:
            h.close()
        except Exception:
            pass
        root.removeHandler(h)

    formatter = logging.Formatter("%(asctime)s [%(levelname)s] %(name)s: %(message)s")
    file_handler = SafeUtf8RotatingFileHandler(
        filename=str(log_path),
        maxBytes=2 * 1024 * 1024,
        backupCount=3,
    )
    file_handler.setFormatter(formatter)
    attach_secret_redaction_filter(file_handler)
    root.addHandler(file_handler)

    if sys.stderr is not None and getattr(sys.stderr, "name", "") != os.devnull:
        stream_handler = logging.StreamHandler(sys.stderr)
        stream_handler.setFormatter(formatter)
        attach_secret_redaction_filter(stream_handler)
        root.addHandler(stream_handler)

    return log_path


# ==============================================================================
# 2. Exact Cryptographic & Anti-Replay Parity with Android PcTunnelCrypto.kt
# ==============================================================================

def hmac_sha256_hex(secret: str, message: str) -> str:
    return hmac.new(secret.encode("utf-8"), message.encode("utf-8"), hashlib.sha256).hexdigest()


def compute_handshake_mac(
    token: str,
    role: str,
    device_id: str,
    client_nonce: str,
    server_nonce: str,
    epoch_sec: int,
) -> str:
    canonical = f"jarvis-wss-v56|{role}|{device_id}|{client_nonce}|{server_nonce}|{epoch_sec}"
    return hmac_sha256_hex(token, canonical)


def sign_envelope_payload(token: str, request_id: str, epoch_sec: int, payload_json: str) -> str:
    canonical = f"jarvis-env-v56|{request_id}|{epoch_sec}|{payload_json}"
    return hmac_sha256_hex(token, canonical)


def build_signed_udp_knock(
    device_id: str,
    wss_port: int,
    token: str,
    epoch_sec: Optional[int] = None,
    nonce: Optional[str] = None,
) -> bytes:
    ts = int(time.time()) if epoch_sec is None else int(epoch_sec)
    n = nonce or secrets.token_hex(12)
    canonical = f"jarvis-knock-v56|{device_id}|{wss_port}|{ts}|{n}"
    sig = hmac_sha256_hex(token, canonical)
    return json.dumps(
        {
            "type": "jarvis_pc_knock_v56",
            "deviceId": device_id,
            "wssPort": wss_port,
            "ts": ts,
            "nonce": n,
            "hmac": sig,
        },
        separators=(",", ":"),
    ).encode("utf-8")


def verify_signed_phone_ping(
    raw_bytes: bytes,
    expected_device_id: str,
    token: str,
    now_epoch_sec: Optional[int] = None,
) -> Optional[Dict[str, Any]]:
    now = int(time.time()) if now_epoch_sec is None else int(now_epoch_sec)
    if not raw_bytes or len(raw_bytes) > 2048:
        return None
    try:
        obj = json.loads(raw_bytes.decode("utf-8"))
    except Exception:
        return None
    if obj.get("type") != "jarvis_phone_ping_v56":
        return None
    device_id = str(obj.get("deviceId") or "").strip()
    if not constant_time_token_equals(device_id, expected_device_id):
        return None
    try:
        reply_port = int(obj.get("replyPort") or -1)
        ts = int(obj.get("ts") or 0)
    except (TypeError, ValueError):
        return None
    if not (1024 <= reply_port <= 65535):
        return None
    if abs(now - ts) > MAX_ANTI_REPLAY_SKEW_SEC:
        return None
    nonce = str(obj.get("nonce") or "").strip()
    if len(nonce) < 8:
        return None
    provided = str(obj.get("hmac") or "").strip().lower()
    canonical = f"jarvis-ping-v56|{device_id}|{reply_port}|{ts}|{nonce}"
    expected = hmac_sha256_hex(token, canonical)
    if not hmac.compare_digest(expected, provided):
        return None
    return obj


class ReplayCache:
    """Thread-safe single-use nonce anti-replay cache (`<= 30s` skew window)."""

    def __init__(self, max_entries: int = 1024) -> None:
        self._lock = threading.Lock()
        self._entries: Dict[str, int] = {}
        self._max_entries = max_entries

    def consume(self, key: str, now_epoch_sec: Optional[int] = None) -> bool:
        now = int(time.time()) if now_epoch_sec is None else int(now_epoch_sec)
        cutoff = now - (MAX_ANTI_REPLAY_SKEW_SEC * 2)
        with self._lock:
            expired = [k for k, v in self._entries.items() if v < cutoff]
            for k in expired:
                del self._entries[k]
            if key in self._entries:
                return False
            if len(self._entries) >= self._max_entries:
                oldest = next(iter(self._entries))
                del self._entries[oldest]
            self._entries[key] = now
            return True


# ==============================================================================
# 3. ECDSA P-256 Certificate Generation + SHA-256 SPKI CertPin + Pairing URI
# ==============================================================================

def compute_spki_pin_from_cert_pem(cert_pem: bytes) -> str:
    """Computes `sha256/<Base64(SHA-256(SubjectPublicKeyInfo DER))>` matching Android X509Certificate."""
    if HAS_CRYPTOGRAPHY:
        cert = x509.load_pem_x509_certificate(cert_pem)
        spki_der = cert.public_key().public_bytes(
            encoding=serialization.Encoding.DER,
            format=serialization.PublicFormat.SubjectPublicKeyInfo,
        )
        digest = hashlib.sha256(spki_der).digest()
        return "sha256/" + base64.b64encode(digest).decode("ascii")

    # OpenSSL CLI fallback when `cryptography` is not installed (e.g. minimal Linux container)
    proc_pub = subprocess.run(
        ["openssl", "x509", "-pubkey", "-noout"],
        input=cert_pem,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=True,
        shell=False,
        timeout=10.0,
        creationflags=windows_no_window_flags(),
    )
    proc_der = subprocess.run(
        ["openssl", "pkey", "-pubin", "-outform", "DER"],
        input=proc_pub.stdout,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=True,
        shell=False,
        timeout=10.0,
        creationflags=windows_no_window_flags(),
    )
    digest = hashlib.sha256(proc_der.stdout).digest()
    return "sha256/" + base64.b64encode(digest).decode("ascii")


def generate_ecdsa_p256_cert(cert_path: Path, key_path: Path, common_name: str = "JARVIS-PC-Local") -> str:
    """Generates a self-signed ECDSA P-256 TLS certificate and returns its SHA-256 SPKI `certPin`."""
    cert_path.parent.mkdir(parents=True, exist_ok=True)
    if HAS_CRYPTOGRAPHY:
        import datetime

        priv_key = ec.generate_private_key(ec.SECP256R1())
        now = datetime.datetime.now(datetime.timezone.utc)
        subject = issuer = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])
        san_entries: List[x509.GeneralName] = [
            x509.DNSName("localhost"),
            x509.IPAddress(ipaddress.IPv4Address("127.0.0.1")),
        ]
        for ip in get_local_lan_ips():
            try:
                san_entries.append(x509.IPAddress(ipaddress.ip_address(ip)))
            except ValueError:
                pass
        cert = (
            x509.CertificateBuilder()
            .subject_name(subject)
            .issuer_name(issuer)
            .public_key(priv_key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(minutes=5))
            .not_valid_after(now + datetime.timedelta(days=3650))
            .add_extension(x509.SubjectAlternativeName(san_entries), critical=False)
            .sign(priv_key, hashes.SHA256())
        )
        key_bytes = priv_key.private_bytes(
            encoding=serialization.Encoding.PEM,
            format=serialization.PrivateFormat.PKCS8,
            encryption_algorithm=serialization.NoEncryption(),
        )
        cert_bytes = cert.public_bytes(serialization.Encoding.PEM)
        atomic_write_bytes(key_path, key_bytes, mode=0o600)
        atomic_write_bytes(cert_path, cert_bytes)
        _restrict_file_permissions(key_path)
        return compute_spki_pin_from_cert_pem(cert_bytes)

    # OpenSSL CLI fallback (strictly shell=False, bounded timeout, hidden console on Windows)
    subprocess.run(
        [
            "openssl", "req", "-x509", "-newkey", "ec",
            "-pkeyopt", "ec_paramgen_curve:prime256v1",
            "-keyout", str(key_path),
            "-out", str(cert_path),
            "-days", "3650",
            "-nodes",
            "-subj", f"/CN={common_name}",
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=True,
        shell=False,
        timeout=15.0,
        creationflags=windows_no_window_flags(),
    )
    _restrict_file_permissions(key_path)
    return compute_spki_pin_from_cert_pem(cert_path.read_bytes())


def _restrict_file_permissions(path: Path) -> None:
    try:
        if sys.platform != "win32":
            os.chmod(path, 0o600)
        else:
            user = os.environ.get("USERNAME", "")
            if user:
                subprocess.run(
                    ["icacls", str(path), "/inheritance:r", "/grant:r", f"{user}:(R,W)"],
                    stdin=subprocess.DEVNULL,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    shell=False,
                    timeout=5.0,
                    creationflags=windows_no_window_flags(),
                )
    except Exception:
        pass


def ensure_pairing_state(data_dir: Path, wss_port: int = DEFAULT_WSS_PORT, reset: bool = False) -> Dict[str, Any]:
    data_dir.mkdir(parents=True, exist_ok=True)
    config_path = data_dir / "pairing_config.json"
    cert_path = data_dir / "tls_cert.pem"
    key_path = data_dir / "tls_key.pem"

    if not reset and config_path.exists() and cert_path.exists() and key_path.exists():
        cfg = json.loads(config_path.read_text(encoding="utf-8"))
        cfg["certPath"] = str(cert_path)
        cfg["keyPath"] = str(key_path)
        cfg["certPin"] = compute_spki_pin_from_cert_pem(cert_path.read_bytes())
        return cfg

    device_name = socket.gethostname() or "Windows-PC"
    device_id = f"pc_{secrets.token_hex(8)}"
    token = base64.urlsafe_b64encode(secrets.token_bytes(32)).decode("ascii").rstrip("=")
    cert_pin = generate_ecdsa_p256_cert(cert_path, key_path, common_name=device_name)
    cfg = {
        "deviceId": device_id,
        "deviceName": device_name,
        "token": token,
        "certPin": cert_pin,
        "wssPort": int(wss_port),
        "udpPort": DEFAULT_UDP_PORT,
        "killSwitchKey": "Escape",
        "certPath": str(cert_path),
        "keyPath": str(key_path),
    }
    atomic_write_json(config_path, cfg, indent=2, mode=0o600)
    _restrict_file_permissions(config_path)
    return cfg


def build_pairing_uri(cfg: Dict[str, Any], primary_ip: Optional[str] = None) -> str:
    ip = primary_ip or get_local_lan_ips()[0]
    params = urllib.parse.urlencode(
        {
            "deviceId": cfg["deviceId"],
            "name": cfg["deviceName"],
            "ip": ip,
            "port": str(cfg["wssPort"]),
            "token": cfg["token"],
            "certPin": cfg["certPin"],
        }
    )
    return f"jarvis-pair://v1?{params}"


def render_ascii_qr(payload: str) -> str:
    """Renders a high-contrast dark-terminal QR code with a quiet-zone border."""
    if HAS_QRCODE:
        qr = qrcode.QRCode(border=2, box_size=1)
        qr.add_data(payload)
        qr.make(fit=True)
        matrix = qr.get_matrix()
        lines: List[str] = []
        for row in matrix:
            lines.append("".join("##" if cell else "  " for cell in row))
        return "\n".join(lines)
    border = "+" + "-" * 58 + "+"
    return "\n".join([border, "| QR rendering requires `qrcode` package (installed on PC) |", border])


# ==============================================================================
# 4. Minimal Stdlib Asyncio RFC-6455 TLS 1.3 WebSocket Connection Adapter
#    (Used automatically when `websockets` package is unavailable locally)
# ==============================================================================

class StdlibWebSocketConn:
    """Clean RFC-6455 server WebSocket wrapper over an asyncio TLS 1.3 StreamReader/StreamWriter."""

    def __init__(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        max_size: int = DEFAULT_MAX_WS_PAYLOAD_BYTES,
    ) -> None:
        self.reader = reader
        self.writer = writer
        self.max_size = int(max_size)
        self.closed = False
        self._send_lock = asyncio.Lock()

    async def send(self, text: str) -> None:
        if self.closed:
            return
        data = text.encode("utf-8")
        frame = self._encode_frame(opcode=0x1, payload=data)
        async with self._send_lock:
            self.writer.write(frame)
            await self.writer.drain()

    async def recv(self) -> Optional[str]:
        while not self.closed:
            try:
                hdr = await self.reader.readexactly(2)
            except (asyncio.IncompleteReadError, ConnectionError, OSError):
                self.closed = True
                return None
            b0, b1 = hdr[0], hdr[1]
            opcode = b0 & 0x0F
            masked = bool(b1 & 0x80)
            length = b1 & 0x7F
            if length == 126:
                length = struct.unpack("!H", await self.reader.readexactly(2))[0]
            elif length == 127:
                length = struct.unpack("!Q", await self.reader.readexactly(8))[0]
            if not validate_payload_size(length, self.max_size):
                await self.close(1009, "Message too big")
                return None
            mask_key = await self.reader.readexactly(4) if masked else b""
            payload = bytearray(await self.reader.readexactly(length))
            if masked:
                for i in range(length):
                    payload[i] ^= mask_key[i % 4]
            if opcode == 0x8:  # Close
                await self.close()
                return None
            if opcode == 0x9:  # Ping -> Pong
                async with self._send_lock:
                    self.writer.write(self._encode_frame(opcode=0xA, payload=bytes(payload)))
                    await self.writer.drain()
                continue
            if opcode == 0xA:  # Pong
                continue
            if opcode == 0x1:  # Text
                return payload.decode("utf-8")
        return None

    async def close(self, code: int = 1000, reason: str = "") -> None:
        if self.closed:
            return
        self.closed = True
        try:
            body = struct.pack("!H", code) + reason.encode("utf-8")[:60]
            async with self._send_lock:
                self.writer.write(self._encode_frame(opcode=0x8, payload=body))
                await self.writer.drain()
        except Exception:
            pass
        try:
            self.writer.close()
            await self.writer.wait_closed()
        except Exception:
            pass

    @staticmethod
    def _encode_frame(opcode: int, payload: bytes) -> bytes:
        n = len(payload)
        if n < 126:
            header = struct.pack("!BB", 0x80 | opcode, n)
        elif n < 65536:
            header = struct.pack("!BBH", 0x80 | opcode, 126, n)
        else:
            header = struct.pack("!BBQ", 0x80 | opcode, 127, n)
        return header + payload


async def perform_rfc6455_server_handshake(
    reader: asyncio.StreamReader,
    writer: asyncio.StreamWriter,
    max_size: int = DEFAULT_MAX_WS_PAYLOAD_BYTES,
) -> Optional[StdlibWebSocketConn]:
    try:
        raw_req = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=DEFAULT_OPEN_HANDSHAKE_TIMEOUT_SEC)
    except Exception:
        return None
    lines = raw_req.decode("utf-8", errors="ignore").split("\r\n")
    headers: Dict[str, str] = {}
    for line in lines[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            headers[k.strip().lower()] = v.strip()
    origin_header = headers.get("origin") if "origin" in headers else None
    if not is_trusted_local_origin(origin_header):
        writer.write(b"HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n")
        await writer.drain()
        writer.close()
        return None
    ws_key = headers.get("sec-websocket-key")
    if not ws_key:
        writer.write(b"HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n")
        await writer.drain()
        writer.close()
        return None
    accept = base64.b64encode(hashlib.sha1((ws_key + WS_GUID).encode("ascii")).digest()).decode("ascii")
    resp = (
        "HTTP/1.1 101 Switching Protocols\r\n"
        "Upgrade: websocket\r\n"
        "Connection: Upgrade\r\n"
        f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
    ).encode("ascii")
    writer.write(resp)
    await writer.drain()
    return StdlibWebSocketConn(reader, writer, max_size=max_size)


# ==============================================================================
# 5. Unified Zero-Touch PC Tunnel Daemon Server
# ==============================================================================

class DeadManSwitchMonitor:
    """
    JARVIS V6 Feature 15 — 25-Second Automation Dead-Man's Switch.

    If the paired Android phone heartbeat drops for >= `timeout_sec` (default 25.0s)
    while PC automation is actively running, immediately aborts execution, force-releases
    all held modifiers/mouse buttons, and terminates active child PID trees via `KillSwitchController`.
    """

    def __init__(
        self,
        kill_switch: KillSwitchController,
        timeout_sec: float = 25.0,
    ) -> None:
        self._kill_switch = kill_switch
        self.timeout_sec = max(0.05, float(timeout_sec))
        self._lock = threading.RLock()
        self._automation_active = False
        self._last_heartbeat_mono = time.monotonic()
        self._trip_count = 0
        self._last_trip_reason = ""

    def record_heartbeat(self, now_monotonic: Optional[float] = None) -> None:
        with self._lock:
            self._last_heartbeat_mono = time.monotonic() if now_monotonic is None else float(now_monotonic)

    def set_automation_active(self, active: bool, now_monotonic: Optional[float] = None) -> None:
        with self._lock:
            self._automation_active = bool(active)
            if active:
                self._last_heartbeat_mono = time.monotonic() if now_monotonic is None else float(now_monotonic)

    def check_timeout(self, now_monotonic: Optional[float] = None) -> Optional[KillSwitchEvent]:
        now = time.monotonic() if now_monotonic is None else float(now_monotonic)
        with self._lock:
            if not self._automation_active:
                return None
            elapsed = now - self._last_heartbeat_mono
            if elapsed < self.timeout_sec:
                return None
            self._automation_active = False
            self._trip_count += 1
            self._last_trip_reason = f"DEAD_MAN_SWITCH_HEARTBEAT_LOST ({elapsed:.1f}s)"
        return self._kill_switch.trigger_remote_kill(reason="DEAD_MAN_SWITCH_HEARTBEAT_LOST")

    def status(self, now_monotonic: Optional[float] = None) -> Dict[str, Any]:
        now = time.monotonic() if now_monotonic is None else float(now_monotonic)
        with self._lock:
            return {
                "timeoutSec": self.timeout_sec,
                "automationActive": self._automation_active,
                "secondsSinceHeartbeat": round(max(0.0, now - self._last_heartbeat_mono), 2),
                "tripCount": self._trip_count,
                "lastTripReason": self._last_trip_reason,
            }


class JarvisPcDaemonServer:
    """
    Hosts the E2EE TLS 1.3 WSS tunnel, 108-capability RPC dispatcher, 7 V6 superpowers,
    One-Soul Android<->PC sync, idempotent delta sync, independent OS kill-switch push bridge,
    and 4-layer discovery responder (UDP + mDNS).
    """

    def __init__(
        self,
        config: Dict[str, Any],
        host: str = "0.0.0.0",
        wss_port: Optional[int] = None,
        udp_port: Optional[int] = None,
        workspace_root: Optional[Path] = None,
        dry_run_os_effects: bool = False,
        install_os_hooks: bool = True,
        enable_udp_discovery: bool = True,
        enable_mdns: bool = True,
        kill_switch: Optional[KillSwitchController] = None,
        dead_man_timeout_sec: float = 25.0,
        privacy_firewall: Optional[PcPrivacyFirewall] = None,
        model_resolver: Optional[PcGeminiModelResolver] = None,
        uia_engine: Optional[WindowsUiaEngine] = None,
        continuity_engine: Optional[PcContinuityEngine] = None,
        abort_token: Optional[AbortToken] = None,
        vision_engine: Optional[VisionSomEngine] = None,
        hotkey_hub: Optional[GlobalHotkeyHub] = None,
        floating_overlay: Optional[FloatingSkyOverlay] = None,
        transform_service: Optional[ZeroCopyTransformService] = None,
        unified_undo_stack: Optional[UnifiedUndoStack] = None,
        ui_sanitizer: Optional[UntrustedUiSanitizer] = None,
        risk_classifier: Optional[RiskGateClassifier] = None,
        approval_coordinator: Optional[ApprovalCoordinator] = None,
        cross_app_chainer: Optional[CrossAppPlanActVerifyEngine] = None,
        youtube_engine: Optional[YouTubeSmartEngine] = None,
        yield_monitor: Optional[HumanInputYieldMonitor] = None,
        shortcut_turbo: Optional[WindowsShortcutTurbo] = None,
        activity_sensor: Optional[PcActivitySensor] = None,
        ritual_bridge: Optional[PcRitualBridge] = None,
        task_watcher: Optional[DebouncedTaskWatcher] = None,
        handoff_engine: Optional[PcOneSoulHandoffEngine] = None,
    ) -> None:
        self.config = dict(config)
        self.host = host
        self.wss_port = int(wss_port if wss_port is not None else config.get("wssPort", DEFAULT_WSS_PORT))
        self.udp_port = int(udp_port if udp_port is not None else config.get("udpPort", DEFAULT_UDP_PORT))
        self.install_os_hooks = install_os_hooks
        self.enable_udp_discovery = enable_udp_discovery
        self.enable_mdns = enable_mdns

        self.replay_cache = ReplayCache()
        self.kill_switch = kill_switch or KillSwitchController(
            double_tap_window_ms=400,
            corner_tolerance_px=4,
            corner_dwell_ms=150,
        )
        self.kill_switch.set_trigger_key(str(config.get("killSwitchKey") or "Escape"))
        self.exec_ctx = ExecutionContext(
            workspace_root=workspace_root,
            dry_run_os_effects=dry_run_os_effects,
            kill_switch=self.kill_switch,
        )
        self._data_dir: Path = Path(config.get("dataDir") or workspace_root or os.getcwd())
        self.ui_preferences: UiPreferences = load_ui_preferences(self._data_dir)
        self._paused_by_tray: bool = bool(self.ui_preferences.paused)
        self._shutdown_callback: Optional[Any] = None
        self._restart_requested: bool = False

        # V7.5 Sky-Mode Wave 1 + 2-Way Single-Timeline Continuity Stack
        self.privacy_firewall = privacy_firewall or PcPrivacyFirewall()
        self.model_resolver = model_resolver or PcGeminiModelResolver()
        self.desktop_security_probe = DesktopSecurityStateProbe()
        self.uia_engine = uia_engine or WindowsUiaEngine(
            firewall=self.privacy_firewall,
            desktop_probe=self.desktop_security_probe,
        )
        self.exec_ctx.uia_engine = self.uia_engine
        self.exec_ctx.desktop_security_probe = self.desktop_security_probe
        workspace_dir = Path(self.exec_ctx.workspace_root or os.getcwd())
        state_file = workspace_dir / ".jarvis_one_soul_state.json"
        self.continuity_engine = continuity_engine or PcContinuityEngine(
            state_path=state_file,
            firewall=self.privacy_firewall,
        )
        # Wave 5B-1: Durable WAL job orchestrator, procedural memory, conditional watchers, CDP engine
        self.durable_jobs = DurableJobEngine(
            db_path=workspace_dir / ".jarvis_jobs.sqlite3",
            firewall=self.privacy_firewall,
        )
        self.procedural_memory = ProceduralMemoryStore(
            db_path=workspace_dir / ".jarvis_procedural.sqlite3",
            firewall=self.privacy_firewall,
        )
        self.conditional_watchers = ConditionalWatcherManager(
            firewall=self.privacy_firewall,
            on_event=lambda ev: self._schedule_watcher_event_broadcast(ev),
        )
        self.cdp_browser = CdpBrowserEngine()
        self._dead_man_watchdog_task: Optional[asyncio.Task[Any]] = None

        # V6 Ultimate 7 Modular PC Superpowers + One-Soul State
        self.ptt_overlay = PttOverlayController()
        self.display_mapper = MultiMonitorDisplayMapper()
        self.audio_shield = PcAudioShieldVad()
        self.context_sensor = PcContextSensor(firewall=self.privacy_firewall)
        self.smart_clipboard = SmartClipboardGuard()
        self.health_guardian = PcHealthGuardian()
        self.dead_man_switch = DeadManSwitchMonitor(
            kill_switch=self.kill_switch,
            timeout_sec=dead_man_timeout_sec,
        )
        self.one_soul_state: Dict[str, Any] = self.continuity_engine.export_legacy_one_soul_dict()
        self.ptt_overlay.apply_one_soul_state(
            language_mode=str(self.one_soul_state.get("languageMode") or "auto"),
            active_register=str(self.one_soul_state.get("activeRegister") or "HINGLISH"),
            mood_label=str(self.one_soul_state.get("moodLabel") or "Steady"),
        )

        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._active_clients: Set[Any] = set()
        self._push_clients: Set[Any] = set()
        self._client_send_locks: Dict[Any, asyncio.Lock] = {}
        self._background_chain_tasks: Set[asyncio.Task[Any]] = set()
        self._auth_rate_limiter = AuthFailureRateLimiter(max_failures=8, window_sec=60.0, lockout_sec=60.0)
        self._max_ws_clients: int = DEFAULT_MAX_CONCURRENT_WS_CLIENTS
        self._max_ws_payload_bytes: int = DEFAULT_MAX_WS_PAYLOAD_BYTES
        self._synced_skills: Dict[str, Dict[str, Any]] = {}
        self._processed_event_ids: Set[str] = set()
        self._ws_server: Any = None
        self._stdlib_server: Optional[asyncio.AbstractServer] = None
        self._udp_stop = threading.Event()
        self._udp_thread: Optional[threading.Thread] = None
        self._zeroconf: Any = None
        self._mdns_info: Any = None
        self.actual_wss_port: int = self.wss_port
        self.actual_udp_port: int = self.udp_port

        # V7.5 Sky-Mode Wave 2 + Wave 3 Single Process-Wide Runtime Stack
        self.abort_token: AbortToken = abort_token or AbortToken()
        self.ui_sanitizer: UntrustedUiSanitizer = ui_sanitizer or UntrustedUiSanitizer(firewall=self.privacy_firewall)
        self.risk_classifier: RiskGateClassifier = risk_classifier or RiskGateClassifier()
        if floating_overlay is not None:
            self.floating_overlay = floating_overlay
            self.unified_undo_stack: UnifiedUndoStack = unified_undo_stack or floating_overlay.unified_undo_stack
            self.approval_coordinator: ApprovalCoordinator = approval_coordinator or floating_overlay.approval_coordinator
            self.floating_overlay.unified_undo_stack = self.unified_undo_stack
            self.floating_overlay.approval_coordinator = self.approval_coordinator
            self.approval_coordinator.set_hud_callbacks(
                prompt_cb=self.floating_overlay._on_coordinator_approval_prompt,
                resolved_cb=self.floating_overlay._on_coordinator_approval_resolved,
            )
        else:
            self.unified_undo_stack = unified_undo_stack or UnifiedUndoStack(firewall=self.privacy_firewall)
            self.approval_coordinator = approval_coordinator or ApprovalCoordinator(
                firewall=self.privacy_firewall,
                timeout_sec=DEFAULT_APPROVAL_TIMEOUT_SEC,
            )
            self.floating_overlay = FloatingSkyOverlay(
                continuity_engine=self.continuity_engine,
                firewall=self.privacy_firewall,
                abort_token=self.abort_token,
                approval_timeout_sec=DEFAULT_APPROVAL_TIMEOUT_SEC,
                undo_stack=self.unified_undo_stack,
                approval_coordinator=self.approval_coordinator,
            )

        self.vision_engine: VisionSomEngine = vision_engine or VisionSomEngine(
            firewall=self.privacy_firewall,
            model_resolver=self.model_resolver,
            abort_token=self.abort_token,
        )
        self.transform_service: ZeroCopyTransformService = transform_service or ZeroCopyTransformService(
            overlay=self.floating_overlay,
            firewall=self.privacy_firewall,
            model_resolver=self.model_resolver,
            continuity_engine=self.continuity_engine,
            uia_backend=getattr(self.uia_engine, "backend", None),
            abort_token=self.abort_token,
        )
        self.floating_overlay.set_undo_action_callback(self._execute_unified_undo_sync)
        self.floating_overlay.set_abort_epoch_callback(self._on_pill_stop_abort_epoch)
        self.approval_coordinator.set_phone_callbacks(
            push_cb=self._on_approval_request_phone_push_sync,
            has_tunnel_fn=lambda: bool(self._push_clients),
            resolved_cb=self._on_approval_request_phone_push_sync,
        )
        self.youtube_engine: YouTubeSmartEngine = youtube_engine or YouTubeSmartEngine(
            uia_engine=self.uia_engine,
            uia_backend=getattr(self.uia_engine, "backend", None),
            input_backend=self.transform_service.input_backend,
            vision_engine=self.vision_engine,
            sanitizer=self.ui_sanitizer,
            abort_token=self.abort_token,
        )
        self.yield_monitor: HumanInputYieldMonitor = yield_monitor or HumanInputYieldMonitor(
            on_yield_hud=lambda msg, active: self.floating_overlay.update_hud(
                msg or "Ready", status="yielded" if active else "idle"
            ),
        )
        self.shortcut_turbo: WindowsShortcutTurbo = shortcut_turbo or WindowsShortcutTurbo(
            integrity_backend=getattr(self.uia_engine, "backend", None),
            firewall=self.privacy_firewall,
            yield_monitor=self.yield_monitor,
        )
        self.default_step_executor: DefaultStepExecutor = DefaultStepExecutor(
            exec_ctx=self.exec_ctx,
            undo_stack=self.unified_undo_stack,
            uia_engine=self.uia_engine,
            vision_engine=self.vision_engine,
            transform_service=self.transform_service,
            youtube_engine=self.youtube_engine,
            shortcut_turbo=self.shortcut_turbo,
        )
        self.cross_app_chainer: CrossAppPlanActVerifyEngine = cross_app_chainer or CrossAppPlanActVerifyEngine(
            firewall=self.privacy_firewall,
            sanitizer=self.ui_sanitizer,
            risk_classifier=self.risk_classifier,
            approval_coordinator=self.approval_coordinator,
            undo_stack=self.unified_undo_stack,
            model_resolver=self.model_resolver,
            continuity_engine=self.continuity_engine,
            abort_token=self.abort_token,
            default_executor=self.default_step_executor,
            hud_update_cb=self._on_chainer_hud_update,
            shortcut_turbo=self.shortcut_turbo,
            spotlight_cb=lambda sp: self.floating_overlay.show_visual_spotlight(
                rect=sp["rect"],
                label=str(sp.get("label") or ""),
                ttl_ms=int(sp.get("ttl_ms") or 2500),
                mode=str(sp.get("mode") or "auto_act"),
                task_epoch=int(sp.get("task_epoch") or 0),
                coords_are_physical=bool(sp.get("coords_are_physical", True)),
            ),
        )
        self.exec_ctx.cdp_browser = self.cdp_browser
        if hasattr(self.default_step_executor, "cdp_engine"):
            self.default_step_executor.cdp_engine = self.cdp_browser
        self.execution_ladder = FourTierExecutionLadder()
        self.hotkey_hub: GlobalHotkeyHub = hotkey_hub or GlobalHotkeyHub(
            abort_token=self.abort_token,
        )
        self._sky_router_commands_dispatched: int = 0
        self._wave3_router_dispatches: int = 0
        self._wave5_router_dispatches: int = 0
        self.pending_retry_queue: PcPendingRetryQueue = PcPendingRetryQueue()
        self._sky_wave2_started: bool = False
        self._sky_wave3_started: bool = False
        self._sky_wave5_started: bool = False

        # V7.5 Sky-Mode Wave 5: Activity Sensor, Ritual Bridge, 3-Mode Task Watcher & One-Soul Handoff
        self.activity_sensor: PcActivitySensor = activity_sensor or PcActivitySensor(
            firewall=self.privacy_firewall,
            on_snapshot_emit=self._on_wave5_push_event_sync,
        )
        self.handoff_engine: PcOneSoulHandoffEngine = handoff_engine or PcOneSoulHandoffEngine(
            state_path=Path(self.exec_ctx.workspace_root or os.getcwd()) / ".jarvis_wave5_handoff_state.json",
            firewall=self.privacy_firewall,
            activity_sensor=self.activity_sensor,
            youtube_engine=self.youtube_engine,
            shortcut_turbo=self.shortcut_turbo,
            undo_stack=self.unified_undo_stack,
            uia_engine=self.uia_engine,
            integrity_backend=getattr(self.uia_engine, "backend", None),
            continuity_engine=self.continuity_engine,
            on_push_emit=self._on_wave5_push_event_sync,
            has_push_client_fn=lambda: bool(self._push_clients),
        )
        self.handoff_engine.set_push_transport(
            emit_cb=self._on_wave5_push_event_sync,
            has_client_fn=lambda: bool(self._push_clients),
        )
        self.ritual_bridge: PcRitualBridge = ritual_bridge or PcRitualBridge(
            activity_sensor=self.activity_sensor,
            youtube_engine=self.youtube_engine,
            chainer=self.cross_app_chainer,
            shortcut_turbo=self.shortcut_turbo,
            yield_monitor=self.yield_monitor,
            risk_classifier=self.risk_classifier,
            firewall=self.privacy_firewall,
            on_event_emit=self._on_wave5_event_or_outbox_sync,
        )
        self.ritual_bridge.set_event_emitter(self._on_wave5_event_or_outbox_sync)
        from sky.active_window_cache import ActiveWindowContextCache
        from sky.browser_turbo import BrowserTurboEngine
        self.active_window_cache = ActiveWindowContextCache(ttl_ms=1_500)
        self.exec_ctx.active_window_cache = self.active_window_cache
        self.cross_app_chainer.active_window_cache = self.active_window_cache
        self.browser_turbo = BrowserTurboEngine(
            hotkey_fn=lambda keys: self.shortcut_turbo.send_hotkey(keys) if hasattr(self.shortcut_turbo, "send_hotkey") else None,
            type_text_fn=lambda txt: self.shortcut_turbo.type_text(txt) if hasattr(self.shortcut_turbo, "type_text") else None,
            open_url_fn=lambda url: dispatch_capability(self.exec_ctx, "browser_open_url", {"url": url}),
            uia_engine=self.uia_engine,
            abort_check_fn=lambda: bool(self.abort_token.is_cancelled() or self.kill_switch.is_aborted()),
            focus_guard_fn=self._browser_turbo_focus_ok,
        )
        self.exec_ctx.browser_turbo = self.browser_turbo
        self.exec_ctx.privacy_firewall = self.privacy_firewall
        self.activity_sensor.set_callbacks(
            on_snapshot_emit=self._on_wave5_push_event_sync,
            on_sustained_app=None,
        )
        self.task_watcher: DebouncedTaskWatcher = task_watcher or DebouncedTaskWatcher(
            firewall=self.privacy_firewall,
            on_event_emit=self._on_wave5_event_or_outbox_sync,
        )
        self.task_watcher.set_event_emitter(self._on_wave5_event_or_outbox_sync)
        self.cross_app_chainer.set_step_progress_callback(self._on_wave5_push_event_sync)

        self.hotkey_hub.add_summon_listener(self._on_sky_summon_from_hotkey)
        self.hotkey_hub.set_overlay_dismiss_callback(lambda: self.floating_overlay.hide(reason="ESC_DOUBLE_TAP"))
        self.hotkey_hub.set_timeline_kill_callback(self._on_sky_kill_switch_timeline)
        self.hotkey_hub.add_kill_listener(lambda rsn: self.kill_switch.trigger_remote_kill(reason=rsn))
        # Wave 4.5: Reuse existing single OS keyboard/mouse hooks (ZERO duplicate hooks)
        self.hotkey_hub.add_raw_key_observer(
            lambda key, flags, injected: self.yield_monitor.on_keyboard_event(key, flags=flags, injected=injected)
        )
        self.kill_switch.set_mouse_observer(
            lambda x, y, flags, injected: self.yield_monitor.on_mouse_event(x, y, flags=flags, injected=injected)
        )
        self.kill_switch.set_key_observer(
            lambda key, flags, injected: self.yield_monitor.on_keyboard_event(key, flags=flags, injected=injected)
        )

        self.kill_switch.set_on_triggered(self._on_kill_switch_triggered_sync)

        # V7.5 Sky-Mode Wave 6: DPAPI Key Vault, Instance Guard, WASAPI Duck,
        # Voice Arbitrator, 1-2 FPS Live Vision Streamer, and PC Native Live Voice
        self._sky_wave6_started: bool = False
        self.secure_key_vault = SecureKeyVault(
            vault_path=Path(self.exec_ctx.workspace_root or os.getcwd()) / ".jarvis_sky_key.dpapi",
        )
        self.instance_guard = InstanceGuard(
            install_dir=Path(self.exec_ctx.workspace_root or os.getcwd()),
        )
        self.wasapi_duck = PcWasapiDuckController(register_atexit=False)
        self.voice_arbitrator = VoiceEndpointArbitrator(
            activity_sensor=self.activity_sensor,
            emit_fn=self._on_wave5_push_event_sync,
        )
        self.live_vision_streamer = PcLiveVisionStreamer(
            privacy_check_fn=self._check_live_vision_privacy,
            active_window_rect_fn=self._get_active_window_crop_rect,
        )
        self.pc_live_voice = PcLiveVoiceEngine(
            key_vault=self.secure_key_vault,
            model_resolver=self.model_resolver,
            duck_controller=self.wasapi_duck,
            vision_streamer=self.live_vision_streamer,
            continuity_engine=self.continuity_engine,
            tool_router_fn=self._route_pc_live_voice_tool,
            hud_status_fn=lambda msg: (
                self.floating_overlay.update_hud(msg, status="live_voice") if msg else None
            ),
            on_state_change_fn=self._on_pc_live_voice_state_change,
        )
        self.live_vision_streamer.set_send_frame_callback(
            lambda data, mime: self.pc_live_voice.enqueue_video_frame(data, mime_type=mime)
        )
        # Ensure `api_key_revoke` clears ALL 5 in-memory PC Gemini callers immediately!
        for _caller in (self.model_resolver, self.vision_engine, self.transform_service, self.cross_app_chainer):
            def _clear_caller(c: Any = _caller) -> None:
                if hasattr(c, "clear_cached_api_key"):
                    c.clear_cached_api_key()
                if hasattr(c, "_api_key"):
                    setattr(c, "_api_key", "")
            self.secure_key_vault.register_revoke_listener(_clear_caller)

        # Dual-mode Ctrl+Space bindings on the single shared GlobalHotkeyHub
        self.hotkey_hub.add_tap_toggle_listener(self._on_hotkey_tap_live_toggle)
        self.hotkey_hub.add_hold_ptt_active_listener(self._on_hotkey_hold_ptt_active)
        self.hotkey_hub.add_hold_ptt_release_listener(self._on_hotkey_hold_ptt_release)
        self.hotkey_hub.add_kill_listener(lambda _rsn: self._on_wave6_emergency_stop())

        self._legacy_chain_job_ids: Set[str] = set()
        self.durable_jobs.set_progress_emitter(self._on_durable_job_progress_sync)
        self.floating_overlay.set_durable_job_callbacks(
            approve_cb=self._on_pill_approve_durable_job,
            cancel_cb=self._on_pill_cancel_durable_job,
        )
        ok_hk, hk_parts, _ = validate_hotkey_combo(self.ui_preferences.walkie_talkie_hotkey)
        if ok_hk:
            try:
                self.hotkey_hub.set_summon_combo(hk_parts)
            except ValueError:
                pass
        self.system_tray = JovinSystemTrayController(
            on_toggle_listening=self._on_hotkey_tap_live_toggle,
            on_show_qr=self.show_pairing_qr_popup,
            on_open_chrome_cdp=self.open_chrome_for_cdp,
            on_select_hotkey=self.update_walkie_talkie_hotkey,
            on_toggle_pause=self.toggle_paused,
            on_restart_daemon=self._request_daemon_restart,
            on_open_logs=self._open_logs_folder,
            on_quit=self._request_daemon_quit,
            current_hotkey_fn=self.hotkey_hub.get_summon_combo_str,
        )

        # Wave 4B: Wire PcAudioShieldVad into PC Live Voice mic frame pre-gate & register all 6 modules
        # in a pure, fault-isolated SkyLifecycleOrchestrator (ZERO threads/tasks spawned in __init__!).
        self.pc_live_voice.set_vad_gate(self.audio_shield.should_pass_pcm16)
        self.sky_orchestrator = SkyLifecycleOrchestrator()
        self._register_sky_orchestrator_modules()

    def _register_sky_orchestrator_modules(self) -> None:
        self.sky_orchestrator.register_module(
            "pc_live_voice_engine",
            self.pc_live_voice,
            start_fn=self.pc_live_voice.start,
            stop_fn=self.pc_live_voice.stop,
            tick_fn=self.pc_live_voice.tick_follow_up_timer,
            tick_interval_sec=1.0,
            health_fn=self.pc_live_voice.stats,
        )
        self.sky_orchestrator.register_module(
            "pc_live_vision_streamer",
            self.live_vision_streamer,
            start_fn=lambda: self.live_vision_streamer.start(loop=self._loop),
            stop_fn=self.live_vision_streamer.stop,
            health_fn=self.live_vision_streamer.stats,
        )
        self.sky_orchestrator.register_module(
            "pending_retry_queue",
            self.pending_retry_queue,
            start_fn=lambda: self.pending_retry_queue.start(loop=self._loop),
            stop_fn=self.pending_retry_queue.stop,
            health_fn=self.pending_retry_queue.stats,
        )
        self.sky_orchestrator.register_module(
            "ptt_overlay",
            self.ptt_overlay,
            start_fn=self.ptt_overlay.start,
            stop_fn=self.ptt_overlay.stop,
            tick_fn=lambda: asyncio.to_thread(self.ptt_overlay.evaluate_visibility),
            tick_interval_sec=3.0,
            health_fn=self.ptt_overlay.stats,
        )
        self.sky_orchestrator.register_module(
            "audio_shield",
            self.audio_shield,
            start_fn=self.audio_shield.start,
            stop_fn=self.audio_shield.stop,
            health_fn=self.audio_shield.stats,
        )
        self.sky_orchestrator.register_module(
            "smart_clipboard",
            self.smart_clipboard,
            start_fn=self.smart_clipboard.start,
            stop_fn=self.smart_clipboard.stop,
            health_fn=self.smart_clipboard.stats,
        )

    async def _on_pending_retry_due(self, entry: Any) -> Dict[str, Any]:
        """Executes a single safe read-only retry entry off-loop and pushes redacted result."""
        kind = str(getattr(entry, "kind", "") or "").strip().lower()
        query = str(getattr(entry, "query", "") or "").strip()
        retry_id = str(getattr(entry, "retry_id", "") or "")
        if kind == "read_status":
            result_payload: Dict[str, Any] = {
                "ok": True,
                "kind": kind,
                "retryId": retry_id,
                "skyOrchestrator": self.sky_orchestrator.health_report(),
            }
            self._on_wave5_push_event_sync({"type": "sky_pending_retry_event", **result_payload})
            return result_payload

        cap_map = {
            "web_search": ("browser_search_web", {"query": query}),
            "info_lookup": ("browser_search_web", {"query": query}),
            "weather_lookup": ("browser_search_web", {"query": f"{query} weather"}),
        }
        target = cap_map.get(kind)
        if target is None:
            return {"ok": False, "error": "RETRY_KIND_NOT_ALLOWED", "retryId": retry_id}
        cap_id, cap_args = target
        res = await asyncio.to_thread(dispatch_capability, self.exec_ctx, cap_id, cap_args)
        event = {
            "type": "sky_pending_retry_event",
            "retryId": retry_id,
            "kind": kind,
            "ok": bool(res.ok),
            "message": redact_secrets(res.message or "")[:200],
            "error": redact_secrets(res.error or "")[:120],
        }
        self._on_wave5_push_event_sync(event)
        return event

    def _get_active_window_crop_rect(self) -> Optional[Tuple[int, int, int, int]]:
        try:
            snap = self.active_window_cache.get(force_refresh=False)
            hwnd = int(getattr(snap, "hwnd", 0) or 0)
            if not hwnd or sys.platform != "win32":
                return None
            import ctypes
            from ctypes import wintypes

            rect = wintypes.RECT()
            if not ctypes.windll.user32.GetWindowRect(hwnd, ctypes.byref(rect)):
                return None
            w = int(rect.right - rect.left)
            h = int(rect.bottom - rect.top)
            if w < 120 or h < 120:
                return None
            return (int(rect.left), int(rect.top), w, h)
        except Exception:
            return None

    def build_tls_context(self) -> ssl.SSLContext:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        if hasattr(ssl, "TLSVersion"):
            ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(certfile=self.config["certPath"], keyfile=self.config["keyPath"])
        return ctx

    def _build_ws_http_response(self, status_code: int, reason: str, message: str) -> Any:
        try:
            from websockets.datastructures import Headers  # type: ignore
            from websockets.http11 import Response  # type: ignore

            body = message.encode("utf-8")
            headers = Headers([("Content-Type", "text/plain; charset=utf-8"), ("Content-Length", str(len(body)))])
            return Response(status_code, reason, headers, body)
        except Exception:
            return None

    async def _ws_process_request(self, connection: Any, request: Any) -> Any:
        # 1. CSWSH (CWE-1385): Allow absent Origin (native Android ZeroTouchPcTunnel / OkHttp),
        # strictly validate any present Origin against exact localhost/127.0.0.1 allowlist.
        raw_headers = getattr(request, "headers", None)
        origin_val: Optional[str] = None
        if raw_headers is not None:
            try:
                origin_val = raw_headers.get("Origin")
            except Exception:
                origin_val = None
        if not is_trusted_local_origin(origin_val):
            return self._build_ws_http_response(403, "Forbidden", "Untrusted Origin")

        # 2. Per-IP auth-failure rate-limit lockout
        remote = getattr(connection, "remote_address", None)
        client_ip = str(remote[0]) if isinstance(remote, tuple) and remote else "unknown"
        if self._auth_rate_limiter.is_locked(client_ip):
            return self._build_ws_http_response(429, "Too Many Requests", "Rate limit exceeded")

        # 3. Bounded concurrent session cap
        if len(self._active_clients) >= self._max_ws_clients:
            return self._build_ws_http_response(503, "Service Unavailable", "Too many active connections")
        return None

    def _schedule_watcher_event_broadcast(self, event: Dict[str, Any]) -> None:
        try:
            self.continuity_engine.record_pc_action(
                summary=str(event.get("summary") or "watcher_event"),
                capability_id="conditional_watcher",
                code_name=str(event.get("kind") or "watch"),
                status="ok",
            )
        except Exception:
            pass
        loop = self._loop
        if loop is not None and loop.is_running():
            loop.call_soon_threadsafe(
                lambda: asyncio.create_task(self._broadcast_json_to_push_clients(event))
            )

    async def _broadcast_json_to_push_clients(self, payload: Dict[str, Any]) -> None:
        for client in list(self._push_clients):
            await self._safe_send_json(client, payload)

    async def _dead_man_watchdog_loop(self) -> None:
        try:
            while True:
                await asyncio.sleep(1.0)
                self.dead_man_switch.check_timeout()
        except asyncio.CancelledError:
            raise

    async def _execute_durable_job_steps(
        self,
        *,
        job_id: str,
        goal: str,
        steps: List[Dict[str, Any]],
        start_index: int = 0,
        approved_step_index: Optional[int] = None,
        api_key: str = "",
        domain_app: str = "",
        cancel_ev: Optional[threading.Event] = None,
    ) -> Dict[str, Any]:
        """
        Real durable step execution pipeline wired across:
        `evaluate_pc_safety_gate` -> `FourTierExecutionLadder` -> `CrossAppPlanActVerifyEngine`
        -> `ProceduralMemoryStore` -> `DurableJobEngine` checkpoints -> `oneSoulSync` outbox.
        """
        total = len(steps)
        if total == 0:
            # Goal-only job delegates cleanly to cross_app_chainer planner
            res = await self.cross_app_chainer.execute_chain(goal=goal, api_key=api_key, chain_id=job_id)
            status = "COMPLETED" if res.ok else res.status
            pkt = await self._emit_wave2_pc_action(
                summary=f"Job {job_id} ({status}): {res.message or goal}",
                code_name="durable_job",
                status="ok" if res.ok else status.lower(),
                capability_id="sky_wave5b1",
            )
            return {"ok": res.ok, "status": status, "error_code": res.error, "message": res.message, "oneSoulSync": pkt}

        for idx in range(max(0, int(start_index)), total):
            if cancel_ev is not None and cancel_ev.is_set():
                return {"ok": False, "status": "CANCELLED", "error_code": "CANCELLED", "message": "Cancelled by user."}

            raw_step = dict(steps[idx] or {})
            action_name = str(raw_step.get("action") or raw_step.get("codeName") or "").strip()
            target_text = str(
                raw_step.get("node_label")
                or raw_step.get("nodeLabel")
                or raw_step.get("description")
                or (raw_step.get("arguments") or {}).get("target")
                or ""
            )
            cmd_text = str((raw_step.get("arguments") or {}).get("command") or "")
            page_text = str(raw_step.get("page_text") or (raw_step.get("arguments") or {}).get("pageText") or "")
            matches = list(raw_step.get("matching_targets") or (raw_step.get("arguments") or {}).get("matchingTargets") or ())

            # Centralized safety & disambiguation gate BEFORE running step
            gate = evaluate_pc_safety_gate(
                action=action_name,
                target_text=target_text,
                command_text=cmd_text,
                page_text=page_text,
                matching_targets=matches,
                user_approved=(approved_step_index is not None and idx == approved_step_index),
            )
            if not gate.allowed:
                self.durable_jobs.record_checkpoint(
                    job_id,
                    step_index=idx,
                    step_status=gate.status.lower(),
                    total_steps=total,
                    status=gate.status,
                    pending_question=gate.question,
                    error_code=gate.reason_code,
                    message=gate.question,
                )
                return {
                    "ok": False,
                    "status": gate.status,
                    "error_code": gate.reason_code,
                    "pending_question": gate.question,
                    "message": gate.question,
                }

            # Execute step through FourTierExecutionLadder (avoiding duplicate approval wait on explicitly user-approved step)
            is_user_approved_step = approved_step_index is not None and idx == approved_step_index

            async def _run_step_once() -> Dict[str, Any]:
                if is_user_approved_step:
                    spec = ChainStepSpec.from_dict(raw_step, idx)
                    dec = self.risk_classifier.classify(
                        spec.action,
                        spec.arguments,
                        window_title=spec.window_title,
                        process_name=spec.process_name,
                        node_label=spec.node_label,
                        automation_id=spec.automation_id,
                        url=spec.url,
                        plan_tainted_by_injection=False,
                        record_metrics=False,
                    )
                    if dec.hard_blocked:
                        return {
                            "ok": False,
                            "status": "BLOCKED",
                            "error_code": "TIER_C_HARD_BLOCKED",
                            "message": "Immutable safety block cannot be overridden.",
                            "state_changed": False,
                        }
                    so = await asyncio.to_thread(
                        self.cross_app_chainer.default_executor.execute_step,
                        spec,
                        dec,
                        chain_id=f"{job_id}_s{idx}",
                        api_key=api_key,
                        attempt=0,
                    )
                    return {
                        "ok": bool(so.ok and so.verified),
                        "status": "COMPLETED" if (so.ok and so.verified) else "FAILED",
                        "error_code": so.error,
                        "message": so.message,
                        "state_changed": bool(so.ok),
                    }
                r = await self.cross_app_chainer.execute_chain(
                    goal=goal,
                    steps=[raw_step],
                    api_key=api_key,
                    chain_id=f"{job_id}_s{idx}",
                )
                return {
                    "ok": r.ok,
                    "status": r.status,
                    "error_code": r.error,
                    "message": r.message,
                    "state_changed": True,
                }

            step_out = await _run_step_once()
            ladder_res = self.execution_ladder.execute(
                start_tier=TIER_1_UIA_CDP,
                tier_runners={TIER_1_UIA_CDP: lambda o=step_out: o},
                require_state_change=False,
            )
            if not ladder_res.ok:
                if goal:
                    self.procedural_memory.record_failure(domain_app=domain_app, goal=goal)
                self.durable_jobs.record_checkpoint(
                    job_id,
                    step_index=idx,
                    step_status="failed",
                    total_steps=total,
                    status=ladder_res.status,
                    error_code=ladder_res.error_code,
                    message=ladder_res.message,
                )
                return {
                    "ok": False,
                    "status": ladder_res.status,
                    "error_code": ladder_res.error_code,
                    "message": ladder_res.message,
                }

            self.durable_jobs.record_checkpoint(
                job_id,
                step_index=idx + 1,
                step_status="completed",
                total_steps=total,
                status="RUNNING" if (idx + 1) < total else "COMPLETED",
                message=f"Step {idx + 1}/{total} completed ({action_name}).",
            )

        if goal:
            self.procedural_memory.record_verified(
                domain_app=domain_app,
                goal=goal,
                steps=steps,
                tier_used=TIER_1_UIA_CDP,
            )
        pkt = await self._emit_wave2_pc_action(
            summary=f"Completed job {job_id}: {total}/{total} steps ({goal or 'chain'})",
            code_name="durable_job_completed",
            status="ok",
            capability_id="sky_wave5b1",
        )
        return {"ok": True, "status": "COMPLETED", "message": f"Completed {total}/{total} steps.", "oneSoulSync": pkt}

    async def start(self) -> None:
        # Single unified process-wide PMv2 DPI bootstrap BEFORE UIA/capture/input
        ensure_per_monitor_v2_dpi_awareness()
        self._loop = asyncio.get_running_loop()
        install_win10054_exception_handler(self._loop)
        if self._dead_man_watchdog_task is None or self._dead_man_watchdog_task.done():
            self._dead_man_watchdog_task = asyncio.create_task(
                self._dead_man_watchdog_loop(), name="jarvis_dead_man_watchdog"
            )
        self.floating_overlay.start()
        is_lazy_pynput = type(getattr(self.hotkey_hub, "backend", None)).__name__ == "LazyPynputHotkeyBackend"
        if self.install_os_hooks or not is_lazy_pynput:
            self.hotkey_hub.start(loop=self._loop)
        else:
            self.hotkey_hub.attach_loop(self._loop)
        # Consolidate keyboard hooks inside GlobalHotkeyHub; KillSwitch keeps mouse safety hooks on Windows!
        self.kill_switch.start(
            install_os_hooks=self.install_os_hooks,
            install_keyboard_hook=not self.hotkey_hub.is_running,
        )
        self._sky_wave2_started = True
        self._sky_wave3_started = True
        self._sky_wave5_started = True
        self._sky_wave6_started = True
        self.voice_arbitrator.set_pc_voice_ready(self.pc_live_voice.is_ready())
        self.youtube_engine.mark_ready(True)
        self.shortcut_turbo.mark_ready(True)
        self.activity_sensor.start_monitor_loop()
        await self.sky_orchestrator.start(loop=self._loop)
        tls_ctx = self.build_tls_context()

        if websockets is not None:
            serve_kwargs: Dict[str, Any] = {
                "ssl": tls_ctx,
                "origins": TRUSTED_WS_ORIGINS_ALLOWLIST,
                "process_request": self._ws_process_request,
                "open_timeout": DEFAULT_OPEN_HANDSHAKE_TIMEOUT_SEC,
                "ping_interval": 15,
                "ping_timeout": 15,
                "close_timeout": 10,
                "max_size": self._max_ws_payload_bytes,
            }
            self._ws_server = await websockets.serve(
                self._handle_websockets_client,
                self.host,
                self.wss_port,
                **serve_kwargs,
            )
            sock = self._ws_server.sockets[0]
            self.actual_wss_port = int(sock.getsockname()[1])
        else:
            self._stdlib_server = await asyncio.start_server(
                self._handle_stdlib_client,
                self.host,
                self.wss_port,
                ssl=tls_ctx,
            )
            sock = self._stdlib_server.sockets[0]
            self.actual_wss_port = int(sock.getsockname()[1])

        if self.enable_udp_discovery:
            self._start_udp_responder()
        if self.enable_mdns and HAS_ZEROCONF:
            self._start_mdns_advertiser()
        self.system_tray.start()
        self.system_tray.set_status("Jovin — Connected", status_key="connected", paused=self._paused_by_tray)
        LOGGER.info(
            "Jovin PC Companion listening on wss://%s:%d (UDP=%d, capabilities=%d)",
            self.host,
            self.actual_wss_port,
            self.actual_udp_port,
            len(CAPABILITY_SPECS),
        )

    async def stop(self) -> None:
        self._udp_stop.set()
        if self._udp_thread is not None and self._udp_thread.is_alive():
            self._udp_thread.join(timeout=1.5)
        if self._zeroconf is not None:
            try:
                if self._mdns_info is not None:
                    self._zeroconf.unregister_service(self._mdns_info)
                self._zeroconf.close()
            except Exception:
                pass
            self._zeroconf = None
        for client in list(self._active_clients):
            try:
                await client.close(1000, "daemon_shutdown")
            except Exception:
                pass
        # Guard #2: cleanly abort active chain, cancel pending approvals, and drain tracked background tasks
        self.cross_app_chainer.cancel_active_chain(reason="DAEMON_STOP", from_kill_switch=False)
        self.approval_coordinator.cancel_all(reason="CANCELLED", source="daemon_stop")
        pending_tasks = [t for t in list(self._background_chain_tasks) if not t.done()]
        for task in pending_tasks:
            task.cancel()
        if pending_tasks:
            await asyncio.gather(*pending_tasks, return_exceptions=True)
        self._background_chain_tasks.clear()
        self._active_clients.clear()
        self._push_clients.clear()
        self._client_send_locks.clear()
        if self._ws_server is not None:
            self._ws_server.close()
            await self._ws_server.wait_closed()
            self._ws_server = None
        if self._stdlib_server is not None:
            self._stdlib_server.close()
            await self._stdlib_server.wait_closed()
            self._stdlib_server = None
        self._sky_wave2_started = False
        self._sky_wave3_started = False
        self._sky_wave5_started = False
        self._sky_wave6_started = False
        await self.sky_orchestrator.stop()
        self.live_vision_streamer.stop_immediately()
        self.pc_live_voice.stop_to_idle(reason="daemon_stop")
        self.wasapi_duck.restore_immediately()
        self.floating_overlay.clear_visual_spotlight()
        self.voice_arbitrator.failover_to_phone(reason="daemon_stop", is_disconnect=True)
        if self._dead_man_watchdog_task is not None and not self._dead_man_watchdog_task.done():
            self._dead_man_watchdog_task.cancel()
            await asyncio.gather(self._dead_man_watchdog_task, return_exceptions=True)
            self._dead_man_watchdog_task = None
        await self.activity_sensor.stop_monitor_loop()
        await self.ritual_bridge.cancel_all_tasks()
        self.task_watcher.cancel_all(reason="DAEMON_STOP")
        self.conditional_watchers.cancel_all()
        await self.cdp_browser.close()
        await self.durable_jobs.shutdown_async()
        self.procedural_memory.close()
        await self.handoff_engine.stop()
        self.shortcut_turbo.mark_ready(False)
        self.yield_monitor.cancel_yield()
        self.unified_undo_stack.clear()
        self.pending_retry_queue.clear()
        self.system_tray.stop()
        self.hotkey_hub.stop()
        self.floating_overlay.stop()
        self.uia_engine.stop()
        self.kill_switch.stop()

    def get_runtime_heartbeat(self) -> Dict[str, Any]:
        """Returns all 15 exact live runtime heartbeat counters for Sky Wave 1 & 2-Way Continuity."""
        c_stats = self.continuity_engine.runtime_stats()
        return {
            "uia_worker_alive": bool(self.uia_engine.worker.is_alive()),
            "uia_calls_completed": int(self.uia_engine.worker.calls_completed),
            "uia_timeouts_recovered": int(self.uia_engine.worker.timeouts_recovered),
            "privacy_blocks_count": int(self.context_sensor.blocks_count),
            "context_sensor_redactions": int(self.context_sensor.redactions_count),
            "model_resolver_lanes_discovered": int(self.model_resolver.last_lanes_discovered),
            "model_resolver_cache_age_sec": round(self.model_resolver.cache_age_sec, 3),
            "model_resolver_offline_fallbacks": int(self.model_resolver.offline_fallbacks),
            "one_soul_last_sync_ms": int(c_stats["one_soul_last_sync_ms"]),
            "one_soul_revision": int(c_stats["one_soul_revision"]),
            "one_soul_schema_mismatches": int(c_stats["one_soul_schema_mismatches"]),
            "outbound_pc_pushes_sent": int(c_stats["outbound_pc_pushes_sent"]),
            "outbound_pc_queue_depth": int(c_stats["outbound_pc_queue_depth"]),
            "echo_loops_prevented": int(c_stats["echo_loops_prevented"]),
            "live_continuity_hydrated": bool(c_stats["live_continuity_hydrated"]),
        }

    def get_wave2_heartbeat(self) -> Dict[str, Any]:
        """Returns all 17 exact live atomic Wave 2 Sky-Mode runtime telemetry counters."""
        v_stats = self.vision_engine.stats()
        h_stats = self.hotkey_hub.stats()
        t_stats = self.transform_service.stats()
        overlay_alive = bool(self.floating_overlay.is_alive())
        hk_running = bool(h_stats["hotkey_hub_running"])
        return {
            "sky_wave2_ready": bool(self._sky_wave2_started and overlay_alive and hk_running),
            "vision_som_calls": int(v_stats["vision_som_calls"]),
            "vision_som_firewall_aborts": int(v_stats["vision_som_firewall_aborts"]),
            "vision_som_delta_verified": int(v_stats["vision_som_delta_verified"]),
            "hotkey_hub_running": hk_running,
            "hotkey_ctrl_space_count": int(h_stats["hotkey_ctrl_space_count"]),
            "hotkey_kill_switch_count": int(h_stats["hotkey_kill_switch_count"]),
            "hotkey_stale_modifier_resets": int(h_stats["hotkey_stale_modifier_resets"]),
            "overlay_thread_alive": overlay_alive,
            "zero_copy_uia_transforms": int(t_stats["zero_copy_uia_transforms"]),
            "zero_copy_clipboard_fallbacks": int(t_stats["zero_copy_clipboard_fallbacks"]),
            "clipboard_retry_recoveries": int(t_stats["clipboard_retry_recoveries"]),
            "clipboard_restore_failures": int(t_stats["clipboard_restore_failures"]),
            "wrong_window_paste_prevented": int(t_stats["wrong_window_paste_prevented"]),
            "approval_timeouts_count": int(self.floating_overlay.approval_timeouts_count),
            "undo_actions_completed": int(t_stats["undo_actions_completed"]),
            "sky_router_commands_dispatched": int(self._sky_router_commands_dispatched),
        }

    def get_wave3_heartbeat(self) -> Dict[str, Any]:
        """Returns all 20 exact live atomic Wave 3 Sky-Mode runtime telemetry counters."""
        c_stats = self.cross_app_chainer.stats()
        r_stats = self.risk_classifier.stats()
        a_stats = self.approval_coordinator.stats()
        u_stats = self.unified_undo_stack.stats()
        return {
            "sky_wave3_ready": bool(self._sky_wave3_started),
            "chains_executed": int(c_stats["chains_executed"]),
            "chains_completed": int(c_stats["chains_completed"]),
            "chains_self_healed": int(c_stats["chains_self_healed"]),
            "chains_paused_blocked": int(c_stats["chains_paused_blocked"]),
            "chains_rejected_busy": int(c_stats["chains_rejected_busy"]),
            "chain_kill_switch_aborts": int(c_stats["chain_kill_switch_aborts"]),
            "prompt_injections_blocked": int(self.ui_sanitizer.prompt_injections_blocked),
            "plan_taint_escalations": int(r_stats["plan_taint_escalations"]),
            "tier_a_auto_count": int(r_stats["tier_a_auto_count"]),
            "tier_b_undoable_count": int(r_stats["tier_b_undoable_count"]),
            "tier_c_approved_count": int(a_stats["tier_c_approved_count"]),
            "tier_c_denied_count": int(a_stats["tier_c_denied_count"]),
            "tier_c_timeout_cancels": int(a_stats["tier_c_timeout_cancels"]),
            "tier_c_disconnect_aborts": int(a_stats["tier_c_disconnect_aborts"]),
            "tier_cap_rejections": int(r_stats["tier_cap_rejections"]),
            "undo_stack_depth": int(u_stats["undo_stack_depth"]),
            "undo_restorations_count": int(u_stats["undo_restorations_count"]),
            "undo_external_edit_guards": int(u_stats["undo_external_edit_guards"]),
            "wave3_router_dispatches": int(self._wave3_router_dispatches),
        }

    def get_wave4_heartbeat(self) -> Dict[str, Any]:
        """Returns all 13 exact live atomic Wave 4 YouTube Smart Engine telemetry counters."""
        return self.youtube_engine.stats()

    def get_wave45_heartbeat(self) -> Dict[str, Any]:
        """Returns all 14 exact live atomic Wave 4.5 Shortcut Turbo & Hygiene telemetry counters."""
        hygiene = self.continuity_engine.get_hygiene_stats()
        return self.shortcut_turbo.get_wave45_stats(
            transcript_tokens_stripped=int(hygiene.get("pc_transcript_tokens_stripped", 0)),
            memory_hygiene_drops=int(hygiene.get("pc_memory_hygiene_drops", 0)),
        )

    def get_wave5_heartbeat(self) -> Dict[str, Any]:
        """Returns all 15 exact live atomic Wave 5 Activity/Ritual/Watcher/Handoff telemetry counters."""
        a_stats = self.activity_sensor.stats()
        r_stats = self.ritual_bridge.stats()
        w_stats = self.task_watcher.stats()
        h_stats = self.handoff_engine.stats()
        return {
            "sky_wave5_ready": bool(self._sky_wave5_started),
            "pc_activity_snapshots_sent": int(a_stats["pc_activity_snapshots_sent"]),
            "pc_rituals_executed": int(r_stats["pc_rituals_executed"]),
            "pc_rituals_preflight_blocked": int(r_stats["pc_rituals_preflight_blocked"]),
            "pc_rituals_tier_c_blocked": int(r_stats["pc_rituals_tier_c_blocked"]),
            "pc_ritual_friction_skips": int(r_stats["pc_ritual_friction_skips"]),
            "pc_pattern_signals_emitted": int(r_stats["pc_pattern_signals_emitted"]),
            "pc_pattern_firewall_drops": int(r_stats["pc_pattern_firewall_drops"]),
            "task_watchers_armed": int(w_stats["task_watchers_armed"]),
            "task_watchers_fired": int(w_stats["task_watchers_fired"]),
            "task_watchers_cancelled": int(w_stats["task_watchers_cancelled"]),
            "handoff_teleports_pc_to_phone": int(h_stats["handoff_teleports_pc_to_phone"]),
            "handoff_teleports_phone_to_pc": int(h_stats["handoff_teleports_phone_to_pc"]),
            "handoff_youtube_timestamps": int(h_stats["handoff_youtube_timestamps"]),
            "wave5_router_dispatches": int(self._wave5_router_dispatches),
        }

    def _check_live_vision_privacy(self) -> Tuple[bool, str]:
        try:
            win = self.uia_engine.backend.get_foreground_window()
            title = str(getattr(win, "title", "") or "")
            proc = str(getattr(win, "process_name", "") or "")
            dec = self.privacy_firewall.evaluate_window(window_title=title, process_name=proc)
            return (not dec.allowed), str(dec.reason or "")
        except Exception:
            return False, ""

    def _browser_turbo_focus_ok(self) -> bool:
        """Guards BrowserTurbo batched steps against privacy-blocked or locked windows."""
        try:
            blocked, _ = self._check_live_vision_privacy()
            if blocked:
                return False
            snap = self.active_window_cache.get(force_refresh=False)
            title = str(getattr(snap, "window_title", "") or "")
            if title and any(tok in title.lower() for tok in ("bitwarden", "1password", "keepass", "netbanking", "upi", "otp")):
                return False
            return True
        except Exception:
            return False

    def _try_reset_abort_token_for_new_turn(self, *, require_no_active_chain: bool = False) -> Tuple[bool, str]:
        """Safely clears stale abort state only when kill-switch cooldown expired and no conflicting chain runs."""
        self.kill_switch.clear_abort_if_cooldown_expired()
        if self.kill_switch.is_aborted():
            return False, "KILL_SWITCH_ACTIVE"
        chain_active = getattr(self.cross_app_chainer, "is_chain_active", False) is True
        if chain_active:
            if require_no_active_chain:
                return False, "CHAIN_ALREADY_ACTIVE"
            return True, ""
        self.abort_token.reset()
        return True, ""

    def _route_pc_live_voice_tool(self, tool_name: str, args: Dict[str, Any]) -> Dict[str, Any]:
        """Real capability & Sky router for PC Live Voice (enforces TIER_C, Firewall, abort_token)."""
        clean_tool = str(tool_name or "").strip()
        clean_args = dict(args or {})
        if not clean_tool:
            return {"ok": False, "error": "EMPTY_TOOL_NAME"}
        if self.abort_token.is_cancelled() or self.kill_switch.is_aborted():
            return {"ok": False, "error": "ABORTED_BY_EPOCH", "tool": clean_tool}
        if clean_tool == "sky_browser_turbo":
            action = str(clean_args.get("action") or "navigate").strip().lower()
            try:
                if action == "navigate":
                    br = self.browser_turbo.execute_batched_navigate(
                        str(clean_args.get("url") or clean_args.get("query") or ""),
                        new_tab=bool(clean_args.get("new_tab", True)),
                        search_engine=str(clean_args.get("search_engine") or "google"),
                    )
                elif action == "find":
                    br = self.browser_turbo.execute_find_in_page(str(clean_args.get("query") or ""))
                elif action == "click":
                    br = self.browser_turbo.click_semantic_element(
                        str(clean_args.get("label") or ""),
                        confirmed=bool(clean_args.get("confirmed", False)),
                    )
                else:
                    br = self.browser_turbo.execute_tab_shortcut(action)
                return {
                    "ok": bool(br.ok),
                    "tool": clean_tool,
                    "tier": br.tier_used,
                    "message": br.message,
                    "needsConfirmation": bool(br.needs_confirmation),
                    "error": br.error,
                    "data": br.data,
                }
            except Exception as exc:
                return {"ok": False, "tool": clean_tool, "error": str(exc)}
        # Reverse PC -> Phone allowlisted bridge
        if clean_tool == "phone_capability_exec":
            return self.dispatch_phone_capability_exec(
                capability=str(clean_args.get("capability") or ""),
                args=clean_args.get("args") if isinstance(clean_args.get("args"), dict) else {},
            )
        # Sky-Mode Live Voice RPC Parity (no silent fallthrough to dispatch_capability)
        if clean_tool == "sky_uia_inspect":
            target_hwnd = clean_args.get("hwnd")
            url = str(clean_args.get("url") or "")
            raw_logical = bool(clean_args.get("rawIsLogical", clean_args.get("raw_is_logical", False)))
            try:
                snap = self.uia_engine.inspect_window(
                    int(target_hwnd) if target_hwnd is not None else None,
                    url,
                    raw_logical,
                )
                out = snap.to_dict()
                out["tool"] = clean_tool
                return out
            except Exception as exc:
                return {"ok": False, "tool": clean_tool, "error": str(exc)}
        if clean_tool == "sky_uia_act":
            try:
                target_hwnd = clean_args.get("hwnd")
                raw_node_id = clean_args.get("nodeId", clean_args.get("node_id"))
                query = str(clean_args.get("name") or clean_args.get("query") or "").strip().lower()
                action_name = str(clean_args.get("action") or clean_args.get("desired_action") or "invoke").strip()
                value_arg = clean_args.get("value")
                scroll_amt = int(clean_args.get("scroll_amount", clean_args.get("scrollAmount", 0)) or 0)
                snap = self.uia_engine.inspect_window(
                    int(target_hwnd) if target_hwnd is not None else None,
                    str(clean_args.get("url") or ""),
                    bool(clean_args.get("rawIsLogical", False)),
                )
                if not snap.ok:
                    out = snap.to_dict()
                    out["tool"] = clean_tool
                    return out
                matched_node = None
                if raw_node_id is not None:
                    nid = int(raw_node_id)
                    matched_node = next((n for n in snap.nodes if int(n.node_id) == nid), None)
                if matched_node is None and query:
                    matched_node = next((n for n in snap.nodes if query in (n.name or "").lower()), None)
                if matched_node is None:
                    return {"ok": False, "tool": clean_tool, "error": "UIA_NODE_NOT_FOUND"}
                act_res = self.uia_engine.execute_semantic_action(
                    target_hwnd=int(snap.hwnd),
                    node=matched_node,
                    desired_action=action_name,
                    value=str(value_arg) if value_arg is not None else None,
                    scroll_amount=scroll_amt,
                )
                return {
                    "ok": bool(act_res.ok),
                    "tool": clean_tool,
                    "patternUsed": act_res.pattern_used,
                    "fallbackNeeded": bool(act_res.fallback_needed),
                    "privacyBlocked": bool(act_res.privacy_blocked),
                    "elevatedBlocked": bool(act_res.elevated_blocked),
                    "error": act_res.error,
                    "message": act_res.message,
                    "data": act_res.data,
                }
            except Exception as exc:
                return {"ok": False, "tool": clean_tool, "error": str(exc)}
        if clean_tool == "sky_visual_spotlight":
            rect = clean_args.get("rect") if isinstance(clean_args.get("rect"), dict) else {"left": 100, "top": 100, "right": 260, "bottom": 160}
            spot = self.floating_overlay.show_visual_spotlight(
                rect=rect,
                label=str(clean_args.get("label") or clean_args.get("target_query") or ""),
                arrow_dir=str(clean_args.get("arrow_dir") or "down"),
                ttl_ms=int(clean_args.get("ttl_ms") or 6000),
                spotlight_id=str(clean_args.get("spotlight_id") or ""),
                dpi_scale=float(clean_args.get("dpi_scale") or 1.0),
                mode=str(clean_args.get("mode") or "auto_act"),
                task_epoch=int(clean_args.get("task_epoch") or clean_args.get("taskEpoch") or 0),
                coords_are_physical=bool(clean_args.get("coords_are_physical", clean_args.get("coordsArePhysical", False))),
            )
            return {"ok": True, "tool": clean_tool, "spotlight": spot}
        if clean_tool in ("sky_execute_chain", "sky_cross_app_chain"):
            allowed, block_reason = self._try_reset_abort_token_for_new_turn(require_no_active_chain=True)
            if not allowed:
                return {
                    "ok": False,
                    "tool": clean_tool,
                    "status": block_reason,
                    "error": block_reason,
                }
            api_key = str(clean_args.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            raw_steps = clean_args.get("steps")
            req_chain_id = clean_args.get("chainId") or clean_args.get("chain_id")
            coro = self.cross_app_chainer.execute_chain(
                goal=str(clean_args.get("goal") or ""),
                steps=raw_steps if isinstance(raw_steps, list) else None,
                initial_ui_context=str(clean_args.get("initialUiContext") or clean_args.get("initial_ui_context") or ""),
                api_key=api_key,
                max_allowed_tier=str(clean_args.get("maxAllowedTier") or clean_args.get("max_allowed_tier") or "TIER_C"),
                chain_id=req_chain_id,
                approval_timeout_sec=(
                    float(clean_args["approvalTimeoutSec"]) if clean_args.get("approvalTimeoutSec") is not None else None
                ),
            )
            try:
                try:
                    asyncio.get_running_loop()
                    running_here = True
                except RuntimeError:
                    running_here = False
                if not running_here:
                    chain_res = asyncio.run(coro)
                elif self._loop is not None and not self._loop.is_closed():
                    fut = asyncio.run_coroutine_threadsafe(coro, self._loop)
                    try:
                        chain_res = fut.result(timeout=12.0)
                    except TimeoutError:
                        return {
                            "ok": True,
                            "tool": clean_tool,
                            "status": "RUNNING_ASYNC",
                            "async": True,
                            "chainId": str(req_chain_id or self.cross_app_chainer.active_chain_id or ""),
                            "message": "Still working on that on the computer in the background.",
                        }
                else:
                    coro.close()
                    return {"ok": False, "tool": clean_tool, "error": "EVENT_LOOP_UNAVAILABLE"}
                out = chain_res.to_dict()
                out["tool"] = clean_tool
                return out
            except Exception as exc:
                return {"ok": False, "tool": clean_tool, "error": str(exc)}
        if clean_tool == "sky_abort_epoch":
            new_epoch = int(clean_args.get("task_epoch") or clean_args.get("taskEpoch") or 0)
            reason = str(clean_args.get("reason") or "LIVE_STEERING_ABORT")
            self.abort_token.cancel(reason=reason)
            pivot_snap = self.cross_app_chainer.abort_epoch(new_epoch, reason=reason)
            self.floating_overlay.clear_visual_spotlight_for_epoch(pivot_snap["taskEpoch"], reason=reason)
            self.live_vision_streamer.pause_to_idle()
            if self.pc_live_voice.state == "IDLE":
                self.floating_overlay.set_pill_state("idle")
            return {"ok": True, "tool": clean_tool, **pivot_snap}
        # Real Privacy Firewall check before dispatching OS actions
        try:
            blocked, reason = self._check_live_vision_privacy()
            if blocked and clean_tool not in ("sys_lock_screen", "media_mute_toggle", "audio_set_volume"):
                return {
                    "ok": False,
                    "tool": clean_tool,
                    "blockedBySafety": True,
                    "error": reason or "PRIVACY_FIREWALL_BLOCKED",
                }
        except Exception:
            pass
        res = dispatch_capability(self.exec_ctx, clean_tool, clean_args)
        out = res.to_dict()
        out["tool"] = clean_tool
        return out

    def dispatch_phone_capability_exec(
        self,
        capability: str,
        args: Optional[Dict[str, Any]] = None,
        *,
        ttl_sec: int = 30,
    ) -> Dict[str, Any]:
        """Emits an HMAC-authenticated reverse `PC -> Phone` allowlisted capability request over E2EE tunnel."""
        import secrets as _secrets
        clean_cap = str(capability or "").strip()
        if not clean_cap:
            return {"ok": False, "error": "MISSING_PHONE_CAPABILITY"}
        if not self._push_clients:
            return {"ok": False, "error": "PHONE_TUNNEL_OFFLINE", "message": "Paired Android phone tunnel is offline."}
        now_sec = int(time.time())
        nonce = _secrets.token_hex(8)
        payload = {
            "type": "phone_capability_exec",
            "capability": clean_cap,
            "args": dict(args or {}),
            "ts": now_sec,
            "ttlSec": min(30, max(5, int(ttl_sec))),
            "nonce": nonce,
        }
        payload_str = json.dumps(payload, separators=(",", ":"), sort_keys=True)
        req_id = f"p2ph_{nonce}"
        mac = sign_envelope_payload(self.config["token"], req_id, now_sec, payload_str)
        env = {
            "type": "phone_capability_exec",
            "requestId": req_id,
            "ts": now_sec,
            "nonce": nonce,
            "payload": payload_str,
            "hmac": mac,
        }
        try:
            self._on_wave5_push_event_sync(env)
            return {"ok": True, "requestId": req_id, "capability": clean_cap, "dispatched": True}
        except Exception as exc:
            return {"ok": False, "error": str(exc), "capability": clean_cap}

    def _on_pc_live_voice_state_change(self, next_state: str) -> None:
        st = str(next_state or "IDLE").strip().upper()
        if st == "IDLE":
            self.floating_overlay.set_pill_state("idle")
        elif st == "FOLLOW_UP_10S":
            self.floating_overlay.set_pill_state("listening", detail="Listening 10s...")
        elif st in ("CONTINUOUS_LIVE", "HOLD_PTT_RECORDING"):
            self.floating_overlay.set_pill_state("listening", detail="Listening...")
        elif st == "PROCESSING_AND_SPEAKING":
            self.floating_overlay.set_pill_state("speaking", detail="Speaking...")

    def _on_chainer_hud_update(self, msg: str, status: str) -> None:
        self.floating_overlay.update_hud(msg, status=status)
        st = str(status or "").strip().lower()
        if st in ("idle", "completed", "done", "cancelled", "aborted", "failed"):
            if self.pc_live_voice.state == "IDLE" and self.floating_overlay.active_visual_spotlight() is None:
                self.floating_overlay.set_pill_state("idle")
        elif st in ("running", "working", "planning", "verifying", "healing", "self_healing", "info"):
            if self.pc_live_voice.state == "IDLE":
                self.floating_overlay.set_pill_state("working", detail=msg or "Working...")

    def _on_pill_stop_abort_epoch(self, task_epoch: int, reason: str) -> None:
        rsn = str(reason or "PILL_STOP")
        self.abort_token.cancel(reason=rsn)
        try:
            self.cross_app_chainer.abort_epoch(int(task_epoch or 0), reason=rsn)
        except Exception:
            pass
        self.floating_overlay.clear_visual_spotlight(reason=rsn)
        self.live_vision_streamer.pause_to_idle()
        self.pc_live_voice.stop_to_idle(reason=rsn)
        self.wasapi_duck.restore_immediately()

    def _on_hotkey_tap_live_toggle(self) -> None:
        self.voice_arbitrator.claim_pc(reason="hotkey_ctrl_space_tap", explicit_user_action=True)
        next_state = self.pc_live_voice.on_hotkey_tap_toggle()
        if next_state == "IDLE":
            self.ptt_overlay.cancel_listening(reason="hotkey_tap_off")
        else:
            now = time.monotonic()
            self.ptt_overlay.on_hotkey_down(now_monotonic=now)
            self.ptt_overlay.on_hotkey_up(now_monotonic=now)

    def _on_hotkey_hold_ptt_active(self) -> None:
        self.voice_arbitrator.claim_pc(reason="hotkey_ctrl_space_hold", explicit_user_action=True)
        self.ptt_overlay.on_hotkey_down()
        self.pc_live_voice.on_hotkey_hold_ptt_active()

    def _on_hotkey_hold_ptt_release(self, _hold_ms: float) -> None:
        self.ptt_overlay.on_hotkey_up()
        self.pc_live_voice.on_hotkey_hold_ptt_release()

    def _on_wave6_emergency_stop(self) -> None:
        self.ptt_overlay.cancel_listening(reason="ESC_DOUBLE_TAP")
        self.live_vision_streamer.stop_immediately()
        self.pc_live_voice.stop_to_idle(reason="ESC_DOUBLE_TAP")
        self.wasapi_duck.restore_immediately()
        self.floating_overlay.clear_visual_spotlight()
        self._cancel_active_durable_jobs_sync(reason="double_esc")
        self.floating_overlay.flash_stopped(reason="double_esc")
        self.system_tray.set_status("Jovin — Stopped", status_key="stopped")

    def _on_durable_job_progress_sync(self, event: Dict[str, Any]) -> None:
        job = dict((event or {}).get("job") or {})
        jid = str(job.get("job_id") or "")
        st = str(job.get("status") or "").upper()
        msg = str(job.get("pending_question") or job.get("message") or job.get("goal") or "")
        if st == "RUNNING":
            label = msg or f"Job {jid}"
            self.floating_overlay.set_pill_state("working", detail=label)
            self.system_tray.set_status(f"Jovin — Running: {label[:40]}", status_key="running")
        elif st == "PAUSED_FOR_APPROVAL":
            self.floating_overlay.show_durable_job_approval(jid, msg or "Approve action?")
            self.system_tray.set_status("Jovin — Approval needed", status_key="running")
        elif st == "CANCELLED":
            self.floating_overlay.flash_stopped(reason=str(job.get("error_code") or "CANCELLED"))
            self.system_tray.set_status("Jovin — Stopped", status_key="stopped")
        elif st in ("COMPLETED", "FAILED"):
            if self.pc_live_voice.state == "IDLE":
                self.floating_overlay.set_pill_state("idle")
            self.system_tray.set_status("Jovin — Connected", status_key="connected", paused=self._paused_by_tray)
        loop = self._loop
        if loop is not None and not loop.is_closed() and self._push_clients and jid not in self._legacy_chain_job_ids:
            asyncio.run_coroutine_threadsafe(self._push_frame_to_push_clients(event), loop)

    def _on_pill_approve_durable_job(self, job_id: str) -> Dict[str, Any]:
        jid = str(job_id or "").strip()
        rec = self.durable_jobs.get_job(jid)
        if rec is None:
            return {"ok": False, "error": "JOB_NOT_FOUND"}
        loop = self._loop
        if loop is not None and not loop.is_closed():
            payload = {
                "type": "rpc_request",
                "method": "job_approve",
                "jobId": jid,
                "decision": "APPROVED",
            }
            asyncio.run_coroutine_threadsafe(
                self._handle_rpc_request(f"pill_ok_{jid}", payload),
                loop,
            )
            return {"ok": True, "jobId": jid, "dispatched": True}
        updated = self.durable_jobs.transition_status(jid, "QUEUED", message="Approved via Glass Pill.")
        return {"ok": True, "jobId": jid, "job": updated.to_dict() if updated else None}

    def _on_pill_cancel_durable_job(self, job_id: str, reason: str = "GLASS_PILL_CANCEL") -> Dict[str, Any]:
        jid = str(job_id or "").strip()
        loop = self._loop
        if loop is not None and not loop.is_closed():
            asyncio.run_coroutine_threadsafe(self.durable_jobs.cancel_job(jid, reason=reason), loop)
            return {"ok": True, "jobId": jid, "dispatched": True}
        rec = self.durable_jobs.transition_status(jid, "CANCELLED", error_code=reason, message="Cancelled via Glass Pill.")
        return {"ok": rec is not None, "jobId": jid}

    def _cancel_active_durable_jobs_sync(self, reason: str = "double_esc") -> int:
        active = self.durable_jobs.list_jobs(limit=50)
        targets = [j.job_id for j in active if j.status in ("QUEUED", "RUNNING", "PAUSED_FOR_APPROVAL")]
        loop = self._loop
        for jid in targets:
            if loop is not None and not loop.is_closed():
                asyncio.run_coroutine_threadsafe(self.durable_jobs.cancel_job(jid, reason=reason), loop)
            else:
                self.durable_jobs.transition_status(jid, "CANCELLED", error_code=reason, message="Cancelled by emergency kill switch.")
        return len(targets)

    def show_pairing_qr_popup(self) -> Dict[str, Any]:
        primary_ip = get_local_lan_ips()[0]
        uri = build_pairing_uri(self.config, primary_ip=primary_ip)
        return self.floating_overlay.show_pairing_qr(
            pair_uri=uri,
            cert_pin=str(self.config.get("certPin") or ""),
            device_name=str(self.config.get("deviceName") or "Windows PC"),
        )

    def open_chrome_for_cdp(self) -> Dict[str, Any]:
        return launch_chrome_for_jovin_cdp(self._data_dir, port=9222)

    def update_walkie_talkie_hotkey(self, combo: str) -> Dict[str, Any]:
        ok, ordered, err = validate_hotkey_combo(combo)
        if not ok:
            return {"ok": False, "error": err}
        self.hotkey_hub.set_summon_combo(ordered)
        self.ui_preferences.walkie_talkie_hotkey = "+".join(ordered)
        save_ui_preferences(self._data_dir, self.ui_preferences)
        self.system_tray.set_status(
            f"Jovin — Ready ({self.ui_preferences.walkie_talkie_hotkey})",
            status_key="connected",
            paused=self._paused_by_tray,
        )
        return {"ok": True, "hotkey": self.ui_preferences.walkie_talkie_hotkey}

    def toggle_paused(self) -> bool:
        self._paused_by_tray = not self._paused_by_tray
        self.ui_preferences.paused = self._paused_by_tray
        save_ui_preferences(self._data_dir, self.ui_preferences)
        if self._paused_by_tray:
            self.pc_live_voice.stop_to_idle(reason="tray_paused")
            self.floating_overlay.set_pill_state("idle")
            self.system_tray.set_status("Jovin — Paused", status_key="paused", paused=True)
        else:
            self.system_tray.set_status("Jovin — Connected", status_key="connected", paused=False)
        return self._paused_by_tray

    def _open_logs_folder(self) -> None:
        logs_dir = self._data_dir / "logs"
        logs_dir.mkdir(parents=True, exist_ok=True)
        if sys.platform == "win32":
            try:
                os.startfile(str(logs_dir))  # type: ignore[attr-defined]
            except OSError:
                pass

    def _request_daemon_restart(self) -> None:
        self._restart_requested = True
        self._request_daemon_quit()

    def _request_daemon_quit(self) -> None:
        cb = self._shutdown_callback
        if callable(cb):
            cb()

    def build_daemon_hello(self) -> Dict[str, Any]:
        return {
            "type": "daemon_hello",
            "daemon_version": DAEMON_VERSION,
            "sky_schema_version": SKY_SCHEMA_VERSION,
            "capabilities_sky": list(SKY_CAPABILITIES_18),
            "api_key_fingerprint_sha256": self.secure_key_vault.get_fingerprint(),
            "api_key_configured": self.secure_key_vault.is_configured(),
            "pc_voice_ready": self.pc_live_voice.is_ready(),
            "timestamp_ms": int(time.time() * 1000),
        }

    def get_wave6_heartbeat(self) -> Dict[str, Any]:
        """17 atomic Wave 6 counters + 7 Stage 6A latency metrics (strictly additive!)."""
        kv = self.secure_key_vault.stats()
        lv = self.pc_live_voice.stats()
        vis = self.live_vision_streamer.stats()
        dk = self.wasapi_duck.stats()
        va = self.voice_arbitrator.stats()
        return {
            # 17 atomic Wave 6 counters
            "sky_wave6_ready": bool(self._sky_wave6_started),
            "api_key_syncs_received": int(kv["api_key_syncs_received"]),
            "api_key_revocations": int(kv["api_key_revocations"]),
            "pc_live_tap_toggles": int(lv["pc_live_tap_toggles"]),
            "pc_live_hold_ptt_sessions": int(lv["pc_live_hold_ptt_sessions"]),
            "pc_live_follow_up_opens": int(lv["pc_live_follow_up_opens"]),
            "pc_live_follow_up_dismissals": int(lv["pc_live_follow_up_dismissals"]),
            "pc_live_turn_epoch_flushes": int(lv["pc_live_turn_epoch_flushes"]),
            "pc_live_self_echo_blocks": int(lv["pc_live_self_echo_blocks"]),
            "pc_live_vision_frames_sent": int(vis["pc_live_vision_frames_sent"]),
            "pc_live_vision_privacy_blanks": int(vis["pc_live_vision_privacy_blanks"]),
            "visual_spotlights_shown": int(self.floating_overlay.visual_spotlights_shown()),
            "pc_wasapi_ducks_applied": int(dk["pc_wasapi_ducks_applied"]),
            "pc_wasapi_restores_completed": int(dk["pc_wasapi_restores_completed"]),
            "voice_endpoint_handoffs_to_pc": int(va["voice_endpoint_handoffs_to_pc"]),
            "voice_endpoint_handoffs_to_phone": int(va["voice_endpoint_handoffs_to_phone"]),
            "voice_endpoint_disconnect_failovers": int(va["voice_endpoint_disconnect_failovers"]),
            # 7 Stage 6A latency & hygiene metrics
            "last_barge_in_local_flush_ms": lv["last_barge_in_local_flush_ms"],
            "last_barge_in_server_interrupt_ms": lv["last_barge_in_server_interrupt_ms"],
            "last_turn_ttft_ms": lv["last_turn_ttft_ms"],
            "max_turn_ttft_ms": lv["max_turn_ttft_ms"],
            "context_compression_active": bool(lv["context_compression_active"]),
            "playback_queue_depth_ms": lv["playback_queue_depth_ms"],
            "whispers_suppressed_dedup": int(lv["whispers_suppressed_dedup"]),
        }

    def get_combined_sky_heartbeat(self) -> Dict[str, Any]:
        combined = dict(self.get_runtime_heartbeat())
        combined.update(self.get_wave2_heartbeat())
        combined.update(self.get_wave3_heartbeat())
        combined.update(self.get_wave4_heartbeat())
        combined.update(self.get_wave45_heartbeat())
        combined.update(self.get_wave5_heartbeat())
        return combined

    def _execute_unified_undo_sync(self, force: bool = False, force_exdev: bool = False) -> Dict[str, Any]:
        """Single unified undo entry point shared by HUD button, `sky_undo_last`, and `sky_undo_last_action`."""
        top = self.unified_undo_stack.peek_latest()
        if top is not None and top.kind in ("text_uia", "text_clipboard") and not force_exdev:
            return self.transform_service.undo_last(force=force)
        return self.unified_undo_stack.undo_last(
            force=force,
            force_exdev=force_exdev,
            uia_backend=getattr(self.uia_engine, "backend", None),
            clipboard_backend=self.transform_service.clipboard_backend,
            input_backend=self.transform_service.input_backend,
            active_hwnd_fn=self.floating_overlay.backend.get_active_hwnd,
            is_window_valid_fn=self.floating_overlay.backend.is_window_valid,
            restore_clipboard_fn=self.transform_service._restore_clipboard_safely,
            open_clipboard_fn=self.transform_service._open_clipboard_with_retry,
        )

    def _on_approval_request_phone_push_sync(self, wire_payload: Dict[str, Any]) -> None:
        loop = self._loop
        if loop is None or loop.is_closed() or not self._push_clients:
            return
        asyncio.run_coroutine_threadsafe(self._push_frame_to_push_clients(wire_payload), loop)

    async def _push_frame_to_push_clients(self, payload_obj: Dict[str, Any]) -> int:
        raw = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=False)
        delivered = 0
        for cli in list(self._push_clients):
            if await self._safe_send_raw(cli, raw):
                delivered += 1
        return delivered

    async def _safe_send_raw(self, ws: Any, raw_text: str) -> bool:
        lock = self._client_send_locks.setdefault(ws, asyncio.Lock())
        try:
            async with lock:
                await ws.send(raw_text)
            return True
        except Exception as exc:
            LOGGER.debug("Safe WS send skipped (client closed/disconnected): %s", exc)
            self._push_clients.discard(ws)
            return False

    async def _safe_send_json(self, ws: Any, payload_obj: Dict[str, Any]) -> bool:
        raw = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=False)
        return await self._safe_send_raw(ws, raw)

    def _on_sky_summon_from_hotkey(self) -> None:
        hud_ctx = self.continuity_engine.build_sky_hud_context()
        self.floating_overlay.show(action_kind="summon", hud_context=hud_ctx)

    def _on_wave5_push_event_sync(self, wire_payload: Dict[str, Any]) -> None:
        loop = self._loop
        if loop is None or loop.is_closed() or not self._push_clients:
            return
        asyncio.run_coroutine_threadsafe(self._push_frame_to_push_clients(wire_payload), loop)

    def _on_wave5_event_or_outbox_sync(self, wire_payload: Dict[str, Any]) -> None:
        if self._push_clients and self._loop is not None and not self._loop.is_closed():
            asyncio.run_coroutine_threadsafe(self._push_frame_to_push_clients(wire_payload), self._loop)
        else:
            self.handoff_engine.enqueue_outbox_event(wire_payload)

    async def _on_sky_kill_switch_timeline(self, reason: str) -> None:
        self.task_watcher.cancel_all(reason=reason)
        await self.ritual_bridge.cancel_all_tasks()
        self.handoff_engine.cancel_active_transfers()
        if self._push_clients:
            await self._push_frame_to_push_clients(
                {
                    "type": "kill_switch_triggered",
                    "source": "pc_hotkey",
                    "reason": str(reason or "ESC_DOUBLE_TAP"),
                    "timestamp_ms": int(time.time() * 1000),
                }
            )
        await self._emit_wave2_pc_action(
            summary=f"kill_switch_triggered ({reason})",
            code_name="kill_switch_triggered",
            status="aborted",
            flush_now=True,
        )

    async def _emit_wave2_pc_action(
        self,
        summary: str,
        code_name: str,
        status: str = "ok",
        capability_id: str = "sky_wave2",
        flush_now: bool = False,
    ) -> Dict[str, Any]:
        """
        Records a firewall-scrubbed Wave 2 `pc_action` event into the Unified Timeline while
        STRICTLY preserving `bond_stage`, `bond_score`, `roast_tolerance`, `neuro_state`, and
        `living_vaults`. Queues for ordered post-reply push on `supportsPush` clients so RPC
        responses are never interleaved behind unsolicited `one_soul_sync` frames.
        """
        pkt = self.continuity_engine.record_pc_action(
            summary=summary,
            capability_id=capability_id,
            code_name=code_name,
            status=status,
        )
        self.one_soul_state = self.continuity_engine.export_legacy_one_soul_dict()
        if flush_now and self._push_clients:
            await self._flush_continuity_outbox_to_clients(target_clients=list(self._push_clients))
        return pkt

    async def _flush_continuity_outbox_to_clients(self, target_clients: Optional[Sequence[Any]] = None) -> int:
        clients = list(target_clients) if target_clients is not None else list(self._push_clients)
        if not clients:
            return 0

        async def _send_pkt(pkt: Dict[str, Any]) -> bool:
            raw = json.dumps(pkt, separators=(",", ":"), ensure_ascii=False)
            delivered = 0
            for cli in list(clients):
                if await self._safe_send_raw(cli, raw):
                    delivered += 1
            return delivered > 0

        return await self.continuity_engine.flush_outbox_async(_send_pkt)

    async def record_pc_turn_and_sync(
        self,
        role: str,
        text: str,
        active_topic: str = "",
        mood: Optional[str] = None,
        active_language: Optional[str] = None,
        active_register: Optional[str] = None,
        self_correction: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Records a local PC conversation turn and pushes/queues a scrubbed `one_soul_sync` packet immediately."""
        pkt = self.continuity_engine.record_pc_turn(
            role=role,
            text=text,
            active_topic=active_topic,
            mood=mood,
            active_language=active_language,
            active_register=active_register,
            self_correction=self_correction,
        )
        self.one_soul_state = self.continuity_engine.export_legacy_one_soul_dict()
        self.ptt_overlay.apply_one_soul_state(
            language_mode=str(self.one_soul_state.get("languageMode") or "auto"),
            active_register=str(self.one_soul_state.get("activeRegister") or "HINGLISH"),
            mood_label=str(self.one_soul_state.get("moodLabel") or "Steady"),
        )
        await self._flush_continuity_outbox_to_clients(
            target_clients=list(self._push_clients) if self._push_clients else list(self._active_clients)
        )
        self.handoff_engine.schedule_live_delta_push(immediate=True)
        return pkt

    # ------------------------------------------------------------------
    # Kill-Switch Outbound Signed WSS Push
    # ------------------------------------------------------------------

    def _on_kill_switch_triggered_sync(self, event: KillSwitchEvent) -> None:
        self._cancel_active_durable_jobs_sync(reason=event.reason)
        self.floating_overlay.flash_stopped(reason=event.reason)
        self.system_tray.set_status("Jovin — Stopped", status_key="stopped")
        loop = self._loop
        if loop is None or loop.is_closed():
            return
        asyncio.run_coroutine_threadsafe(self._broadcast_kill_switch_event(event), loop)

    async def _broadcast_kill_switch_event(self, event: KillSwitchEvent) -> None:
        event_id = f"ks_{secrets.token_hex(6)}"
        ts = int(time.time())
        payload_str = f"{event.reason}|{event.detail}"
        mac = sign_envelope_payload(self.config["token"], event_id, ts, payload_str)
        frame = json.dumps(
            {
                "type": "KILL_SWITCH_TRIGGERED",
                "eventId": event_id,
                "ts": ts,
                "reason": event.reason,
                "detail": event.detail,
                "payload": payload_str,
                "hmac": mac,
                "terminatedPids": list(event.terminated_pids),
            },
            separators=(",", ":"),
        )
        for client in list(self._active_clients):
            try:
                await client.send(frame)
            except Exception:
                pass

    # ------------------------------------------------------------------
    # WSS Connection Session (Mutual HMAC-SHA256 Handshake + Signed RPCs)
    # ------------------------------------------------------------------

    async def _handle_websockets_client(self, ws: Any) -> None:
        await self._serve_authenticated_session(ws)

    async def _handle_stdlib_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        peer = writer.get_extra_info("peername")
        client_ip = str(peer[0]) if isinstance(peer, tuple) and peer else "unknown"
        if self._auth_rate_limiter.is_locked(client_ip):
            writer.write(b"HTTP/1.1 429 Too Many Requests\r\nConnection: close\r\n\r\n")
            await writer.drain()
            writer.close()
            return
        if len(self._active_clients) >= self._max_ws_clients:
            writer.write(b"HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\n\r\n")
            await writer.drain()
            writer.close()
            return
        conn = await perform_rfc6455_server_handshake(reader, writer, max_size=self._max_ws_payload_bytes)
        if conn is None:
            return
        await self._serve_authenticated_session(conn)

    async def _serve_authenticated_session(self, ws: Any) -> None:
        device_id = self.config["deviceId"]
        token = self.config["token"]
        authenticated = False
        supports_push = False
        session_tasks: Set[asyncio.Task[Any]] = set()
        remote = getattr(ws, "remote_address", None)
        if remote is None and hasattr(ws, "writer"):
            remote = ws.writer.get_extra_info("peername")
        client_ip = str(remote[0]) if isinstance(remote, tuple) and remote else "unknown"

        try:
            if self._auth_rate_limiter.is_locked(client_ip):
                await ws.close(4003, "Rate limit exceeded")
                return
            if len(self._active_clients) >= self._max_ws_clients:
                await ws.close(1013, "Server busy")
                return

            # Step 1: Receive auth_hello
            raw_hello = await asyncio.wait_for(ws.recv(), timeout=DEFAULT_OPEN_HANDSHAKE_TIMEOUT_SEC)
            if not raw_hello:
                return
            hello = json.loads(raw_hello)
            if not isinstance(hello, dict) or hello.get("type") != "auth_hello":
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4001, "Expected auth_hello")
                return
            if not constant_time_token_equals(str(hello.get("deviceId") or "").strip(), device_id):
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4003, "Unknown deviceId")
                return
            client_nonce = str(hello.get("clientNonce") or "").strip()
            if len(client_nonce) < 16:
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4001, "Invalid clientNonce")
                return
            supports_push = bool(
                hello.get("supportsPush")
                or hello.get("supportsOneSoulPush")
                or hello.get("supportsUnsolicitedContinuity")
            )
            supports_wave6_push = bool(
                hello.get("supportsWave6Push")
                or hello.get("supportsDaemonHelloPush")
                or hello.get("skySchemaVersion")
            )

            # Step 2: Send signed auth_challenge
            server_nonce = secrets.token_hex(16)
            server_ts = int(time.time())
            server_mac = compute_handshake_mac(
                token=token,
                role="server",
                device_id=device_id,
                client_nonce=client_nonce,
                server_nonce=server_nonce,
                epoch_sec=server_ts,
            )
            await ws.send(
                json.dumps(
                    {
                        "type": "auth_challenge",
                        "serverNonce": server_nonce,
                        "ts": server_ts,
                        "serverMac": server_mac,
                    },
                    separators=(",", ":"),
                )
            )

            # Step 3: Verify client's mutual auth_response (<= 30s skew + non-replayed nonce)
            raw_resp = await asyncio.wait_for(ws.recv(), timeout=DEFAULT_OPEN_HANDSHAKE_TIMEOUT_SEC)
            if not raw_resp:
                return
            resp = json.loads(raw_resp)
            if not isinstance(resp, dict) or resp.get("type") != "auth_response":
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4001, "Expected auth_response")
                return
            try:
                client_ts = int(resp.get("ts") or 0)
            except (TypeError, ValueError):
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4003, "Invalid handshake timestamp")
                return
            now_sec = int(time.time())
            if abs(now_sec - client_ts) > MAX_ANTI_REPLAY_SKEW_SEC:
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4003, "Handshake timestamp expired")
                return
            if not constant_time_token_equals(str(resp.get("serverNonce") or ""), server_nonce) or not constant_time_token_equals(str(resp.get("clientNonce") or ""), client_nonce):
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4003, "Nonce mismatch")
                return
            provided_mac = str(resp.get("clientMac") or "").strip().lower()
            expected_mac = compute_handshake_mac(
                token=token,
                role="client",
                device_id=device_id,
                client_nonce=client_nonce,
                server_nonce=server_nonce,
                epoch_sec=client_ts,
            )
            if not hmac.compare_digest(expected_mac, provided_mac):
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4003, "Invalid client HMAC")
                return
            if not self.replay_cache.consume(f"ws|client|{client_nonce}|{server_nonce}|{client_ts}", now_sec):
                self._auth_rate_limiter.record_failure(client_ip)
                await ws.close(4003, "Replayed handshake rejected")
                return

            # Step 4: Send auth_ok + record connect-time One-Soul snapshot request
            self._auth_rate_limiter.record_success(client_ip)
            authenticated = True
            self._active_clients.add(ws)
            if supports_push:
                self._push_clients.add(ws)
            req_snapshot_pkt = self.continuity_engine.mark_connect_snapshot_requested()
            daemon_hello_pkt = self.build_daemon_hello()
            await ws.send(
                json.dumps(
                    {
                        "type": "auth_ok",
                        "deviceId": device_id,
                        "deviceName": self.config["deviceName"],
                        "protocolVersion": "v5.6",
                        "skySchemaVersion": SKY_SCHEMA_VERSION,
                        "capabilitiesCount": len(CAPABILITY_SPECS),
                        "killSwitchKey": self.kill_switch.trigger_key,
                        "request_one_soul_snapshot": True,
                        "requestOneSoulSnapshot": True,
                        "oneSoulSnapshotRequest": req_snapshot_pkt,
                        "oneSoulRevision": int(self.continuity_engine.runtime_stats()["one_soul_revision"]),
                        "daemonHello": daemon_hello_pkt,
                    },
                    separators=(",", ":"),
                )
            )
            if supports_push:
                await ws.send(json.dumps(req_snapshot_pkt, separators=(",", ":")))
                if supports_wave6_push:
                    await ws.send(json.dumps(daemon_hello_pkt, separators=(",", ":")))
                await self._flush_continuity_outbox_to_clients(target_clients=[ws])
                self.handoff_engine.flush_outbox()

            # Step 5: Process authenticated signed RPC & Delta Sync envelopes
            # Long-running Wave 3 chains and approval waits run as tracked background tasks
            # so `ws.recv()` stays free for same-socket `sky_approval_response` & `sky_cancel_active_chain`!
            self._client_send_locks.setdefault(ws, asyncio.Lock())

            while True:
                raw_msg = await ws.recv()
                if raw_msg is None:
                    break
                if isinstance(raw_msg, bytes):
                    raw_msg = raw_msg.decode("utf-8", errors="ignore")

                # Peek only to decide whether to run on a detached background task after full HMAC verification
                verified_env = self._verify_and_parse_envelope(raw_msg)
                if isinstance(verified_env, dict) and verified_env.get("type") == "rpc_response":
                    await self._safe_send_json(ws, verified_env)
                    continue

                v_type, v_req_id, v_payload = verified_env
                v_method = str(v_payload.get("method") or "") if v_type == "rpc_request" else ""
                is_deferred = (
                    v_type == "rpc_request"
                    and (
                        v_method in ("sky_execute_chain", "sky_cross_app_chain")
                        or (
                            v_method == "sky_overlay_command"
                            and str(v_payload.get("action") or "").strip().lower() == "request_approval"
                        )
                    )
                )
                is_disconnect_survivable = v_method in ("sky_execute_chain", "sky_cross_app_chain")
                if is_deferred:
                    async def _run_verified_deferred(
                        _req_id: str = v_req_id,
                        _payload: Dict[str, Any] = v_payload,
                        _method: str = v_method,
                    ) -> None:
                        try:
                            reply_obj = await self._handle_rpc_request(_req_id, _payload)
                            sent = await self._safe_send_json(ws, reply_obj)
                            if not sent:
                                LOGGER.debug(
                                    "Deferred rpc_response (%s / %s) buffered in outbox after WS disconnect.",
                                    _method,
                                    _req_id,
                                )
                                try:
                                    self.continuity_engine.record_pc_action(
                                        summary=f"Completed {_method} while phone disconnected (status={reply_obj.get('status') or reply_obj.get('ok')})",
                                        capability_id="sky_wave5b1",
                                        code_name=_method,
                                        status="ok" if reply_obj.get("ok") else str(reply_obj.get("status") or "error"),
                                    )
                                except Exception:
                                    pass
                            if supports_push and self.continuity_engine.outbox_depth() > 0 and ws in self._push_clients:
                                await self._flush_continuity_outbox_to_clients(target_clients=[ws])
                        except asyncio.CancelledError:
                            raise
                        except Exception as exc:
                            LOGGER.debug("Deferred RPC (%s) failed: %s", _method, redact_secrets(exc))

                    task = asyncio.create_task(_run_verified_deferred())
                    # Disconnect-survivable chains live strictly on daemon-scoped `_background_chain_tasks`
                    # so Android screen-off/Doze/network handoffs NEVER kill running workflows!
                    if not is_disconnect_survivable:
                        session_tasks.add(task)
                    self._background_chain_tasks.add(task)

                    def _cleanup_task(done_task: asyncio.Task[Any]) -> None:
                        session_tasks.discard(done_task)
                        self._background_chain_tasks.discard(done_task)

                    task.add_done_callback(_cleanup_task)
                    continue

                reply = await self._dispatch_verified_envelope(v_type, v_req_id, v_payload)
                if reply is not None:
                    await self._safe_send_json(ws, reply)
                if supports_push and self.continuity_engine.outbox_depth() > 0:
                    await self._flush_continuity_outbox_to_clients(target_clients=[ws])
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            LOGGER.debug("WSS session ended: %s", redact_secrets(exc))
        finally:
            if authenticated:
                self._active_clients.discard(ws)
                was_push = ws in self._push_clients
                self._push_clients.discard(ws)
                self._client_send_locks.pop(ws, None)
                if was_push:
                    self.approval_coordinator.on_tunnel_disconnected()
            for task in list(session_tasks):
                if not task.done():
                    task.cancel()
            pending_session = list(session_tasks)
            if pending_session:
                await asyncio.gather(*pending_session, return_exceptions=True)
            try:
                await ws.close()
            except Exception:
                pass

    def _verify_and_parse_envelope(self, raw_msg: str) -> Any:
        if not validate_payload_size(len(raw_msg.encode("utf-8", errors="ignore")), self._max_ws_payload_bytes):
            return {"type": "rpc_response", "requestId": "", "ok": False, "error": "PAYLOAD_TOO_LARGE"}
        try:
            env = json.loads(raw_msg)
        except Exception:
            return {"type": "rpc_response", "requestId": "", "ok": False, "error": "MALFORMED_JSON"}
        if not isinstance(env, dict):
            return {"type": "rpc_response", "requestId": "", "ok": False, "error": "MALFORMED_ENVELOPE"}

        msg_type = str(env.get("type") or "")
        req_id = str(env.get("requestId") or "")
        try:
            ts = int(env.get("ts") or 0)
        except (TypeError, ValueError):
            return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "INVALID_TIMESTAMP"}
        payload_str = str(env.get("payload") or "")
        provided_hmac = str(env.get("hmac") or "").strip().lower()
        now_sec = int(time.time())

        if abs(now_sec - ts) > MAX_ANTI_REPLAY_SKEW_SEC:
            return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "REPLAY_TIMESTAMP_EXPIRED"}
        expected_hmac = sign_envelope_payload(self.config["token"], req_id, ts, payload_str)
        if not hmac.compare_digest(expected_hmac, provided_hmac):
            return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "INVALID_ENVELOPE_HMAC"}
        if not self.replay_cache.consume(f"env|{req_id}|{ts}", now_sec):
            return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "REPLAYED_ENVELOPE"}

        try:
            payload = json.loads(payload_str) if payload_str else {}
        except Exception:
            return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "INVALID_PAYLOAD_JSON"}
        if not isinstance(payload, dict):
            return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "INVALID_PAYLOAD_JSON"}

        # Any authenticated signed envelope refreshes the Dead-Man's Switch heartbeat
        self.dead_man_switch.record_heartbeat()
        return (msg_type, req_id, payload)

    async def _dispatch_verified_envelope(self, msg_type: str, req_id: str, payload: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        if msg_type == "sync_request":
            return self._handle_delta_sync(req_id, payload)
        if msg_type == "one_soul_sync":
            return self._handle_one_soul_sync(req_id, payload)
        # Dedicated E2EE control-channel handlers BEFORE generic text scrubbing (never corrupt keys!)
        if msg_type == "api_key_sync":
            ok, ack = self.secure_key_vault.apply_synced_key(
                api_key=str(payload.get("api_key") or ""),
                key_fingerprint_sha256=str(payload.get("key_fingerprint_sha256") or ""),
                e2ee_verified=True,
                pc_voice_ready=self.pc_live_voice.is_ready(),
            )
            self.voice_arbitrator.set_pc_voice_ready(self.pc_live_voice.is_ready())
            ack["requestId"] = req_id
            ack["ok"] = ok
            return ack
        if msg_type == "api_key_revoke":
            ack = self.secure_key_vault.revoke(reason=str(payload.get("reason") or "remote_revoke"))
            self.voice_arbitrator.set_pc_voice_ready(False)
            ack["requestId"] = req_id
            ack["ok"] = True
            return ack
        if msg_type in ("voice_endpoint_claim", "voice_endpoint_release", "voice_endpoint_handoff"):
            applied = self.voice_arbitrator.apply_remote_envelope({**payload, "type": msg_type})
            return {
                "type": "voice_endpoint_handoff",
                "requestId": req_id,
                "ok": applied,
                **self.voice_arbitrator.snapshot(),
            }
        if msg_type == "phone_capability_result":
            cap = str(payload.get("capability") or "")
            ok_flag = bool(payload.get("ok", False))
            status = "ok" if ok_flag else str(payload.get("error") or payload.get("status") or "error")
            msg_summary = str(payload.get("message") or f"phone:{cap}:{status}")
            try:
                self.continuity_engine.record_pc_action(
                    summary=msg_summary,
                    capability_id="phone_capability_exec",
                    code_name=cap,
                    status=status,
                )
            except Exception:
                pass
            return None
        if msg_type == "rpc_request":
            return await self._handle_rpc_request(req_id, payload)
        return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": f"UNKNOWN_TYPE:{msg_type}"}

    async def _process_signed_envelope(self, raw_msg: str) -> Optional[Dict[str, Any]]:
        verified = self._verify_and_parse_envelope(raw_msg)
        if isinstance(verified, dict):
            return verified
        msg_type, req_id, payload = verified
        return await self._dispatch_verified_envelope(msg_type, req_id, payload)

    async def _handle_rpc_request(self, req_id: str, payload: Dict[str, Any]) -> Dict[str, Any]:
        method = str(payload.get("method") or "")

        if method == "kill_switch/trigger":
            reason = str(payload.get("reason") or "REMOTE_PHONE_KILL")
            ev = self.kill_switch.trigger_remote_kill(reason=reason)
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "killedByUser": True,
                "message": f"PC Kill-Switch engaged ({ev.reason}).",
                "event": ev.to_wire_dict(),
            }

        if method == "kill_switch/config":
            key_name = str(payload.get("triggerKey") or "Escape")
            try:
                updated = self.kill_switch.set_trigger_key(key_name)
                self.config["killSwitchKey"] = updated
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": True,
                    "message": f"Updated PC Kill-Switch trigger key to {updated}.",
                    "triggerKey": updated,
                }
            except ValueError as exc:
                return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": str(exc)}

        if method == "tools/list":
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "count": len(CAPABILITY_SPECS),
                "capabilities": [
                    {
                        "id": s.id,
                        "codeName": s.code_name,
                        "domain": s.domain,
                        "riskTier": s.risk_tier,
                        "reversible": s.reversible,
                    }
                    for s in CAPABILITY_SPECS
                ],
                "skySchemaVersion": SKY_SCHEMA_VERSION,
                "skyCapabilitiesCount": len(SKY_CAPABILITIES_18),
                "skyCapabilities": list(SKY_CAPABILITIES_18),
            }

        if method == "tools/batch":
            steps = payload.get("steps") or []
            results: List[Dict[str, Any]] = []
            for step in steps:
                cap_key = str(step.get("capabilityId") or step.get("codeName") or "")
                args = step.get("arguments") if isinstance(step.get("arguments"), dict) else {}
                res = await asyncio.to_thread(dispatch_capability, self.exec_ctx, cap_key, args)
                results.append(res.to_dict())
                if res.killed_by_user:
                    return {
                        "type": "rpc_response",
                        "requestId": req_id,
                        "ok": False,
                        "killedByUser": True,
                        "results": results,
                        "error": res.error or "ABORTED_BY_KILL_SWITCH",
                    }
                if not res.ok:
                    break
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": all(r.get("ok") for r in results),
                "results": results,
            }

        if method == "tools/call":
            cap_key = str(payload.get("capabilityId") or payload.get("codeName") or "")
            args = payload.get("arguments") if isinstance(payload.get("arguments"), dict) else {}
            self.dead_man_switch.set_automation_active(True)
            try:
                res = await asyncio.to_thread(dispatch_capability, self.exec_ctx, cap_key, args)
            finally:
                self.dead_man_switch.set_automation_active(False)
            self.continuity_engine.record_pc_action(
                summary=res.message or f"Ran {cap_key}",
                capability_id=cap_key,
                code_name=str(getattr(res, "code_name", "") or ""),
                status="ok" if res.ok else (res.error or "error"),
            )
            if (
                not res.ok
                and str(getattr(res, "code_name", "") or cap_key).lower() in ("browser_search_web", "web_search")
                and any(tok in str(res.error or "").upper() for tok in ("429", "RATE_LIMIT", "RESOURCE_EXHAUSTED"))
            ):
                self.pending_retry_queue.enqueue_if_allowed(
                    kind="web_search",
                    query=str(args.get("query") or ""),
                    cooldown_delay_sec=float(args.get("retryDelaySec") or 15.0),
                    loop=self._loop,
                    callback=self._on_pending_retry_due,
                )
            self.one_soul_state = self.continuity_engine.export_legacy_one_soul_dict()
            out = res.to_dict()
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            return out

        if method == "v6/status":
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "daemonVersion": DAEMON_VERSION,
                "capabilitiesCount": len(CAPABILITY_SPECS),
                "v6ModulesCount": len(V6_SUPERPOWER_MODULES),
                "pttOverlay": self.ptt_overlay.snapshot.to_dict(),
                "displayTopology": self.display_mapper.describe_topology(),
                "audioShield": self.audio_shield.stats(),
                "contextSensor": self.context_sensor.inspect().to_dict(),
                "smartClipboard": self.smart_clipboard.stats(),
                "healthGuardian": self.health_guardian.evaluate(),
                "deadManSwitch": self.dead_man_switch.status(),
                "oneSoulState": dict(self.one_soul_state),
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
                "skyWave2Heartbeat": self.get_wave2_heartbeat(),
                "skyWave3Heartbeat": self.get_wave3_heartbeat(),
                "skyWave4Heartbeat": self.get_wave4_heartbeat(),
                "skyWave45Heartbeat": self.get_wave45_heartbeat(),
                "skyWave5Heartbeat": self.get_wave5_heartbeat(),
                "skyWave6Heartbeat": self.get_wave6_heartbeat(),
                "skyOrchestrator": self.sky_orchestrator.health_report(),
                "skyCapabilities": list(SKY_CAPABILITIES_18),
                "skyWave1": {
                    "uiaEngine": self.uia_engine.stats(),
                    "privacyFirewall": self.privacy_firewall.stats(),
                    "modelResolver": self.model_resolver.stats(),
                    "continuity": self.continuity_engine.runtime_stats(),
                },
            }

        if method == "v6/heartbeat":
            self.dead_man_switch.record_heartbeat()
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "deadManSwitch": self.dead_man_switch.status(),
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
            }

        if method == "sky/status":
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
                "uiaEngine": self.uia_engine.stats(),
                "privacyFirewall": self.privacy_firewall.stats(),
                "modelResolver": self.model_resolver.stats(),
                "continuity": self.continuity_engine.runtime_stats(),
                "oneSoulCanonical": self.continuity_engine.export_canonical_one_soul_dict(),
                "skyOrchestrator": self.sky_orchestrator.health_report(),
            }

        if method == "sky/modules_health":
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "skyOrchestrator": self.sky_orchestrator.health_report(),
            }

        if method == "sky/heartbeat":
            self.dead_man_switch.record_heartbeat()
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
                "skyWave2Heartbeat": self.get_wave2_heartbeat(),
                "skyWave3Heartbeat": self.get_wave3_heartbeat(),
                "skyWave4Heartbeat": self.get_wave4_heartbeat(),
                "skyWave45Heartbeat": self.get_wave45_heartbeat(),
            }

        if method == "sky/uia_inspect":
            target_hwnd = payload.get("hwnd")
            url = str(payload.get("url") or "")
            raw_logical = bool(payload.get("rawIsLogical", False))
            snap = await asyncio.to_thread(
                self.uia_engine.inspect_window,
                int(target_hwnd) if target_hwnd is not None else None,
                url,
                raw_logical,
            )
            res_dict = snap.to_dict()
            res_dict["type"] = "rpc_response"
            res_dict["requestId"] = req_id
            return res_dict

        if method == "sky/continuity_prompt":
            user_text = str(payload.get("userText") or "")
            prompt_ctx = self.continuity_engine.build_pc_continuity_prompt_context(user_text=user_text)
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "prompt": prompt_ctx,
                "continuity": self.continuity_engine.runtime_stats(),
            }

        if method == "sky/record_turn":
            pkt = self.continuity_engine.record_pc_turn(
                role=str(payload.get("role") or "user"),
                text=str(payload.get("text") or ""),
                active_topic=str(payload.get("activeTopic") or payload.get("active_topic") or ""),
                turn_id=payload.get("turnId") or payload.get("turn_id"),
                mood=payload.get("mood"),
                active_language=payload.get("activeLanguage") or payload.get("active_language"),
                active_register=payload.get("activeRegister") or payload.get("active_register"),
                self_correction=payload.get("selfCorrection") or payload.get("self_correction"),
            )
            self.one_soul_state = self.continuity_engine.export_legacy_one_soul_dict()
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "outboundPacket": pkt,
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
            }

        if method == "sky/resolve_models":
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            lane = str(payload.get("lane") or "").strip().lower()
            try:
                if lane:
                    cands = await asyncio.to_thread(self.model_resolver.resolve_lane, lane, api_key)
                    return {
                        "type": "rpc_response",
                        "requestId": req_id,
                        "ok": True,
                        "lane": lane,
                        "candidates": [c.to_dict() for c in cands],
                    }
                resolved = await asyncio.to_thread(self.model_resolver.resolve_all_lanes, api_key)
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": True,
                    "lanes": {k: [c.to_dict() for c in v] for k, v in resolved.items()},
                }
            except PcModelOfflineError as exc:
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": False,
                    "error": exc.reason,
                    "message": str(exc),
                }

        # ------------------------------------------------------------------
        # V7.5 Sky-Mode Wave 2 Live Command-Router RPCs
        # ------------------------------------------------------------------

        if method == "sky_health_heartbeat":
            self._sky_router_commands_dispatched += 1
            self.dead_man_switch.record_heartbeat()
            combined = self.get_combined_sky_heartbeat()
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "heartbeat": combined,
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
                "skyWave2Heartbeat": self.get_wave2_heartbeat(),
                "skyWave3Heartbeat": self.get_wave3_heartbeat(),
                "skyWave4Heartbeat": self.get_wave4_heartbeat(),
                "skyWave45Heartbeat": self.get_wave45_heartbeat(),
                "skyWave5Heartbeat": self.get_wave5_heartbeat(),
                "skyWave6Heartbeat": self.get_wave6_heartbeat(),
                "skyOrchestrator": self.sky_orchestrator.health_report(),
            }

        if method == "sky_zero_copy_transform":
            self._sky_router_commands_dispatched += 1
            allowed, block_reason = self._try_reset_abort_token_for_new_turn(require_no_active_chain=False)
            if not allowed:
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": False,
                    "status": block_reason,
                    "error": block_reason,
                }
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            raw_hwnd = payload.get("hwnd")
            raw_node = payload.get("nodeId") or payload.get("targetNodeId")
            tr = await asyncio.to_thread(
                self.transform_service.transform_inline,
                instruction=str(payload.get("instruction") or "Polish cleanly"),
                api_key=api_key,
                hwnd=int(raw_hwnd) if raw_hwnd is not None else None,
                window_title=str(payload.get("windowTitle") or ""),
                process_name=str(payload.get("processName") or ""),
                url=str(payload.get("url") or ""),
                selected_text=payload.get("selectedText"),
                target_node_id=int(raw_node) if raw_node is not None else None,
                allow_clipboard_fallback=bool(payload.get("allowClipboardFallback", True)),
            )
            pkt = await self._emit_wave2_pc_action(
                summary=f"Zero-copy transform ({tr.method_used or 'blocked'}): {tr.hud_message or tr.error}",
                code_name="sky_zero_copy_transform",
                status="ok" if tr.ok else "blocked",
            )
            out = tr.to_dict()
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave2Heartbeat"] = self.get_wave2_heartbeat()
            return out

        if method == "sky_vision_fallback":
            self._sky_router_commands_dispatched += 1
            allowed, block_reason = self._try_reset_abort_token_for_new_turn(require_no_active_chain=False)
            if not allowed:
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": False,
                    "status": block_reason,
                    "error": block_reason,
                }
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            raw_rect = payload.get("captureRect") or {}
            cap_rect = Rect(
                x=int(raw_rect.get("x", 0)),
                y=int(raw_rect.get("y", 0)),
                width=max(1, int(raw_rect.get("width", 1280))),
                height=max(1, int(raw_rect.get("height", 720))),
            )
            vr = await asyncio.to_thread(
                self.vision_engine.execute_fallback,
                hwnd=int(payload.get("hwnd") or 0),
                window_title=str(payload.get("windowTitle") or ""),
                process_name=str(payload.get("processName") or ""),
                capture_rect=cap_rect,
                goal=str(payload.get("goal") or "Locate target control"),
                api_key=api_key,
                step_id=str(payload.get("stepId") or ""),
                url=str(payload.get("url") or ""),
                consecutive_invoke_failures=int(payload.get("consecutiveInvokeFailures") or 0),
                force_trigger=bool(payload.get("forceTrigger", False)),
                perform_click=bool(payload.get("performClick", True)),
                capture_rect_is_logical=bool(payload.get("captureRectIsLogical", False)),
            )
            pkt = await self._emit_wave2_pc_action(
                summary=f"Vision SoM fallback ({vr.mapped_x},{vr.mapped_y}): {vr.description or vr.error}",
                code_name="sky_vision_fallback",
                status="ok" if vr.ok else "blocked",
            )
            out = vr.to_dict()
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave2Heartbeat"] = self.get_wave2_heartbeat()
            return out

        if method == "sky_overlay_command":
            self._sky_router_commands_dispatched += 1
            action = str(payload.get("action") or "show").strip().lower()
            if action == "show":
                raw_rect = payload.get("rect")
                snap_rect = (
                    Rect(
                        x=int(raw_rect.get("x", 0)),
                        y=int(raw_rect.get("y", 0)),
                        width=max(1, int(raw_rect.get("width", 1280))),
                        height=max(1, int(raw_rect.get("height", 720))),
                    )
                    if isinstance(raw_rect, dict)
                    else None
                )
                snap = self.floating_overlay.snapshot_target_window(
                    hwnd=int(payload["hwnd"]) if payload.get("hwnd") is not None else None,
                    window_title=str(payload.get("windowTitle") or ""),
                    process_name=str(payload.get("processName") or ""),
                    rect=snap_rect,
                    selected_text=str(payload.get("selectedText") or ""),
                    url=str(payload.get("url") or ""),
                )
                hud_ctx = self.continuity_engine.build_sky_hud_context()
                hud_payload = self.floating_overlay.show(
                    target_snapshot=snap,
                    message=str(payload.get("message") or ""),
                    action_kind=str(payload.get("actionKind") or "summon"),
                    hud_context=hud_ctx,
                )
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": True,
                    "action": action,
                    "hudPayload": hud_payload,
                }
            if action == "hide":
                self.floating_overlay.hide(reason=str(payload.get("reason") or "rpc_hide"))
                return {"type": "rpc_response", "requestId": req_id, "ok": True, "action": action}
            if action == "update":
                self.floating_overlay.update_hud(
                    message=str(payload.get("message") or ""),
                    status=str(payload.get("status") or "info"),
                )
                return {"type": "rpc_response", "requestId": req_id, "ok": True, "action": action}
            if action == "resolve_approval":
                resolved = self.approval_coordinator.resolve(
                    payload.get("approvalId") or payload.get("approval_id"),
                    str(payload.get("decision") or "CANCELLED"),
                    source=str(payload.get("source") or "android_ws"),
                )
                return {"type": "rpc_response", "requestId": req_id, "ok": True, "resolved": resolved}
            if action == "request_approval":
                # Strictly non-blocking on asyncio event loop via ApprovalCoordinator (45.0s fail-safe)!
                timeout_s = float(payload.get("timeoutSec", DEFAULT_APPROVAL_TIMEOUT_SEC))
                aid, decision = await self.approval_coordinator.await_approval(
                    prompt=str(payload.get("prompt") or "Confirm Tier C action?"),
                    timeout_sec=timeout_s,
                    approval_id=payload.get("approvalId") or payload.get("approval_id"),
                )
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": True,
                    "action": action,
                    "approvalId": aid,
                    "decision": decision,
                }
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": False,
                "error": f"UNKNOWN_OVERLAY_ACTION:{action}",
            }

        if method in ("sky_undo_last", "sky_undo_last_action"):
            self._sky_router_commands_dispatched += 1
            if method == "sky_undo_last_action":
                self._wave3_router_dispatches += 1
            undo_res = await asyncio.to_thread(
                self._execute_unified_undo_sync,
                bool(payload.get("force", False)),
                bool(payload.get("forceExdev", False)),
            )
            pkt = await self._emit_wave2_pc_action(
                summary=f"Undo last action: {undo_res.get('methodUsed') or undo_res.get('error')}",
                code_name=method,
                status="ok" if undo_res.get("ok") else "skipped",
                capability_id="sky_wave3" if method == "sky_undo_last_action" else "sky_wave2",
            )
            undo_res["type"] = "rpc_response"
            undo_res["requestId"] = req_id
            undo_res["oneSoulSync"] = pkt
            undo_res["skyWave2Heartbeat"] = self.get_wave2_heartbeat()
            undo_res["skyWave3Heartbeat"] = self.get_wave3_heartbeat()
            return undo_res

        # ------------------------------------------------------------------
        # V7.5 Sky-Mode Wave 3 Live Command-Router RPCs
        # ------------------------------------------------------------------

        if method in ("sky_execute_chain", "sky_cross_app_chain"):
            self._sky_router_commands_dispatched += 1
            self._wave3_router_dispatches += 1
            allowed, block_reason = self._try_reset_abort_token_for_new_turn(require_no_active_chain=True)
            if not allowed:
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": False,
                    "status": block_reason,
                    "error": block_reason,
                    "skyWave3Heartbeat": self.get_wave3_heartbeat(),
                }
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            raw_steps = payload.get("steps")
            goal_str = str(payload.get("goal") or "")
            chain_id = str(payload.get("chainId") or payload.get("chain_id") or f"chain_{secrets.token_hex(5)}")
            step_list = list(raw_steps) if isinstance(raw_steps, list) else []
            # Register in DurableJobEngine so job_status / job_list / job_cancel track this chain!
            self._legacy_chain_job_ids.add(chain_id)
            self.durable_jobs.create_job(
                kind="chain",
                goal=goal_str,
                payload={"steps": step_list, "maxAllowedTier": str(payload.get("maxAllowedTier") or payload.get("max_allowed_tier") or "TIER_C")},
                total_steps=len(step_list),
                job_id=chain_id,
                initial_status="RUNNING",
            )
            self.dead_man_switch.set_automation_active(True)
            try:
                chain_res = await self.cross_app_chainer.execute_chain(
                    goal=goal_str,
                    steps=step_list if isinstance(raw_steps, list) else None,
                    initial_ui_context=str(payload.get("initialUiContext") or payload.get("initial_ui_context") or ""),
                    api_key=api_key,
                    max_allowed_tier=str(payload.get("maxAllowedTier") or payload.get("max_allowed_tier") or "TIER_C"),
                    chain_id=chain_id,
                    approval_timeout_sec=(
                        float(payload["approvalTimeoutSec"]) if payload.get("approvalTimeoutSec") is not None else None
                    ),
                )
            finally:
                self.dead_man_switch.set_automation_active(False)
            try:
                self.durable_jobs.record_checkpoint(
                    chain_id,
                    step_index=chain_res.completed_steps,
                    step_status="completed" if chain_res.ok else chain_res.status.lower(),
                    total_steps=chain_res.total_steps,
                    status="COMPLETED" if chain_res.ok else chain_res.status,
                    message=chain_res.message,
                    error_code=chain_res.error,
                )
            finally:
                self._legacy_chain_job_ids.discard(chain_id)
            pkt = await self._emit_wave2_pc_action(
                summary=f"Cross-app chain ({chain_res.status}): {chain_res.completed_steps}/{chain_res.total_steps} steps",
                code_name="sky_execute_chain",
                status="ok" if chain_res.ok else chain_res.status.lower(),
                capability_id="sky_wave3",
            )
            out = chain_res.to_dict()
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["jobId"] = chain_id
            out["oneSoulSync"] = pkt
            out["skyWave3Heartbeat"] = self.get_wave3_heartbeat()
            return out

        if method == "sky_approval_response":
            self._sky_router_commands_dispatched += 1
            self._wave3_router_dispatches += 1
            aid = payload.get("approvalId") or payload.get("approval_id")
            decision = str(payload.get("decision") or "CANCELLED")
            source = str(payload.get("source") or "android_ws")
            resolved = self.approval_coordinator.resolve(aid, decision, source=source)
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "approvalId": aid or "",
                "decision": decision,
                "resolved": resolved,
                "skyWave3Heartbeat": self.get_wave3_heartbeat(),
            }

        if method == "sky_cancel_active_chain":
            self._sky_router_commands_dispatched += 1
            self._wave3_router_dispatches += 1
            reason = str(payload.get("reason") or "ANDROID_CANCEL")
            cancelled = self.cross_app_chainer.cancel_active_chain(reason=reason, from_kill_switch=False)
            self.floating_overlay.clear_visual_spotlight(reason=reason)
            pkt = await self._emit_wave2_pc_action(
                summary=f"Active chain cancel requested ({reason})",
                code_name="sky_cancel_active_chain",
                status="cancelled" if cancelled else "idle",
                capability_id="sky_wave3",
            )
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "cancelled": cancelled,
                "reason": reason,
                "oneSoulSync": pkt,
                "skyWave3Heartbeat": self.get_wave3_heartbeat(),
            }

        if method == "sky_abort_epoch":
            self._sky_router_commands_dispatched += 1
            self._wave3_router_dispatches += 1
            new_epoch = int(payload.get("task_epoch") or payload.get("taskEpoch") or 0)
            reason = str(payload.get("reason") or "LIVE_STEERING_ABORT")
            self.abort_token.cancel(reason=reason)
            pivot_snap = self.cross_app_chainer.abort_epoch(new_epoch, reason=reason)
            self.floating_overlay.clear_visual_spotlight_for_epoch(pivot_snap["taskEpoch"], reason=reason)
            self.live_vision_streamer.pause_to_idle()
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                **pivot_snap,
            }

        # ------------------------------------------------------------------
        # V7.5 Sky-Mode Wave 4 Symmetrical YouTube Smart Engine RPCs
        # ------------------------------------------------------------------

        if method == "sky_youtube_play":
            self._sky_router_commands_dispatched += 1
            self.youtube_engine.record_router_dispatch()
            allowed, block_reason = self._try_reset_abort_token_for_new_turn(require_no_active_chain=False)
            if not allowed:
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": False,
                    "status": block_reason,
                    "error": block_reason,
                }
            query = str(payload.get("query") or payload.get("url") or "").strip()
            browser_pref = payload.get("browser")
            raw_ts = payload.get("startTimestampSec")
            if raw_ts is None:
                raw_ts = payload.get("start_timestamp_sec")
            res = await self.youtube_engine.play_async(
                query,
                browser=str(browser_pref) if browser_pref else None,
                start_timestamp_sec=int(raw_ts) if raw_ts is not None else None,
                explicit_intent=str(payload["intentMode"]) if payload.get("intentMode") else None,
                reuse_tab=bool(payload.get("reuseTab", True)),
            )
            pkt = await self._emit_wave2_pc_action(
                summary=str(res.get("message") or f"YouTube play ({'ok' if res.get('ok') else res.get('error')})"),
                code_name="sky_youtube_play",
                status="ok" if res.get("ok") else "error",
                capability_id="sky_wave4",
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave4Heartbeat"] = self.get_wave4_heartbeat()
            return out

        if method == "sky_youtube_control":
            self._sky_router_commands_dispatched += 1
            self.youtube_engine.record_router_dispatch()
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            yt_action = str(payload.get("action") or "skip_ad").strip()
            raw_sec = payload.get("seconds")
            raw_ts = payload.get("timestampSec")
            if raw_ts is None:
                raw_ts = payload.get("timestamp_sec")
            res = await self.youtube_engine.control_async(
                yt_action,
                seconds=float(raw_sec) if raw_sec is not None else None,
                timestamp_sec=int(raw_ts) if raw_ts is not None else None,
                wait_if_countdown=bool(payload.get("waitIfCountdown", True)),
                api_key=api_key,
            )
            pkt = await self._emit_wave2_pc_action(
                summary=f"YouTube control '{yt_action}': {'ok' if res.get('ok') else res.get('error')}",
                code_name="sky_youtube_control",
                status="ok" if res.get("ok") else "blocked",
                capability_id="sky_wave4",
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave4Heartbeat"] = self.get_wave4_heartbeat()
            return out

        if method == "sky_youtube_state":
            self._sky_router_commands_dispatched += 1
            self.youtube_engine.record_router_dispatch()
            state = await asyncio.to_thread(self.youtube_engine.extract_active_youtube_state)
            out = dict(state)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave4Heartbeat"] = self.get_wave4_heartbeat()
            return out

        # ------------------------------------------------------------------
        # Wave 5B-1 Durable WAL Jobs, Conditional Watchers, CDP & Downloads
        # ------------------------------------------------------------------

        if method == "job_submit":
            kind = str(payload.get("kind") or "chain").strip()
            goal = str(payload.get("goal") or "").strip()
            raw_steps = payload.get("steps")
            steps = list(raw_steps) if isinstance(raw_steps, list) else []
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")
            domain_app = str(payload.get("domainApp") or payload.get("app") or "").strip()

            # Check ProceduralMemoryStore shortcut when caller omitted explicit steps
            if not steps and goal:
                recipe = self.procedural_memory.lookup(goal=goal, domain_app=domain_app)
                if recipe is not None and recipe.steps:
                    steps = list(recipe.steps)

            async def _run_job(jid: str, cancel_ev: threading.Event) -> Dict[str, Any]:
                return await self._execute_durable_job_steps(
                    job_id=jid,
                    goal=goal,
                    steps=steps,
                    start_index=0,
                    approved_step_index=None,
                    api_key=api_key,
                    domain_app=domain_app,
                    cancel_ev=cancel_ev,
                )

            rec = self.durable_jobs.submit_job(
                kind=kind,
                goal=goal,
                runner=_run_job,
                payload={"steps": steps, "domainApp": domain_app, "maxAllowedTier": str(payload.get("maxAllowedTier") or "TIER_C")},
                total_steps=len(steps),
                job_id=payload.get("jobId") or payload.get("job_id"),
            )
            return {"type": "rpc_response", "requestId": req_id, "ok": True, "job": rec.to_dict()}

        if method == "job_status":
            jid = str(payload.get("jobId") or payload.get("job_id") or "").strip()
            rec = self.durable_jobs.get_job(jid)
            if rec is None:
                return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "JOB_NOT_FOUND"}
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "job": rec.to_dict(),
                "checkpoints": self.durable_jobs.get_checkpoints(jid),
            }

        if method == "job_list":
            jobs = self.durable_jobs.list_jobs(
                status=payload.get("status"),
                limit=int(payload.get("limit") or 50),
            )
            return {"type": "rpc_response", "requestId": req_id, "ok": True, "jobs": [j.to_dict() for j in jobs]}

        if method == "job_cancel":
            jid = str(payload.get("jobId") or payload.get("job_id") or "").strip()
            res = await self.durable_jobs.cancel_job(jid, reason=str(payload.get("reason") or "USER_CANCEL"))
            self.cross_app_chainer.cancel_active_chain(reason="JOB_CANCEL")
            return {"type": "rpc_response", "requestId": req_id, **res}

        if method in ("job_resume", "job_approve"):
            jid = str(payload.get("jobId") or payload.get("job_id") or "").strip()
            rec = self.durable_jobs.get_job(jid)
            if rec is None:
                return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": "JOB_NOT_FOUND"}
            decision = str(payload.get("decision") or "APPROVED").upper()
            if method == "job_approve":
                self.approval_coordinator.resolve(
                    payload.get("approvalId"),
                    decision,
                    source="job_approve",
                )
                if decision not in ("APPROVED", "ALLOW", "YES"):
                    cancelled = self.durable_jobs.transition_status(jid, "CANCELLED", error_code="USER_DENIED", message="Denied by user.")
                    return {"type": "rpc_response", "requestId": req_id, "ok": True, "job": cancelled.to_dict() if cancelled else rec.to_dict()}

            saved_steps = list((rec.payload or {}).get("steps") or [])
            resume_idx = max(0, int(rec.step_index))
            approved_idx = resume_idx if method == "job_approve" else None
            domain_app = str((rec.payload or {}).get("domainApp") or "")
            api_key = str(payload.get("apiKey") or self.secure_key_vault.get_api_key() or "")

            async def _resume_runner(rj_id: str, cancel_ev: threading.Event) -> Dict[str, Any]:
                return await self._execute_durable_job_steps(
                    job_id=rj_id,
                    goal=rec.goal,
                    steps=saved_steps,
                    start_index=resume_idx,
                    approved_step_index=approved_idx,
                    api_key=api_key,
                    domain_app=domain_app,
                    cancel_ev=cancel_ev,
                )

            updated = self.durable_jobs.resume_job(jid, _resume_runner)
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "resumedFromStep": resume_idx,
                "job": updated.to_dict() if updated else rec.to_dict(),
            }

        if method == "watch_arm":
            res = self.conditional_watchers.arm(
                kind=str(payload.get("kind") or "watch_download"),
                target=str(payload.get("target") or ""),
                label=str(payload.get("label") or ""),
                pattern=str(payload.get("pattern") or ""),
                follow_up_job=payload.get("followUpJob"),
            )
            return {"type": "rpc_response", "requestId": req_id, **res}

        if method == "watch_cancel":
            wid = str(payload.get("watcherId") or payload.get("watcher_id") or "").strip()
            ok = self.conditional_watchers.cancel(wid)
            return {"type": "rpc_response", "requestId": req_id, "ok": ok, "watcher_id": wid}

        if method == "watch_list":
            return {"type": "rpc_response", "requestId": req_id, "ok": True, "watchers": self.conditional_watchers.list_active()}

        if method == "cdp_status":
            ws_url = self.cdp_browser.discover_active_port_ws_url()
            return {"type": "rpc_response", "requestId": req_id, "ok": True, "activePortDetected": bool(ws_url), "wsUrl": ws_url or ""}

        if method == "download_status":
            dl_dir = Path(str(payload.get("directory") or (Path.home() / "Downloads")))
            info = await asyncio.to_thread(inspect_active_downloads, dl_dir)
            info.pop("snapshot", None)
            return {"type": "rpc_response", "requestId": req_id, **info}

        # ------------------------------------------------------------------
        # V7.5 Sky-Mode Wave 4.5 Shortcut Turbo, Mouse/KB & Yield Resume RPCs
        # ------------------------------------------------------------------

        if method == "sky_execute_shortcut":
            self._sky_router_commands_dispatched += 1
            self.shortcut_turbo.record_router_dispatch()
            shortcut_str = str(
                payload.get("shortcut")
                or payload.get("keys")
                or payload.get("intent")
                or ""
            ).strip()
            res = await asyncio.to_thread(
                self.shortcut_turbo.execute_shortcut,
                shortcut_str,
                window_title=str(payload.get("windowTitle") or ""),
                process_name=str(payload.get("processName") or ""),
                hwnd=int(payload.get("hwnd") or 0),
                plan_tainted_by_injection=bool(payload.get("planTainted", False)),
                max_allowed_tier=str(payload.get("maxAllowedTier") or "TIER_C"),
                verify=bool(payload.get("verify", True)),
                arguments=dict(payload.get("arguments") or {}),
            )
            pkt = await self._emit_wave2_pc_action(
                summary=f"Shortcut '{shortcut_str}': {'ok' if res.get('ok') else res.get('error')}",
                code_name="sky_execute_shortcut",
                status="ok" if res.get("ok") else "blocked",
                capability_id="sky_wave45",
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave45Heartbeat"] = self.get_wave45_heartbeat()
            return out

        if method == "sky_mouse_keyboard_act":
            self._sky_router_commands_dispatched += 1
            self.shortcut_turbo.record_router_dispatch()
            op = str(payload.get("op") or payload.get("action") or "").strip()
            res = await asyncio.to_thread(
                self.shortcut_turbo.execute_mouse_keyboard,
                op,
                dict(payload.get("arguments") or payload),
                window_title=str(payload.get("windowTitle") or ""),
                process_name=str(payload.get("processName") or ""),
                hwnd=int(payload.get("hwnd") or 0),
                plan_tainted_by_injection=bool(payload.get("planTainted", False)),
                max_allowed_tier=str(payload.get("maxAllowedTier") or "TIER_C"),
            )
            pkt = await self._emit_wave2_pc_action(
                summary=f"Mouse/KB '{op}': {'ok' if res.get('ok') else res.get('error')}",
                code_name="sky_mouse_keyboard_act",
                status="ok" if res.get("ok") else "blocked",
                capability_id="sky_wave45",
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave45Heartbeat"] = self.get_wave45_heartbeat()
            return out

        if method == "sky_resume_yielded_chain":
            self._sky_router_commands_dispatched += 1
            self.shortcut_turbo.record_router_dispatch()
            res = self.yield_monitor.resume()
            pkt = await self._emit_wave2_pc_action(
                summary=str(res.get("message") or "Resume yielded chain"),
                code_name="sky_resume_yielded_chain",
                status="ok" if res.get("resumed") else "idle",
                capability_id="sky_wave45",
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["oneSoulSync"] = pkt
            out["skyWave45Heartbeat"] = self.get_wave45_heartbeat()
            return out

        # ------------------------------------------------------------------
        # V7.5 Sky-Mode Wave 5 Activity / Ritual / Watcher / Handoff RPCs
        # ------------------------------------------------------------------

        if method == "sky_pc_activity_snapshot":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            snap = await asyncio.to_thread(self.activity_sensor.sample)
            self.activity_sensor.mark_snapshot_sent()
            out = snap.to_envelope()
            out["ok"] = True
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_execute_ritual":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            res = await self.ritual_bridge.execute_ritual(payload)
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_task_watcher_arm":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            res = self.task_watcher.arm(
                mode=str(payload.get("mode") or ""),
                target=str(payload.get("target") or ""),
                label=str(payload.get("label") or ""),
                watcher_id=str(payload.get("watcher_id") or "") or None,
                start_thread=bool(payload.get("start_thread", True)),
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_task_watcher_disarm":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            res = self.task_watcher.disarm(str(payload.get("watcher_id") or "*"))
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_handoff_pull_request":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            res = await asyncio.to_thread(self.handoff_engine.handle_pull_request, payload)
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_handoff_teleport":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            res = await asyncio.to_thread(self.handoff_engine.handle_incoming_teleport, payload)
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_handoff_ack":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            res = await asyncio.to_thread(self.handoff_engine.handle_handoff_ack, payload)
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        if method == "sky_handoff_send_file":
            self._sky_router_commands_dispatched += 1
            self._wave5_router_dispatches += 1
            raw_fp = str(payload.get("path") or "").strip()
            try:
                safe_fp = validate_safe_path(raw_fp, allow_absolute=True, check_sensitive=True)
            except PermissionError as exc:
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": False,
                    "error": "PATH_BLOCKED",
                    "message": str(exc),
                    "skyWave5Heartbeat": self.get_wave5_heartbeat(),
                }
            res = await self.handoff_engine.send_file_to_phone(
                safe_fp,
                handoff_id=str(payload.get("handoff_id") or "") or None,
            )
            out = dict(res)
            out["type"] = "rpc_response"
            out["requestId"] = req_id
            out["skyWave5Heartbeat"] = self.get_wave5_heartbeat()
            return out

        # ------------------------------------------------------------------
        # V7.5 Sky-Mode Wave 6 Live Command-Router RPCs (18-Tool Symmetric)
        # ------------------------------------------------------------------
        if method == "sky_capabilities":
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "skySchemaVersion": SKY_SCHEMA_VERSION,
                "capabilitiesSky": list(SKY_CAPABILITIES_18),
                "capabilitiesCount": len(SKY_CAPABILITIES_18),
            }

        if method == "sky_pc_live_voice_control":
            action = str(payload.get("action") or "status").strip().lower()
            if action == "start":
                self.voice_arbitrator.claim_pc(reason="rpc_live_voice_start", explicit_user_action=True)
                if self.pc_live_voice.state == "IDLE":
                    self.pc_live_voice.on_hotkey_tap_toggle()
                    now = time.monotonic()
                    self.ptt_overlay.on_hotkey_down(now_monotonic=now)
                    self.ptt_overlay.on_hotkey_up(now_monotonic=now)
            elif action == "stop":
                self.pc_live_voice.stop_to_idle(reason="rpc_stop")
                self.ptt_overlay.cancel_listening(reason="rpc_stop")
            elif action == "toggle":
                next_state = self.pc_live_voice.on_hotkey_tap_toggle()
                if next_state == "IDLE":
                    self.ptt_overlay.cancel_listening(reason="rpc_toggle_off")
                else:
                    now = time.monotonic()
                    self.ptt_overlay.on_hotkey_down(now_monotonic=now)
                    self.ptt_overlay.on_hotkey_up(now_monotonic=now)
            elif action == "set_vision":
                if bool(payload.get("live_vision_enabled", False)):
                    self.live_vision_streamer.activate_for_task()
                else:
                    self.live_vision_streamer.pause_to_idle()
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "state": self.pc_live_voice.state,
                "pcVoiceReady": self.pc_live_voice.is_ready(),
                "pttOverlay": self.ptt_overlay.snapshot.to_dict(),
                "skyWave6Heartbeat": self.get_wave6_heartbeat(),
            }

        if method == "sky/pending_retry":
            action = str(payload.get("action") or "status").strip().lower()
            if action == "enqueue":
                kind = str(payload.get("kind") or "").strip().lower()
                query = str(payload.get("query") or "").strip()
                delay = float(payload.get("cooldownDelaySec") or 15.0)
                ok_cb, entry, err = self.sky_orchestrator.call_module_sync(
                    "pending_retry_queue",
                    lambda: self.pending_retry_queue.enqueue_if_allowed(
                        kind=kind,
                        query=query,
                        cooldown_delay_sec=delay,
                        language=str(payload.get("language") or "hinglish"),
                        target_model_id=str(payload.get("targetModelId") or ""),
                        loop=self._loop,
                        callback=self._on_pending_retry_due,
                    ),
                )
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": bool(ok_cb and entry is not None),
                    "entry": entry.to_dict() if entry is not None else None,
                    "error": "" if (ok_cb and entry is not None) else (err if not ok_cb else "RETRY_KIND_OR_QUERY_REJECTED"),
                    "pendingRetry": self.pending_retry_queue.stats(),
                }
            if action == "drain":
                due = self.pending_retry_queue.drain_due_entries()
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": True,
                    "dueEntries": [e.to_dict() for e in due],
                    "pendingRetry": self.pending_retry_queue.stats(),
                }
            if action == "clear":
                self.pending_retry_queue.clear()
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": True,
                    "pendingRetry": self.pending_retry_queue.stats(),
                }
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "entries": self.pending_retry_queue.list_entries(),
                "pendingRetry": self.pending_retry_queue.stats(),
            }

        if method == "v6/ptt_control":
            action = str(payload.get("action") or "status").strip().lower()
            if action == "down":
                ok_cb, snap, err = self.sky_orchestrator.call_module_sync("ptt_overlay", self.ptt_overlay.on_hotkey_down)
            elif action == "up":
                ok_cb, snap, err = self.sky_orchestrator.call_module_sync("ptt_overlay", self.ptt_overlay.on_hotkey_up)
            elif action == "cancel":
                ok_cb, snap, err = self.sky_orchestrator.call_module_sync(
                    "ptt_overlay", self.ptt_overlay.cancel_listening, str(payload.get("reason") or "rpc_cancel")
                )
            elif action == "evaluate_visibility":
                ok_cb, snap, err = await self.sky_orchestrator.call_module_async(
                    "ptt_overlay", lambda: asyncio.to_thread(self.ptt_overlay.evaluate_visibility)
                )
            else:
                ok_cb, snap, err = True, self.ptt_overlay.snapshot, "ok"
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": bool(ok_cb),
                "pttOverlay": snap.to_dict() if snap is not None else self.ptt_overlay.snapshot.to_dict(),
                "error": "" if ok_cb else err,
            }

        if method == "v6/audio_shield":
            action = str(payload.get("action") or "status").strip().lower()
            if action == "enable":
                self.sky_orchestrator.call_module_sync("audio_shield", self.audio_shield.set_enabled, True)
            elif action == "disable":
                self.sky_orchestrator.call_module_sync("audio_shield", self.audio_shield.set_enabled, False)
            elif action == "reset":
                self.sky_orchestrator.call_module_sync("audio_shield", self.audio_shield.reset)
            elif action == "analyze_frame":
                pcm_b64 = str(payload.get("pcm16Base64") or "")
                if not validate_payload_size(len(pcm_b64), 32 * 1024):
                    return {
                        "type": "rpc_response",
                        "requestId": req_id,
                        "ok": False,
                        "error": "AUDIO_FRAME_TOO_LARGE",
                    }
                try:
                    pcm_bytes = base64.b64decode(pcm_b64, validate=True)
                except Exception:
                    return {
                        "type": "rpc_response",
                        "requestId": req_id,
                        "ok": False,
                        "error": "INVALID_PCM_BASE64",
                    }
                ok_cb, dec, err = self.sky_orchestrator.call_module_sync(
                    "audio_shield", self.audio_shield.analyze_frame, pcm_bytes
                )
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": bool(ok_cb and dec is not None),
                    "decision": dec.to_dict() if dec is not None else None,
                    "audioShield": self.audio_shield.stats(),
                    "error": "" if ok_cb else err,
                }
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "audioShield": self.audio_shield.stats(),
            }

        if method == "sky_voice_endpoint_handoff":
            norm_env = {**payload, "type": "voice_endpoint_handoff"}
            if not norm_env.get("owner") and norm_env.get("target_owner"):
                norm_env["owner"] = norm_env.get("target_owner")
            if norm_env.get("revision") is None:
                norm_env["revision"] = int(self.voice_arbitrator.snapshot().get("revision", 0)) + 1
            applied = self.voice_arbitrator.apply_remote_envelope(norm_env)
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": bool(applied),
                **self.voice_arbitrator.snapshot(),
                "skyWave6Heartbeat": self.get_wave6_heartbeat(),
            }

        if method == "sky_visual_spotlight":
            rect = payload.get("rect") if isinstance(payload.get("rect"), dict) else {"left": 100, "top": 100, "right": 260, "bottom": 160}
            spot = self.floating_overlay.show_visual_spotlight(
                rect=rect,
                label=str(payload.get("label") or payload.get("target_query") or ""),
                arrow_dir=str(payload.get("arrow_dir") or "down"),
                ttl_ms=int(payload.get("ttl_ms") or 6000),
                spotlight_id=str(payload.get("spotlight_id") or ""),
                dpi_scale=float(payload.get("dpi_scale") or 1.0),
                mode=str(payload.get("mode") or "auto_act"),
                task_epoch=int(payload.get("task_epoch") or payload.get("taskEpoch") or 0),
                coords_are_physical=bool(payload.get("coords_are_physical", payload.get("coordsArePhysical", False))),
            )
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "spotlight": spot,
                "skyWave6Heartbeat": self.get_wave6_heartbeat(),
            }

        if method == "sky_cross_app_chain":
            payload["method"] = "sky_execute_chain"
            return await self._handle_rpc_request(req_id, payload)

        if method == "sky_youtube_play_smart":
            payload["method"] = "sky_youtube_play"
            return await self._handle_rpc_request(req_id, payload)

        if method == "v6/clipboard_sync":
            direction = str(payload.get("direction") or "inbound").strip().lower()
            if direction == "outbound":
                ok_cb, outcome, err = await self.sky_orchestrator.call_module_async(
                    "smart_clipboard",
                    lambda: asyncio.to_thread(
                        self.smart_clipboard.filter_outbound_with_reader,
                        self.exec_ctx.read_clipboard_os,
                        source="pc",
                    ),
                )
                return {
                    "type": "rpc_response",
                    "requestId": req_id,
                    "ok": bool(ok_cb and outcome is not None and outcome.allowed),
                    "clipboard": outcome.to_wire_dict() if outcome is not None else {"allowed": False, "reason": err, "text": ""},
                }
            raw_text = str(payload.get("text") or "")
            ok_cb, outcome, err = self.sky_orchestrator.call_module_sync(
                "smart_clipboard", self.smart_clipboard.accept_inbound, raw_text, source="android"
            )
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": bool(ok_cb and outcome is not None and outcome.allowed),
                "clipboard": outcome.to_wire_dict() if outcome is not None else {"allowed": False, "reason": err, "text": ""},
            }

        if method == "v6/clipboard_outbound":
            ok_cb, outcome, err = await self.sky_orchestrator.call_module_async(
                "smart_clipboard",
                lambda: asyncio.to_thread(
                    self.smart_clipboard.filter_outbound_with_reader,
                    self.exec_ctx.read_clipboard_os,
                    source="pc",
                ),
            )
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": bool(ok_cb and outcome is not None and outcome.allowed),
                "clipboard": outcome.to_wire_dict() if outcome is not None else {"allowed": False, "reason": err, "text": ""},
            }

        if method == "v6/health_mitigate":
            pid = int(payload.get("pid") or 0)
            proc_name = str(payload.get("processName") or "")
            token_arg = payload.get("confirmationToken")
            res = self.health_guardian.confirm_and_mitigate_process(
                pid=pid,
                process_name=proc_name,
                confirmation_token=str(token_arg) if token_arg else None,
            )
            res["type"] = "rpc_response"
            res["requestId"] = req_id
            return res

        if method == "v6/display_map":
            nx = float(payload.get("normX") or 0.0)
            ny = float(payload.get("normY") or 0.0)
            mon_id = payload.get("monitorId")
            px, py = self.display_mapper.normalized_to_physical(nx, ny, str(mon_id) if mon_id else None)
            return {
                "type": "rpc_response",
                "requestId": req_id,
                "ok": True,
                "physicalX": px,
                "physicalY": py,
                "topology": self.display_mapper.describe_topology(),
            }

        return {"type": "rpc_response", "requestId": req_id, "ok": False, "error": f"UNKNOWN_METHOD:{method}"}

    def _save_one_soul_state_atomically(self) -> bool:
        try:
            target_path = Path(self.exec_ctx.workspace_root or os.getcwd()) / ".jarvis_one_soul_state.json"
            atomic_write_json(target_path, self.one_soul_state, indent=2)
            return True
        except Exception as exc:
            LOGGER.warning("Atomic One-Soul save failed: %s", redact_secrets(exc))
            return False

    def _handle_one_soul_sync(self, req_id: str, payload: Dict[str, Any]) -> Dict[str, Any]:
        """Stores Android-pushed One-Soul state via PcContinuityEngine, updates PTT pill & atomic store."""
        apply_res = self.continuity_engine.apply_inbound_android_sync(payload)
        canonical = self.continuity_engine.export_legacy_one_soul_dict()
        lang_mode = str(canonical.get("languageMode") or self.one_soul_state.get("languageMode") or "auto")
        active_reg = str(canonical.get("activeRegister") or self.one_soul_state.get("activeRegister") or "HINGLISH")
        mood_label = str(canonical.get("moodLabel") or self.one_soul_state.get("moodLabel") or "Steady")
        raw_bond_stage = canonical.get("bondStage")
        if raw_bond_stage in (None, ""):
            raw_bond_stage = self.one_soul_state.get("bondStage", "COMPANION")
        bond_stage = raw_bond_stage  # Preserve int (e.g. 5) or str (e.g. "BEST_FRIEND") verbatim
        self.one_soul_state = {
            **self.one_soul_state,
            **canonical,
            "languageMode": lang_mode,
            "activeRegister": active_reg,
            "moodLabel": mood_label,
            "bondStage": bond_stage,
            "syncedAtMs": int(time.time() * 1000),
        }
        self._save_one_soul_state_atomically()
        self.ptt_overlay.apply_one_soul_state(
            language_mode=lang_mode,
            active_register=active_reg,
            mood_label=mood_label,
        )
        return {
            "type": "one_soul_sync_ack",
            "requestId": req_id,
            "ok": True,
            "applied": bool(apply_res.get("applied", True)),
            "echoLoopPrevented": bool(apply_res.get("echoLoopPrevented", False)),
            "revision": int(apply_res.get("revision") or canonical.get("revision") or 0),
            "oneSoulState": {
                "languageMode": lang_mode,
                "activeRegister": active_reg,
                "moodLabel": mood_label,
                "bondStage": bond_stage,
                "bondScore": canonical.get("bondScore", 25),
            },
        }

    def _handle_delta_sync(self, req_id: str, payload: Dict[str, Any]) -> Dict[str, Any]:
        """Idempotent UUID-based delta sync + bidirectional One-Soul continuity piggyback."""
        incoming_events = payload.get("queuedHandoffs") or payload.get("events") or []
        applied = 0
        deduped = 0
        for ev in incoming_events:
            ev_id = str(ev.get("eventId") or "").strip()
            if not ev_id:
                continue
            if ev_id in self._processed_event_ids:
                deduped += 1
                continue
            self._processed_event_ids.add(ev_id)
            applied += 1

        incoming_skills = payload.get("skills") or payload.get("incomingSkills") or []
        for sk in incoming_skills:
            sid = str(sk.get("skillId") or "").strip()
            if not sid:
                continue
            existing = self._synced_skills.get(sid)
            if existing is None or int(sk.get("updatedAtMs") or 0) >= int(existing.get("updatedAtMs") or 0):
                self._synced_skills[sid] = dict(sk)

        one_soul = payload.get("oneSoul") or payload.get("oneSoulSync")
        if isinstance(one_soul, dict) and one_soul:
            self.continuity_engine.apply_inbound_android_sync(one_soul)
            canonical = self.continuity_engine.export_legacy_one_soul_dict()
            self.one_soul_state = {
                **self.one_soul_state,
                **canonical,
                "syncedAtMs": int(time.time() * 1000),
            }
            self.ptt_overlay.apply_one_soul_state(
                language_mode=str(canonical.get("languageMode") or "auto"),
                active_register=str(canonical.get("activeRegister") or "HINGLISH"),
                mood_label=str(canonical.get("moodLabel") or "Steady"),
            )
            self._save_one_soul_state_atomically()

        flushed_packets: List[Dict[str, Any]] = []
        if self.continuity_engine.outbox_depth() > 0:
            self.continuity_engine.drain_outbox_sync(lambda pkt: flushed_packets.append(pkt) or True)

        context_snap = self.context_sensor.inspect()
        shield_active = self.audio_shield.stats().get("shield_active", False)
        media_busy = context_snap.category == "MEDIA"
        skills_list = list(self._synced_skills.values())

        return {
            "type": "sync_response",
            "requestId": req_id,
            "ok": True,
            "appliedEvents": applied,
            "dedupedEvents": deduped,
            "syncedSkillsCount": len(skills_list),
            "skills": skills_list,
            "incomingSkills": skills_list,
            "oneSoulSync": self.continuity_engine.export_canonical_one_soul_dict(),
            "outboundFlushedCount": len(flushed_packets),
            "outboundPackets": flushed_packets,
            "telemetry": {
                "activeWindowTitle": self.privacy_firewall.scrub_text(self.exec_ctx.get_foreground_window_title()).sanitized_text,
                "osLabel": platform.system(),
                "idleSeconds": round(context_snap.idle_seconds, 1),
                "audioBusy": bool(shield_active or media_busy),
                "runtimeHeartbeat": self.get_runtime_heartbeat(),
            },
        }

    # ------------------------------------------------------------------
    # 4-Layer Local Discovery Responder (UDP Gateway Knock + Ping + mDNS)
    # ------------------------------------------------------------------

    def _start_udp_responder(self) -> None:
        self._udp_stop.clear()
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        except OSError:
            pass
        try:
            sock.bind(("0.0.0.0", self.udp_port))
            self.actual_udp_port = int(sock.getsockname()[1])
        except OSError as exc:
            LOGGER.warning("UDP responder bind failed on port %d: %s", self.udp_port, exc)
            sock.close()
            return
        sock.settimeout(0.5)
        self._udp_thread = threading.Thread(
            target=self._udp_loop,
            args=(sock,),
            name="JarvisUdpDiscoveryResponder",
            daemon=True,
        )
        self._udp_thread.start()

    def _udp_loop(self, sock: socket.socket) -> None:
        # Send initial signed knock to default gateway (Mobile Hotspot host IP) + LAN broadcast
        self._send_gateway_and_broadcast_knock(sock)
        last_knock_time = time.monotonic()

        try:
            while not self._udp_stop.is_set():
                if (time.monotonic() - last_knock_time) >= 8.0 and not self._active_clients:
                    self._send_gateway_and_broadcast_knock(sock)
                    last_knock_time = time.monotonic()
                try:
                    data, addr = sock.recvfrom(2048)
                except socket.timeout:
                    continue
                except OSError:
                    break
                verified = verify_signed_phone_ping(
                    raw_bytes=data,
                    expected_device_id=self.config["deviceId"],
                    token=self.config["token"],
                )
                if verified is not None:
                    reply_port = int(verified["replyPort"])
                    knock = build_signed_udp_knock(
                        device_id=self.config["deviceId"],
                        wss_port=self.actual_wss_port,
                        token=self.config["token"],
                    )
                    try:
                        sock.sendto(knock, (addr[0], reply_port))
                    except OSError:
                        pass
        finally:
            sock.close()

    def _send_gateway_and_broadcast_knock(self, sock: socket.socket) -> None:
        knock = build_signed_udp_knock(
            device_id=self.config["deviceId"],
            wss_port=self.actual_wss_port,
            token=self.config["token"],
        )
        targets = set(detect_default_gateways())
        targets.add("255.255.255.255")
        for target_ip in targets:
            try:
                sock.sendto(knock, (target_ip, DEFAULT_UDP_PORT))
            except OSError:
                pass

    def _start_mdns_advertiser(self) -> None:
        try:
            ips = [socket.inet_aton(ip) for ip in get_local_lan_ips() if not ip.startswith("127.")]
            if not ips:
                ips = [socket.inet_aton("127.0.0.1")]
            info = ServiceInfo(
                "_jarvis-pc._tcp.local.",
                f"JARVIS-{self.config['deviceId']}._jarvis-pc._tcp.local.",
                addresses=ips,
                port=self.actual_wss_port,
                properties={
                    b"deviceId": self.config["deviceId"].encode("utf-8"),
                    b"v": b"5.6",
                },
            )
            zc = Zeroconf()
            zc.register_service(info)
            self._zeroconf = zc
            self._mdns_info = info
        except Exception as exc:
            LOGGER.warning("mDNS advertiser skipped: %s", exc)


def detect_default_gateways() -> List[str]:
    """Detects local IPv4 default gateway(s) so PC-to-Gateway UDP Knocks find Phone Hotspot immediately."""
    gateways: List[str] = []
    if sys.platform == "win32":
        try:
            proc = subprocess.run(
                ["route", "print", "0.0.0.0"],
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
                text=True,
                shell=False,
                timeout=3.0,
                creationflags=windows_no_window_flags(),
            )
            for line in proc.stdout.splitlines():
                parts = line.split()
                if len(parts) >= 4 and parts[0] == "0.0.0.0" and parts[1] == "0.0.0.0":
                    gw = parts[2]
                    if gw not in gateways:
                        gateways.append(gw)
        except Exception:
            pass
    else:
        proc_route = Path("/proc/net/route")
        if proc_route.exists():
            try:
                for line in proc_route.read_text(encoding="utf-8").splitlines()[1:]:
                    fields = line.split()
                    if len(fields) >= 3 and fields[1] == "00000000":
                        gw_hex = int(fields[2], 16)
                        gw_ip = socket.inet_ntoa(struct.pack("<L", gw_hex))
                        if gw_ip != "0.0.0.0" and gw_ip not in gateways:
                            gateways.append(gw_ip)
            except Exception:
                pass
    return gateways


# ==============================================================================
# 6. CLI Entrypoint (Headless Service + Pairing Info Output for PowerShell)
# ==============================================================================

def main(argv: Optional[Sequence[str]] = None) -> int:
    # Lock Per-Monitor V2 DPI awareness at process entrypoint before any lazy GUI/UIA import
    ensure_per_monitor_v2_dpi_awareness()
    parser = argparse.ArgumentParser(description="Jovin PC Companion — Direct Local E2EE Daemon")
    parser.add_argument("--data-dir", type=str, default=str(default_data_dir()))
    parser.add_argument("--port", type=int, default=DEFAULT_WSS_PORT)
    parser.add_argument("--udp-port", type=int, default=DEFAULT_UDP_PORT)
    parser.add_argument("--boot-delay", type=float, default=0.0, help="Initial settle delay in seconds on PC boot")
    parser.add_argument("--show-qr", action="store_true", help="Open high-contrast Jovin Pairing QR window on start")
    parser.add_argument("--init-pair", action="store_true", help="Initialize cert/token and print pairing JSON")
    parser.add_argument("--reset-pair", action="store_true", help="Regenerate ECDSA cert & 256-bit token")
    parser.add_argument("--print-qr", action="store_true", help="Print pairing URI, certPin, and ASCII QR code")
    parser.add_argument("--dry-run-check", action="store_true", help="Verify 108 handlers & exit 0")
    parser.add_argument("--mutex-name", type=str, default="", help="Optional single-instance mutex override")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args(list(argv) if argv is not None else None)

    data_dir = Path(args.data_dir)
    configure_daemon_logging(data_dir, verbose=args.verbose)

    if args.dry_run_check:
        print(
            json.dumps(
                {
                    "ok": True,
                    "version": DAEMON_VERSION,
                    "capabilitiesCount": len(CAPABILITY_SPECS),
                    "v6ModulesCount": len(V6_SUPERPOWER_MODULES),
                    "protocol": "v6-e2ee",
                }
            )
        )
        return 0

    if args.boot_delay and args.boot_delay > 0:
        LOGGER.info("Jovin boot-delay active: waiting %.1fs before binding...", float(args.boot_delay))
        time.sleep(max(0.0, min(120.0, float(args.boot_delay))))

    cfg = ensure_pairing_state(data_dir, wss_port=args.port, reset=args.reset_pair)
    cfg["dataDir"] = str(data_dir)
    primary_ip = get_local_lan_ips()[0]
    uri = build_pairing_uri(cfg, primary_ip=primary_ip)

    if args.init_pair or args.reset_pair or args.print_qr:
        output = {
            "deviceId": cfg["deviceId"],
            "deviceName": cfg["deviceName"],
            "wssUrl": f"wss://{primary_ip}:{cfg['wssPort']}/ws",
            "token": cfg["token"],
            "certPin": cfg["certPin"],
            "pairingUri": uri,
            "capabilitiesCount": len(CAPABILITY_SPECS),
        }
        if args.print_qr:
            print(f"WSS URL   : {output['wssUrl']}")
            print(f"TOKEN     : {output['token']}")
            print(f"CERT PIN  : {output['certPin']}")
            print(f"PAIR URI  : {output['pairingUri']}")
            print("")
            print(render_ascii_qr(uri))
        else:
            print(json.dumps(output))
        return 0

    guard_kwargs: Dict[str, Any] = {
        "pid_file": data_dir / "jarvis_daemon.pid.json",
        "install_dir": SCRIPT_DIR,
    }
    if args.mutex_name:
        guard_kwargs["mutex_name"] = args.mutex_name
    instance_guard = InstanceGuard(**guard_kwargs)
    if not instance_guard.acquire():
        log_non_fatal("InstanceGuard", "Jovin PC Companion is already running; exiting duplicate cleanly.")
        return 0

    server = JarvisPcDaemonServer(config=cfg, wss_port=args.port, udp_port=args.udp_port)

    async def _run_forever() -> None:
        loop = asyncio.get_running_loop()
        install_win10054_exception_handler(loop)
        shutdown_event = asyncio.Event()
        install_safe_shutdown_signals(loop, shutdown_event)
        server._shutdown_callback = lambda: loop.call_soon_threadsafe(shutdown_event.set)
        await server.start()
        if args.show_qr:
            server.show_pairing_qr_popup()
        try:
            await shutdown_event.wait()
        except asyncio.CancelledError:
            raise
        finally:
            await server.stop()

    try:
        asyncio.run(_run_forever())
    except KeyboardInterrupt:
        pass
    finally:
        instance_guard.release()
    if server._restart_requested:
        try:
            restart_argv = [sys.executable, str(Path(__file__).resolve()), "--data-dir", str(data_dir), "--port", str(args.port), "--udp-port", str(args.udp_port)]
            subprocess.Popen(restart_argv, cwd=str(SCRIPT_DIR), creationflags=windows_no_window_flags(), shell=False)
        except Exception as exc:
            LOGGER.warning("Daemon restart spawn failed: %s", redact_secrets(exc))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
