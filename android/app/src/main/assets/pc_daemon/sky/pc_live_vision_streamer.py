"""
JARVIS V7.5 ("Sky-Mode") Wave 6 + Unified Sky-Vision Upgrade —
Priority-Queued Adaptive 1-2 FPS Live Desktop Vision Streamer (`pc_live_vision_streamer.py`).

Guarantees:
- RAM-only resized JPEG frames (`<= 768px` long edge, quality `60`, `<= 45KB`/frame, ZERO disk writes).
- Lazy `mss` / `PIL` inside `LazyMssDesktopCaptureBackend` (zero eager OS/GUI imports).
- Off-loop capture/encode via `asyncio.to_thread` with strict 1-frame backpressure
  (drops stale frame if previous encode/send is still running — NEVER queues frames!).
- Adaptive quota-smart rate:
  * `0 FPS` during pure casual voice chat / idle / privacy blackout.
  * `2.0 FPS` when sampled frame diff > `2.5%` during active tasks.
  * `1.0 FPS` when desktop is static during active tasks.
  * Always resets to `0 FPS` in `finally` on completion/cancel/error.
- HiDPI coordinate mapping helper (`map_frame_coord_to_display`) from resized frame space
  back to physical desktop monitor pixels.
- Windows lock screen (`Win+L`) / UAC secure desktop detection (`detect_locked_or_uac_desktop`)
  and `0ms` Privacy Firewall hard-blank BEFORE encoding/send (`pc_live_vision_privacy_blanks++`).
- Single-flight automation lease (`acquire_automation_lease` / `release_automation_lease`).
- Dispatches through `PcLiveVoiceEngine`'s priority WS send queue (control > audio > video).
"""

from __future__ import annotations

import asyncio
from collections import deque
import hashlib
import io
import logging
import sys
import threading
import time
from contextlib import contextmanager
from typing import Any, Callable, Deque, Dict, Iterator, Optional, Tuple

try:
    from ..bridge_security import attach_secret_redaction_filter, redact_secrets
except ImportError:  # pragma: no cover - direct cwd=pc_daemon launch
    from bridge_security import attach_secret_redaction_filter, redact_secrets


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.live_vision")
attach_secret_redaction_filter(LOGGER)

MAX_FRAME_WIDTH = 768
MAX_FRAME_LONG_EDGE = 768
JPEG_QUALITY = 60
MAX_FRAME_BYTES = 45 * 1024
AUTO_PAUSE_CHAT_SEC = 15.0
ADAPTIVE_DIFF_THRESHOLD = 0.025
ACTIVE_BURST_FPS = 2.0
STATIC_ACTIVE_FPS = 1.0
MAX_VISION_EVENTS = 32


def map_frame_coord_to_display(
    frame_x: float,
    frame_y: float,
    frame_width: int,
    frame_height: int,
    display_width: int,
    display_height: int,
    origin_x: int = 0,
    origin_y: int = 0,
) -> Tuple[int, int]:
    """Maps coordinates from a resized JPEG frame back to HiDPI physical desktop coordinates."""
    fw = max(1, int(frame_width))
    fh = max(1, int(frame_height))
    dw = max(1, int(display_width))
    dh = max(1, int(display_height))
    clamped_x = max(0, min(dw - 1, int(round((float(frame_x) / float(fw)) * float(dw)))))
    clamped_y = max(0, min(dh - 1, int(round((float(frame_y) / float(fh)) * float(dh)))))
    return int(origin_x) + clamped_x, int(origin_y) + clamped_y


def compute_sampled_diff_ratio(prev_bytes: Optional[bytes], curr_bytes: bytes, samples: int = 128) -> float:
    """Deterministic lightweight perceptual diff ratio in [0.0, 1.0] over sampled frame bytes."""
    if not prev_bytes or not curr_bytes:
        return 1.0
    length = min(len(prev_bytes), len(curr_bytes))
    if length <= 0:
        return 0.0
    step = max(1, length // max(1, int(samples)))
    changed = 0
    total = 0
    for idx in range(0, length, step):
        if abs(int(prev_bytes[idx]) - int(curr_bytes[idx])) > 10:
            changed += 1
        total += 1
    return 0.0 if total == 0 else min(1.0, max(0.0, changed / float(total)))


def detect_locked_or_uac_desktop() -> Tuple[bool, str]:
    """
    Best-effort Windows lock screen (`Win+L`) / UAC secure desktop detection.
    Returns `(is_blocked, reason)`. Safe no-op `(False, "")` on non-Windows hosts.
    """
    if sys.platform != "win32":
        return False, ""
    try:
        import ctypes

        user32 = ctypes.windll.user32
        DESKTOP_SWITCHDESKTOP = 0x0100
        hdesk = user32.OpenInputDesktop(0, False, DESKTOP_SWITCHDESKTOP)
        if not hdesk:
            return True, "SECURE_DESKTOP_UAC_OR_LOCKED"
        try:
            name_buf = ctypes.create_unicode_buffer(256)
            needed = ctypes.c_ulong(0)
            ok = user32.GetUserObjectInformationW(hdesk, 2, name_buf, ctypes.sizeof(name_buf), ctypes.byref(needed))
            if ok:
                desk_name = str(name_buf.value or "").strip().lower()
                if desk_name in ("winlogon", "screen-saver", "disconnected"):
                    return True, f"SECURE_DESKTOP_{desk_name.upper()}"
        finally:
            user32.CloseDesktop(hdesk)
        return False, ""
    except Exception as exc:
        LOGGER.debug("Secure desktop probe failed: %s", redact_secrets(exc))
        return False, ""


class LazyMssDesktopCaptureBackend:
    """Lazy `mss` + `Pillow` capture backend keeping GUI/capture libs out of module top-level."""

    def capture_jpeg(
        self,
        max_width: int = MAX_FRAME_WIDTH,
        quality: int = JPEG_QUALITY,
        crop_rect: Optional[Tuple[int, int, int, int]] = None,
    ) -> Optional[Tuple[bytes, str]]:
        try:
            import mss
            from PIL import Image

            with mss.mss() as sct:
                base_mon = sct.monitors[1] if len(sct.monitors) > 1 else sct.monitors[0]
                mon = base_mon
                if crop_rect is not None and len(crop_rect) == 4:
                    left, top, width, height = (int(v) for v in crop_rect)
                    if width >= 120 and height >= 120:
                        mon = {
                            "left": left,
                            "top": top,
                            "width": min(width, int(base_mon.get("width", width)) or width),
                            "height": min(height, int(base_mon.get("height", height)) or height),
                        }
                shot = sct.grab(mon)
                img = Image.frombytes("RGB", shot.size, shot.rgb)
            effective_max = max(64, min(int(max_width), MAX_FRAME_LONG_EDGE))
            longest = max(img.width, img.height)
            if longest > effective_max:
                scale = effective_max / float(longest)
                img = img.resize((max(1, int(img.width * scale)), max(1, int(img.height * scale))))
            buf = io.BytesIO()
            q = max(30, min(JPEG_QUALITY, int(quality)))
            img.save(buf, format="JPEG", quality=q, optimize=True)
            data = buf.getvalue()
            while len(data) > MAX_FRAME_BYTES and q > 30:
                q -= 10
                buf = io.BytesIO()
                img.save(buf, format="JPEG", quality=q, optimize=True)
                data = buf.getvalue()
            if len(data) > MAX_FRAME_BYTES:
                return None
            frame_hash = hashlib.sha256(data).hexdigest()[:16]
            return data, frame_hash
        except Exception as exc:
            LOGGER.debug("Live vision capture skipped: %s", redact_secrets(exc))
            return None


class PcLiveVisionStreamer:
    """Task-gated, privacy-blanked, adaptive 1-2 FPS, 1-frame-backpressured live desktop video streamer."""

    def __init__(
        self,
        capture_backend: Optional[Any] = None,
        privacy_check_fn: Optional[Callable[[], Tuple[bool, str]]] = None,
        secure_desktop_check_fn: Optional[Callable[[], Tuple[bool, str]]] = None,
        send_frame_fn: Optional[Callable[[bytes, str], Any]] = None,
        active_fps: float = ACTIVE_BURST_FPS,
        idle_hash_fps: float = STATIC_ACTIVE_FPS,
        auto_pause_sec: float = AUTO_PAUSE_CHAT_SEC,
        active_window_rect_fn: Optional[Callable[[], Optional[Tuple[int, int, int, int]]]] = None,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self.capture_backend = capture_backend if capture_backend is not None else LazyMssDesktopCaptureBackend()
        self._privacy_check_fn = privacy_check_fn
        self._secure_desktop_check_fn = secure_desktop_check_fn or detect_locked_or_uac_desktop
        self._send_frame_fn = send_frame_fn
        self._active_window_rect_fn = active_window_rect_fn
        self.active_fps = max(1.0, min(2.0, float(active_fps)))
        self.idle_hash_fps = max(0.2, min(1.0, float(idle_hash_fps)))
        self.auto_pause_sec = max(1.0, float(auto_pause_sec))
        self._clock_fn = clock_fn

        self._enabled: bool = False
        self._task_active_until: float = 0.0
        self._in_flight: bool = False
        self._force_first_frame: bool = False
        self._last_hash: str = ""
        self._last_frame_bytes: Optional[bytes] = None
        self._last_diff_ratio: float = 0.0
        self._last_sent_mono: float = -999.0
        self._task: Optional[asyncio.Task[None]] = None
        self._stop_flag: bool = False
        self._stop_event: threading.Event = threading.Event()
        self._running: bool = False
        self._events: Deque[str] = deque(maxlen=MAX_VISION_EVENTS)

        self._automation_lease_id: int = 0
        self._automation_lease_reason: str = ""
        self._automation_lease_counter: int = 0

        self._frames_sent: int = 0
        self._frames_skipped_static: int = 0
        self._privacy_blanks: int = 0
        self._backpressure_drops: int = 0
        self._current_fps: float = 0.0

    def bind_stop_event(self, stop_event: threading.Event) -> None:
        with self._lock:
            self._stop_event = stop_event

    def start(self, loop: Optional[asyncio.AbstractEventLoop] = None) -> None:
        """Idempotent lifecycle start launching the background frame supervisor loop."""
        with self._lock:
            self._running = True
        self.start_loop(loop=loop)

    async def stop(self, timeout_sec: float = 1.5) -> None:
        """Idempotent async shutdown signalling stop_event and awaiting loop task teardown."""
        with self._lock:
            self._running = False
            self._stop_flag = True
            self._enabled = False
            self._task_active_until = 0.0
            self._current_fps = 0.0
            self._automation_lease_id = 0
            self._automation_lease_reason = ""
            self._last_frame_bytes = None
            t = self._task
            self._task = None
        if t is not None and not t.done():
            t.cancel()
            try:
                await asyncio.wait_for(asyncio.gather(t, return_exceptions=True), timeout=max(0.2, float(timeout_sec)))
            except asyncio.TimeoutError:
                LOGGER.warning("Timed out stopping live vision streamer loop.")

    def set_send_frame_callback(self, cb: Optional[Callable[[bytes, str], Any]]) -> None:
        with self._lock:
            self._send_frame_fn = cb

    def set_privacy_check_callback(self, cb: Optional[Callable[[], Tuple[bool, str]]]) -> None:
        with self._lock:
            self._privacy_check_fn = cb

    def set_secure_desktop_check_callback(self, cb: Optional[Callable[[], Tuple[bool, str]]]) -> None:
        with self._lock:
            self._secure_desktop_check_fn = cb or detect_locked_or_uac_desktop

    @property
    def current_fps(self) -> float:
        with self._lock:
            return float(self._current_fps)

    @property
    def active_lease_id(self) -> int:
        with self._lock:
            return int(self._automation_lease_id)

    def acquire_automation_lease(self, reason: str = "pc_automation", duration_sec: float = 45.0) -> int:
        """Single-flight replace lease mirroring Android VisionFrameArbitrator."""
        with self._lock:
            self._automation_lease_counter += 1
            lease_id = self._automation_lease_counter
            self._automation_lease_id = lease_id
            self._automation_lease_reason = str(reason or "pc_automation")
            self.activate_for_task(duration_sec=duration_sec, fps=self.active_fps)
            return lease_id

    def release_automation_lease(self, lease_id: int) -> None:
        """Unconditionally resets FPS back to 0 when the active automation lease ends."""
        with self._lock:
            if self._automation_lease_id == lease_id:
                self._automation_lease_id = 0
                self._automation_lease_reason = ""
                self._enabled = False
                self._task_active_until = 0.0
                self._current_fps = 0.0

    @contextmanager
    def automation_lease(self, reason: str = "pc_automation", duration_sec: float = 45.0) -> Iterator[int]:
        lease_id = self.acquire_automation_lease(reason=reason, duration_sec=duration_sec)
        try:
            yield lease_id
        finally:
            self.release_automation_lease(lease_id)

    def activate_for_task(
        self,
        duration_sec: float = AUTO_PAUSE_CHAT_SEC,
        fps: Optional[float] = None,
        force_first_frame: bool = True,
    ) -> None:
        now = float(self._clock_fn())
        with self._lock:
            was_enabled = self._enabled
            self._enabled = True
            self._task_active_until = max(self._task_active_until, now + max(1.0, float(duration_sec)))
            if fps is not None:
                self.active_fps = max(1.0, min(2.0, float(fps)))
            self._current_fps = self.active_fps
            if force_first_frame or not was_enabled:
                self._force_first_frame = True
            self._events.append("activated")

    def request_keyframe(self) -> None:
        """Forces 1 immediate cropped keyframe on the next tick (zero static blindness)."""
        with self._lock:
            self._force_first_frame = True

    def pause_to_idle(self) -> None:
        with self._lock:
            self._enabled = False
            self._force_first_frame = False
            self._task_active_until = 0.0
            self._current_fps = 0.0
            self._last_frame_bytes = None
            self._events.append("paused")

    def stop_immediately(self) -> None:
        """0ms hard stop on `Esc x 2`, voice stop, or tunnel disconnect."""
        with self._lock:
            self._stop_flag = True
            self._enabled = False
            self._task_active_until = 0.0
            self._current_fps = 0.0
            self._automation_lease_id = 0
            self._automation_lease_reason = ""
            self._last_frame_bytes = None
            self._events.append("stopped")
            t = self._task
            self._task = None
        if t is not None and not t.done():
            t.cancel()

    def _check_privacy_blocked(self) -> Tuple[bool, str]:
        try:
            sec_blocked, sec_reason = self._secure_desktop_check_fn()
            if sec_blocked:
                return True, str(sec_reason or "SECURE_DESKTOP_BLOCKED")
        except Exception as exc:
            LOGGER.debug("Secure desktop check error: %s", redact_secrets(exc))
        cb = self._privacy_check_fn
        if cb is None:
            return False, ""
        try:
            blocked, reason = cb()
            return bool(blocked), str(reason or "")
        except Exception as exc:
            LOGGER.warning("Privacy firewall check error (fail-closed): %s", redact_secrets(exc))
            # Fail-closed when privacy firewall raises unexpectedly
            return True, "PRIVACY_CHECK_ERROR"

    async def tick_once(self) -> str:
        """
        Executes a single adaptive frame tick.
        Returns status string: `"sent"`, `"privacy_blanked"`, `"idle_zero_fps"`,
        `"throttled"`, `"backpressure_dropped"`, or `"no_frame"`.
        """
        now = float(self._clock_fn())
        with self._lock:
            if not self._enabled or now > self._task_active_until:
                self._enabled = False
                self._current_fps = 0.0
                return "idle_zero_fps"
            if self._in_flight:
                self._backpressure_drops += 1
                return "backpressure_dropped"
            min_interval = 1.0 / max(0.2, self._current_fps or self.active_fps)
            if 0.0 <= (now - self._last_sent_mono) < min_interval:
                return "throttled"
            self._in_flight = True

        try:
            # 0ms privacy + Win+L/UAC secure desktop check BEFORE capturing or encoding a single pixel
            blocked, _ = await asyncio.to_thread(self._check_privacy_blocked)
            if blocked:
                with self._lock:
                    self._privacy_blanks += 1
                    self._current_fps = 0.0
                    self._events.append("privacy_blanked")
                return "privacy_blanked"

            crop_rect: Optional[Tuple[int, int, int, int]] = None
            if self._active_window_rect_fn is not None:
                try:
                    crop_rect = await asyncio.to_thread(self._active_window_rect_fn)
                except Exception as exc:
                    LOGGER.debug("Active window rect probe failed: %s", redact_secrets(exc))
                    crop_rect = None

            def _do_capture() -> Optional[Tuple[bytes, str]]:
                if crop_rect is not None:
                    try:
                        return self.capture_backend.capture_jpeg(MAX_FRAME_WIDTH, JPEG_QUALITY, crop_rect=crop_rect)
                    except TypeError:
                        # Backward compatibility for custom capture backends accepting 2 positional args
                        pass
                return self.capture_backend.capture_jpeg(MAX_FRAME_WIDTH, JPEG_QUALITY)

            captured = await asyncio.to_thread(_do_capture)
            with self._lock:
                if self._stop_flag or self._stop_event.is_set() or not self._enabled:
                    return "idle_zero_fps"
            if captured is None:
                return "no_frame"
            jpeg_bytes, frame_hash = captured
            if not jpeg_bytes or len(jpeg_bytes) > MAX_FRAME_BYTES:
                return "no_frame"

            with self._lock:
                force_now = self._force_first_frame
                same_hash = (frame_hash == self._last_hash and self._last_hash != "")
                diff_ratio = 1.0 if (force_now or self._last_frame_bytes is None) else (
                    0.0 if same_hash else compute_sampled_diff_ratio(self._last_frame_bytes, jpeg_bytes)
                )
                self._force_first_frame = False
                self._last_diff_ratio = diff_ratio
                if not force_now and self._last_frame_bytes is not None and diff_ratio <= ADAPTIVE_DIFF_THRESHOLD:
                    # Free-Tier zero-waste guard: emit 0 frames when static below diff threshold
                    self._current_fps = self.idle_hash_fps
                    self._frames_skipped_static += 1
                    return "skipped_static"
                self._last_hash = frame_hash
                self._last_frame_bytes = jpeg_bytes
                self._current_fps = self.active_fps
                self._last_sent_mono = float(self._clock_fn())
                send_cb = self._send_frame_fn

            if send_cb is not None:
                res = send_cb(jpeg_bytes, "image/jpeg")
                if asyncio.iscoroutine(res):
                    await res
            with self._lock:
                self._frames_sent += 1
                self._events.append("sent")
            return "sent"
        finally:
            with self._lock:
                self._in_flight = False

    def start_loop(self, loop: Optional[asyncio.AbstractEventLoop] = None) -> None:
        with self._lock:
            if self._task is not None and not self._task.done():
                return
            self._stop_flag = False
            try:
                target_loop = loop or asyncio.get_running_loop()
            except RuntimeError:
                return
            if target_loop.is_closed():
                return
            task = target_loop.create_task(self._run_loop())
            self._task = task

            def _on_done(done_task: asyncio.Task[None]) -> None:
                with self._lock:
                    if self._task is done_task:
                        self._task = None
                if done_task.cancelled():
                    return
                try:
                    exc = done_task.exception()
                except asyncio.CancelledError:
                    return
                if exc is not None:
                    LOGGER.warning("Live vision streamer loop failed: %s", redact_secrets(exc))

            task.add_done_callback(_on_done)

    async def _run_loop(self) -> None:
        try:
            while True:
                with self._lock:
                    if self._stop_flag or self._stop_event.is_set():
                        break
                await self.tick_once()
                await asyncio.sleep(0.25)
        except asyncio.CancelledError:
            raise
        finally:
            with self._lock:
                self._current_fps = 0.0

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "pc_live_vision_fps": float(self._current_fps),
                "pc_live_vision_frames_sent": int(self._frames_sent),
                "pc_live_vision_frames_skipped_static": int(self._frames_skipped_static),
                "pc_live_vision_privacy_blanks": int(self._privacy_blanks),
                "pc_live_vision_backpressure_drops": int(self._backpressure_drops),
                "pc_live_vision_last_diff_ratio": float(self._last_diff_ratio),
                "pc_live_vision_active_lease_id": int(self._automation_lease_id),
                "running": self._running,
                "historyCount": len(self._events),
            }

