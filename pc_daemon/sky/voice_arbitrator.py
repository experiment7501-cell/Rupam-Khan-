"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — Active-Call-Safe Revision-Locked Voice Arbitrator (`voice_arbitrator.py`).

Enforces strictly ONE voice owner (`"PC"` OR `"PHONE"`):
- Monotonic `revision`: ignores any stale envelope with `revision <= last_revision`.
- Wires directly into Wave 5 `PcActivitySensor.set_voice_endpoint_active(bool)`.
- Active-Call Protection: passive PC unlock/activity NEVER steals an active Phone Live Call
  UNLESS `explicit_user_action=True` (e.g., `Ctrl+Space` on PC) OR `auto_transfer_on_unlock=True`
  AND `pc_voice_ready=True`!
- Explicit Phone Call tap (`owner="PHONE"`, `explicit_user_action=True`) immediately reclaims
  ownership so the user's phone button never deadlocks.
- `0ms` fail-safe revert to `"PHONE"` on PC lock, idle `>= 90s`, missing mic, or tunnel disconnect.
"""

from __future__ import annotations

import threading
import time
from typing import Any, Callable, Dict, Optional


OWNER_PC = "PC"
OWNER_PHONE = "PHONE"


class VoiceEndpointArbitrator:
    """Revision-locked single voice-endpoint arbitrator across Windows PC and Android Phone."""

    def __init__(
        self,
        activity_sensor: Optional[Any] = None,
        emit_fn: Optional[Callable[[Dict[str, Any]], Any]] = None,
        clock_ms_fn: Callable[[], int] = lambda: int(time.time() * 1000),
    ) -> None:
        self._lock = threading.RLock()
        self.activity_sensor = activity_sensor
        self._emit_fn = emit_fn
        self._clock_ms_fn = clock_ms_fn

        self._owner: str = OWNER_PHONE
        self._revision: int = 0
        self._phone_call_active: bool = False
        self._pc_voice_ready: bool = False
        self._auto_transfer_on_unlock: bool = False
        self._last_reason: str = "init_phone_default"

        self._handoffs_to_pc: int = 0
        self._handoffs_to_phone: int = 0
        self._disconnect_failovers: int = 0
        self._stale_revisions_ignored: int = 0

    def set_emit_callback(self, cb: Optional[Callable[[Dict[str, Any]], Any]]) -> None:
        with self._lock:
            self._emit_fn = cb

    def set_pc_voice_ready(self, ready: bool) -> None:
        with self._lock:
            self._pc_voice_ready = bool(ready)
        if not ready and self.owner == OWNER_PC:
            self.failover_to_phone(reason="pc_voice_not_ready", is_disconnect=False)

    def set_auto_transfer_on_unlock(self, enabled: bool) -> None:
        with self._lock:
            self._auto_transfer_on_unlock = bool(enabled)

    def set_phone_call_active(self, active: bool) -> None:
        with self._lock:
            self._phone_call_active = bool(active)

    @property
    def owner(self) -> str:
        with self._lock:
            return self._owner

    @property
    def revision(self) -> int:
        with self._lock:
            return self._revision

    def _sync_activity_sensor(self, is_pc_owner: bool) -> None:
        sensor = self.activity_sensor
        if sensor is not None and hasattr(sensor, "set_voice_endpoint_active"):
            try:
                sensor.set_voice_endpoint_active(bool(is_pc_owner))
            except Exception:
                pass

    def _emit_envelope(self, env: Dict[str, Any]) -> None:
        with self._lock:
            cb = self._emit_fn
        if cb is not None:
            try:
                cb(env)
            except Exception:
                pass

    def _build_envelope(
        self,
        env_type: str,
        owner: str,
        previous_owner: str,
        reason: str,
        explicit_user_action: bool,
        revision: int,
    ) -> Dict[str, Any]:
        return {
            "type": env_type,
            "owner": owner,
            "previous_owner": previous_owner,
            "reason": reason,
            "explicit_user_action": bool(explicit_user_action),
            "revision": int(revision),
            "timestamp_ms": int(self._clock_ms_fn()),
        }

    def claim_pc(
        self,
        reason: str = "pc_active",
        explicit_user_action: bool = False,
        pc_unlocked: bool = True,
        idle_seconds: float = 0.0,
    ) -> Optional[Dict[str, Any]]:
        """Attempts to transfer voice ownership to PC, enforcing active-call protection."""
        with self._lock:
            if not self._pc_voice_ready or not pc_unlocked or float(idle_seconds) >= 90.0:
                return None
            # Active-call protection: passive unlock NEVER yanks an ongoing Phone Live Call
            # unless explicit Ctrl+Space OR user enabled auto_transfer_on_unlock!
            if self._phone_call_active and not explicit_user_action and not self._auto_transfer_on_unlock:
                return None

            prev = self._owner
            if prev == OWNER_PC:
                return None
            self._owner = OWNER_PC
            self._revision += 1
            rev = self._revision
            self._last_reason = reason
            self._handoffs_to_pc += 1
            env = self._build_envelope(
                "voice_endpoint_claim",
                OWNER_PC,
                prev,
                reason,
                explicit_user_action,
                rev,
            )

        self._sync_activity_sensor(True)
        self._emit_envelope(env)
        return env

    def failover_to_phone(self, reason: str = "pc_unavailable", is_disconnect: bool = False) -> Dict[str, Any]:
        """0ms fail-safe revert to PHONE owner."""
        with self._lock:
            prev = self._owner
            self._owner = OWNER_PHONE
            self._revision += 1
            rev = self._revision
            self._last_reason = reason
            if prev == OWNER_PC:
                self._handoffs_to_phone += 1
            if is_disconnect:
                self._disconnect_failovers += 1
            env = self._build_envelope(
                "voice_endpoint_release",
                OWNER_PHONE,
                prev,
                reason,
                False,
                rev,
            )
        self._sync_activity_sensor(False)
        self._emit_envelope(env)
        return env

    def apply_remote_envelope(self, envelope: Dict[str, Any]) -> bool:
        """Applies canonical `voice_endpoint_claim`/`release`/`handoff` strictly by monotonic revision."""
        env_type = str(envelope.get("type") or "").strip()
        if env_type not in ("voice_endpoint_claim", "voice_endpoint_release", "voice_endpoint_handoff"):
            return False

        target_owner = str(envelope.get("owner") or "").strip().upper()
        if target_owner not in (OWNER_PC, OWNER_PHONE):
            return False

        incoming_rev = int(envelope.get("revision") or 0)
        explicit = bool(envelope.get("explicit_user_action", False))
        reason = str(envelope.get("reason") or env_type)

        with self._lock:
            if incoming_rev <= self._revision:
                self._stale_revisions_ignored += 1
                return False

            if target_owner == OWNER_PC:
                if not self._pc_voice_ready:
                    return False
                if self._phone_call_active and not explicit and not self._auto_transfer_on_unlock:
                    return False

            prev = self._owner
            self._owner = target_owner
            self._revision = incoming_rev
            self._last_reason = reason
            if target_owner == OWNER_PC and prev != OWNER_PC:
                self._handoffs_to_pc += 1
            elif target_owner == OWNER_PHONE and prev != OWNER_PHONE:
                self._handoffs_to_phone += 1

        self._sync_activity_sensor(target_owner == OWNER_PC)
        return True

    def on_pc_activity_update(
        self,
        pc_unlocked: bool,
        idle_seconds: float,
        was_just_unlocked: bool = False,
    ) -> Optional[Dict[str, Any]]:
        if not pc_unlocked or float(idle_seconds) >= 90.0:
            if self.owner == OWNER_PC:
                return self.failover_to_phone(
                    reason="pc_locked" if not pc_unlocked else "pc_idle_90s",
                    is_disconnect=False,
                )
            return None
        if was_just_unlocked:
            return self.claim_pc(
                reason="pc_unlock_auto_transfer" if self._auto_transfer_on_unlock else "pc_unlock",
                explicit_user_action=False,
                pc_unlocked=True,
                idle_seconds=idle_seconds,
            )
        return None

    def snapshot(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "owner": self._owner,
                "revision": int(self._revision),
                "pc_voice_ready": bool(self._pc_voice_ready),
                "phone_call_active": bool(self._phone_call_active),
                "auto_transfer_on_unlock": bool(self._auto_transfer_on_unlock),
                "last_reason": self._last_reason,
            }

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "voice_owner": self._owner,
                "voice_owner_revision": int(self._revision),
                "voice_endpoint_handoffs_to_pc": int(self._handoffs_to_pc),
                "voice_endpoint_handoffs_to_phone": int(self._handoffs_to_phone),
                "voice_endpoint_disconnect_failovers": int(self._disconnect_failovers),
                "voice_endpoint_stale_revisions_ignored": int(self._stale_revisions_ignored),
            }
