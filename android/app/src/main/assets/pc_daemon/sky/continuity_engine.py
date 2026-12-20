"""
JARVIS V7.5 ("Sky-Mode") Wave 1 — True 2-Way Single-Timeline Android <-> PC Continuity Engine.

Guarantees seamless 2-way Android <-> PC state continuity over a single unified timeline:
- Canonical wire compatibility with Android `LivingVaultsSoulBridge.kt` (`schema = jarvis_one_soul_v7`,
  snake_case fields) AND legacy V6/V7 camelCase fields (`languageMode`, `activeRegister`,
  `moodLabel`, `bondStage`, `rituals`, `livingTaste`) without breaking existing suites.
- Explicit preservation of `bond_stage`, `bond_score`, `self_corrections`, `neuro_state`
  (6-hour half-life hurt decay), `living_vaults`, `pattern_observations`, `recent_turns`,
  `pc_actions`, `current_mood`, `active_language`, `last_vocal_cue`, `quiet_mode`,
  `empathy_lock`, and `stress_override`.
- Empty-boot protection: clean PC boot (`revision == 0`) hydrates seamlessly from Android's
  first non-empty snapshot without overwriting Android.
- Single chronological `turn_id`-deduplicated timeline (`[phone]` / `[pc]`) scrubbed by
  `PcPrivacyFirewall` before leaving or entering PC memory.
- Outbound PC -> Android durable bounded outbox + atomic persistence (`mkstemp` + `os.replace`
  with `WinError 32` retry) + anti-ping-pong echo-loop guard (`state_hash` + `origin_device`).
- Respectful close-friend persona projection (`Aap/Aapka/Aapko` + `Apni/Apnar`, warm `"Dost"`
  default when custom name/honorific unset, strictly ZERO `tu/tera/tujhe/tui`).
"""

from __future__ import annotations

import copy
import hashlib
import json
import logging
import os
from pathlib import Path
import re
import secrets
import tempfile
import threading
import time
from typing import Any, Awaitable, Callable, Dict, List, Optional, Tuple

from .pc_privacy_firewall import PcPrivacyFirewall


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.continuity")

CONTINUITY_PROTOCOL_VERSION = "7.5-one-soul-2way"
ONE_SOUL_SCHEMA_DEFAULT = "jarvis_one_soul_v7"
HURT_HALF_LIFE_HOURS = 6.0
MAX_RECENT_TURNS = 100
MAX_PC_ACTIONS = 60
MAX_OUTBOX_PACKETS = 64

CONTINUITY_BAN_REGEX = re.compile(
    r"(?:\b(?:tu|tera|tujhe|tui)\b|\b(?:I am an AI|as an AI)\b)",
    re.IGNORECASE,
)

PC_CLOSE_FRIEND_RESPECT_PROMPT = (
    "You are the SAME single continuous JARVIS across phone and PC — warm, steady, playful when invited, "
    "and deeply loyal.\n"
    "Companion Addressing & Respect Lock (MANDATORY):\n"
    "- Default warm address when no custom name/honorific is configured: call the user \"Dost\".\n"
    "- Strictly use \"Aap / Aapka / Aapko\" in Hindi/Hinglish and \"Apni / Apnar\" in Bengali/Banglish.\n"
    "- NEVER use \"tu\", \"tera\", \"tujhe\", or \"tui\". NEVER default to \"Sir\" unless explicitly requested.\n"
    "- NEVER parrot or repeat back the user's command — act and state only the crisp 1-2 sentence outcome.\n"
    "- NEVER emit control tokens, markup tags, or asterisk stage directions (like sighs or tone labels).\n"
    "- Speak in natural, grounded 1-2 sentence close-friend replies — zero receptionist disclaimers, zero \"digital friend\" clichés, and zero \"I am an AI\" talk.\n"
)

_PC_CTRL_TOKEN_RE = re.compile(r"<ctrl\d+>", re.IGNORECASE)
_PC_EMOTION_TAG_RE = re.compile(r"\bemotion_(?:user|model|state)\s+[a-z_]+", re.IGNORECASE)
_PC_STAGE_DIRECTION_RE = re.compile(
    r"(?:\*\([^)]{1,40}\)\*|\[\s*(?:sighs?|laughs?|whispers?|soft tone|sad tone|gasp|pause|cough|noise|inaudible|yell|drama|slow_sarcasm|whisper_tease|excited_fast|grumpy_low|soft_care|sleepy_soft)\s*\]|\*\s*(?:sighs?|laughs?|chuckles?|yawns?|whispers?|gasps?)\s*\*)",
    re.IGNORECASE,
)
_PC_ALLOWED_WORD_RE = re.compile(r"[A-Za-zÀ-ÿ\u0900-\u097F\u0980-\u09FF]")
_PC_DISALLOWED_SCRIPT_RE = re.compile(r"[\u0600-\u06FF\u0E00-\u0E7F\u0D00-\u0D7F\u0400-\u04FF\u4E00-\u9FFF]")
_PC_PUNCT_ONLY_RE = re.compile(r"^[\s.,!?…—–\-_~`|\"'/\\()\[\]{}<>:;।]+$")


def is_foreign_noise_only(text: str) -> bool:
    """Drops pure ambient-noise foreign-script ASR hallucinations while preserving Latin/Devanagari/Bengali."""
    raw = str(text or "").strip()
    if not raw:
        return False
    has_disallowed = bool(_PC_DISALLOWED_SCRIPT_RE.search(raw))
    if not has_disallowed:
        return False
    valid_chars = len(_PC_ALLOWED_WORD_RE.findall(raw))
    return valid_chars < 2


def sanitize_pc_transcript(raw_text: str) -> Tuple[str, int, List[str]]:
    """
    Wave 4.5 PC parity for Android `LiveTranscriptSanitizer`.
    Returns `(clean_text, tokens_stripped, extracted_emotions)`.
    """
    text = str(raw_text or "")
    if not text:
        return ("", 0, [])
    stripped = 0
    emotions: List[str] = []

    for m in _PC_EMOTION_TAG_RE.finditer(text):
        emotions.append(m.group(0).strip().lower())
    text, n_emo = _PC_EMOTION_TAG_RE.subn(" ", text)
    stripped += n_emo

    text, n_ctrl = _PC_CTRL_TOKEN_RE.subn(" ", text)
    stripped += n_ctrl

    text, n_stage = _PC_STAGE_DIRECTION_RE.subn(" ", text)
    stripped += n_stage

    clean = re.sub(r"\s+", " ", text).strip()
    if not clean or _PC_PUNCT_ONLY_RE.match(clean):
        return ("", stripped, emotions)
    return (clean, stripped, emotions)

KNOWN_WIRE_KEYS = frozenset(
    {
        "schema",
        "protocol_version",
        "protocolVersion",
        "language_mode",
        "languageMode",
        "active_register",
        "activeRegister",
        "active_language",
        "activeLanguage",
        "current_mood",
        "currentMood",
        "moodLabel",
        "bond_score",
        "bondScore",
        "bond_stage",
        "bondStage",
        "roast_tolerance",
        "roastTolerance",
        "valence",
        "arousal",
        "attachment",
        "hurt_score",
        "hurtScore",
        "neuro_state",
        "neuroState",
        "last_vocal_cue",
        "lastVocalCue",
        "quiet_mode",
        "quietMode",
        "empathy_lock",
        "empathyLock",
        "stress_override",
        "stressOverride",
        "active_arcs",
        "activeArcs",
        "afterglow",
        "afterglow_tag",
        "momentum",
        "momentum_state",
        "opinions",
        "evo_deltas",
        "evoDeltas",
        "parked_threads",
        "parkedThreads",
        "learned_rituals",
        "learnedRituals",
        "rituals",
        "living_tastes",
        "livingTastes",
        "livingTaste",
        "living_taste_graph",
        "livingTasteGraph",
        "friendly_bets",
        "chapters",
        "friendlyBets",
        "pattern_observations",
        "patternObservations",
        "living_vaults",
        "livingVaults",
        "self_corrections",
        "selfCorrections",
        "anti_repetition_openers",
        "antiRepetitionOpeners",
        "curiosity_open_count",
        "curiosityOpenCount",
        "recent_turns",
        "recentTurns",
        "pc_actions",
        "pcActions",
        "user_name",
        "userName",
        "user_honorific",
        "userHonorific",
        "revision",
        "updated_at_ms",
        "updatedAtMs",
        "syncedAtMs",
        "origin_device",
        "originDevice",
        "state_hash",
        "stateHash",
        "last_sync_ms",
        "lastSyncMs",
        "oneSoul",
        "events",
        "skills",
        "ambientVibe",
    }
)


def _now_ms() -> int:
    return int(time.time() * 1000)


def _atomic_write_json(path: Path, payload: Any, retries: int = 5) -> bool:
    """
    Windows-safe atomic JSON write using `tempfile.mkstemp` + `os.replace` with
    short retry backoff on transient `WinError 32` sharing violations.
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    serialized = json.dumps(payload, indent=2, ensure_ascii=False)
    for attempt in range(max(1, int(retries))):
        tmp_path: Optional[str] = None
        try:
            fd, tmp_path = tempfile.mkstemp(
                prefix=f"{path.stem}_",
                suffix=".tmp",
                dir=str(path.parent),
            )
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                fh.write(serialized)
            os.replace(tmp_path, str(path))
            return True
        except PermissionError as exc:
            if tmp_path and os.path.exists(tmp_path):
                try:
                    os.unlink(tmp_path)
                except OSError:
                    pass
            if attempt + 1 >= retries:
                LOGGER.warning("Atomic write failed after %d retries (%s): %s", retries, path, exc)
                return False
            time.sleep(0.02 * (attempt + 1))
        except Exception as exc:
            if tmp_path and os.path.exists(tmp_path):
                try:
                    os.unlink(tmp_path)
                except OSError:
                    pass
            LOGGER.warning("Atomic write failed (%s): %s", path, exc)
            return False
    return False


def _clamp_float(val: Any, lo: float, hi: float, default: float) -> float:
    try:
        f = float(val)
        return max(lo, min(hi, f))
    except (TypeError, ValueError):
        return default


def _normalize_origin(raw: Any, default: str = "android") -> str:
    s = str(raw or default).strip().lower()
    if s in ("pc", "windows", "desktop"):
        return "pc"
    if s in ("phone", "android", "mobile"):
        return "android"
    return default


def _canonical_hash(obj: Dict[str, Any]) -> str:
    stable = {
        "language_mode": obj.get("language_mode", "auto"),
        "active_register": obj.get("active_register", "HINGLISH"),
        "active_language": obj.get("active_language", "HINGLISH"),
        "current_mood": obj.get("current_mood", "Steady"),
        "bond_score": obj.get("bond_score", 25),
        "bond_stage": obj.get("bond_stage", "COMPANION"),
        "roast_tolerance": obj.get("roast_tolerance", 35),
        "neuro_state": obj.get("neuro_state", {}),
        "last_vocal_cue": obj.get("last_vocal_cue", ""),
        "quiet_mode": bool(obj.get("quiet_mode", False)),
        "empathy_lock": bool(obj.get("empathy_lock", False)),
        "stress_override": bool(obj.get("stress_override", False)),
        "active_arcs": obj.get("active_arcs", []),
        "afterglow": obj.get("afterglow", "NONE"),
        "momentum": obj.get("momentum", "STEADY"),
        "user_name": obj.get("user_name", ""),
        "user_honorific": obj.get("user_honorific", ""),
        "opinions": obj.get("opinions", []),
        "evo_deltas": obj.get("evo_deltas", []),
        "parked_threads": obj.get("parked_threads", []),
        "learned_rituals": obj.get("learned_rituals", []),
        "living_tastes": obj.get("living_tastes", []),
        "living_taste_graph": obj.get("living_taste_graph", []),
        "friendly_bets": obj.get("friendly_bets", []),
        "pattern_observations": obj.get("pattern_observations", []),
        "living_vaults": obj.get("living_vaults", {}),
        "self_corrections": obj.get("self_corrections", []),
        "recent_turns": obj.get("recent_turns", []),
        "pc_actions": obj.get("pc_actions", []),
    }
    raw = json.dumps(stable, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


class PcContinuityEngine:
    """
    Thread-safe 2-way Android <-> PC One-Soul Continuity Engine.

    Maintains canonical single-timeline state, applies 4-layer privacy scrubbing to every
    inbound/outbound memory & turn, manages a bounded durable outbound outbox, prevents
    echo ping-pong loops, and renders a warm respectful close-friend prompt projection.
    """

    def __init__(
        self,
        state_path: Optional[Path] = None,
        outbox_path: Optional[Path] = None,
        firewall: Optional[PcPrivacyFirewall] = None,
        max_recent_turns: int = MAX_RECENT_TURNS,
        max_pc_actions: int = MAX_PC_ACTIONS,
        max_outbox: int = MAX_OUTBOX_PACKETS,
    ) -> None:
        self._lock = threading.RLock()
        self.firewall = firewall or PcPrivacyFirewall()
        self._state_path = Path(state_path) if state_path else None
        self._outbox_path = Path(outbox_path) if outbox_path else (
            self._state_path.with_name(".jarvis_one_soul_outbox.json") if self._state_path else None
        )
        self._max_recent_turns = max(10, int(max_recent_turns))
        self._max_pc_actions = max(10, int(max_pc_actions))
        self._max_outbox = max(8, int(max_outbox))

        self._state: Dict[str, Any] = self._default_state()
        self._outbox: List[Dict[str, Any]] = []
        self._last_applied_state_hash: str = ""
        self._last_pushed_state_hash: str = ""

        # Live runtime telemetry counters (projected directly into 15-field daemon heartbeat)
        self._schema_mismatches: int = 0
        self._outbound_pushes_sent: int = 0
        self._echo_loops_prevented: int = 0
        self._live_hydrated: bool = False
        self._connect_snapshot_requested: bool = False
        self._connect_snapshot_requests_count: int = 0
        self._pc_transcript_tokens_stripped: int = 0
        self._pc_memory_hygiene_drops: int = 0

        self._load_persisted_locked()

    @staticmethod
    def _default_state() -> Dict[str, Any]:
        return {
            "schema": ONE_SOUL_SCHEMA_DEFAULT,
            "protocol_version": CONTINUITY_PROTOCOL_VERSION,
            "language_mode": "auto",
            "active_register": "HINGLISH",
            "active_language": "HINGLISH",
            "current_mood": "Steady",
            "bond_score": 25,
            "bond_stage": "COMPANION",
            "roast_tolerance": 35,
            "valence": 0.25,
            "arousal": 0.35,
            "attachment": 0.45,
            "hurt_score": 0.0,
            "neuro_state": {
                "valence": 0.25,
                "arousal": 0.35,
                "attachment": 0.45,
                "hurt": 0.0,
                "afterglow": 0.0,
                "imprints": [],
                "updated_at_ms": 0,
            },
            "last_vocal_cue": "",
            "quiet_mode": False,
            "empathy_lock": False,
            "stress_override": False,
            "active_arcs": [],
            "afterglow": "NONE",
            "momentum": "STEADY",
            "user_name": "",
            "user_honorific": "",
            "opinions": [],
            "evo_deltas": [],
            "parked_threads": [],
            "learned_rituals": [],
            "living_tastes": [],
            "living_taste_graph": [],
            "friendly_bets": [],
            "pattern_observations": [],
            "living_vaults": {
                "evo": [],
                "opinions": [],
                "parked": [],
                "chapters": [],
                "lore": [],
                "arcs": [],
                "sparks": [],
            },
            "self_corrections": [],
            "anti_repetition_openers": [],
            "curiosity_open_count": 0,
            "recent_turns": [],
            "pc_actions": [],
            "revision": 0,
            "updated_at_ms": 0,
            "last_sync_ms": 0,
            "origin_device": "pc",
            "state_hash": "",
        }

    def set_storage_paths(self, state_path: Path, outbox_path: Optional[Path] = None) -> None:
        with self._lock:
            self._state_path = Path(state_path)
            self._outbox_path = Path(outbox_path) if outbox_path else self._state_path.with_name(".jarvis_one_soul_outbox.json")

    def _load_persisted_locked(self) -> None:
        if self._state_path and self._state_path.exists():
            try:
                loaded = json.loads(self._state_path.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    self._merge_normalized_snapshot_locked(loaded, is_local_boot=True)
                    if int(self._state.get("revision") or 0) > 0 or int(self._state.get("updated_at_ms") or 0) > 0:
                        self._live_hydrated = True
            except Exception as exc:
                LOGGER.warning("Could not load persisted continuity state: %s", exc)
        if self._outbox_path and self._outbox_path.exists():
            try:
                q_loaded = json.loads(self._outbox_path.read_text(encoding="utf-8"))
                if isinstance(q_loaded, list):
                    self._outbox = [dict(item) for item in q_loaded if isinstance(item, dict)][-self._max_outbox:]
            except Exception as exc:
                LOGGER.warning("Could not load persisted continuity outbox: %s", exc)

    def persist_state(self) -> bool:
        with self._lock:
            if self._state_path is None:
                return False
            legacy_mirror = self.export_legacy_one_soul_dict()
            ok_main = _atomic_write_json(self._state_path, legacy_mirror)
            ok_outbox = True
            if self._outbox_path is not None:
                ok_outbox = _atomic_write_json(self._outbox_path, self._outbox)
            return ok_main and ok_outbox

    # ------------------------------------------------------------------
    # Time-Aware Neuro Decay (6h Hurt Half-Life) & Deduplicated Timeline
    # ------------------------------------------------------------------

    def get_effective_neuro_state(self, now_ms: Optional[int] = None) -> Dict[str, Any]:
        now = _now_ms() if now_ms is None else int(now_ms)
        with self._lock:
            neuro = copy.deepcopy(self._state.get("neuro_state", {}))
            base_hurt = _clamp_float(
                neuro.get("hurt", self._state.get("hurt_score", 0.0)),
                0.0,
                1.0,
                0.0,
            )
            updated_ms = int(neuro.get("updated_at_ms") or self._state.get("updated_at_ms") or 0)
            if updated_ms > 0 and now > updated_ms and base_hurt > 0.0:
                elapsed_hours = (now - updated_ms) / 3_600_000.0
                decayed_hurt = round(base_hurt * (0.5 ** (elapsed_hours / HURT_HALF_LIFE_HOURS)), 6)
            else:
                decayed_hurt = round(base_hurt, 6)
            neuro["hurt"] = decayed_hurt
            neuro["hurt_score"] = decayed_hurt
            neuro["valence"] = round(_clamp_float(neuro.get("valence", self._state.get("valence", 0.25)), -1.0, 1.0, 0.25), 4)
            neuro["arousal"] = round(_clamp_float(neuro.get("arousal", self._state.get("arousal", 0.35)), 0.0, 1.0, 0.35), 4)
            neuro["attachment"] = round(_clamp_float(neuro.get("attachment", self._state.get("attachment", 0.45)), 0.0, 1.0, 0.45), 4)
            neuro["afterglow"] = round(_clamp_float(neuro.get("afterglow", 0.0), 0.0, 1.0, 0.0), 4)
            return neuro

    @staticmethod
    def _dedup_turns(
        existing: List[Dict[str, Any]],
        incoming: List[Dict[str, Any]],
        limit: int,
        firewall: PcPrivacyFirewall,
    ) -> List[Dict[str, Any]]:
        by_id: Dict[str, Dict[str, Any]] = {}
        for item in list(existing) + list(incoming):
            if not isinstance(item, dict):
                continue
            tid = str(item.get("turn_id") or item.get("turnId") or item.get("id") or "").strip()
            raw_text = str(item.get("summary") or item.get("text") or item.get("content") or "").strip()
            if not tid:
                seed = f"{item.get('timestamp_ms') or item.get('timestampMs') or 0}|{item.get('role') or ''}|{raw_text[:80]}"
                tid = "turn_" + hashlib.sha1(seed.encode("utf-8")).hexdigest()[:12]
            ts = int(item.get("timestamp_ms") or item.get("timestampMs") or _now_ms())
            origin = _normalize_origin(item.get("origin_device") or item.get("originDevice"), default="android")
            role = str(item.get("role") or "user").strip().lower()
            topic = firewall.scrub_text(str(item.get("active_topic") or item.get("activeTopic") or "").strip()).sanitized_text
            clean_text = firewall.scrub_text(raw_text).sanitized_text
            norm = {
                "turn_id": tid,
                "timestamp_ms": ts,
                "origin_device": origin,
                "role": role,
                "summary": clean_text,
                "active_topic": topic,
            }
            prev = by_id.get(tid)
            if prev is None or len(clean_text) >= len(str(prev.get("summary") or "")):
                by_id[tid] = norm
        ordered = sorted(by_id.values(), key=lambda x: (int(x["timestamp_ms"]), str(x["turn_id"])))
        return ordered[-limit:]

    @staticmethod
    def _dedup_actions(
        existing: List[Dict[str, Any]],
        incoming: List[Dict[str, Any]],
        limit: int,
        firewall: PcPrivacyFirewall,
    ) -> List[Dict[str, Any]]:
        by_id: Dict[str, Dict[str, Any]] = {}
        for item in list(existing) + list(incoming):
            if not isinstance(item, dict):
                continue
            aid = str(item.get("action_id") or item.get("actionId") or item.get("event_id") or item.get("eventId") or item.get("id") or "").strip()
            summary = firewall.scrub_text(str(item.get("summary") or item.get("message") or item.get("action") or "").strip()).sanitized_text
            if not aid:
                seed = f"{item.get('timestamp_ms') or item.get('timestampMs') or 0}|{summary[:80]}"
                aid = "act_" + hashlib.sha1(seed.encode("utf-8")).hexdigest()[:12]
            ts = int(item.get("timestamp_ms") or item.get("timestampMs") or _now_ms())
            origin = _normalize_origin(item.get("origin_device") or item.get("originDevice"), default="pc")
            norm = {
                "action_id": aid,
                "timestamp_ms": ts,
                "origin_device": origin,
                "capability_id": str(item.get("capability_id") or item.get("capabilityId") or ""),
                "code_name": str(item.get("code_name") or item.get("codeName") or ""),
                "status": str(item.get("status") or "ok"),
                "summary": summary,
            }
            by_id[aid] = norm
        ordered = sorted(by_id.values(), key=lambda x: (int(x["timestamp_ms"]), str(x["action_id"])))
        return ordered[-limit:]

    @staticmethod
    def _merge_list_by_id(
        existing: List[Any],
        incoming: List[Any],
        id_keys: Tuple[str, ...],
        firewall: PcPrivacyFirewall,
        limit: int = 80,
    ) -> List[Any]:
        if not incoming:
            return list(existing)
        merged: List[Any] = []
        seen_ids: set[str] = set()
        seen_raw: set[str] = set()
        for entry in list(incoming) + list(existing):
            clean_entry = firewall.scrub_payload(entry)
            if isinstance(clean_entry, dict):
                ident = ""
                for k in id_keys:
                    if clean_entry.get(k):
                        ident = str(clean_entry[k])
                        break
                if ident:
                    if ident in seen_ids:
                        continue
                    seen_ids.add(ident)
                    merged.append(clean_entry)
                    continue
            raw_key = json.dumps(clean_entry, sort_keys=True, ensure_ascii=False)
            if raw_key in seen_raw:
                continue
            seen_raw.add(raw_key)
            merged.append(clean_entry)
        return merged[:limit]

    def _is_boot_empty_locked(self) -> bool:
        return (
            int(self._state.get("revision") or 0) == 0
            and int(self._state.get("updated_at_ms") or 0) == 0
            and not self._state.get("recent_turns")
            and not self._state.get("pc_actions")
        )

    def _merge_normalized_snapshot_locked(self, payload: Dict[str, Any], is_local_boot: bool = False) -> bool:
        """Normalizes canonical snake_case + camelCase fields into internal state. Returns True if mutated."""
        if not is_local_boot:
            unknown = [k for k in payload.keys() if k not in KNOWN_WIRE_KEYS]
            if unknown:
                self._schema_mismatches += len(unknown)

        s = self._state
        boot_empty = self._is_boot_empty_locked()
        incoming_rev = int(payload.get("revision") or 0)
        incoming_ts = int(payload.get("updated_at_ms") or payload.get("updatedAtMs") or payload.get("syncedAtMs") or 0)
        local_rev = int(s.get("revision") or 0)
        local_ts = int(s.get("updated_at_ms") or 0)

        # Should scalar fields update? Allow when empty boot, or incoming rev >= local, or explicit Android push without revision
        prefer_incoming_scalars = (
            is_local_boot
            or boot_empty
            or incoming_rev == 0
            or incoming_rev >= local_rev
            or incoming_ts >= local_ts
        )

        if prefer_incoming_scalars:
            lang_mode = payload.get("language_mode") or payload.get("languageMode")
            if lang_mode:
                s["language_mode"] = str(lang_mode)

            active_reg = payload.get("active_register") or payload.get("activeRegister")
            if active_reg:
                s["active_register"] = str(active_reg)

            active_lang = payload.get("active_language") or payload.get("activeLanguage") or active_reg
            if active_lang:
                s["active_language"] = str(active_lang)

            mood = payload.get("current_mood") or payload.get("currentMood") or payload.get("moodLabel")
            if mood:
                s["current_mood"] = self.firewall.scrub_text(str(mood)).sanitized_text

            if "bond_score" in payload or "bondScore" in payload:
                raw_bs = payload.get("bond_score", payload.get("bondScore", s["bond_score"]))
                try:
                    s["bond_score"] = max(0, min(100, int(raw_bs)))
                except (TypeError, ValueError):
                    pass

            bond_stage = payload.get("bond_stage") if payload.get("bond_stage") not in (None, "") else payload.get("bondStage")
            if bond_stage not in (None, ""):
                s["bond_stage"] = bond_stage

            if "roast_tolerance" in payload or "roastTolerance" in payload:
                try:
                    s["roast_tolerance"] = max(0, min(100, int(payload.get("roast_tolerance", payload.get("roastTolerance", s["roast_tolerance"])))))
                except (TypeError, ValueError):
                    pass

            # Neuro state + scalar valence/arousal/attachment/hurt sync
            in_neuro = payload.get("neuro_state") or payload.get("neuroState") or {}
            if not isinstance(in_neuro, dict):
                in_neuro = {}
            cur_neuro = dict(s.get("neuro_state") or {})

            val = in_neuro.get("valence", payload.get("valence", cur_neuro.get("valence", s["valence"])))
            aro = in_neuro.get("arousal", payload.get("arousal", cur_neuro.get("arousal", s["arousal"])))
            att = in_neuro.get("attachment", payload.get("attachment", cur_neuro.get("attachment", s["attachment"])))
            hrt = in_neuro.get("hurt", in_neuro.get("hurt_score", payload.get("hurt_score", payload.get("hurtScore", cur_neuro.get("hurt", s["hurt_score"])))))
            aft = in_neuro.get("afterglow", cur_neuro.get("afterglow", 0.0))

            s["valence"] = _clamp_float(val, -1.0, 1.0, 0.25)
            s["arousal"] = _clamp_float(aro, 0.0, 1.0, 0.35)
            s["attachment"] = _clamp_float(att, 0.0, 1.0, 0.45)
            s["hurt_score"] = _clamp_float(hrt, 0.0, 1.0, 0.0)

            neuro_ts = int(in_neuro.get("updated_at_ms") or in_neuro.get("updatedAtMs") or incoming_ts or cur_neuro.get("updated_at_ms") or _now_ms())
            s["neuro_state"] = {
                "valence": s["valence"],
                "arousal": s["arousal"],
                "attachment": s["attachment"],
                "hurt": s["hurt_score"],
                "afterglow": _clamp_float(aft, 0.0, 1.0, 0.0),
                "imprints": self.firewall.scrub_payload(list(in_neuro.get("imprints", cur_neuro.get("imprints", [])) or [])),
                "updated_at_ms": neuro_ts,
            }

            for wire_snake, wire_camel, clean_key in (
                ("last_vocal_cue", "lastVocalCue", "last_vocal_cue"),
                ("user_name", "userName", "user_name"),
                ("user_honorific", "userHonorific", "user_honorific"),
            ):
                if wire_snake in payload or wire_camel in payload:
                    raw_val = payload.get(wire_snake, payload.get(wire_camel, ""))
                    s[clean_key] = self.firewall.scrub_text(str(raw_val or "")).sanitized_text

            for bool_snake, bool_camel in (
                ("quiet_mode", "quietMode"),
                ("empathy_lock", "empathyLock"),
                ("stress_override", "stressOverride"),
            ):
                if bool_snake in payload or bool_camel in payload:
                    s[bool_snake] = bool(payload.get(bool_snake, payload.get(bool_camel, False)))

            if "active_arcs" in payload or "activeArcs" in payload:
                raw_arcs = payload.get("active_arcs", payload.get("activeArcs", []))
                if isinstance(raw_arcs, list):
                    s["active_arcs"] = [
                        self.firewall.scrub_text(str(item)).sanitized_text
                        for item in raw_arcs[:3]
                        if str(item).strip()
                    ]

            if "afterglow" in payload or "afterglow_tag" in payload:
                raw_ag = payload.get("afterglow", payload.get("afterglow_tag", "NONE"))
                s["afterglow"] = self.firewall.scrub_text(str(raw_ag or "NONE")).sanitized_text

            if "momentum" in payload or "momentum_state" in payload:
                raw_mom = payload.get("momentum", payload.get("momentum_state", "STEADY"))
                s["momentum"] = self.firewall.scrub_text(str(raw_mom or "STEADY")).sanitized_text

            if "curiosity_open_count" in payload or "curiosityOpenCount" in payload:
                try:
                    s["curiosity_open_count"] = int(payload.get("curiosity_open_count", payload.get("curiosityOpenCount", s["curiosity_open_count"])))
                except (TypeError, ValueError):
                    pass

        # Collections & timelines ALWAYS merge safely without losing items
        in_opinions = payload.get("opinions")
        if isinstance(in_opinions, list):
            s["opinions"] = self._merge_list_by_id(s["opinions"], in_opinions, ("topic_key", "topic", "id"), self.firewall)

        in_evo = payload.get("evo_deltas", payload.get("evoDeltas"))
        if isinstance(in_evo, list):
            s["evo_deltas"] = self._merge_list_by_id(s["evo_deltas"], in_evo, ("topic_key", "id", "ts"), self.firewall)

        in_parked = payload.get("parked_threads", payload.get("parkedThreads"))
        if isinstance(in_parked, list):
            s["parked_threads"] = self._merge_list_by_id(s["parked_threads"], in_parked, ("id", "topic"), self.firewall)

        in_rituals = payload.get("learned_rituals", payload.get("learnedRituals", payload.get("rituals")))
        if isinstance(in_rituals, list):
            s["learned_rituals"] = self._merge_list_by_id(s["learned_rituals"], in_rituals, ("ritualId", "id", "sig", "phrase"), self.firewall)

        in_tastes = payload.get("living_tastes", payload.get("livingTastes", payload.get("livingTaste")))
        if isinstance(in_tastes, list):
            s["living_tastes"] = self._merge_list_by_id(s["living_tastes"], in_tastes, ("tasteId", "id", "item", "entityName"), self.firewall)

        in_taste_graph = payload.get("living_taste_graph", payload.get("livingTasteGraph"))
        if isinstance(in_taste_graph, list):
            s["living_taste_graph"] = self._merge_list_by_id(s["living_taste_graph"], in_taste_graph, ("id", "topic", "entity"), self.firewall)
        elif isinstance(in_tastes, list) and not s["living_taste_graph"]:
            s["living_taste_graph"] = list(s["living_tastes"])

        in_bets = payload.get("friendly_bets", payload.get("friendlyBets"))
        if isinstance(in_bets, list):
            s["friendly_bets"] = self._merge_list_by_id(s["friendly_bets"], in_bets, ("id", "topic"), self.firewall)

        in_patterns = payload.get("pattern_observations", payload.get("patternObservations"))
        if isinstance(in_patterns, list):
            s["pattern_observations"] = self._merge_list_by_id(s["pattern_observations"], in_patterns, ("id", "pattern", "key"), self.firewall)

        in_self_corr = payload.get("self_corrections", payload.get("selfCorrections"))
        if isinstance(in_self_corr, list):
            s["self_corrections"] = self._merge_list_by_id(s["self_corrections"], in_self_corr, ("id", "rule", "lesson", "note"), self.firewall)

        in_openers = payload.get("anti_repetition_openers", payload.get("antiRepetitionOpeners"))
        if isinstance(in_openers, list):
            s["anti_repetition_openers"] = self._merge_list_by_id(s["anti_repetition_openers"], in_openers, ("id",), self.firewall, limit=24)

        in_vaults = payload.get("living_vaults", payload.get("livingVaults"))
        if isinstance(in_vaults, dict):
            cur_vaults = dict(s.get("living_vaults") or {})
            for vk in ("evo", "opinions", "parked", "chapters", "lore", "arcs", "sparks"):
                v_items = in_vaults.get(vk)
                if isinstance(v_items, list):
                    cur_vaults[vk] = self._merge_list_by_id(list(cur_vaults.get(vk) or []), v_items, ("id", "topic_key", "title", "chapter_num"), self.firewall)
            s["living_vaults"] = cur_vaults

        in_top_chapters = payload.get("chapters")
        if isinstance(in_top_chapters, list):
            cur_vaults = dict(s.get("living_vaults") or {})
            cur_vaults["chapters"] = self._merge_list_by_id(
                list(cur_vaults.get("chapters") or []),
                in_top_chapters,
                ("chapter_num", "id", "summary"),
                self.firewall,
            )
            s["living_vaults"] = cur_vaults

        in_turns = payload.get("recent_turns", payload.get("recentTurns"))
        if isinstance(in_turns, list):
            s["recent_turns"] = self._dedup_turns(s["recent_turns"], in_turns, self._max_recent_turns, self.firewall)

        in_actions = payload.get("pc_actions", payload.get("pcActions"))
        if isinstance(in_actions, list):
            s["pc_actions"] = self._dedup_actions(s["pc_actions"], in_actions, self._max_pc_actions, self.firewall)

        now = _now_ms()
        if not is_local_boot:
            s["revision"] = max(local_rev, incoming_rev) if incoming_rev > 0 else max(1, local_rev + 1)
            s["updated_at_ms"] = max(local_ts, incoming_ts) if incoming_ts > 0 else now
            s["last_sync_ms"] = now
            s["origin_device"] = _normalize_origin(payload.get("origin_device") or payload.get("originDevice"), default="android")
            if boot_empty:
                self._live_hydrated = True
        else:
            s["revision"] = max(local_rev, incoming_rev)
            s["updated_at_ms"] = max(local_ts, incoming_ts)
            s["last_sync_ms"] = int(payload.get("last_sync_ms") or payload.get("syncedAtMs") or 0)
            s["origin_device"] = _normalize_origin(payload.get("origin_device") or payload.get("originDevice"), default="pc")

        s["state_hash"] = _canonical_hash(s)
        self._last_applied_state_hash = s["state_hash"]
        return True

    # ------------------------------------------------------------------
    # Inbound Android -> PC Apply + Anti-Loop Guard
    # ------------------------------------------------------------------

    def apply_inbound_android_sync(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        """
        Applies an incoming Android `one_soul_sync` or `delta sync oneSoul` packet safely:
        - Empty-boot safe (clean PC `revision == 0` hydrates cleanly without overwriting Android)
        - Anti-ping-pong loop guard (`origin_device == pc` echo or matching `state_hash` is ignored)
        - 4-layer privacy scrubbing enforced across turns, memories, and tastes
        - Atomic persistence to disk
        """
        with self._lock:
            origin = _normalize_origin(payload.get("origin_device") or payload.get("originDevice"), default="android")
            in_hash = str(payload.get("state_hash") or payload.get("stateHash") or "").strip()
            in_rev = int(payload.get("revision") or 0)
            cur_rev = int(self._state.get("revision") or 0)

            # Anti-ping-pong loop check 1: echoed PC packet or exact same canonical hash
            if origin == "pc" and not self._is_boot_empty_locked():
                self._echo_loops_prevented += 1
                return {
                    "ok": True,
                    "applied": False,
                    "echoLoopPrevented": True,
                    "shouldEmit": False,
                    "revision": cur_rev,
                    "stateHash": self._last_applied_state_hash,
                }
            if in_hash and (
                in_hash == self._last_applied_state_hash
                or in_hash == self._last_pushed_state_hash
            ) and in_rev <= cur_rev and not self._is_boot_empty_locked():
                self._echo_loops_prevented += 1
                return {
                    "ok": True,
                    "applied": False,
                    "echoLoopPrevented": True,
                    "shouldEmit": False,
                    "revision": cur_rev,
                    "stateHash": self._last_applied_state_hash,
                }

            was_empty_boot = self._is_boot_empty_locked()
            self._merge_normalized_snapshot_locked(payload, is_local_boot=False)
            self._live_hydrated = True
            self.persist_state()

            return {
                "ok": True,
                "applied": True,
                "wasEmptyBootHydration": was_empty_boot,
                "echoLoopPrevented": False,
                "shouldEmit": False,  # Never bounce an inbound Android update right back to Android
                "revision": int(self._state["revision"]),
                "stateHash": self._state["state_hash"],
                "oneSoulState": self.export_legacy_one_soul_dict(),
            }

    # ------------------------------------------------------------------
    # Outbound PC -> Android Mutations, Outbox Queue & Reconnect Flush
    # ------------------------------------------------------------------

    def record_pc_turn(
        self,
        role: str,
        text: str,
        active_topic: str = "",
        turn_id: Optional[str] = None,
        timestamp_ms: Optional[int] = None,
        mood: Optional[str] = None,
        active_language: Optional[str] = None,
        active_register: Optional[str] = None,
        self_correction: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Records a local PC user/assistant turn, scrubs PII/secrets, bumps revision, and queues outbound sync."""
        with self._lock:
            ts = _now_ms() if timestamp_ms is None else int(timestamp_ms)
            tid = (turn_id or f"pc_turn_{ts}_{secrets.token_hex(4)}").strip()
            hygienic_text, stripped_cnt, extracted_emotions = sanitize_pc_transcript(text)
            if stripped_cnt > 0:
                self._pc_transcript_tokens_stripped += stripped_cnt
            if is_foreign_noise_only(hygienic_text) or not hygienic_text:
                self._pc_memory_hygiene_drops += 1
                return {"ok": False, "dropped": True, "reason": "MEMORY_HYGIENE_REJECTED", "extractedEmotions": extracted_emotions}
            clean_text = self.firewall.scrub_text(hygienic_text).sanitized_text
            clean_topic_raw, topic_stripped, _ = sanitize_pc_transcript(active_topic)
            if topic_stripped > 0:
                self._pc_transcript_tokens_stripped += topic_stripped
            clean_topic = self.firewall.scrub_text(clean_topic_raw).sanitized_text

            if mood:
                self._state["current_mood"] = self.firewall.scrub_text(mood).sanitized_text
            if active_language:
                self._state["active_language"] = str(active_language)
            if active_register:
                self._state["active_register"] = str(active_register)
            if self_correction:
                corr_clean = self.firewall.scrub_text(self_correction).sanitized_text
                self._state["self_corrections"] = self._merge_list_by_id(
                    self._state["self_corrections"],
                    [{"id": f"sc_{ts}", "note": corr_clean, "origin": "pc"}],
                    ("id", "rule", "lesson", "note"),
                    self.firewall,
                )

            new_turn = {
                "turn_id": tid,
                "timestamp_ms": ts,
                "origin_device": "pc",
                "role": str(role or "assistant").strip().lower(),
                "summary": clean_text,
                "active_topic": clean_topic,
            }
            self._state["recent_turns"] = self._dedup_turns(
                self._state["recent_turns"], [new_turn], self._max_recent_turns, self.firewall
            )
            return self._commit_pc_mutation_locked(ts=ts, event_kind="pc_turn", detail={"turn": new_turn})

    def record_pc_action(
        self,
        summary: str,
        capability_id: str = "",
        code_name: str = "",
        status: str = "ok",
        action_id: Optional[str] = None,
        timestamp_ms: Optional[int] = None,
    ) -> Dict[str, Any]:
        """Records a completed PC capability/automation event into the shared timeline + outbound outbox."""
        with self._lock:
            ts = _now_ms() if timestamp_ms is None else int(timestamp_ms)
            aid = (action_id or f"pc_act_{ts}_{secrets.token_hex(4)}").strip()
            clean_summary = self.firewall.scrub_text(summary).sanitized_text
            act = {
                "action_id": aid,
                "timestamp_ms": ts,
                "origin_device": "pc",
                "capability_id": str(capability_id or ""),
                "code_name": str(code_name or ""),
                "status": str(status or "ok"),
                "summary": clean_summary,
            }
            self._state["pc_actions"] = self._dedup_actions(
                self._state["pc_actions"], [act], self._max_pc_actions, self.firewall
            )
            return self._commit_pc_mutation_locked(ts=ts, event_kind="pc_action", detail={"action": act})

    def update_pc_state(
        self,
        mood: Optional[str] = None,
        active_language: Optional[str] = None,
        active_register: Optional[str] = None,
        quiet_mode: Optional[bool] = None,
        empathy_lock: Optional[bool] = None,
        stress_override: Optional[bool] = None,
        bond_score: Optional[int] = None,
        bond_stage: Optional[Any] = None,
        self_correction: Optional[str] = None,
        user_name: Optional[str] = None,
        user_honorific: Optional[str] = None,
        neuro_delta: Optional[Dict[str, float]] = None,
    ) -> Dict[str, Any]:
        with self._lock:
            ts = _now_ms()
            s = self._state
            if mood is not None:
                s["current_mood"] = self.firewall.scrub_text(mood).sanitized_text
            if active_language is not None:
                s["active_language"] = str(active_language)
            if active_register is not None:
                s["active_register"] = str(active_register)
            if quiet_mode is not None:
                s["quiet_mode"] = bool(quiet_mode)
            if empathy_lock is not None:
                s["empathy_lock"] = bool(empathy_lock)
            if stress_override is not None:
                s["stress_override"] = bool(stress_override)
            if bond_score is not None:
                s["bond_score"] = max(0, min(100, int(bond_score)))
            if bond_stage is not None:
                s["bond_stage"] = bond_stage
            if user_name is not None:
                s["user_name"] = self.firewall.scrub_text(user_name).sanitized_text
            if user_honorific is not None:
                s["user_honorific"] = self.firewall.scrub_text(user_honorific).sanitized_text
            if self_correction:
                corr_clean = self.firewall.scrub_text(self_correction).sanitized_text
                s["self_corrections"] = self._merge_list_by_id(
                    s["self_corrections"],
                    [{"id": f"sc_{ts}", "note": corr_clean, "origin": "pc"}],
                    ("id", "rule", "lesson", "note"),
                    self.firewall,
                )
            if isinstance(neuro_delta, dict):
                eff = self.get_effective_neuro_state(now_ms=ts)
                s["valence"] = _clamp_float(eff["valence"] + float(neuro_delta.get("valence", 0.0)), -1.0, 1.0, eff["valence"])
                s["arousal"] = _clamp_float(eff["arousal"] + float(neuro_delta.get("arousal", 0.0)), 0.0, 1.0, eff["arousal"])
                s["attachment"] = _clamp_float(eff["attachment"] + float(neuro_delta.get("attachment", 0.0)), 0.0, 1.0, eff["attachment"])
                s["hurt_score"] = _clamp_float(eff["hurt"] + float(neuro_delta.get("hurt", 0.0)), 0.0, 1.0, eff["hurt"])
                s["neuro_state"] = {
                    "valence": s["valence"],
                    "arousal": s["arousal"],
                    "attachment": s["attachment"],
                    "hurt": s["hurt_score"],
                    "afterglow": _clamp_float(eff["afterglow"] + float(neuro_delta.get("afterglow", 0.0)), 0.0, 1.0, eff["afterglow"]),
                    "imprints": list(eff.get("imprints") or []),
                    "updated_at_ms": ts,
                }
            return self._commit_pc_mutation_locked(ts=ts, event_kind="pc_state_update", detail={})

    def _commit_pc_mutation_locked(self, ts: int, event_kind: str, detail: Dict[str, Any]) -> Dict[str, Any]:
        s = self._state
        s["revision"] = int(s.get("revision") or 0) + 1
        s["updated_at_ms"] = ts
        s["origin_device"] = "pc"
        s["state_hash"] = _canonical_hash(s)
        self._last_applied_state_hash = s["state_hash"]
        self._last_pushed_state_hash = s["state_hash"]
        self._live_hydrated = True

        packet = self._build_outbound_wire_packet_locked(event_kind=event_kind, detail=detail)
        if len(self._outbox) >= self._max_outbox:
            self._outbox = self._outbox[-(self._max_outbox - 1):]
        self._outbox.append(packet)
        self.persist_state()
        return copy.deepcopy(packet)

    def _build_outbound_wire_packet_locked(self, event_kind: str = "one_soul_sync", detail: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
        snapshot = self.export_canonical_one_soul_dict()
        pkt = {
            "type": "one_soul_sync",
            "packetId": f"osp_{_now_ms()}_{secrets.token_hex(4)}",
            "protocolVersion": CONTINUITY_PROTOCOL_VERSION,
            "eventKind": event_kind,
            "origin_device": "pc",
            "originDevice": "pc",
            "revision": snapshot["revision"],
            "updated_at_ms": snapshot["updated_at_ms"],
            "state_hash": snapshot["state_hash"],
            "payload": snapshot,
        }
        if detail:
            pkt["delta"] = self.firewall.scrub_payload(detail)
        return self.firewall.scrub_payload(pkt)

    def mark_connect_snapshot_requested(self) -> Dict[str, Any]:
        with self._lock:
            self._connect_snapshot_requested = True
            self._connect_snapshot_requests_count += 1
            return {
                "type": "request_one_soul_snapshot",
                "protocolVersion": CONTINUITY_PROTOCOL_VERSION,
                "reason": "connect_or_reconnect",
                "pcRevision": int(self._state.get("revision") or 0),
                "pcUpdatedAtMs": int(self._state.get("updated_at_ms") or 0),
                "stateHash": str(self._state.get("state_hash") or ""),
                "timestampMs": _now_ms(),
            }

    def drain_outbox_sync(self, sender_fn: Callable[[Dict[str, Any]], bool]) -> int:
        """Synchronously drains queued outbound `one_soul_sync` packets via `sender_fn(pkt) -> bool`."""
        sent = 0
        with self._lock:
            while self._outbox:
                pkt = self._outbox[0]
                if not sender_fn(copy.deepcopy(pkt)):
                    break
                self._outbox.pop(0)
                self._outbound_pushes_sent += 1
                self._state["last_sync_ms"] = _now_ms()
                sent += 1
            if sent > 0:
                self.persist_state()
        return sent

    async def flush_outbox_async(self, async_sender_fn: Callable[[Dict[str, Any]], Awaitable[bool]]) -> int:
        """Async outbox flusher used by `JarvisPcDaemonServer` on reconnect and live PC turns."""
        with self._lock:
            pending = [copy.deepcopy(p) for p in self._outbox]
        sent_ids: set[str] = set()
        for pkt in pending:
            try:
                ok = await async_sender_fn(pkt)
            except Exception:
                ok = False
            if not ok:
                break
            sent_ids.add(str(pkt.get("packetId") or ""))

        if sent_ids:
            with self._lock:
                self._outbox = [p for p in self._outbox if str(p.get("packetId") or "") not in sent_ids]
                self._outbound_pushes_sent += len(sent_ids)
                self._state["last_sync_ms"] = _now_ms()
                self.persist_state()
        return len(sent_ids)

    def outbox_depth(self) -> int:
        with self._lock:
            return len(self._outbox)

    # ------------------------------------------------------------------
    # Export & Prompt Hydration (Close-Friend Respectful Persona)
    # ------------------------------------------------------------------

    def export_canonical_one_soul_dict(self) -> Dict[str, Any]:
        """Full canonical wire dictionary preserving ALL snake_case Android keys + V7.5 timeline fields."""
        with self._lock:
            eff_neuro = self.get_effective_neuro_state()
            snap = copy.deepcopy(self._state)
            snap["neuro_state"] = eff_neuro
            snap["hurt_score"] = eff_neuro["hurt"]
            # Legacy compatibility aliases also present for zero-friction bridge parsing
            snap["languageMode"] = snap["language_mode"]
            snap["activeRegister"] = snap["active_register"]
            snap["activeLanguage"] = snap["active_language"]
            snap["moodLabel"] = snap["current_mood"]
            snap["bondStage"] = snap["bond_stage"]
            snap["bondScore"] = snap["bond_score"]
            snap["rituals"] = copy.deepcopy(snap["learned_rituals"])
            snap["livingTaste"] = copy.deepcopy(snap["living_tastes"])
            snap["syncedAtMs"] = snap["last_sync_ms"]
            return self.firewall.scrub_payload(snap)

    def export_legacy_one_soul_dict(self) -> Dict[str, Any]:
        """Backward-compatible V6/V7 `.jarvis_one_soul_state.json` view carrying full canonical continuity too."""
        return self.export_canonical_one_soul_dict()

    def build_pc_continuity_prompt_context(
        self,
        user_text: str = "",
        max_turns_in_prompt: int = 8,
        now_ms: Optional[int] = None,
    ) -> str:
        """
        Builds the live PC companion system prompt projection combining:
        - `PC_CLOSE_FRIEND_RESPECT_PROMPT` (warm Dost + strict Aap/Apni respect, zero tu/tera/tujhe/tui)
        - Effective mood, decayed neuro-state, active language/register, quiet/empathy/stress flags
        - Explicit `bond_stage`, `bond_score`, `last_vocal_cue`, and `self_corrections`
        - Chronological cross-device recent timeline with `[phone]` / `[pc]` markers
        """
        with self._lock:
            eff_neuro = self.get_effective_neuro_state(now_ms=now_ms)
            s = self._state
            user_label = str(s.get("user_honorific") or s.get("user_name") or "Dost").strip() or "Dost"
            turns = list(s.get("recent_turns") or [])[-max(1, int(max_turns_in_prompt)):]
            corrections = list(s.get("self_corrections") or [])[-6:]
            opinions = list(s.get("opinions") or [])[-4:]
            bets = list(s.get("friendly_bets") or [])[-4:]
            parked = list(s.get("parked_threads") or [])[-4:]
            vaults = s.get("living_vaults") if isinstance(s.get("living_vaults"), dict) else {}
            chapters = list(vaults.get("chapters") or [])[-5:]

            human_realism_slot = (
                "Human-Realism Core (DO NOT DROP): "
                "1) Organic Recall: weave only real retrieved chapters/memories naturally with relative time cues (never invent facts). "
                "2) Natural Self-Correction: smoothly refine a slip or updated thought mid-turn when context clarifies. "
                "3) Dual-Layer Cadence: avoid repetitive openers, speak with calm breath/stillness rhythm, and code-switch naturally."
            )

            lines: List[str] = [
                PC_CLOSE_FRIEND_RESPECT_PROMPT.strip(),
                human_realism_slot,
                f"Active Companion Addressing: {user_label} (use 'Aap/Aapka/Aapko' in Hindi/Hinglish and 'Apni/Apnar' in Bengali/Banglish).",
                f"Bond Stage: {s.get('bond_stage')} | Bond Score: {s.get('bond_score')} | Roast Tolerance: {s.get('roast_tolerance')}",
                f"Mood & Neuro-State: mood={s.get('current_mood')} | valence={eff_neuro['valence']:.2f} | arousal={eff_neuro['arousal']:.2f} | attachment={eff_neuro['attachment']:.2f} | hurt={eff_neuro['hurt']:.3f} | afterglow={s.get('afterglow', 'NONE')} | momentum={s.get('momentum', 'STEADY')}",
                f"Language & Flags: active_language={s.get('active_language')} | active_register={s.get('active_register')} | quiet_mode={bool(s.get('quiet_mode'))} | empathy_lock={bool(s.get('empathy_lock'))} | stress_override={bool(s.get('stress_override'))}",
            ]
            active_arcs = list(s.get("active_arcs") or [])[:3]
            if active_arcs:
                lines.append("Active Emotional Arcs: " + ", ".join(str(a.get("label") if isinstance(a, dict) else a) for a in active_arcs))
            if s.get("last_vocal_cue"):
                lines.append(f"Last Vocal Cue: {s['last_vocal_cue']}")
            if corrections:
                corr_str = "; ".join(
                    str(c.get("note") or c.get("rule") or c.get("lesson") or c)
                    for c in corrections
                )
                lines.append(f"Self-Corrections & Learned Habits: {corr_str}")
            if opinions:
                op_str = "; ".join(
                    f"{o.get('topic_key') or o.get('topic', '')}:{o.get('stance') or o.get('stance_summary', '')}"
                    for o in opinions
                    if isinstance(o, dict)
                )
                if op_str:
                    lines.append(f"Shared Opinions: {op_str}")
            if bets:
                bet_str = "; ".join(
                    str(b.get("summary") or b.get("claim") or b.get("topic") or b)
                    for b in bets
                )
                if bet_str:
                    lines.append(f"Open Friendly Bets: {bet_str}")
            if parked:
                pk_str = "; ".join(str(p.get("summary") or p.get("topic_summary") or p) for p in parked)
                if pk_str:
                    lines.append(f"Open Parked Threads: {pk_str}")
            if chapters:
                ch_str = "; ".join(
                    str(c.get("summary") or c.get("title") or c)
                    for c in chapters
                )
                if ch_str:
                    lines.append(f"Durable Timeline Chapters: {ch_str}")

            if turns:
                clean_turns_rendered: List[str] = []
                for t in turns:
                    raw_sum = str(t.get("summary") or "")
                    san_sum, sc, _ = sanitize_pc_transcript(raw_sum)
                    if sc > 0:
                        self._pc_transcript_tokens_stripped += sc
                    if not san_sum or is_foreign_noise_only(san_sum):
                        self._pc_memory_hygiene_drops += 1
                        continue
                    tag = "[pc]" if _normalize_origin(t.get("origin_device"), "android") == "pc" else "[phone]"
                    clean_turns_rendered.append(f"  {tag} ({t.get('role', 'user')}) {san_sum}")
                if clean_turns_rendered:
                    lines.append("Shared Single Timeline (most recent across phone & PC):")
                    lines.extend(clean_turns_rendered)

            if user_text:
                ut_san, ut_sc, _ = sanitize_pc_transcript(user_text)
                if ut_sc > 0:
                    self._pc_transcript_tokens_stripped += ut_sc
                if not is_foreign_noise_only(ut_san) and ut_san:
                    clean_u = self.firewall.scrub_text(ut_san).sanitized_text
                    lines.append(f"Current User Input (PC): {clean_u}")

            prompt = "\n".join(lines)
            # Enforce ban-regex safety guard cleanly
            if CONTINUITY_BAN_REGEX.search(prompt):
                prompt = CONTINUITY_BAN_REGEX.sub("[redacted_disrespect]", prompt)
            return prompt

    def get_hygiene_stats(self) -> Dict[str, int]:
        with self._lock:
            return {
                "pc_transcript_tokens_stripped": int(self._pc_transcript_tokens_stripped),
                "pc_memory_hygiene_drops": int(self._pc_memory_hygiene_drops),
            }

    def build_sky_hud_context(self, now_ms: Optional[int] = None) -> Dict[str, Any]:
        """
        Hydrates FloatingSkyOverlay HUD state from synced One-Soul continuity:
        - Preserves exact `bond_stage` type (`int` like 5 or `str` like "BEST_FRIEND").
        - Normalizes `hurt` on the real `0.0..1.0` float scale (and accepts `0..100` inputs).
        - Respects warm "Dost" default + "Aap/Apni" close-friend tone (zero "tu/tui/tera", zero "Sir" spam).
        """
        with self._lock:
            eff_neuro = self.get_effective_neuro_state(now_ms=now_ms)
            s = self._state
            hurt_norm = normalize_hurt_score(eff_neuro.get("hurt", s.get("hurt_score", 0.0)))
            quiet = bool(s.get("quiet_mode", False))
            user_label = str(s.get("user_honorific") or s.get("user_name") or "Dost").strip() or "Dost"
            turns = list(s.get("recent_turns") or [])[-4:]
            active_topic = ""
            for t in reversed(turns):
                if t.get("active_topic"):
                    active_topic = str(t["active_topic"])
                    break
            return {
                "bond_stage": s.get("bond_stage", "COMPANION"),
                "bond_score": int(s.get("bond_score", 25)),
                "roast_tolerance": int(s.get("roast_tolerance", 35)),
                "current_mood": str(s.get("current_mood") or "Steady"),
                "active_language": str(s.get("active_language") or "HINGLISH"),
                "active_register": str(s.get("active_register") or "HINGLISH"),
                "quiet_mode": quiet,
                "empathy_lock": bool(s.get("empathy_lock", False)),
                "stress_override": bool(s.get("stress_override", False)),
                "user_label": user_label,
                "neuro_state": eff_neuro,
                "hurt_normalized": hurt_norm,
                "gentle_quiet_tone": quiet or hurt_norm > 0.25 or bool(s.get("empathy_lock", False)),
                "recent_turns": turns,
                "active_topic": active_topic,
                "living_tastes": copy.deepcopy(list(s.get("living_tastes") or [])[-6:]),
                "self_corrections": copy.deepcopy(list(s.get("self_corrections") or [])[-6:]),
            }

    def runtime_stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "one_soul_last_sync_ms": int(self._state.get("last_sync_ms") or 0),
                "one_soul_revision": int(self._state.get("revision") or 0),
                "one_soul_schema_mismatches": int(self._schema_mismatches),
                "outbound_pc_pushes_sent": int(self._outbound_pushes_sent),
                "outbound_pc_queue_depth": int(len(self._outbox)),
                "echo_loops_prevented": int(self._echo_loops_prevented),
                "live_continuity_hydrated": bool(self._live_hydrated),
                "connect_snapshot_requested": bool(self._connect_snapshot_requested),
                "connect_snapshot_requests_count": int(self._connect_snapshot_requests_count),
            }


def normalize_hurt_score(raw_value: Any) -> float:
    """
    Normalizes hurt score to the canonical `0.0..1.0` float scale.
    Values `> 1.0` are interpreted as `0..100` percentages so callers passing
    either `0.30` or `30` behave identically.
    """
    try:
        val = float(raw_value)
    except (TypeError, ValueError):
        return 0.0
    if val > 1.0:
        val = val / 100.0
    return max(0.0, min(1.0, val))


def is_hurt_elevated(raw_value: Any, threshold: float = 0.25) -> bool:
    return normalize_hurt_score(raw_value) > float(threshold)

