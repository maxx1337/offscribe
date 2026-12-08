"""Speaker-model comparison on real recordings with reference labels (folder format: realdata.py).

Per pair (segmentation model, embedding model):
 1. DER (with miss / false alarm / speaker confusion, collar 0.25 s and 0) for a sweep of clustering thresholds,
    whole recording in one go. Threshold chosen by 2-fold cross-validation over the recordings (even / odd),
    plus the optimistic best threshold and the oracle number of speakers.
 2. "App mode": recordings cut into chunks like the app (DiarizationSettings.CHUNK_SECONDS = 600) and merged
    with the app's rule (RecordingSpeakers + RecognitionPolicy, PR 11). Only differs from 1. for long recordings.
 3. Speaker verification EER on reference turns (no overlap, >= 1.5 s, cropped to 10 s).
 4. Recurring speakers across recordings (if names repeat): like diarize.py, plus the app's duration-dependent rule.
 5. Speed and memory in a fresh subprocess (`num_threads`, one at a time): RTF and peak RSS above the baseline
    of the interpreter for one app-sized chunk (first 10 min of the longest recording).

Accuracy runs use PARALLEL_JOBS processes with one thread each; timing is measured separately, so the machine
must be otherwise idle only during step 5.
"""

from __future__ import annotations

import json
import multiprocessing as mp
import os
import subprocess
import sys
import time
from collections import defaultdict

import numpy as np
import soundfile as sf

from . import config as C
from . import realdata
from .diarize import _cluster_label, _diarizer, _embed, _extractor, _sweep
from .download import embedding_path, segmentation_path
from .metrics import der, eer, l2norm

THRESHOLDS = [0.5, 0.6, 0.7, 0.8, 0.9, 0.95]
PARALLEL_JOBS = 4
CHUNK_SECONDS = 600  # DiarizationSettings.CHUNK_SECONDS
MIN_EMBED_SECONDS = 0.5  # DiarizationSettings.MIN_EMBEDDING_SECONDS
PROBE_SECONDS = 600
EER_MIN_SEC, EER_MAX_SEC, EER_PER_SPK = 1.5, 10.0, 40


# ---------------------------------------------------------------------------
# App rules, ported from shared/.../core/speakers (RecognitionPolicy.kt; Diarization.kt RecordingSpeakers from
# PR 11 "Sprechererkennung", E-012: across chunks the threshold uses the shorter of the two speech durations).
# Keep in sync.
# ---------------------------------------------------------------------------
def policy_threshold(speech: float) -> float | None:
    """RecognitionPolicy.threshold (tuned for CAM++ zh_en advanced)."""
    if np.isnan(speech) or speech < 2.0:
        return None
    if speech <= 3.0:
        return 0.45
    if speech >= 30.0:
        return 0.80
    t = (np.log(speech) - np.log(3.0)) / (np.log(30.0) - np.log(3.0))
    return 0.45 + t * (0.80 - 0.45)


def _cos(a, b) -> float:
    return float(np.dot(a, b) / (np.linalg.norm(a) * np.linalg.norm(b) + 1e-12))


class _Weighted:
    """ClusterEmbedding: duration-weighted mean of unit-length embeddings."""

    def __init__(self):
        self.sum, self.w = None, 0.0

    def add(self, e, sec):
        u = l2norm(np.asarray(e, np.float64))
        self.sum = u * sec if self.sum is None else self.sum + u * sec
        self.w += sec

    def result(self):
        return None if self.sum is None else self.sum / self.w


def merge_chunks(chunks: list[tuple[float, list[tuple[float, float, int]], dict]]) -> list[tuple[float, float, str]]:
    """RecordingSpeakers.add for each (offset, turns, embeddings) in order; returns turns with global labels."""
    glob: list[dict] = []
    out = []
    for off, turns, embs in chunks:
        local = defaultdict(list)
        for t in turns:
            local[t[2]].append(t)
        speech = {k: sum(e - s for s, e, _ in v) for k, v in local.items()}
        cands = []
        for k in local:
            e = embs.get(k)
            if e is None:
                continue
            for gi, g in enumerate(glob):
                ge = g["emb"].result() if g["emb"] else None
                if ge is None:
                    continue
                th = policy_threshold(min(speech[k], g["speech"]))
                if th is None:
                    continue
                sim = _cos(e, ge)
                if sim >= th:
                    cands.append((sim, k, gi))
        mapping, taken = {}, set()
        for sim, k, gi in sorted(cands, key=lambda c: -c[0]):
            if k in mapping or gi in taken:
                continue
            mapping[k] = gi
            taken.add(gi)
        for k in sorted(local):
            if k not in mapping:
                mapping[k] = len(glob)
                glob.append({"emb": None, "speech": 0.0})
        for k, ts in local.items():
            g = glob[mapping[k]]
            if k in embs:
                g["emb"] = g["emb"] or _Weighted()
                g["emb"].add(embs[k], speech[k])
            g["speech"] += speech[k]
            out += [(off + s, off + e, f"g{mapping[k]}") for s, e, _ in ts]
    return sorted(out)


def _safe_embed(ext, x: np.ndarray) -> np.ndarray:
    """Embedding of a turn. Some exports (NeMo TitaNet) fail on certain long inputs in onnxruntime; then the turn
    is embedded in pieces of EER_MAX_SEC and the unit-length embeddings are averaged."""
    try:
        return _embed(ext, x)
    except RuntimeError:
        step = int(EER_MAX_SEC * C.SAMPLE_RATE)
        parts = [x[i:i + step] for i in range(0, len(x), step)]
        parts = [p for p in parts if len(p) >= MIN_EMBED_SECONDS * C.SAMPLE_RATE] or [x[:step]]
        return np.mean([l2norm(_embed(ext, p)) for p in parts], 0)


# ---------------------------------------------------------------------------
# Parallel jobs
# ---------------------------------------------------------------------------
_CACHE: dict = {}


def _audio(path: str) -> np.ndarray:
    if _CACHE.get("wav_path") != path:
        _CACHE["wav_path"], _CACHE["wav"] = path, sf.read(path, dtype="float32")[0]
    return _CACHE["wav"]


def _model(kind, *key):
    k = (kind, *key)
    if k not in _CACHE:
        for old in [x for x in _CACHE if isinstance(x, tuple) and x[0] == kind]:
            del _CACHE[old]
        if kind == "diar":
            seg, emb, th, n = key
            _CACHE[k] = _diarizer(emb, 1, th if th is not None else 0.5, num_clusters=n, seg_model=seg)
        else:
            _CACHE[k] = _extractor(key[0], 1)
    return _CACHE[k]


def _job(job):
    kind, seg, emb, th, n, wav, chunk = job
    y = _audio(wav)
    sd = _model("diar", seg, emb, th, n)
    if kind == "whole":
        res = sd.process(y).sort_by_start_time()
        return [(r.start, r.end, f"c{r.speaker}") for r in res]
    ext = _model("ext", emb)
    step = int(chunk * C.SAMPLE_RATE)
    chunks = []
    for i in range(0, len(y), step):
        x = y[i:i + step]
        if len(x) < C.SAMPLE_RATE:  # sherpa-onnx needs some audio; a < 1 s tail is dropped
            continue
        turns = [(r.start, r.end, r.speaker) for r in sd.process(x).sort_by_start_time()]
        acc = defaultdict(_Weighted)
        for s, e, k in turns:
            if e - s >= MIN_EMBED_SECONDS:
                acc[k].add(_safe_embed(ext, x[int(s * C.SAMPLE_RATE):int(e * C.SAMPLE_RATE)]), e - s)
        chunks.append((i / C.SAMPLE_RATE, turns, {k: v.result() for k, v in acc.items()}))
    return merge_chunks(chunks)


def _run_jobs(jobs: list[tuple], cache_file) -> dict:
    stored = json.loads(cache_file.read_text()) if cache_file.exists() else {}
    todo = [j for j in jobs if json.dumps(j) not in stored]
    if todo:
        # longest recordings first, grouped by model config so workers reuse loaded models
        todo.sort(key=lambda j: (j[1], j[2], str(j[3]), j[4], j[0]))
        with mp.get_context("fork").Pool(PARALLEL_JOBS, maxtasksperchild=None) as pool:
            for j, h in zip(todo, pool.imap(_job, todo, chunksize=1)):
                stored[json.dumps(j)] = h
                cache_file.write_text(json.dumps(stored))
    return {json.dumps(j): [tuple(x) for x in stored[json.dumps(j)]] for j in jobs}


# ---------------------------------------------------------------------------
# Scoring
# ---------------------------------------------------------------------------
def _score(rec, hyp) -> dict:
    d = der(rec["ref"], hyp, collar=0.25, uem=rec["uem"])
    d.pop("mapping")
    d["der_nocollar"] = der(rec["ref"], hyp, collar=0.0, uem=rec["uem"])["der"]
    d["recording"] = rec["id"]
    return d


def _agg(rows: list[dict]) -> dict:
    tot = sum(r["ref_seconds"] for r in rows)
    out = {k: sum(r[k] * r["ref_seconds"] for r in rows) / tot
           for k in ("der", "miss", "false_alarm", "confusion", "der_nocollar")}
    out["speaker_count_exact"] = sum(r["n_hyp_speakers"] == r["n_ref_speakers"] for r in rows) / len(rows)
    out["speaker_count_abs_err"] = float(np.mean([abs(r["n_hyp_speakers"] - r["n_ref_speakers"]) for r in rows]))
    out["n_recordings"] = len(rows)
    out["ref_seconds"] = tot
    return out


def _cv(per_th: dict[float, list[dict]]) -> dict | None:
    """2-fold CV: pick the threshold on even-indexed recordings, score odd ones, and vice versa."""
    n = len(next(iter(per_th.values())))
    if n < 2:
        return None
    folds = [list(range(0, n, 2)), list(range(1, n, 2))]
    rows, chosen = [], []
    for a, b in ((0, 1), (1, 0)):
        th = min(per_th, key=lambda t: (_agg([per_th[t][i] for i in folds[a]])["der"], t))
        chosen.append(th)
        rows += [per_th[th][i] for i in folds[b]]
    return {"thresholds": chosen, **_agg(rows)}


def _verification(ext, recs) -> dict:
    rng = np.random.default_rng(C.SEED)
    E, L = [], []
    for rec in recs:
        y = _audio(rec["wav"])
        ref = rec["ref"]
        by_spk = defaultdict(list)
        for i, (s, e, k) in enumerate(ref):
            if e - s < EER_MIN_SEC:
                continue
            if any(j != i and min(e, e2) - max(s, s2) > 0 for j, (s2, e2, _) in enumerate(ref)):
                continue  # overlapped turn
            label = f"{rec['id']}:{k}" if k.startswith("_") else k
            by_spk[label].append((s, min(e, s + EER_MAX_SEC)))
        for label, turns in by_spk.items():
            if len(turns) > EER_PER_SPK:
                turns = [turns[i] for i in sorted(rng.choice(len(turns), EER_PER_SPK, replace=False))]
            for s, e in turns:
                E.append(_embed(ext, y[int(s * C.SAMPLE_RATE):int(e * C.SAMPLE_RATE)]))
                L.append(label)
    if len(set(L)) < 2:
        return {}
    E = l2norm(np.stack(E))
    S = E @ E.T
    iu = np.triu_indices(len(E), 1)
    La = np.array(L)
    same = (La[:, None] == La[None, :])[iu].astype(int)
    if same.sum() == 0:
        return {}
    e, th = eer(S[iu], same)
    return {"eer": e, "eer_threshold": th, "n_turns": len(E), "n_speakers": len(set(L)),
            "n_target": int(same.sum()), "n_nontarget": int((1 - same).sum())}


def _recurring(ext, recs, hyps) -> dict:
    """Pipeline clusters of each recording vs. a database built from earlier recordings (true labels enrolled)."""
    trials, db = [], {}
    for k, (rec, hyp) in enumerate(zip(recs, hyps)):
        y = _audio(rec["wav"])
        ref = [(s, e, (f"{rec['id']}:{n}" if n.startswith("_") else n)) for s, e, n in rec["ref"]]
        by_c = defaultdict(list)
        for t in hyp:
            by_c[t[2]].append(t)
        clusters = []
        for segs in by_c.values():
            w = _Weighted()
            for s, e, _ in segs:
                if e - s >= MIN_EMBED_SECONDS:
                    w.add(_safe_embed(ext, y[int(s * C.SAMPLE_RATE):int(e * C.SAMPLE_RATE)]), e - s)
            if w.result() is None:
                continue
            label, _ = _cluster_label(ref, segs)
            if label == "?":  # no reference speech (noise, outside the UEM): never a known speaker
                label = f"{rec['id']}:?{segs[0][2]}"
            clusters.append({"label": label, "emb": w.result(), "speech": sum(e - s for s, e, _ in segs)})
        cents = {s: l2norm(np.mean(v["embs"], 0)) for s, v in db.items()}
        for c in clusters:
            e = l2norm(c["emb"])
            scores = {s: float(np.dot(e, v)) for s, v in cents.items()}
            best = max(scores, key=scores.get) if scores else None
            trials.append({"meeting": k + 1, "true": c["label"], "known": c["label"] in db, "best": best,
                           "score": scores[best] if best else -1.0, "true_score": scores.get(c["label"]),
                           "speech": c["speech"],
                           "db_speech": db[best]["speech"] if best else 0.0})
        for c in clusters:
            d = db.setdefault(c["label"], {"embs": [], "speech": 0.0})
            d["embs"].append(l2norm(c["emb"]))
            d["speech"] += c["speech"]
    out = _sweep(trials)
    ev = [t for t in trials if t["meeting"] > 1]
    ok = n_short = 0
    for t in ev:
        th = policy_threshold(t["speech"])
        if th is None:
            n_short += 1
            ok += not t["known"]  # no suggestion = treated as "new"
            continue
        accept = t["best"] is not None and t["score"] >= th
        ok += (accept and t["known"] and t["best"] == t["true"]) or (not accept and not t["known"])
    out["app_policy_accuracy"] = ok / len(ev) if ev else None
    out["app_policy_too_short"] = n_short
    out["trials"] = trials
    return out


# ---------------------------------------------------------------------------
# Speed / memory probe (separate process)
# ---------------------------------------------------------------------------
def _hwm_mb() -> float:
    try:
        for line in open("/proc/self/status"):
            if line.startswith("VmHWM:"):
                return int(line.split()[1]) / 1024
    except OSError:
        pass
    import resource

    peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    return peak / 2**20 if sys.platform == "darwin" else peak / 1024  # macOS: bytes, Linux: KiB


def probe_main(seg: str, emb: str, threshold: float, wav: str, seconds: float, threads: int) -> None:
    import sherpa_onnx  # noqa: F401  (counted in the baseline)

    y = sf.read(wav, dtype="float32")[0][: int(seconds * C.SAMPLE_RATE)]
    base = _hwm_mb()
    t0 = time.perf_counter()
    sd = _diarizer(emb, threads, threshold, seg_model=seg)
    load = time.perf_counter() - t0
    sd.process(y[: 10 * C.SAMPLE_RATE])  # warm-up
    t0 = time.perf_counter()
    sd.process(y)
    dt = time.perf_counter() - t0
    print(json.dumps({"rtf": dt / (len(y) / C.SAMPLE_RATE), "audio_seconds": len(y) / C.SAMPLE_RATE,
                      "load_seconds": load, "baseline_rss_mb": base, "peak_rss_mb": _hwm_mb(),
                      "peak_rss_above_baseline_mb": _hwm_mb() - base, "num_threads": threads}))


def _probe(seg, emb, threshold, rec, threads) -> dict:
    cmd = [sys.executable, str(C.BENCH_DIR / "run.py"), "diarize-real-probe", "--segmentation", seg,
           "--embedding", emb, "--threshold", str(threshold), "--wav", rec["wav"],
           "--seconds", str(PROBE_SECONDS), "--threads", str(threads)]
    r = subprocess.run(cmd, capture_output=True, text=True, env={**os.environ, "OMP_NUM_THREADS": str(threads)})
    if r.returncode != 0:
        return {"error": r.stderr[-2000:]}
    return json.loads(r.stdout.strip().splitlines()[-1])


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
def evaluate(ds: dict, seg: str, emb: str, threads: int, chunk_seconds: float, probe: bool) -> dict:
    recs = ds["recordings"]
    out_dir = C.CACHE_DIR / "real" / ds["name"] / "hyps"
    out_dir.mkdir(parents=True, exist_ok=True)
    cache = out_dir / f"{seg}__{emb}.json"
    res = {"dataset": ds["name"], "segmentation_model": seg, "embedding_model": emb,
           "embedding_bytes": embedding_path(emb).stat().st_size,
           "segmentation_bytes": segmentation_path(seg).stat().st_size,
           "recordings": [{"id": r["id"], "duration": r["duration"], "n_speakers": len(r["speakers"])} for r in recs],
           "thresholds": THRESHOLDS, "chunk_seconds": chunk_seconds}

    jobs = [("whole", seg, emb, th, -1, r["wav"], 0) for th in THRESHOLDS for r in recs]
    jobs += [("whole", seg, emb, None, len(r["speakers"]), r["wav"], 0) for r in recs]
    hyps = _run_jobs(jobs, cache)

    def hyp(th, n, r, kind="whole", ch=0):
        return hyps[json.dumps((kind, seg, emb, th, n, r["wav"], ch))]

    per_th = {th: [_score(r, hyp(th, -1, r)) for r in recs] for th in THRESHOLDS}
    res["sweep"] = [{"threshold": th, **_agg(rows)} for th, rows in per_th.items()]
    best = min(res["sweep"], key=lambda s: (s["der"], s["threshold"]))
    res["best"] = best
    res["cv"] = _cv(per_th)
    res["oracle_num_speakers"] = _agg([_score(r, hyp(None, len(r["speakers"]), r)) for r in recs])
    sel = best["threshold"]
    res["selected_threshold"] = sel
    res["per_recording"] = per_th[sel]
    print(f"[{seg}/{emb}] best th={sel} DER={best['der']:.4f} conf={best['confusion']:.4f}"
          + (f" CV={res['cv']['der']:.4f}" if res["cv"] else ""), flush=True)

    # app mode: chunked + merged (only if a recording is longer than one chunk)
    long_recs = [r for r in recs if r["duration"] > chunk_seconds + 1]
    if long_recs:
        jobs = [("chunked", seg, emb, sel, -1, r["wav"], chunk_seconds) for r in long_recs]
        h2 = _run_jobs(jobs, cache)
        rows = [_score(r, h2[json.dumps(j)]) for r, j in zip(long_recs, jobs)]
        whole = [_score(r, hyp(sel, -1, r)) for r in long_recs]
        res["chunked"] = {"recordings": [r["id"] for r in long_recs], "chunked": _agg(rows), "whole": _agg(whole)}
        print(f"[{seg}/{emb}] chunked({chunk_seconds:.0f}s) DER={res['chunked']['chunked']['der']:.4f} "
              f"vs whole {res['chunked']['whole']['der']:.4f}", flush=True)

    ext = _extractor(emb, threads)
    res["verification"] = _verification(ext, recs)
    if res["verification"]:
        print(f"[{seg}/{emb}] EER={res['verification']['eer']:.4f}", flush=True)
    if realdata.recurring(recs) and len(recs) > 1:
        res["recurring"] = _recurring(ext, recs, [hyp(sel, -1, r) for r in recs])
        print(f"[{seg}/{emb}] recurring acc={res['recurring']['best_accuracy']:.3f} "
              f"app-rule={res['recurring']['app_policy_accuracy']}", flush=True)
    if probe:
        longest = max(recs, key=lambda r: r["duration"])
        res["speed"] = _probe(seg, emb, sel, longest, threads)
        print(f"[{seg}/{emb}] speed {res['speed']}", flush=True)
    return res


def run(folder, segs: list[str], embs: list[str], threads: int, chunk_seconds: float, probe: bool) -> None:
    ds = realdata.load(folder)
    total = sum(r["duration"] for r in ds["recordings"])
    print(f"{ds['name']}: {len(ds['recordings'])} Aufnahmen, {total / 60:.1f} min, "
          f"wiederkehrende Sprecher: {realdata.recurring(ds['recordings'])}", flush=True)
    out = C.RESULTS_DIR / "real" / ds["name"]
    out.mkdir(parents=True, exist_ok=True)
    for seg in segs:
        for emb in embs:
            res = evaluate(ds, seg, emb, threads, chunk_seconds, probe)
            with open(out / f"{seg}__{emb}.json", "w") as f:
                json.dump(res, f, indent=1, default=float)
