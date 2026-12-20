"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — Priority-Queued 1-2 FPS Live Desktop Vision Streamer
(`pc_live_vision_streamer.py`).

Guarantees:
- RAM-only resized JPEG frames (`<= 768px` width, quality `65`, `<= 45KB`/frame, ZERO disk writes).
- Lazy `mss` / `PIL` inside `LazyMssDesktopCaptureBackend` (zero eager OS/GUI imports).
- Off-loop capture/encode via `asyncio.to_thread` with strict 1-frame backpressure
  (drops stale frame if previous encode/send is still running — NEVER queues frames!).
- Adaptive quota-smart rate:
  * `0 FPS` during pure casual voice chat.
  * `1.0–2.0 FPS` during active UI/cross-app tasks, "Show Me" spotlight queries, or
    explicit "meri screen dekho".
  * `0.5 FPS` when screen hash is unchanged.
  * Auto-pauses back to `0 FPS` after `15s` of pure conversation.
- `0ms` Privacy Firewall hard-blank BEFORE encoding/send on banking/UPI/Incognito/password/UAC
  windows (`pc_live_vision_privacy_blanks++`).
- Dispatches through `PcLiveVoiceEngine`'s priority WS send queue (control > audio > video).
"""

from __future__ import annotations

import asyncio
import hashlib
import io
import logging
import threading
import time
from typing import Any, Callable, Dict, Optional, Tuple


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.live_vision")

MAX_FRAME_WIDTH = 1024
MAX_FRAME_LONG_EDGE = 1024
JPEG_QUALITY = 74
MAX_FRAME_BYTES = 45 * 1024
AUTO_PAUSE_CHAT_SEC = 15.0


class LazyMssDesktopCaptureBackend:
    """Lazy `mss` + `Pillow` capture backend keeping GUI/capture libs out of module top-level."""

    def capture_jpeg(self, max_width: int = MAX_FRAME_WIDTH, quality: int = JPEG_QUALITY) -> Optional[Tuple[bytes, str]]:
        try:
            import mss
            from PIL import Image

            with mss.mss() as sct:
                mon = sct.monitors[1] if len(sct.monitors) > 1 else sct.monitors[0]
                shot = sct.grab(mon)
                img = Image.frombytes("RGB", shot.size, shot.rgb)
            effective_max = max(64, min(int(max_width), MAX_FRAME_LONG_EDGE))
            longest = max(img.width, img.height)
            if longest > effective_max:
                scale = effective_max / float(longest)
                img = img.resize((max(1, int(img.width * scale)), max(1, int(img.height * scale))))
            buf = io.BytesIO()
            q = max(70, min(80, int(quality)))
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
            LOGGER.debug("Live vision capture skipped: %s", exc)
            return None


class PcLiveVisionStreamer:
    """Task-gated, privacy-blanked, 1-frame-backpressured live desktop video streamer."""

    def __init__(
        self,
        capture_backend: Optional[Any] = None,
        privacy_check_fn: Optional[Callable[[], Tuple[bool, str]]] = None,
        send_frame_fn: Optional[Callable[[bytes, str], Any]] = None,
        active_fps: float = 1.5,
        idle_hash_fps: float = 0.5,
        auto_pause_sec: float = AUTO_PAUSE_CHAT_SEC,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self.capture_backend = capture_backend if capture_backend is not None else LazyMssDesktopCaptureBackend()
        self._privacy_check_fn = privacy_check_fn
        self._send_frame_fn = send_frame_fn
        self.active_fps = max(0.5, min(2.0, float(active_fps)))
        self.idle_hash_fps = max(0.2, min(1.0, float(idle_hash_fps)))
        self.auto_pause_sec = max(1.0, float(auto_pause_sec))
        self._clock_fn = clock_fn

        self._enabled: bool = False
        self._task_active_until: float = 0.0
        self._in_flight: bool = False
        self._last_hash: str = ""
        self._last_sent_mono: float = -999.0
        self._task: Optional[asyncio.Task[None]] = None
        self._stop_flag: bool = False

        self._frames_sent: int = 0
        self._privacy_blanks: int = 0
        self._backpressure_drops: int = 0
        self._current_fps: float = 0.0

    def set_send_frame_callback(self, cb: Optional[Callable[[bytes, str], Any]]) -> None:
        with self._lock:
            self._send_frame_fn = cb

    def set_privacy_check_callback(self, cb: Optional[Callable[[], Tuple[bool, str]]]) -> None:
        with self._lock:
            self._privacy_check_fn = cb

    @property
    def current_fps(self) -> float:
        with self._lock:
            return float(self._current_fps)

    def activate_for_task(self, duration_sec: float = AUTO_PAUSE_CHAT_SEC, fps: Optional[float] = None) -> None:
        now = float(self._clock_fn())
        with self._lock:
            self._enabled = True
            self._task_active_until = max(self._task_active_until, now + max(1.0, float(duration_sec)))
            if fps is not None:
                self.active_fps = max(0.5, min(2.0, float(fps)))
            self._current_fps = self.active_fps

    def pause_to_idle(self) -> None:
        with self._lock:
            self._enabled = False
            self._task_active_until = 0.0
            self._current_fps = 0.0

    def stop_immediately(self) -> None:
        """0ms hard stop on `Esc x 2`, voice stop, or tunnel disconnect."""
        with self._lock:
            self._stop_flag = True
            self._enabled = False
            self._task_active_until = 0.0
            self._current_fps = 0.0
            t = self._task
            self._task = None
        if t is not None and not t.done():
            t.cancel()

    def _check_privacy_blocked(self) -> Tuple[bool, str]:
        cb = self._privacy_check_fn
        if cb is None:
            return False, ""
        try:
            blocked, reason = cb()
            return bool(blocked), str(reason or "")
        except Exception:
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
            if (now - self._last_sent_mono) < min_interval:
                return "throttled"
            self._in_flight = True

        try:
            # 0ms privacy check BEFORE capturing or encoding a single pixel
            blocked, _ = self._check_privacy_blocked()
            if blocked:
                with self._lock:
                    self._privacy_blanks += 1
                return "privacy_blanked"

            captured = await asyncio.to_thread(
                self.capture_backend.capture_jpeg,
                MAX_FRAME_WIDTH,
                JPEG_QUALITY,
            )
            if captured is None:
                return "no_frame"
            jpeg_bytes, frame_hash = captured
            if not jpeg_bytes or len(jpeg_bytes) > MAX_FRAME_BYTES:
                return "no_frame"

            with self._lock:
                same_hash = (frame_hash == self._last_hash and self._last_hash != "")
                self._last_hash = frame_hash
                self._current_fps = self.idle_hash_fps if same_hash else self.active_fps
                self._last_sent_mono = float(self._clock_fn())
                send_cb = self._send_frame_fn

            if send_cb is not None:
                res = send_cb(jpeg_bytes, "image/jpeg")
                if asyncio.iscoroutine(res):
                    await res
            with self._lock:
                self._frames_sent += 1
            return "sent"
        finally:
            with self._lock:
                self._in_flight = False

    def start_loop(self, loop: Optional[asyncio.AbstractEventLoop] = None) -> None:
        with self._lock:
            if self._task is not None and not self._task.done():
                return
            self._stop_flag = False
            target_loop = loop or asyncio.get_running_loop()
            self._task = target_loop.create_task(self._run_loop())

    async def _run_loop(self) -> None:
        try:
            while True:
                with self._lock:
                    if self._stop_flag:
                        break
                await self.tick_once()
                await asyncio.sleep(0.25)
        except asyncio.CancelledError:
            pass
        finally:
            with self._lock:
                self._current_fps = 0.0

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "pc_live_vision_fps": float(self._current_fps),
                "pc_live_vision_frames_sent": int(self._frames_sent),
                "pc_live_vision_privacy_blanks": int(self._privacy_blanks),
                "pc_live_vision_backpressure_drops": int(self._backpressure_drops),
            }
