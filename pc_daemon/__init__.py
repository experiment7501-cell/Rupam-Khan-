"""JARVIS PC Daemon package marker supporting both repo-root and standalone imports."""

from __future__ import annotations

from pathlib import Path
import sys

_PKG_DIR = str(Path(__file__).resolve().parent)
if _PKG_DIR not in sys.path:
    sys.path.insert(0, _PKG_DIR)
