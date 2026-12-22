"""
JARVIS V7.5 ("Sky-Mode") Wave 2 — Hybrid Set-of-Mark (SoM) Vision Engine.

Hardened guarantees:
- Auto-triggers on sparse UIA trees (<= 2 actionable nodes) OR 2x failed UIA semantic invoke.
- Strict anti-burn cap: max 1 Vision SoM call per `step_id`.
- UIPI (`ELEVATED_WINDOW_BLOCKED`) + Layer 1 `PcPrivacyFirewall` hard-gate BEFORE capture.
- Layer 2 solid opaque black-box masking over `IsPassword == True` / sensitive UIA rects IN RAM.
- Layer 4 `SecureRamBuffer` (bytearray wiped to 0x00) + `img.close()` in `finally` — ZERO disk files.
- Lazy Pillow in-memory downscale (<= 1280px width) & high-contrast numeric SoM badges,
  with pure-Python stdlib PNG/RGBA fallback for headless CI.
- Dynamic Gemini Vision via `PcGeminiModelResolver` lane `"vision"` (zero hardcoded model IDs).
- Exact 2-stage DPI-V2 coordinate mapping (downscaled -> physical crop -> physical virtual desktop,
  supporting 100/125/150/200% and negative-X/Y multi-monitor coordinates).
- ROI-focused + window visual delta verification after click (ignores blinking cursor noise).
- Fully abortable via shared `AbortToken`.
"""

from __future__ import annotations

import base64
from dataclasses import dataclass, field
import io
import json
import re
import struct
import sys
import threading
import time
import urllib.error
import urllib.request
from typing import Any, Dict, List, Optional, Sequence, Tuple
import zlib

from .pc_model_resolver import LANE_VISION, PcGeminiModelResolver, PcModelOfflineError
from .pc_privacy_firewall import PcPrivacyFirewall, SecureRamBuffer
from .protocols import (
    AbortToken,
    DpiBackend,
    InputBackend,
    MonitorBounds,
    Rect,
    ScreenCaptureBackend,
    UiaNode,
    UiaSnapshot,
    VisionModelTransport,
    WindowIntegrityBackend,
)
from .uia_engine import LazyWindowIntegrityBackend, LazyWindowsDpiBackend


MAX_VISION_WIDTH = 1280
SPARSE_UIA_NODE_THRESHOLD = 2
FAILED_INVOKE_TRIGGER_THRESHOLD = 2
DEFAULT_ROI_HALF_SIZE = 48
DEFAULT_PIXEL_DIFF_THRESHOLD = 12
DEFAULT_ROI_DELTA_MIN_RATIO = 0.015
DEFAULT_WINDOW_DELTA_MIN_RATIO = 0.008

ACTIONABLE_UIA_TYPES = frozenset(
    {
        "Button",
        "Edit",
        "Document",
        "TabItem",
        "MenuItem",
        "CheckBox",
        "ComboBox",
        "Hyperlink",
        "ListItem",
    }
)


@dataclass(frozen=True)
class SomMark:
    mark_id: int
    scaled_x: int
    scaled_y: int
    label: str = ""
    box_scaled: Optional[Rect] = None


@dataclass(frozen=True)
class VisionSomResult:
    ok: bool
    triggered: bool = True
    trigger_reason: str = ""
    step_id: str = ""
    hwnd: int = 0
    model_used: str = ""
    mark_id: Optional[int] = None
    mapped_x: int = 0
    mapped_y: int = 0
    orig_size: Tuple[int, int] = (0, 0)
    scaled_size: Tuple[int, int] = (0, 0)
    masks_applied: int = 0
    bytes_wiped: int = 0
    delta_verified: bool = False
    roi_delta_ratio: float = 0.0
    window_delta_ratio: float = 0.0
    privacy_blocked: bool = False
    elevated_blocked: bool = False
    aborted: bool = False
    cap_hit: bool = False
    error: str = ""
    description: str = ""
    metadata: Dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "triggered": self.triggered,
            "triggerReason": self.trigger_reason,
            "stepId": self.step_id,
            "hwnd": self.hwnd,
            "modelUsed": self.model_used,
            "markId": self.mark_id,
            "mappedX": self.mapped_x,
            "mappedY": self.mapped_y,
            "origSize": list(self.orig_size),
            "scaledSize": list(self.scaled_size),
            "masksApplied": self.masks_applied,
            "bytesWiped": self.bytes_wiped,
            "deltaVerified": self.delta_verified,
            "roiDeltaRatio": round(self.roi_delta_ratio, 5),
            "windowDeltaRatio": round(self.window_delta_ratio, 5),
            "privacyBlocked": self.privacy_blocked,
            "elevatedBlocked": self.elevated_blocked,
            "aborted": self.aborted,
            "capHit": self.cap_hit,
            "error": self.error,
            "description": self.description,
            "metadata": dict(self.metadata),
        }


class UrllibGeminiGenerateTransport:
    """Stdlib HTTPS Gemini `generateContent` transport (zero third-party HTTP deps)."""

    def __init__(
        self,
        base_url: str = "https://generativelanguage.googleapis.com",
        timeout_sec: float = 15.0,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout_sec = max(1.0, float(timeout_sec))

    def generate_content(
        self,
        api_key: str,
        api_version: str,
        model_id: str,
        prompt: str,
        image_bytes: Optional[bytes] = None,
        image_mime: str = "image/png",
        system_instruction: str = "",
        timeout_sec: float = 15.0,
    ) -> str:
        clean_key = (api_key or "").strip()
        if not clean_key:
            raise PcModelOfflineError("Missing API key for online Gemini request.", reason="MISSING_API_KEY")

        model_path = model_id if model_id.startswith("models/") else f"models/{model_id}"
        url = f"{self.base_url}/{api_version}/{model_path}:generateContent?key={clean_key}"
        parts: List[Dict[str, Any]] = [{"text": prompt}]
        if image_bytes:
            parts.append(
                {
                    "inlineData": {
                        "mimeType": image_mime,
                        "data": base64.b64encode(image_bytes).decode("ascii"),
                    }
                }
            )
        body: Dict[str, Any] = {
            "contents": [{"role": "user", "parts": parts}],
            "generationConfig": {"temperature": 0.1},
        }
        if system_instruction:
            body["systemInstruction"] = {"parts": [{"text": system_instruction}]}

        data = json.dumps(body).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=data,
            method="POST",
            headers={"Content-Type": "application/json", "Accept": "application/json"},
        )
        eff_timeout = max(1.0, min(self.timeout_sec, float(timeout_sec)))
        try:
            with urllib.request.urlopen(req, timeout=eff_timeout) as resp:
                raw = resp.read().decode("utf-8", errors="replace")
        except urllib.error.HTTPError as exc:
            raise PcModelOfflineError(f"Gemini HTTP {exc.code}", reason=f"HTTP_{exc.code}") from exc
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            raise PcModelOfflineError(f"Gemini unreachable: {exc}", reason="OFFLINE_UNREACHABLE") from exc

        payload = json.loads(raw or "{}")
        cands = payload.get("candidates") or []
        if not cands:
            return ""
        content = (cands[0] or {}).get("content") or {}
        out_parts = content.get("parts") or []
        return "".join(str(p.get("text") or "") for p in out_parts if isinstance(p, dict)).strip()


def bgra_to_rgba_fast(bgra_bytes: bytes, width: int, height: int) -> bytes:
    """Fast BGRA->RGBA conversion with zero per-pixel Python loops (Pillow raw decode or slice swap)."""
    if not bgra_bytes:
        return b""
    try:
        from PIL import Image  # Optional fast C-level decoder

        img = Image.frombytes("RGBA", (int(width), int(height)), bgra_bytes, "raw", "BGRA")
        return img.tobytes()
    except Exception:
        rgba = bytearray(bgra_bytes)
        rgba[0::4], rgba[2::4] = rgba[2::4], rgba[0::4]
        return bytes(rgba)


class LazyMssScreenCaptureBackend:
    """Lazy `mss` RAM-only screen capture backend (zero disk temp files)."""

    def capture_rect_rgba(self, rect: Optional[Rect] = None) -> Tuple[bytes, int, int]:
        if sys.platform != "win32":
            w = max(1, rect.width) if rect else 64
            h = max(1, rect.height) if rect else 64
            return (bytes(w * h * 4), w, h)
        import mss  # Lazy import strictly inside method

        with mss.mss() as sct:
            if rect is not None and not rect.is_empty:
                mon = {
                    "left": int(rect.left),
                    "top": int(rect.top),
                    "width": int(rect.width),
                    "height": int(rect.height),
                }
            else:
                mon = sct.monitors[0]
            shot = sct.grab(mon)
            rgba = bgra_to_rgba_fast(bytes(shot.bgra), int(shot.width), int(shot.height))
            return (rgba, int(shot.width), int(shot.height))


def should_auto_trigger_vision(
    snapshot: Optional[UiaSnapshot],
    consecutive_invoke_failures: int = 0,
    sparse_threshold: int = SPARSE_UIA_NODE_THRESHOLD,
) -> Tuple[bool, str]:
    """Determines whether Vision SoM fallback should activate automatically."""
    if consecutive_invoke_failures >= FAILED_INVOKE_TRIGGER_THRESHOLD:
        return (True, "invoke_failed_twice")
    if snapshot is None:
        return (True, "sparse_uia_missing")
    if snapshot.privacy_blocked or snapshot.elevated_blocked:
        return (False, "blocked_precheck")
    actionable = [
        n for n in snapshot.nodes
        if n.enabled and n.visible and not n.is_password and n.control_type in ACTIONABLE_UIA_TYPES
    ]
    if len(actionable) <= sparse_threshold:
        return (True, "sparse_uia")
    return (False, "")


def map_som_to_physical_point(
    scaled_x: float,
    scaled_y: float,
    orig_w: int,
    orig_h: int,
    scaled_w: int,
    scaled_h: int,
    capture_rect: Rect,
    dpi_scale_x: float = 1.0,
    dpi_scale_y: float = 1.0,
    capture_rect_is_logical: bool = False,
) -> Tuple[int, int]:
    """
    Exact 2-stage DPI-V2 multi-monitor coordinate mapping:
    - Stage 1: `(scaled_x, scaled_y)` -> `(crop_x, crop_y)` inside captured full-res crop.
    - Stage 2: `(crop_x, crop_y)` -> physical virtual desktop `(phys_x, phys_y)`,
      correctly supporting mixed DPI (100/125/150/200%) AND negative-X / negative-Y monitors.
    """
    sw = max(1, int(scaled_w))
    sh = max(1, int(scaled_h))
    ow = max(1, int(orig_w))
    oh = max(1, int(orig_h))

    sx = max(0.0, min(float(sw - 1), float(scaled_x)))
    sy = max(0.0, min(float(sh - 1), float(scaled_y)))

    # Stage 1: downscaled SoM image -> physical crop pixels
    crop_x = sx * (float(ow) / float(sw))
    crop_y = sy * (float(oh) / float(sh))

    # Stage 2: physical crop -> physical virtual desktop coordinates
    if capture_rect_is_logical:
        scale_x = max(0.5, float(dpi_scale_x))
        scale_y = max(0.5, float(dpi_scale_y))
        origin_x = int(round(capture_rect.left * scale_x))
        origin_y = int(round(capture_rect.top * scale_y))
        crop_phys_x = crop_x
        crop_phys_y = crop_y
    else:
        origin_x = int(capture_rect.left)
        origin_y = int(capture_rect.top)
        # If capture buffer itself came from logical pixels (orig != physical rect), normalize
        rect_scale_x = (float(capture_rect.width) / float(ow)) if capture_rect.width > 0 else 1.0
        rect_scale_y = (float(capture_rect.height) / float(oh)) if capture_rect.height > 0 else 1.0
        crop_phys_x = crop_x * rect_scale_x
        crop_phys_y = crop_y * rect_scale_y

    return (int(round(origin_x + crop_phys_x)), int(round(origin_y + crop_phys_y)))


def _mask_rects_in_rgba_buffer(
    buf: bytearray,
    width: int,
    height: int,
    capture_origin: Rect,
    mask_rects: Sequence[Rect],
) -> int:
    """Paints solid opaque black (`0, 0, 0, 255`) over every sensitive rect IN RAM."""
    if width <= 0 or height <= 0 or not mask_rects:
        return 0
    applied = 0
    for mr in mask_rects:
        clipped = mr.clip_to(capture_origin)
        if clipped.is_empty:
            continue
        x0 = max(0, min(width, clipped.left - capture_origin.left))
        x1 = max(0, min(width, clipped.right - capture_origin.left))
        y0 = max(0, min(height, clipped.top - capture_origin.top))
        y1 = max(0, min(height, clipped.bottom - capture_origin.top))
        if x1 <= x0 or y1 <= y0:
            continue
        row_bytes = (x1 - x0) * 4
        black_row = b"\x00\x00\x00\xff" * (x1 - x0)
        for py in range(y0, y1):
            start = (py * width + x0) * 4
            buf[start : start + row_bytes] = black_row
        applied += 1
    return applied


def _downscale_rgba_nearest(
    buf: bytearray | bytes,
    orig_w: int,
    orig_h: int,
    max_width: int = MAX_VISION_WIDTH,
) -> Tuple[bytearray, int, int]:
    """Pure-Python RGBA downscaler fallback when Pillow is unavailable."""
    if orig_w <= max_width or orig_w <= 1:
        return (bytearray(buf), orig_w, orig_h)
    scale = float(max_width) / float(orig_w)
    new_w = max(1, int(round(orig_w * scale)))
    new_h = max(1, int(round(orig_h * scale)))
    out = bytearray(new_w * new_h * 4)
    for dy in range(new_h):
        sy = min(orig_h - 1, int(dy * orig_h / new_h))
        src_row = sy * orig_w * 4
        dst_row = dy * new_w * 4
        for dx in range(new_w):
            sx = min(orig_w - 1, int(dx * orig_w / new_w))
            sp = src_row + sx * 4
            dp = dst_row + dx * 4
            out[dp : dp + 4] = buf[sp : sp + 4]
    return (out, new_w, new_h)


def _encode_rgba_png_stdlib(rgba: bytes | bytearray, width: int, height: int) -> bytes:
    """Zero-disk stdlib PNG encoder (fallback when Pillow is not installed)."""
    def _chunk(ctype: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", crc)

    raw_rows = bytearray()
    stride = width * 4
    for y in range(height):
        raw_rows.append(0)  # Filter type 0 (None)
        raw_rows.extend(rgba[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw_rows), level=3)
    return b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr) + _chunk(b"IDAT", idat) + _chunk(b"IEND", b"")


def _build_som_marks(scaled_w: int, scaled_h: int, candidate_nodes: Sequence[UiaNode], capture_rect: Rect) -> List[SomMark]:
    marks: List[SomMark] = []
    if candidate_nodes:
        sx_ratio = float(scaled_w) / float(max(1, capture_rect.width))
        sy_ratio = float(scaled_h) / float(max(1, capture_rect.height))
        for idx, node in enumerate(candidate_nodes[:24], start=1):
            clipped = node.rect.clip_to(capture_rect)
            if clipped.is_empty:
                continue
            bx = int(round((clipped.left - capture_rect.left) * sx_ratio))
            by = int(round((clipped.top - capture_rect.top) * sy_ratio))
            bw = max(1, int(round(clipped.width * sx_ratio)))
            bh = max(1, int(round(clipped.height * sy_ratio)))
            cx = min(scaled_w - 1, max(0, bx + bw // 2))
            cy = min(scaled_h - 1, max(0, by + bh // 2))
            marks.append(SomMark(mark_id=idx, scaled_x=cx, scaled_y=cy, label=node.name[:40], box_scaled=Rect(bx, by, bw, bh)))
    if not marks:
        # Adaptive 3x3 reference grid over sparse canvas
        mid = 1
        for gy in (0.25, 0.50, 0.75):
            for gx in (0.25, 0.50, 0.75):
                marks.append(
                    SomMark(
                        mark_id=mid,
                        scaled_x=min(scaled_w - 1, max(0, int(round(scaled_w * gx)))),
                        scaled_y=min(scaled_h - 1, max(0, int(round(scaled_h * gy)))),
                        label=f"grid_{mid}",
                    )
                )
                mid += 1
    return marks


def _encode_som_image_in_ram(
    rgba_buf: bytearray,
    orig_w: int,
    orig_h: int,
    marks: Sequence[SomMark],
    max_width: int = MAX_VISION_WIDTH,
) -> Tuple[bytes, int, int]:
    """
    Lazily uses Pillow to downscale & render crisp Set-of-Mark badges strictly in RAM
    (explicitly calling `img.close()` in `finally`). Falls back cleanly to pure-Python stdlib PNG.
    """
    try:
        from PIL import Image, ImageDraw  # Lazy import strictly inside method

        src_img: Any = None
        scaled_img: Any = None
        out_io = io.BytesIO()
        try:
            src_img = Image.frombytes("RGBA", (orig_w, orig_h), bytes(rgba_buf))
            if orig_w > max_width and orig_w > 1:
                new_h = max(1, int(round(orig_h * (float(max_width) / float(orig_w)))))
                scaled_img = src_img.resize((max_width, new_h), Image.Resampling.LANCZOS)
            else:
                scaled_img = src_img.copy()
            sw, sh = scaled_img.size
            draw = ImageDraw.Draw(scaled_img)
            for m in marks:
                r = 10
                draw.ellipse((m.scaled_x - r, m.scaled_y - r, m.scaled_x + r, m.scaled_y + r), fill=(196, 98, 63, 235), outline=(255, 245, 235, 255), width=2)
                draw.text((m.scaled_x - 4, m.scaled_y - 5), str(m.mark_id), fill=(255, 255, 255, 255))
            scaled_img.save(out_io, format="PNG")
            return (out_io.getvalue(), int(sw), int(sh))
        finally:
            if scaled_img is not None:
                try:
                    scaled_img.close()
                except Exception:
                    pass
            if src_img is not None:
                try:
                    src_img.close()
                except Exception:
                    pass
            out_io.close()
    except ImportError:
        scaled_rgba, sw, sh = _downscale_rgba_nearest(rgba_buf, orig_w, orig_h, max_width=max_width)
        png_bytes = _encode_rgba_png_stdlib(scaled_rgba, sw, sh)
        for i in range(len(scaled_rgba)):
            scaled_rgba[i] = 0
        return (png_bytes, sw, sh)


def compute_visual_delta(
    before_rgba: bytes | bytearray,
    after_rgba: bytes | bytearray,
    width: int,
    height: int,
    roi_center_local: Tuple[int, int],
    roi_half_size: int = DEFAULT_ROI_HALF_SIZE,
    pixel_diff_threshold: int = DEFAULT_PIXEL_DIFF_THRESHOLD,
) -> Tuple[float, float]:
    """
    Computes BOTH `(roi_delta_ratio, window_delta_ratio)` while filtering subtle blinking-cursor noise.
    """
    if width <= 0 or height <= 0 or len(before_rgba) != len(after_rgba):
        return (0.0, 0.0)
    cx, cy = roi_center_local
    x0 = max(0, cx - roi_half_size)
    x1 = min(width, cx + roi_half_size)
    y0 = max(0, cy - roi_half_size)
    y1 = min(height, cy + roi_half_size)

    roi_changed = 0
    roi_total = 0
    win_changed = 0
    win_total = 0

    step = 2 if width * height > 200_000 else 1
    for py in range(0, height, step):
        in_y = y0 <= py < y1
        row_off = py * width * 4
        for px in range(0, width, step):
            idx = row_off + px * 4
            diff = (
                abs(int(after_rgba[idx]) - int(before_rgba[idx]))
                + abs(int(after_rgba[idx + 1]) - int(before_rgba[idx + 1]))
                + abs(int(after_rgba[idx + 2]) - int(before_rgba[idx + 2]))
            )
            changed = diff >= pixel_diff_threshold * 3
            win_total += 1
            if changed:
                win_changed += 1
            if in_y and x0 <= px < x1:
                roi_total += 1
                if changed:
                    roi_changed += 1

    # Also ensure dense ROI check if subsampling stepped over small ROI
    if roi_total == 0 and x1 > x0 and y1 > y0:
        for py in range(y0, y1):
            row_off = py * width * 4
            for px in range(x0, x1):
                idx = row_off + px * 4
                diff = (
                    abs(int(after_rgba[idx]) - int(before_rgba[idx]))
                    + abs(int(after_rgba[idx + 1]) - int(before_rgba[idx + 1]))
                    + abs(int(after_rgba[idx + 2]) - int(before_rgba[idx + 2]))
                )
                roi_total += 1
                if diff >= pixel_diff_threshold * 3:
                    roi_changed += 1

    roi_ratio = (float(roi_changed) / float(roi_total)) if roi_total > 0 else 0.0
    win_ratio = (float(win_changed) / float(win_total)) if win_total > 0 else 0.0
    return (roi_ratio, win_ratio)


def _parse_vision_json(raw_text: str) -> Dict[str, Any]:
    cleaned = (raw_text or "").strip()
    m = re.search(r"\{[\s\S]*\}", cleaned)
    if m:
        cleaned = m.group(0)
    try:
        parsed = json.loads(cleaned)
        if isinstance(parsed, dict):
            return parsed
    except Exception:
        pass
    return {}


class VisionSomEngine:
    """Thread-safe Hybrid Set-of-Mark Vision fallback engine."""

    def __init__(
        self,
        firewall: Optional[PcPrivacyFirewall] = None,
        model_resolver: Optional[PcGeminiModelResolver] = None,
        capture_backend: Optional[ScreenCaptureBackend] = None,
        integrity_backend: Optional[WindowIntegrityBackend] = None,
        dpi_backend: Optional[DpiBackend] = None,
        input_backend: Optional[InputBackend] = None,
        vision_transport: Optional[VisionModelTransport] = None,
        abort_token: Optional[AbortToken] = None,
        max_width: int = MAX_VISION_WIDTH,
    ) -> None:
        self._lock = threading.RLock()
        self.firewall = firewall or PcPrivacyFirewall()
        self.model_resolver = model_resolver or PcGeminiModelResolver()
        self.capture_backend: ScreenCaptureBackend = capture_backend or LazyMssScreenCaptureBackend()
        self.integrity_backend: WindowIntegrityBackend = integrity_backend or LazyWindowIntegrityBackend()
        self.dpi_backend: DpiBackend = dpi_backend or LazyWindowsDpiBackend()
        self.input_backend = input_backend
        self.vision_transport: VisionModelTransport = vision_transport or UrllibGeminiGenerateTransport()
        self.abort_token = abort_token or AbortToken()
        self.max_width = max(64, int(max_width))

        self._step_attempts: Dict[str, int] = {}
        self._vision_som_calls: int = 0
        self._vision_som_firewall_aborts: int = 0
        self._vision_som_delta_verified: int = 0
        self._last_masks_applied: int = 0

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "vision_som_calls": self._vision_som_calls,
                "vision_som_firewall_aborts": self._vision_som_firewall_aborts,
                "vision_som_delta_verified": self._vision_som_delta_verified,
                "last_masks_applied": self._last_masks_applied,
            }

    def reset_step_budget(self, step_id: Optional[str] = None) -> None:
        with self._lock:
            if step_id is None:
                self._step_attempts.clear()
            else:
                self._step_attempts.pop(str(step_id), None)

    def _reserve_step_attempt(self, step_id: str) -> bool:
        key = (step_id or "default_step").strip()
        with self._lock:
            used = self._step_attempts.get(key, 0)
            if used >= 1:
                return False
            self._step_attempts[key] = used + 1
            return True

    def _resolve_monitor_scales(self, capture_rect: Rect, hwnd: int) -> Tuple[float, float]:
        try:
            scale = float(self.dpi_backend.get_window_scale_factor(hwnd))
            if scale > 0:
                return (scale, scale)
        except Exception:
            pass
        try:
            monitors: List[MonitorBounds] = self.dpi_backend.get_monitors()
            cx, cy = capture_rect.center
            for m in monitors:
                r = m.physical_rect
                if r.left <= cx < r.right and r.top <= cy < r.bottom:
                    return (m.scale_x, m.scale_y)
        except Exception:
            pass
        return (1.0, 1.0)

    def execute_fallback(
        self,
        hwnd: int,
        window_title: str,
        process_name: str,
        capture_rect: Rect,
        goal: str,
        api_key: str,
        step_id: str = "",
        url: str = "",
        uia_snapshot: Optional[UiaSnapshot] = None,
        sensitive_nodes: Sequence[UiaNode] = (),
        consecutive_invoke_failures: int = 0,
        force_trigger: bool = False,
        perform_click: bool = True,
        capture_rect_is_logical: bool = False,
    ) -> VisionSomResult:
        eff_step = (step_id or f"step_{hwnd}_{int(time.monotonic() * 1000)}").strip()
        gen_start = self.abort_token.snapshot_generation()

        if self.abort_token.is_cancelled(gen_start) or self.abort_token.is_cancelled():
            return VisionSomResult(ok=False, step_id=eff_step, hwnd=hwnd, aborted=True, error="ABORTED_BY_KILL_SWITCH")

        # 1. Auto-trigger check
        triggered = force_trigger
        reason = "forced_fallback" if force_trigger else ""
        if not triggered:
            triggered, reason = should_auto_trigger_vision(uia_snapshot, consecutive_invoke_failures)
            if not triggered:
                return VisionSomResult(ok=True, triggered=False, step_id=eff_step, hwnd=hwnd, description="UIA sufficient; Vision SoM skipped.")

        # 2. Strict max 1 Vision SoM call per action step (anti-burn cap)
        if not self._reserve_step_attempt(eff_step):
            return VisionSomResult(
                ok=False,
                triggered=True,
                trigger_reason=reason,
                step_id=eff_step,
                hwnd=hwnd,
                cap_hit=True,
                error="VISION_STEP_CAP_REACHED",
            )

        # 3. UIPI elevated window hard-block BEFORE capture
        try:
            integrity = self.integrity_backend.get_window_integrity(hwnd)
            if integrity.is_elevated:
                return VisionSomResult(
                    ok=False,
                    triggered=True,
                    trigger_reason=reason,
                    step_id=eff_step,
                    hwnd=hwnd,
                    elevated_blocked=True,
                    error="ELEVATED_WINDOW_BLOCKED",
                )
        except Exception:
            pass

        # 4. Layer 1 Privacy Firewall hard-gate BEFORE capturing a single pixel
        ctx_dec = self.firewall.evaluate_context(
            process_name=process_name,
            window_title=window_title,
            url=url,
        )
        if not ctx_dec.allowed:
            with self._lock:
                self._vision_som_firewall_aborts += 1
            return VisionSomResult(
                ok=False,
                triggered=True,
                trigger_reason=reason,
                step_id=eff_step,
                hwnd=hwnd,
                privacy_blocked=True,
                error=f"PRIVACY_BLOCKED:{ctx_dec.blocked_reason}",
            )

        # 5. RAM-only capture inside SecureRamBuffer (ZERO disk temp files)
        before_buf: Optional[SecureRamBuffer] = None
        encoded_buf: Optional[SecureRamBuffer] = None
        after_buf: Optional[SecureRamBuffer] = None
        bytes_wiped = 0

        try:
            if self.abort_token.is_cancelled(gen_start):
                return VisionSomResult(ok=False, step_id=eff_step, hwnd=hwnd, aborted=True, error="ABORTED_BY_KILL_SWITCH")

            raw_before, orig_w, orig_h = self.capture_backend.capture_rect_rgba(capture_rect)
            before_buf = SecureRamBuffer(initial_data=raw_before)

            # Layer 2 solid opaque black-box masking over IsPassword / sensitive UIA rects IN RAM
            mask_rects: List[Rect] = []
            seen_nodes: List[UiaNode] = list(sensitive_nodes)
            if uia_snapshot is not None:
                seen_nodes.extend(uia_snapshot.nodes)
            for node in seen_nodes:
                if node.is_password or self.firewall.is_sensitive_uia_control(node):
                    mask_rects.append(node.rect)

            masks_applied = _mask_rects_in_rgba_buffer(
                before_buf.backing_bytearray,
                orig_w,
                orig_h,
                capture_rect,
                mask_rects,
            )
            with self._lock:
                self._last_masks_applied = masks_applied

            # Build SoM marks on target scaled dimensions
            scaled_w_est = min(self.max_width, orig_w) if orig_w > 0 else 1
            scaled_h_est = max(1, int(round(orig_h * (float(scaled_w_est) / float(max(1, orig_w))))))
            candidate_nodes = [
                n for n in (uia_snapshot.nodes if uia_snapshot else ())
                if not n.is_password and not self.firewall.is_sensitive_uia_control(n)
            ]
            marks = _build_som_marks(scaled_w_est, scaled_h_est, candidate_nodes, capture_rect)

            png_bytes, scaled_w, scaled_h = _encode_som_image_in_ram(
                before_buf.backing_bytearray,
                orig_w,
                orig_h,
                marks,
                max_width=self.max_width,
            )
            encoded_buf = SecureRamBuffer(initial_data=png_bytes)

            if self.abort_token.is_cancelled(gen_start):
                return VisionSomResult(ok=False, step_id=eff_step, hwnd=hwnd, aborted=True, error="ABORTED_BY_KILL_SWITCH")

            # 6. Resolve dynamic Vision model via LANE_VISION (zero hardcoded model IDs)
            candidates = self.model_resolver.resolve_lane(LANE_VISION, api_key=api_key)
            chosen = candidates[0]
            prompt = (
                f"Goal: {self.firewall.scrub_text(goal).sanitized_text}\n"
                "Choose the best Set-of-Mark badge number or normalized coordinate on the scaled image. "
                'Return strict JSON only: {"mark_id": <int or null>, "x": <int>, "y": <int>, "description": "<short>", "ocr_text": "<optional>"}'
            )
            with self._lock:
                self._vision_som_calls += 1

            raw_response = self.vision_transport.generate_content(
                api_key=api_key,
                api_version=chosen.preferred_api_version,
                model_id=chosen.model_id,
                prompt=prompt,
                image_bytes=bytes(encoded_buf.backing_bytearray),
                image_mime="image/png",
                system_instruction="You return concise JSON target coordinates for desktop UI grounding.",
            )
            parsed = self.firewall.scrub_payload(_parse_vision_json(raw_response))

            mark_id_val = parsed.get("mark_id")
            chosen_mark: Optional[SomMark] = None
            if mark_id_val is not None:
                try:
                    mid = int(mark_id_val)
                    for m in marks:
                        if m.mark_id == mid:
                            chosen_mark = m
                            break
                except (TypeError, ValueError):
                    chosen_mark = None

            if chosen_mark is not None:
                sx_pt, sy_pt = float(chosen_mark.scaled_x), float(chosen_mark.scaled_y)
                resolved_mark_id: Optional[int] = chosen_mark.mark_id
            else:
                sx_pt = float(parsed.get("x", scaled_w // 2))
                sy_pt = float(parsed.get("y", scaled_h // 2))
                resolved_mark_id = None

            dpi_sx, dpi_sy = self._resolve_monitor_scales(capture_rect, hwnd)
            mapped_x, mapped_y = map_som_to_physical_point(
                scaled_x=sx_pt,
                scaled_y=sy_pt,
                orig_w=orig_w,
                orig_h=orig_h,
                scaled_w=scaled_w,
                scaled_h=scaled_h,
                capture_rect=capture_rect,
                dpi_scale_x=dpi_sx,
                dpi_scale_y=dpi_sy,
                capture_rect_is_logical=capture_rect_is_logical,
            )

            if self.abort_token.is_cancelled(gen_start):
                return VisionSomResult(
                    ok=False,
                    triggered=True,
                    trigger_reason=reason,
                    step_id=eff_step,
                    hwnd=hwnd,
                    aborted=True,
                    error="ABORTED_BY_KILL_SWITCH",
                )

            # 7. Click & ROI-focused post-click visual delta verification
            delta_verified = False
            roi_delta = 0.0
            win_delta = 0.0
            if perform_click and self.input_backend is not None:
                clicked = bool(self.input_backend.click(mapped_x, mapped_y))
                if clicked and not self.abort_token.is_cancelled(gen_start):
                    raw_after, after_w, after_h = self.capture_backend.capture_rect_rgba(capture_rect)
                    after_buf = SecureRamBuffer(initial_data=raw_after)
                    if after_w == orig_w and after_h == orig_h:
                        local_x = max(0, min(orig_w - 1, int(round(sx_pt * (float(orig_w) / float(max(1, scaled_w)))))))
                        local_y = max(0, min(orig_h - 1, int(round(sy_pt * (float(orig_h) / float(max(1, scaled_h)))))))
                        roi_delta, win_delta = compute_visual_delta(
                            before_rgba=before_buf.backing_bytearray,
                            after_rgba=after_buf.backing_bytearray,
                            width=orig_w,
                            height=orig_h,
                            roi_center_local=(local_x, local_y),
                        )
                        delta_verified = roi_delta >= DEFAULT_ROI_DELTA_MIN_RATIO or win_delta >= DEFAULT_WINDOW_DELTA_MIN_RATIO
                        if delta_verified:
                            with self._lock:
                                self._vision_som_delta_verified += 1

            desc = self.firewall.scrub_text(str(parsed.get("description") or "Vision SoM target grounded")).sanitized_text
            clean_meta = self.firewall.scrub_payload(
                {
                    "ocr_text": str(parsed.get("ocr_text") or ""),
                    "trigger_reason": reason,
                    "dpi_scale_x": round(dpi_sx, 3),
                    "dpi_scale_y": round(dpi_sy, 3),
                    "masks_applied": masks_applied,
                }
            )
            result_obj: Optional[VisionSomResult] = None
            result_obj = VisionSomResult(
                ok=True,
                triggered=True,
                trigger_reason=reason,
                step_id=eff_step,
                hwnd=hwnd,
                model_used=chosen.model_id,
                mark_id=resolved_mark_id,
                mapped_x=mapped_x,
                mapped_y=mapped_y,
                orig_size=(orig_w, orig_h),
                scaled_size=(scaled_w, scaled_h),
                masks_applied=masks_applied,
                bytes_wiped=0,
                delta_verified=delta_verified,
                roi_delta_ratio=roi_delta,
                window_delta_ratio=win_delta,
                description=desc,
                metadata=clean_meta,
            )
            return result_obj
        except PcModelOfflineError as exc:
            return VisionSomResult(
                ok=False,
                triggered=True,
                trigger_reason=reason,
                step_id=eff_step,
                hwnd=hwnd,
                error=f"MODEL_OFFLINE:{exc.reason}",
            )
        finally:
            for b in (before_buf, encoded_buf, after_buf):
                if b is not None and not b.is_wiped:
                    wiped = b.wipe()
                    bytes_wiped += wiped
                    self.firewall.record_ram_wipe(wiped)
            if "result_obj" in locals() and result_obj is not None:
                object.__setattr__(result_obj, "bytes_wiped", bytes_wiped)
