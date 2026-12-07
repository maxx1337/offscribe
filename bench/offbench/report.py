"""Collect results/*.json into results/summary.json and results/summary.md."""

from __future__ import annotations

import json
import platform

from . import config as C

ASR_DIR = C.RESULTS_DIR / "asr"
DIAR_DIR = C.RESULTS_DIR / "diarization"


def _pct(x):
    return "–" if x is None else f"{100 * x:.1f} %"


def _mb(b):
    return f"{b / 1e6:.0f}"


def _bootstrap_wer(per_utt: list[dict], n: int = 2000) -> list[float]:
    """95 % bootstrap interval of the corpus WER (resampling utterances, fixed seed)."""
    import jiwer
    import numpy as np

    rows = [u for u in per_utt if u["ref_norm"]]
    err = np.array([sum(getattr(o, k) for k in ("substitutions", "deletions", "insertions"))
                    for o in (jiwer.process_words(u["ref_norm"], u["hyp_norm"]) for u in rows)])
    words = np.array([len(u["ref_norm"].split()) for u in rows])
    rng = np.random.default_rng(C.SEED)
    idx = rng.integers(0, len(rows), size=(n, len(rows)))
    w = err[idx].sum(1) / words[idx].sum(1)
    return [float(np.percentile(w, 2.5)), float(np.percentile(w, 97.5))]


def _env() -> dict:
    import sherpa_onnx

    cpu = "?"
    try:
        for line in open("/proc/cpuinfo"):
            if line.startswith("model name"):
                cpu = line.split(":", 1)[1].strip()
                break
    except OSError:
        pass
    return {"python": platform.python_version(), "platform": platform.platform(), "cpu": cpu,
            "sherpa_onnx": getattr(sherpa_onnx, "__version__", "?"),
            "onnxruntime": getattr(sherpa_onnx, "onnxruntime_version", "?"),
            "num_threads": C.NUM_THREADS}


def write() -> None:
    asr, per_utt = {}, {}
    for p in sorted(ASR_DIR.glob("*.json")):
        if p.name.endswith(".failed.json"):
            continue
        d = json.loads(p.read_text())
        per_utt[d["model"]] = d.pop("per_utterance")
        d["overall"]["wer_ci95"] = _bootstrap_wer(per_utt[d["model"]])
        asr[d["model"]] = d
    # models run on a subset only (--limit): compare all models on that same subset
    from .metrics import wer_cer
    n_full = max((len(v) for v in per_utt.values()), default=0)
    subset_cmp = {}
    for name, rows in per_utt.items():
        if len(rows) < n_full:
            ids = {u["id"] for u in rows}
            subset_cmp[name] = {
                m: wer_cer([u["ref"] for u in r if u["id"] in ids], [u["hyp"] for u in r if u["id"] in ids])["wer"]
                for m, r in per_utt.items()}
    diar = {}
    for p in sorted(DIAR_DIR.glob("*.json")):
        d = json.loads(p.read_text())
        for mode in d.get("identification", {}).values():
            mode.pop("trials", None)
        diar[d["embedding_model"]] = d
    data_summary = json.loads((C.BENCH_DIR / "manifests" / "data_summary.json").read_text())

    L = ["# Offscribe Benchmark – Ergebnisse (automatisch erzeugt)", "",
         "Erzeugt von `run.py report`. CPU-Zahlen dieses Rechners sind nur relative Hinweise, keine Handy-Werte.", ""]
    env = _env()
    L += [f"Umgebung: {env['cpu']}, {env['num_threads']} Threads, Python {env['python']}, "
          f"sherpa-onnx {env['sherpa_onnx']}, onnxruntime {env['onnxruntime']}", ""]
    a = data_summary["asr"]
    L += ["## Daten", "",
          f"- ASR: FLEURS de_de test {a['fleurs']['n']} Äußerungen ({a['fleurs']['hours'] * 60:.1f} min), "
          f"MLS german test {a['mls']['n']} Äußerungen ({a['mls']['hours'] * 60:.1f} min, {a['mls']['speakers']} Sprecher)",
          f"- Meetings: {data_summary['meetings']['n']} synthetische Meetings "
          f"({data_summary['meetings']['hours'] * 60:.1f} min), Sprecherpool {len(data_summary['meetings']['speaker_pool'])} MLS-Sprecher",
          ""]

    if asr:
        L += ["## ASR", "",
              "WER/CER nach gemeinsamer Normalisierung (Kleinschreibung, ohne Satzzeichen, Zahlen als Wörter, ß→ss). "
              "RTF = Rechenzeit / Audiodauer (kleiner = schneller). Long-form = Silero-VAD + ASR auf den ersten "
              "synthetischen Meetings.", "",
              "| Modell | Parameter | Größe (MB) | n | WER gesamt | 95 %-KI | WER FLEURS | WER MLS | CER | WER long-form | RTF | RTF long-form | Ladezeit (s) | Peak-RSS (MB) |",
              "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for name, d in sorted(asr.items(), key=lambda kv: kv[1]["overall"]["wer"]):
            o, bc = d["overall"], d["by_corpus"]
            lf = d.get("longform")
            L.append(f"| {name} | {C.ASR_MODELS[name]['params']} | {_mb(d['model_bytes'])} | {o['n']} | {_pct(o['wer'])} | "
                     f"{100 * o['wer_ci95'][0]:.1f}–{100 * o['wer_ci95'][1]:.1f} | "
                     f"{_pct(bc.get('fleurs', {}).get('wer'))} | {_pct(bc.get('mls', {}).get('wer'))} | {_pct(o['cer'])} | "
                     f"{_pct(lf['wer']) if lf else '–'} | {o['rtf']:.3f} | {('%.3f' % lf['rtf']) if lf else '–'} | "
                     f"{d['load_sec']:.1f} | {d['peak_rss_mb']:.0f} |")
        L.append("")
        for name, cmp in subset_cmp.items():
            L += [f"{name} lief nur auf {asr[name]['overall']['n']} Äußerungen (Rechenzeit). "
                  "WER aller Modelle auf genau dieser Teilmenge: "
                  + ", ".join(f"{m} {100 * w:.1f} %" for m, w in sorted(cmp.items(), key=lambda kv: kv[1])), ""]
        pad_file = C.RESULTS_DIR / "asr_longform_padding.json"
        if pad_file.exists():
            pad = json.loads(pad_file.read_text())
            L += ["Long-form mit Kontext um die VAD-Segmente (`tools/longform_padding.py`), WER (Löschungen):", ""]
            for m, v in pad.items():
                L.append("- " + m + ": " + ", ".join(
                    f"±{float(k):.1f} s → {100 * r['wer']:.1f} % (D={r['deletions']})" for k, r in v.items()))
            L.append("")

    if diar:
        L += ["## Diarisierung", "",
              "pyannote segmentation-3.0 (int8) + Embedding-Modell + sherpa-onnx FastClustering. DER mit Collar ±0,25 s, "
              "Referenz = Sprecherbeiträge ohne Lesepausen (Silero-VAD auf der sauberen Einzelaufnahme). "
              "Cluster-Schwelle auf den Dev-Meetings (erste Hälfte) gewählt; Test = zweite Hälfte.", "",
              "| Embedding | Größe (MB) | Schwelle | DER Dev | DER Test | DER Test ohne Collar | DER Test, Ref. ganze Beiträge | DER Test (Sprecherzahl bekannt) | Sprecherzahl exakt (Test) | RTF Diarisierung |",
              "|---|---|---|---|---|---|---|---|---|---|"]
        for name, d in sorted(diar.items(), key=lambda kv: kv[1]["der_selected"]["test"]["der"]):
            s = d["der_selected"]
            L.append(f"| {name} | {_mb(d['embedding_bytes'])} | {d['selected_cluster_threshold']} | {_pct(s['dev']['der'])} | "
                     f"{_pct(s['test']['der'])} | {_pct(s['test']['der_nocollar'])} | {_pct(s['test'].get('der_full_turn_ref'))} | "
                     f"{_pct(d['der_oracle_num_speakers']['test']['der'])} | {_pct(s['test']['speaker_count_exact'])} | {d['diarization_rtf']:.3f} |")
        L += ["", "### Sprecherverifikation und Wiedererkennung", "",
              "EER: alle Paare von Referenz-Sprecherbeiträgen (ganze Beiträge bzw. 3-s-Ausschnitte). "
              "Wiedererkennung: Meetings nacheinander, Abgleich gegen die Datenbank aus den vorherigen Meetings; "
              "Genauigkeit = richtig zugeordnet oder richtig als neu erkannt. Schwelle = Mitte des Bereichs mit bester Genauigkeit.", "",
              "| Embedding | EER ganz | EER 3 s | ID Oracle (Schwelle) | ID nur 3 s je Sprecher (Schwelle) | ID Pipeline | Schwelle (Bereich) Pipeline | FA / FR Pipeline | Versuche (bekannt/neu) |",
              "|---|---|---|---|---|---|---|---|---|"]
        for name, d in sorted(diar.items(), key=lambda kv: kv[1]["verification"]["crop_3s"]["eer"]):
            v = d["verification"]
            o, p = d["identification"]["oracle"], d["identification"]["pipeline"]
            o3 = d["identification"]["oracle_3s"]
            r = p["recommended"]
            L.append(f"| {name} | {_pct(v['full_turn']['eer'])} | {_pct(v['crop_3s']['eer'])} | "
                     f"{_pct(o['best_accuracy'])} ({o['recommended']['threshold']:.2f}) | "
                     f"{_pct(o3['best_accuracy'])} ({o3['recommended']['threshold']:.2f}) | "
                     f"{_pct(p['best_accuracy'])} | {r['threshold']:.2f} "
                     f"({p['best_threshold_range'][0]:.2f}–{p['best_threshold_range'][1]:.2f}) | "
                     f"{r['false_accepts']} / {r['false_rejects']} | {p['n_known']}/{p['n_new']} |")
        L.append("")
        # threshold sweep of each model (pipeline) at a few points
        L += ["### Schwellen-Sweep Wiedererkennung (Pipeline)", "",
              "Genauigkeit / Falschzuordnungen (FA) / fälschlich 'neu' (FR) je Schwelle.", ""]
        ths = [0.4, 0.5, 0.6, 0.7, 0.8, 0.9]
        L += ["| Embedding | " + " | ".join(f"{t:.1f}" for t in ths) + " |", "|---" * (len(ths) + 1) + "|"]
        for mode, label in (("pipeline", "Pipeline"), ("oracle_3s", "nur 3 s")):
            for name, d in diar.items():
                sw = {round(r["threshold"], 2): r for r in d["identification"][mode]["sweep"]}
                cells = [f"{100 * sw[t]['accuracy']:.0f} % / {sw[t]['false_accepts']} / {sw[t]['false_rejects']}" for t in ths]
                L.append(f"| {name} ({label}) | " + " | ".join(cells) + " |")
        L.append("")

    md = "\n".join(L) + "\n"
    (C.RESULTS_DIR / "summary.md").write_text(md, encoding="utf-8")
    (C.RESULTS_DIR / "summary.json").write_text(
        json.dumps({"environment": env, "data": data_summary, "asr": asr, "diarization": diar},
                   indent=1, ensure_ascii=False, default=float), encoding="utf-8")
    print(md)
