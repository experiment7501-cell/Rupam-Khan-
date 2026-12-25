"""
Wave 5B-1 — Real Chrome 136+ / 144+ / Edge / Brave Loopback CDP Engine (`cdp_browser_engine.py`).

Enforces strict security and real-world Chromium invariants:
- STRICT LOOPBACK ONLY (`127.0.0.1`, `::1`, `localhost`) — rejects `0.0.0.0` and remote hosts.
- Chrome 136+/144+ 2-Path Discovery:
  * Path A (Direct WS Persistent Attach): Reads `DevToolsActivePort` strictly READ-ONLY
    (NEVER modifies or deletes Chrome's live file!) and connects DIRECTLY to
    `ws://127.0.0.1:<port><path>` WITHOUT gating on HTTP `/json/version` (Chrome M144+
    `chrome://inspect/#remote-debugging` is WebSocket-only and returns 404 on `/json/version`!).
    Uses a generous `25-30s` user-approval timeout with live status callback and maintains
    ONE persistent browser-level WS connection multiplexing `type == "page"` tabs via
    `Target.attachToTarget(..., flatten=True)` so users never get popup spam!
  * Path B (Chrome 136+ Managed Profile Fallback): Launches Chrome/Edge/Brave with a
    dedicated non-default `--user-data-dir` (`%LOCALAPPDATA%\\Jarvis\\ChromeAutomationProfile`),
    `--remote-debugging-port=<port>`, and `--no-first-run`, polling `/json/version` adaptively
    via `wait_until`.
- Pure Python stdlib RFC 6455 loopback WS client fallback (zero new pip deps, NO unauthorized
  `Origin` header).
- Real SPA-safe actions: `get_pruned_dom_tree` (password values strictly redacted as
  `"[REDACTED_PASSWORD]"`), `click_element` (`DOM.scrollIntoViewIfNeeded` + `DOM.getContentQuads`
  centroid / `DOM.getBoxModel` fallback + `Input.dispatchMouseEvent` + `Emulation.setFocusEmulationEnabled`
  reset in `finally`), `fill_element` (`DOM.focus` + select-all/clear + `Input.insertText` + native
  prototype setter fallback for `date`/`number`), `wait_for_selector`, `extract_text`, `capture_screenshot`.
"""

from __future__ import annotations

import asyncio
import base64
from dataclasses import dataclass, field
import hashlib
import ipaddress
import json
import logging
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Callable, Dict, List, Optional, Protocol, Sequence, Tuple, runtime_checkable

from .desktop_guards import CREATE_NO_WINDOW, wait_until

LOGGER = logging.getLogger("jarvis.pc_daemon.sky.cdp")

DEFAULT_CDP_PORT = 9222
DEFAULT_CONSENT_TIMEOUT_SEC = 28.0
DEFAULT_MANAGED_LAUNCH_TIMEOUT_SEC = 15.0
_WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

_ALLOWED_LOOPBACK_HOSTS = frozenset({"127.0.0.1", "::1", "localhost"})


def is_strict_loopback_ws_url(ws_url: str) -> bool:
    """Strictly allows only `ws://` or `wss://` loopback targets (`127.0.0.1`, `::1`, `localhost`)."""
    raw = str(ws_url or "").strip()
    if not raw:
        return False
    parsed = urllib.parse.urlsplit(raw)
    if parsed.scheme.lower() not in ("ws", "wss"):
        return False
    host = (parsed.hostname or "").strip().lower()
    if host in ("0.0.0.0", "::", ""):
        return False
    if host in _ALLOWED_LOOPBACK_HOSTS:
        return True
    try:
        ip = ipaddress.ip_address(host)
        return bool(ip.is_loopback)
    except ValueError:
        return False


def is_real_page_target(target: Dict[str, Any]) -> bool:
    """Filters strictly to real `type == 'page'` tabs (excludes `devtools://`, extensions, omnibox)."""
    if str(target.get("type") or "").strip().lower() != "page":
        return False
    url = str(target.get("url") or "").strip().lower()
    if url.startswith(("devtools://", "chrome-extension://", "edge-extension://", "chrome://omnibox", "chrome-search://")):
        return False
    return True


def default_devtools_active_port_candidates() -> List[Path]:
    """Returns standard Chrome / Edge / Brave `DevToolsActivePort` candidate paths (READ-ONLY)."""
    out: List[Path] = []
    if sys.platform == "win32":
        local_app = os.environ.get("LOCALAPPDATA") or ""
        if local_app:
            base = Path(local_app)
            out.extend(
                [
                    base / "Google" / "Chrome" / "User Data" / "DevToolsActivePort",
                    base / "Microsoft" / "Edge" / "User Data" / "DevToolsActivePort",
                    base / "BraveSoftware" / "Brave-Browser" / "User Data" / "DevToolsActivePort",
                ]
            )
    else:
        home = Path.home()
        out.extend(
            [
                home / ".config" / "google-chrome" / "DevToolsActivePort",
                home / ".config" / "chromium" / "DevToolsActivePort",
                home / ".config" / "microsoft-edge" / "DevToolsActivePort",
                home / ".config" / "BraveSoftware" / "Brave-Browser" / "DevToolsActivePort",
            ]
        )
    return out


def parse_devtools_active_port_file(path: Path) -> Optional[str]:
    """
    Strictly READ-ONLY parser for Chromium `DevToolsActivePort` (Line 1: port, Line 2: ws path).
    NEVER modifies or deletes the file. Returns validated loopback `ws://127.0.0.1:<port><path>`.
    """
    try:
        if not path.is_file():
            return None
        content = path.read_text(encoding="utf-8", errors="replace")
        lines = [ln.strip() for ln in content.splitlines() if ln.strip()]
        if not lines:
            return None
        port = int(lines[0])
        if port < 1 or port > 65535:
            return None
        ws_path = lines[1] if len(lines) >= 2 else "/devtools/browser"
        if not ws_path.startswith("/"):
            ws_path = "/" + ws_path
        ws_url = f"ws://127.0.0.1:{port}{ws_path}"
        return ws_url if is_strict_loopback_ws_url(ws_url) else None
    except (OSError, ValueError):
        return None


def get_managed_automation_profile_dir() -> Path:
    """Dedicated non-default Chrome 136+ compliant automation profile directory."""
    if sys.platform == "win32":
        local_app = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(local_app) / "Jarvis" / "ChromeAutomationProfile"
    return Path.home() / ".local" / "share" / "jarvis" / "chrome_automation_profile"


def build_managed_browser_launch_argv(
    browser_exe: str,
    *,
    port: int = DEFAULT_CDP_PORT,
    profile_dir: Optional[Path] = None,
) -> List[str]:
    """
    Builds Chrome 136+ compliant launch flags with a dedicated non-default `--user-data-dir`
    (never attempts `--remote-debugging-port` against the default user profile).
    """
    target_profile = profile_dir or get_managed_automation_profile_dir()
    return [
        str(browser_exe),
        f"--remote-debugging-port={int(port)}",
        f"--user-data-dir={str(target_profile)}",
        "--no-first-run",
        "--no-default-browser-check",
        "--remote-debugging-address=127.0.0.1",
    ]


def find_installed_chromium_binary() -> Optional[str]:
    if sys.platform == "win32":
        candidates: List[Path] = []
        for env_key in ("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"):
            root = os.environ.get(env_key)
            if not root:
                continue
            r = Path(root)
            candidates.extend(
                [
                    r / "Google" / "Chrome" / "Application" / "chrome.exe",
                    r / "Microsoft" / "Edge" / "Application" / "msedge.exe",
                    r / "BraveSoftware" / "Brave-Browser" / "Application" / "brave.exe",
                ]
            )
        for p in candidates:
            if p.is_file():
                return str(p)
    for name in ("google-chrome", "chromium", "chromium-browser", "microsoft-edge", "brave-browser"):
        found = shutil.which(name)
        if found:
            return found
    return None


def compute_quad_centroid(quad: Sequence[float]) -> Tuple[float, float]:
    """Computes centroid `(x, y)` of an 8-element CDP `DOM.getContentQuads` quad."""
    xs = [float(quad[i]) for i in range(0, min(8, len(quad)), 2)]
    ys = [float(quad[i + 1]) for i in range(0, min(8, len(quad)), 2)]
    if not xs or not ys:
        return (0.0, 0.0)
    return (sum(xs) / len(xs), sum(ys) / len(ys))


def redact_dom_tree_passwords(nodes: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    """Ensures every `input[type=password]` / `is_password` node value is masked."""
    cleaned: List[Dict[str, Any]] = []
    for n in nodes:
        if not isinstance(n, dict):
            continue
        item = dict(n)
        is_pwd = bool(item.get("is_password") or item.get("isPassword"))
        input_type = str(item.get("inputType") or item.get("type") or "").strip().lower()
        if input_type == "password":
            is_pwd = True
        if is_pwd:
            item["is_password"] = True
            item["value"] = "[REDACTED_PASSWORD]"
            item["value_preview"] = "[REDACTED_PASSWORD]"
        cleaned.append(item)
    return cleaned


@dataclass(frozen=True)
class CdpResult:
    ok: bool
    data: Dict[str, Any] = field(default_factory=dict)
    error_code: str = ""
    message: str = ""

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "data": dict(self.data),
            "error_code": self.error_code,
            "message": self.message,
        }


@runtime_checkable
class CdpConnectionProtocol(Protocol):
    is_open: bool

    async def send_cdp(
        self,
        method: str,
        params: Optional[Dict[str, Any]] = None,
        *,
        session_id: Optional[str] = None,
        timeout_sec: float = 10.0,
    ) -> Dict[str, Any]:
        ...

    async def close(self) -> None:
        ...


class StdlibLoopbackWebSocketCdpConnection:
    """
    Minimal RFC 6455 loopback WebSocket client for CDP (zero new external deps,
    NEVER sends an unauthorized `Origin` header).
    """

    def __init__(self, ws_url: str, *, connect_timeout_sec: float = DEFAULT_CONSENT_TIMEOUT_SEC) -> None:
        if not is_strict_loopback_ws_url(ws_url):
            raise ValueError(f"Refusing non-loopback CDP WebSocket URL: {ws_url}")
        self.ws_url = ws_url
        self._connect_timeout_sec = max(1.0, float(connect_timeout_sec))
        self._reader: Optional[asyncio.StreamReader] = None
        self._writer: Optional[asyncio.StreamWriter] = None
        self._next_id = 1
        self._pending: Dict[int, asyncio.Future[Dict[str, Any]]] = {}
        self._reader_task: Optional[asyncio.Task[None]] = None
        self._send_lock = asyncio.Lock()
        self.is_open = False

    async def connect(self) -> None:
        parsed = urllib.parse.urlsplit(self.ws_url)
        host = parsed.hostname or "127.0.0.1"
        port = parsed.port or (443 if parsed.scheme == "wss" else 80)
        path = parsed.path or "/"
        if parsed.query:
            path = f"{path}?{parsed.query}"
        self._reader, self._writer = await asyncio.wait_for(
            asyncio.open_connection(host, port),
            timeout=self._connect_timeout_sec,
        )
        key = base64.b64encode(os.urandom(16)).decode("ascii")
        # Deliberately omit Origin header per Chromium loopback security requirement
        req = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {host}:{port}\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\n"
            "Sec-WebSocket-Version: 13\r\n\r\n"
        )
        self._writer.write(req.encode("ascii"))
        await self._writer.drain()
        header_raw = await asyncio.wait_for(
            self._reader.readuntil(b"\r\n\r\n"),
            timeout=self._connect_timeout_sec,
        )
        status_line = header_raw.split(b"\r\n", 1)[0].decode("ascii", errors="replace")
        if " 101 " not in status_line:
            await self.close()
            raise ConnectionError(f"CDP WS handshake rejected: {status_line}")
        expected_accept = base64.b64encode(
            hashlib.sha1((key + _WS_MAGIC_GUID).encode("ascii")).digest()
        ).decode("ascii")
        headers_text = header_raw.decode("ascii", errors="replace")
        if expected_accept.lower() not in headers_text.lower():
            await self.close()
            raise ConnectionError("Invalid Sec-WebSocket-Accept header from CDP server")
        self.is_open = True
        self._reader_task = asyncio.create_task(self._read_loop())

    async def _write_frame(self, opcode: int, payload: bytes) -> None:
        if self._writer is None:
            raise ConnectionError("CDP WebSocket closed")
        mask_key = os.urandom(4)
        header = bytearray([0x80 | (opcode & 0x0F)])
        length = len(payload)
        if length < 126:
            header.append(0x80 | length)
        elif length < 65536:
            header.append(0x80 | 126)
            header.extend(struct.pack("!H", length))
        else:
            header.append(0x80 | 127)
            header.extend(struct.pack("!Q", length))
        masked = bytes(b ^ mask_key[i % 4] for i, b in enumerate(payload))
        async with self._send_lock:
            self._writer.write(bytes(header) + mask_key + masked)
            await self._writer.drain()

    async def _read_frame(self) -> Optional[Tuple[bool, int, bytes]]:
        assert self._reader is not None
        try:
            head = await self._reader.readexactly(2)
        except asyncio.IncompleteReadError:
            return None
        b0, b1 = head[0], head[1]
        fin = bool(b0 & 0x80)
        opcode = b0 & 0x0F
        is_masked = bool(b1 & 0x80)
        length = b1 & 0x7F
        if length == 126:
            length = struct.unpack("!H", await self._reader.readexactly(2))[0]
        elif length == 127:
            length = struct.unpack("!Q", await self._reader.readexactly(8))[0]
        if length > 64 * 1024 * 1024:
            raise ValueError(f"CDP WS frame exceeds 64MB safety cap: {length}")
        mask_key = await self._reader.readexactly(4) if is_masked else b""
        data = await self._reader.readexactly(length) if length > 0 else b""
        if is_masked:
            data = bytes(b ^ mask_key[i % 4] for i, b in enumerate(data))
        return fin, opcode, data

    def _dispatch_ws_json(self, raw_bytes: bytes) -> None:
        raw_msg = raw_bytes.decode("utf-8", errors="replace")
        try:
            msg = json.loads(raw_msg)
        except json.JSONDecodeError:
            return
        msg_id = msg.get("id")
        if isinstance(msg_id, int):
            fut = self._pending.pop(msg_id, None)
            if fut is not None and not fut.done():
                if "error" in msg:
                    fut.set_exception(RuntimeError(str(msg["error"])))
                else:
                    fut.set_result(msg.get("result") or {})

    async def _read_loop(self) -> None:
        frag_buf = bytearray()
        frag_active = False
        try:
            while self.is_open and self._reader is not None:
                frame = await self._read_frame()
                if frame is None:
                    break
                fin, opcode, data = frame
                # Control frames (may arrive interleaved inside a fragmented message!)
                if opcode == 0x8:  # close
                    break
                if opcode == 0x9:  # ping -> pong
                    await self._write_frame(0xA, data)
                    continue
                if opcode == 0xA:  # pong
                    continue
                if opcode == 0x1:  # text frame start
                    if not fin:
                        frag_buf.clear()
                        frag_buf.extend(data)
                        frag_active = True
                    else:
                        frag_buf.clear()
                        frag_active = False
                        self._dispatch_ws_json(data)
                elif opcode == 0x0 and frag_active:  # continuation frame
                    frag_buf.extend(data)
                    if fin:
                        full_payload = bytes(frag_buf)
                        frag_buf.clear()
                        frag_active = False
                        self._dispatch_ws_json(full_payload)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            LOGGER.debug("CDP WS reader stopped: %s", exc)
        finally:
            self.is_open = False
            for fut in list(self._pending.values()):
                if not fut.done():
                    fut.set_exception(ConnectionError("CDP WebSocket disconnected"))
            self._pending.clear()

    async def send_cdp(
        self,
        method: str,
        params: Optional[Dict[str, Any]] = None,
        *,
        session_id: Optional[str] = None,
        timeout_sec: float = 10.0,
    ) -> Dict[str, Any]:
        if not self.is_open:
            raise ConnectionError("CDP WebSocket not open")
        cid = self._next_id
        self._next_id += 1
        req: Dict[str, Any] = {"id": cid, "method": str(method)}
        if params:
            req["params"] = dict(params)
        if session_id:
            req["sessionId"] = str(session_id)
        fut: asyncio.Future[Dict[str, Any]] = asyncio.get_running_loop().create_future()
        self._pending[cid] = fut
        try:
            await self._write_frame(0x1, json.dumps(req, separators=(",", ":")).encode("utf-8"))
            return await asyncio.wait_for(fut, timeout=max(0.5, float(timeout_sec)))
        finally:
            self._pending.pop(cid, None)

    async def close(self) -> None:
        self.is_open = False
        if self._reader_task is not None and not self._reader_task.done():
            self._reader_task.cancel()
        if self._writer is not None:
            try:
                self._writer.close()
                await self._writer.wait_closed()
            except Exception:
                pass
            self._writer = None
        self._reader = None


class CdpBrowserEngine:
    """
    Persistent single-connection Chrome 136+/144+ loopback CDP Engine.
    Reuses one browser-level WebSocket session across all tab actions to prevent
    repeated Chrome remote-debugging Allow/Deny popups!
    """

    def __init__(
        self,
        *,
        active_port_files: Optional[Sequence[Path]] = None,
        cdp_port: int = DEFAULT_CDP_PORT,
        consent_timeout_sec: float = DEFAULT_CONSENT_TIMEOUT_SEC,
        ws_connector: Optional[Callable[[str, float], Any]] = None,
        http_version_probe: Optional[Callable[[int], Optional[str]]] = None,
        binary_finder: Callable[[], Optional[str]] = find_installed_chromium_binary,
        process_launcher: Optional[Callable[[List[str]], Any]] = None,
        status_cb: Optional[Callable[[str], None]] = None,
        managed_profile_dir: Optional[Path] = None,
    ) -> None:
        self._active_port_files = list(active_port_files) if active_port_files is not None else default_devtools_active_port_candidates()
        self._cdp_port = int(cdp_port)
        self._consent_timeout_sec = max(1.0, float(consent_timeout_sec))
        self._ws_connector = ws_connector
        self._http_version_probe = http_version_probe or self._default_http_version_probe
        self._binary_finder = binary_finder
        self._process_launcher = process_launcher
        self._status_cb = status_cb
        self._managed_profile_dir = managed_profile_dir or get_managed_automation_profile_dir()

        self._conn: Optional[CdpConnectionProtocol] = None
        self._conn_ws_url: str = ""
        self._active_target_id: Optional[str] = None
        self._sessions: Dict[str, str] = {}  # target_id -> session_id
        self._managed_proc: Any = None
        self._connect_lock = asyncio.Lock()

    def _emit_status(self, message: str) -> None:
        if self._status_cb is not None:
            try:
                self._status_cb(message)
            except Exception:
                pass

    def _default_http_version_probe(self, port: int) -> Optional[str]:
        url = f"http://127.0.0.1:{int(port)}/json/version"
        try:
            with urllib.request.urlopen(url, timeout=1.5) as resp:
                data = json.loads(resp.read().decode("utf-8", errors="replace"))
            ws_url = str(data.get("webSocketDebuggerUrl") or "").strip()
            return ws_url if is_strict_loopback_ws_url(ws_url) else None
        except Exception:
            return None

    async def _open_ws(self, ws_url: str, timeout_sec: float) -> CdpConnectionProtocol:
        if not is_strict_loopback_ws_url(ws_url):
            raise ValueError(f"NON_LOOPBACK_CDP_REJECTED:{ws_url}")
        if self._ws_connector is not None:
            conn = await self._ws_connector(ws_url, timeout_sec)
            return conn
        conn = StdlibLoopbackWebSocketCdpConnection(ws_url, connect_timeout_sec=timeout_sec)
        await conn.connect()
        return conn

    def discover_active_port_ws_url(self) -> Optional[str]:
        """Path A helper: strictly READ-ONLY scan of `DevToolsActivePort` files."""
        for candidate in self._active_port_files:
            ws_url = parse_devtools_active_port_file(Path(candidate))
            if ws_url:
                return ws_url
        return None

    async def ensure_connected(self, *, launch_if_missing: bool = True) -> CdpResult:
        async with self._connect_lock:
            if self._conn is not None and getattr(self._conn, "is_open", False):
                return CdpResult(ok=True, data={"wsUrl": self._conn_ws_url, "reused": True})

            # Path A1: Direct WS attach via DevToolsActivePort (NO HTTP /json/version gate — M144+ safe!)
            active_ws = self.discover_active_port_ws_url()
            if active_ws:
                self._emit_status("Waiting for user to click Allow in Chrome remote debugging dialog...")
                try:
                    self._conn = await self._open_ws(active_ws, self._consent_timeout_sec)
                    self._conn_ws_url = active_ws
                    self._sessions.clear()
                    return CdpResult(ok=True, data={"wsUrl": active_ws, "path": "PATH_A_DEVTOOLS_ACTIVE_PORT", "reused": False})
                except ValueError as exc:
                    return CdpResult(ok=False, error_code="CDP_NON_LOOPBACK_REJECTED", message=str(exc))
                except (TimeoutError, asyncio.TimeoutError, ConnectionError, PermissionError, OSError) as exc:
                    return CdpResult(
                        ok=False,
                        error_code="CDP_CONSENT_DENIED_OR_TIMEOUT",
                        message=f"Chrome remote debugging connection denied or timed out: {exc}",
                    )

            # Path A2: Loopback HTTP /json/version probe on configured port
            ver_ws = self._http_version_probe(self._cdp_port)
            if ver_ws:
                if not is_strict_loopback_ws_url(ver_ws):
                    return CdpResult(ok=False, error_code="CDP_NON_LOOPBACK_REJECTED", message=f"Rejected non-loopback CDP URL: {ver_ws}")
                try:
                    self._conn = await self._open_ws(ver_ws, self._consent_timeout_sec)
                    self._conn_ws_url = ver_ws
                    self._sessions.clear()
                    return CdpResult(ok=True, data={"wsUrl": ver_ws, "path": "PATH_A_HTTP_VERSION", "reused": False})
                except Exception as exc:
                    return CdpResult(ok=False, error_code="CDP_CONNECT_FAILED", message=str(exc))

            if not launch_if_missing:
                return CdpResult(ok=False, error_code="CDP_UNAVAILABLE", message="No live loopback CDP endpoint found.")

            # Path B: Dedicated Chrome 136+ managed --user-data-dir fallback
            exe = self._binary_finder()
            if not exe:
                return CdpResult(ok=False, error_code="CDP_UNAVAILABLE", message="No Chromium browser binary found.")
            argv = build_managed_browser_launch_argv(exe, port=self._cdp_port, profile_dir=self._managed_profile_dir)
            try:
                self._managed_profile_dir.mkdir(parents=True, exist_ok=True)
                if self._process_launcher is not None:
                    self._managed_proc = self._process_launcher(argv)
                else:
                    kwargs: Dict[str, Any] = {
                        "stdin": subprocess.DEVNULL,
                        "stdout": subprocess.DEVNULL,
                        "stderr": subprocess.DEVNULL,
                        "shell": False,
                    }
                    if sys.platform == "win32":
                        kwargs["creationflags"] = CREATE_NO_WINDOW
                    self._managed_proc = subprocess.Popen(argv, **kwargs)
            except Exception as exc:
                return CdpResult(ok=False, error_code="CDP_UNAVAILABLE", message=f"Failed launching managed browser: {exc}")

            found, launched_ws = wait_until(
                lambda: self._http_version_probe(self._cdp_port),
                timeout_s=DEFAULT_MANAGED_LAUNCH_TIMEOUT_SEC,
                poll_interval_s=0.1,
            )
            if not found or not launched_ws or not is_strict_loopback_ws_url(launched_ws):
                return CdpResult(ok=False, error_code="CDP_UNAVAILABLE", message="Managed browser did not expose loopback CDP in time.")
            try:
                self._conn = await self._open_ws(launched_ws, 10.0)
                self._conn_ws_url = launched_ws
                self._sessions.clear()
                return CdpResult(
                    ok=True,
                    data={"wsUrl": launched_ws, "path": "PATH_B_MANAGED_PROFILE", "profileDir": str(self._managed_profile_dir), "reused": False},
                )
            except Exception as exc:
                return CdpResult(ok=False, error_code="CDP_CONNECT_FAILED", message=str(exc))

    async def _ensure_session(self, target_id: Optional[str] = None) -> Tuple[str, str]:
        assert self._conn is not None
        tid = target_id or self._active_target_id
        if not tid:
            tabs = await self.list_tabs()
            if not tabs.ok or not tabs.data.get("tabs"):
                created = await self._conn.send_cdp("Target.createTarget", {"url": "about:blank"})
                tid = str(created["targetId"])
            else:
                tid = str(tabs.data["tabs"][0]["targetId"])
        if tid not in self._sessions:
            attached = await self._conn.send_cdp("Target.attachToTarget", {"targetId": tid, "flatten": True})
            self._sessions[tid] = str(attached["sessionId"])
        self._active_target_id = tid
        return tid, self._sessions[tid]

    async def list_tabs(self) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        resp = await self._conn.send_cdp("Target.getTargets")
        raw_targets = resp.get("targetInfos") or []
        pages = [
            {
                "targetId": str(t.get("targetId") or ""),
                "title": str(t.get("title") or ""),
                "url": str(t.get("url") or ""),
                "type": "page",
            }
            for t in raw_targets
            if isinstance(t, dict) and is_real_page_target(t)
        ]
        return CdpResult(ok=True, data={"tabs": pages, "count": len(pages)})

    async def open_tab(self, url: str = "about:blank") -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        resp = await self._conn.send_cdp("Target.createTarget", {"url": str(url or "about:blank")})
        tid = str(resp.get("targetId") or "")
        if not tid:
            return CdpResult(ok=False, error_code="CDP_TAB_CREATE_FAILED", message="No targetId returned.")
        await self._ensure_session(tid)
        return CdpResult(ok=True, data={"targetId": tid, "url": str(url)})

    async def switch_tab(self, target_id: str) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid = str(target_id or "").strip()
        if not tid:
            return CdpResult(ok=False, error_code="MISSING_TARGET_ID", message="targetId is required.")
        await self._conn.send_cdp("Target.activateTarget", {"targetId": tid})
        _, sid = await self._ensure_session(tid)
        return CdpResult(ok=True, data={"targetId": tid, "sessionId": sid})

    async def navigate(self, url: str, *, target_id: Optional[str] = None, timeout_sec: float = 15.0) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        await self._conn.send_cdp("Page.enable", session_id=sid)
        nav = await self._conn.send_cdp("Page.navigate", {"url": str(url)}, session_id=sid, timeout_sec=timeout_sec)
        err_text = str(nav.get("errorText") or "")
        if err_text:
            return CdpResult(ok=False, error_code="CDP_NAVIGATE_ERROR", message=err_text)
        # Poll document.readyState === "complete" adaptively
        deadline = asyncio.get_running_loop().time() + max(1.0, float(timeout_sec))
        while asyncio.get_running_loop().time() < deadline:
            ev = await self._conn.send_cdp(
                "Runtime.evaluate",
                {"expression": "document.readyState", "returnByValue": True},
                session_id=sid,
            )
            val = ((ev.get("result") or {}).get("value") or "")
            if val == "complete":
                break
            await asyncio.sleep(0.05)
        return CdpResult(ok=True, data={"targetId": tid, "url": str(url), "frameId": str(nav.get("frameId") or "")})

    async def get_pruned_dom_tree(self, *, target_id: Optional[str] = None, max_nodes: int = 180) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        await self._conn.send_cdp("Accessibility.enable", session_id=sid)
        ax = await self._conn.send_cdp("Accessibility.getFullAXTree", session_id=sid)
        raw_nodes = ax.get("nodes") or []
        pruned: List[Dict[str, Any]] = []
        for idx, n in enumerate(raw_nodes):
            if len(pruned) >= max_nodes or not isinstance(n, dict):
                break
            if n.get("ignored"):
                continue
            role = str(((n.get("role") or {}).get("value")) or "")
            name = str(((n.get("name") or {}).get("value")) or "")
            val = str(((n.get("value") or {}).get("value")) or "")
            props = n.get("properties") or []
            is_pwd = role.lower() == "password"
            for pr in props:
                if isinstance(pr, dict) and pr.get("name") == "password" and (pr.get("value") or {}).get("value"):
                    is_pwd = True
            node_dict: Dict[str, Any] = {
                "nodeId": n.get("backendDOMNodeId") or n.get("nodeId") or idx,
                "backendNodeId": n.get("backendDOMNodeId"),
                "role": role,
                "name": name[:160],
                "value": "[REDACTED_PASSWORD]" if is_pwd else val[:160],
                "is_password": is_pwd,
            }
            pruned.append(node_dict)
        pruned = redact_dom_tree_passwords(pruned)
        return CdpResult(ok=True, data={"targetId": tid, "nodes": pruned, "count": len(pruned)})

    async def _resolve_element_center(self, sid: str, backend_node_id: int) -> Tuple[float, float]:
        assert self._conn is not None
        await self._conn.send_cdp("DOM.scrollIntoViewIfNeeded", {"backendNodeId": int(backend_node_id)}, session_id=sid)
        try:
            quads_res = await self._conn.send_cdp("DOM.getContentQuads", {"backendNodeId": int(backend_node_id)}, session_id=sid)
            quads = quads_res.get("quads") or []
            if quads and len(quads[0]) >= 8:
                return compute_quad_centroid(quads[0])
        except Exception:
            pass
        box_res = await self._conn.send_cdp("DOM.getBoxModel", {"backendNodeId": int(backend_node_id)}, session_id=sid)
        content = ((box_res.get("model") or {}).get("content")) or []
        if len(content) >= 8:
            return compute_quad_centroid(content)
        raise RuntimeError("ELEMENT_GEOMETRY_UNAVAILABLE")

    async def click_element(
        self,
        backend_node_id: int,
        *,
        target_id: Optional[str] = None,
        background_focus: bool = True,
    ) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        focus_enabled = False
        try:
            if background_focus:
                await self._conn.send_cdp("Emulation.setFocusEmulationEnabled", {"enabled": True}, session_id=sid)
                focus_enabled = True
            cx, cy = await self._resolve_element_center(sid, backend_node_id)
            await self._conn.send_cdp(
                "Input.dispatchMouseEvent",
                {"type": "mouseMoved", "x": cx, "y": cy, "button": "none"},
                session_id=sid,
            )
            await self._conn.send_cdp(
                "Input.dispatchMouseEvent",
                {"type": "mousePressed", "x": cx, "y": cy, "button": "left", "clickCount": 1},
                session_id=sid,
            )
            await self._conn.send_cdp(
                "Input.dispatchMouseEvent",
                {"type": "mouseReleased", "x": cx, "y": cy, "button": "left", "clickCount": 1},
                session_id=sid,
            )
            return CdpResult(ok=True, data={"targetId": tid, "backendNodeId": int(backend_node_id), "x": round(cx, 1), "y": round(cy, 1)})
        except Exception as exc:
            return CdpResult(ok=False, error_code="CDP_CLICK_FAILED", message=str(exc))
        finally:
            if focus_enabled:
                try:
                    await self._conn.send_cdp("Emulation.setFocusEmulationEnabled", {"enabled": False}, session_id=sid)
                except Exception:
                    pass

    async def fill_element(
        self,
        backend_node_id: int,
        text: str,
        *,
        target_id: Optional[str] = None,
        clear_first: bool = True,
        input_type_hint: str = "",
    ) -> CdpResult:
        """
        SPA-safe atomic input fill (React/Vue/Angular/contenteditable/Shadow DOM):
        1. `DOM.focus`
        2. Optional select-all + delete
        3. `Input.insertText` (fires trusted browser-level input events!)
        4. Native prototype setter fallback for special inputs (`date`/`number`).
        """
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        try:
            await self._conn.send_cdp("DOM.focus", {"backendNodeId": int(backend_node_id)}, session_id=sid)
            if input_type_hint.lower() in ("date", "number", "time", "datetime-local"):
                resolved = await self._conn.send_cdp("DOM.resolveNode", {"backendNodeId": int(backend_node_id)}, session_id=sid)
                obj_id = ((resolved.get("object") or {}).get("objectId")) or ""
                if obj_id:
                    await self._conn.send_cdp(
                        "Runtime.callFunctionOn",
                        {
                            "objectId": obj_id,
                            "functionDeclaration": (
                                "function(val) {"
                                "  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;"
                                "  setter.call(this, val);"
                                "  this.dispatchEvent(new Event('input', { bubbles: true }));"
                                "  this.dispatchEvent(new Event('change', { bubbles: true }));"
                                "}"
                            ),
                            "arguments": [{"value": str(text)}],
                        },
                        session_id=sid,
                    )
                    return CdpResult(ok=True, data={"targetId": tid, "backendNodeId": int(backend_node_id), "method": "native_setter"})

            if clear_first:
                await self._conn.send_cdp(
                    "Input.dispatchKeyEvent",
                    {"type": "keyDown", "key": "a", "code": "KeyA", "windowsVirtualKeyCode": 65, "modifiers": 2},
                    session_id=sid,
                )
                await self._conn.send_cdp(
                    "Input.dispatchKeyEvent",
                    {"type": "keyUp", "key": "a", "code": "KeyA", "windowsVirtualKeyCode": 65, "modifiers": 2},
                    session_id=sid,
                )
                await self._conn.send_cdp(
                    "Input.dispatchKeyEvent",
                    {"type": "keyDown", "key": "Backspace", "code": "Backspace", "windowsVirtualKeyCode": 8},
                    session_id=sid,
                )
                await self._conn.send_cdp(
                    "Input.dispatchKeyEvent",
                    {"type": "keyUp", "key": "Backspace", "code": "Backspace", "windowsVirtualKeyCode": 8},
                    session_id=sid,
                )
            await self._conn.send_cdp("Input.insertText", {"text": str(text)}, session_id=sid)
            return CdpResult(ok=True, data={"targetId": tid, "backendNodeId": int(backend_node_id), "method": "insertText"})
        except Exception as exc:
            return CdpResult(ok=False, error_code="CDP_FILL_FAILED", message=str(exc))

    async def wait_for_selector(
        self,
        selector: str,
        *,
        target_id: Optional[str] = None,
        timeout_sec: float = 10.0,
        poll_interval_sec: float = 0.08,
    ) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        sel_json = json.dumps(str(selector))
        deadline = asyncio.get_running_loop().time() + max(0.1, float(timeout_sec))
        while asyncio.get_running_loop().time() < deadline:
            ev = await self._conn.send_cdp(
                "Runtime.evaluate",
                {"expression": f"Boolean(document.querySelector({sel_json}))", "returnByValue": True},
                session_id=sid,
            )
            if bool(((ev.get("result") or {}).get("value"))):
                return CdpResult(ok=True, data={"targetId": tid, "selector": selector, "found": True})
            await asyncio.sleep(poll_interval_sec)
        return CdpResult(ok=False, error_code="CDP_SELECTOR_TIMEOUT", message=f"Selector not found within {timeout_sec:.1f}s: {selector}")

    async def extract_text(self, *, selector: str = "", target_id: Optional[str] = None) -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        if selector:
            expr = f"(document.querySelector({json.dumps(selector)})?.innerText || '').trim()"
        else:
            expr = "(document.body?.innerText || '').trim()"
        ev = await self._conn.send_cdp("Runtime.evaluate", {"expression": expr, "returnByValue": True}, session_id=sid)
        txt = str(((ev.get("result") or {}).get("value")) or "")
        return CdpResult(ok=True, data={"targetId": tid, "text": txt[:20000]})

    async def capture_screenshot(self, *, target_id: Optional[str] = None, fmt: str = "png") -> CdpResult:
        conn_res = await self.ensure_connected()
        if not conn_res.ok:
            return conn_res
        assert self._conn is not None
        tid, sid = await self._ensure_session(target_id)
        res = await self._conn.send_cdp("Page.captureScreenshot", {"format": fmt}, session_id=sid)
        return CdpResult(ok=True, data={"targetId": tid, "base64": str(res.get("data") or ""), "format": fmt})

    async def close(self) -> None:
        if self._conn is not None:
            try:
                await self._conn.close()
            except Exception:
                pass
            self._conn = None
        self._sessions.clear()
        self._active_target_id = None
