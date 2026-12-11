"""Does noise reduction for phone recordings help or hurt the transcription? (2026-12-11, E-031)

Compares FastConformer DE (the app's default model) on the same sentences without processing, with the app's own
enhancer (`AudioEnhancer` in shared/core/audio, ported here 1:1 in numpy: high-pass, spectral noise reduction,
level) and with RNNoise (pyrnnoise, 48 kHz, for comparison only).

Conditions (all FLEURS de test sentences of the base set, synthetic, seed fixed):
  clean      read speech close to the microphone (should not get worse)
  room15     the room set of conv.py (reverberation, office hum and murmur, 15 dB SNR)
  fan5       clean speech plus pink noise (ventilation, projector) at 5 dB SNR
  fan0_far   room reverberation plus pink noise at 0 dB SNR, 20 dB quieter (speaker far from the phone)

    .venv/bin/python tools/denoise_eval.py [--limit N]
Needs: run.py prepare-data, prepare-conv; pip install pyrnnoise scipy (not in requirements: only for this test).
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from offbench import config as C  # noqa: E402
from offbench.asr import Recognizer  # noqa: E402
from offbench.conv import _pink, _room_ir, load_conv_manifest  # noqa: E402
from offbench.data import load_asr_manifest  # noqa: E402
from offbench.metrics import wer_cer  # noqa: E402


class Enhancer:
    """Same algorithm and constants as AudioEnhancer.kt (keep in sync)."""

    FFT = 512
    HOP = 256
    BINS = FFT // 2 + 1
    SUB_WINDOWS = 8
    SUB_FRAMES = 12  # 8 x 12 frames x 16 ms = 1.5 s minimum search
    MIN_BIAS = 1.5
    PRIOR_SMOOTHING = 0.98
    POWER_SMOOTHING = 0.8
    SILENCE = 1e-9  # -90 dBFS

    def __init__(self, rate=16000, max_reduction_db=6.0, level=True):
        self.rate = rate
        self.gmin = 10 ** (-max_reduction_db / 20)
        self.level = level
        n = np.arange(self.FFT)
        self.window = np.sqrt(0.5 - 0.5 * np.cos(2 * np.pi * n / self.FFT))  # sqrt periodic Hann
        # 2nd order Butterworth high-pass at 80 Hz (RBJ biquad)
        w0 = 2 * np.pi * 80 / rate
        alpha = np.sin(w0) / (2 * np.sqrt(0.5))
        cw = np.cos(w0)
        a0 = 1 + alpha
        self.b = np.array([(1 + cw) / 2, -(1 + cw), (1 + cw) / 2]) / a0
        self.a = np.array([a0, -2 * cw, 1 - alpha]) / a0
        self.z = [0.0, 0.0]

    def highpass(self, x):
        b0, b1, b2 = self.b
        _, a1, a2 = self.a
        z1, z2 = self.z
        y = np.empty_like(x)
        for i, v in enumerate(x):
            out = b0 * v + z1
            z1 = b1 * v - a1 * out + z2
            z2 = b2 * v - a2 * out
            y[i] = out
        self.z = [z1, z2]
        return y

    def process_file(self, x: np.ndarray) -> np.ndarray:
        x = self.highpass(x.astype(np.float64))
        n = len(x)
        pad = np.concatenate([np.zeros(self.HOP), x, np.zeros(self.FFT)])
        out = np.zeros(len(pad))
        smoothed = None
        noise = None
        sub_min = np.full((self.SUB_WINDOWS, self.BINS), np.inf)
        current = np.full(self.BINS, np.inf)
        frame_in_sub = 0
        sub_index = 0
        g_prev2_gamma = None
        for start in range(0, len(pad) - self.FFT + 1, self.HOP):
            frame = pad[start:start + self.FFT] * self.window
            spec = np.fft.rfft(frame)
            if np.sum(frame * frame) / self.FFT < self.SILENCE:  # digital silence: keep the estimates
                out[start:start + self.FFT] += np.fft.irfft(spec * self.gmin) * self.window
                continue
            p = spec.real ** 2 + spec.imag ** 2 + 1e-12
            smoothed = p if smoothed is None else self.POWER_SMOOTHING * smoothed + (1 - self.POWER_SMOOTHING) * p
            current = np.minimum(current, smoothed)
            sub_min[sub_index] = np.minimum(sub_min[sub_index], smoothed) if frame_in_sub else smoothed
            frame_in_sub += 1
            if frame_in_sub == self.SUB_FRAMES:
                frame_in_sub = 0
                sub_index = (sub_index + 1) % self.SUB_WINDOWS
            noise = self.MIN_BIAS * np.min(np.where(np.isfinite(sub_min), sub_min, np.inf), axis=0)
            gamma = p / noise
            if g_prev2_gamma is None:
                xi = np.maximum(gamma - 1, 0)
            else:
                xi = self.PRIOR_SMOOTHING * g_prev2_gamma + (1 - self.PRIOR_SMOOTHING) * np.maximum(gamma - 1, 0)
            xi = np.maximum(xi, 1e-3)
            g = np.maximum(xi / (1 + xi), self.gmin)
            g_prev2_gamma = g * g * gamma
            y = np.fft.irfft(spec * g) * self.window
            out[start:start + self.FFT] += y
        y = out[self.HOP:self.HOP + n]
        if self.level:
            y = self._level(y)
        return y.astype(np.float32)

    def _level(self, y):
        """Slow gain towards -23 dBFS speech level, +18 dB at most, never louder than -1 dBFS peaks."""
        block = self.HOP  # 16 ms, the hops of the output
        per_s = self.rate / block
        target = 10 ** (-23 / 20)
        max_gain = 10 ** (18 / 20)
        peak_limit = 10 ** (-1 / 20)
        floor_rise = 10 ** (3 / 10 / per_s)
        gain_rise = 10 ** (1 / 20 / per_s)
        speech = -1.0
        floor = -1.0
        gain = 1.0
        out = np.empty_like(y)
        for s in range(0, len(y), block):
            b = y[s:s + block].astype(np.float32).astype(np.float64)
            power = float(np.sum(b * b)) / len(b) + 1e-12
            if power < self.SILENCE:
                pass
            elif floor < 0:
                floor = power
            elif power > floor:
                floor = min(power, floor * floor_rise)
            else:
                floor = 0.9 * floor + 0.1 * power
            if power > 4 * floor and power > 1e-7:  # speech: 6 dB over the floor, above -70 dBFS
                speech = power if speech < 0 else 0.995 * speech + 0.005 * power
            want = 1.0 if speech < 0 else min(max_gain, max(1.0, np.sqrt(target * target / speech)))
            want = min(want, peak_limit / (float(np.max(np.abs(b))) + 1e-12))
            # down at once, up by at most 1 dB per second
            gain = want if want < gain else min(want, gain * gain_rise)
            out[s:s + block] = b * gain
        return out


def rnnoise(x: np.ndarray) -> np.ndarray:
    from pyrnnoise.rnnoise import FRAME_SIZE, create, destroy, process_frame
    from scipy.signal import resample_poly

    up = resample_poly(x, 3, 1)
    pcm = np.clip(up * 32768, -32768, 32767).astype(np.int16)
    st = create()
    out = []
    for s in range(0, len(pcm) - FRAME_SIZE + 1, FRAME_SIZE):
        y, _ = process_frame(st, pcm[s:s + FRAME_SIZE])
        out.append(np.asarray(y).reshape(-1))
    destroy(st)
    y = np.concatenate(out).astype(np.float32) / 32768 if out else np.zeros(0, np.float32)
    y = resample_poly(y, 1, 3).astype(np.float32)
    return np.pad(y, (0, max(0, len(x) - len(y))))[: len(x)]


def conditions(limit):
    base = [it for it in load_asr_manifest() if it["corpus"] == "fleurs"][:limit]
    room = {it["id"]: it for it in load_conv_manifest() if it["corpus"] == "fleurs_room"}
    rng = np.random.default_rng(C.SEED + 31)
    for it in base:
        x, _ = sf.read(C.BENCH_DIR / it["wav"], dtype="float32")
        r, _ = sf.read(C.BENCH_DIR / room[it["id"].replace("fleurs_", "fleursroom_", 1)]["wav"], dtype="float32")
        p_s = np.mean(x ** 2)
        pink = _pink(len(x), rng)
        fan = x + pink * np.sqrt(p_s / (np.mean(pink ** 2) * 10 ** (5 / 10)))
        wet = np.convolve(x, _room_ir(rng))[: len(x)]
        pink = _pink(len(x), rng)
        far = wet + pink * np.sqrt(np.mean(wet ** 2) / np.mean(pink ** 2))
        far *= 10 ** (-46 / 20) / (np.sqrt(np.mean(far ** 2)) + 1e-9)
        yield it["ref"], {"clean": x, "room15": r, "fan5": fan.astype(np.float32), "fan0_far": far.astype(np.float32)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=None)
    ap.add_argument("--variants", nargs="*", default=None)
    ap.add_argument("--conditions", nargs="*", default=None)
    ap.add_argument("--out", default=str(C.BENCH_DIR / "results" / "denoise" / "summary.json"))
    a = ap.parse_args()
    rec = Recognizer("fastconformer-de-large-int8", C.NUM_THREADS)
    variants = {
        "aus": lambda x: x,
        "offscribe_6db": lambda x: Enhancer().process_file(x),  # the app (DEFAULT_REDUCTION_DB)
        "offscribe_12db": lambda x: Enhancer(max_reduction_db=12).process_file(x),
        "offscribe_12db_ohne_pegel": lambda x: Enhancer(max_reduction_db=12, level=False).process_file(x),
        "rnnoise": rnnoise,
    }
    if a.variants:
        variants = {k: v for k, v in variants.items() if k in a.variants}
    refs: list[str] = []
    hyps: dict[tuple[str, str], list[str]] = {}
    for i, (ref, conds) in enumerate(conditions(a.limit)):
        refs.append(ref)
        for cname, x in conds.items():
            if a.conditions and cname not in a.conditions:
                continue
            for vname, f in variants.items():
                hyps.setdefault((cname, vname), []).append(rec(np.ascontiguousarray(f(x), dtype=np.float32)))
        print(f"{i + 1} ", end="", flush=True)
    print()
    result = {}
    for (cname, vname), h in hyps.items():
        result.setdefault(cname, {})[vname] = round(100 * wer_cer(refs, h)["wer"], 1)
    Path(a.out).parent.mkdir(parents=True, exist_ok=True)
    Path(a.out).write_text(json.dumps({"n": len(refs), "wer_percent": result}, indent=1), encoding="utf-8")
    print(json.dumps(result, indent=1))


if __name__ == "__main__":
    main()
