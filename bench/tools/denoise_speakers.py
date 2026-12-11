"""Do voiceprints still match when phone recordings are noise-reduced? (2026-12-11, E-031)

Own voice and older recordings are raw; new phone recordings go through `AudioEnhancer` (numpy port in
denoise_eval.py). CAM++ (the app's speaker model) on the MLS utterances of the base set:
enrolment = clean utterance (like the own voice, close to the phone), test = another utterance in the
synthetic room with ventilation noise (reverberation, pink noise at 5 dB SNR), raw or enhanced.
Reports the EER of both and how far the same-speaker scores move.

    .venv/bin/python tools/denoise_speakers.py
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from denoise_eval import Enhancer  # noqa: E402
from offbench import config as C  # noqa: E402
from offbench.conv import _pink, _room_ir  # noqa: E402
from offbench.data import load_asr_manifest  # noqa: E402
from offbench.diarize import _extractor  # noqa: E402
from offbench.metrics import eer, l2norm  # noqa: E402


def main():
    ex = _extractor("3dspeaker-campplus-zh_en-advanced", C.NUM_THREADS)

    def emb(x):
        s = ex.create_stream()
        s.accept_waveform(C.SAMPLE_RATE, np.ascontiguousarray(x, dtype=np.float32))
        s.input_finished()
        return np.array(ex.compute(s))

    rng = np.random.default_rng(C.SEED + 32)
    items = [it for it in load_asr_manifest() if it["corpus"] == "mls"]
    clean, clean_enh, raw, enh, enh6, spk = [], [], [], [], [], []
    for it in items:
        x, _ = sf.read(C.BENCH_DIR / it["wav"], dtype="float32")
        wet = np.convolve(x, _room_ir(rng))[: len(x)]
        pink = _pink(len(x), rng)
        noisy = wet + pink * np.sqrt(np.mean(wet ** 2) / (np.mean(pink ** 2) * 10 ** (5 / 10)))
        noisy = noisy.astype(np.float32)
        clean.append(emb(x))
        clean_enh.append(emb(Enhancer(max_reduction_db=12).process_file(x)))
        raw.append(emb(noisy))
        enh.append(emb(Enhancer(max_reduction_db=12).process_file(noisy)))
        enh6.append(emb(Enhancer().process_file(noisy)))
        spk.append(it["speaker"])
    clean, clean_enh, raw, enh, enh6 = (l2norm(np.array(v)) for v in (clean, clean_enh, raw, enh, enh6))
    n = len(spk)
    pairs = [(i, j) for i in range(n) for j in range(n) if i != j]
    labels = np.array([int(spk[i] == spk[j]) for i, j in pairs])
    out = {"n_utterances": n, "n_speakers": len(set(spk)), "same_speaker_trials": int(labels.sum())}
    for name, enrol, test in (("raw", clean, raw), ("enhanced_12db", clean, enh), ("enhanced_6db", clean, enh6),
                              ("both_enhanced_12db", clean_enh, enh)):
        scores = np.array([enrol[i] @ test[j] for i, j in pairs])
        e, _ = eer(scores, labels)
        out[name] = {"eer_percent": round(100 * e, 2),
                     "same_speaker_mean": round(float(scores[labels == 1].mean()), 3),
                     "other_speaker_mean": round(float(scores[labels == 0].mean()), 3)}
    out["same_utterance_raw_vs_enhanced_12db"] = round(float(np.mean(np.sum(raw * enh, axis=1))), 3)
    path = C.BENCH_DIR / "results" / "denoise" / "speakers.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(out, indent=1), encoding="utf-8")
    print(json.dumps(out, indent=1))


if __name__ == "__main__":
    main()
