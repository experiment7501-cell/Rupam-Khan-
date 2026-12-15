"""
JARVIS V6 Ultimate — PC System Health Guardian (`health_guardian.py`).

Monitors PC CPU sustained load, RAM pressure, battery level, thermal sensors, and hung/runaway
processes via `psutil` (or an injectable `HealthMetricsAdapter` for deterministic CI):
- Emits structured silent health alerts (`INFO`, `WARNING`, `CRITICAL`) to push to Android over WSS.
- Enforces **Tier-B Explicit Confirmation** before terminating any runaway/hung process:
  * Without a valid user-confirmed `confirmation_token`, `mitigate_process(...)` ALWAYS refuses
    execution (`requiresConfirmation=True`) and issues a single-use short-lived challenge token.
  * Never kills critical Windows OS processes (`system`, `csrss.exe`, `wininit.exe`, `lsass.exe`,
    `services.exe`, `smss.exe`, `explorer.exe`).
"""

from __future__ import annotations

from dataclasses import dataclass, field
import secrets
import time
from typing import Dict, List, Optional, Protocol, Tuple

try:
    import psutil  # type: ignore
except ImportError:  # pragma: no cover
    psutil = None  # type: ignore


PROTECTED_OS_PROCESSES = frozenset(
    {
        "system",
        "system idle process",
        "registry",
        "smss.exe",
        "csrss.exe",
        "wininit.exe",
        "services.exe",
        "lsass.exe",
        "svchost.exe",
        "explorer.exe",
        "dwm.exe",
        "init",
        "systemd",
    }
)


@dataclass(frozen=True)
class ProcessSample:
    pid: int
    name: str
    cpu_percent: float
    memory_mb: float
    not_responding: bool = False


@dataclass(frozen=True)
class SystemHealthSample:
    cpu_percent: float
    ram_percent: float
    battery_percent: Optional[float] = None
    battery_plugged: bool = True
    temperature_c: Optional[float] = None
    top_processes: Tuple[ProcessSample, ...] = ()
    timestamp_ms: int = 0


@dataclass(frozen=True)
class HealthAlert:
    code: str
    severity: str  # WARNING | CRITICAL
    message: str
    suggested_pid: Optional[int] = None
    suggested_process: str = ""
    requires_tier_b_confirmation: bool = False

    def to_dict(self) -> Dict[str, object]:
        return {
            "code": self.code,
            "severity": self.severity,
            "message": self.message,
            "suggestedPid": self.suggested_pid,
            "suggestedProcess": self.suggested_process,
            "requiresTierBConfirmation": self.requires_tier_b_confirmation,
        }


class HealthMetricsAdapter(Protocol):
    def read_sample(self) -> SystemHealthSample:
        ...

    def terminate_pid(self, pid: int) -> bool:
        ...


class DefaultHealthMetricsAdapter:
    """Real `psutil` health probe with safe fallback when optional thermal sensors are unavailable."""

    def read_sample(self) -> SystemHealthSample:
        now_ms = int(time.time() * 1000)
        if psutil is None:
            return SystemHealthSample(cpu_percent=0.0, ram_percent=0.0, timestamp_ms=now_ms)
        try:
            cpu = float(psutil.cpu_percent(interval=0.0))
            ram = float(psutil.virtual_memory().percent)
            bat = psutil.sensors_battery()
            bat_pct = float(bat.percent) if bat is not None else None
            bat_plugged = bool(bat.power_plugged) if bat is not None else True

            temp_c: Optional[float] = None
            if hasattr(psutil, "sensors_temperatures"):
                try:
                    temps = psutil.sensors_temperatures() or {}
                    readings = [e.current for arr in temps.values() for e in arr if getattr(e, "current", None)]
                    if readings:
                        temp_c = float(max(readings))
                except Exception:
                    temp_c = None

            procs: List[ProcessSample] = []
            for p in psutil.process_iter(attrs=["pid", "name", "cpu_percent", "memory_info"]):
                try:
                    info = p.info
                    mem_info = info.get("memory_info")
                    mem_mb = (float(mem_info.rss) / (1024.0 * 1024.0)) if mem_info else 0.0
                    procs.append(
                        ProcessSample(
                            pid=int(info.get("pid") or 0),
                            name=str(info.get("name") or ""),
                            cpu_percent=float(info.get("cpu_percent") or 0.0),
                            memory_mb=round(mem_mb, 1),
                        )
                    )
                except Exception:
                    continue
            procs.sort(key=lambda item: (item.cpu_percent, item.memory_mb), reverse=True)
            return SystemHealthSample(
                cpu_percent=cpu,
                ram_percent=ram,
                battery_percent=bat_pct,
                battery_plugged=bat_plugged,
                temperature_c=temp_c,
                top_processes=tuple(procs[:5]),
                timestamp_ms=now_ms,
            )
        except Exception:
            return SystemHealthSample(cpu_percent=0.0, ram_percent=0.0, timestamp_ms=now_ms)

    def terminate_pid(self, pid: int) -> bool:
        if psutil is None:
            return False
        try:
            proc = psutil.Process(int(pid))
            proc.terminate()
            proc.wait(timeout=2.0)
            return True
        except Exception:
            return False


class PcHealthGuardian:
    """Evaluates PC telemetry, generates silent Android alerts, and gates mitigation behind Tier-B confirmation."""

    def __init__(
        self,
        adapter: Optional[HealthMetricsAdapter] = None,
        cpu_warn_pct: float = 90.0,
        ram_warn_pct: float = 88.0,
        battery_low_pct: float = 15.0,
        thermal_warn_c: float = 88.0,
    ) -> None:
        self._adapter: HealthMetricsAdapter = adapter or DefaultHealthMetricsAdapter()
        self.cpu_warn_pct = float(cpu_warn_pct)
        self.ram_warn_pct = float(ram_warn_pct)
        self.battery_low_pct = float(battery_low_pct)
        self.thermal_warn_c = float(thermal_warn_c)
        self._pending_confirmations: Dict[str, Tuple[int, str, float]] = {}

    def evaluate(self, sample: Optional[SystemHealthSample] = None) -> Dict[str, object]:
        s = sample if sample is not None else self._adapter.read_sample()
        alerts: List[HealthAlert] = []

        if s.cpu_percent >= self.cpu_warn_pct:
            top = s.top_processes[0] if s.top_processes else None
            alerts.append(
                HealthAlert(
                    code="CPU_HIGH",
                    severity="CRITICAL" if s.cpu_percent >= 96.0 else "WARNING",
                    message=f"PC CPU usage is at {s.cpu_percent:.0f}%.",
                    suggested_pid=top.pid if top else None,
                    suggested_process=top.name if top else "",
                    requires_tier_b_confirmation=top is not None,
                )
            )

        if s.ram_percent >= self.ram_warn_pct:
            alerts.append(
                HealthAlert(
                    code="RAM_PRESSURE",
                    severity="CRITICAL" if s.ram_percent >= 95.0 else "WARNING",
                    message=f"PC memory usage is high ({s.ram_percent:.0f}%).",
                )
            )

        if s.battery_percent is not None and not s.battery_plugged and s.battery_percent <= self.battery_low_pct:
            alerts.append(
                HealthAlert(
                    code="BATTERY_LOW",
                    severity="CRITICAL" if s.battery_percent <= 8.0 else "WARNING",
                    message=f"PC battery is low ({s.battery_percent:.0f}%, unplugged).",
                )
            )

        if s.temperature_c is not None and s.temperature_c >= self.thermal_warn_c:
            alerts.append(
                HealthAlert(
                    code="THERMAL_HIGH",
                    severity="CRITICAL" if s.temperature_c >= 95.0 else "WARNING",
                    message=f"PC temperature reached {s.temperature_c:.1f}C.",
                )
            )

        for p in s.top_processes:
            if p.not_responding and p.name.lower() not in PROTECTED_OS_PROCESSES:
                alerts.append(
                    HealthAlert(
                        code="HUNG_PROCESS",
                        severity="WARNING",
                        message=f"Process '{p.name}' (PID {p.pid}) is not responding.",
                        suggested_pid=p.pid,
                        suggested_process=p.name,
                        requires_tier_b_confirmation=True,
                    )
                )

        return {
            "cpuPercent": round(s.cpu_percent, 1),
            "ramPercent": round(s.ram_percent, 1),
            "batteryPercent": s.battery_percent,
            "batteryPlugged": s.battery_plugged,
            "temperatureC": s.temperature_c,
            "silentAlertCount": len(alerts),
            "alerts": [a.to_dict() for a in alerts],
            "timestampMs": s.timestamp_ms or int(time.time() * 1000),
        }

    def request_tier_b_mitigation(self, pid: int, process_name: str) -> Dict[str, object]:
        """Issues a short-lived Tier-B confirmation token for killing a non-protected process."""
        clean_name = (process_name or "").strip().lower()
        if clean_name in PROTECTED_OS_PROCESSES or pid <= 4:
            return {
                "ok": False,
                "blocked": True,
                "error": f"PROTECTED_OS_PROCESS:{process_name}",
            }
        token = f"tierb_{secrets.token_hex(8)}"
        self._pending_confirmations[token] = (int(pid), process_name, time.time() + 60.0)
        return {
            "ok": True,
            "requiresConfirmation": True,
            "tier": "TIER_B",
            "confirmationToken": token,
            "pid": int(pid),
            "processName": process_name,
        }

    def confirm_and_mitigate_process(
        self,
        pid: int,
        process_name: str,
        confirmation_token: Optional[str] = None,
    ) -> Dict[str, object]:
        """
        Executes process termination ONLY if a valid, unexpired Tier-B confirmation token is supplied.
        """
        clean_name = (process_name or "").strip().lower()
        if clean_name in PROTECTED_OS_PROCESSES or pid <= 4:
            return {
                "ok": False,
                "blocked": True,
                "error": f"PROTECTED_OS_PROCESS:{process_name}",
            }
        if not confirmation_token or confirmation_token not in self._pending_confirmations:
            challenge = self.request_tier_b_mitigation(pid, process_name)
            challenge["ok"] = False
            challenge["error"] = "TIER_B_CONFIRMATION_REQUIRED"
            return challenge

        expected_pid, expected_name, expires_at = self._pending_confirmations.pop(confirmation_token)
        if time.time() > expires_at or expected_pid != int(pid):
            return {
                "ok": False,
                "error": "TIER_B_TOKEN_EXPIRED_OR_MISMATCH",
            }

        killed = self._adapter.terminate_pid(int(pid))
        return {
            "ok": bool(killed),
            "terminatedPid": int(pid) if killed else None,
            "processName": expected_name,
            "tier": "TIER_B_CONFIRMED",
        }
