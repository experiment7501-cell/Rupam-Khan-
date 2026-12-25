"""
Domain 2: App Lifecycle & Process Control (#013..#022).
Strict allowlist app launching, psutil process inspection, winget package management (shell=False),
and immutable Tier-C block on antivirus/defender disablement (#022).
"""

from __future__ import annotations

import os
import re
import subprocess
import sys
from typing import Any, Callable, Dict, List, Tuple

try:
    import psutil  # type: ignore
except ImportError:  # pragma: no cover
    psutil = None  # type: ignore

from .base import (
    ALLOWED_SAFE_APPS,
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    TIER_C_BLOCK,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    block_tier_c,
    sanitize_untrusted_text,
)

DOMAIN = "APP_LIFECYCLE"
PROTECTED_SYSTEM_PROCS = frozenset({"system", "csrss.exe", "lsass.exe", "wininit.exe", "services.exe", "smss.exe", "init", "systemd"})
VALID_WINGET_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{1,80}$")


def _resolve_app_command(raw_name: str) -> Tuple[str, List[str]]:
    cleaned = raw_name.strip().lower()
    for alias, argv in ALLOWED_SAFE_APPS.items():
        if alias in cleaned:
            return alias, list(argv)
    return cleaned, []


def handle_app_launch_by_name(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = str(args.get("app") or args.get("name") or args.get("goal") or "notepad").strip()
    alias, argv = _resolve_app_command(raw)
    if not argv:
        return ExecutionResult(
            ok=False,
            message=f"App '{raw}' is not in the safe desktop launch allowlist.",
            error="APP_NOT_ALLOWLISTED",
        )
    launched_pid = 0
    if not ctx.dry_run_os_effects:
        from bridge_security import detached_gui_popen_kwargs

        try:
            proc = subprocess.Popen(argv, **detached_gui_popen_kwargs())
            launched_pid = proc.pid
        except OSError as exc:
            return ExecutionResult(ok=False, message=f"Could not launch '{alias}': {exc}", error="LAUNCH_FAILED")
    ctx.active_window_title = alias.title()
    return ExecutionResult(ok=True, message=f"Launched '{alias}'.", data={"app": alias, "argv": argv, "pid": launched_pid})


def handle_app_list_running(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    limit = max(1, min(50, int(args.get("limit", 25))))
    processes: List[Dict[str, Any]] = []
    if psutil is not None:
        for proc in psutil.process_iter(attrs=["pid", "name", "memory_percent"]):
            info = proc.info
            processes.append({
                "pid": int(info.get("pid") or 0),
                "name": str(info.get("name") or ""),
                "memoryPercent": round(float(info.get("memory_percent") or 0.0), 2),
            })
            if len(processes) >= limit:
                break
    else:
        processes.append({"pid": os.getpid(), "name": "python3", "memoryPercent": 1.0})
    return ExecutionResult(ok=True, message=f"Listed {len(processes)} running process(es).", data={"processes": processes})


def handle_app_get_active_foreground(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw_title = ctx.get_foreground_window_title()
    clean_title, flagged = sanitize_untrusted_text(raw_title)
    return ExecutionResult(
        ok=True,
        message=f"Active foreground app: '{clean_title}'.",
        data={"title": clean_title, "injectionFiltered": flagged},
    )


def handle_app_focus_or_launch(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = str(args.get("app") or args.get("name") or args.get("goal") or "notepad").strip()
    windows = ctx.list_windows_os()
    for w in windows:
        title = str(w.get("title", ""))
        if raw.lower() in title.lower():
            ctx.active_window_title = title
            return ExecutionResult(ok=True, message=f"Focused existing window '{title}'.", data={"focused": True, "title": title})
    return handle_app_launch_by_name(ctx, {"app": raw})


def handle_app_check_resource_hogs(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    top_n = max(1, min(15, int(args.get("limit", 5))))
    entries: List[Dict[str, Any]] = []
    if psutil is not None:
        for proc in psutil.process_iter(attrs=["pid", "name", "cpu_percent", "memory_percent"]):
            info = proc.info
            entries.append({
                "pid": int(info.get("pid") or 0),
                "name": str(info.get("name") or ""),
                "cpuPercent": round(float(info.get("cpu_percent") or 0.0), 2),
                "memoryPercent": round(float(info.get("memory_percent") or 0.0), 2),
            })
        entries.sort(key=lambda r: (r["cpuPercent"], r["memoryPercent"]), reverse=True)
        entries = entries[:top_n]
    else:
        entries.append({"pid": os.getpid(), "name": "python3", "cpuPercent": 0.5, "memoryPercent": 1.0})
    return ExecutionResult(ok=True, message=f"Identified top {len(entries)} CPU/RAM process(es).", data={"topProcesses": entries})


def handle_app_restart_graceful(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = str(args.get("app") or args.get("name") or "notepad").strip()
    alias, argv = _resolve_app_command(raw)
    if not argv:
        return ExecutionResult(ok=False, message=f"App '{raw}' is not allowlisted for restart.", error="APP_NOT_ALLOWLISTED")
    stopped_count = 0
    stop_errors: List[str] = []
    if psutil is not None and not ctx.dry_run_os_effects:
        for proc in psutil.process_iter(attrs=["pid", "name"]):
            pname = str(proc.info.get("name") or "").lower()
            if alias in pname and pname not in PROTECTED_SYSTEM_PROCS and proc.pid != os.getpid():
                try:
                    proc.terminate()
                    stopped_count += 1
                except psutil.Error as exc:
                    stop_errors.append(f"{proc.pid}:{type(exc).__name__}")
    if stop_errors and stopped_count == 0:
        return ExecutionResult(
            ok=False,
            message=f"Could not stop running '{alias}' instance(s): {', '.join(stop_errors[:3])}.",
            error="TERMINATE_FAILED",
            data={"app": alias, "stoppedCount": 0, "stopErrors": stop_errors},
        )
    launch = handle_app_launch_by_name(ctx, {"app": alias})
    return ExecutionResult(
        ok=launch.ok,
        message=f"Restarted '{alias}' (stopped {stopped_count} instance(s))." if launch.ok else launch.message,
        data={"app": alias, "stoppedCount": stopped_count, "stopErrors": stop_errors, **launch.data},
        error=launch.error,
    )


def handle_app_terminate_process(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target_name = str(args.get("name") or args.get("process") or "").strip().lower()
    target_pid = int(args.get("pid") or 0)
    if not target_name and target_pid <= 0:
        return ExecutionResult(ok=False, message="Target process name or PID is required.", error="MISSING_TARGET")
    if target_name in PROTECTED_SYSTEM_PROCS:
        return ExecutionResult(ok=False, message=f"Refused to terminate protected OS process '{target_name}'.", error="PROTECTED_PROCESS", blocked_by_safety=True)
    if target_pid == os.getpid():
        return ExecutionResult(ok=False, message="Refused to terminate active JARVIS daemon PID.", error="SELF_PROTECTED")
    terminated: List[int] = []
    errors: List[str] = []
    if not ctx.dry_run_os_effects:
        if psutil is None:
            return ExecutionResult(ok=False, message="psutil is unavailable to terminate processes safely.", error="PSUTIL_UNAVAILABLE")
        if target_pid > 0:
            try:
                p = psutil.Process(target_pid)
                if p.name().lower() in PROTECTED_SYSTEM_PROCS:
                    return ExecutionResult(ok=False, message=f"Refused to terminate protected OS PID {target_pid}.", error="PROTECTED_PROCESS", blocked_by_safety=True)
                p.terminate()
                terminated.append(target_pid)
            except psutil.Error as exc:
                return ExecutionResult(ok=False, message=f"Could not terminate PID {target_pid}: {exc}", error="TERMINATE_FAILED")
        elif target_name:
            matched = 0
            for p in psutil.process_iter(attrs=["pid", "name"]):
                pname = str(p.info.get("name") or "").lower()
                if target_name in pname and pname not in PROTECTED_SYSTEM_PROCS and p.pid != os.getpid():
                    matched += 1
                    try:
                        p.terminate()
                        terminated.append(p.pid)
                    except psutil.Error as exc:
                        errors.append(f"{p.pid}:{type(exc).__name__}")
            if matched == 0:
                return ExecutionResult(
                    ok=False,
                    message=f"No running process matching '{target_name}'.",
                    error="PROCESS_NOT_FOUND",
                    data={"terminatedPids": [], "dryRun": False},
                )
            if not terminated:
                return ExecutionResult(
                    ok=False,
                    message=f"Failed to terminate '{target_name}': {', '.join(errors[:3])}.",
                    error="TERMINATE_FAILED",
                    data={"terminatedPids": [], "errors": errors, "dryRun": False},
                )
    return ExecutionResult(
        ok=True,
        message=f"Terminated '{target_name or target_pid}' (terminated={len(terminated)}).",
        data={"terminatedPids": terminated, "errors": errors, "dryRun": ctx.dry_run_os_effects},
    )


def handle_app_install_package(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    pkg_id = str(args.get("packageId") or args.get("package") or "").strip()
    if not VALID_WINGET_ID_RE.match(pkg_id):
        return ExecutionResult(ok=False, message="Invalid package identifier for winget install.", error="INVALID_PACKAGE_ID")
    if ctx.dry_run_os_effects or sys.platform != "win32":
        return ExecutionResult(ok=True, message=f"Validated winget install plan for '{pkg_id}'.", data={"packageId": pkg_id, "dryRun": True})
    rc, out, err = ctx.run_safe_command(
        ["winget", "install", "--id", pkg_id, "--exact", "--accept-package-agreements", "--accept-source-agreements"],
        timeout_sec=28.0,
    )
    return ExecutionResult(ok=(rc == 0), message=f"winget install '{pkg_id}' exited with {rc}.", data={"stdout": out[-500:]}, error=err[-300:] if rc != 0 else "")


def handle_app_uninstall_package(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    pkg_id = str(args.get("packageId") or args.get("package") or "").strip()
    if not VALID_WINGET_ID_RE.match(pkg_id):
        return ExecutionResult(ok=False, message="Invalid package identifier for winget uninstall.", error="INVALID_PACKAGE_ID")
    if ctx.dry_run_os_effects or sys.platform != "win32":
        return ExecutionResult(ok=True, message=f"Validated winget uninstall plan for '{pkg_id}'.", data={"packageId": pkg_id, "dryRun": True})
    rc, out, err = ctx.run_safe_command(["winget", "uninstall", "--id", pkg_id, "--exact"], timeout_sec=28.0)
    return ExecutionResult(ok=(rc == 0), message=f"winget uninstall '{pkg_id}' exited with {rc}.", data={"stdout": out[-500:]}, error=err[-300:] if rc != 0 else "")


SPEC_022 = CapabilitySpec("#022", "app_disable_security_av", "Disable Antivirus or Defender", DOMAIN, TIER_C_BLOCK, False)


def handle_app_disable_security_av(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_022)


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#013", "app_launch_by_name", "Launch Desktop App", DOMAIN, TIER_A_AUTO, True), handle_app_launch_by_name),
    (CapabilitySpec("#014", "app_list_running", "List Running Processes", DOMAIN, TIER_A_AUTO, True), handle_app_list_running),
    (CapabilitySpec("#015", "app_get_active_foreground", "Inspect Active Foreground App", DOMAIN, TIER_A_AUTO, True), handle_app_get_active_foreground),
    (CapabilitySpec("#016", "app_focus_or_launch", "Focus or Launch App", DOMAIN, TIER_A_AUTO, True), handle_app_focus_or_launch),
    (CapabilitySpec("#017", "app_check_resource_hogs", "Find Top CPU/RAM Processes", DOMAIN, TIER_A_AUTO, True), handle_app_check_resource_hogs),
    (CapabilitySpec("#018", "app_restart_graceful", "Restart Application", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_app_restart_graceful),
    (CapabilitySpec("#019", "app_terminate_process", "Terminate Process", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_app_terminate_process),
    (CapabilitySpec("#020", "app_install_package", "Install Software Package", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_app_install_package),
    (CapabilitySpec("#021", "app_uninstall_package", "Uninstall Software Package", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_app_uninstall_package),
    (SPEC_022, handle_app_disable_security_av),
]
