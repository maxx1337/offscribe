"""results/real/<name>/*.json -> results/real/<name>/summary.md (speaker-model comparison on real recordings)."""

from __future__ import annotations

import json
from pathlib import Path

from . import config as C
from .report import _env


def _p(x):
    return "–" if x is None else f"{100 * x:.1f} %".replace(".", ",")


def _f(x, n=2):
    return "–" if x is None else f"{x:.{n}f}".replace(".", ",")


def write(folder) -> Path:
    from . import realdata

    ds = realdata.load(folder)
    d = C.RESULTS_DIR / "real" / ds["name"]
    rows = [json.loads(p.read_text()) for p in sorted(d.glob("*__*.json"))]
    if not rows:
        raise SystemExit(f"Keine Ergebnisse in {d}; erst run.py diarize-real --data {folder}")
    rows.sort(key=lambda r: (r["cv"] or r["best"])["der"])
    recs = ds["recordings"]
    total = sum(r["duration"] for r in recs) / 60
    L = [f"# Sprechermodelle auf `{ds['name']}`", "",
         f"{len(recs)} Aufnahmen, " + f"{total:.1f}".replace(".", ",") + f" min, {len({k for r in recs for k in r['speakers']})} Sprecher. "
         + (ds["meta"].get("note") or ""), "",
         "DER mit Collar ±0,25 s, Überlappung zählt mit. **DER (CV)**: Cluster-Schwelle auf der einen Hälfte der "
         "Aufnahmen gewählt, auf der anderen gemessen (2-fach). **Beste**: beste Schwelle über alle (optimistisch). "
         "**Verw.**: Sprecherverwechslung bei bester Schwelle. **Sprecherzahl**: Anteil Aufnahmen mit richtiger Zahl. "
         "**RTF** und **Speicher**: die ersten 10 min (höchstens) der längsten Aufnahme in eigenem Prozess, Speicher = Spitzen-RSS über dem "
         "Python-Grundbedarf.", "",
         "| Segmentierung | Embedding | Größe | DER (CV) | DER beste (Schwelle) | Miss | FA | Verw. | ohne Collar "
         "| Sprecherzahl vorgegeben | Sprecherzahl richtig | EER | RTF | Speicher |",
         "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for r in rows:
        b, sp = r["best"], r.get("speed") or {}
        size = (r["embedding_bytes"] + r["segmentation_bytes"]) / 1e6
        L.append(f"| {r['segmentation_model']} | {r['embedding_model']} | {size:.0f} MB | "
                 f"{_p(r['cv']['der']) if r['cv'] else '–'} | {_p(b['der'])} ({_f(b['threshold'], 1)}) | "
                 f"{_p(b['miss'])} | {_p(b['false_alarm'])} | {_p(b['confusion'])} | {_p(b['der_nocollar'])} | "
                 f"{_p(r['oracle_num_speakers']['der'])} | {_p(b['speaker_count_exact'])} | "
                 f"{_p((r.get('verification') or {}).get('eer'))} | {_f(sp.get('rtf'), 3)} | "
                 f"{_f(sp.get('peak_rss_above_baseline_mb'), 0)} MB |")
    if any("chunked" in r for r in rows):
        r0 = next(r for r in rows if "chunked" in r)
        L += ["", f"## App-Modus: Stücke à {r0['chunk_seconds']:.0f} s, Sprecher über Stücke zusammengeführt", "",
              "Regel der App (`RecordingSpeakers`, Schwelle nach `RecognitionPolicy`, auf CAM++ abgestimmt). "
              "Gleiche Cluster-Schwelle wie „beste“.", "",
              "| Embedding | DER ganze Aufnahme | DER in Stücken | Verw. ganze | Verw. Stücke | Sprecherzahl richtig (Stücke) |",
              "|---|---|---|---|---|---|"]
        for r in rows:
            c = r.get("chunked")
            if c:
                L.append(f"| {r['segmentation_model']} / {r['embedding_model']} | {_p(c['whole']['der'])} | "
                         f"{_p(c['chunked']['der'])} | {_p(c['whole']['confusion'])} | "
                         f"{_p(c['chunked']['confusion'])} | {_p(c['chunked']['speaker_count_exact'])} |")
    if any("recurring" in r for r in rows):
        L += ["", "## Wiedererkennung über Aufnahmen", "",
              "Cluster jeder Aufnahme gegen die Sprecher der früheren Aufnahmen (richtige Namen nach jeder Aufnahme "
              "eingetragen). „App-Regel“ = dauerabhängige Schwelle von `RecognitionPolicy` (für CAM++ abgestimmt).", "",
              "| Embedding | Versuche | Genauigkeit beste | Schwellenbereich | App-Regel | Top-1 bekannte |",
              "|---|---|---|---|---|---|"]
        for r in rows:
            x = r.get("recurring")
            if x:
                lo, hi = x["best_threshold_range"]
                L.append(f"| {r['segmentation_model']} / {r['embedding_model']} | {x['n_trials']} | "
                         f"{_p(x['best_accuracy'])} | {_f(lo)}–{_f(hi)} | {_p(x['app_policy_accuracy'])} | "
                         f"{_p(x['closed_set_top1'])} |")
    L += ["", "## Je Aufnahme (DER bei bester Schwelle)", "",
          "| Embedding | " + " | ".join(x["id"] for x in recs) + " |", "|---|" + "---|" * len(recs)]
    for r in rows:
        by = {x["recording"]: x for x in r["per_recording"]}
        L.append(f"| {r['segmentation_model']} / {r['embedding_model']} | "
                 + " | ".join(_p(by[x["id"]]["der"]) if x["id"] in by else "–" for x in recs) + " |")
    env = _env()
    L += ["", f"Umgebung: {env['cpu']}, {env['platform']}, Python {env['python']}, "
              f"sherpa-onnx {env['sherpa_onnx']}, {C.NUM_THREADS} Threads.", ""]
    out = d / "summary.md"
    out.write_text("\n".join(L), encoding="utf-8")
    print(out)
    return out
