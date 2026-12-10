#!/usr/bin/env python3
"""DiariZen (BUT-FIT, WavLM pruned + pyannote-style clustering) on the room test sets, for comparison only.

Weights are CC BY-NC 4.0 (code MIT): measured here, not shipped. Runs in its own venv (Python 3.11, torch 2.1.1,
the DiariZen repo and its pyannote-audio fork installed with `pip install -e`), not in bench/.venv:

    .venv/bin/python -m offbench.diarize_room export-items
    ~/venv-dz/bin/python tools/diarize_diarizen.py [--model BUT-FIT/diarizen-wavlm-base-s80-md]
    .venv/bin/python -m offbench.diarize_room score results/diarization/hyp_diarizen-base.json

Fixed model revisions below. Audio stays local.
"""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

BENCH = Path(__file__).resolve().parent.parent
REVISIONS = {
    "BUT-FIT/diarizen-wavlm-base-s80-md": "e73cd10d8ef421c896de4a21804850d298cfbef6",
    "BUT-FIT/diarizen-wavlm-large-s80-md": "6285693ddd5b38e8229acb93f864f3d04a82bee1",
}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="BUT-FIT/diarizen-wavlm-base-s80-md", choices=sorted(REVISIONS))
    ap.add_argument("--items", default=str(BENCH / ".cache" / "diarize_room_items.json"))
    ap.add_argument("--threads", type=int, default=4)
    args = ap.parse_args()
    short = "diarizen-base" if "base" in args.model else "diarizen-large"
    out_path = BENCH / "results" / "diarization" / f"hyp_{short}.json"

    import torch
    from huggingface_hub import HfApi
    from diarizen.pipelines.inference import DiariZenPipeline

    torch.set_num_threads(args.threads)
    # DiariZenPipeline.from_pretrained always loads the newest revision: check it is the measured one.
    sha = HfApi().model_info(args.model).sha
    if sha != REVISIONS[args.model]:
        raise SystemExit(f"{args.model} ist jetzt {sha}, gemessen wurde {REVISIONS[args.model]}")
    pipe = DiariZenPipeline.from_pretrained(args.model)
    items = json.loads(Path(args.items).read_text())
    hyps = json.loads(out_path.read_text()) if out_path.exists() else {}
    timing = hyps.pop("_seconds", {})
    import soundfile as sf

    for variant, its in items.items():
        for it in its:
            key = f"{variant}/{it['id']}"
            if key in hyps:
                continue
            seconds = sf.info(it["wav"]).duration
            t = time.perf_counter()
            ann = pipe(it["wav"])
            dt = time.perf_counter() - t
            hyps[key] = [[seg.start, seg.end, str(spk)] for seg, _, spk in ann.itertracks(yield_label=True)]
            timing[key] = [dt, seconds]
            print(f"{key}: {len({h[2] for h in hyps[key]})} Sprecher (Referenz {it['n_ref']}), RTF {dt / seconds:.3f}",
                  flush=True)
            out_path.write_text(json.dumps({**hyps, "_seconds": timing}))
    total = sum(d for d, _ in timing.values()) / sum(a for _, a in timing.values())
    print(f"RTF gesamt {total:.3f}")


if __name__ == "__main__":
    main()
