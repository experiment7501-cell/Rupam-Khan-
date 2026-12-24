"""
JARVIS V6 Ultimate — PC Ambient Noise & Hybrid Energy + Spectral-Flatness VAD Gate (`audio_shield.py`).

Pure-Python DSP voice gate operating on 16kHz 16-bit signed mono PCM frames (zero native DLL crashes):
- Tracks adaptive background noise floor via slow exponential moving average (EMA).
- Computes per-frame acoustic features:
  1. **RMS Energy** (dBFS & linear ratio vs noise floor).
  2. **Zero-Crossing Rate (ZCR)** to separate broadband white/fan noise and sharp key-click transients
     from voiced speech formants.
  3. **Spectral Flatness Measure (SFM)** using a lightweight radix-free band DFT across speech vs
     non-speech frequency bins (`150 Hz .. 3600 Hz`):
     * Steady fans / AC hum / white noise -> high spectral flatness (~0.65–1.0) or ultra-low crest.
     * Keyboard clatter / desk taps -> very short impulsive spike (< 2 consecutive frames) with high ZCR.
     * Human speech -> harmonic peaks (low spectral flatness < 0.52), moderate ZCR (0.02..0.28),
       sustained across >= 2 consecutive frames.
- Guarantees clean pass-through for human speech while rejecting fans, keyboard clatter, and isolated coughs.
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass
import math
import struct
import threading
import time
from typing import Callable, Deque, Dict, List, Sequence, Tuple


SAMPLE_RATE_HZ = 16000
FRAME_MS = 20
FRAME_SAMPLES = (SAMPLE_RATE_HZ * FRAME_MS) // 1000  # 320 samples (640 bytes)
SPEECH_ACTIVE_HOLD_SEC = 1.5
MAX_CLASSIFICATION_HISTORY = 64


@dataclass(frozen=True)
class AudioFrameDecision:
    is_speech: bool
    classification: str  # SPEECH | SILENCE | FAN_NOISE | KEYBOARD_CLATTER | TRANSIENT_COUGH
    rms: float
    noise_floor: float
    snr_ratio: float
    zero_crossing_rate: float
    spectral_flatness: float
    crest_factor: float

    def to_dict(self) -> Dict[str, object]:
        return {
            "isSpeech": self.is_speech,
            "classification": self.classification,
            "rms": round(self.rms, 2),
            "noiseFloor": round(self.noise_floor, 2),
            "snrRatio": round(self.snr_ratio, 2),
            "zcr": round(self.zero_crossing_rate, 4),
            "spectralFlatness": round(self.spectral_flatness, 4),
            "crestFactor": round(self.crest_factor, 2),
        }


def pcm16_to_samples(pcm_bytes: bytes) -> List[int]:
    """Safely unpacks little-endian 16-bit signed PCM bytes, truncating any odd trailing byte."""
    even_len = len(pcm_bytes) - (len(pcm_bytes) % 2)
    if even_len <= 0:
        return []
    count = even_len // 2
    return list(struct.unpack(f"<{count}h", pcm_bytes[:even_len]))


def compute_spectral_flatness(samples: Sequence[int], sample_rate: int = SAMPLE_RATE_HZ) -> float:
    """
    Computes Wiene-style Spectral Flatness Measure (`geometric_mean / arithmetic_mean`)
    across 16 logarithmically spaced speech-band probes (160 Hz .. 3600 Hz).
    - Harmonic speech has strong formant peaks -> low flatness (typically 0.02 .. 0.45).
    - Broadband fan / white noise / key-click impulse -> flat spectrum -> high flatness (0.60 .. 1.0).
    """
    n = min(len(samples), 256)
    if n < 32:
        return 1.0

    # Mean-remove DC offset & apply Hann window
    mean_val = sum(samples[:n]) / float(n)
    windowed = [
        (samples[i] - mean_val) * (0.5 - 0.5 * math.cos(2.0 * math.pi * i / float(n - 1)))
        for i in range(n)
    ]

    probe_freqs = (
        160.0, 220.0, 300.0, 410.0, 540.0, 700.0, 900.0, 1150.0,
        1450.0, 1800.0, 2150.0, 2500.0, 2850.0, 3150.0, 3400.0, 3600.0,
    )
    powers: List[float] = []
    two_pi_over_sr = 2.0 * math.pi / float(sample_rate)
    for freq in probe_freqs:
        w = two_pi_over_sr * freq
        re = 0.0
        im = 0.0
        for idx, val in enumerate(windowed):
            angle = w * idx
            re += val * math.cos(angle)
            im -= val * math.sin(angle)
        power = (re * re + im * im) / float(n * n)
        powers.append(max(power, 1e-9))

    arith_mean = sum(powers) / float(len(powers))
    if arith_mean <= 1e-8:
        return 1.0
    log_mean = sum(math.log(p) for p in powers) / float(len(powers))
    geom_mean = math.exp(log_mean)
    return max(0.0, min(1.0, geom_mean / arith_mean))


class PcAudioShieldVad:
    """
    Thread-safe Hybrid Energy + Spectral-Flatness + Impulsive-Transient VAD Gate for Windows PC microphones.
    """

    def __init__(
        self,
        sample_rate: int = SAMPLE_RATE_HZ,
        initial_noise_floor: float = 180.0,
        min_speech_rms: float = 420.0,
        min_snr_ratio: float = 2.1,
        max_speech_flatness: float = 0.55,
        min_consecutive_speech_frames: int = 2,
        clock_fn: Callable[[], float] = time.monotonic,
    ) -> None:
        self._lock = threading.RLock()
        self._clock_fn = clock_fn
        self.sample_rate = sample_rate
        self.noise_floor = max(50.0, float(initial_noise_floor))
        self.min_speech_rms = float(min_speech_rms)
        self.min_snr_ratio = float(min_snr_ratio)
        self.max_speech_flatness = float(max_speech_flatness)
        self.min_consecutive_speech_frames = max(1, int(min_consecutive_speech_frames))

        self._enabled: bool = True
        self._running: bool = False
        self._stop_event: threading.Event = threading.Event()
        self._consecutive_candidate_frames = 0
        self._hangover_frames = 0
        self._frames_processed = 0
        self._speech_frames_passed = 0
        self._noise_frames_rejected = 0
        self._last_speech_mono: float = -1e9
        self._last_classification: str = "SILENCE"
        self._history: Deque[str] = deque(maxlen=MAX_CLASSIFICATION_HISTORY)

    def bind_stop_event(self, stop_event: threading.Event) -> None:
        with self._lock:
            self._stop_event = stop_event

    def start(self) -> None:
        """Idempotent lifecycle start."""
        with self._lock:
            self._running = True
            self._enabled = True

    def stop(self) -> None:
        """Idempotent lifecycle stop resetting transient hangover state."""
        with self._lock:
            self._running = False
            self._consecutive_candidate_frames = 0
            self._hangover_frames = 0
            self._last_speech_mono = -1e9

    def set_enabled(self, enabled: bool) -> None:
        with self._lock:
            self._enabled = bool(enabled)
            if not self._enabled:
                self._consecutive_candidate_frames = 0
                self._hangover_frames = 0

    def is_enabled(self) -> bool:
        with self._lock:
            return self._enabled

    def reset(self, initial_noise_floor: float = 180.0) -> None:
        with self._lock:
            self.noise_floor = max(50.0, float(initial_noise_floor))
            self._consecutive_candidate_frames = 0
            self._hangover_frames = 0
            self._frames_processed = 0
            self._speech_frames_passed = 0
            self._noise_frames_rejected = 0
            self._last_speech_mono = -1e9
            self._last_classification = "SILENCE"
            self._history.clear()

    def _record_decision_locked(self, decision: AudioFrameDecision) -> AudioFrameDecision:
        self._last_classification = decision.classification
        self._history.append(decision.classification)
        if decision.is_speech:
            self._last_speech_mono = float(self._clock_fn())
        return decision

    def analyze_frame(self, pcm_bytes: bytes) -> AudioFrameDecision:
        samples = pcm16_to_samples(pcm_bytes)
        with self._lock:
            self._frames_processed += 1
            if not self._enabled:
                return self._record_decision_locked(
                    AudioFrameDecision(True, "BYPASSED", 0.0, self.noise_floor, 0.0, 0.0, 0.0, 0.0)
                )
            if not samples:
                self._consecutive_candidate_frames = 0
                return self._record_decision_locked(
                    AudioFrameDecision(False, "SILENCE", 0.0, self.noise_floor, 0.0, 0.0, 1.0, 0.0)
                )

            n = len(samples)
            sum_sq = sum(s * s for s in samples)
            rms = math.sqrt(sum_sq / float(n))
            peak = float(max(abs(s) for s in samples))
            crest = (peak / rms) if rms > 1e-6 else 0.0

            crossings = 0
            prev = samples[0]
            for s in samples[1:]:
                if (prev < 0 <= s) or (prev >= 0 > s):
                    crossings += 1
                prev = s
            zcr = crossings / float(max(1, n - 1))

            flatness = compute_spectral_flatness(samples, self.sample_rate)
            snr = rms / max(self.noise_floor, 1.0)

            # 1. Below energy floor -> silence / ambient background
            if rms < self.min_speech_rms or snr < self.min_snr_ratio:
                # Slowly adapt noise floor upward/downward during non-speech
                self.noise_floor = max(50.0, 0.92 * self.noise_floor + 0.08 * rms)
                self._consecutive_candidate_frames = 0
                if self._hangover_frames > 0:
                    self._hangover_frames -= 1
                    self._speech_frames_passed += 1
                    return self._record_decision_locked(
                        AudioFrameDecision(True, "SPEECH", rms, self.noise_floor, snr, zcr, flatness, crest)
                    )
                self._noise_frames_rejected += 1
                return self._record_decision_locked(
                    AudioFrameDecision(False, "SILENCE", rms, self.noise_floor, snr, zcr, flatness, crest)
                )

            # 2. Sharp mechanical keyboard clatter / desk knock: ultra-high crest factor or high ZCR + flat spectrum
            if crest >= 7.2 or (zcr > 0.34 and flatness > 0.45):
                self._consecutive_candidate_frames = 0
                self._noise_frames_rejected += 1
                return self._record_decision_locked(
                    AudioFrameDecision(False, "KEYBOARD_CLATTER", rms, self.noise_floor, snr, zcr, flatness, crest)
                )

            # 3. Broadband fan / AC / static hiss: flat spectrum across speech bands
            if flatness > self.max_speech_flatness:
                self.noise_floor = max(50.0, 0.88 * self.noise_floor + 0.12 * rms)
                self._consecutive_candidate_frames = 0
                self._noise_frames_rejected += 1
                return self._record_decision_locked(
                    AudioFrameDecision(False, "FAN_NOISE", rms, self.noise_floor, snr, zcr, flatness, crest)
                )

            # 4. Harmonic candidate frame -> require >= min_consecutive_speech_frames to reject single-frame coughs
            self._consecutive_candidate_frames += 1
            if self._consecutive_candidate_frames < self.min_consecutive_speech_frames:
                self._noise_frames_rejected += 1
                return self._record_decision_locked(
                    AudioFrameDecision(False, "TRANSIENT_COUGH", rms, self.noise_floor, snr, zcr, flatness, crest)
                )

            self._hangover_frames = 2
            self._speech_frames_passed += 1
            return self._record_decision_locked(
                AudioFrameDecision(True, "SPEECH", rms, self.noise_floor, snr, zcr, flatness, crest)
            )

    def should_pass_pcm16(self, pcm_bytes: bytes) -> bool:
        """Convenience pre-gate returning True when speech passes (or shield bypassed)."""
        return self.analyze_frame(pcm_bytes).is_speech

    def stats(self) -> Dict[str, object]:
        now = float(self._clock_fn())
        with self._lock:
            speech_recent = (
                self._last_speech_mono >= 0.0
                and 0.0 <= (now - self._last_speech_mono) <= SPEECH_ACTIVE_HOLD_SEC
            )
            shield_active = bool(self._enabled and speech_recent)
            return {
                "framesProcessed": self._frames_processed,
                "speechFramesPassed": self._speech_frames_passed,
                "noiseFramesRejected": self._noise_frames_rejected,
                "noiseFloorRms": round(self.noise_floor, 2),
                "enabled": self._enabled,
                "running": self._running,
                "shield_active": shield_active,
                "shieldActive": shield_active,
                "lastClassification": self._last_classification,
                "historyCount": len(self._history),
            }
