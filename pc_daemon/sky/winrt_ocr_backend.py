"""
Wave 5B-1 — Tier 2 Fast Local Offline WinRT OCR Backend (`winrt_ocr_backend.py`).

Enforces all Windows PowerShell 5.1, headless UTF-8, no-focus-steal, and MaxImageDimension rules:
- Explicitly invokes `powershell.exe` (`-NoProfile -NonInteractive -ExecutionPolicy Bypass`),
  NEVER `pwsh` PowerShell 7!
- Always passes `creationflags=subprocess.CREATE_NO_WINDOW` (`0x08000000`) on Windows so OCR
  never flashes a black console or steals focus from the target app.
- Writes UTF-8 no-BOM JSON to a dedicated temp output file (NEVER `[Console]::OutputEncoding = UTF8`
  on redirected headless stdout, which throws "The handle is invalid" and corrupts Hindi/Bengali/₹).
- Enforces `OcrEngine.MaxImageDimension` (4096px) downscaling with exact bounding-box back-projection
  into virtual screen coordinates.
- Detects `OcrEngine.TryCreateFromUserProfileLanguages() == null` (`OCR_LANGUAGE_PACK_MISSING`).
- Injectable runner protocol for deterministic Linux CI and Windows testing.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from typing import Any, Callable, Dict, List, Optional, Protocol, Sequence, Tuple, runtime_checkable

from .desktop_guards import CREATE_NO_WINDOW

OCR_MAX_IMAGE_DIMENSION = 4096


@dataclass(frozen=True)
class OcrWord:
    text: str
    rect: Tuple[int, int, int, int]  # [x, y, w, h] in virtual screen coordinates

    def to_dict(self) -> Dict[str, Any]:
        return {"text": self.text, "rect": list(self.rect)}


@dataclass(frozen=True)
class OcrLine:
    text: str
    rect: Tuple[int, int, int, int]
    words: Tuple[OcrWord, ...] = ()

    def to_dict(self) -> Dict[str, Any]:
        return {
            "text": self.text,
            "rect": list(self.rect),
            "words": [w.to_dict() for w in self.words],
        }


@dataclass(frozen=True)
class WinRtOcrResult:
    ok: bool
    text: str = ""
    lines: Tuple[OcrLine, ...] = ()
    channel: str = "WINRT_OCR"
    error_code: str = ""
    message: str = ""
    scale_applied: float = 1.0

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": self.ok,
            "text": self.text,
            "lines": [ln.to_dict() for ln in self.lines],
            "channel": self.channel,
            "error_code": self.error_code,
            "message": self.message,
            "scaleApplied": round(self.scale_applied, 4),
        }


@runtime_checkable
class WinRtOcrBackend(Protocol):
    def recognize_image(
        self,
        image_bytes: bytes,
        *,
        origin_x: int = 0,
        origin_y: int = 0,
        max_dimension: int = OCR_MAX_IMAGE_DIMENSION,
        timeout_sec: float = 12.0,
    ) -> WinRtOcrResult:
        ...


def compute_ocr_downscale_dimensions(
    width: int,
    height: int,
    max_dimension: int = OCR_MAX_IMAGE_DIMENSION,
) -> Tuple[int, int, float]:
    """
    Computes target `(new_w, new_h, scale)` respecting `OcrEngine.MaxImageDimension` (4096px).
    `scale` is `new_size / orig_size` (<= 1.0).
    """
    w = max(1, int(width))
    h = max(1, int(height))
    limit = max(64, int(max_dimension))
    peak = max(w, h)
    if peak <= limit:
        return (w, h, 1.0)
    scale = float(limit) / float(peak)
    return (max(1, int(round(w * scale))), max(1, int(round(h * scale))), scale)


def back_project_ocr_rect(
    rect: Sequence[float],
    *,
    scale_applied: float,
    origin_x: int = 0,
    origin_y: int = 0,
) -> Tuple[int, int, int, int]:
    """Projects a downscaled OCR rect `[x, y, w, h]` accurately back into virtual desktop coords."""
    inv = 1.0 / max(1e-6, float(scale_applied))
    rx, ry, rw, rh = (float(rect[0]), float(rect[1]), float(rect[2]), float(rect[3]))
    return (
        int(origin_x) + int(round(rx * inv)),
        int(origin_y) + int(round(ry * inv)),
        max(0, int(round(rw * inv))),
        max(0, int(round(rh * inv))),
    )


def build_winrt_ocr_powershell_script(image_path: str, output_json_path: str) -> str:
    """
    Builds a Windows PowerShell 5.1 script using `Windows.Media.Ocr.OcrEngine` that:
    - Converts bitmap to `Bgra8` when needed.
    - Checks `TryCreateFromUserProfileLanguages()` for null (emits `OCR_LANGUAGE_PACK_MISSING`).
    - Writes UTF-8 no-BOM JSON strictly to `output_json_path` (zero stdout encoding issues!).
    """
    esc_img = str(image_path).replace("'", "''")
    esc_out = str(output_json_path).replace("'", "''")
    return (
        "$ErrorActionPreference = 'Stop'\n"
        f"$imgPath = '{esc_img}'\n"
        f"$outPath = '{esc_out}'\n"
        "$utf8 = [System.Text.UTF8Encoding]::new($false)\n"
        "function Write-JsonOut($obj) {\n"
        "  $json = $obj | ConvertTo-Json -Depth 8 -Compress\n"
        "  [System.IO.File]::WriteAllText($outPath, $json, $utf8)\n"
        "}\n"
        "try {\n"
        "  Add-Type -AssemblyName System.Runtime.WindowsRuntime\n"
        "  [void][Windows.Storage.StorageFile,Windows.Storage,ContentType=WindowsRuntime]\n"
        "  [void][Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics.Imaging,ContentType=WindowsRuntime]\n"
        "  [void][Windows.Graphics.Imaging.SoftwareBitmap,Windows.Graphics.Imaging,ContentType=WindowsRuntime]\n"
        "  [void][Windows.Graphics.Imaging.BitmapPixelFormat,Windows.Graphics.Imaging,ContentType=WindowsRuntime]\n"
        "  [void][Windows.Graphics.Imaging.BitmapAlphaMode,Windows.Graphics.Imaging,ContentType=WindowsRuntime]\n"
        "  [void][Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]\n"
        "  $asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.IsGenericMethodDefinition -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]\n"
        "  function Await-Op($op, $type) { $m = $asTask.MakeGenericMethod($type); $t = $m.Invoke($null, @($op)); $t.GetAwaiter().GetResult() }\n"
        "  $ocr = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()\n"
        "  if ($null -eq $ocr) {\n"
        "    Write-JsonOut @{ ok = $false; error_code = 'OCR_LANGUAGE_PACK_MISSING'; message = 'No WinRT OCR language pack installed for user profile.' }\n"
        "    exit 0\n"
        "  }\n"
        "  $file = Await-Op ([Windows.Storage.StorageFile]::GetFileFromPathAsync($imgPath)) ([Windows.Storage.StorageFile])\n"
        "  $stream = Await-Op ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])\n"
        "  try {\n"
        "    $dec = Await-Op ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])\n"
        "    $bmp = Await-Op ($dec.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])\n"
        "    if ($bmp.BitmapPixelFormat -ne [Windows.Graphics.Imaging.BitmapPixelFormat]::Bgra8 -or $bmp.BitmapAlphaMode -ne [Windows.Graphics.Imaging.BitmapAlphaMode]::Premultiplied) {\n"
        "      $bmp = [Windows.Graphics.Imaging.SoftwareBitmap]::Convert($bmp, [Windows.Graphics.Imaging.BitmapPixelFormat]::Bgra8, [Windows.Graphics.Imaging.BitmapAlphaMode]::Premultiplied)\n"
        "    }\n"
        "    $res = Await-Op ($ocr.RecognizeAsync($bmp)) ([Windows.Media.Ocr.OcrResult])\n"
        "    $lines = @()\n"
        "    foreach ($ln in $res.Lines) {\n"
        "      $words = @()\n"
        "      $minX = [double]::PositiveInfinity; $minY = [double]::PositiveInfinity\n"
        "      $maxX = 0.0; $maxY = 0.0\n"
        "      foreach ($wd in $ln.Words) {\n"
        "        $br = $wd.BoundingRect\n"
        "        $words += @{ text = [string]$wd.Text; rect = @([int][math]::Round($br.X), [int][math]::Round($br.Y), [int][math]::Round($br.Width), [int][math]::Round($br.Height)) }\n"
        "        if ($br.X -lt $minX) { $minX = $br.X }\n"
        "        if ($br.Y -lt $minY) { $minY = $br.Y }\n"
        "        if (($br.X + $br.Width) -gt $maxX) { $maxX = $br.X + $br.Width }\n"
        "        if (($br.Y + $br.Height) -gt $maxY) { $maxY = $br.Y + $br.Height }\n"
        "      }\n"
        "      if ([double]::IsInfinity($minX)) { $minX = 0; $minY = 0 }\n"
        "      $lines += @{ text = [string]$ln.Text; rect = @([int][math]::Round($minX), [int][math]::Round($minY), [int][math]::Round([math]::Max(0, $maxX - $minX)), [int][math]::Round([math]::Max(0, $maxY - $minY))); words = $words }\n"
        "    }\n"
        "    Write-JsonOut @{ ok = $true; text = [string]$res.Text; lines = $lines }\n"
        "  } finally { $stream.Dispose() }\n"
        "} catch {\n"
        "  Write-JsonOut @{ ok = $false; error_code = 'WINRT_OCR_ERROR'; message = [string]$_.Exception.Message }\n"
        "}\n"
    )


def _prepare_ocr_png_bytes(
    image_bytes: bytes,
    max_dimension: int = OCR_MAX_IMAGE_DIMENSION,
) -> Tuple[bytes, float]:
    """
    Ensures OCR input PNG fits within `OcrEngine.MaxImageDimension` (4096px) and returns
    `(png_bytes, scale_applied)`. Degrades cleanly when Pillow is not installed.
    """
    if not image_bytes:
        return (b"", 1.0)
    try:
        from PIL import Image  # type: ignore

        with Image.open(io.BytesIO(image_bytes)) as img:
            new_w, new_h, scale = compute_ocr_downscale_dimensions(img.width, img.height, max_dimension=max_dimension)
            if scale < 1.0:
                resized = img.resize((new_w, new_h), Image.Resampling.LANCZOS)
                try:
                    out = io.BytesIO()
                    resized.convert("RGBA").save(out, format="PNG")
                    return (out.getvalue(), scale)
                finally:
                    resized.close()
            out = io.BytesIO()
            img.save(out, format="PNG")
            return (out.getvalue(), 1.0)
    except Exception:
        return (image_bytes, 1.0)


def _parse_ocr_payload(
    payload: Dict[str, Any],
    *,
    scale_applied: float,
    origin_x: int,
    origin_y: int,
) -> WinRtOcrResult:
    if not payload.get("ok"):
        return WinRtOcrResult(
            ok=False,
            error_code=str(payload.get("error_code") or "WINRT_OCR_FAILED"),
            message=str(payload.get("message") or "WinRT OCR failed."),
            scale_applied=scale_applied,
        )
    raw_lines = payload.get("lines") or []
    lines: List[OcrLine] = []
    for ln in raw_lines:
        if not isinstance(ln, dict):
            continue
        raw_rect = ln.get("rect") or [0, 0, 0, 0]
        if len(raw_rect) < 4:
            raw_rect = [0, 0, 0, 0]
        ln_rect = back_project_ocr_rect(raw_rect, scale_applied=scale_applied, origin_x=origin_x, origin_y=origin_y)
        words: List[OcrWord] = []
        for wd in ln.get("words") or []:
            if not isinstance(wd, dict):
                continue
            wrect_raw = wd.get("rect") or [0, 0, 0, 0]
            if len(wrect_raw) < 4:
                wrect_raw = [0, 0, 0, 0]
            wrect = back_project_ocr_rect(wrect_raw, scale_applied=scale_applied, origin_x=origin_x, origin_y=origin_y)
            words.append(OcrWord(text=str(wd.get("text") or ""), rect=wrect))
        lines.append(OcrLine(text=str(ln.get("text") or ""), rect=ln_rect, words=tuple(words)))
    return WinRtOcrResult(
        ok=True,
        text=str(payload.get("text") or "\n".join(ln.text for ln in lines)).strip(),
        lines=tuple(lines),
        channel="WINRT_OCR",
        scale_applied=scale_applied,
    )


class DefaultWinRtOcrBackend:
    """
    Production WinRT OCR runner invoking Windows PowerShell 5.1 (`powershell.exe`)
    with `CREATE_NO_WINDOW` and temp-file UTF-8 JSON output.
    """

    def __init__(
        self,
        *,
        subprocess_runner: Optional[Callable[..., Any]] = None,
        platform_name: Optional[str] = None,
    ) -> None:
        self._subprocess_runner = subprocess_runner or subprocess.run
        self._platform_name = platform_name

    def recognize_image(
        self,
        image_bytes: bytes,
        *,
        origin_x: int = 0,
        origin_y: int = 0,
        max_dimension: int = OCR_MAX_IMAGE_DIMENSION,
        timeout_sec: float = 12.0,
        orig_size_override: Optional[Tuple[int, int]] = None,
    ) -> WinRtOcrResult:
        if not image_bytes:
            return WinRtOcrResult(ok=False, error_code="EMPTY_IMAGE", message="Image bytes are empty.")

        plat = self._platform_name if self._platform_name is not None else sys.platform
        if plat != "win32":
            return WinRtOcrResult(
                ok=False,
                error_code="OCR_UNAVAILABLE",
                message="WinRT OCR is only available on Windows.",
            )

        png_bytes, scale_applied = _prepare_ocr_png_bytes(image_bytes, max_dimension=max_dimension)
        if orig_size_override is not None and scale_applied == 1.0:
            _, _, scale_applied = compute_ocr_downscale_dimensions(
                orig_size_override[0], orig_size_override[1], max_dimension=max_dimension
            )

        tmp_img: Optional[Path] = None
        tmp_out: Optional[Path] = None
        tmp_ps1: Optional[Path] = None
        try:
            with tempfile.NamedTemporaryFile(suffix=".png", delete=False) as tf_img:
                tf_img.write(png_bytes)
                tmp_img = Path(tf_img.name)
            with tempfile.NamedTemporaryFile(suffix=".json", delete=False) as tf_out:
                tmp_out = Path(tf_out.name)
            ps_script = build_winrt_ocr_powershell_script(str(tmp_img), str(tmp_out))
            with tempfile.NamedTemporaryFile(mode="w", suffix=".ps1", encoding="utf-8", delete=False) as tf_ps1:
                tf_ps1.write(ps_script)
                tmp_ps1 = Path(tf_ps1.name)

            argv = [
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                str(tmp_ps1),
            ]
            run_kwargs: Dict[str, Any] = {
                "stdin": subprocess.DEVNULL,
                "stdout": subprocess.DEVNULL,
                "stderr": subprocess.PIPE,
                "timeout": max(2.0, float(timeout_sec)),
                "shell": False,
                "creationflags": CREATE_NO_WINDOW if os.name == "nt" or plat == "win32" else 0,
            }
            proc = self._subprocess_runner(argv, **run_kwargs)
            raw_json = ""
            if tmp_out.exists():
                raw_json = tmp_out.read_text(encoding="utf-8-sig", errors="replace").strip()
            if not raw_json:
                stderr_txt = ""
                if getattr(proc, "stderr", None):
                    stderr_txt = (
                        proc.stderr.decode("utf-8", errors="replace")
                        if isinstance(proc.stderr, (bytes, bytearray))
                        else str(proc.stderr)
                    )
                return WinRtOcrResult(
                    ok=False,
                    error_code="WINRT_OCR_NO_OUTPUT",
                    message=f"WinRT OCR produced no output (rc={getattr(proc, 'returncode', -1)}): {stderr_txt[:200]}",
                    scale_applied=scale_applied,
                )
            payload = json.loads(raw_json)
            if not isinstance(payload, dict):
                return WinRtOcrResult(ok=False, error_code="WINRT_OCR_BAD_JSON", message="Malformed OCR JSON payload.")
            return _parse_ocr_payload(
                payload,
                scale_applied=scale_applied,
                origin_x=origin_x,
                origin_y=origin_y,
            )
        except subprocess.TimeoutExpired:
            return WinRtOcrResult(ok=False, error_code="WINRT_OCR_TIMEOUT", message="WinRT OCR timed out.")
        except Exception as exc:
            return WinRtOcrResult(
                ok=False,
                error_code="WINRT_OCR_ERROR",
                message=f"WinRT OCR execution error: {type(exc).__name__}",
            )
        finally:
            for p in (tmp_img, tmp_out, tmp_ps1):
                if p is not None:
                    try:
                        p.unlink(missing_ok=True)
                    except OSError:
                        pass
