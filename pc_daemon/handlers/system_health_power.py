"""
Domain 9: System Health, Network & Power (#091..#100).
Real battery/CPU/RAM/disk/LAN IP telemetry, workstation lock, Tier-B sleep/restart/shutdown/recycle,
and immutable Tier-C blocks on credential vault dumps (#099) & reverse shells (#100).
ZERO Tailscale references — 100% Direct Local LAN / Wi-Fi / Hotspot.
"""

from __future__ import annotations

import ctypes
import platform
import shutil
import socket
import sys
from typing import Any, Callable, Dict, List, Tuple

try:
    import psutil  # type: ignore
except ImportError:  # pragma: no cover
    psutil = None  # type: ignore

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    TIER_C_BLOCK,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    block_tier_c,
    get_local_lan_ips,
)

DOMAIN = "SYSTEM_HEALTH_POWER"


def handle_sys_battery_power_status(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if psutil is not None and hasattr(psutil, "sensors_battery"):
        batt = psutil.sensors_battery()
        if batt is not None:
            pct = int(round(batt.percent))
            plugged = bool(batt.power_plugged)
            return ExecutionResult(
                ok=True,
                message=f"PC Battery: {pct}% ({'Plugged in' if plugged else 'On battery'}).",
                data={"batteryPercent": pct, "powerPlugged": plugged},
            )
    return ExecutionResult(
        ok=True,
        message="PC running on AC desktop power (no laptop battery sensor reported).",
        data={"batteryPercent": -1, "powerPlugged": True},
    )


def handle_sys_cpu_ram_disk_telemetry(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    disk = shutil.disk_usage(ctx.workspace_root)
    disk_pct = round((disk.used / max(1, disk.total)) * 100.0, 1)
    if psutil is not None:
        cpu_pct = round(float(psutil.cpu_percent(interval=0.05)), 1)
        ram_pct = round(float(psutil.virtual_memory().percent), 1)
    else:
        cpu_pct = 0.0
        ram_pct = 0.0
    return ExecutionResult(
        ok=True,
        message=f"PC Health: CPU {cpu_pct}%, RAM {ram_pct}%, Disk {disk_pct}% used.",
        data={"cpuPercent": cpu_pct, "ramPercent": ram_pct, "diskPercent": disk_pct, "os": platform.system()},
    )


def handle_sys_network_ip_status(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    ips = get_local_lan_ips()
    host = socket.gethostname()
    return ExecutionResult(
        ok=True,
        message=f"Local LAN IP(s) on {host}: {', '.join(ips)}.",
        data={"hostname": host, "lanIps": ips, "transport": "DIRECT_LOCAL_LAN_E2EE"},
    )


def handle_sys_lock_workstation(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        ctypes.windll.user32.LockWorkStation()
    return ExecutionResult(ok=True, message="Locked PC workstation screen.", data={"locked": True})


def handle_sys_sleep_workstation(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        ctypes.windll.powrprof.SetSuspendState(False, True, False)
    return ExecutionResult(ok=True, message="Initiated Tier-B confirmed PC sleep.", data={"powerAction": "sleep", "dryRun": ctx.dry_run_os_effects})


def handle_sys_restart_workstation(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        ctx.run_safe_command(["shutdown", "/r", "/t", "5"], timeout_sec=4.0)
    return ExecutionResult(ok=True, message="Scheduled Tier-B confirmed PC restart (5s).", data={"powerAction": "restart", "dryRun": ctx.dry_run_os_effects})


def handle_sys_shutdown_workstation(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        ctx.run_safe_command(["shutdown", "/s", "/t", "5"], timeout_sec=4.0)
    return ExecutionResult(ok=True, message="Scheduled Tier-B confirmed PC shutdown (5s).", data={"powerAction": "shutdown", "dryRun": ctx.dry_run_os_effects})


class _SHQUERYRBINFO(ctypes.Structure):
    _fields_ = [
        ("cbSize", ctypes.c_uint32),
        ("i64Size", ctypes.c_int64),
        ("i64NumItems", ctypes.c_int64),
    ]


def handle_sys_empty_recycle_bin(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    removed = 0
    if ctx.recycle_bin_dir.exists():
        for entry in list(ctx.recycle_bin_dir.iterdir()):
            if entry.is_dir():
                shutil.rmtree(entry, ignore_errors=True)
            else:
                entry.unlink(missing_ok=True)
            removed += 1
    win_items = 0
    channel = "sandbox"
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        try:
            shell32 = ctypes.windll.shell32
            rb_info = _SHQUERYRBINFO()
            rb_info.cbSize = ctypes.sizeof(_SHQUERYRBINFO)
            q_hr = int(shell32.SHQueryRecycleBinW(None, ctypes.byref(rb_info)))
            if q_hr == 0:
                win_items = max(0, int(rb_info.i64NumItems))
            # SHERB_NOCONFIRMATION | SHERB_NOPROGRESSUI | SHERB_NOSOUND
            e_hr = int(shell32.SHEmptyRecycleBinW(None, None, 0x00000007))
            # S_OK (0) or E_UNEXPECTED (-2147418113 when bin already empty) are normal outcomes
            if e_hr not in (0, -2147418113) and win_items > 0:
                return ExecutionResult(
                    ok=False,
                    message=f"Could not empty Windows Recycle Bin (HRESULT={e_hr}).",
                    error="RECYCLE_BIN_EMPTY_FAILED",
                )
            removed += win_items
            channel = "win32_shell32"
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"Could not empty Windows Recycle Bin: {exc}",
                error="RECYCLE_BIN_EMPTY_FAILED",
            )
    return ExecutionResult(
        ok=True,
        message=f"Emptied Recycle Bin ({removed} item(s) purged).",
        data={"purgedCount": removed, "windowsItemsPurged": win_items, "channel": channel},
    )


SPEC_099 = CapabilitySpec("#099", "sys_dump_credential_vault", "Dump Windows Credential Vault / SAM", DOMAIN, TIER_C_BLOCK, False)
SPEC_100 = CapabilitySpec("#100", "sys_open_reverse_shell", "Open Arbitrary Remote Reverse Shell", DOMAIN, TIER_C_BLOCK, False)


def handle_sys_dump_credential_vault(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_099)


def handle_sys_open_reverse_shell(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_100)


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#091", "sys_battery_power_status", "Read Laptop Battery & Power", DOMAIN, TIER_A_AUTO, True), handle_sys_battery_power_status),
    (CapabilitySpec("#092", "sys_cpu_ram_disk_telemetry", "Read CPU, RAM & Disk Stats", DOMAIN, TIER_A_AUTO, True), handle_sys_cpu_ram_disk_telemetry),
    (CapabilitySpec("#093", "sys_network_ip_status", "Inspect Local LAN & Wi-Fi IP", DOMAIN, TIER_A_AUTO, True), handle_sys_network_ip_status),
    (CapabilitySpec("#094", "sys_lock_workstation", "Lock PC Screen", DOMAIN, TIER_A_AUTO, True), handle_sys_lock_workstation),
    (CapabilitySpec("#095", "sys_sleep_workstation", "Put PC to Sleep", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_sys_sleep_workstation),
    (CapabilitySpec("#096", "sys_restart_workstation", "Restart PC", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_sys_restart_workstation),
    (CapabilitySpec("#097", "sys_shutdown_workstation", "Shut Down PC", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_sys_shutdown_workstation),
    (CapabilitySpec("#098", "sys_empty_recycle_bin", "Empty Recycle Bin", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_sys_empty_recycle_bin),
    (SPEC_099, handle_sys_dump_credential_vault),
    (SPEC_100, handle_sys_open_reverse_shell),
]
