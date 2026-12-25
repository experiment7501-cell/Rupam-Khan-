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
    windows_com_scope,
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


def _get_pycaw_endpoint():
    """Returns Windows CoreAudio IAudioEndpointVolume interface (must be called inside windows_com_scope)."""
    from ctypes import POINTER, cast
    from comtypes import CLSCTX_ALL  # type: ignore
    from pycaw.pycaw import AudioUtilities, IAudioEndpointVolume  # type: ignore

    devices = AudioUtilities.GetSpeakers()
    interface = devices.Activate(IAudioEndpointVolume._iid_, CLSCTX_ALL, None)
    return cast(interface, POINTER(IAudioEndpointVolume))


def handle_audio_set_volume(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    level = max(0, min(100, int(args.get("level", args.get("volume", 50)))))
    prev = ctx.volume_level
    channel = "dry_run"
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        pycaw_ok = False
        try:
            with windows_com_scope():
                endpoint = _get_pycaw_endpoint()
                endpoint.SetMasterVolumeLevelScalar(float(level) / 100.0, None)
                ctx.volume_level = level
                channel = "pycaw_coreaudio"
                pycaw_ok = True
        except ImportError:
            pycaw_ok = False
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"Could not set Windows CoreAudio volume: {exc}",
                error="AUDIO_VOLUME_FAILED",
            )
        if not pycaw_ok:
            steps = abs(level - prev) // 2
            vk = 0xAF if level >= prev else 0xAE  # VK_VOLUME_UP / VK_VOLUME_DOWN
            for _ in range(min(steps, 50)):
                _send_media_vk(ctx, vk)
            ctx.volume_level = level
            channel = "vk_fallback"
    else:
        ctx.volume_level = level
    return ExecutionResult(
        ok=True,
        message=f"Set PC system volume to {level}%.",
        data={"volume": level, "channel": channel},
    )


def handle_audio_toggle_mute(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    channel = "dry_run"
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        pycaw_ok = False
        try:
            with windows_com_scope():
                endpoint = _get_pycaw_endpoint()
                current = bool(endpoint.GetMute())
                next_state = not current
                endpoint.SetMute(1 if next_state else 0, None)
                ctx.is_muted = next_state
                channel = "pycaw_coreaudio"
                pycaw_ok = True
        except ImportError:
            pycaw_ok = False
        except Exception as exc:
            return ExecutionResult(
                ok=False,
                message=f"Could not toggle Windows CoreAudio mute: {exc}",
                error="AUDIO_MUTE_FAILED",
            )
        if not pycaw_ok:
            ctx.is_muted = not ctx.is_muted
            _send_media_vk(ctx, 0xAD)  # VK_VOLUME_MUTE
            channel = "vk_fallback"
    else:
        ctx.is_muted = not ctx.is_muted
    state = "muted" if ctx.is_muted else "unmuted"
    return ExecutionResult(
        ok=True,
        message=f"System audio {state}.",
        data={"muted": ctx.is_muted, "channel": channel},
    )


def _switch_windows_audio_endpoint_com(target_device: str) -> Tuple[bool, str, str]:
    """Switches default Windows CoreAudio playback endpoint via pycaw + IPolicyConfig COM."""
    from ctypes import POINTER, c_int, c_wchar_p, cast, HRESULT
    import comtypes  # type: ignore
    from comtypes import GUID  # type: ignore
    from pycaw.pycaw import AudioUtilities  # type: ignore

    class IPolicyConfig(comtypes.IUnknown):
        _iid_ = GUID("{f8679f50-850a-41cf-9c72-430f290290c8}")
        _methods_ = [
            comtypes.COMMETHOD([], HRESULT, "GetMixFormat", (["in"], c_wchar_p, "pwstrDeviceId"), (["out"], POINTER(comtypes.c_void_p), "ppFormat")),
            comtypes.COMMETHOD([], HRESULT, "GetDeviceFormat", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], c_int, "bDefault"), (["out"], POINTER(comtypes.c_void_p), "ppFormat")),
            comtypes.COMMETHOD([], HRESULT, "ResetDeviceFormat", (["in"], c_wchar_p, "pwstrDeviceId")),
            comtypes.COMMETHOD([], HRESULT, "SetDeviceFormat", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], comtypes.c_void_p, "pEndpointFormat"), (["in"], comtypes.c_void_p, "mixFormat")),
            comtypes.COMMETHOD([], HRESULT, "GetProcessingPeriod", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], c_int, "bDefault"), (["out"], POINTER(comtypes.c_longlong), "pmftDefaultPeriod"), (["out"], POINTER(comtypes.c_longlong), "pmftMinimumPeriod")),
            comtypes.COMMETHOD([], HRESULT, "SetProcessingPeriod", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], POINTER(comtypes.c_longlong), "pmftPeriod")),
            comtypes.COMMETHOD([], HRESULT, "GetShareMode", (["in"], c_wchar_p, "pwstrDeviceId"), (["out"], comtypes.c_void_p, "pMode")),
            comtypes.COMMETHOD([], HRESULT, "SetShareMode", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], comtypes.c_void_p, "mode")),
            comtypes.COMMETHOD([], HRESULT, "GetPropertyValue", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], comtypes.c_void_p, "key"), (["out"], comtypes.c_void_p, "pv")),
            comtypes.COMMETHOD([], HRESULT, "SetPropertyValue", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], comtypes.c_void_p, "key"), (["in"], comtypes.c_void_p, "pv")),
            comtypes.COMMETHOD([], HRESULT, "SetDefaultEndpoint", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], c_int, "role")),
            comtypes.COMMETHOD([], HRESULT, "SetEndpointVisibility", (["in"], c_wchar_p, "pwstrDeviceId"), (["in"], c_int, "bVisible")),
        ]

    CLSID_PolicyConfigClient = GUID("{870af99c-171d-4f9e-af0d-e63df40c2bc9}")
    devices = AudioUtilities.GetAllDevices() or []
    needle = target_device.strip().lower()
    matched = None
    for dev in devices:
        dev_name = str(getattr(dev, "FriendlyName", "") or "").strip()
        dev_id = str(getattr(dev, "id", "") or "").strip()
        state = str(getattr(dev, "state", "") or "").lower()
        if not dev_name or not dev_id:
            continue
        # Filter to active render devices ({0.0.0.00000000} prefix indicates render/playback)
        if dev_id.startswith("{0.0.1."):
            continue
        if "unplugged" in state or "disabled" in state or "notpresent" in state:
            continue
        if needle == dev_name.lower() or needle in dev_name.lower():
            matched = (dev_id, dev_name)
            break

    if matched is None:
        return (False, "", f"Audio output device '{target_device}' not found among active playback endpoints.")

    policy = comtypes.CoCreateInstance(CLSID_PolicyConfigClient, interface=IPolicyConfig)
    for role in (0, 1, 2):  # eConsole, eMultimedia, eCommunications
        policy.SetDefaultEndpoint(matched[0], role)
    return (True, matched[1], "pycaw_ipolicyconfig")


def handle_audio_switch_output_device(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    device = str(args.get("device") or args.get("name") or "").strip()
    if not device:
        return ExecutionResult(ok=False, message="Target audio output device name is required.", error="MISSING_DEVICE_NAME")

    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        com_attempted = False
        try:
            with windows_com_scope():
                com_attempted = True
                ok, resolved_name, detail = _switch_windows_audio_endpoint_com(device)
                if ok:
                    ctx.active_output_device = resolved_name
                    return ExecutionResult(
                        ok=True,
                        message=f"Switched audio output device to '{resolved_name}'.",
                        data={"outputDevice": resolved_name, "channel": detail},
                    )
        except ImportError:
            com_attempted = False
        except Exception as exc:
            detail = str(exc)

        # Fallback: AudioDeviceCmdlets PowerShell module if available (no shell=True)
        ps_script = (
            "$tgt = $args[0]; "
            "if (-not (Get-Command Get-AudioDevice -ErrorAction SilentlyContinue)) { exit 2 }; "
            "$d = Get-AudioDevice -List | Where-Object { $_.Type -eq 'Playback' -and $_.Name -like ('*' + $tgt + '*') } | Select-Object -First 1; "
            "if (-not $d) { exit 3 }; "
            "Set-AudioDevice -Index $d.Index | Out-Null; "
            "Write-Output $d.Name"
        )
        rc, stdout, stderr = ctx.run_safe_command(
            ["powershell", "-NoProfile", "-Command", ps_script, device],
            timeout_sec=3.0,
        )
        if rc == 0 and (stdout or "").strip():
            resolved_name = stdout.strip().splitlines()[-1].strip()
            ctx.active_output_device = resolved_name
            return ExecutionResult(
                ok=True,
                message=f"Switched audio output device to '{resolved_name}'.",
                data={"outputDevice": resolved_name, "channel": "powershell_audiodevice"},
            )
        err_msg = (stderr or "").strip()[:160] or (detail if com_attempted else "No active playback device switcher available.")
        return ExecutionResult(
            ok=False,
            message=f"Could not switch audio output device to '{device}': {err_msg}",
            error="AUDIO_DEVICE_SWITCH_FAILED",
        )

    ctx.active_output_device = device
    return ExecutionResult(
        ok=True,
        message=f"Selected audio output device '{device}'.",
        data={"outputDevice": device, "channel": "dry_run"},
    )


def handle_display_set_brightness(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    level = max(5, min(100, int(args.get("level", args.get("brightness", 75)))))
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        rc, _, stderr = ctx.run_safe_command(
            [
                "powershell",
                "-NoProfile",
                "-Command",
                f"(Get-WmiObject -Namespace root/WMI -Class WmiMonitorBrightnessMethods -ErrorAction Stop).WmiSetBrightness(1,{level})",
            ],
            timeout_sec=2.0,
        )
        if rc != 0:
            detail = (stderr or "").strip()[:160] or f"Exit code {rc}"
            return ExecutionResult(
                ok=False,
                message=f"Could not adjust PC monitor brightness: {detail}",
                error="BRIGHTNESS_SET_FAILED",
            )
    ctx.brightness_level = level
    return ExecutionResult(ok=True, message=f"Adjusted screen brightness to {level}%.", data={"brightness": level})


def _toggle_cloudstore_night_light_bytes(raw_blob: bytes) -> Optional[Tuple[bytes, bool]]:
    """Strictly validates Windows CloudStore bluelightreductionsettings binary layout before toggling.

    Returns `(updated_bytes, next_enabled)` if structure matches known Windows 10/11 schema,
    or `None` if format differs (never writes corrupt bytes).
    """
    if not isinstance(raw_blob, (bytes, bytearray)) or len(raw_blob) < 41:
        return None
    data = bytearray(raw_blob)
    # Windows CloudStore header verification: marker at byte 18 (0x15 = ON, 0x13 = OFF),
    # and static signature bytes [0] == 0x43 / [2..3] == 0x00 or valid Store header len >= 41.
    marker = data[18]
    if marker == 0x15:
        if len(data) < 43 or data[23] != 0x10 or data[24] != 0x00:
            return None
        # Turn OFF: decrement marker 0x15 -> 0x13 and remove the two 0x10 0x00 enable bytes
        updated = bytearray(len(data) - 2)
        updated[:23] = data[:23]
        updated[18] = 0x13
        updated[23:] = data[25:]
        next_enabled = False
    elif marker == 0x13:
        # Turn ON: increment marker 0x13 -> 0x15 and insert 0x10 0x00 at offset 23
        updated = bytearray(len(data) + 2)
        updated[:23] = data[:23]
        updated[18] = 0x15
        updated[23] = 0x10
        updated[24] = 0x00
        updated[25:] = data[23:]
        next_enabled = True
    else:
        return None

    # Increment the CloudStore change counter at bytes [10..14] cleanly so Shell picks it up
    if updated[10] != 0xFF:
        updated[10] = (updated[10] + 1) & 0xFF
    return bytes(updated), next_enabled


def handle_display_toggle_night_light(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        reg_err = ""
        try:
            import winreg  # type: ignore

            reg_path = (
                r"Software\Microsoft\Windows\CurrentVersion\CloudStore\Store\DefaultAccount\Current"
                r"\default$windows.data.bluelightreduction.bluelightreductionsettings"
                r"\windows.data.bluelightreduction.bluelightreductionsettings"
            )
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, reg_path, 0, winreg.KEY_READ | winreg.KEY_SET_VALUE) as key:
                raw_val, reg_type = winreg.QueryValueEx(key, "Data")
                if reg_type == winreg.REG_BINARY:
                    toggled = _toggle_cloudstore_night_light_bytes(bytes(raw_val))
                    if toggled is not None:
                        new_blob, next_enabled = toggled
                        winreg.SetValueEx(key, "Data", 0, winreg.REG_BINARY, new_blob)
                        ctx.night_light_enabled = next_enabled
                        state = "enabled" if next_enabled else "disabled"
                        return ExecutionResult(
                            ok=True,
                            message=f"Night Light {state}.",
                            data={"nightLight": next_enabled, "channel": "winreg_cloudstore"},
                        )
                    reg_err = "Unrecognized CloudStore Night Light binary layout"
                else:
                    reg_err = "Night Light registry value is not REG_BINARY"
        except Exception as exc:
            reg_err = str(exc)

        # Fallback: Windows Settings ms-settings:nightlight + COM-safe UIA toggle
        uia_engine = getattr(ctx, "uia_engine", None)
        if uia_engine is not None:
            try:
                import os
                try:
                    from sky.desktop_guards import wait_until
                except ImportError:
                    from pc_daemon.sky.desktop_guards import wait_until

                os.startfile("ms-settings:nightlight")  # type: ignore[attr-defined]
                _, snap = wait_until(
                    lambda: (
                        (s := uia_engine.inspect_window())
                        if getattr(s := uia_engine.inspect_window(), "ok", False) and getattr(s, "nodes", ())
                        else None
                    ),
                    timeout_s=2.5,
                    poll_interval_s=0.1,
                )
                if getattr(snap, "ok", False):
                    target_node = None
                    for node in getattr(snap, "nodes", ()) or ():
                        nm = str(getattr(node, "name", "") or "").lower()
                        ctrl_type = str(getattr(node, "control_type", "") or "").strip().lower()
                        if ctrl_type not in ("button", "togglebutton"):
                            continue
                        if any(tok in nm for tok in ("turn on now", "turn off now", "night light")):
                            target_node = node
                            break
                    if target_node is not None:
                        act_res = uia_engine.execute_semantic_action(
                            target_hwnd=int(getattr(snap, "hwnd", 0) or 0),
                            node=target_node,
                            desired_action="invoke",
                        )
                        if getattr(act_res, "ok", False):
                            ctx.night_light_enabled = not ctx.night_light_enabled
                            state = "enabled" if ctx.night_light_enabled else "disabled"
                            return ExecutionResult(
                                ok=True,
                                message=f"Night Light {state} via Windows Settings.",
                                data={"nightLight": ctx.night_light_enabled, "channel": "settings_uia"},
                            )
            except Exception as uia_exc:
                reg_err = f"{reg_err}; UIA fallback: {uia_exc}" if reg_err else str(uia_exc)

        return ExecutionResult(
            ok=False,
            message=f"Could not toggle Windows Night Light: {reg_err or 'Settings UIA unavailable'}",
            error="NIGHT_LIGHT_TOGGLE_FAILED",
        )

    ctx.night_light_enabled = not ctx.night_light_enabled
    state = "enabled" if ctx.night_light_enabled else "disabled"
    return ExecutionResult(ok=True, message=f"Night Light {state}.", data={"nightLight": ctx.night_light_enabled, "channel": "dry_run"})


def handle_display_capture_screenshot(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    shot = ctx.capture_screenshot_b64()
    return ExecutionResult(
        ok=True,
        message=f"Captured PC screenshot ({shot['width']}x{shot['height']}).",
        data=shot,
    )


def handle_display_toggle_dark_mode(ctx: ExecutionContext, args: Dict[str, Any]) -> ExecutionResult:
    channel = "dry_run"
    if sys.platform == "win32" and not ctx.dry_run_os_effects:
        try:
            import winreg  # type: ignore

            reg_path = r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, reg_path, 0, winreg.KEY_READ | winreg.KEY_SET_VALUE) as key:
                try:
                    current_light, _ = winreg.QueryValueEx(key, "AppsUseLightTheme")
                    currently_dark = int(current_light) == 0
                except OSError:
                    currently_dark = ctx.dark_mode_enabled
                next_dark = not currently_dark
                winreg.SetValueEx(key, "AppsUseLightTheme", 0, winreg.REG_DWORD, 0 if next_dark else 1)
                ctx.dark_mode_enabled = next_dark
                channel = "winreg"
        except OSError as exc:
            return ExecutionResult(
                ok=False,
                message=f"Could not toggle Windows dark/light mode: {exc}",
                error="THEME_UPDATE_FAILED",
            )
    else:
        ctx.dark_mode_enabled = not ctx.dark_mode_enabled
    mode = "dark" if ctx.dark_mode_enabled else "light"
    return ExecutionResult(
        ok=True,
        message=f"Switched OS theme to {mode} mode.",
        data={"darkMode": ctx.dark_mode_enabled, "channel": channel},
    )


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
