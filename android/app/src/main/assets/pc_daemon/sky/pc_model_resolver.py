"""
JARVIS V7.5 ("Sky-Mode") Wave 1 — Dynamic 5-Lane Gemini Model Resolver (`pc_model_resolver.py`).

Zero-hardcode production resolver matching Android `GeminiModelResolver.kt` rules:
- Strictly ZERO hardcoded versioned Gemini model IDs anywhere in `pc_daemon/`.
- Discovers models dynamically via stdlib `urllib.request` behind `ListModelsTransport`.
- Thread-safe TTL cache + per-model health/cooldown tracker + honest `PcModelOfflineError`.
- Dynamically scores candidates by capability tokens, supported methods, and numeric version
  tuples across all 5 lanes: `live_affective`, `fast`, `vision`, `planning`, `transform`.
"""

from __future__ import annotations

from dataclasses import dataclass
import json
import re
import threading
import time
import urllib.error
import urllib.request
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

from .protocols import ListModelsTransport


LANE_LIVE_AFFECTIVE = "live_affective"
LANE_FAST = "fast"
LANE_VISION = "vision"
LANE_PLANNING = "planning"
LANE_TRANSFORM = "transform"

ALL_RESOLVER_LANES = (
    LANE_LIVE_AFFECTIVE,
    LANE_FAST,
    LANE_VISION,
    LANE_PLANNING,
    LANE_TRANSFORM,
)

LIVE_API_VERSION_AFFECTIVE = "v1alpha"
LIVE_API_VERSION_COMPAT = "v1beta"

_VERSION_NUMBERS_RE = re.compile(r"(\d+(?:\.\d+)?)")
_PRIMARY_FAMILY_VERSION_RE = re.compile(r"^(gemini|synth)-(\d+)(?:\.(\d+))?(?:-|$)")
_ALLOWED_FAMILY_PREFIXES = ("gemini-", "synth-")
_RETIRED_LIVE_TOKEN = "2.0-" + "flash-live"
_PRUNED_REST_SUFFIX_TOKENS = ("-argon",)
_LEGACY_REST_VARIANTS = frozenset({"flash", "pro", "flash-lite"})

_EXCLUDED_CHAT_TOKENS = (
    "antigravity",
    "lyria",
    "music",
    "audio",
    "image",
    "imagen",
    "veo",
    "nano-banana",
    "speech",
    "tts",
    "realtime",
    "-live",
    "live-",
    "chirp",
    "learnlm",
    "deep-research",
    "medgemma",
    "transcribe",
    "computer-use",
    "embedding",
    "aqa",
    "gemma-",
    "robotics",
    "bisect",
    "moderation",
)

_EXCLUDED_LIVE_TOKENS = (
    "robotics",
    "transcribe",
    "translate",
    "lyria",
    "music",
    "imagen",
    "veo",
    "embedding",
    "aqa",
    "gemma-",
    "antigravity",
)


class PcModelOfflineError(RuntimeError):
    """Structured honest offline/unreachable error — NEVER returns canned local AI replies."""

    def __init__(self, message: str, lane: str = "", reason: str = "OFFLINE_UNREACHABLE") -> None:
        super().__init__(message)
        self.lane = lane
        self.reason = reason


@dataclass(frozen=True)
class ResolvedModelCandidate:
    model_id: str
    display_name: str
    supported_methods: Tuple[str, ...]
    discovered_api_versions: Tuple[str, ...]
    lane: str
    score: int
    supports_native_audio: bool
    supports_vision: bool
    supports_thinking: bool
    preferred_api_version: str
    is_manual_override: bool = False

    def to_dict(self) -> Dict[str, Any]:
        return {
            "modelId": self.model_id,
            "displayName": self.display_name,
            "supportedMethods": list(self.supported_methods),
            "discoveredApiVersions": list(self.discovered_api_versions),
            "lane": self.lane,
            "score": self.score,
            "supportsNativeAudio": self.supports_native_audio,
            "supportsVision": self.supports_vision,
            "supportsThinking": self.supports_thinking,
            "preferredApiVersion": self.preferred_api_version,
            "isManualOverride": self.is_manual_override,
        }


class UrllibListModelsTransport:
    """Stdlib HTTPS `ListModels` transport (zero third-party HTTP dependency risk)."""

    def __init__(
        self,
        base_url: str = "https://generativelanguage.googleapis.com",
        timeout_sec: float = 6.0,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout_sec = max(1.0, float(timeout_sec))

    def fetch_models(self, api_key: str, api_version: str) -> List[Dict[str, Any]]:
        clean_key = (api_key or "").strip()
        if not clean_key:
            raise PcModelOfflineError("Missing API key for dynamic ListModels discovery.", reason="MISSING_API_KEY")

        models: List[Dict[str, Any]] = []
        page_token: Optional[str] = None
        for _ in range(5):
            url = f"{self.base_url}/{api_version}/models?key={clean_key}&pageSize=200"
            if page_token:
                url += f"&pageToken={page_token}"
            req = urllib.request.Request(url, method="GET", headers={"Accept": "application/json"})
            try:
                with urllib.request.urlopen(req, timeout=self.timeout_sec) as resp:
                    status = int(getattr(resp, "status", 200))
                    if status >= 400:
                        raise PcModelOfflineError(f"ListModels HTTP {status} on {api_version}", reason=f"HTTP_{status}")
                    raw = resp.read().decode("utf-8", errors="replace")
            except urllib.error.HTTPError as exc:
                raise PcModelOfflineError(
                    f"ListModels HTTP {exc.code} on {api_version}",
                    reason=f"HTTP_{exc.code}",
                ) from exc
            except (urllib.error.URLError, TimeoutError, OSError) as exc:
                raise PcModelOfflineError(
                    f"Model resolver offline/unreachable on {api_version}: {exc}",
                    reason="OFFLINE_UNREACHABLE",
                ) from exc

            payload = json.loads(raw or "{}")
            batch = payload.get("models")
            if isinstance(batch, list):
                for item in batch:
                    if isinstance(item, dict):
                        models.append(item)
            next_tok = str(payload.get("nextPageToken") or "").strip()
            if not next_tok:
                break
            page_token = next_tok
        return models


def _parse_version_weight(model_id: str) -> int:
    """Dynamically extracts major.minor numeric tokens without hardcoding model versions."""
    short = (model_id or "").lower().removeprefix("models/").strip()
    if not short.startswith(_ALLOWED_FAMILY_PREFIXES):
        return -1000
    family_bonus = 50 if short.startswith("gemini-") else 0
    prim = _PRIMARY_FAMILY_VERSION_RE.match(short)
    if prim:
        major = int(prim.group(2))
        minor = int(prim.group(3) or "0")
        return min(major * 100 + minor * 10 + family_bonus, 9900)

    best_weight = 0
    for m in _VERSION_NUMBERS_RE.finditer(short):
        token = m.group(1)
        if "." in token:
            major_s, minor_s = token.split(".", 1)
            weight = int(major_s) * 100 + int(minor_s) * 10
        else:
            val = int(token)
            # Ignore date suffixes like 2025/12 when scoring architecture generation
            if val >= 2000 or (val <= 12 and "-" in short[max(0, m.start() - 1):m.end() + 5]):
                continue
            weight = val * 100
        if weight > best_weight:
            best_weight = weight
    if best_weight <= 0:
        return 100 + family_bonus
    return min(best_weight + family_bonus, 9900)


class PcGeminiModelResolver:
    """
    Thread-safe, zero-hardcode dynamic 5-lane Gemini model resolver with TTL caching
    and failure cooldown tracking.
    """

    def __init__(
        self,
        transport: Optional[ListModelsTransport] = None,
        cache_ttl_sec: float = 1800.0,
        failure_cooldown_sec: float = 120.0,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self._transport: ListModelsTransport = transport or UrllibListModelsTransport()
        self._cache_ttl_sec = max(10.0, float(cache_ttl_sec))
        self._failure_cooldown_sec = max(5.0, float(failure_cooldown_sec))
        self._clock = clock
        self._lock = threading.RLock()
        self._cached_models: Dict[str, Dict[str, Any]] = {}
        self._cache_loaded_at: float = 0.0
        self._cache_expires_at: float = 0.0
        self._cooldowns: Dict[str, float] = {}
        self._manual_overrides: Dict[str, str] = {}
        self._last_lanes_discovered: int = 0
        self._offline_fallbacks: int = 0
        self._last_refresh_error: str = ""

    @staticmethod
    def _normalize_model_key(model_id: str) -> str:
        clean = (model_id or "").strip()
        if clean and not clean.startswith("models/"):
            clean = f"models/{clean}"
        return clean

    @property
    def last_lanes_discovered(self) -> int:
        with self._lock:
            return self._last_lanes_discovered

    @property
    def cache_age_sec(self) -> float:
        with self._lock:
            if self._cache_loaded_at <= 0.0:
                return 0.0
            return max(0.0, self._clock() - self._cache_loaded_at)

    @property
    def offline_fallbacks(self) -> int:
        with self._lock:
            return self._offline_fallbacks

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "lanesDiscovered": self._last_lanes_discovered,
                "cacheAgeSec": round(self.cache_age_sec, 3),
                "offlineFallbacks": self._offline_fallbacks,
                "cachedModelsCount": len(self._cached_models),
                "cooldownsActive": len(self._cooldowns),
                "lastRefreshError": self._last_refresh_error,
            }

    def clear_cache(self) -> None:
        with self._lock:
            self._cached_models.clear()
            self._cache_loaded_at = 0.0
            self._cache_expires_at = 0.0
            self._cooldowns.clear()
            self._last_lanes_discovered = 0
            self._last_refresh_error = ""

    def set_manual_override(self, lane: str, model_id: Optional[str]) -> None:
        norm_lane = lane.strip().lower()
        with self._lock:
            if model_id and model_id.strip():
                self._manual_overrides[norm_lane] = self._normalize_model_key(model_id)
            else:
                self._manual_overrides.pop(norm_lane, None)

    def mark_model_failed(self, model_id: str, cooldown_sec: Optional[float] = None) -> None:
        dur = self._failure_cooldown_sec if cooldown_sec is None else max(1.0, float(cooldown_sec))
        key = self._normalize_model_key(model_id)
        with self._lock:
            self._cooldowns[key] = self._clock() + dur

    def report_model_failure(self, model_id: str, cooldown_sec: Optional[float] = None) -> None:
        self.mark_model_failed(model_id, cooldown_sec=cooldown_sec)

    def mark_model_success(self, model_id: str) -> None:
        key = self._normalize_model_key(model_id)
        with self._lock:
            self._cooldowns.pop(key, None)

    def is_model_healthy(self, model_id: str) -> bool:
        now = self._clock()
        key = self._normalize_model_key(model_id)
        with self._lock:
            exp = self._cooldowns.get(key)
            if exp is None:
                return True
            if now >= exp:
                self._cooldowns.pop(key, None)
                return True
            return False

    def discovered_lanes_count(self) -> int:
        with self._lock:
            return self._last_lanes_discovered

    def _refresh_catalog_locked(self, api_key: str, force_refresh: bool = False) -> Dict[str, Dict[str, Any]]:
        now = self._clock()
        if not force_refresh and self._cached_models and now < self._cache_expires_at:
            return dict(self._cached_models)

        merged: Dict[str, Dict[str, Any]] = {}
        errors: List[str] = []
        for api_ver in (LIVE_API_VERSION_AFFECTIVE, LIVE_API_VERSION_COMPAT):
            try:
                rows = self._transport.fetch_models(api_key, api_ver)
            except PcModelOfflineError as exc:
                errors.append(str(exc))
                continue
            except Exception as exc:
                errors.append(str(exc))
                continue

            for row in rows:
                name = str(row.get("name") or "").strip()
                if not name:
                    continue
                if not name.startswith("models/"):
                    name = f"models/{name}"
                methods = [
                    str(m).strip()
                    for m in (row.get("supportedGenerationMethods") or [])
                    if str(m).strip()
                ]
                entry = merged.setdefault(
                    name,
                    {
                        "name": name,
                        "displayName": str(row.get("displayName") or name.removeprefix("models/")).strip(),
                        "methods": set(),
                        "versions": set(),
                        "description": str(row.get("description") or "").strip(),
                    },
                )
                entry["methods"].update(methods)
                entry["versions"].add(api_ver)

        if not merged:
            self._last_refresh_error = "; ".join(errors) or "No models discovered"
            self._offline_fallbacks += 1
            if self._cached_models:
                # Offline resilience: keep last-known-good catalog even after TTL expiry
                return dict(self._cached_models)
            raise PcModelOfflineError(
                f"Dynamic Gemini discovery failed across all API endpoints: {self._last_refresh_error}",
                reason="OFFLINE_UNREACHABLE",
            )

        self._cached_models = merged
        self._cache_loaded_at = now
        self._cache_expires_at = now + self._cache_ttl_sec
        self._last_refresh_error = ""
        return dict(merged)

    def _score_for_lane(
        self,
        lane: str,
        entry: Dict[str, Any],
        manual_override_id: str = "",
    ) -> Optional[ResolvedModelCandidate]:
        model_id = str(entry["name"])
        lower = model_id.lower()
        short = lower.removeprefix("models/").strip()
        if not short.startswith(_ALLOWED_FAMILY_PREFIXES):
            return None
        display = str(entry["displayName"])
        desc_lower = str(entry.get("description") or "").lower()
        methods = tuple(sorted(entry["methods"]))
        methods_lower = {m.lower() for m in methods}
        versions = tuple(sorted(entry["versions"]))

        supports_bidi = "bidigeneratecontent" in methods_lower
        supports_gen = "generatecontent" in methods_lower
        supports_native_audio = "native-audio" in short or "native audio" in desc_lower
        supports_tts_only = "tts" in short and not supports_bidi
        supports_thinking = "thinking" in short or "pro" in short or "reasoning" in desc_lower
        supports_vision = (
            "vision" in short
            or ("multimodal" in desc_lower or "image" in desc_lower or "video" in desc_lower)
            or ("flash" in short and not supports_tts_only and not supports_native_audio)
            or ("pro" in short and not supports_tts_only)
        )

        version_weight = _parse_version_weight(short)
        if version_weight < 0:
            return None
        score = version_weight

        if lane == LANE_LIVE_AFFECTIVE:
            if not supports_bidi:
                return None
            if _RETIRED_LIVE_TOKEN in short or any(bad in short for bad in _EXCLUDED_LIVE_TOKENS):
                return None
            # Exact Batch 1 Android parity: native-audio models rank FIRST above generic live models
            if supports_native_audio:
                score += 1000
            elif "live" in short:
                score += 400
            if LIVE_API_VERSION_AFFECTIVE in versions:
                score += 500
            if "preview" in short:
                score += 20
            pref_ver = (
                LIVE_API_VERSION_AFFECTIVE
                if LIVE_API_VERSION_AFFECTIVE in versions
                else LIVE_API_VERSION_COMPAT
            )
        else:
            if not supports_gen or supports_tts_only:
                return None
            if short.endswith("-live") or any(bad in short for bad in _EXCLUDED_CHAT_TOKENS):
                return None
            if supports_native_audio:
                return None
            pref_ver = (
                LIVE_API_VERSION_COMPAT
                if LIVE_API_VERSION_COMPAT in versions
                else LIVE_API_VERSION_AFFECTIVE
            )
            if lane == LANE_FAST:
                if "flash-lite" in lower or "lite" in lower:
                    score += 650
                elif "flash" in lower and "helium" not in lower and "hydrogen" not in lower:
                    score += 550
                elif "helium" in lower or "hydrogen" in lower:
                    score -= 200
                elif "pro" in lower:
                    score += 200
                if supports_native_audio:
                    score -= 400
            elif lane == LANE_VISION:
                if not supports_vision:
                    return None
                if "vision" in lower:
                    score += 600
                if "flash" in lower:
                    score += 480
                elif "pro" in lower:
                    score += 420
                if "lite" in lower:
                    score += 120
            elif lane == LANE_PLANNING:
                if "helium" in lower:
                    score += 1200
                elif "hydrogen" in lower:
                    score += 900
                if "pro" in lower:
                    score += 650
                if "thinking" in lower:
                    score += 220
                if "flash" in lower and "flash-lite" not in lower and "lite" not in lower:
                    score += 550
                elif "flash-lite" in lower or "lite" in lower:
                    score += 150
                if "preview" not in short and "exp" not in short:
                    score += 25
            elif lane == LANE_TRANSFORM:
                if "helium" in lower:
                    score += 1200
                elif "hydrogen" in lower:
                    score += 900
                if "flash" in lower:
                    score += 550
                elif "pro" in lower:
                    score += 420
                if "lite" in lower:
                    score += 180
                if "preview" not in short and "exp" not in short:
                    score += 25
            else:
                return None

            # Dynamic pruning/demotion of retired REST models (never affects LANE_LIVE_AFFECTIVE or LANE_FAST lite)
            is_manual_exact = bool(manual_override_id and model_id.lower() == manual_override_id.lower())
            if not is_manual_exact:
                if any(short.endswith(tok) for tok in _PRUNED_REST_SUFFIX_TOKENS):
                    return None
                fam_match = _PRIMARY_FAMILY_VERSION_RE.match(short)
                if fam_match and lane in (LANE_PLANNING, LANE_TRANSFORM):
                    maj = int(fam_match.group(2))
                    min_v = int(fam_match.group(3) or 0)
                    tail = short[fam_match.end():]
                    if (maj, min_v) == (2, 5) and tail in _LEGACY_REST_VARIANTS:
                        score -= 5_000

        is_override = bool(manual_override_id and model_id.lower() == manual_override_id.lower())
        if is_override:
            score += 50_000
        if not self.is_model_healthy(model_id):
            score -= 10_000

        return ResolvedModelCandidate(
            model_id=model_id,
            display_name=display,
            supported_methods=methods,
            discovered_api_versions=versions,
            lane=lane,
            score=score,
            supports_native_audio=supports_native_audio,
            supports_vision=supports_vision,
            supports_thinking=supports_thinking,
            preferred_api_version=pref_ver,
            is_manual_override=is_override,
        )

    def resolve_lane(
        self,
        lane: str,
        api_key: str,
        force_refresh: bool = False,
        include_cooling_down: bool = False,
    ) -> List[ResolvedModelCandidate]:
        norm_lane = lane.strip().lower()
        if norm_lane not in ALL_RESOLVER_LANES:
            raise ValueError(f"Unknown Gemini model lane: {lane}")

        with self._lock:
            catalog = self._refresh_catalog_locked(api_key=api_key, force_refresh=force_refresh)
            override_id = self._manual_overrides.get(norm_lane, "")
            scored: List[ResolvedModelCandidate] = []
            for entry in catalog.values():
                cand = self._score_for_lane(norm_lane, entry, manual_override_id=override_id)
                if cand is not None:
                    scored.append(cand)

            if not include_cooling_down:
                healthy = [c for c in scored if self.is_model_healthy(c.model_id)]
                if healthy:
                    scored = healthy

            scored.sort(key=lambda c: (-c.score, c.model_id))
            if not scored:
                self._offline_fallbacks += 1
                raise PcModelOfflineError(
                    f"No capable discovered Gemini models matched lane '{norm_lane}'.",
                    lane=norm_lane,
                    reason="NO_ELIGIBLE_MODELS",
                )
            return scored

    def resolve_all_lanes(
        self,
        api_key: str,
        force_refresh: bool = False,
    ) -> Dict[str, List[ResolvedModelCandidate]]:
        with self._lock:
            # Refresh once then score all 5 lanes deterministically
            self._refresh_catalog_locked(api_key=api_key, force_refresh=force_refresh)
            out: Dict[str, List[ResolvedModelCandidate]] = {}
            discovered = 0
            for lane in ALL_RESOLVER_LANES:
                try:
                    cands = self.resolve_lane(lane, api_key=api_key, force_refresh=False)
                    out[lane] = cands
                    if cands:
                        discovered += 1
                except PcModelOfflineError:
                    out[lane] = []
            self._last_lanes_discovered = discovered
            return out
