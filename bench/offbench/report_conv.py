"""Table for the second ASR set (conv.py): results/asr_conv/*.json -> results/asr_conv/summary.md."""

from __future__ import annotations

import json

from . import config as C
from .asr import CONV_RESULTS
from .report import _bootstrap_wer, _env, _mb, _pct


def write() -> None:
    rows = []
    for p in sorted(CONV_RESULTS.glob("*.json")):
        if p.name.endswith(".failed.json") or p.name == "summary.json":
            continue
        d = json.loads(p.read_text())
        per = d["per_utterance"]
        rows.append({
            "model": d["model"],
            "mb": d["model_bytes"],
            "wer": d["overall"]["wer"],
            "ci": _bootstrap_wer(per),
            "vox": d["by_corpus"].get("voxpopuli", {}).get("wer"),
            "room": d["by_corpus"].get("fleurs_room", {}).get("wer"),
            "rtf": d["overall"]["rtf"],
            "rss": d["peak_rss_mb"],
            "sz": sum(u["hyp"].count("ß") for u in per),
            "sz_ref": sum(u["ref"].count("ß") for u in per),
            "empty": sum(1 for u in per if not u["hyp"].strip()),
        })
    rows.sort(key=lambda r: r["wer"])
    lines = [
        "# ASR, zweites Testset: freie Rede und Besprechungsraum",
        "",
        "Erzeugt von `run.py report-conv` aus `results/asr_conv/*.json`. Daten: `offbench/conv.py` "
        "(VoxPopuli de test, 100 Äußerungen; FLEURS-Sätze des ersten Sets mit synthetischem Raum, 120 Äußerungen).",
        "",
        "| Modell | Größe (MB) | WER | 95-%-KI | WER VoxPopuli | WER FLEURS im Raum | RTF | Peak-RSS (MB) | „ß“ (Referenz) | leer |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for r in rows:
        lines.append(f"| {r['model']} | {_mb(r['mb'])} | {_pct(r['wer'])} | {100 * r['ci'][0]:.1f}–{100 * r['ci'][1]:.1f} | "
                     f"{_pct(r['vox'])} | {_pct(r['room'])} | {r['rtf']:.3f} | {r['rss']:.0f} | {r['sz']} ({r['sz_ref']}) | {r['empty']} |")
    env = _env()
    lines += ["", f"Umgebung: {env['cpu']}, {env['num_threads']} Threads, sherpa-onnx {env['sherpa_onnx']}, Python {env['python']}.", ""]
    (CONV_RESULTS / "summary.md").write_text("\n".join(lines), encoding="utf-8")
    print("\n".join(lines))
