"""
JARVIS V7.5 ("Sky-Mode") Wave 5 — Single-Arbitrator PC Ritual Bridge,
15s Genuine-Friction Detector & Privacy-Safe Dynamic Pattern Feed
(`pc_daemon/sky/ritual_bridge.py`).

Guarantees:
- Strict single-arbitrator lock: executes ONLY when `preferred_target == "PC"` AND a
  unique `arbitration_id` is supplied by Android (bounded LRU dedup prevents double-play).
- Pre-flight shield: re-verifies `pc_unlocked == True` AND `pc_audio_busy == False`
  immediately before launch (`PC_PREFLIGHT_BLOCKED` if locked or busy).
- Multi-action steps route through Wave 3 `CrossAppPlanActVerifyEngine` + Wave 4.5
  `WindowsShortcutTurbo` with hard `max_allowed_tier = TIER_B` (Tier C steps are
  unconditionally blocked with `TIER_CAP_EXCEEDED` without prompting).
- Honors Wave 4.5 `HumanInputYieldMonitor` (yields cleanly on physical mouse/KB input).
- Non-blocking `15.0s` friction detector emits canonical `"ritual_friction_skip"` ONLY
  on genuine user friction (sustained pause/mute >= 2.0s, skip, or tab close — never brief
  buffering!). Uses injectable `clock_fn`/`sleep_fn` for 0-sleep CI.
- Privacy-safe dynamic pattern feed drops banking/Incognito/password/`.env` sessions via
  `PcPrivacyFirewall` and rate-limits clean `"pc_pattern_signal"` events to `<= 1/app/hour`.
"""

from __future__ import annotations

import asyncio
from collections import OrderedDict
import datetime
import logging
import re
import secrets
import threading
import time
from typing import Any, Awaitable, Callable, Dict, List, Optional, Tuple

from .pc_privacy_firewall import PcPrivacyFirewall
from .risk_gate_and_undo import RiskGateClassifier, TIER_B, TIER_C


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.ritual_bridge")

DEFAULT_ARB_DEDUP_CAPACITY = 64
DEFAULT_FRICTION_WINDOW_SEC = 15.0
DEFAULT_PAUSE_SUSTAIN_SEC = 2.0
DEFAULT_PATTERN_RATE_LIMIT_SEC = 3600.0

_CATEGORY_HINTS: Tuple[Tuple[str, re.Pattern[str]], ...] = (
    ("coding", re.compile(r"(?:code|studio|idea|pycharm|rider|webstorm|vim|nvim|terminal|wt|powershell|git)", re.IGNORECASE)),
    ("browser", re.compile(r"(?:chrome|brave|edge|firefox|opera|arc)", re.IGNORECASE)),
    ("media", re.compile(r"(?:spotify|vlc|mpv|music|youtube|netflix|media)", re.IGNORECASE)),
    ("productivity", re.compile(r"(?:notion|obsidian|word|excel|powerpoint|pdf|docs|notes|notepad)", re.IGNORECASE)),
    ("creative", re.compile(r"(?:blender|photoshop|premiere|figma|davinci|canva|audacity)", re.IGNORECASE)),
)


def classify_app_category(app_name: str) -> str:
    label = str(app_name or "").strip()
    for cat, pat in _CATEGORY_HINTS:
        if pat.search(label):
            return cat
    return "workspace"


class PcRitualBridge:
    """Executes Android-arbitrated PC rituals safely with 15s friction learning and clean pattern feed."""

    def __init__(
        self,
        *,
        activity_sensor: Any = None,
        youtube_engine: Any = None,
        chainer: Any = None,
        shortcut_turbo: Any = None,
        yield_monitor: Any = None,
        risk_classifier: Optional[RiskGateClassifier] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        on_event_emit: Optional[Callable[[Dict[str, Any]], Any]] = None,
        playback_state_fn: Optional[Callable[[str], Dict[str, Any]]] = None,
        clock_fn: Callable[[], float] = time.monotonic,
        wall_ms_fn: Callable[[], int] = lambda: int(time.time() * 1000),
        sleep_fn: Callable[[float], Awaitable[None]] = asyncio.sleep,
        friction_window_sec: float = DEFAULT_FRICTION_WINDOW_SEC,
        pause_sustain_sec: float = DEFAULT_PAUSE_SUSTAIN_SEC,
        pattern_rate_limit_sec: float = DEFAULT_PATTERN_RATE_LIMIT_SEC,
    ) -> None:
        self._lock = threading.RLock()
        self.activity_sensor = activity_sensor
        self.youtube_engine = youtube_engine
        self.chainer = chainer
        self.shortcut_turbo = shortcut_turbo
        self.yield_monitor = yield_monitor
        self.risk_classifier = risk_classifier or RiskGateClassifier()
        self.firewall = firewall or PcPrivacyFirewall()
        self._on_event_emit = on_event_emit
        self._playback_state_fn = playback_state_fn
        self._clock_fn = clock_fn
        self._wall_ms_fn = wall_ms_fn
        self._sleep_fn = sleep_fn
        self.friction_window_sec = max(1.0, float(friction_window_sec))
        self.pause_sustain_sec = max(0.2, float(pause_sustain_sec))
        self.pattern_rate_limit_sec = max(1.0, float(pattern_rate_limit_sec))

        self._seen_arb_ids: "OrderedDict[str, float]" = OrderedDict()
        self._last_pattern_by_app: Dict[str, float] = {}
        self._friction_tasks: Dict[str, asyncio.Task[None]] = {}

        self._rituals_executed: int = 0
        self._rituals_preflight_blocked: int = 0
        self._rituals_tier_c_blocked: int = 0
        self._friction_skips: int = 0
        self._pattern_signals_emitted: int = 0
        self._pattern_firewall_drops: int = 0

    def set_event_emitter(self, cb: Optional[Callable[[Dict[str, Any]], Any]]) -> None:
        with self._lock:
            self._on_event_emit = cb

    def _emit(self, payload: Dict[str, Any]) -> None:
        with self._lock:
            cb = self._on_event_emit
        if cb is not None:
            try:
                cb(payload)
            except Exception as exc:
                LOGGER.debug("RitualBridge emit error: %s", exc)

    def stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "pc_rituals_executed": self._rituals_executed,
                "pc_rituals_preflight_blocked": self._rituals_preflight_blocked,
                "pc_rituals_tier_c_blocked": self._rituals_tier_c_blocked,
                "pc_ritual_friction_skips": self._friction_skips,
                "pc_pattern_signals_emitted": self._pattern_signals_emitted,
                "pc_pattern_firewall_drops": self._pattern_firewall_drops,
            }

    def _check_and_remember_arb_id(self, arb_id: str) -> bool:
        """Returns True if `arb_id` is new (accepted), False if duplicate."""
        clean = str(arb_id or "").strip()
        if not clean:
            return False
        with self._lock:
            if clean in self._seen_arb_ids:
                self._seen_arb_ids.move_to_end(clean)
                return False
            self._seen_arb_ids[clean] = float(self._clock_fn())
            while len(self._seen_arb_ids) > DEFAULT_ARB_DEDUP_CAPACITY:
                self._seen_arb_ids.popitem(last=False)
            return True

    async def execute_ritual(self, envelope: Dict[str, Any]) -> Dict[str, Any]:
        """Executes a single Android-arbitrated `"sky_execute_ritual"` request."""
        ritual_id = str(envelope.get("ritual_id") or "").strip()
        arb_id = str(envelope.get("arbitration_id") or "").strip()
        preferred_target = str(envelope.get("preferred_target") or "").strip().upper()
        media_query = str(envelope.get("media_query") or "").strip()
        browser = str(envelope.get("browser") or "").strip()
        steps = list(envelope.get("steps") or [])

        # 1. Single-arbitrator lock: PC never self-fires and requires explicit PC election + unique arbitration_id
        if preferred_target != "PC" or not arb_id:
            with self._lock:
                self._rituals_preflight_blocked += 1
            return {
                "ok": False,
                "error": "ARBITRATION_REQUIRED",
                "message": "PC executes rituals only when elected by Android with a unique arbitration_id.",
                "ritual_id": ritual_id,
                "arbitration_id": arb_id,
            }

        if not self._check_and_remember_arb_id(arb_id):
            return {
                "ok": True,
                "deduplicated": True,
                "ritual_id": ritual_id,
                "arbitration_id": arb_id,
                "message": "Duplicate arbitration_id ignored.",
            }

        # 2. Pre-flight check: unlocked + audio-free
        if self.activity_sensor is not None:
            snap = self.activity_sensor.sample()
            if not snap.pc_unlocked or snap.pc_audio_busy:
                with self._lock:
                    self._rituals_preflight_blocked += 1
                reason = "PC_LOCKED" if not snap.pc_unlocked else "PC_AUDIO_BUSY"
                return {
                    "ok": False,
                    "error": "PC_PREFLIGHT_BLOCKED",
                    "reason": reason,
                    "ritual_id": ritual_id,
                    "arbitration_id": arb_id,
                }

        # 3. Respect Wave 4.5 Human-Input Yield before launching ritual actions
        if self.yield_monitor is not None and getattr(self.yield_monitor, "is_yielded", False):
            with self._lock:
                self._rituals_preflight_blocked += 1
            return {
                "ok": False,
                "error": "YIELDED_TO_HUMAN",
                "message": "Aap control le lijiye — ritual paused cleanly.",
                "ritual_id": ritual_id,
                "arbitration_id": arb_id,
            }

        # 4. Enforce hard TIER_B cap across all ritual steps (TIER_C unconditionally blocked without prompt)
        for st in steps:
            if not isinstance(st, dict):
                continue
            action = str(st.get("action") or "").strip()
            args = dict(st.get("arguments") or {})
            decision = self.risk_classifier.classify(action=action, arguments=args)
            if decision.tier == TIER_C or decision.hard_blocked:
                with self._lock:
                    self._rituals_tier_c_blocked += 1
                return {
                    "ok": False,
                    "error": "TIER_CAP_EXCEEDED",
                    "blocked_action": action,
                    "ritual_id": ritual_id,
                    "arbitration_id": arb_id,
                }

        # 5. Execute YouTube/media step through Wave 4 YouTubeSmartEngine
        media_result: Optional[Dict[str, Any]] = None
        if media_query and self.youtube_engine is not None:
            try:
                if hasattr(self.youtube_engine, "play_sync"):
                    media_result = await asyncio.to_thread(
                        self.youtube_engine.play_sync,
                        media_query,
                        browser=browser or None,
                    )
                elif hasattr(self.youtube_engine, "play_smart"):
                    media_result = await asyncio.to_thread(
                        self.youtube_engine.play_smart,
                        media_query,
                        browser or None,
                    )
                elif hasattr(self.youtube_engine, "play"):
                    media_result = await asyncio.to_thread(
                        self.youtube_engine.play,
                        media_query,
                        browser=browser or None,
                    )
            except Exception as exc:
                LOGGER.debug("YouTube ritual launch failed: %s", exc)
                media_result = {"ok": False, "error": str(exc)}

        # 6. Execute multi-step workspace actions via Wave 3 Chainer capped at TIER_B
        chain_result: Optional[Dict[str, Any]] = None
        if steps and self.chainer is not None:
            res = await self.chainer.execute_chain(
                goal=f"ritual:{ritual_id or arb_id}",
                steps=steps,
                max_allowed_tier=TIER_B,
            )
            if getattr(res, "status", "") in ("BLOCKED", "ABORTED") and "TIER" in str(getattr(res, "error", "")):
                with self._lock:
                    self._rituals_tier_c_blocked += 1
                return {
                    "ok": False,
                    "error": "TIER_CAP_EXCEEDED",
                    "ritual_id": ritual_id,
                    "arbitration_id": arb_id,
                }
            chain_result = {
                "ok": bool(getattr(res, "ok", False)),
                "status": str(getattr(res, "status", "")),
                "completed_steps": int(getattr(res, "completed_steps", 0)),
            }

        with self._lock:
            self._rituals_executed += 1

        # 7. Arm non-blocking 15s genuine-friction monitor
        active_app = browser or ("youtube" if media_query else "workspace")
        if media_query or steps:
            self._spawn_friction_monitor(ritual_id=ritual_id, arb_id=arb_id, active_app=active_app)

        return {
            "ok": True,
            "ritual_id": ritual_id,
            "arbitration_id": arb_id,
            "media": media_result,
            "chain": chain_result,
            "message": "Ritual started on PC.",
        }

    def _spawn_friction_monitor(self, *, ritual_id: str, arb_id: str, active_app: str) -> None:
        try:
            loop = asyncio.get_running_loop()
        except RuntimeError:
            return
        task_key = arb_id or ritual_id or f"fr_{secrets.token_hex(4)}"

        async def _watch() -> None:
            try:
                await self.monitor_friction_once(
                    ritual_id=ritual_id,
                    arb_id=arb_id,
                    active_app=active_app,
                )
            except asyncio.CancelledError:
                return
            finally:
                with self._lock:
                    self._friction_tasks.pop(task_key, None)

        task = loop.create_task(_watch(), name=f"jarvis_sky_friction_{task_key[:12]}")
        with self._lock:
            self._friction_tasks[task_key] = task

    async def monitor_friction_once(
        self,
        *,
        ritual_id: str,
        arb_id: str,
        active_app: str,
        poll_interval_sec: float = 0.5,
    ) -> Optional[Dict[str, Any]]:
        """
        Monitors spawned ritual playback for `15.0s` and emits canonical `"ritual_friction_skip"`
        ONLY on genuine user friction (paused/muted sustained >= `2.0s`, skipped track, or closed tab).
        Brief 1.0s buffering MUST NOT trigger a false positive.
        """
        start_m = float(self._clock_fn())
        paused_since_m: Optional[float] = None
        initial_video_id: str = ""
        confirmed_playing = False

        while (float(self._clock_fn()) - start_m) < self.friction_window_sec:
            state = self._sample_ritual_state(active_app)
            if state is None:
                await self._sleep_fn(poll_interval_sec)
                continue

            status = str(state.get("status") or "").lower()
            vid = str(state.get("video_id") or "")
            if status == "playing":
                confirmed_playing = True
                paused_since_m = None
                if not initial_video_id and vid:
                    initial_video_id = vid
            elif status == "buffering":
                # Ignore transient buffering completely
                paused_since_m = None
            elif status == "closed" and confirmed_playing:
                return self._record_and_emit_friction(
                    ritual_id=ritual_id,
                    arb_id=arb_id,
                    active_app=active_app,
                    elapsed_sec=float(self._clock_fn()) - start_m,
                    reason="tab_or_app_closed",
                )
            elif status == "skipped" and confirmed_playing:
                return self._record_and_emit_friction(
                    ritual_id=ritual_id,
                    arb_id=arb_id,
                    active_app=active_app,
                    elapsed_sec=float(self._clock_fn()) - start_m,
                    reason="track_skipped",
                )
            elif initial_video_id and vid and vid != initial_video_id and confirmed_playing:
                return self._record_and_emit_friction(
                    ritual_id=ritual_id,
                    arb_id=arb_id,
                    active_app=active_app,
                    elapsed_sec=float(self._clock_fn()) - start_m,
                    reason="track_skipped",
                )
            elif status in ("paused", "muted") and confirmed_playing:
                now_m = float(self._clock_fn())
                if paused_since_m is None:
                    paused_since_m = now_m
                elif (now_m - paused_since_m) >= self.pause_sustain_sec:
                    return self._record_and_emit_friction(
                        ritual_id=ritual_id,
                        arb_id=arb_id,
                        active_app=active_app,
                        elapsed_sec=now_m - start_m,
                        reason=f"sustained_{status}",
                    )
            await self._sleep_fn(poll_interval_sec)
        return None

    def _sample_ritual_state(self, active_app: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            fn = self._playback_state_fn
        if fn is not None:
            return fn(active_app)
        if self.youtube_engine is not None and hasattr(self.youtube_engine, "extract_active_youtube_state"):
            try:
                st = self.youtube_engine.extract_active_youtube_state()
                if st is None:
                    return None
                if isinstance(st, dict):
                    return {
                        "status": "paused" if st.get("paused") else ("playing" if st.get("videoId") or st.get("video_id") else "buffering"),
                        "video_id": str(st.get("videoId") or st.get("video_id") or ""),
                    }
                return {
                    "status": "paused" if getattr(st, "is_paused", False) else ("playing" if getattr(st, "video_id", "") else "buffering"),
                    "video_id": str(getattr(st, "video_id", "") or ""),
                }
            except Exception:
                return None
        return None

    def _record_and_emit_friction(
        self,
        *,
        ritual_id: str,
        arb_id: str,
        active_app: str,
        elapsed_sec: float,
        reason: str,
    ) -> Dict[str, Any]:
        event = {
            "type": "ritual_friction_skip",
            "ritual_id": ritual_id,
            "arbitration_id": arb_id,
            "active_app": str(active_app or ""),
            "elapsed_sec": round(max(0.0, float(elapsed_sec)), 2),
            "reason": str(reason),
            "timestamp_ms": int(self._wall_ms_fn()),
        }
        with self._lock:
            self._friction_skips += 1
        self._emit(event)
        return event

    def observe_app_session(
        self,
        app_name: str,
        window_title: str = "",
        sustained_sec: float = 0.0,
    ) -> Optional[Dict[str, Any]]:
        """
        Privacy-safe dynamic pattern observer invoked by `PcActivitySensor`'s single `2.0s` loop.
        Drops banking/UPI/Incognito/password/`.env` sessions via `PcPrivacyFirewall` Layer 1-3,
        and rate-limits clean `"pc_pattern_signal"` events to `<= 1/app/hour`.
        """
        raw_app = str(app_name or "").strip()
        raw_title = str(window_title or "").strip()
        if not raw_app:
            return None

        dec = self.firewall.evaluate_context(process_name=raw_app, window_title=raw_title)
        if not dec.allowed:
            with self._lock:
                self._pattern_firewall_drops += 1
            return None

        clean_app = self.firewall.scrub_text(raw_app).sanitized_text.strip()
        if not clean_app:
            with self._lock:
                self._pattern_firewall_drops += 1
            return None

        key = clean_app.lower()
        now_m = float(self._clock_fn())
        with self._lock:
            last_m = self._last_pattern_by_app.get(key)
            if last_m is not None and (now_m - last_m) < self.pattern_rate_limit_sec:
                return None
            self._last_pattern_by_app[key] = now_m
            self._pattern_signals_emitted += 1

        now_ms = int(self._wall_ms_fn())
        hour_of_day = datetime.datetime.fromtimestamp(now_ms / 1000.0).hour
        event = {
            "type": "pc_pattern_signal",
            "event_id": f"pat_{secrets.token_hex(6)}",
            "app_name": clean_app,
            "category": classify_app_category(clean_app),
            "sustained_sec": round(max(0.0, float(sustained_sec)), 2),
            "hour_of_day": int(hour_of_day),
            "timestamp_ms": now_ms,
        }
        self._emit(event)
        return event

    async def cancel_all_tasks(self) -> int:
        with self._lock:
            tasks = list(self._friction_tasks.values())
            self._friction_tasks.clear()
        for t in tasks:
            t.cancel()
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)
        return len(tasks)
