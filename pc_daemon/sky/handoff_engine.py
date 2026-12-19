"""
JARVIS V7.5 ("Sky-Mode") Wave 5 — Bidirectional `PcOneSoulHandoffEngine`
(`pc_daemon/sky/handoff_engine.py`).

Responsibilities:
- Persisted monotonic `pc_revision` + crash-safe atomic disk outbox (max 50 Wave 4.5-sanitized
  items written via `temp -> fsync -> os.replace`) so reboots never reset revision to 1.
- Live connected-state `1.5s`-coalesced delta sync (`one_soul_sync`, `sync_mode="delta"`).
- Dynamic PC -> Phone pull/push teleport for YouTube (`video_id`, `timestamp_sec`), URLs,
  and selected text (blocks Incognito & banking/password contexts!).
- Deduplicated `"sky_handoff_ack"(handoff_id, status="ok")` calling explicit `pause`
  (NEVER `toggle_play`!) on PC YouTube.
- Locked-PC pre-check on Phone -> PC teleport (`PC_LOCKED_BLOCKED` honestly!), UIPI check
  (`ELEVATED_WINDOW_BLOCKED`), password block, synthetic-input guard via Wave 4.5
  `WindowsShortcutTurbo`, and Tier-B `UnifiedUndoStack` recording.
- Streaming PC -> Phone file teleport: `<= 25MB`, strict blocklist against dangerous
  executables/scripts while permitting safe docs/images/media/code/archives, `<= 256KB` raw
  (`<= 350KB` base64) chunks with SHA-256 and `await asyncio.sleep(0)` event-loop yields.
"""

from __future__ import annotations

import asyncio
import base64
from collections import OrderedDict
import hashlib
import json
import logging
import os
from pathlib import Path
import re
import secrets
import tempfile
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple

from .continuity_engine import is_foreign_noise_only, sanitize_pc_transcript
from .pc_privacy_firewall import PcPrivacyFirewall
from .risk_gate_and_undo import UnifiedUndoStack
from .youtube_smart_engine import is_incognito_window, is_valid_video_id


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.handoff_engine")

MAX_OUTBOX_ITEMS = 50
MAX_HANDOFF_FILE_BYTES = 25 * 1024 * 1024  # 25 MB
MAX_RAW_CHUNK_BYTES = 256 * 1024  # 256 KB raw (~341 KB base64 <= 350 KB)
DEFAULT_DELTA_COALESCE_SEC = 1.5
MAX_ACK_DEDUP = 128

BLOCKED_FILE_EXTENSIONS = frozenset(
    {
        ".exe", ".msi", ".bat", ".cmd", ".ps1", ".vbs", ".js",
        ".apk", ".dex", ".sh", ".dll", ".scr", ".com",
    }
)

ALLOWED_SAFE_FILE_EXTENSIONS = frozenset(
    {
        ".pdf", ".pptx", ".xlsx", ".docx", ".txt", ".md", ".csv", ".json",
        ".py", ".kt", ".png", ".jpg", ".jpeg", ".webp", ".mp3", ".mp4", ".zip",
    }
)

_MIME_BY_EXT = {
    ".pdf": "application/pdf",
    ".pptx": "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    ".xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    ".docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    ".txt": "text/plain",
    ".md": "text/markdown",
    ".csv": "text/csv",
    ".json": "application/json",
    ".py": "text/x-python",
    ".kt": "text/x-kotlin",
    ".png": "image/png",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".webp": "image/webp",
    ".mp3": "audio/mpeg",
    ".mp4": "video/mp4",
    ".zip": "application/zip",
}

_URL_RE = re.compile(r"^https?://\S+$", re.IGNORECASE)


def sanitize_filename(name: str) -> str:
    base = os.path.basename(str(name or "").replace("\\", "/")).strip()
    base = re.sub(r"[^A-Za-z0-9._ -]+", "_", base).strip(". ")
    return base[:120] or "file.bin"


def validate_handoff_file_path(path: Path) -> Tuple[bool, str, str]:
    """
    Validates a PC -> Phone file path against strict executable blocklist,
    safe extensions, and `<= 25MB` limit. Returns `(allowed, reason, mime_type)`.
    """
    p = Path(path)
    if not p.exists() or not p.is_file():
        return (False, "FILE_NOT_FOUND", "")
    ext = p.suffix.lower()
    if ext in BLOCKED_FILE_EXTENSIONS:
        return (False, "EXECUTABLE_TYPE_BLOCKED", "")
    if ext not in ALLOWED_SAFE_FILE_EXTENSIONS:
        return (False, "UNSUPPORTED_FILE_TYPE", "")
    try:
        size = int(p.stat().st_size)
    except OSError:
        return (False, "FILE_STAT_FAILED", "")
    if size <= 0:
        return (False, "EMPTY_FILE", "")
    if size > MAX_HANDOFF_FILE_BYTES:
        return (False, "FILE_TOO_LARGE", "")
    return (True, "", _MIME_BY_EXT.get(ext, "application/octet-stream"))


def _atomic_write_json(path: Path, data: Dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    raw = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    fd, tmp_name = tempfile.mkstemp(prefix=".handoff_", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(raw)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp_name, str(path))
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


class PcOneSoulHandoffEngine:
    """Persisted revision/outbox sync + bidirectional context/YouTube/file teleport engine."""

    def __init__(
        self,
        *,
        state_path: Optional[Path] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        activity_sensor: Any = None,
        youtube_engine: Any = None,
        shortcut_turbo: Any = None,
        undo_stack: Optional[UnifiedUndoStack] = None,
        uia_engine: Any = None,
        integrity_backend: Any = None,
        continuity_engine: Any = None,
        on_push_emit: Optional[Callable[[Dict[str, Any]], Any]] = None,
        has_push_client_fn: Optional[Callable[[], bool]] = None,
        wall_ms_fn: Callable[[], int] = lambda: int(time.time() * 1000),
        delta_coalesce_sec: float = DEFAULT_DELTA_COALESCE_SEC,
    ) -> None:
        self._lock = threading.RLock()
        self.state_path = Path(state_path) if state_path is not None else None
        self.firewall = firewall or PcPrivacyFirewall()
        self.activity_sensor = activity_sensor
        self.youtube_engine = youtube_engine
        self.shortcut_turbo = shortcut_turbo
        self.undo_stack = undo_stack
        self.uia_engine = uia_engine
        self.integrity_backend = integrity_backend
        self.continuity_engine = continuity_engine
        self._on_push_emit = on_push_emit
        self._has_push_client_fn = has_push_client_fn
        self._wall_ms_fn = wall_ms_fn
        self.delta_coalesce_sec = max(0.05, float(delta_coalesce_sec))

        self._pc_revision: int = 0
        self._last_android_revision: int = 0
        self._outbox: List[Dict[str, Any]] = []
        self._acked_handoffs: "OrderedDict[str, str]" = OrderedDict()
        self._active_transfers_cancel: bool = False
        self._delta_task: Optional[asyncio.Task[None]] = None
        self._pending_delta_dirty: bool = False

        self._teleports_pc_to_phone: int = 0
        self._teleports_phone_to_pc: int = 0
        self._youtube_timestamps: int = 0

        self._load_state()

    def set_push_transport(
        self,
        *,
        emit_cb: Optional[Callable[[Dict[str, Any]], Any]] = None,
        has_client_fn: Optional[Callable[[], bool]] = None,
    ) -> None:
        with self._lock:
            self._on_push_emit = emit_cb
            self._has_push_client_fn = has_client_fn

    def _has_push_client(self) -> bool:
        with self._lock:
            fn = self._has_push_client_fn
        if fn is None:
            return False
        try:
            return bool(fn())
        except Exception:
            return False

    def _emit_push(self, frame: Dict[str, Any]) -> bool:
        with self._lock:
            cb = self._on_push_emit
        if cb is not None and self._has_push_client():
            try:
                cb(frame)
                return True
            except Exception as exc:
                LOGGER.debug("Handoff push emit failed: %s", exc)
        return False

    def _load_state(self) -> None:
        if self.state_path is None or not self.state_path.exists():
            return
        try:
            raw = json.loads(self.state_path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                self._pc_revision = max(0, int(raw.get("pc_revision", 0) or 0))
                self._last_android_revision = max(0, int(raw.get("android_revision", 0) or 0))
                items = raw.get("outbox")
                if isinstance(items, list):
                    self._outbox = [x for x in items if isinstance(x, dict)][-MAX_OUTBOX_ITEMS:]
        except Exception as exc:
            LOGGER.debug("Handoff state load degraded cleanly: %s", exc)

    def _persist_state_locked(self) -> None:
        if self.state_path is None:
            return
        try:
            _atomic_write_json(
                self.state_path,
                {
                    "pc_revision": self._pc_revision,
                    "android_revision": self._last_android_revision,
                    "outbox": self._outbox[-MAX_OUTBOX_ITEMS:],
                    "updated_at_ms": int(self._wall_ms_fn()),
                },
            )
        except Exception as exc:
            LOGGER.debug("Handoff state persist warning: %s", exc)

    @property
    def pc_revision(self) -> int:
        with self._lock:
            return self._pc_revision

    @property
    def outbox_depth(self) -> int:
        with self._lock:
            return len(self._outbox)

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "handoff_teleports_pc_to_phone": self._teleports_pc_to_phone,
                "handoff_teleports_phone_to_pc": self._teleports_phone_to_pc,
                "handoff_youtube_timestamps": self._youtube_timestamps,
            }

    def bump_revision(self) -> int:
        with self._lock:
            self._pc_revision += 1
            rev = self._pc_revision
            self._persist_state_locked()
            return rev

    def enqueue_outbox_event(self, event: Dict[str, Any]) -> bool:
        """Sanitizes Wave 4.5 control tokens/secrets before persisting to crash-safe bounded outbox."""
        clean_event = self._sanitize_event_payload(dict(event or {}))
        if clean_event is None:
            return False
        with self._lock:
            self._outbox.append(clean_event)
            if len(self._outbox) > MAX_OUTBOX_ITEMS:
                self._outbox = self._outbox[-MAX_OUTBOX_ITEMS:]
            self._persist_state_locked()
            return True

    def _sanitize_event_payload(self, item: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        out: Dict[str, Any] = {}
        for k, v in item.items():
            if isinstance(v, str) and k in ("text", "summary", "reason", "label"):
                clean, _stripped, _emos = sanitize_pc_transcript(v)
                if k == "text" and (not clean or is_foreign_noise_only(clean)):
                    return None
                out[k] = self.firewall.scrub_text(clean).sanitized_text
            elif isinstance(v, list) and k == "recent_turns":
                clean_turns = []
                for t in v:
                    if not isinstance(t, dict):
                        continue
                    tc, _, _ = sanitize_pc_transcript(str(t.get("text") or ""))
                    if tc and not is_foreign_noise_only(tc):
                        nt = dict(t)
                        nt["text"] = self.firewall.scrub_text(tc).sanitized_text
                        clean_turns.append(nt)
                out[k] = clean_turns
            else:
                out[k] = v
        return out

    def emit_or_enqueue_event(self, event: Dict[str, Any]) -> bool:
        """Emits immediately on `supportsPush` client, otherwise queues in crash-safe atomic outbox."""
        clean = self._sanitize_event_payload(dict(event or {}))
        if clean is None:
            return False
        if self._emit_push(clean):
            return True
        return self.enqueue_outbox_event(clean)

    def flush_outbox(self) -> int:
        """Flushes all queued events chronologically when Android reconnects with `supportsPush: true`."""
        if not self._has_push_client():
            return 0
        with self._lock:
            pending = list(self._outbox)
            self._outbox.clear()
            self._persist_state_locked()
        sent = 0
        for idx, ev in enumerate(pending):
            if self._emit_push(ev):
                sent += 1
            else:
                with self._lock:
                    self._outbox = pending[idx:] + self._outbox
                    self._outbox = self._outbox[-MAX_OUTBOX_ITEMS:]
                    self._persist_state_locked()
                break
        return sent

    def build_canonical_sync_envelope(self, *, sync_mode: str = "delta") -> Dict[str, Any]:
        """Builds canonical Wave 5 `one_soul_sync` envelope from live `PcContinuityEngine`."""
        rev = self.bump_revision()
        raw_state: Dict[str, Any] = {}
        if self.continuity_engine is not None and hasattr(self.continuity_engine, "export_canonical_one_soul_dict"):
            try:
                raw_state = dict(self.continuity_engine.export_canonical_one_soul_dict() or {})
            except Exception:
                raw_state = {}
        elif self.continuity_engine is not None and hasattr(self.continuity_engine, "export_one_soul_sync_payload"):
            try:
                raw_state = dict(self.continuity_engine.export_one_soul_sync_payload() or {})
            except Exception:
                raw_state = {}
        state_hash = hashlib.sha256(
            json.dumps(
                {
                    "rev": rev,
                    "mood": raw_state.get("current_mood", ""),
                    "turns": len(raw_state.get("recent_turns", []) or []),
                    "lang": raw_state.get("active_language", ""),
                },
                sort_keys=True,
            ).encode("utf-8")
        ).hexdigest()[:16]

        raw_turns = raw_state.get("recent_turns") or raw_state.get("recentTurns") or []
        clean_turns: List[Dict[str, Any]] = []
        for idx, t in enumerate(raw_turns[-20:]):
            if not isinstance(t, dict):
                continue
            ct, _, _ = sanitize_pc_transcript(str(t.get("text") or ""))
            if not ct or is_foreign_noise_only(ct):
                continue
            clean_turns.append(
                {
                    "turn_id": str(t.get("turn_id") or t.get("id") or f"pc_{rev}_{idx}"),
                    "role": str(t.get("role") or "assistant"),
                    "text": self.firewall.scrub_text(ct).sanitized_text,
                    "timestamp_ms": int(t.get("timestamp_ms") or self._wall_ms_fn()),
                    "origin_device": str(t.get("origin_device") or "pc"),
                }
            )

        return {
            "type": "one_soul_sync",
            "origin_device": "pc",
            "sync_mode": "full" if sync_mode == "full" else "delta",
            "pc_revision": rev,
            "android_revision": int(self._last_android_revision),
            "state_hash": state_hash,
            "updated_at_ms": int(self._wall_ms_fn()),
            "bond_stage": raw_state.get("bond_stage"),
            "bond_score": raw_state.get("bond_score"),
            "roast_tolerance": raw_state.get("roast_tolerance"),
            "current_mood": raw_state.get("current_mood", ""),
            "active_language": raw_state.get("active_language", ""),
            "last_vocal_cue": raw_state.get("last_vocal_cue", ""),
            "quiet_mode": bool(raw_state.get("quiet_mode", False)),
            "empathy_lock": bool(raw_state.get("empathy_lock", False)),
            "stress_override": bool(raw_state.get("stress_override", False)),
            "neuro_state": dict(raw_state.get("neuro_state") or {}),
            "emotional_arc": dict(raw_state.get("emotional_arc") or {}),
            "recent_turns": clean_turns,
            "living_vaults": dict(raw_state.get("living_vaults") or {}),
            "self_corrections": list(raw_state.get("self_corrections") or []),
        }

    def schedule_live_delta_push(self, *, immediate: bool = False) -> Optional[Dict[str, Any]]:
        """Coalesced `1.5s` live connected-state delta push (or outbox queue when disconnected)."""
        if immediate:
            env = self.build_canonical_sync_envelope(sync_mode="delta")
            self.emit_or_enqueue_event(env)
            return env
        with self._lock:
            self._pending_delta_dirty = True
        try:
            loop = asyncio.get_running_loop()
        except RuntimeError:
            env = self.build_canonical_sync_envelope(sync_mode="delta")
            self.emit_or_enqueue_event(env)
            return env
        with self._lock:
            if self._delta_task is not None and not self._delta_task.done():
                return None

            async def _flush_after_coalesce() -> None:
                try:
                    await asyncio.sleep(self.delta_coalesce_sec)
                    with self._lock:
                        if not self._pending_delta_dirty:
                            return
                        self._pending_delta_dirty = False
                    env = self.build_canonical_sync_envelope(sync_mode="delta")
                    self.emit_or_enqueue_event(env)
                except asyncio.CancelledError:
                    return
                finally:
                    with self._lock:
                        self._delta_task = None

            self._delta_task = loop.create_task(_flush_after_coalesce(), name="jarvis_sky_delta_push")
        return None

    def record_remote_android_revision(self, android_rev: int) -> None:
        if android_rev > 0:
            with self._lock:
                if android_rev > self._last_android_revision:
                    self._last_android_revision = int(android_rev)
                    self._persist_state_locked()

    def handle_pull_request(self, envelope: Dict[str, Any]) -> Dict[str, Any]:
        """Handles `"sky_handoff_pull_request"` (`PC -> Phone` context/YouTube/URL/text teleport)."""
        handoff_id = str(envelope.get("handoff_id") or f"ho_{secrets.token_hex(6)}").strip()
        kind = str(envelope.get("kind") or "auto").strip().lower()
        now_ms = int(self._wall_ms_fn())

        # 1. Try active YouTube state first when kind is auto or youtube
        if kind in ("auto", "youtube") and self.youtube_engine is not None:
            yt_state = None
            try:
                yt_state = self.youtube_engine.extract_active_youtube_state()
            except Exception:
                yt_state = None
            if yt_state is not None:
                st_dict = yt_state if isinstance(yt_state, dict) else {
                    "videoId": getattr(yt_state, "video_id", ""),
                    "timestampSec": getattr(yt_state, "timestamp_sec", 0),
                    "title": getattr(yt_state, "title", ""),
                    "browser": getattr(yt_state, "browser", ""),
                    "url": getattr(yt_state, "url", ""),
                }
                title = str(st_dict.get("title") or "")
                browser = str(st_dict.get("browser") or "")
                vid = str(st_dict.get("videoId") or st_dict.get("video_id") or "").strip()
                if is_incognito_window(title):
                    return {"ok": False, "error": "PRIVACY_BLOCKED_INCOGNITO", "handoff_id": handoff_id}
                if is_valid_video_id(vid):
                    ts_sec = max(0, int(st_dict.get("timestampSec") or st_dict.get("timestamp_sec") or 0))
                    payload = {
                        "type": "sky_handoff_teleport",
                        "handoff_id": handoff_id,
                        "direction": "pc_to_phone",
                        "kind": "youtube",
                        "video_id": vid,
                        "timestamp_sec": ts_sec,
                        "browser": browser,
                        "title": self.firewall.scrub_text(title).sanitized_text,
                        "url": f"https://www.youtube.com/watch?v={vid}" + (f"&t={ts_sec}s" if ts_sec > 0 else ""),
                        "text": "",
                        "transfer_id": "",
                        "filename": "",
                        "mime_type": "",
                        "total_bytes": 0,
                        "total_chunks": 0,
                        "expected_sha256": "",
                        "timestamp_ms": now_ms,
                    }
                    with self._lock:
                        self._teleports_pc_to_phone += 1
                        self._youtube_timestamps += 1
                    self._emit_push(payload)
                    return {"ok": True, **payload}

        # 2. Fallback: active foreground URL / selected text via Wave 1 UIA
        url = ""
        text = ""
        title = ""
        if self.uia_engine is not None and hasattr(self.uia_engine, "capture_active_snapshot"):
            try:
                snap = self.uia_engine.capture_active_snapshot()
                title = str(getattr(snap, "window_title", "") or "")
                proc = str(getattr(snap, "process_name", "") or "")
                if is_incognito_window(title) or not self.firewall.evaluate_context(process_name=proc, window_title=title).allowed:
                    return {"ok": False, "error": "PRIVACY_BLOCKED", "handoff_id": handoff_id}
                url = str(getattr(snap, "url", "") or "")
                text = str(getattr(snap, "selected_text", "") or "")
            except Exception:
                pass

        if not url and not text:
            return {"ok": False, "error": "NOTHING_TO_TELEPORT", "handoff_id": handoff_id}

        chosen_kind = "url" if (kind == "url" or (kind == "auto" and url)) else "text"
        payload = {
            "type": "sky_handoff_teleport",
            "handoff_id": handoff_id,
            "direction": "pc_to_phone",
            "kind": chosen_kind,
            "video_id": "",
            "timestamp_sec": 0,
            "browser": "",
            "title": self.firewall.scrub_text(title).sanitized_text,
            "url": url if chosen_kind == "url" else "",
            "text": self.firewall.scrub_text(text).sanitized_text if chosen_kind == "text" else "",
            "transfer_id": "",
            "filename": "",
            "mime_type": "",
            "total_bytes": 0,
            "total_chunks": 0,
            "expected_sha256": "",
            "timestamp_ms": now_ms,
        }
        with self._lock:
            self._teleports_pc_to_phone += 1
        self._emit_push(payload)
        return {"ok": True, **payload}

    def handle_incoming_teleport(self, envelope: Dict[str, Any]) -> Dict[str, Any]:
        """Handles `Phone -> PC` `"sky_handoff_teleport"` with locked-PC, UIPI, privacy & undo guards."""
        handoff_id = str(envelope.get("handoff_id") or f"ho_{secrets.token_hex(6)}").strip()
        kind = str(envelope.get("kind") or "auto").strip().lower()
        video_id = str(envelope.get("video_id") or "").strip()
        ts_sec = max(0, int(envelope.get("timestamp_sec") or 0))
        url = str(envelope.get("url") or "").strip()
        text = str(envelope.get("text") or "")

        # 1. Locked-PC check MUST run first — never fake success!
        if self.activity_sensor is not None:
            snap = self.activity_sensor.sample()
            if not snap.pc_unlocked:
                ack = {
                    "type": "sky_handoff_ack",
                    "handoff_id": handoff_id,
                    "transfer_id": "",
                    "status": "error",
                    "reason": "PC_LOCKED_BLOCKED",
                }
                self._emit_push(ack)
                return {"ok": False, **ack}

        # 2. YouTube handoff with exact video_id + timestamp_sec
        if (kind == "youtube" or (kind == "auto" and video_id)) and is_valid_video_id(video_id):
            if self.youtube_engine is not None and (hasattr(self.youtube_engine, "play_sync") or hasattr(self.youtube_engine, "play_smart")):
                watch_url = f"https://www.youtube.com/watch?v={video_id}" + (f"&t={ts_sec}s" if ts_sec > 0 else "")
                if hasattr(self.youtube_engine, "play_sync"):
                    res = self.youtube_engine.play_sync(
                        watch_url,
                        browser=envelope.get("browser") or None,
                        start_timestamp_sec=ts_sec,
                    )
                else:
                    res = self.youtube_engine.play_smart(watch_url, envelope.get("browser") or None, start_timestamp_sec=ts_sec)
                ok = bool(isinstance(res, dict) and res.get("ok", True))
                with self._lock:
                    self._teleports_phone_to_pc += 1
                    self._youtube_timestamps += 1
                ack = {
                    "type": "sky_handoff_ack",
                    "handoff_id": handoff_id,
                    "transfer_id": "",
                    "status": "ok" if ok else "error",
                    "reason": "" if ok else str((res or {}).get("error") or "YOUTUBE_PLAY_FAILED"),
                }
                self._emit_push(ack)
                return {"ok": ok, **ack}

        # 3. Safe URL handoff
        if kind == "url" or (kind == "auto" and _URL_RE.match(url)):
            if not _URL_RE.match(url) or is_incognito_window(url):
                ack = {
                    "type": "sky_handoff_ack",
                    "handoff_id": handoff_id,
                    "transfer_id": "",
                    "status": "error",
                    "reason": "INVALID_OR_BLOCKED_URL",
                }
                self._emit_push(ack)
                return {"ok": False, **ack}
            with self._lock:
                self._teleports_phone_to_pc += 1
            ack = {
                "type": "sky_handoff_ack",
                "handoff_id": handoff_id,
                "transfer_id": "",
                "status": "ok",
                "reason": "",
            }
            self._emit_push(ack)
            return {"ok": True, "url": url, **ack}

        # 4. Cursor text injection (Tier B): UIPI + password block + synthetic-input guard + UnifiedUndoStack
        if kind == "text" or text:
            if self.integrity_backend is not None and self.uia_engine is not None:
                try:
                    hwnd = int(getattr(self.uia_engine, "get_foreground_hwnd", lambda: 0)())
                    if hwnd:
                        integ = self.integrity_backend.get_window_integrity(hwnd)
                        if bool(getattr(integ, "is_elevated", False)):
                            ack = {
                                "type": "sky_handoff_ack",
                                "handoff_id": handoff_id,
                                "transfer_id": "",
                                "status": "error",
                                "reason": "ELEVATED_WINDOW_BLOCKED",
                            }
                            self._emit_push(ack)
                            return {"ok": False, **ack}
                except Exception:
                    pass
            pw_check = self.firewall.scrub_text(text)
            if not pw_check.allowed:
                ack = {
                    "type": "sky_handoff_ack",
                    "handoff_id": handoff_id,
                    "transfer_id": "",
                    "status": "error",
                    "reason": "PRIVACY_BLOCKED",
                }
                self._emit_push(ack)
                return {"ok": False, **ack}

            clean_text = pw_check.sanitized_text or text
            ok = False
            if self.shortcut_turbo is not None and hasattr(self.shortcut_turbo, "type_text_safe"):
                res = self.shortcut_turbo.type_text_safe(clean_text, clear_first=False)
                ok = bool(isinstance(res, dict) and res.get("ok", False))
            elif self.shortcut_turbo is not None and hasattr(self.shortcut_turbo, "input_backend"):
                # Inside synthetic-input guard so HumanInputYieldMonitor never self-yields!
                ym = getattr(self.shortcut_turbo, "yield_monitor", None)
                if ym is not None and hasattr(ym, "begin_synthetic"):
                    ym.begin_synthetic()
                try:
                    r = self.shortcut_turbo.input_backend.send_text(clean_text, clear_first=False)
                    ok = bool(isinstance(r, dict) and r.get("ok", True))
                finally:
                    if ym is not None and hasattr(ym, "end_synthetic"):
                        ym.end_synthetic()
            if ok and self.undo_stack is not None:
                try:
                    self.undo_stack.push_text_entry(
                        hwnd=0,
                        window_title="handoff_teleport",
                        previous_text="",
                        new_text=clean_text,
                        method_used="synthetic_type",
                    )
                except Exception:
                    pass
            if ok:
                with self._lock:
                    self._teleports_phone_to_pc += 1
            ack = {
                "type": "sky_handoff_ack",
                "handoff_id": handoff_id,
                "transfer_id": "",
                "status": "ok" if ok else "error",
                "reason": "" if ok else "TEXT_INJECT_FAILED",
            }
            self._emit_push(ack)
            return {"ok": ok, **ack}

        ack = {
            "type": "sky_handoff_ack",
            "handoff_id": handoff_id,
            "transfer_id": "",
            "status": "error",
            "reason": "EMPTY_TELEPORT_PAYLOAD",
        }
        self._emit_push(ack)
        return {"ok": False, **ack}

    def handle_handoff_ack(self, envelope: Dict[str, Any]) -> Dict[str, Any]:
        """Deduplicates `handoff_id` and executes explicit `pause` (NEVER toggle!) on PC YouTube."""
        handoff_id = str(envelope.get("handoff_id") or "").strip()
        status = str(envelope.get("status") or "").strip().lower()
        if not handoff_id:
            return {"ok": False, "error": "HANDOFF_ID_REQUIRED"}
        with self._lock:
            if handoff_id in self._acked_handoffs:
                return {"ok": True, "deduplicated": True, "handoff_id": handoff_id}
            self._acked_handoffs[handoff_id] = status
            while len(self._acked_handoffs) > MAX_ACK_DEDUP:
                self._acked_handoffs.popitem(last=False)
        paused = False
        if status == "ok" and self.youtube_engine is not None:
            try:
                if hasattr(self.youtube_engine, "control_sync"):
                    self.youtube_engine.control_sync("pause")
                    paused = True
                elif hasattr(self.youtube_engine, "control_playback"):
                    self.youtube_engine.control_playback("pause")
                    paused = True
                elif hasattr(self.youtube_engine, "control"):
                    self.youtube_engine.control("pause")
                    paused = True
            except Exception as exc:
                LOGGER.debug("Explicit YouTube pause after ACK failed: %s", exc)
        return {"ok": True, "deduplicated": False, "handoff_id": handoff_id, "paused": paused}

    async def send_file_to_phone(self, path: Path, *, handoff_id: Optional[str] = None) -> Dict[str, Any]:
        """
        Streams a safe PC file (`<= 25MB`) to Android in `<= 256KB` raw (`<= 350KB` base64)
        sequential chunks with SHA-256 verification and `await asyncio.sleep(0)` loop yields.
        """
        p = Path(path)
        allowed, reason, mime = validate_handoff_file_path(p)
        hid = (handoff_id or f"ho_{secrets.token_hex(6)}").strip()
        if not allowed:
            return {"ok": False, "error": reason, "handoff_id": hid}

        safe_name = sanitize_filename(p.name)
        total_bytes = int(p.stat().st_size)
        sha = hashlib.sha256()
        with open(p, "rb") as fh:
            while True:
                buf = fh.read(65536)
                if not buf:
                    break
                sha.update(buf)
        expected_sha256 = sha.hexdigest()
        total_chunks = max(1, (total_bytes + MAX_RAW_CHUNK_BYTES - 1) // MAX_RAW_CHUNK_BYTES)
        transfer_id = f"tr_{secrets.token_hex(6)}"

        header = {
            "type": "sky_handoff_teleport",
            "handoff_id": hid,
            "direction": "pc_to_phone",
            "kind": "file",
            "video_id": "",
            "timestamp_sec": 0,
            "browser": "",
            "title": safe_name,
            "url": "",
            "text": "",
            "transfer_id": transfer_id,
            "filename": safe_name,
            "mime_type": mime,
            "total_bytes": total_bytes,
            "total_chunks": total_chunks,
            "expected_sha256": expected_sha256,
            "timestamp_ms": int(self._wall_ms_fn()),
        }
        self._emit_push(header)

        self._active_transfers_cancel = False
        sent_chunks = 0
        with open(p, "rb") as fh:
            for idx in range(total_chunks):
                if self._active_transfers_cancel:
                    return {"ok": False, "error": "CANCELLED_BY_KILL_SWITCH", "transfer_id": transfer_id, "sent_chunks": sent_chunks}
                raw_chunk = fh.read(MAX_RAW_CHUNK_BYTES)
                chunk_frame = {
                    "type": "sky_handoff_file_chunk",
                    "handoff_id": hid,
                    "transfer_id": transfer_id,
                    "chunk_index": idx,
                    "total_chunks": total_chunks,
                    "data_b64": base64.b64encode(raw_chunk).decode("ascii"),
                }
                self._emit_push(chunk_frame)
                sent_chunks += 1
                await asyncio.sleep(0)

        with self._lock:
            self._teleports_pc_to_phone += 1
        return {
            "ok": True,
            "handoff_id": hid,
            "transfer_id": transfer_id,
            "filename": safe_name,
            "total_bytes": total_bytes,
            "total_chunks": sent_chunks,
            "expected_sha256": expected_sha256,
        }

    def cancel_active_transfers(self) -> None:
        self._active_transfers_cancel = True

    async def stop(self) -> None:
        self._active_transfers_cancel = True
        with self._lock:
            dt = self._delta_task
            self._delta_task = None
        if dt is not None:
            dt.cancel()
            try:
                await dt
            except (asyncio.CancelledError, Exception):
                pass
