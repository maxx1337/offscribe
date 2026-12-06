#!/usr/bin/env python3
"""Offscribe offline speech benchmark. Usage: see bench/README.md.

  .venv/bin/python run.py download            # datasets + models (pinned revisions)
  .venv/bin/python run.py prepare-data        # ASR subset + synthetic meetings
  .venv/bin/python run.py asr [--models ...]  # WER / RTF / RSS per model
  .venv/bin/python run.py diarize             # DER + recurring-speaker identification
  .venv/bin/python run.py report              # results/*.json -> results/summary.md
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

    a = sub.add_parser("asr")
    a.add_argument("--models", nargs="*", default=list(C.ASR_MODELS), choices=list(C.ASR_MODELS))
    a.add_argument("--threads", type=int, default=C.NUM_THREADS)
    a.add_argument("--limit", type=int, default=None, help="only the first N utterances (smoke test)")
    a.add_argument("--longform", type=int, default=None, help="number of meetings for long-form ASR")

    w = sub.add_parser("asr-worker")  # internal
    w.add_argument("--model", required=True)
    w.add_argument("--threads", type=int, required=True)
    w.add_argument("--limit", type=int, default=None)
    w.add_argument("--longform", type=int, default=0)
    w.add_argument("--out", required=True)

    d = sub.add_parser("diarize")
    d.add_argument("--embeddings", nargs="*", default=list(C.EMBEDDING_MODELS),
                   choices=list(C.EMBEDDING_MODELS))
    d.add_argument("--threads", type=int, default=C.NUM_THREADS)

    sub.add_parser("report")
    sub.add_parser("all")

    args = ap.parse_args()

    if args.cmd in ("download", "all"):
        from offbench import download
        download.download_datasets()
        download.download_models()
    if args.cmd in ("prepare-data", "all"):
        from offbench import data
        data.prepare()
    if args.cmd in ("asr", "all"):
        from offbench import asr
        models = getattr(args, "models", list(C.ASR_MODELS))
        threads = getattr(args, "threads", C.NUM_THREADS)
        lf = getattr(args, "longform", None)
        asr.run(models, threads, getattr(args, "limit", None),
                asr.LONGFORM_MEETINGS if lf is None else lf)
    if args.cmd == "asr-worker":
        from offbench import asr
        asr.worker_main(args.model, args.threads, args.limit, args.longform, args.out)
    if args.cmd in ("diarize", "all"):
        from offbench import diarize
        diarize.run(getattr(args, "embeddings", list(C.EMBEDDING_MODELS)),
                    getattr(args, "threads", C.NUM_THREADS))
    if args.cmd in ("report", "all"):
        from offbench import report
        report.write()


if __name__ == "__main__":
    main()
