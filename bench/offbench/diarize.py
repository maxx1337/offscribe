"""Diarization (pyannote segmentation-3.0 + speaker embedding + clustering, all sherpa-onnx)
and recurring-speaker identification across synthetic meetings.

Protocol (per embedding model):
 1. DER for several clustering thresholds. The threshold is chosen on the "dev" meetings
    (first half) and reported separately on the "test" meetings (second half).
    Also DER with the oracle number of speakers (upper bound for the clustering step).
 2. Speaker-verification EER on reference segments (full turns and 3-s crops).
 3. Recurring speakers: meetings are processed in order. Each speaker cluster of meeting k
    is compared to the speaker database built from meetings 1..k-1 (cosine similarity to
    the centroid of each enrolled speaker). Decision: best match if score >= threshold,
    else "new speaker". After each meeting the clusters are enrolled under their true
    identity (simulates the user confirming the assignment, see roadmap Phase 3).
    Runs in two modes: "oracle" (clusters = reference speaker turns) and "pipeline"
    (clusters = diarization output at the dev-selected threshold).
"""

from __future__ import annotations

import json
import multiprocessing as mp
import time
from collections import defaultdict

import numpy as np
import soundfile as sf

from . import config as C
from .data import load_meetings
from .download import embedding_path, segmentation_path
from .metrics import der, eer, l2norm

DIAR_RESULTS = C.RESULTS_DIR / "diarization"
CLUSTER_THRESHOLDS = [0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 0.95]
PARALLEL_JOBS = 4
ID_THRESHOLDS = [round(float(x), 2) for x in np.arange(0.0, 1.0001, 0.01)]
MIN_CLUSTER_SPEECH_SEC = 3.0  # shorter clusters are not used for identification
CROP_SEC = 3.0


def _diarizer(emb_model: str, threads: int, threshold: float, num_clusters: int = -1,
              seg_model: str = C.SEGMENTATION_DEFAULT):
    import sherpa_onnx as so

    cfg = so.OfflineSpeakerDiarizationConfig(
        segmentation=so.OfflineSpeakerSegmentationModelConfig(
            pyannote=so.OfflineSpeakerSegmentationPyannoteModelConfig(model=str(segmentation_path(seg_model))),
            num_threads=threads),
        embedding=so.SpeakerEmbeddingExtractorConfig(model=str(embedding_path(emb_model)), num_threads=threads),
        clustering=so.FastClusteringConfig(num_clusters=num_clusters, threshold=threshold),
        min_duration_on=0.3,
        min_duration_off=0.5,
    )
    assert cfg.validate(), "invalid diarization config"
    return so.OfflineSpeakerDiarization(cfg)


def _extractor(emb_model: str, threads: int):
    import sherpa_onnx as so

    cfg = so.SpeakerEmbeddingExtractorConfig(model=str(embedding_path(emb_model)), num_threads=threads)
    assert cfg.validate()
    return so.SpeakerEmbeddingExtractor(cfg)


def _embed(ext, x: np.ndarray) -> np.ndarray:
    s = ext.create_stream()
    s.accept_waveform(C.SAMPLE_RATE, x)
    s.input_finished()
    return np.array(ext.compute(s), dtype=np.float32)


def _ref(mt, vad_refined: bool = True) -> list[tuple[float, float, str]]:
    """Reference turns. Default: VAD-refined (reading pauses inside a turn are not speech)."""
    if vad_refined:
        return [(s, e, sg["speaker"]) for sg in mt["segments"] for s, e in sg["speech"]]
    return [(sg["start"], sg["end"], sg["speaker"]) for sg in mt["segments"]]


_WORKER_CACHE: dict = {}


def _diar_job(job):
    emb_model, th, k, i = job
    key = (emb_model, th, k)
    if key not in _WORKER_CACHE:
        _WORKER_CACHE.clear()
        _WORKER_CACHE[key] = _diarizer(emb_model, 1, th if th is not None else 0.5, num_clusters=k)
    mt = load_meetings()[i]
    y = sf.read(C.BENCH_DIR / mt["wav"], dtype="float32")[0]
    return _run_diar(_WORKER_CACHE[key], y)[0]


def _run_diar(sd, y) -> tuple[list[tuple[float, float, str]], float]:
    t = time.perf_counter()
    res = sd.process(y).sort_by_start_time()
    dt = time.perf_counter() - t
    return [(r.start, r.end, f"c{r.speaker}") for r in res], dt


def _aggregate_der(rows: list[dict]) -> dict:
    tot = sum(r["ref_seconds"] for r in rows)
    out = {k: sum(r[k] * r["ref_seconds"] for r in rows) / tot
           for k in ("der", "miss", "false_alarm", "confusion")}
    out["der_nocollar"] = sum(r["der_nocollar"] * r["ref_seconds"] for r in rows) / tot
    if "der_full_turn_ref" in rows[0]:
        tf = sum(r["ref_seconds_full"] for r in rows)
        out["der_full_turn_ref"] = sum(r["der_full_turn_ref"] * r["ref_seconds_full"] for r in rows) / tf
    out["speaker_count_exact"] = sum(r["n_hyp_speakers"] == r["n_ref_speakers"] for r in rows) / len(rows)
    out["n_meetings"] = len(rows)
    return out


def _cluster_label(ref, hyp_segs) -> tuple[str, float]:
    """True speaker of a hypothesis cluster = reference speaker with most overlap."""
    ov = defaultdict(float)
    for hs, he, _ in hyp_segs:
        for rs, re_, rk in ref:
            ov[rk] += max(0.0, min(he, re_) - max(hs, rs))
    if not ov:
        return "?", 0.0
    k = max(ov, key=ov.get)
    return k, ov[k]


def _id_trials(meetings_clusters: list[list[dict]]) -> list[dict]:
    """meetings_clusters[k] = [{"label": true_spk, "emb": vec}, ...] in meeting order."""
    db: dict[str, list[np.ndarray]] = {}
    trials = []
    for k, clusters in enumerate(meetings_clusters):
        cents = {s: l2norm(np.mean(v, 0)) for s, v in db.items()}
        for c in clusters:
            e = l2norm(c["emb"])
            scores = {s: float(np.dot(e, v)) for s, v in cents.items()}
            best = max(scores, key=scores.get) if scores else None
            trials.append({"meeting": k + 1, "true": c["label"], "known": c["label"] in db,
                           "best": best, "score": scores[best] if best else -1.0,
                           "true_score": scores.get(c["label"])})
        for c in clusters:  # enrol after the meeting (user confirmation)
            db.setdefault(c["label"], []).append(l2norm(c["emb"]))
    return trials


def _sweep(trials: list[dict]) -> dict:
    ev = [t for t in trials if t["meeting"] > 1]  # first meeting: database is empty
    n = len(ev)
    n_known = sum(t["known"] for t in ev)
    rows = []
    for th in ID_THRESHOLDS:
        correct = fa = fr = fa_new = fa_wrong = 0
        for t in ev:
            accept = t["best"] is not None and t["score"] >= th
            if accept:
                if t["known"] and t["best"] == t["true"]:
                    correct += 1
                else:
                    fa += 1
                    if t["known"]:
                        fa_wrong += 1
                    else:
                        fa_new += 1
            else:
                if t["known"]:
                    fr += 1
                else:
                    correct += 1
        rows.append({"threshold": th, "accuracy": correct / n, "false_accepts": fa,
                     "fa_new_as_known": fa_new, "fa_wrong_known": fa_wrong, "false_rejects": fr,
                     "fa_rate": fa / n, "fr_rate": fr / n_known if n_known else 0.0})
    best_acc = max(r["accuracy"] for r in rows)
    best = [r for r in rows if r["accuracy"] == best_acc]
    # recommendation: middle of the best-accuracy plateau
    rec = best[len(best) // 2]
    zero_fa = [r for r in rows if r["false_accepts"] == 0]
    return {
        "n_trials": n, "n_known": n_known, "n_new": n - n_known,
        "best_accuracy": best_acc,
        "best_threshold_range": [best[0]["threshold"], best[-1]["threshold"]],
        "recommended": rec,
        "lowest_zero_fa": zero_fa[0] if zero_fa else None,
        "closed_set_top1": (sum(t["best"] == t["true"] for t in ev if t["known"]) / n_known) if n_known else None,
        "sweep": rows,
    }


def _verification(ext, meetings, ys) -> dict:
    embs, labs, embs3, labs3 = [], [], [], []
    t_total, a_total = 0.0, 0.0
    for mt, y in zip(meetings, ys):
        for sg in mt["segments"]:
            x = y[int(sg["start"] * C.SAMPLE_RATE):int(sg["end"] * C.SAMPLE_RATE)]
            t = time.perf_counter()
            embs.append(_embed(ext, x))
            t_total += time.perf_counter() - t
            a_total += len(x) / C.SAMPLE_RATE
            labs.append(sg["speaker"])
            mid = len(x) // 2
            h = int(CROP_SEC * C.SAMPLE_RATE / 2)
            embs3.append(_embed(ext, x[max(0, mid - h):mid + h]))
            labs3.append(sg["speaker"])
    out = {"embed_rtf": t_total / a_total, "n_segments": len(embs)}
    for key, E, L in (("full_turn", embs, labs), ("crop_3s", embs3, labs3)):
        E = l2norm(np.stack(E))
        S = E @ E.T
        iu = np.triu_indices(len(E), 1)
        L = np.array(L)
        same = (L[:, None] == L[None, :])[iu].astype(int)
        e, th = eer(S[iu], same)
        out[key] = {"eer": e, "eer_threshold": th, "n_target": int(same.sum()),
                    "n_nontarget": int((1 - same).sum())}
    return out


def evaluate(emb_model: str, threads: int) -> dict:
    meetings = load_meetings()
    ys = [sf.read(C.BENCH_DIR / m["wav"], dtype="float32")[0] for m in meetings]
    half = len(meetings) // 2
    res = {"embedding_model": emb_model, "embedding_file": C.EMBEDDING_MODELS[emb_model]["file"],
           "embedding_bytes": embedding_path(emb_model).stat().st_size,
           "segmentation_bytes": segmentation_path().stat().st_size,
           "num_threads": threads, "dev_meetings": [m["id"] for m in meetings[:half]],
           "test_meetings": [m["id"] for m in meetings[half:]]}

    # 1. DER sweep (parallel, 1 thread per process; timing is measured separately below)
    jobs = [(emb_model, th, -1, i) for th in CLUSTER_THRESHOLDS for i in range(len(meetings))]
    jobs += [(emb_model, None, len(mt["speakers"]), i) for i, mt in enumerate(meetings)]
    # per-job cache of hypotheses (deterministic), so extending the sweep only runs new jobs
    cache = C.CACHE_DIR / "diar_hyps" / f"{emb_model}.jobs.json"
    stored = json.loads(cache.read_text()) if cache.exists() else {}
    todo = [j for j in jobs if json.dumps(j) not in stored]
    if todo:
        with mp.get_context("fork").Pool(PARALLEL_JOBS) as pool:
            for j, h in zip(todo, pool.map(_diar_job, todo, chunksize=1)):
                stored[json.dumps(j)] = h
        cache.parent.mkdir(parents=True, exist_ok=True)
        cache.write_text(json.dumps(stored))
    outs = [[tuple(x) for x in stored[json.dumps(j)]] for j in jobs]
    hyp_of = {(j[1], j[2], j[3]): h for j, h in zip(jobs, outs)}

    def score(hyps):
        rows = []
        for mt, hyp in zip(meetings, hyps):
            ref = _ref(mt)
            d = der(ref, hyp, collar=0.25)
            d["der_nocollar"] = der(ref, hyp, collar=0.0)["der"]
            full = der(_ref(mt, vad_refined=False), hyp, collar=0.25)
            d["der_full_turn_ref"], d["ref_seconds_full"] = full["der"], full["ref_seconds"]
            d["meeting"] = mt["id"]
            rows.append(d)
        return rows

    per_th, hyps_by_th = {}, {}
    for th in CLUSTER_THRESHOLDS:
        hyps_by_th[th] = [hyp_of[(th, -1, i)] for i in range(len(meetings))]
        per_th[th] = score(hyps_by_th[th])
        print(f"[{emb_model}] th={th} DER dev={_aggregate_der(per_th[th][:half])['der']:.4f} "
              f"test={_aggregate_der(per_th[th][half:])['der']:.4f}", flush=True)
    sweep = [{"threshold": th, "dev": _aggregate_der(rows[:half]), "test": _aggregate_der(rows[half:]),
              "all": _aggregate_der(rows)} for th, rows in per_th.items()]
    best_th = min(sweep, key=lambda s: (s["dev"]["der"], s["threshold"]))["threshold"]
    res["der_sweep"] = sweep
    res["selected_cluster_threshold"] = best_th
    res["der_selected"] = next(s for s in sweep if s["threshold"] == best_th)
    res["der_per_meeting"] = [{k: v for k, v in r.items() if k != "mapping"} for r in per_th[best_th]]
    rows = score([hyp_of[(None, len(mt["speakers"]), i)] for i, mt in enumerate(meetings)])
    res["der_oracle_num_speakers"] = {"dev": _aggregate_der(rows[:half]),
                                      "test": _aggregate_der(rows[half:]), "all": _aggregate_der(rows)}

    # timing: test meetings, selected threshold, one process with `threads` threads
    sd = _diarizer(emb_model, threads, best_th)
    _run_diar(sd, ys[half][: 10 * C.SAMPLE_RATE])  # warm-up
    t_sum = a_sum = 0.0
    for mt, y in zip(meetings[half:], ys[half:]):
        _, dt = _run_diar(sd, y)
        t_sum += dt
        a_sum += mt["duration"]
    res["diarization_rtf"] = t_sum / a_sum
    print(f"[{emb_model}] selected th={best_th} RTF={res['diarization_rtf']:.3f}", flush=True)

    # 2. verification EER
    ext = _extractor(emb_model, threads)
    res["verification"] = _verification(ext, meetings, ys)
    print(f"[{emb_model}] EER full={res['verification']['full_turn']['eer']:.4f} "
          f"3s={res['verification']['crop_3s']['eer']:.4f}", flush=True)

    # 3. recurring speaker identification
    oracle_clusters = []
    for mt, y in zip(meetings, ys):
        cl = []
        for spk in mt["speakers"]:
            es = [_embed(ext, y[int(s["start"] * C.SAMPLE_RATE):int(s["end"] * C.SAMPLE_RATE)])
                  for s in mt["segments"] if s["speaker"] == spk]
            cl.append({"label": spk, "emb": np.mean([l2norm(e) for e in es], 0)})
        oracle_clusters.append(cl)
    # stress test: only CROP_SEC of speech per speaker and meeting (brief participants)
    short_clusters = []
    for mt, y in zip(meetings, ys):
        cl = []
        for spk in mt["speakers"]:
            sg = next(s for s in mt["segments"] if s["speaker"] == spk)
            x = y[int(sg["start"] * C.SAMPLE_RATE):int(sg["end"] * C.SAMPLE_RATE)]
            mid, h = len(x) // 2, int(CROP_SEC * C.SAMPLE_RATE / 2)
            cl.append({"label": spk, "emb": l2norm(_embed(ext, x[max(0, mid - h):mid + h]))})
        short_clusters.append(cl)
    pipe_clusters, skipped = [], 0
    for mt, y, hyp in zip(meetings, ys, hyps_by_th[best_th]):
        ref = _ref(mt)
        by_c = defaultdict(list)
        for s, e, c in hyp:
            by_c[c].append((s, e, c))
        cl = []
        for c, segs in by_c.items():
            speech = sum(e - s for s, e, _ in segs)
            if speech < MIN_CLUSTER_SPEECH_SEC:
                skipped += 1
                continue
            es, ws = [], []
            for s, e, _ in segs:
                if e - s < 0.5:
                    continue
                es.append(l2norm(_embed(ext, y[int(s * C.SAMPLE_RATE):int(e * C.SAMPLE_RATE)])))
                ws.append(e - s)
            if not es:
                skipped += 1
                continue
            label, _ = _cluster_label(ref, segs)
            cl.append({"label": label, "emb": np.average(es, axis=0, weights=ws)})
        pipe_clusters.append(cl)
    res["identification"] = {}
    for mode, clusters in (("oracle", oracle_clusters), ("oracle_3s", short_clusters),
                           ("pipeline", pipe_clusters)):
        trials = _id_trials(clusters)
        s = _sweep(trials)
        s["trials"] = trials
        res["identification"][mode] = s
        r = s["recommended"]
        print(f"[{emb_model}] ID {mode}: acc={s['best_accuracy']:.3f} at th={r['threshold']} "
              f"range={[float(x) for x in s['best_threshold_range']]} n={s['n_trials']}", flush=True)
    res["identification"]["pipeline"]["skipped_short_clusters"] = skipped
    return res


def run(emb_models: list[str], threads: int) -> None:
    DIAR_RESULTS.mkdir(parents=True, exist_ok=True)
    for name in emb_models:
        res = evaluate(name, threads)
        with open(DIAR_RESULTS / f"{name}.json", "w") as f:
            json.dump(res, f, indent=1, default=float)
