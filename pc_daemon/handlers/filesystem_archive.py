"""
Domain 3: Filesystem & Archive Operations (#023..#036).
Real workspace-confined pathlib & zipfile operations with traversal prevention,
prompt-injection redaction on reads, reversible recycle moves, and immutable Tier-C blocks (#035, #036).
"""

from __future__ import annotations

import fnmatch
import shutil
import time
import zipfile
from pathlib import Path
from typing import Any, Callable, Dict, List, Tuple

from bridge_security import validate_zip_member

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

DOMAIN = "FILESYSTEM_ARCHIVE"

CATEGORY_EXT_MAP = {
    "Documents": {".pdf", ".doc", ".docx", ".txt", ".md", ".rtf", ".xlsx", ".csv", ".pptx"},
    "Images": {".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".svg"},
    "Archives": {".zip", ".tar", ".gz", ".7z", ".rar"},
    "AudioVideo": {".mp3", ".wav", ".flac", ".mp4", ".mkv", ".mov", ".webm"},
    "Code": {".py", ".kt", ".java", ".ts", ".js", ".json", ".xml", ".yml", ".yaml"},
}


def handle_fs_list_directory(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    if not target.is_dir():
        return ExecutionResult(ok=False, message=f"Not a directory: {target.name}", error="NOT_A_DIRECTORY")
    entries = []
    for child in sorted(target.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower()))[:100]:
        entries.append({
            "name": child.name,
            "isDir": child.is_dir(),
            "sizeBytes": 0 if child.is_dir() else child.stat().st_size,
        })
    return ExecutionResult(ok=True, message=f"Listed {len(entries)} item(s) in '{target.name}'.", data={"path": str(target), "entries": entries})


def handle_fs_search_files(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    root = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    pattern = str(args.get("pattern") or args.get("query") or "*").strip() or "*"
    if "*" not in pattern and "?" not in pattern:
        pattern = f"*{pattern}*"
    matches: List[str] = []
    for item in root.rglob("*"):
        if fnmatch.fnmatch(item.name.lower(), pattern.lower()):
            matches.append(str(item.relative_to(ctx.workspace_root)))
            if len(matches) >= 50:
                break
    return ExecutionResult(ok=True, message=f"Found {len(matches)} file(s) matching '{pattern}'.", data={"matches": matches})


def handle_fs_read_text_preview(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    if not target.is_file():
        return ExecutionResult(ok=False, message=f"Not a file: {target.name}", error="NOT_A_FILE")
    max_chars = max(64, min(8192, int(args.get("maxChars", 2048))))
    raw = target.read_text(encoding="utf-8", errors="replace")[:max_chars]
    cleaned, flagged = sanitize_untrusted_text(raw)
    return ExecutionResult(
        ok=True,
        message=f"Read preview of '{target.name}' ({len(cleaned)} chars).",
        data={"path": str(target), "preview": cleaned, "injectionFiltered": flagged},
    )


def handle_fs_get_file_metadata(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    st = target.stat()
    return ExecutionResult(
        ok=True,
        message=f"Inspected metadata for '{target.name}' ({st.st_size} bytes).",
        data={
            "name": target.name,
            "isDir": target.is_dir(),
            "sizeBytes": int(st.st_size),
            "modifiedEpochSec": int(st.st_mtime),
            "extension": target.suffix.lower(),
        },
    )


def handle_fs_create_directory(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = str(args.get("path") or args.get("name") or "jarvis_folder").strip()
    target = ctx.resolve_safe_path(raw)
    target.mkdir(parents=True, exist_ok=True)
    return ExecutionResult(ok=True, message=f"Created directory '{target.name}'.", data={"path": str(target)})


def handle_fs_write_new_file(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    raw = str(args.get("path") or args.get("name") or "jarvis_note.txt").strip()
    content = str(args.get("content") or args.get("text") or "")
    target = ctx.resolve_safe_path(raw)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(content, encoding="utf-8")
    return ExecutionResult(ok=True, message=f"Wrote {len(content)} chars to '{target.name}'.", data={"path": str(target), "bytes": len(content.encode("utf-8"))})


def handle_fs_copy_file(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    src = ctx.resolve_safe_path(str(args.get("source") or args.get("src") or ""), must_exist=True)
    dst = ctx.resolve_safe_path(str(args.get("destination") or args.get("dst") or f"{src.stem}_copy{src.suffix}"))
    dst.parent.mkdir(parents=True, exist_ok=True)
    if src.is_dir():
        shutil.copytree(src, dst, dirs_exist_ok=True)
    else:
        shutil.copy2(src, dst)
    return ExecutionResult(ok=True, message=f"Copied '{src.name}' to '{dst.name}'.", data={"source": str(src), "destination": str(dst)})


def handle_fs_move_rename(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    src = ctx.resolve_safe_path(str(args.get("source") or args.get("src") or ""), must_exist=True)
    dst = ctx.resolve_safe_path(str(args.get("destination") or args.get("dst") or ""))
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.move(str(src), str(dst))
    return ExecutionResult(ok=True, message=f"Moved '{src.name}' to '{dst.name}'.", data={"source": str(src), "destination": str(dst)})


def handle_fs_zip_archive(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    src = ctx.resolve_safe_path(str(args.get("source") or args.get("path") or ""), must_exist=True)
    dst = ctx.resolve_safe_path(str(args.get("destination") or args.get("archive") or f"{src.name}.zip"))
    dst.parent.mkdir(parents=True, exist_ok=True)
    count = 0
    with zipfile.ZipFile(dst, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        if src.is_dir():
            for child in src.rglob("*"):
                if child.is_file():
                    zf.write(child, arcname=str(child.relative_to(src)))
                    count += 1
        else:
            zf.write(src, arcname=src.name)
            count = 1
    return ExecutionResult(ok=True, message=f"Compressed {count} file(s) into '{dst.name}'.", data={"archive": str(dst), "fileCount": count})


def handle_fs_unzip_archive(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    archive = ctx.resolve_safe_path(str(args.get("archive") or args.get("source") or ""), must_exist=True)
    dst_dir = ctx.resolve_safe_path(str(args.get("destination") or f"{archive.stem}_extracted"))
    dst_dir.mkdir(parents=True, exist_ok=True)
    extracted = 0
    with zipfile.ZipFile(archive, "r") as zf:
        for member in zf.infolist():
            validate_zip_member(member, dst_dir)  # CVE-2026-3087 + symlink/ADS/reserved-name protection
        for member in zf.infolist():
            zf.extract(member, dst_dir)
            extracted += 1
    return ExecutionResult(ok=True, message=f"Extracted {extracted} entry(ies) from '{archive.name}'.", data={"destination": str(dst_dir), "extractedCount": extracted})


def handle_fs_organize_downloads(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    folder = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    moved = 0
    for item in list(folder.iterdir()):
        if not item.is_file() or item.name.startswith("."):
            continue
        ext = item.suffix.lower()
        bucket = "Other"
        for cat, exts in CATEGORY_EXT_MAP.items():
            if ext in exts:
                bucket = cat
                break
        target_dir = folder / bucket
        target_dir.mkdir(exist_ok=True)
        shutil.move(str(item), str(target_dir / item.name))
        moved += 1
    return ExecutionResult(ok=True, message=f"Organized {moved} file(s) by file type inside '{folder.name}'.", data={"movedCount": moved})


def handle_fs_delete_to_recycle(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    target = ctx.resolve_safe_path(str(args.get("path") or ""), must_exist=True)
    ctx.recycle_bin_dir.mkdir(parents=True, exist_ok=True)
    stamped_name = f"{int(time.time())}_{target.name}"
    recycled_path = ctx.recycle_bin_dir / stamped_name
    shutil.move(str(target), str(recycled_path))
    return ExecutionResult(ok=True, message=f"Moved '{target.name}' to reversible Recycle Bin.", data={"recycledPath": str(recycled_path), "reversible": True})


SPEC_035 = CapabilitySpec("#035", "fs_permanent_wipe_file", "Permanently Shred File", DOMAIN, TIER_C_BLOCK, False)
SPEC_036 = CapabilitySpec("#036", "fs_format_disk_partition", "Format Disk or Partition", DOMAIN, TIER_C_BLOCK, False)


def handle_fs_permanent_wipe_file(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_035)


def handle_fs_format_disk_partition(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    return block_tier_c(SPEC_036)


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#023", "fs_list_directory", "List Directory Contents", DOMAIN, TIER_A_AUTO, True), handle_fs_list_directory),
    (CapabilitySpec("#024", "fs_search_files", "Search Files by Name/Glob", DOMAIN, TIER_A_AUTO, True), handle_fs_search_files),
    (CapabilitySpec("#025", "fs_read_text_preview", "Read Safe Text File Preview", DOMAIN, TIER_A_AUTO, True), handle_fs_read_text_preview),
    (CapabilitySpec("#026", "fs_get_file_metadata", "Inspect File Size & Timestamps", DOMAIN, TIER_A_AUTO, True), handle_fs_get_file_metadata),
    (CapabilitySpec("#027", "fs_create_directory", "Create Folder", DOMAIN, TIER_A_AUTO, True), handle_fs_create_directory),
    (CapabilitySpec("#028", "fs_write_new_file", "Create Text/Markdown File", DOMAIN, TIER_A_AUTO, True), handle_fs_write_new_file),
    (CapabilitySpec("#029", "fs_copy_file", "Copy File or Folder", DOMAIN, TIER_A_AUTO, True), handle_fs_copy_file),
    (CapabilitySpec("#030", "fs_move_rename", "Move or Rename File", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_fs_move_rename),
    (CapabilitySpec("#031", "fs_zip_archive", "Compress Files to ZIP", DOMAIN, TIER_A_AUTO, True), handle_fs_zip_archive),
    (CapabilitySpec("#032", "fs_unzip_archive", "Extract ZIP Archive", DOMAIN, TIER_A_AUTO, True), handle_fs_unzip_archive),
    (CapabilitySpec("#033", "fs_organize_downloads", "Sort Downloads by File Type", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_fs_organize_downloads),
    (CapabilitySpec("#034", "fs_delete_to_recycle", "Move File to Recycle Bin", DOMAIN, TIER_B_VOICE_CONFIRM, True), handle_fs_delete_to_recycle),
    (SPEC_035, handle_fs_permanent_wipe_file),
    (SPEC_036, handle_fs_format_disk_partition),
]
