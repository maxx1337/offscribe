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
    asr = {}
    for p in sorted(ASR_DIR.glob("*.json")):
        if p.name.endswith(".failed.json"):
            continue
        d = json.loads(p.read_text())
        d.pop("per_utterance", None)
        asr[d["model"]] = d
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
              "| Modell | Parameter | Größe (MB) | WER gesamt | WER FLEURS | WER MLS | CER | WER long-form | RTF | RTF long-form | Ladezeit (s) | Peak-RSS (MB) |",
              "|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for name, d in sorted(asr.items(), key=lambda kv: kv[1]["overall"]["wer"]):
            o, bc = d["overall"], d["by_corpus"]
            lf = d.get("longform")
            L.append(f"| {name} | {C.ASR_MODELS[name]['params']} | {_mb(d['model_bytes'])} | {_pct(o['wer'])} | "
                     f"{_pct(bc.get('fleurs', {}).get('wer'))} | {_pct(bc.get('mls', {}).get('wer'))} | {_pct(o['cer'])} | "
                     f"{_pct(lf['wer']) if lf else '–'} | {o['rtf']:.3f} | {('%.3f' % lf['rtf']) if lf else '–'} | "
                     f"{d['load_sec']:.1f} | {d['peak_rss_mb']:.0f} |")
        L.append("")

    if diar:
        L += ["## Diarisierung", "",
              "pyannote segmentation-3.0 (int8) + Embedding-Modell + sherpa-onnx FastClustering. DER mit Collar ±0,25 s. "
              "Cluster-Schwelle auf den Dev-Meetings (erste Hälfte) gewählt; Test = zweite Hälfte.", "",
              "| Embedding | Größe (MB) | Schwelle | DER Dev | DER Test | DER Test ohne Collar | DER Test (Sprecherzahl bekannt) | Sprecherzahl exakt (Test) | RTF Diarisierung |",
              "|---|---|---|---|---|---|---|---|---|"]
        for name, d in sorted(diar.items(), key=lambda kv: kv[1]["der_selected"]["test"]["der"]):
            s = d["der_selected"]
            L.append(f"| {name} | {_mb(d['embedding_bytes'])} | {d['selected_cluster_threshold']} | {_pct(s['dev']['der'])} | "
                     f"{_pct(s['test']['der'])} | {_pct(s['test']['der_nocollar'])} | "
                     f"{_pct(d['der_oracle_num_speakers']['test']['der'])} | {_pct(s['test']['speaker_count_exact'])} | {s['rtf']:.3f} |")
        L += ["", "### Sprecherverifikation und Wiedererkennung", "",
              "EER: alle Paare von Referenz-Sprecherbeiträgen (ganze Beiträge bzw. 3-s-Ausschnitte). "
              "Wiedererkennung: Meetings nacheinander, Abgleich gegen die Datenbank aus den vorherigen Meetings; "
              "Genauigkeit = richtig zugeordnet oder richtig als neu erkannt. Schwelle = Mitte des Bereichs mit bester Genauigkeit.", "",
              "| Embedding | EER ganz | EER 3 s | ID-Genauigkeit Oracle | Schwelle Oracle | ID-Genauigkeit Pipeline | Schwelle (Bereich) Pipeline | FA / FR Pipeline | Versuche (bekannt/neu) |",
              "|---|---|---|---|---|---|---|---|---|"]
        for name, d in sorted(diar.items(), key=lambda kv: kv[1]["verification"]["crop_3s"]["eer"]):
            v = d["verification"]
            o, p = d["identification"]["oracle"], d["identification"]["pipeline"]
            r = p["recommended"]
            L.append(f"| {name} | {_pct(v['full_turn']['eer'])} | {_pct(v['crop_3s']['eer'])} | {_pct(o['best_accuracy'])} | "
                     f"{o['recommended']['threshold']:.2f} | {_pct(p['best_accuracy'])} | {r['threshold']:.2f} "
                     f"({p['best_threshold_range'][0]:.2f}–{p['best_threshold_range'][1]:.2f}) | "
                     f"{r['false_accepts']} / {r['false_rejects']} | {p['n_known']}/{p['n_new']} |")
        L.append("")
        # threshold sweep of each model (pipeline) at a few points
        L += ["### Schwellen-Sweep Wiedererkennung (Pipeline)", "",
              "Genauigkeit / Falschzuordnungen (FA) / fälschlich 'neu' (FR) je Schwelle.", ""]
        ths = [0.3, 0.4, 0.5, 0.6, 0.7, 0.8]
        L += ["| Embedding | " + " | ".join(f"{t:.1f}" for t in ths) + " |", "|---" * (len(ths) + 1) + "|"]
        for name, d in diar.items():
            sw = {round(r["threshold"], 2): r for r in d["identification"]["pipeline"]["sweep"]}
            cells = [f"{100 * sw[t]['accuracy']:.0f} % / {sw[t]['false_accepts']} / {sw[t]['false_rejects']}" for t in ths]
            L.append(f"| {name} | " + " | ".join(cells) + " |")
        L.append("")

    md = "\n".join(L) + "\n"
    (C.RESULTS_DIR / "summary.md").write_text(md, encoding="utf-8")
    (C.RESULTS_DIR / "summary.json").write_text(
        json.dumps({"environment": env, "data": data_summary, "asr": asr, "diarization": diar},
                   indent=1, ensure_ascii=False, default=float), encoding="utf-8")
    print(md)
