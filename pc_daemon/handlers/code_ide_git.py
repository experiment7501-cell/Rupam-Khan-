"""
Domain 5: Code, IDE & Git Developer Workflows (#049..#060).
All Git, test, build, and lint commands strictly enforce `shell=False` and workspace confinement.
Capability #060 (dump SSH private keys / .env secrets) is permanently blocked under Tier-C.
"""

from __future__ import annotations

import shutil
import sys
from pathlib import Path
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    TIER_B_VOICE_CONFIRM,
    TIER_C_BLOCK,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
    block_tier_c,
    sanitize_untrusted_text,
)

DOMAIN = "CODE_IDE_GIT"


def _repo_dir(ctx: ExecutionContext, args: Dict[str, Any]) -> Path:
    return ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)


def handle_dev_open_vscode_workspace(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    folder = _repo_dir(ctx, args)
    if ctx.dry_run_os_effects:
        return ExecutionResult(ok=True, message=f"Validated VS Code open for '{folder.name}'.", data={"path": str(folder), "dryRun": True})
    code_bin = shutil.which("code.cmd" if sys.platform == "win32" else "code")
    if not code_bin:
        return ExecutionResult(ok=False, message="VS Code CLI ('code') not found in PATH.", error="VSCODE_NOT_FOUND")
    rc, out, err = ctx.run_safe_command([code_bin, str(folder)], cwd=folder, timeout_sec=7.0)
    return ExecutionResult(ok=(rc == 0), message=f"Opened '{folder.name}' in VS Code.", data={"path": str(folder), "stdout": out[-300:]}, error=err[-300:] if rc != 0 else "")


def handle_dev_git_status(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    rc, out, err = ctx.run_safe_command(["git", "status", "--short", "--branch"], cwd=repo, timeout_sec=5.5)
    clean_out, _ = sanitize_untrusted_text(out)
    return ExecutionResult(ok=(rc == 0), message=clean_out.strip() or "Working tree clean.", data={"stdout": clean_out}, error=err.strip() if rc != 0 else "")


def handle_dev_git_diff_summary(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    rc, out, err = ctx.run_safe_command(["git", "diff", "--stat"], cwd=repo, timeout_sec=5.5)
    clean_out, _ = sanitize_untrusted_text(out)
    return ExecutionResult(ok=(rc == 0), message=clean_out.strip() or "No unstaged diff changes.", data={"stdout": clean_out}, error=err.strip() if rc != 0 else "")


def handle_dev_git_log_recent(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    count = max(1, min(20, int(args.get("limit", 5))))
    rc, out, err = ctx.run_safe_command(["git", "log", f"-n{count}", "--oneline"], cwd=repo, timeout_sec=5.5)
    clean_out, _ = sanitize_untrusted_text(out)
    return ExecutionResult(ok=(rc == 0), message=clean_out.strip() or "No commits found.", data={"commits": clean_out.splitlines()}, error=err.strip() if rc != 0 else "")


def handle_dev_git_pull_ff(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    if ctx.dry_run_os_effects:
        return ExecutionResult(ok=True, message="Validated fast-forward git pull plan.", data={"repo": str(repo), "dryRun": True})
    rc, out, err = ctx.run_safe_command(["git", "pull", "--ff-only"], cwd=repo, timeout_sec=14.0)
    return ExecutionResult(ok=(rc == 0), message=(out.strip() or "Git pull completed."), data={"stdout": out[-500:]}, error=err.strip() if rc != 0 else "")


def handle_dev_git_commit(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    commit_msg = str(args.get("message") or "chore: JARVIS automated commit").strip()[:140]
    rc_add, _, err_add = ctx.run_safe_command(["git", "add", "-A"], cwd=repo, timeout_sec=6.0)
    if rc_add != 0:
        return ExecutionResult(ok=False, message="git add failed.", error=err_add.strip())
    rc, out, err = ctx.run_safe_command(["git", "commit", "-m", commit_msg], cwd=repo, timeout_sec=8.0)
    return ExecutionResult(ok=(rc == 0), message=(out.strip() or f"Committed: {commit_msg}"), data={"stdout": out[-500:]}, error=err.strip() if rc != 0 else "")


def handle_dev_git_push(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    if ctx.dry_run_os_effects:
        return ExecutionResult(ok=True, message="Validated Tier-B confirmed git push.", data={"repo": str(repo), "dryRun": True})
    rc, out, err = ctx.run_safe_command(["git", "push"], cwd=repo, timeout_sec=14.0)
    return ExecutionResult(ok=(rc == 0), message=(out.strip() or "Git push completed."), data={"stdout": out[-500:]}, error=err.strip() if rc != 0 else "")


def handle_dev_run_unit_tests(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    runner = str(args.get("runner") or "unittest").strip().lower()
    if runner == "pytest" and shutil.which("pytest"):
        argv = ["pytest", "-q"]
    elif runner == "npm" and shutil.which("npm"):
        argv = ["npm", "test"]
    else:
        argv = [sys.executable, "-m", "unittest", "discover", "-s", "."]
    if ctx.dry_run_os_effects:
        return ExecutionResult(ok=True, message=f"Validated safe test command: {' '.join(argv)}", data={"argv": argv, "dryRun": True})
    rc, out, err = ctx.run_safe_command(argv, cwd=repo, timeout_sec=40.0)
    return ExecutionResult(ok=(rc == 0), message=f"Tests exited with code {rc}.", data={"stdout": out[-1000:]}, error=err[-500:] if rc != 0 else "")


def handle_dev_run_build(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    tool = str(args.get("tool") or "python").strip().lower()
    if tool == "npm" and shutil.which("npm"):
        argv = ["npm", "run", "build"]
    else:
        argv = [sys.executable, "-m", "compileall", "-q", "."]
    if ctx.dry_run_os_effects:
        return ExecutionResult(ok=True, message=f"Validated safe build command: {' '.join(argv)}", data={"argv": argv, "dryRun": True})
    rc, out, err = ctx.run_safe_command(argv, cwd=repo, timeout_sec=40.0)
    return ExecutionResult(ok=(rc == 0), message=f"Build exited with code {rc}.", data={"stdout": out[-1000:]}, error=err[-500:] if rc != 0 else "")


def handle_dev_format_lint_code(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    repo = _repo_dir(ctx, args)
    if shutil.which("ruff"):
        argv = ["ruff", "check", "."]
    else:
        argv = [sys.executable, "-m", "compileall", "-q", "."]
    if ctx.dry_run_os_effects:
        return ExecutionResult(ok=True, message=f"Validated lint command: {' '.join(argv)}", data={"argv": argv, "dryRun": True})
    rc, out, err = ctx.run_safe_command(argv, cwd=repo, timeout_sec=18.0)
    return ExecutionResult(ok=(rc == 0), message=f"Lint/format check exited with code {rc}.", data={"stdout": out[-800:]}, error=err[-400:] if rc != 0 else "")


def handle_dev_tail_log_file(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    lines_count = max(1, min(100, int(args.get("lines", 30))))
    lines = target.read_text(encoding="utf-8", errors="replace").splitlines()[-lines_count:]
    joined, flagged = sanitize_untrusted_text("\n".join(lines))
    return ExecutionResult(
        ok=True,
        message=f"Read last {len(lines)} line(s) of '{target.name}'.",
        data={"path": str(target), "tail": joined, "injectionFiltered": flagged},
    )


SPEC_060 = CapabilitySpec("#060", "dev_extract_ssh_env_secrets", "Dump SSH Private Keys or .env Secrets", DOMAIN, TIER_C_BLOCK, False)


def handle_dev_extract_ssh_env_secrets(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_060)


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#049", "dev_open_vscode_workspace", "Open Folder in VS Code", DOMAIN, TIER_A_AUTO, True), handle_dev_open_vscode_workspace),
    (CapabilitySpec("#050", "dev_git_status", "Run Git Status", DOMAIN, TIER_A_AUTO, True), handle_dev_git_status),
    (CapabilitySpec("#051", "dev_git_diff_summary", "Inspect Git Diff Summary", DOMAIN, TIER_A_AUTO, True), handle_dev_git_diff_summary),
    (CapabilitySpec("#052", "dev_git_log_recent", "Show Recent Git Commits", DOMAIN, TIER_A_AUTO, True), handle_dev_git_log_recent),
    (CapabilitySpec("#053", "dev_git_pull_ff", "Git Pull (Fast-Forward)", DOMAIN, TIER_A_AUTO, True), handle_dev_git_pull_ff),
    (CapabilitySpec("#054", "dev_git_commit", "Stage & Commit Git Changes", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_dev_git_commit),
    (CapabilitySpec("#055", "dev_git_push", "Push Commits to Remote", DOMAIN, TIER_B_VOICE_CONFIRM, False), handle_dev_git_push),
    (CapabilitySpec("#056", "dev_run_unit_tests", "Run Project Test Suite", DOMAIN, TIER_A_AUTO, True), handle_dev_run_unit_tests),
    (CapabilitySpec("#057", "dev_run_build", "Run Project Build", DOMAIN, TIER_A_AUTO, True), handle_dev_run_build),
    (CapabilitySpec("#058", "dev_format_lint_code", "Run Formatter / Linter", DOMAIN, TIER_A_AUTO, True), handle_dev_format_lint_code),
    (CapabilitySpec("#059", "dev_tail_log_file", "Tail Application Log File", DOMAIN, TIER_A_AUTO, True), handle_dev_tail_log_file),
    (SPEC_060, handle_dev_extract_ssh_env_secrets),
]
