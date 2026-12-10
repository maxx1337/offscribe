"""Diarization in a meeting room: do too many speakers come out, and does merging similar clusters help?

Anlass (2026-12-09): Am iPhone fand die App in einer 6-min-Besprechung mit 4 Personen 7 Sprecher. Die
Cluster-Schwelle 0,8 kommt von sauberen synthetischen Meetings und Telefonaten (CallHome).

Room version of the 14 synthetic meetings: every speaker gets an own position in the same room (own impulse
response, RT60 0.5 s, direct-to-reverberant ratio varies with the distance), level spread ±6 dB, then pink noise
plus babble at 15 dB SNR (as the ASR room set, conv.py). Evaluated like the app: sherpa-onnx diarization (pyannote
segmentation-3.0 + CAM++ zh_en + FastClustering), cluster embedding = length-weighted mean of unit embeddings of
turns >= 0.5 s (`ClusterEmbedding`). Post-merge: while two clusters pass a rule, merge the most similar pair.

    python -m offbench.diarize_room [clean room callhome]   # thresholds x fixed merge values -> results/diarization/room.json
    python -m offbench.diarize_room rules                   # merge rules at threshold 0.8 -> printed (room_rules.txt)

CallHome comes from tools/prepare_callhome_de.py (CC-BY-NC-SA-4.0, only in bench/.cache).
"""

from __future__ import annotations

import json
import multiprocessing as mp
import sys

import numpy as np
import soundfile as sf

from . import config as C
from .conv import ROOM_RT60, ROOM_SNR_DB, _babble, _babble_source, _pink
from .data import _write_wav, load_meetings
from .diarize import _diarizer, _embed, _extractor, _ref
from .metrics import der

EMB = "3dspeaker-campplus-zh_en-advanced"
ROOM_DIR = C.AUDIO_DIR / "meetings_room"
CALLHOME = C.CACHE_DIR / "real-src" / "callhome_de"  # tools/prepare_callhome_de.py
OUT = C.RESULTS_DIR / "diarization" / "room.json"
THRESHOLDS = [0.7, 0.75, 0.8, 0.85, 0.9]
MERGE = [None, 0.8, 0.75, 0.7, 0.65, 0.6, 0.55, 0.5]
MIN_EMBED_SEC = 0.5


def _ir(rng: np.random.Generator, tail_gain: float) -> np.ndarray:
    n = int(ROOM_RT60 * 1.2 * C.SAMPLE_RATE)
    t = np.arange(n) / C.SAMPLE_RATE
    tail = rng.standard_normal(n) * np.exp(-6.9 * t / ROOM_RT60)
    tail[: int(0.005 * C.SAMPLE_RATE)] = 0.0
    ir = tail_gain * tail / np.sqrt(np.sum(tail ** 2))
    ir[0] = 1.0
    for _ in range(6):
        k = int(rng.uniform(0.003, 0.02) * C.SAMPLE_RATE)
        ir[k] += rng.uniform(0.2, 0.5) * rng.choice([-1, 1])
    return ir.astype(np.float32)


def prepare() -> None:
    rng = np.random.default_rng(C.SEED + 7)
    pool = _babble_source()
    ROOM_DIR.mkdir(parents=True, exist_ok=True)
    for mt in load_meetings():
        x = sf.read(C.BENCH_DIR / mt["wav"], dtype="float32")[0]
        y = np.zeros(len(x), np.float32)
        irs = {s: _ir(rng, rng.uniform(0.3, 1.0)) for s in mt["speakers"]}
        gains = {s: 10 ** (rng.uniform(-6, 6) / 20) for s in mt["speakers"]}
        for s in mt["speakers"]:
            track = np.zeros(len(x), np.float32)
            for sg in mt["segments"]:
                if sg["speaker"] == s:
                    a, b = int(sg["start"] * C.SAMPLE_RATE), int(sg["end"] * C.SAMPLE_RATE)
                    track[a:b] = x[a:b]
            y += gains[s] * np.convolve(track, irs[s])[: len(x)]
        speech = np.concatenate([y[int(sg["start"] * C.SAMPLE_RATE):int(sg["end"] * C.SAMPLE_RATE)]
                                 for sg in mt["segments"]])
        p_s = np.mean(speech ** 2)
        babble, pink = _babble(pool, len(y), rng), _pink(len(y), rng)
        noise = 0.7 * pink / np.sqrt(np.mean(pink ** 2)) + 0.7 * babble / np.sqrt(np.mean(babble ** 2))
        noise *= np.sqrt(p_s / (np.mean(noise ** 2) * 10 ** (ROOM_SNR_DB / 10)))
        y = y + noise
        y *= 10 ** (-26 / 20) / (np.sqrt(np.mean(y ** 2)) + 1e-9)
        _write_wav(ROOM_DIR / f"{mt['id']}.wav", np.clip(y, -1.0, 1.0))


def _merge(turns, embs: dict[int, tuple[np.ndarray, float]], m: float):
    """Greedy agglomerative merge of cluster embeddings (unit mean vectors weighted by speech)."""
    groups = {k: (v[0] * v[1], v[1]) for k, v in embs.items()}  # sum vector, weight
    label = {k: k for k in {t[2] for t in turns}}
    while len(groups) > 1:
        keys = list(groups)
        best, pair = -2.0, None
        for i, a in enumerate(keys):
            va = groups[a][0] / np.linalg.norm(groups[a][0])
            for b in keys[i + 1:]:
                vb = groups[b][0] / np.linalg.norm(groups[b][0])
                c = float(va @ vb)
                if c > best:
                    best, pair = c, (a, b)
        if best < m:
            break
        a, b = pair
        groups[a] = (groups[a][0] + groups[b][0], groups[a][1] + groups[b][1])
        del groups[b]
        for k, v in label.items():
            if v == b:
                label[k] = a
    return [(s, e, label[k]) for s, e, k in turns]


def _items(variant: str) -> list[dict]:
    if variant == "callhome":
        from .realdata import load
        return [{"id": r["id"], "wav": r["wav"], "ref": r["ref"], "uem": r["uem"], "n_ref": len(r["speakers"])}
                for r in load(CALLHOME)["recordings"]]
    return [{"id": mt["id"], "ref": _ref(mt), "uem": None, "n_ref": len(mt["speakers"]),
             "wav": str(C.BENCH_DIR / mt["wav"] if variant == "clean" else ROOM_DIR / f"{mt['id']}.wav")}
            for mt in load_meetings()]


def _job(job):
    variant, th, it = job
    y = sf.read(it["wav"], dtype="float32")[0]
    sd = _diarizer(EMB, 1, th)
    ext = _extractor(EMB, 1)
    turns = [(r.start, r.end, r.speaker) for r in sd.process(y).sort_by_start_time()]
    acc: dict[int, list] = {}
    for s, e, k in turns:
        if e - s < MIN_EMBED_SEC:
            continue
        v = _embed(ext, y[int(s * C.SAMPLE_RATE):int(e * C.SAMPLE_RATE)])
        v = v / np.linalg.norm(v)
        a = acc.setdefault(k, [np.zeros_like(v), 0.0])
        a[0] += v * (e - s)
        a[1] += e - s
    embs = {k: (a[0] / a[1], a[1]) for k, a in acc.items()}
    rows = []
    for m in MERGE:
        hyp = turns if m is None else _merge(turns, embs, m)
        d = der(it["ref"], [(s, e, f"c{k}") for s, e, k in hyp], uem=it["uem"])
        rows.append({"variant": variant, "threshold": th, "merge": m, "meeting": it["id"],
                     "n_ref": it["n_ref"], "n_hyp": len({k for _, _, k in hyp}),
                     "der": d["der"], "ref_seconds": d["ref_seconds"]})
    return rows


CACHE = C.CACHE_DIR / "diarize_room_turns.json"


SEG_COMMUNITY1 = C.CACHE_DIR / "models" / "segmentation-community-1" / "model.onnx"  # tools/export_community1_segmentation.py


def _diarizer_seg(seg_file, th: float):
    import sherpa_onnx as so
    from .download import embedding_path

    cfg = so.OfflineSpeakerDiarizationConfig(
        segmentation=so.OfflineSpeakerSegmentationModelConfig(
            pyannote=so.OfflineSpeakerSegmentationPyannoteModelConfig(model=str(seg_file)), num_threads=1),
        embedding=so.SpeakerEmbeddingExtractorConfig(model=str(embedding_path(EMB)), num_threads=1),
        clustering=so.FastClusteringConfig(num_clusters=-1, threshold=th),
        min_duration_on=0.3, min_duration_off=0.5,
    )
    assert cfg.validate()
    return so.OfflineSpeakerDiarization(cfg)


def _turns_job(job):
    """Turns and cluster embeddings at one clustering threshold, for trying merge rules quickly."""
    variant, th, it, *seg = job
    y = sf.read(it["wav"], dtype="float32")[0]
    sd = _diarizer_seg(seg[0], th) if seg else _diarizer(EMB, 1, th)
    ext = _extractor(EMB, 1)
    turns = [(r.start, r.end, r.speaker) for r in sd.process(y).sort_by_start_time()]
    acc: dict[int, list] = {}
    for s, e, k in turns:
        if e - s < MIN_EMBED_SEC:
            continue
        v = _embed(ext, y[int(s * C.SAMPLE_RATE):int(e * C.SAMPLE_RATE)])
        v = v / np.linalg.norm(v)
        a = acc.setdefault(k, [np.zeros_like(v), 0.0])
        a[0] += v * (e - s)
        a[1] += e - s
    return {"turns": turns, "embs": {str(k): (list(map(float, a[0] / a[1])), a[1]) for k, a in acc.items()}}


def policy(speech: float) -> float:
    """RecognitionPolicy.threshold: below 2 s never (inf), 3 s → 0.45, 30 s → 0.8, log-interpolated."""
    if speech < 2.0:
        return float("inf")
    if speech <= 3.0:
        return 0.45
    if speech >= 30.0:
        return 0.80
    return 0.45 + (np.log(speech) - np.log(3.0)) / (np.log(30.0) - np.log(3.0)) * 0.35


def absorb_small(turns, embs, min_speech: float):
    """pyannote-style: speakers with less than min_speech seconds join the most similar larger speaker (no threshold);
    speakers without an embedding join the speaker nearest in time."""
    speech: dict = {}
    for s, e, k in turns:
        speech[k] = speech.get(k, 0.0) + e - s
    large = [k for k in speech if speech[k] >= min_speech]
    if not large:
        return turns
    vec = {int(k): np.array(v[0]) for k, v in embs.items()}
    label = {}
    for k in speech:
        if k in large:
            label[k] = k
        elif k in vec and any(l in vec for l in large):
            label[k] = max((l for l in large if l in vec),
                           key=lambda l: float(vec[k] @ vec[l] / np.linalg.norm(vec[k]) / np.linalg.norm(vec[l])))
        else:
            mine = [(s, e) for s, e, kk in turns if kk == k]
            label[k] = min(large, key=lambda l: min(max(s2 - e1, s1 - e2, 0.0)
                                                    for s1, e1 in mine for s2, e2, kk in turns if kk == l))
    return [(s, e, label[k]) for s, e, k in turns]


def merge_rule(turns, embs, rule):
    """rule: ("fixed", m) | ("small", max_speech, m) | ("policy",) | ("policy+absorb", s). Greedy, most similar first."""
    if rule[0] == "policy+absorb":
        merged = merge_rule(turns, embs, ("policy",))
        # recompute cluster embeddings of the merged labels (speech-weighted sums of the parts)
        parts: dict = {}
        for (_, _, o), (_, _, k) in zip(turns, merged):  # merge_rule keeps the order of the turns
            parts.setdefault(k, set()).add(o)
        new_embs = {}
        for k, olds in parts.items():
            vs = [(np.array(embs[str(o)][0]) * embs[str(o)][1], embs[str(o)][1]) for o in olds if str(o) in embs]
            if vs:
                w = sum(x[1] for x in vs)
                new_embs[str(k)] = (list(sum(x[0] for x in vs) / w), w)
        return absorb_small(merged, new_embs, rule[1])
    speech: dict[int, float] = {}
    for s, e, k in turns:
        speech[k] = speech.get(k, 0.0) + e - s
    groups = {int(k): (np.array(v[0]) * v[1], v[1], speech.get(int(k), 0.0)) for k, v in embs.items()}
    label = {k: k for k in speech}
    while len(groups) > 1:
        best, pair = -2.0, None
        keys = list(groups)
        for i, a in enumerate(keys):
            for b in keys[i + 1:]:
                va, vb = groups[a][0], groups[b][0]
                c = float(va @ vb / np.linalg.norm(va) / np.linalg.norm(vb))
                small = min(groups[a][2], groups[b][2])
                if rule[0] == "fixed":
                    ok = c >= rule[1]
                elif rule[0] == "small":
                    ok = small < rule[1] and c >= rule[2]
                else:
                    ok = c >= policy(small)
                if ok and c > best:
                    best, pair = c, (a, b)
        if pair is None:
            break
        a, b = pair
        groups[a] = (groups[a][0] + groups[b][0], groups[a][1] + groups[b][1], groups[a][2] + groups[b][2])
        del groups[b]
        for k, v in label.items():
            if v == b:
                label[k] = a
    return [(s, e, label[k]) for s, e, k in turns]


RULES = [None, ("fixed", 0.6), ("policy",), ("small", 30, 0.5)]


def hybrid(workers: int = 2, int8: bool = False) -> None:
    """The app's pipeline with the segmentation model of community-1 instead of segmentation-3.0 (int8: quantized
    like the app's segmentation-3.0, onnxruntime dynamic quantization, weights QUInt8)."""
    seg = SEG_COMMUNITY1.with_name("model.int8.onnx") if int8 else SEG_COMMUNITY1
    tag = "c1seg8/" if int8 else "c1seg/"
    variants = ["clean", "room", "callhome"]
    items = {v: _items(v) for v in variants}
    cache = json.loads(CACHE.read_text()) if CACHE.exists() else {}
    for th in ((0.7, 0.8) if int8 else (0.7, 0.75, 0.8, 0.9)):
        todo = [(v, th, it, str(seg)) for v in variants for it in items[v]
                if f"{tag}{v}/{th}/{it['id']}" not in cache]
        if todo:
            with mp.get_context("spawn").Pool(workers) as pool:
                for (v, t, it, _), res in zip(todo, pool.imap(_turns_job, todo)):
                    cache[f"{tag}{v}/{t}/{it['id']}"] = res
                    CACHE.write_text(json.dumps(cache))
        for v in variants:
            line = []
            for prefix in ("", tag):
                for rule in (None, ("policy",), ("policy+absorb", 5.0), ("policy+absorb", 10.0), ("policy+absorb", 20.0)):
                    tot = err = 0.0
                    extra = missing = 0
                    for it in items[v]:
                        c = cache.get(f"{prefix}{v}/{th}/{it['id']}")
                        if c is None:
                            break
                        turns = [tuple(t) for t in c["turns"]]
                        hyp = turns if rule is None else merge_rule(turns, c["embs"], rule)
                        d = der(it["ref"], [(a, b, f"c{k}") for a, b, k in hyp], uem=it["uem"])
                        tot += d["ref_seconds"]
                        err += d["der"] * d["ref_seconds"]
                        n = len({k for *_, k in hyp})
                        extra += max(0, n - it["n_ref"])
                        missing += max(0, it["n_ref"] - n)
                    else:
                        line.append(f"{prefix.rstrip('/') or 'seg-3.0'} {rule}: {100 * err / tot:.1f} (+{extra}/-{missing})")
            print(f"th={th} {v}: " + "; ".join(line), flush=True)


def rules(th: float = 0.8) -> None:
    variants = ["clean", "room", "callhome"]
    items = {v: _items(v) for v in variants}
    cache = json.loads(CACHE.read_text()) if CACHE.exists() else {}
    todo = [(v, th, it) for v in variants for it in items[v] if f"{v}/{th}/{it['id']}" not in cache]
    if todo:
        with mp.get_context("spawn").Pool(4) as pool:
            for (v, t, it), res in zip(todo, pool.imap(_turns_job, todo)):
                cache[f"{v}/{t}/{it['id']}"] = res
                CACHE.write_text(json.dumps(cache))
    for v in variants:
        line = []
        for rule in RULES:
            tot = err = 0.0
            extra = missing = 0
            for it in items[v]:
                c = cache[f"{v}/{th}/{it['id']}"]
                turns = [tuple(t) for t in c["turns"]]
                hyp = turns if rule is None else merge_rule(turns, c["embs"], rule)
                d = der(it["ref"], [(s, e, f"c{k}") for s, e, k in hyp], uem=it["uem"])
                tot += d["ref_seconds"]
                err += d["der"] * d["ref_seconds"]
                n = len({k for *_, k in hyp})
                extra += max(0, n - it["n_ref"])
                missing += max(0, it["n_ref"] - n)
            line.append(f"{rule}: {100 * err / tot:.1f} (+{extra}/-{missing})")
        print(v, "\n  " + "\n  ".join(line))


def run() -> None:
    if not ROOM_DIR.exists():
        prepare()
    variants = sys.argv[1:] or ["clean", "room"]
    jobs = [(v, th, it) for v in variants for th in THRESHOLDS for it in _items(v)]
    with mp.get_context("spawn").Pool(4) as pool:
        rows = [r for rs in pool.map(_job, jobs) for r in rs]
    if OUT.exists():  # keep the rows of variants not run now
        rows = [r for r in json.loads(OUT.read_text())["rows"] if r["variant"] not in variants] + rows
    summary = []
    for v in sorted({r["variant"] for r in rows}):
        for th in THRESHOLDS:
            for m in MERGE:
                sel = [r for r in rows if r["variant"] == v and r["threshold"] == th and r["merge"] == m]
                tot = sum(r["ref_seconds"] for r in sel)
                summary.append({
                    "variant": v, "threshold": th, "merge": m,
                    "der": sum(r["der"] * r["ref_seconds"] for r in sel) / tot,
                    "count_exact": sum(r["n_hyp"] == r["n_ref"] for r in sel) / len(sel),
                    "extra_speakers": sum(max(0, r["n_hyp"] - r["n_ref"]) for r in sel),
                    "missing_speakers": sum(max(0, r["n_ref"] - r["n_hyp"]) for r in sel),
                })
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"summary": summary, "rows": rows}, indent=1), encoding="utf-8")
    for s in summary:
        print(f"{s['variant']:5} th={s['threshold']:.2f} merge={str(s['merge']):4} DER={100*s['der']:5.1f} "
              f"exact={100*s['count_exact']:3.0f}% extra={s['extra_speakers']:2} missing={s['missing_speakers']:2}")


ITEMS_FILE = C.CACHE_DIR / "diarize_room_items.json"


def export_items() -> None:
    """Writes the three test sets (wav, reference) for other diarization toolkits in their own venv (tools/)."""
    out = {v: [{k: it[k] for k in ("id", "wav", "n_ref")} for it in _items(v)] for v in ("clean", "room", "callhome")}
    ITEMS_FILE.write_text(json.dumps(out, indent=1))
    print(ITEMS_FILE)


def score(hyp_file: str) -> None:
    """Scores hypotheses of another toolkit: {"<variant>/<id>": [[start, end, label], ...]}, plus ours at 0.8."""
    hyps = json.loads(open(hyp_file).read())
    cache = json.loads(CACHE.read_text()) if CACHE.exists() else {}
    for v in ("clean", "room", "callhome"):
        res = {}
        for name in ("ours (CAM++, policy merge)", "other"):
            tot = err = 0.0
            extra = missing = 0
            n_done = 0
            for it in _items(v):
                if name == "other":
                    h = hyps.get(f"{v}/{it['id']}")
                    if h is None:
                        continue
                    hyp = [(a, b, str(k)) for a, b, k in h]
                else:
                    c = cache[f"{v}/0.8/{it['id']}"]
                    hyp = [(a, b, f"c{k}") for a, b, k in merge_rule([tuple(t) for t in c["turns"]], c["embs"], ("policy",))]
                d = der(it["ref"], hyp, uem=it["uem"])
                tot += d["ref_seconds"]
                err += d["der"] * d["ref_seconds"]
                n = len({k for *_, k in hyp})
                extra += max(0, n - it["n_ref"])
                missing += max(0, it["n_ref"] - n)
                n_done += 1
            if n_done:
                res[name] = f"DER {100 * err / tot:.1f} % (+{extra}/-{missing}, {n_done} Aufnahmen)"
        print(v, res)


if __name__ == "__main__":
    if sys.argv[1:2] == ["rules"]:
        rules()
    elif sys.argv[1:2] == ["hybrid"]:
        hybrid(int8="int8" in sys.argv[2:])
    elif sys.argv[1:2] == ["export-items"]:
        export_items()
    elif sys.argv[1:2] == ["score"]:
        score(sys.argv[2])
    else:
        run()
