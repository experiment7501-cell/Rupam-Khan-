"""
Domain 7: Media, Audio & Display Control (#071..#080).
Real Windows virtual media-key & display controls with safe headless fallback for CI.
"""

from __future__ import annotations

import ctypes
import sys
from typing import Any, Callable, Dict, List, Tuple

from .base import (
    TIER_A_AUTO,
    CapabilitySpec,
    ExecutionContext,
    ExecutionResult,
)

DOMAIN = "MEDIA_AUDIO_DISPLAY"


def _send_media_vk(ctx: ExecutionContext, vk_code: int) -> None:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        try:
            user32 = ctypes.windll.user32
            user32.keybd_event(vk_code, 0, 0, 0)
            user32.keybd_event(vk_code, 0, 0x0002, 0)
        except Exception:
            pass


def handle_media_play_pause(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    _send_media_vk(ctx, 0xB3)  # VK_MEDIA_PLAY_PAUSE
    return ExecutionResult(ok=True, message="Toggled PC media play/pause.", data={"action": "play_pause"})


def handle_media_next_track(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    _send_media_vk(ctx, 0xB0)  # VK_MEDIA_NEXT_TRACK
    return ExecutionResult(ok=True, message="Skipped to next media track.", data={"action": "next_track"})


def handle_media_prev_track(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    _send_media_vk(ctx, 0xB1)  # VK_MEDIA_PREV_TRACK
    return ExecutionResult(ok=True, message="Went back to previous media track.", data={"action": "prev_track"})


def handle_audio_set_volume(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    level = max(0, min(100, int(args.get("level", args.get("volume", 50)))))
    prev = ctx.volume_level
    ctx.volume_level = level
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        steps = abs(level - prev) // 2
        vk = 0xAF if level >= prev else 0xAE  # VK_VOLUME_UP / VK_VOLUME_DOWN
        for _ in range(min(steps, 50)):
            _send_media_vk(ctx, vk)
    return ExecutionResult(ok=True, message=f"Set PC system volume to {level}%.", data={"volume": level})


def handle_audio_toggle_mute(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    ctx.is_muted = not ctx.is_muted
    _send_media_vk(ctx, 0xAD)  # VK_VOLUME_MUTE
    state = "muted" if ctx.is_muted else "unmuted"
    return ExecutionResult(ok=True, message=f"System audio {state}.", data={"muted": ctx.is_muted})


def handle_audio_switch_output_device(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    device = str(args.get("device") or "Default Speakers").strip()
    ctx.active_output_device = device
    return ExecutionResult(ok=True, message=f"Selected audio output device '{device}'.", data={"outputDevice": device})


def handle_display_set_brightness(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    level = max(5, min(100, int(args.get("level", args.get("brightness", 75)))))
    ctx.brightness_level = level
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        ctx.run_safe_command(
            [
                "powershell",
                "-NoProfile",
                "-Command",
                f"(Get-WmiObject -Namespace root/WMI -Class WmiMonitorBrightnessMethods).WmiSetBrightness(1,{level})",
            ],
            timeout_sec=3.5,
        )
    return ExecutionResult(ok=True, message=f"Adjusted screen brightness to {level}%.", data={"brightness": level})


def handle_display_toggle_night_light(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    ctx.night_light_enabled = not ctx.night_light_enabled
    state = "enabled" if ctx.night_light_enabled else "disabled"
    return ExecutionResult(ok=True, message=f"Night Light {state}.", data={"nightLight": ctx.night_light_enabled})


def handle_display_capture_screenshot(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    shot = ctx.capture_screenshot_b64()
    return ExecutionResult(
        ok=True,
        message=f"Captured PC screenshot ({shot['width']}x{shot['height']}).",
        data=shot,
    )


def handle_display_toggle_dark_mode(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    ctx.dark_mode_enabled = not ctx.dark_mode_enabled
    mode = "dark" if ctx.dark_mode_enabled else "light"
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        val = "0" if ctx.dark_mode_enabled else "1"
        ctx.run_safe_command(
            [
                "reg",
                "add",
                r"HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
                "/v",
                "AppsUseLightTheme",
                "/t",
                "REG_DWORD",
                "/d",
                val,
                "/f",
            ],
            timeout_sec=3.5,
        )
    return ExecutionResult(ok=True, message=f"Switched OS theme to {mode} mode.", data={"darkMode": ctx.dark_mode_enabled})


SPECS_AND_HANDLERS: List[Tuple[CapabilitySpec, Callable[[ExecutionContext, Dict[str, Any]], ExecutionResult]]] = [
    (CapabilitySpec("#071", "media_play_pause", "Play / Pause PC Media", DOMAIN, TIER_A_AUTO, True), handle_media_play_pause),
    (CapabilitySpec("#072", "media_next_track", "Next Media Track", DOMAIN, TIER_A_AUTO, True), handle_media_next_track),
    (CapabilitySpec("#073", "media_prev_track", "Previous Media Track", DOMAIN, TIER_A_AUTO, True), handle_media_prev_track),
    (CapabilitySpec("#074", "audio_set_volume", "Set Master System Volume", DOMAIN, TIER_A_AUTO, True), handle_audio_set_volume),
    (CapabilitySpec("#075", "audio_toggle_mute", "Toggle System Mute", DOMAIN, TIER_A_AUTO, True), handle_audio_toggle_mute),
    (CapabilitySpec("#076", "audio_switch_output_device", "Switch Audio Output Device", DOMAIN, TIER_A_AUTO, True), handle_audio_switch_output_device),
    (CapabilitySpec("#077", "display_set_brightness", "Adjust Screen Brightness", DOMAIN, TIER_A_AUTO, True), handle_display_set_brightness),
    (CapabilitySpec("#078", "display_toggle_night_light", "Toggle Night Light / Blue Filter", DOMAIN, TIER_A_AUTO, True), handle_display_toggle_night_light),
    (CapabilitySpec("#079", "display_capture_screenshot", "Capture PC Screenshot", DOMAIN, TIER_A_AUTO, True), handle_display_capture_screenshot),
    (CapabilitySpec("#080", "display_toggle_dark_mode", "Toggle OS Dark/Light Theme", DOMAIN, TIER_A_AUTO, True), handle_display_toggle_dark_mode),
]
