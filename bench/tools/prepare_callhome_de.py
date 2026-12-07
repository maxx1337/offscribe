#!/usr/bin/env python3
"""Real German conversations for the speaker benchmark: CallHome German (TalkBank remaster on HF).

The calls are stereo, one side of the telephone line per channel (> 40 dB apart, checked on call 4002).
Reference = Silero VAD per channel, speaker = "<call>_A" / "<call>_B". The mono mix (mean of both channels) is
what the diarization sees. Caveats: a side can have several people (CallHome: family calls), the VAD reference is
not hand-made (unconfirmed), 8 kHz telephone band upsampled to 16 kHz. Every call has other speakers, so the
recurring-speaker test does not apply.

Licence CC-BY-NC-SA-4.0: only for evaluation; the output folder lies in bench/.cache (gitignored).

    .venv/bin/python tools/prepare_callhome_de.py [--calls 8] [--minutes 6] [--offset 3] [--out DIR]
    .venv/bin/python run.py diarize-real --data .cache/real-src/callhome_de
"""

from __future__ import annotations

import argparse
import io
import json
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from offbench import config as C  # noqa: E402
from offbench.download import _get, vad_path  # noqa: E402
from offbench.realdata import to_16k_mono, write_rttm  # noqa: E402


def speech_regions(x: np.ndarray) -> list[tuple[float, float]]:
    import sherpa_onnx as so

    cfg = so.VadModelConfig()
    cfg.silero_vad.model = str(vad_path())
    cfg.silero_vad.threshold = 0.5
    cfg.silero_vad.min_silence_duration = 0.3
    cfg.silero_vad.min_speech_duration = 0.25
    cfg.silero_vad.max_speech_duration = 60.0
    cfg.sample_rate = C.SAMPLE_RATE
    cfg.num_threads = 1
    vad = so.VoiceActivityDetector(cfg, buffer_size_in_seconds=x.size / C.SAMPLE_RATE + 10)
    win = cfg.silero_vad.window_size
    out = []

    def drain():
        while not vad.empty():
            f = vad.front
            out.append((f.start / C.SAMPLE_RATE, (f.start + len(f.samples)) / C.SAMPLE_RATE))
            vad.pop()

    for i in range(0, len(x), win):
        vad.accept_waveform(x[i:i + win])
        drain()
    vad.flush()
    drain()
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--calls", type=int, default=8)
    ap.add_argument("--minutes", type=float, default=6.0, help="excerpt length per call (0 = whole call)")
    ap.add_argument("--offset", type=float, default=3.0, help="excerpt start in minutes")
    ap.add_argument("--out", default=str(C.CACHE_DIR / "real-src" / "callhome_de"))
    args = ap.parse_args()

    import pyarrow.parquet as pq

    d = C.CALLHOME_DE
    path = _get(d["repo"], d["files"][0], d["revision"], "dataset", C.DATA_DIR / "callhome_de")
    pf = pq.ParquetFile(path)
    ids = pf.read(columns=["call_id"]).column("call_id").to_pylist()
    rng = np.random.default_rng(C.SEED)
    pick = sorted(rng.choice(len(ids), size=min(args.calls, len(ids)), replace=False).tolist())
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    order = []
    for g in range(pf.num_row_groups):
        t = pf.read_row_group(g, columns=["audio", "call_id"])
        base = sum(pf.metadata.row_group(i).num_rows for i in range(g))
        for j in range(t.num_rows):
            if base + j not in pick:
                continue
            cid = t.column("call_id")[j].as_py()
            y, sr = sf.read(io.BytesIO(t.column("audio")[j].as_py()["bytes"]), dtype="float32", always_2d=True)
            if y.shape[1] != 2:
                print(f"  {cid}: {y.shape[1]} Kanäle, übersprungen")
                continue
            a = int(args.offset * 60 * sr)
            if a >= len(y) - 60 * sr:
                print(f"  {cid}: kürzer als {args.offset:g} min + 1 min, übersprungen")
                continue
            b = len(y) if args.minutes <= 0 else min(len(y), a + int(args.minutes * 60 * sr))
            y = y[a:b]
            chans = [to_16k_mono(y[:, c], sr) for c in range(2)]
            ref = [(s, e, f"{cid}_{'AB'[c]}") for c in range(2) for s, e in speech_regions(chans[c])]
            if not ref:
                print(f"  {cid}: keine Sprache im Ausschnitt, übersprungen")
                continue
            rid = f"callhome_de_{cid}"
            sf.write(out / f"{rid}.wav", (chans[0] + chans[1]) / 2, C.SAMPLE_RATE, subtype="PCM_16")
            write_rttm(out / f"{rid}.rttm", rid, ref)
            both = sum(max(0.0, min(e1, e2) - max(s1, s2)) for s1, e1, k1 in ref for s2, e2, k2 in ref if k1 < k2)
            sp = {k: sum(e - s for s, e, kk in ref if kk == k) for k in {r[2] for r in ref}}
            print(f"  {rid}: {len(chans[0]) / C.SAMPLE_RATE / 60:.1f} min, Sprache "
                  + ", ".join(f"{k} {v:.0f} s" for k, v in sorted(sp.items())) + f", Überlappung {both:.0f} s",
                  flush=True)
            order.append(rid)
    (out / "dataset.json").write_text(json.dumps({
        "name": "callhome_de", "order": order,
        "note": f"CallHome Deutsch ({d['repo']}@{d['revision'][:8]}, {d['license']}), "
                + (f"Ausschnitt {args.offset:g}–{args.offset + args.minutes:g} min" if args.minutes > 0
                   else f"ab {args.offset:g} min bis Ende")
                + ", Referenz: Silero VAD je Kanal",
    }, indent=1, ensure_ascii=False))
    print(f"{len(order)} Gespräche in {out}")


if __name__ == "__main__":
    main()
