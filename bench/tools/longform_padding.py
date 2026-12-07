"""Experiment: does adding context around VAD segments change long-form WER?

Silero VAD cuts segments tightly at speech onset/offset. Some models drop the first or last
word in that case. This runs VAD + ASR on the first N synthetic meetings with padding 0 s and
PAD s (audio from the recording itself, not silence) and writes
results/asr_longform_padding.json.

Run: .venv/bin/python tools/longform_padding.py [models...]
"""

import json
import sys
import time
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from offbench import config as C  # noqa: E402
from offbench.asr import LONGFORM_MEETINGS, Recognizer, _vad_segments  # noqa: E402
from offbench.data import load_meetings  # noqa: E402
from offbench.metrics import wer_cer  # noqa: E402

PADS = [0.0, 0.3]


def main():
    models = sys.argv[1:] or ["canary-180m-flash-int8", "fastconformer-de-large-int8",
                              "parakeet-tdt-0.6b-v3-int8"]
    path = C.RESULTS_DIR / "asr_longform_padding.json"
    out = json.loads(path.read_text()) if path.exists() else {}  # merge with earlier runs
    meetings = load_meetings()[:LONGFORM_MEETINGS]
    audio = [sf.read(C.BENCH_DIR / m["wav"], dtype="float32")[0] for m in meetings]
    segs = [_vad_segments(y, C.NUM_THREADS) for y in audio]
    for name in models:
        rec = Recognizer(name, C.NUM_THREADS)
        out[name] = {}
        for pad in PADS:
            refs, hyps, t = [], [], 0.0
            for mt, y, ss in zip(meetings, audio, segs):
                parts = []
                for start, x in ss:
                    a = max(0, int((start - pad) * C.SAMPLE_RATE))
                    b = min(len(y), int((start + pad) * C.SAMPLE_RATE) + len(x))
                    t0 = time.perf_counter()
                    parts.append(rec(np.ascontiguousarray(y[a:b])))
                    t += time.perf_counter() - t0
                refs.append(" ".join(sg["text"] for sg in mt["segments"]))
                hyps.append(" ".join(parts))
            m = wer_cer(refs, hyps)
            m["decode_sec"] = t
            out[name][str(pad)] = m
            print(f"{name} pad={pad}: WER={m['wer']:.4f} (S={m['substitutions']} D={m['deletions']} "
                  f"I={m['insertions']})", flush=True)
    path.write_text(json.dumps(out, indent=1))


if __name__ == "__main__":
    main()
