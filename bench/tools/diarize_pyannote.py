#!/usr/bin/env python3
"""pyannote community-1 (pyannote.audio 4, CPU) on the room test sets, for comparison with the app's pipeline.

Runs in its own venv (torch, pyannote.audio >= 4), not in bench/.venv:

    python3.12 -m venv ~/venv-pa && ~/venv-pa/bin/pip install "pyannote.audio>=4" soundfile
    .venv/bin/python -m offbench.diarize_room export-items
    ~/venv-pa/bin/python tools/diarize_pyannote.py [--out results/diarization/hyp_community1.json]
    .venv/bin/python -m offbench.diarize_room score results/diarization/hyp_community1.json

Model: pyannote-community/speaker-diarization-community-1 (ungated mirror by pyannote, CC-BY-4.0, same file hashes as
pyannote/speaker-diarization-community-1), fixed revision below. Audio stays local; pyannote's telemetry is switched off.
"""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

BENCH = Path(__file__).resolve().parent.parent
REPO = "pyannote-community/speaker-diarization-community-1"
REVISION = "8a527374977391da736e0daaef26855d949d9685"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--items", default=str(BENCH / ".cache" / "diarize_room_items.json"))
    ap.add_argument("--out", default=str(BENCH / "results" / "diarization" / "hyp_community1.json"))
    ap.add_argument("--threads", type=int, default=4)
    args = ap.parse_args()

    import os

    os.environ["PYANNOTE_METRICS_ENABLED"] = "false"  # pyannote.audio 4 telemetry: off
    import soundfile as sf
    import torch
    from pyannote.audio import Pipeline

    torch.set_num_threads(args.threads)
    pipe = Pipeline.from_pretrained(REPO, revision=REVISION)
    # Batching only changes speed, not the result (default 1 is very slow on a CPU).
    pipe.embedding_batch_size = 32
    pipe._segmentation.batch_size = 32
    items = json.loads(Path(args.items).read_text())
    out_path = Path(args.out)
    hyps = json.loads(out_path.read_text()) if out_path.exists() else {}
    timing = hyps.pop("_seconds", {})
    for variant in ("room", "callhome", "clean"):
        its = items[variant]
        for it in its:
            key = f"{variant}/{it['id']}"
            if key in hyps:
                continue
            y, sr = sf.read(it["wav"], dtype="float32")
            t = time.perf_counter()
            res = pipe({"waveform": torch.from_numpy(y).unsqueeze(0), "sample_rate": sr})
            dt = time.perf_counter() - t
            ann = getattr(res, "speaker_diarization", res)
            hyps[key] = [[seg.start, seg.end, str(spk)] for seg, _, spk in ann.itertracks(yield_label=True)]
            timing[key] = [dt, len(y) / sr]
            print(f"{key}: {len({h[2] for h in hyps[key]})} Sprecher (Referenz {it['n_ref']}), RTF {dt / (len(y) / sr):.3f}",
                  flush=True)
            out_path.write_text(json.dumps({**hyps, "_seconds": timing}))
    total = sum(d for d, _ in timing.values()) / sum(a for _, a in timing.values())
    print(f"RTF gesamt {total:.3f}")


if __name__ == "__main__":
    main()
