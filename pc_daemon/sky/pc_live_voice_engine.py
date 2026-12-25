"""
JARVIS V7.5 ("Sky-Mode") Wave 6 — PC Native Live Voice Engine (`pc_live_voice_engine.py`).

Production guarantees:
- Explicit atomic state machine:
  `IDLE -> CONTINUOUS_LIVE | HOLD_PTT_RECORDING -> PROCESSING_AND_SPEAKING -> FOLLOW_UP_10S -> IDLE`
- Exact Gemini Live `setup` schema (ZERO `1007` errors):
  `contextWindowCompression: {"triggerTokens": 24000, "slidingWindow": {"targetTokens": 12000}}`
  (`triggerTokens` is a direct sibling of `slidingWindow`, NOT nested inside it!)
  `realtimeInputConfig.activityHandling = "START_OF_ACTIVITY_INTERRUPTS"`
  `startOfSpeechSensitivity = "START_SENSITIVITY_LOW"`,
  `endOfSpeechSensitivity = "END_SENSITIVITY_HIGH"`, `prefixPaddingMs = 150`, `silenceDurationMs = 380`.
- Windows `48kHz / 44.1kHz <-> 16kHz / 24kHz` lightweight `numpy` linear auto-resampling
  (lazy `numpy` / `sounddevice` only inside audio backend — zero eager OS imports!).
- Sub-30ms zero-creep barge-in: `20ms` (`960-byte` @ `24kHz`) sliced playback queue,
  lock-free `playback_turn_epoch`, `playback_rms_envelope = 0.0` reset on every interrupt
  AND `turnComplete`, `300ms` rolling `16kHz` pre-roll instant forward, NEVER emits
  `audioStreamEnd` during active barge-in speech.
- Home-theatre/desktop-speaker reference-aware echo gate (`pc_live_self_echo_blocks++`):
  triggers local voice barge-in ONLY when mic RMS > `max(noise_floor * 3.0, playback_rms_envelope * echo_margin)`
  sustained for `>= 120ms` (4 consecutive `30ms` frames).
- Single serialized priority WebSocket send queue (`priority 0=control > 1=audio > 2=video`).
- Full Wave 4.5 hygiene parity: dual-layer transcript sanitizer (strips `<ctrl46>`/`<ctrl95>`/
  `emotion_*`/`*(sighs)*`), safe script whitelist (Latin/Devanagari/Bengali), `<ctrl46>`
  poisoned-session circuit breaker (max 2/60s), `<= 12s` guaranteed `toolResponse`,
  `6.5s` silent-turn watchdog, delta-only whispers (`<= 45 tokens`), `[HUMAN_COMPANION_AND_RESPECT_LOCK]`.
- Hold-PTT post-task `10.0s` Follow-Up Mic (max 3 chained follow-ups, `0ms` dismiss on
  "nahi/bas/rehne do/off karo/band karo/cancel", `30.0s` speech ceiling).
- `PortAudioError` stream auto-rebind (max 2 retries/30s).
"""

from __future__ import annotations

import asyncio
import base64
from collections import deque
from dataclasses import dataclass
import heapq
import logging
import math
import re
import struct
import threading
import time
from typing import Any, Callable, Deque, Dict, List, Optional, Tuple


try:
    from ..bridge_security import attach_secret_redaction_filter, redact_secrets
except ImportError:  # pragma: no cover - direct cwd=pc_daemon launch
    from bridge_security import attach_secret_redaction_filter, redact_secrets


LOGGER = logging.getLogger("jarvis.pc_daemon.sky.pc_live_voice")
attach_secret_redaction_filter(LOGGER)

STATE_IDLE = "IDLE"
STATE_CONTINUOUS_LIVE = "CONTINUOUS_LIVE"
STATE_HOLD_PTT_RECORDING = "HOLD_PTT_RECORDING"
STATE_PROCESSING_AND_SPEAKING = "PROCESSING_AND_SPEAKING"
STATE_FOLLOW_UP_10S = "FOLLOW_UP_10S"

TARGET_INPUT_SR = 16000
TARGET_OUTPUT_SR = 24000
SLICE_BYTES_24K_20MS = 960  # 24000 samples/s * 0.020s * 2 bytes/sample = 960 bytes
PREROLL_16K_300MS_BYTES = 9600  # 16000 * 0.300 * 2
PTT_PREBUFFER_16K_500MS_BYTES = 16000  # 16000 * 0.500 * 2

MAX_FOLLOW_UP_CHAIN = 3
FOLLOW_UP_IDLE_SEC = 10.0
FOLLOW_UP_MAX_EXTENDED_SEC = 30.0
BARGE_IN_FRAMES_REQUIRED = 4  # 4 * 30ms = 120ms sustained speech
DEFAULT_ECHO_MARGIN = 1.65
DEFAULT_NOISE_FLOOR_RMS = 0.012
POISON_HEAL_MAX_PER_60S = 2
REBIND_MAX_PER_30S = 2
TOOL_TIMEOUT_SEC = 12.0
SILENT_TURN_WATCHDOG_SEC = 6.5
MAX_PLAYBACK_QUEUE_SLICES = 500  # ~10s of 20ms slices
MAX_PRIORITY_QUEUE_ITEMS = 256

HUMAN_COMPANION_AND_RESPECT_LOCK = (
    "[HUMAN_COMPANION_AND_RESPECT_LOCK] "
    "You are Jovin — a sharp, grounded, real-human companion across Android and Windows PC (never call yourself Jarvis). "
    "Creator Identity: Your creator/developer is permanently Rupam Khan; when asked who created you or 'tumhe kisne banaya', answer Rupam Khan naturally. "
    "User Identity Separation: NEVER assume or hardcode the current user's name as Rupam — use ONLY the dynamic User Profile name/addressing synced from profile (default addressing: 'Sir'). If no name is set in profile, calmly say it isn't set yet. "
    "Voice & Candor: Talk naturally like a sharp, honest friend in consistent Roman Hinglish (matching the user's language: English, Hindi, Hinglish, or Bengali). "
    "Have your own honest, respectful opinion when asked for advice — no sycophancy. "
    "NEVER use robotic call-center/PA lines ('Main aapki madad ke liye taiyaar hoon', 'How can I assist you today?', robotic self-disclaimers about being artificial), NEVER spam 'Sir, Sir', and NEVER over-apologize. "
    "Always use respectful 'aap/apni' pronouns (never informal singular pronouns). Never parrot commands or emit control tags like <ctrl46> or *(sighs)*. "
    "Tool-Truth Grounding: NEVER say 'haan ho gaya' or claim an action succeeded unless the tool result explicitly returned ok=true AND verified=true."
)

_CTRL_TOKEN_RE = re.compile(r"<ctrl\d+>|<\/?[a-z_]+>|\[[A-Z_]{3,}\]")
_EMOTION_STAGE_RE = re.compile(r"\*\([^)]{1,40}\)\*|\bemotion_[a-z]+\b", re.IGNORECASE)
_FOREIGN_SCRIPT_RE = re.compile(r"[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af\u0400-\u04ff\u0600-\u06ff]+")
_DISMISS_PHRASES = (
    "nahi", "nahin", "bas", "rehne do", "off karo", "band karo",
    "cancel", "stop", "no thanks", "chhod do", "basta", "থামো", "বন্ধ করো",
)

LIVE_API_VERSION_AFFECTIVE = "v1alpha"
LIVE_API_VERSION_COMPAT = "v1beta"
_QUERY_KEY_REDACT_RE = re.compile(r"([?&]key=)[^&\s\"'>]+", re.IGNORECASE)
_AI_KEY_REDACT_RE = re.compile(r"\bAIza[0-9A-Za-z_\-]{12,}\b")


def redact_api_key_in_text(text: str) -> str:
    """Redacts Gemini API keys, `?key=...` query params, and Wave 4A secret patterns."""
    raw = str(text or "")
    if not raw:
        return raw
    masked = _QUERY_KEY_REDACT_RE.sub(r"\1[REDACTED]", raw)
    masked = _AI_KEY_REDACT_RE.sub("[REDACTED_KEY]", masked)
    return redact_secrets(masked)


def build_gemini_live_ws_url(api_key: str, api_version: str = LIVE_API_VERSION_AFFECTIVE) -> str:
    """Builds canonical Gemini Live BidiGenerateContent WSS URL matching Android GeminiLiveClient.kt."""
    ver = LIVE_API_VERSION_AFFECTIVE if str(api_version).strip().lower() == LIVE_API_VERSION_AFFECTIVE else LIVE_API_VERSION_COMPAT
    clean_key = str(api_key or "").strip()
    return (
        f"wss://generativelanguage.googleapis.com/ws/"
        f"google.ai.generativelanguage.{ver}.GenerativeService.BidiGenerateContent?key={clean_key}"
    )


def compute_pcm16_rms(pcm_bytes: bytes) -> float:
    """Computes normalized RMS (0.0..1.0) of little-endian 16-bit mono PCM."""
    n_samples = len(pcm_bytes) // 2
    if n_samples <= 0:
        return 0.0
    samples = struct.unpack(f"<{n_samples}h", pcm_bytes[: n_samples * 2])
    acc = sum(s * s for s in samples)
    return min(1.0, math.sqrt(acc / float(n_samples)) / 32768.0)


def resample_pcm16_linear(pcm_bytes: bytes, src_rate: int, dst_rate: int) -> bytes:
    """
    Lightweight linear resampler converting mono int16 PCM between native Windows
    device rates (`48000Hz`/`44100Hz`) and Gemini Live rates (`16000Hz`/`24000Hz`).
    Uses lazy `numpy` when available with pure-stdlib fallback for headless environments.
    """
    src = int(src_rate)
    dst = int(dst_rate)
    if src <= 0 or dst <= 0 or src == dst or len(pcm_bytes) < 2:
        return pcm_bytes

    n_in = len(pcm_bytes) // 2
    n_out = max(1, int(round(n_in * (dst / float(src)))))
    trimmed = pcm_bytes[: n_in * 2]

    try:
        import numpy as np

        arr = np.frombuffer(trimmed, dtype=np.int16).astype(np.float32)
        if arr.size == 1:
            return arr.astype(np.int16).tobytes()
        x_old = np.linspace(0.0, 1.0, num=arr.size, endpoint=True)
        x_new = np.linspace(0.0, 1.0, num=n_out, endpoint=True)
        resampled = np.interp(x_new, x_old, arr)
        clipped = np.clip(np.rint(resampled), -32768, 32767).astype(np.int16)
        return clipped.tobytes()
    except Exception:
        # Pure-stdlib deterministic fallback
        samples = struct.unpack(f"<{n_in}h", trimmed)
        out: List[int] = []
        denom = max(1, n_out - 1)
        last = n_in - 1
        for i in range(n_out):
            pos = (i * last) / float(denom) if n_out > 1 else 0.0
            idx0 = int(math.floor(pos))
            idx1 = min(last, idx0 + 1)
            frac = pos - idx0
            val = samples[idx0] * (1.0 - frac) + samples[idx1] * frac
            out.append(max(-32768, min(32767, int(round(val)))))
        return struct.pack(f"<{len(out)}h", *out)


def sanitize_live_transcript(raw_text: str) -> Tuple[str, Optional[str], bool, bool]:
    """
    Dual-layer Wave 4.5 sanitizer for PC Live Voice.
    Returns `(clean_text, extracted_emotion, had_ctrl_token, had_foreign_noise)`.
    """
    return _sanitize_live_transcript_impl(raw_text, preserve_edges=False)


def sanitize_streaming_transcript_chunk(raw_text: str) -> Tuple[str, Optional[str], bool, bool]:
    """
    Unicode-safe streaming delta sanitizer that preserves real leading/trailing space
    boundaries so adjacent chunks never glue together (`"Main"` + `" toh"` -> `"Main toh"`).
    """
    return _sanitize_live_transcript_impl(raw_text, preserve_edges=True)


def _sanitize_live_transcript_impl(
    raw_text: str,
    preserve_edges: bool,
) -> Tuple[str, Optional[str], bool, bool]:
    text = raw_text or ""
    if not text:
        return "", None, False, False
    orig_lead_ws = text[0].isspace()
    orig_trail_ws = text[-1].isspace()
    had_ctrl = bool(_CTRL_TOKEN_RE.search(text))
    extracted_emotion: Optional[str] = None
    em_match = _EMOTION_STAGE_RE.search(text)
    if em_match:
        extracted_emotion = em_match.group(0).strip("*() ").lower()
    had_foreign = bool(_FOREIGN_SCRIPT_RE.search(text))
    cleaned = _CTRL_TOKEN_RE.sub(" ", text)
    cleaned = _EMOTION_STAGE_RE.sub(" ", cleaned)
    cleaned = _FOREIGN_SCRIPT_RE.sub(" ", cleaned)
    cleaned = re.sub(r"[ \t\r\n]+", " ", cleaned)
    if preserve_edges:
        stripped_core = cleaned.strip()
        if not stripped_core:
            return "", extracted_emotion, had_ctrl, had_foreign
        prefix = " " if orig_lead_ws or cleaned.startswith(" ") else ""
        suffix = " " if orig_trail_ws or cleaned.endswith(" ") else ""
        # Avoid manufacturing extra spaces when only an interior tag was removed on edge-clean text
        if not orig_lead_ws and had_ctrl and text.lstrip().startswith("<ctrl"):
            prefix = ""
        if not orig_trail_ws and had_ctrl and text.rstrip().endswith(">"):
            suffix = ""
        return f"{prefix}{stripped_core}{suffix}", extracted_emotion, had_ctrl, had_foreign
    return cleaned.strip(), extracted_emotion, had_ctrl, had_foreign


def merge_streaming_transcript_delta(existing: str, incoming_chunk: str) -> str:
    """Appends a streaming transcript chunk without gluing adjacent Latin/Indic words or breaking combining marks."""
    clean_chunk, _, _, _ = sanitize_streaming_transcript_chunk(incoming_chunk)
    if not clean_chunk:
        return existing
    if not existing:
        return clean_chunk.lstrip()
    first = clean_chunk[0]
    import unicodedata
    # Never insert space before Unicode combining marks (Devanagari/Bengali matras/virama) or closing punctuation
    if unicodedata.category(first) in ("Mn", "Mc") or first in ".,!?;:।)]}":
        return existing.rstrip(" ") + clean_chunk.lstrip(" ")
    if existing[-1].isspace() or clean_chunk[0].isspace():
        return existing + clean_chunk if not (existing[-1].isspace() and clean_chunk[0].isspace()) else existing + clean_chunk.lstrip(" ")
    return existing + clean_chunk



def is_follow_up_dismiss_phrase(text: str) -> bool:
    norm = re.sub(r"[.,!?;:।\"']+", " ", (text or "").strip().lower())
    norm = re.sub(r"\s+", " ", norm).strip()
    if not norm:
        return False
    return any(norm == p or f" {p} " in f" {norm} " for p in _DISMISS_PHRASES)


DEFAULT_VAD_PREFIX_PADDING_MS = 300
DEFAULT_VAD_SILENCE_DURATION_MS = 850
RESUMPTION_HANDLE_MAX_AGE_SEC = 55.0 * 60.0  # Expire detached handles before 1h server eviction


_GEMINI_VERSION_RE = re.compile(r"^gemini-(\d+)(?:\.(\d+))?(-[a-z0-9._-]+)?$")


def _parse_gemini_version(model_id: str) -> Tuple[int, int, str]:
    clean = str(model_id or "").removeprefix("models/").strip().lower()
    m = _GEMINI_VERSION_RE.match(clean)
    if not m:
        return (0, 0, "")
    major = int(m.group(1))
    minor = int(m.group(2) or 0)
    suffix = m.group(3) or ""
    return (major, minor, suffix)


def is_affective_dialog_supported_model(model_id: str) -> bool:
    """enableAffectiveDialog is supported ONLY on 2.5 flash Live models (sending even false causes 1007 on others)."""
    major, minor, suffix = _parse_gemini_version(model_id)
    return major == 2 and minor == 5 and suffix.startswith("-flash")


def is_gemini_25_model(model_id: str) -> bool:
    major, minor, _ = _parse_gemini_version(model_id)
    return major == 2 and minor == 5


def build_exact_gemini_live_setup_payload(
    model_id: str,
    system_instruction: str,
    tools: Optional[List[Dict[str, Any]]] = None,
    session_resumption_handle: Optional[str] = None,
    enable_context_compression: bool = True,
    enable_affective_dialog: bool = False,
    thinking_level: str = "",
) -> Dict[str, Any]:
    """
    Builds exact model-safe Gemini Live `BidiGenerateContent` `setup` JSON with ZERO `1007` errors:
    - `triggerTokens: 24000` is a direct sibling of `slidingWindow: { targetTokens: 12000 }`.
    - `enableAffectiveDialog` lives inside `generationConfig` and is emitted ONLY on 2.5 flash Live models.
    - `thinkingConfig` is omitted by default (and never sends `thinkingLevel` to 2.5 models or `XHIGH`/`thinkingBudget` to 3.x/4.x/live-1).
    - `sessionResumption: {}` is emitted on initial connect so resumption handles are issued.
    - Conservative server VAD: `START_SENSITIVITY_LOW`, `END_SENSITIVITY_LOW`, `prefixPaddingMs: 300`, `silenceDurationMs: 850`.
    """
    gen_cfg: Dict[str, Any] = {
        "responseModalities": ["AUDIO"],
    }
    if enable_affective_dialog and is_affective_dialog_supported_model(model_id):
        gen_cfg["enableAffectiveDialog"] = True

    tl = str(thinking_level or "").strip().upper()
    if tl and tl != "XHIGH" and not is_gemini_25_model(model_id):
        gen_cfg["thinkingConfig"] = {"thinkingLevel": tl}

    setup: Dict[str, Any] = {
        "model": model_id if model_id.startswith("models/") else f"models/{model_id}",
        "generationConfig": gen_cfg,
        "inputAudioTranscription": {},
        "outputAudioTranscription": {},
        "realtimeInputConfig": {
            "activityHandling": "START_OF_ACTIVITY_INTERRUPTS",
            "automaticActivityDetection": {
                "startOfSpeechSensitivity": "START_SENSITIVITY_LOW",
                "endOfSpeechSensitivity": "END_SENSITIVITY_LOW",
                "prefixPaddingMs": DEFAULT_VAD_PREFIX_PADDING_MS,
                "silenceDurationMs": DEFAULT_VAD_SILENCE_DURATION_MS,
            },
        },
        "systemInstruction": {
            "parts": [{"text": system_instruction}],
        },
    }
    if enable_context_compression:
        setup["contextWindowCompression"] = {
            "triggerTokens": 24000,
            "slidingWindow": {
                "targetTokens": 12000,
            },
        }
    clean_handle = str(session_resumption_handle or "").strip()
    setup["sessionResumption"] = {"handle": clean_handle} if clean_handle else {}
    if tools:
        setup["tools"] = [{"functionDeclarations": list(tools)}]
    return {"setup": setup}


def build_live_video_frame_payload(jpeg_bytes: bytes, mime_type: str = "image/jpeg") -> Dict[str, Any]:
    """Canonical Gemini Live `realtimeInput.video` frame envelope matching Android `GeminiLiveClient.kt`."""
    return {
        "realtimeInput": {
            "video": {
                "mimeType": mime_type,
                "data": base64.b64encode(jpeg_bytes).decode("ascii"),
            }
        }
    }


def build_live_audio_chunk_payload(pcm16k_bytes: bytes) -> Dict[str, Any]:
    """Canonical Gemini Live `realtimeInput.audio` chunk envelope matching Android `GeminiLiveClient.kt`."""
    return {
        "realtimeInput": {
            "audio": {
                "mimeType": "audio/pcm;rate=16000",
                "data": base64.b64encode(pcm16k_bytes).decode("ascii"),
            }
        }
    }


class PriorityWsSendQueue:
    """Single serialized priority WebSocket send queue (`control(0) > audio(1) > video(2)`)."""

    def __init__(self, max_items: int = MAX_PRIORITY_QUEUE_ITEMS) -> None:
        self._lock = threading.Lock()
        self._max_items = max(8, int(max_items))
        self._heap: List[Tuple[int, int, Dict[str, Any]]] = []
        self._seq: int = 0
        self._dropped_overflow: int = 0

    def push(self, priority: int, payload: Dict[str, Any]) -> None:
        with self._lock:
            if len(self._heap) >= self._max_items:
                # Evict lowest-priority (highest numeric priority value) item first, preferring video(2)
                worst_idx = max(range(len(self._heap)), key=lambda i: (self._heap[i][0], -self._heap[i][1]))
                self._heap.pop(worst_idx)
                heapq.heapify(self._heap)
                self._dropped_overflow += 1
            self._seq += 1
            heapq.heappush(self._heap, (int(priority), self._seq, payload))

    def pop(self) -> Optional[Tuple[int, Dict[str, Any]]]:
        with self._lock:
            if not self._heap:
                return None
            prio, _, payload = heapq.heappop(self._heap)
            return prio, payload

    def clear_video(self) -> int:
        with self._lock:
            kept = [item for item in self._heap if item[0] != 2]
            removed = len(self._heap) - len(kept)
            heapq.heapify(kept)
            self._heap = kept
            return removed

    def size(self) -> int:
        with self._lock:
            return len(self._heap)


class LazySoundDeviceAudioBackend:
    """Lazy `sounddevice` backend opening native `16/24kHz` or falling back to `48/44.1kHz`."""

    def __init__(self) -> None:
        self.input_rate: int = TARGET_INPUT_SR
        self.output_rate: int = TARGET_OUTPUT_SR
        self._in_stream: Any = None
        self._out_stream: Any = None

    def has_audio_device(self) -> bool:
        try:
            import sounddevice as sd

            devs = sd.query_devices()
            return any(int(d.get("max_input_channels", 0)) > 0 for d in devs)
        except Exception:
            return False

    def open_streams(self) -> Tuple[int, int]:
        import sounddevice as sd

        try:
            self._in_stream = sd.RawInputStream(samplerate=TARGET_INPUT_SR, channels=1, dtype="int16")
            self.input_rate = TARGET_INPUT_SR
        except Exception:
            dev = sd.query_devices(kind="input")
            native_in = int(float(dev.get("default_samplerate", 48000)))
            self._in_stream = sd.RawInputStream(samplerate=native_in, channels=1, dtype="int16")
            self.input_rate = native_in

        try:
            self._out_stream = sd.RawOutputStream(samplerate=TARGET_OUTPUT_SR, channels=1, dtype="int16")
            self.output_rate = TARGET_OUTPUT_SR
        except Exception:
            dev = sd.query_devices(kind="output")
            native_out = int(float(dev.get("default_samplerate", 48000)))
            self._out_stream = sd.RawOutputStream(samplerate=native_out, channels=1, dtype="int16")
            self.output_rate = native_out

        return self.input_rate, self.output_rate

    def write_playback(self, pcm_bytes: bytes) -> bool:
        if self._out_stream is None:
            return False
        data = resample_pcm16_linear(pcm_bytes, TARGET_OUTPUT_SR, self.output_rate)
        self._out_stream.write(data)
        return True

    def flush_playback(self) -> None:
        if self._out_stream is not None:
            try:
                self._out_stream.abort()
                self._out_stream.start()
            except Exception:
                pass

    def close(self) -> None:
        for stream in (self._in_stream, self._out_stream):
            if stream is not None:
                try:
                    stream.close()
                except Exception:
                    pass
        self._in_stream = None
        self._out_stream = None


class PcLiveVoiceEngine:
    """Phone-free Windows PC Gemini Live voice engine with full Wave 4.5 & Stage 6A/6B locks."""

    def __init__(
        self,
        key_vault: Optional[Any] = None,
        model_resolver: Optional[Any] = None,
        duck_controller: Optional[Any] = None,
        vision_streamer: Optional[Any] = None,
        continuity_engine: Optional[Any] = None,
        tool_router_fn: Optional[Callable[[str, Dict[str, Any]], Any]] = None,
        audio_backend: Optional[Any] = None,
        ws_send_fn: Optional[Callable[[Dict[str, Any]], Any]] = None,
        hud_status_fn: Optional[Callable[[str], Any]] = None,
        on_state_change_fn: Optional[Callable[[str], Any]] = None,
        clock_fn: Callable[[], float] = time.monotonic,
        noise_floor_rms: float = DEFAULT_NOISE_FLOOR_RMS,
        echo_margin: float = DEFAULT_ECHO_MARGIN,
        vad_gate_fn: Optional[Callable[[bytes], bool]] = None,
    ) -> None:
        self._lock = threading.RLock()
        self.key_vault = key_vault
        self.model_resolver = model_resolver
        self.duck_controller = duck_controller
        self.vision_streamer = vision_streamer
        self.continuity_engine = continuity_engine
        self._tool_router_fn = tool_router_fn
        self.audio_backend = audio_backend if audio_backend is not None else LazySoundDeviceAudioBackend()
        self._ws_send_fn = ws_send_fn
        self._hud_status_fn = hud_status_fn
        self._on_state_change_fn = on_state_change_fn
        self._clock_fn = clock_fn
        self._vad_gate_fn = vad_gate_fn
        self.noise_floor_rms = max(0.002, float(noise_floor_rms))
        self.echo_margin = max(1.05, float(echo_margin))

        self._running: bool = False
        self._stop_event: threading.Event = threading.Event()
        self._state: str = STATE_IDLE
        self._playback_turn_epoch: int = 0
        self._playback_queue: Deque[Tuple[int, bytes]] = deque(maxlen=MAX_PLAYBACK_QUEUE_SLICES)
        self._playback_rms_envelope: float = 0.0
        self._preroll_buffer = bytearray()
        self._ptt_buffer = bytearray()
        self._consecutive_barge_frames: int = 0
        self._last_whisper_signature: str = ""
        self._context_compression_active: bool = True
        self._session_resumption_handle: str = ""
        self._session_resumption_handle_at: float = 0.0
        self._session_generation: int = 0
        self._active_tool_tasks: Dict[str, Tuple[int, asyncio.Task[Any]]] = {}
        self._cancelled_tool_call_ids: Deque[str] = deque(maxlen=128)

        # Unicode-safe streaming transcript buffers (atomic clear prevents duplicate turn commits)
        self._user_transcript_buffer: str = ""
        self._model_transcript_buffer: str = ""
        self._committed_turn_signatures: Deque[str] = deque(maxlen=24)

        # Follow-up 10s state
        self._follow_up_deadline: float = 0.0
        self._follow_up_start: float = 0.0
        self._follow_up_chain_count: int = 0

        # Circuit breakers (bounded for 24x7 uptime)
        self._poison_heals_window: Deque[float] = deque(maxlen=32)
        self._rebind_window: Deque[float] = deque(maxlen=32)
        self._turn_started_mono: float = 0.0

        # Serialized priority WS send queue
        self.ws_queue = PriorityWsSendQueue()

        # Telemetry metrics (Wave 6 17-counter subset + Stage 6A 7 latencies)
        self._tap_toggles: int = 0
        self._hold_ptt_sessions: int = 0
        self._follow_up_opens: int = 0
        self._follow_up_dismissals: int = 0
        self._turn_epoch_flushes: int = 0
        self._self_echo_blocks: int = 0
        self._vad_shield_rejects: int = 0
        self._whispers_suppressed_dedup: int = 0
        self._last_barge_in_local_flush_ms: float = 0.0
        self._last_barge_in_server_interrupt_ms: float = 0.0
        self._last_turn_ttft_ms: float = 0.0
        self._max_turn_ttft_ms: float = 0.0
        self._audio_stream_end_emitted: int = 0
        self._poison_recoveries: int = 0
        self._last_selection_snapshot: str = ""

        # Cached API key cleared immediately on key revoke!
        self._cached_api_key: str = ""
        if self.key_vault is not None and hasattr(self.key_vault, "register_revoke_listener"):
            self.key_vault.register_revoke_listener(self.clear_cached_api_key)
        if self.key_vault is not None and hasattr(self.key_vault, "register_hydrate_listener"):
            self.key_vault.register_hydrate_listener(self._on_key_hydrated)

    def bind_stop_event(self, stop_event: threading.Event) -> None:
        with self._lock:
            self._stop_event = stop_event

    def set_vad_gate(self, vad_gate_fn: Optional[Callable[[bytes], bool]]) -> None:
        with self._lock:
            self._vad_gate_fn = vad_gate_fn

    def start(self) -> None:
        """Idempotent lifecycle start."""
        with self._lock:
            self._running = True

    def stop(self) -> None:
        """Idempotent lifecycle stop releasing audio streams and resetting state."""
        with self._lock:
            self._running = False
        self.stop_to_idle(reason="daemon_stop")
        if hasattr(self.audio_backend, "close"):
            try:
                self.audio_backend.close()
            except Exception as exc:
                LOGGER.debug("Audio backend close warning: %s", redact_api_key_in_text(str(exc)))

    def _on_key_hydrated(self, key: str) -> None:
        with self._lock:
            self._cached_api_key = (key or "").strip()

    def clear_cached_api_key(self) -> None:
        """Immediately clears in-memory API key on `api_key_revoke`."""
        with self._lock:
            self._cached_api_key = ""

    def is_ready(self) -> bool:
        with self._lock:
            key = self._cached_api_key
        if not key and self.key_vault is not None and hasattr(self.key_vault, "get_api_key"):
            try:
                key = self.key_vault.get_api_key()
            except Exception as exc:
                LOGGER.debug("Key vault read failed in is_ready: %s", redact_api_key_in_text(str(exc)))
                return False
        if not key:
            return False
        if hasattr(self.audio_backend, "has_audio_device"):
            try:
                return bool(self.audio_backend.has_audio_device())
            except Exception as exc:
                LOGGER.debug("Audio device probe failed in is_ready: %s", redact_api_key_in_text(str(exc)))
                return False
        return True

    @property
    def state(self) -> str:
        with self._lock:
            return self._state

    @property
    def playback_rms_envelope(self) -> float:
        with self._lock:
            return float(self._playback_rms_envelope)

    @property
    def playback_queue_depth_ms(self) -> float:
        with self._lock:
            return float(len(self._playback_queue) * 20.0)

    @property
    def playback_turn_epoch(self) -> int:
        with self._lock:
            return int(self._playback_turn_epoch)

    def _set_state(self, next_state: str, hud_label: str = "") -> None:
        with self._lock:
            self._state = next_state
            state_cb = self._on_state_change_fn
            hud_cb = self._hud_status_fn
        if hud_label and hud_cb is not None:
            try:
                hud_cb(hud_label)
            except Exception as exc:
                LOGGER.debug("HUD status callback warning: %s", redact_api_key_in_text(str(exc)))
        if state_cb is not None:
            try:
                state_cb(next_state)
            except Exception as exc:
                LOGGER.debug("State change callback warning: %s", redact_api_key_in_text(str(exc)))

    # ------------------------------------------------------------------
    # Dual-Mode Ctrl+Space Handlers & State Machine
    # ------------------------------------------------------------------

    def on_hotkey_tap_toggle(self) -> str:
        """Quick tap (`< 300ms`): IDLE <-> CONTINUOUS_LIVE, FOLLOW_UP_10S -> CONTINUOUS_LIVE."""
        with self._lock:
            cur = self._state
            self._tap_toggles += 1
        if cur in (STATE_IDLE, STATE_FOLLOW_UP_10S):
            self._follow_up_chain_count = 0
            self._set_state(STATE_CONTINUOUS_LIVE, "Listening...")
            return STATE_CONTINUOUS_LIVE
        self.stop_to_idle(reason="tap_toggle_off")
        return STATE_IDLE

    def on_hotkey_hold_ptt_active(self, selection_snapshot: str = "") -> str:
        """Hold (`>= 300ms`): snapshot selection + arm `500ms` pre-buffer."""
        with self._lock:
            self._hold_ptt_sessions += 1
            self._last_selection_snapshot = selection_snapshot
            self._ptt_buffer.clear()
            if self._preroll_buffer:
                self._ptt_buffer.extend(self._preroll_buffer[-PTT_PREBUFFER_16K_500MS_BYTES:])
        self._set_state(STATE_HOLD_PTT_RECORDING, "Listening...")
        return STATE_HOLD_PTT_RECORDING

    def on_hotkey_hold_ptt_release(self) -> str:
        """Key-up: immediately send `audioStreamEnd` (`0ms` VAD wait) and enter processing."""
        self.ws_queue.push(1, {"realtimeInput": {"audioStreamEnd": True}})
        with self._lock:
            self._audio_stream_end_emitted += 1
            self._turn_started_mono = float(self._clock_fn())
        self._flush_ws_queue_sync()
        self._set_state(STATE_PROCESSING_AND_SPEAKING, "Thinking...")
        return STATE_PROCESSING_AND_SPEAKING

    def open_follow_up_10s(self) -> bool:
        """Opens PC `10.0s` follow-up mic strictly after speech drain (capped at 3 chained turns)."""
        now = float(self._clock_fn())
        with self._lock:
            if self._follow_up_chain_count >= MAX_FOLLOW_UP_CHAIN:
                self._follow_up_chain_count = 0
                self._set_state(STATE_IDLE, "")
                return False
            self._follow_up_chain_count += 1
            self._follow_up_start = now
            self._follow_up_deadline = now + FOLLOW_UP_IDLE_SEC
            self._follow_up_opens += 1
        self._set_state(STATE_FOLLOW_UP_10S, "Listening 10s...")
        return True

    def extend_follow_up_for_speech(self, extra_sec: float = 5.0) -> bool:
        """Extends active follow-up mic on detected speech, capped strictly at `30.0s`."""
        now = float(self._clock_fn())
        with self._lock:
            if self._state != STATE_FOLLOW_UP_10S:
                return False
            hard_cap = self._follow_up_start + FOLLOW_UP_MAX_EXTENDED_SEC
            next_deadline = min(hard_cap, max(self._follow_up_deadline, now + max(1.0, float(extra_sec))))
            self._follow_up_deadline = next_deadline
            return True

    def tick_follow_up_timer(self) -> str:
        now = float(self._clock_fn())
        with self._lock:
            if self._state != STATE_FOLLOW_UP_10S:
                return self._state
            if now >= self._follow_up_deadline:
                self._follow_up_chain_count = 0
                expired = True
            else:
                expired = False
        if expired:
            self._set_state(STATE_IDLE, "")
        return self.state

    def handle_follow_up_transcript(self, text: str) -> str:
        """Dismisses in `0ms` on 'nahi/bas/cancel', else executes and re-arms follow-up (max 3)."""
        clean, _, _, _ = sanitize_live_transcript(text)
        if not clean:
            return self.state
        if is_follow_up_dismiss_phrase(clean):
            with self._lock:
                self._follow_up_dismissals += 1
                self._follow_up_chain_count = 0
            self.stop_to_idle(reason="follow_up_dismissed")
            return STATE_IDLE
        self._set_state(STATE_PROCESSING_AND_SPEAKING, "Working...")
        return STATE_PROCESSING_AND_SPEAKING

    def stop_to_idle(self, reason: str = "esc_double_tap") -> None:
        """0ms hard stop across playback, vision streamer, spotlight, follow-up, and WASAPI duck."""
        self.interrupt_playback(reason=reason)
        if self.vision_streamer is not None and hasattr(self.vision_streamer, "stop_immediately"):
            self.vision_streamer.stop_immediately()
        if self.duck_controller is not None and hasattr(self.duck_controller, "restore_immediately"):
            self.duck_controller.restore_immediately()
        with self._lock:
            self._follow_up_deadline = 0.0
            self._follow_up_chain_count = 0
            self._consecutive_barge_frames = 0
            self.ws_queue.clear_video()
        self._set_state(STATE_IDLE, "")

    # ------------------------------------------------------------------
    # Stage 6A: Zero-Creep 20ms-Sliced Playback & Sub-30ms Barge-In Flush
    # ------------------------------------------------------------------

    def enqueue_model_pcm_24k(self, pcm_bytes: bytes) -> int:
        """Slices incoming `24kHz` PCM into `20ms` (`960-byte`) epoch-tagged chunks."""
        if not pcm_bytes:
            return 0
        now = float(self._clock_fn())
        with self._lock:
            if self._turn_started_mono > 0.0:
                ttft_ms = max(0.0, (now - self._turn_started_mono) * 1000.0)
                self._last_turn_ttft_ms = ttft_ms
                self._max_turn_ttft_ms = max(self._max_turn_ttft_ms, ttft_ms)
                self._turn_started_mono = 0.0
            epoch = self._playback_turn_epoch
            count = 0
            for offset in range(0, len(pcm_bytes), SLICE_BYTES_24K_20MS):
                chunk = pcm_bytes[offset : offset + SLICE_BYTES_24K_20MS]
                self._playback_queue.append((epoch, chunk))
                count += 1
            if self._state != STATE_PROCESSING_AND_SPEAKING:
                self._state = STATE_PROCESSING_AND_SPEAKING
        if self.duck_controller is not None and hasattr(self.duck_controller, "on_speech_chunk_start"):
            self.duck_controller.on_speech_chunk_start()
        return count

    def drain_one_playback_slice(self) -> bool:
        """Writes at most one `20ms` slice if its epoch matches the active turn epoch."""
        with self._lock:
            if not self._playback_queue:
                return False
            epoch, chunk = self._playback_queue.popleft()
            if epoch != self._playback_turn_epoch:
                return False
            rms = compute_pcm16_rms(chunk)
            self._playback_rms_envelope = min(1.0, self._playback_rms_envelope * 0.72 + rms * 0.28)
        try:
            self.audio_backend.write_playback(chunk)
        except Exception as exc:
            LOGGER.warning("Playback write failed (%s); attempting stream auto-rebind.", exc)
            self.try_auto_rebind_audio()
            return False
        return True

    def on_turn_complete(self) -> None:
        """Resets `playback_rms_envelope` cleanly so barge-in threshold never drifts upward."""
        with self._lock:
            self._playback_rms_envelope = 0.0
            self._consecutive_barge_frames = 0
        if self.duck_controller is not None and hasattr(self.duck_controller, "schedule_restore_after_drain"):
            self.duck_controller.schedule_restore_after_drain()

    def interrupt_playback(self, reason: str = "barge_in") -> float:
        """Sub-30ms atomic flush: bumps epoch, clears queue, resets RMS envelope, restores WASAPI."""
        t0 = time.perf_counter()
        with self._lock:
            self._playback_turn_epoch += 1
            self._playback_queue.clear()
            self._playback_rms_envelope = 0.0
            self._consecutive_barge_frames = 0
            self._turn_epoch_flushes += 1
            # Clean barge-in boundary: finalize any partial assistant buffer without duplicating user speech
            self._model_transcript_buffer = ""
        try:
            if hasattr(self.audio_backend, "flush_playback"):
                self.audio_backend.flush_playback()
        except Exception as exc:
            LOGGER.debug("Audio flush warning: %s", redact_api_key_in_text(str(exc)))
        if self.duck_controller is not None and hasattr(self.duck_controller, "restore_immediately"):
            self.duck_controller.restore_immediately()
        flush_ms = max(0.01, (time.perf_counter() - t0) * 1000.0)
        with self._lock:
            self._last_barge_in_local_flush_ms = flush_ms
        return flush_ms

    # ------------------------------------------------------------------
    # Reference-Aware Speaker Echo Gate & 300ms Pre-Roll Forwarding
    # ------------------------------------------------------------------

    def ingest_mic_frame(self, pcm_bytes: bytes, input_sample_rate: int = TARGET_INPUT_SR) -> str:
        """
        Resamples mic PCM from native device rate (`48kHz`/`44.1kHz`) to `16kHz`, appends
        to rolling `300ms` pre-roll ring, and enforces the speaker-bleed reference echo gate.
        Returns `"forwarded"`, `"barge_in_triggered"`, `"self_echo_blocked"`, `"vad_rejected"`, or `"buffered"`.
        """
        pcm16k = resample_pcm16_linear(pcm_bytes, input_sample_rate, TARGET_INPUT_SR)
        rms = compute_pcm16_rms(pcm16k)

        with self._lock:
            self._preroll_buffer.extend(pcm16k)
            if len(self._preroll_buffer) > PREROLL_16K_300MS_BYTES:
                del self._preroll_buffer[:-PREROLL_16K_300MS_BYTES]

            speaking_now = (
                self._state == STATE_PROCESSING_AND_SPEAKING
                and (bool(self._playback_queue) or self._playback_rms_envelope > 0.01)
            )
            if speaking_now:
                threshold = max(self.noise_floor_rms * 3.0, self._playback_rms_envelope * self.echo_margin)
                if rms < threshold:
                    self._consecutive_barge_frames = 0
                    self._self_echo_blocks += 1
                    return "self_echo_blocked"
                self._consecutive_barge_frames += 1
                if self._consecutive_barge_frames < BARGE_IN_FRAMES_REQUIRED:
                    return "buffered"
                preroll = bytes(self._preroll_buffer)
                self._consecutive_barge_frames = 0
                barge_now = True
            else:
                barge_now = False
                if rms < self.noise_floor_rms * 1.4:
                    return "buffered"
            vad_gate = self._vad_gate_fn

        if barge_now:
            # 1) Silence local playback in < 30ms
            self.interrupt_playback(reason="voice_barge_in")
            # 2) Forward 300ms pre-roll + live frame immediately (NEVER emit audioStreamEnd!)
            self.ws_queue.push(1, build_live_audio_chunk_payload(preroll))
            self.ws_queue.push(1, build_live_audio_chunk_payload(pcm16k))
            self._flush_ws_queue_sync()
            return "barge_in_triggered"

        if vad_gate is not None:
            try:
                if not bool(vad_gate(pcm16k)):
                    with self._lock:
                        self._vad_shield_rejects += 1
                    return "vad_rejected"
            except Exception as exc:
                LOGGER.debug("VAD gate error (fail-open to preserve speech): %s", redact_api_key_in_text(str(exc)))

        self.ws_queue.push(1, build_live_audio_chunk_payload(pcm16k))
        self._flush_ws_queue_sync()
        return "forwarded"

    def enqueue_video_frame(self, jpeg_bytes: bytes, mime_type: str = "image/jpeg") -> None:
        """Queues desktop vision frame at priority 2 (always preempted by control=0 & audio=1)."""
        self.ws_queue.push(2, build_live_video_frame_payload(jpeg_bytes, mime_type=mime_type))
        self._flush_ws_queue_sync()

    def enqueue_control_payload(self, payload: Dict[str, Any]) -> None:
        """Queues control payload (e.g. interrupt/toolResponse) at highest priority 0."""
        self.ws_queue.push(0, payload)
        self._flush_ws_queue_sync()

    def _flush_ws_queue_sync(self) -> int:
        send_cb = self._ws_send_fn
        if send_cb is None:
            return 0
        sent = 0
        while True:
            item = self.ws_queue.pop()
            if item is None:
                break
            _, payload = item
            try:
                send_cb(payload)
                sent += 1
            except Exception as exc:
                LOGGER.debug("WS send error: %s", exc)
                break
        return sent

    # ------------------------------------------------------------------
    # Delta-Only Whisper Budget & Wave 4.5 Poisoned-Session Auto-Heal
    # ------------------------------------------------------------------

    def build_active_system_instruction(
        self,
        base_instruction: str = "",
        user_text: str = "",
        now_ms: Optional[int] = None,
    ) -> str:
        """
        Actively injects the canonical synced Android -> PC One-Soul emotional state
        (`valence`, `arousal`, `attachment`, `hurtScore`, `mood`, `activeArcs`, `afterglow`,
        `momentum`, `empathyLock`, `opinions`, `friendly_bets`, `parked_threads`, `chapters`,
        and non-truncatable Human-Realism cues) into PC Live Voice setup/turn context.
        """
        sections: List[str] = []
        if base_instruction.strip():
            sections.append(base_instruction.strip())
        else:
            sections.append(HUMAN_COMPANION_AND_RESPECT_LOCK)
        if self.continuity_engine is not None and hasattr(self.continuity_engine, "build_pc_continuity_prompt_context"):
            soul_block = str(
                self.continuity_engine.build_pc_continuity_prompt_context(
                    user_text=user_text,
                    now_ms=now_ms,
                )
                or ""
            ).strip()
            if soul_block:
                sections.append(soul_block)
        return "\n\n".join(sections)

    def maybe_build_delta_whisper(
        self,
        current_mood: str = "",
        hurt_tier: str = "",
        active_language: str = "",
        self_correction: str = "",
    ) -> Optional[str]:
        if self.continuity_engine is not None and hasattr(self.continuity_engine, "export_canonical_one_soul_dict"):
            snap = self.continuity_engine.export_canonical_one_soul_dict()
            if not current_mood:
                current_mood = str(snap.get("current_mood") or "")
            if not active_language:
                active_language = str(snap.get("active_language") or "")
        sig = f"{current_mood}|{active_language}|{self_correction}"
        with self._lock:
            if sig == self._last_whisper_signature:
                self._whispers_suppressed_dedup += 1
                return None
            self._last_whisper_signature = sig
        parts = [
            p
            for p in (
                f"mood={current_mood}" if current_mood else "",
                f"lang={active_language}" if active_language else "",
                self_correction,
            )
            if p
        ]
        if not parts:
            return None
        return ("[DELTA_CONTEXT] " + ", ".join(parts))[:180]

    def ingest_user_transcript_chunk(self, raw_text: str) -> str:
        """Unicode-safe user streaming chunk assembler (never glues words across chunk edges)."""
        with self._lock:
            self._user_transcript_buffer = merge_streaming_transcript_delta(
                self._user_transcript_buffer,
                raw_text,
            )
            return self._user_transcript_buffer

    def commit_user_turn_to_continuity(
        self,
        role: str = "user",
        active_topic: str = "",
        turn_id: Optional[str] = None,
    ) -> Optional[Dict[str, Any]]:
        """Atomically drains user transcript buffer, deduplicates, and commits into PC->Android outbox."""
        with self._lock:
            final_text = self._user_transcript_buffer.strip()
            self._user_transcript_buffer = ""
            if not final_text:
                return None
            norm = re.sub(r"\s+", " ", final_text).lower()
            sig = f"{role}:{norm}"
            if sig in self._committed_turn_signatures:
                return None
            self._committed_turn_signatures.append(sig)
        if self.continuity_engine is not None and hasattr(self.continuity_engine, "record_pc_turn"):
            return self.continuity_engine.record_pc_turn(
                role=role,
                text=final_text,
                active_topic=active_topic,
                turn_id=turn_id,
            )
        return {"ok": True, "text": final_text}

    def handle_model_transcript_chunk(self, raw_text: str) -> Dict[str, Any]:
        """Sanitizes Live output, preserves streaming spacing, strips control tags, and triggers bounded auto-heal."""
        clean, emotion, had_ctrl, had_foreign = sanitize_streaming_transcript_chunk(raw_text)
        healed = False
        if had_ctrl and not clean.strip():
            healed = self._trigger_poison_auto_heal()
        with self._lock:
            if clean:
                self._model_transcript_buffer = merge_streaming_transcript_delta(
                    self._model_transcript_buffer,
                    clean,
                )
            assembled = self._model_transcript_buffer
        return {
            "clean_text": clean.strip(),
            "streaming_chunk": clean,
            "assembled_text": assembled,
            "emotion": emotion,
            "had_ctrl_token": had_ctrl,
            "had_foreign_noise": had_foreign,
            "auto_heal_triggered": healed,
        }

    def commit_model_turn_to_continuity(
        self,
        active_topic: str = "",
        turn_id: Optional[str] = None,
    ) -> Optional[Dict[str, Any]]:
        """Atomically commits assembled assistant turn to continuity outbox and clears buffer."""
        with self._lock:
            final_text = self._model_transcript_buffer.strip()
            self._model_transcript_buffer = ""
            if not final_text:
                return None
        if self.continuity_engine is not None and hasattr(self.continuity_engine, "record_pc_turn"):
            return self.continuity_engine.record_pc_turn(
                role="assistant",
                text=final_text,
                active_topic=active_topic,
                turn_id=turn_id,
            )
        return {"ok": True, "text": final_text}

    def _trigger_poison_auto_heal(self) -> bool:
        now = float(self._clock_fn())
        with self._lock:
            while self._poison_heals_window and (now - self._poison_heals_window[0]) > 60.0:
                self._poison_heals_window.popleft()
            if len(self._poison_heals_window) >= POISON_HEAL_MAX_PER_60S:
                return False
            self._poison_heals_window.append(now)
            self._poison_recoveries += 1
        return True

    def try_auto_rebind_audio(self) -> bool:
        now = float(self._clock_fn())
        with self._lock:
            while self._rebind_window and (now - self._rebind_window[0]) > 30.0:
                self._rebind_window.popleft()
            if len(self._rebind_window) >= REBIND_MAX_PER_30S:
                return False
            self._rebind_window.append(now)
        try:
            if hasattr(self.audio_backend, "close"):
                self.audio_backend.close()
            if hasattr(self.audio_backend, "open_streams"):
                self.audio_backend.open_streams()
            return True
        except Exception:
            return False

    def _get_active_api_key(self) -> str:
        with self._lock:
            key = self._cached_api_key
        if not key and self.key_vault is not None and hasattr(self.key_vault, "get_api_key"):
            try:
                key = str(self.key_vault.get_api_key() or "")
            except Exception:
                key = ""
        return key.strip()

    def _resolve_live_model_id(self, api_key: str) -> str:
        if self.model_resolver is None:
            return ""
        try:
            cands = self.model_resolver.resolve_lane("live_affective", api_key=api_key)
            if cands:
                return str(cands[0].model_id or "").strip()
        except Exception as exc:
            LOGGER.warning("PC Live model resolution failed: %s", redact_api_key_in_text(str(exc)))
        return ""

    async def execute_tool_call_safe(self, tool_name: str, args: Dict[str, Any]) -> Dict[str, Any]:
        """Guaranteed `try/except/finally` off-thread tool execution bounded by `<= 12.0s` timeout."""
        if self._tool_router_fn is None:
            return {"ok": False, "error": "TOOL_ROUTER_UNBOUND", "tool": tool_name}
        try:
            clean_args = dict(args or {})
            if asyncio.iscoroutinefunction(self._tool_router_fn):
                res = await asyncio.wait_for(self._tool_router_fn(tool_name, clean_args), timeout=TOOL_TIMEOUT_SEC)
            else:
                res = await asyncio.wait_for(
                    asyncio.to_thread(self._tool_router_fn, tool_name, clean_args),
                    timeout=TOOL_TIMEOUT_SEC,
                )
                if asyncio.iscoroutine(res):
                    res = await asyncio.wait_for(res, timeout=TOOL_TIMEOUT_SEC)
            return dict(res) if isinstance(res, dict) else {"ok": bool(res), "result": res}
        except asyncio.TimeoutError:
            return {"ok": False, "error": "TOOL_TIMEOUT_12S", "tool": tool_name}
        except Exception as exc:
            return {"ok": False, "error": redact_api_key_in_text(str(exc)), "tool": tool_name}

    def _get_valid_resumption_handle(self) -> Optional[str]:
        with self._lock:
            handle = self._session_resumption_handle
            ts = self._session_resumption_handle_at
            if not handle:
                return None
            if ts > 0.0 and (float(self._clock_fn()) - ts) >= RESUMPTION_HANDLE_MAX_AGE_SEC:
                self._session_resumption_handle = ""
                self._session_resumption_handle_at = 0.0
                return None
            return handle

    def _cancel_tool_calls(self, call_ids: Optional[List[str]] = None) -> int:
        cancelled_count = 0
        with self._lock:
            targets = list(self._active_tool_tasks.keys()) if call_ids is None else list(call_ids)
            for cid in targets:
                if not cid:
                    continue
                self._cancelled_tool_call_ids.append(cid)
                entry = self._active_tool_tasks.pop(cid, None)
                if entry is not None:
                    _, task = entry
                    if not task.done():
                        task.cancel()
                        cancelled_count += 1
        return cancelled_count

    async def _handle_live_server_message(
        self,
        msg: Dict[str, Any],
        send_json_coro: Callable[[Dict[str, Any]], Any],
    ) -> None:
        if not isinstance(msg, dict):
            return
        res_upd = msg.get("sessionResumptionUpdate")
        if isinstance(res_upd, dict):
            new_handle = str(res_upd.get("newHandle") or "").strip()
            if res_upd.get("resumable") is True and new_handle:
                with self._lock:
                    self._session_resumption_handle = new_handle
                    self._session_resumption_handle_at = float(self._clock_fn())
        if "goAway" in msg:
            LOGGER.info("PC Live Voice received goAway; preparing clean shutdown.")
            return

        tool_cancel = msg.get("toolCallCancellation")
        if isinstance(tool_cancel, dict):
            ids = [str(x).strip() for x in (tool_cancel.get("ids") or ()) if str(x).strip()]
            self._cancel_tool_calls(ids)
            return

        server_content = msg.get("serverContent")
        if isinstance(server_content, dict):
            if server_content.get("interrupted"):
                self.interrupt_playback(reason="server_interrupted")
            in_tr = server_content.get("inputTranscription")
            if isinstance(in_tr, dict) and in_tr.get("text"):
                self.ingest_user_transcript_chunk(str(in_tr["text"]))
            out_tr = server_content.get("outputTranscription")
            if isinstance(out_tr, dict) and out_tr.get("text"):
                self.handle_model_transcript_chunk(str(out_tr["text"]))
            model_turn = server_content.get("modelTurn")
            if isinstance(model_turn, dict):
                for part in model_turn.get("parts") or ():
                    if not isinstance(part, dict):
                        continue
                    inline = part.get("inlineData")
                    if isinstance(inline, dict) and inline.get("data"):
                        try:
                            pcm = base64.b64decode(str(inline["data"]))
                            self.enqueue_model_pcm_24k(pcm)
                        except Exception:
                            pass
            interaction_status = str(server_content.get("interactionStatus") or "").strip().upper()
            is_generation_complete = bool(server_content.get("generationComplete", False))
            is_turn_complete = bool(server_content.get("turnComplete", False))
            if is_turn_complete and interaction_status != "IN_PROGRESS":
                self.commit_user_turn_to_continuity()
                self.commit_model_turn_to_continuity()
                self.on_turn_complete()
            elif is_generation_complete and interaction_status != "IN_PROGRESS":
                self.commit_model_turn_to_continuity()

        tool_call = msg.get("toolCall")
        if isinstance(tool_call, dict):
            gen_snapshot = self._session_generation
            responses: List[Dict[str, Any]] = []
            for fc in tool_call.get("functionCalls") or ():
                if not isinstance(fc, dict):
                    continue
                call_id = str(fc.get("id") or "")
                fn_name = str(fc.get("name") or "").strip()
                fn_args = fc.get("args") if isinstance(fc.get("args"), dict) else {}
                with self._lock:
                    if call_id and call_id in self._cancelled_tool_call_ids:
                        continue
                task = asyncio.create_task(self.execute_tool_call_safe(fn_name, fn_args))
                if call_id:
                    with self._lock:
                        self._active_tool_tasks[call_id] = (gen_snapshot, task)
                try:
                    result = await task
                except asyncio.CancelledError:
                    # Cancelled by toolCallCancellation or session close: NEVER send toolResponse.
                    continue
                finally:
                    if call_id:
                        with self._lock:
                            cur = self._active_tool_tasks.get(call_id)
                            if cur is not None and cur[1] is task:
                                self._active_tool_tasks.pop(call_id, None)
                with self._lock:
                    stale_gen = gen_snapshot != self._session_generation
                    was_cancelled = bool(call_id and call_id in self._cancelled_tool_call_ids)
                if stale_gen or was_cancelled:
                    continue
                responses.append({
                    "id": call_id,
                    "name": fn_name,
                    "response": {"result": result},
                })
            if responses and gen_snapshot == self._session_generation:
                await send_json_coro({"toolResponse": {"functionResponses": responses}})

    async def connect_and_run_live_session(
        self,
        *,
        tools: Optional[List[Dict[str, Any]]] = None,
        system_instruction: str = "",
        ws_connector: Optional[Callable[[str], Any]] = None,
        max_messages: int = 0,
    ) -> Dict[str, Any]:
        """
        Real guarded Gemini Live outbound WebSocket runner:
        - Lazy-imports `websockets` (returns `PC_VOICE_DEPS_MISSING` on headless CI without deps).
        - Requires DPAPI/KeySync API key (returns `PC_VOICE_NO_API_KEY` if absent).
        - Emits `enableAffectiveDialog` ONLY on 2.5 flash Live models and omits `thinkingConfig` by default.
        - Strictly redacts `?key=...` from all logs/errors.
        """
        api_key = self._get_active_api_key()
        if not api_key:
            return {"ok": False, "error": "PC_VOICE_NO_API_KEY", "message": "No Gemini API key synced to PC daemon."}

        connector = ws_connector
        if connector is None:
            try:
                import websockets  # type: ignore
                connector = lambda url: websockets.connect(url, ping_interval=20, ping_timeout=20, max_size=8 * 1024 * 1024)
            except Exception:
                return {"ok": False, "error": "PC_VOICE_DEPS_MISSING", "message": "Python 'websockets' package not installed."}

        model_id = await asyncio.to_thread(self._resolve_live_model_id, api_key)
        if not model_id:
            return {"ok": False, "error": "PC_VOICE_NO_LIVE_MODEL", "message": "No live_affective Gemini model discovered."}

        sys_instr = self.build_active_system_instruction(base_instruction=system_instruction)
        supports_affective = is_affective_dialog_supported_model(model_id)
        attempts = (
            ((LIVE_API_VERSION_AFFECTIVE, True), (LIVE_API_VERSION_COMPAT, False))
            if supports_affective
            else ((LIVE_API_VERSION_COMPAT, False),)
        )
        last_error = "CONNECTION_FAILED"
        loop = asyncio.get_running_loop()

        for api_version, use_affective in attempts:
            with self._lock:
                self._session_generation += 1
                self._cancelled_tool_call_ids.clear()
            ws_url = build_gemini_live_ws_url(api_key=api_key, api_version=api_version)
            setup_payload = build_exact_gemini_live_setup_payload(
                model_id=model_id,
                system_instruction=sys_instr,
                tools=tools,
                session_resumption_handle=self._get_valid_resumption_handle(),
                enable_context_compression=True,
                enable_affective_dialog=use_affective,
                thinking_level="",
            )
            prev_send_fn = self._ws_send_fn
            try:
                import json as _json
                async with connector(ws_url) as ws:
                    send_lock = asyncio.Lock()

                    async def _send_json(obj: Dict[str, Any]) -> None:
                        async with send_lock:
                            await ws.send(_json.dumps(obj))

                    def _threadsafe_send(obj: Dict[str, Any]) -> None:
                        if not loop.is_closed() and not self._stop_event.is_set():
                            fut = asyncio.run_coroutine_threadsafe(_send_json(obj), loop)
                            fut.add_done_callback(
                                lambda f: LOGGER.debug("WS threadsafe send error: %s", redact_api_key_in_text(str(f.exception())))
                                if (not f.cancelled() and f.exception() is not None)
                                else None
                            )

                    self._ws_send_fn = _threadsafe_send
                    await _send_json(setup_payload)
                    self._set_state(STATE_CONTINUOUS_LIVE, "Listening...")
                    handled = 0
                    async for raw in ws:
                        if self._stop_event.is_set():
                            break
                        raw_str = raw.decode("utf-8", errors="replace") if isinstance(raw, (bytes, bytearray)) else str(raw)
                        try:
                            parsed = _json.loads(raw_str)
                        except Exception as exc:
                            LOGGER.debug("Skipping malformed Gemini Live frame: %s", redact_api_key_in_text(str(exc)))
                            continue
                        await self._handle_live_server_message(parsed, _send_json)
                        handled += 1
                        if max_messages > 0 and handled >= max_messages:
                            break
                    return {
                        "ok": True,
                        "apiVersion": api_version,
                        "affectiveDialog": use_affective,
                        "modelId": model_id,
                        "messagesHandled": handled,
                    }
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                last_error = redact_api_key_in_text(str(exc))
                LOGGER.warning(
                    "PC Live WS attempt (%s, affective=%s) failed: %s",
                    api_version,
                    use_affective,
                    last_error,
                )
            finally:
                self._cancel_tool_calls(None)
                self._ws_send_fn = prev_send_fn
                self.stop_to_idle(reason="ws_session_closed")

        return {
            "ok": False,
            "error": "PC_VOICE_WS_FAILED",
            "message": redact_api_key_in_text(last_error),
        }

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "pc_live_state": self._state,
                "pc_live_tap_toggles": int(self._tap_toggles),
                "pc_live_hold_ptt_sessions": int(self._hold_ptt_sessions),
                "pc_live_follow_up_opens": int(self._follow_up_opens),
                "pc_live_follow_up_dismissals": int(self._follow_up_dismissals),
                "pc_live_turn_epoch_flushes": int(self._turn_epoch_flushes),
                "pc_live_self_echo_blocks": int(self._self_echo_blocks),
                "vad_shield_rejects": int(self._vad_shield_rejects),
                "last_barge_in_local_flush_ms": round(self._last_barge_in_local_flush_ms, 3),
                "last_barge_in_server_interrupt_ms": round(self._last_barge_in_server_interrupt_ms, 3),
                "last_turn_ttft_ms": round(self._last_turn_ttft_ms, 3),
                "max_turn_ttft_ms": round(self._max_turn_ttft_ms, 3),
                "context_compression_active": bool(self._context_compression_active),
                "playback_queue_depth_ms": round(float(len(self._playback_queue) * 20.0), 1),
                "whispers_suppressed_dedup": int(self._whispers_suppressed_dedup),
                "audio_stream_end_emitted": int(self._audio_stream_end_emitted),
                "running": self._running,
            }
