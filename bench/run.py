#!/usr/bin/env python3
"""Offscribe offline speech benchmark. Usage: see bench/README.md.

  .venv/bin/python run.py download            # datasets + models (pinned revisions)
  .venv/bin/python run.py prepare-data        # ASR subset + synthetic meetings
  .venv/bin/python run.py asr [--models ...]  # WER / RTF / RSS per model
  .venv/bin/python run.py diarize             # DER + recurring-speaker identification
  .venv/bin/python run.py report              # results/*.json -> results/summary.md
  .venv/bin/python run.py diarize-real --data DIR   # speaker models on real recordings (docs/sprecher-benchmark.md)
  .venv/bin/python run.py report-real --data DIR
  .venv/bin/python run.py all
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from offbench import config as C  # noqa: E402


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    sub.add_parser("download")
    sub.add_parser("prepare-data")
    sub.add_parser("prepare-conv", help="second ASR set: VoxPopuli + FLEURS in a synthetic room")

    a = sub.add_parser("asr")
    a.add_argument("--models", nargs="*", default=list(C.ASR_MODELS), choices=list(C.ASR_MODELS))
    a.add_argument("--threads", type=int, default=C.NUM_THREADS)
    a.add_argument("--limit", type=int, default=None, help="only the first N utterances (smoke test)")
    a.add_argument("--longform", type=int, default=None, help="number of meetings for long-form ASR")
    a.add_argument("--set", dest="test_set", choices=["base", "conv"], default="base",
                   help="base: FLEURS + MLS (+ long-form); conv: VoxPopuli + FLEURS im Raum (prepare-conv)")

    w = sub.add_parser("asr-worker")  # internal
    w.add_argument("--model", required=True)
    w.add_argument("--threads", type=int, required=True)
    w.add_argument("--limit", type=int, default=None)
    w.add_argument("--longform", type=int, default=0)
    w.add_argument("--out", required=True)
    w.add_argument("--set", dest="test_set", choices=["base", "conv"], default="base")

    d = sub.add_parser("diarize")
    d.add_argument("--embeddings", nargs="*", default=list(C.EMBEDDING_BASELINE),
                   choices=list(C.EMBEDDING_MODELS))
    d.add_argument("--threads", type=int, default=C.NUM_THREADS)

    r = sub.add_parser("diarize-real", help="speaker models on real recordings with reference labels")
    r.add_argument("--data", required=True, help="folder with <id>.wav + <id>.rttm (see docs/sprecher-benchmark.md)")
    r.add_argument("--embeddings", nargs="*", default=list(C.EMBEDDING_MODELS), choices=list(C.EMBEDDING_MODELS))
    r.add_argument("--segmentations", nargs="*", default=[C.SEGMENTATION_DEFAULT],
                   choices=list(C.SEGMENTATION_MODELS))
    r.add_argument("--threads", type=int, default=C.NUM_THREADS)
    r.add_argument("--chunk-seconds", type=float, default=600, help="app mode chunk length (app: 600)")
    r.add_argument("--no-probe", action="store_true", help="skip the speed/memory measurement")

    p = sub.add_parser("diarize-real-probe")  # internal
    p.add_argument("--segmentation", required=True)
    p.add_argument("--embedding", required=True)
    p.add_argument("--threshold", type=float, required=True)
    p.add_argument("--wav", required=True)
    p.add_argument("--seconds", type=float, required=True)
    p.add_argument("--threads", type=int, required=True)

    rr = sub.add_parser("report-real")
    rr.add_argument("--data", required=True)

    sub.add_parser("report")
    sub.add_parser("report-conv", help="table for the second ASR set (results/asr_conv/summary.md)")
    sub.add_parser("all")

    args = ap.parse_args()

    if args.cmd in ("download", "all"):
        from offbench import download
        download.download_datasets()
        download.download_models()
    if args.cmd in ("prepare-data", "all"):
        from offbench import data
        data.prepare()
    if args.cmd == "prepare-conv":
        from offbench import conv
        conv.prepare_conv()
    if args.cmd in ("asr", "all"):
        from offbench import asr
        models = getattr(args, "models", list(C.ASR_MODELS))
        threads = getattr(args, "threads", C.NUM_THREADS)
        lf = getattr(args, "longform", None)
        test_set = getattr(args, "test_set", "base")
        asr.run(models, threads, getattr(args, "limit", None),
                0 if test_set == "conv" else (asr.LONGFORM_MEETINGS if lf is None else lf), test_set)
    if args.cmd == "asr-worker":
        from offbench import asr
        asr.worker_main(args.model, args.threads, args.limit, args.longform, args.out, args.test_set)
    if args.cmd in ("diarize", "all"):
        from offbench import diarize
        diarize.run(getattr(args, "embeddings", list(C.EMBEDDING_BASELINE)),
                    getattr(args, "threads", C.NUM_THREADS))
    if args.cmd == "diarize-real":
        from offbench import diarize_real
        diarize_real.run(args.data, args.segmentations, args.embeddings, args.threads, args.chunk_seconds,
                         not args.no_probe)
    if args.cmd == "diarize-real-probe":
        from offbench import diarize_real
        diarize_real.probe_main(args.segmentation, args.embedding, args.threshold, args.wav, args.seconds,
                                args.threads)
    if args.cmd == "report-real":
        from offbench import report_real
        report_real.write(args.data)
    if args.cmd == "report-conv":
        from offbench import report_conv
        report_conv.write()
    if args.cmd in ("report", "all"):
        from offbench import report
        report.write()


if __name__ == "__main__":
    main()
