"""Build the ASR test subset and the synthetic multi-speaker "meetings".

Outputs:
  .cache/audio/asr/*.wav             16 kHz mono test utterances
  .cache/audio/meetings/*.wav        synthetic meetings
  manifests/asr.jsonl                one line per utterance (id, corpus, wav, ref, duration)
  manifests/meetings.json            meetings with segments (speaker, start, end, text)
  manifests/meetings/*.rttm          RTTM ground truth
"""

from __future__ import annotations

import csv
import io
import json
import tarfile
from collections import defaultdict

import numpy as np
import pyarrow.parquet as pq
import soundfile as sf

from . import config as C
from .download import dataset_file

MANIFEST_DIR = C.BENCH_DIR / "manifests"
MAX_UTT_SEC = 28.0  # Whisper processes at most 30 s per window; keep a margin


def _write_wav(path, x: np.ndarray) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(path), x.astype(np.float32), C.SAMPLE_RATE, subtype="PCM_16")


# ---------------------------------------------------------------------------
# FLEURS
# ---------------------------------------------------------------------------
def _fleurs_subset(rng: np.random.Generator) -> list[dict]:
    tsv = dataset_file("fleurs", "data/de_de/test.tsv")
    tar_path = dataset_file("fleurs", "data/de_de/audio/test.tar.gz")
    by_sentence: dict[str, list[dict]] = defaultdict(list)
    with open(tsv, encoding="utf-8") as f:
        for row in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            sid, fname, raw, _norm, _chars, nsamp, gender = row
            dur = int(nsamp) / C.SAMPLE_RATE
            if dur > MAX_UTT_SEC:
                continue
            by_sentence[sid].append({"file": fname, "ref": raw, "duration": dur, "gender": gender})
    # one recording per sentence (FLEURS has 2-3 readers per sentence)
    sids = sorted(by_sentence, key=int)
    chosen_sids = sorted(rng.choice(sids, size=C.ASR_N_FLEURS, replace=False).tolist(), key=int)
    items = []
    for sid in chosen_sids:
        cands = sorted(by_sentence[sid], key=lambda r: r["file"])
        r = cands[int(rng.integers(len(cands)))]
        items.append({"id": f"fleurs_{sid}_{r['file'][:-4]}", "corpus": "fleurs",
                      "ref": r["ref"], "duration": r["duration"], "gender": r["gender"],
                      "_member": f"test/{r['file']}"})
    wanted = {it["_member"]: it for it in items}
    with tarfile.open(tar_path, "r:gz") as tar:
        for m in tar:
            if m.name in wanted:
                it = wanted[m.name]
                x, sr = sf.read(io.BytesIO(tar.extractfile(m).read()), dtype="float32")
                assert sr == C.SAMPLE_RATE
                wav = C.AUDIO_DIR / "asr" / f"{it['id']}.wav"
                _write_wav(wav, x)
                it["wav"] = str(wav.relative_to(C.BENCH_DIR))
                it["duration"] = len(x) / sr
    missing = [k for k, v in wanted.items() if "wav" not in v]
    assert not missing, missing
    for it in items:
        del it["_member"]
    return items


# ---------------------------------------------------------------------------
# MLS
# ---------------------------------------------------------------------------
def _mls_table() -> list[dict]:
    pf = dataset_file("mls", "german/test-00000-of-00001.parquet")
    cols = ["id", "speaker_id", "transcript", "audio_duration"]
    return pq.read_table(pf, columns=cols).to_pylist()


def _mls_genders() -> dict[str, str]:
    p = dataset_file("mls", "data/mls_german/metainfo.txt")
    g = {}
    for line in open(p, encoding="utf-8").read().splitlines()[1:]:
        parts = [s.strip() for s in line.split("|")]
        if len(parts) >= 3 and parts[2] == "test":
            g[parts[0]] = parts[1]
    return g


def _mls_audio(ids: set[str]) -> dict[str, np.ndarray]:
    pf = pq.ParquetFile(dataset_file("mls", "german/test-00000-of-00001.parquet"))
    out = {}
    for batch in pf.iter_batches(batch_size=64, columns=["id", "audio"]):
        for uid, audio in zip(batch.column("id").to_pylist(), batch.column("audio").to_pylist()):
            if uid in ids:
                x, sr = sf.read(io.BytesIO(audio["bytes"]), dtype="float32")
                assert sr == C.SAMPLE_RATE
                out[uid] = x
    assert len(out) == len(ids)
    return out


def _split_mls_speakers(rows, genders, rng):
    speakers = sorted({r["speaker_id"] for r in rows}, key=int)
    fem = [s for s in speakers if genders.get(s) == "F"]
    mal = [s for s in speakers if genders.get(s) == "M"]
    rng.shuffle(fem)
    rng.shuffle(mal)
    half = C.MEETING_N_SPEAKERS_POOL // 2
    meeting_spk = sorted(fem[:half] + mal[:half], key=int)
    return meeting_spk, speakers


def _mls_asr_subset(rows, asr_spk, genders, rng) -> list[dict]:
    by_spk = defaultdict(list)
    for r in rows:
        if r["speaker_id"] in asr_spk and r["audio_duration"] <= MAX_UTT_SEC:
            by_spk[r["speaker_id"]].append(r)
    per_spk = int(np.ceil(C.ASR_N_MLS / len(asr_spk)))
    chosen = []
    for s in asr_spk:
        cands = sorted(by_spk[s], key=lambda r: r["id"])
        idx = rng.choice(len(cands), size=min(per_spk, len(cands)), replace=False)
        chosen += [cands[i] for i in sorted(idx)]
    idx = sorted(rng.choice(len(chosen), size=C.ASR_N_MLS, replace=False))
    chosen = [chosen[i] for i in idx]
    audio = _mls_audio({r["id"] for r in chosen})
    items = []
    for r in chosen:
        wav = C.AUDIO_DIR / "asr" / f"mls_{r['id']}.wav"
        _write_wav(wav, audio[r["id"]])
        items.append({"id": f"mls_{r['id']}", "corpus": "mls", "ref": r["transcript"],
                      "duration": len(audio[r["id"]]) / C.SAMPLE_RATE,
                      "gender": genders.get(r["speaker_id"], "?"),
                      "speaker": r["speaker_id"], "wav": str(wav.relative_to(C.BENCH_DIR))})
    return items


# ---------------------------------------------------------------------------
# Synthetic meetings
# ---------------------------------------------------------------------------
def _rms_normalize(x: np.ndarray, target_db: float) -> np.ndarray:
    rms = np.sqrt(np.mean(x ** 2)) + 1e-9
    return x * (10 ** (target_db / 20) / rms)


def _speech_regions(x: np.ndarray) -> list[tuple[float, float]]:
    """Speech regions inside one clean utterance (Silero VAD), used to refine the
    reference: MLS utterances contain reading pauses that are not speech."""
    import sherpa_onnx as so

    from .download import vad_path

    cfg = so.VadModelConfig()
    cfg.silero_vad.model = str(vad_path())
    cfg.silero_vad.threshold = 0.5
    cfg.silero_vad.min_silence_duration = 0.3
    cfg.silero_vad.min_speech_duration = 0.25
    cfg.silero_vad.max_speech_duration = 60.0
    cfg.sample_rate = C.SAMPLE_RATE
    cfg.num_threads = 1
    vad = so.VoiceActivityDetector(cfg, buffer_size_in_seconds=120)
    win = cfg.silero_vad.window_size
    out = []
    for i in range(0, len(x), win):
        vad.accept_waveform(x[i:i + win])
        while not vad.empty():
            f = vad.front
            out.append((f.start / C.SAMPLE_RATE, (f.start + len(f.samples)) / C.SAMPLE_RATE))
            vad.pop()
    vad.flush()
    while not vad.empty():
        f = vad.front
        out.append((f.start / C.SAMPLE_RATE, (f.start + len(f.samples)) / C.SAMPLE_RATE))
        vad.pop()
    if not out:  # never drop a turn completely
        out = [(0.0, len(x) / C.SAMPLE_RATE)]
    return out


def _build_meetings(rows, meeting_spk, genders, rng, exclude: set[str]) -> list[dict]:
    by_spk = defaultdict(list)
    for r in rows:
        if r["speaker_id"] in meeting_spk and r["id"] not in exclude:
            by_spk[r["speaker_id"]].append(r)
    for s in by_spk:
        by_spk[s].sort(key=lambda r: r["id"])
        rng.shuffle(by_spk[s])
    # "core team" that shows up often, others rarely -> realistic recurrence
    core = list(rng.choice(meeting_spk, size=6, replace=False))
    weights = np.array([4.0 if s in core else 1.0 for s in meeting_spk])

    plans = []
    for m in range(C.MEETING_COUNT):
        n_spk = int(rng.choice([2, 3, 3, 4]))
        spk = list(rng.choice(meeting_spk, size=n_spk, replace=False, p=weights / weights.sum()))
        target_sec = float(rng.uniform(150, 300))
        plans.append((spk, target_sec))

    meetings = []
    used = defaultdict(int)
    for m, (spk, target_sec) in enumerate(plans):
        segs = []
        t = float(rng.uniform(0.5, 1.5))
        prev = None
        talk_w = rng.dirichlet(np.ones(len(spk)) * 2.0)  # unequal speaking shares
        while t < target_sec:
            choices = [s for s in spk if s != prev]
            w = np.array([talk_w[spk.index(s)] for s in choices])
            s = str(rng.choice(choices, p=w / w.sum()))
            r = by_spk[s][used[s]]
            used[s] += 1
            dur = r["audio_duration"]
            segs.append({"speaker": s, "utt": r["id"], "text": r["transcript"], "start": round(t, 3)})
            t += dur + float(rng.uniform(0.2, 1.2))
            prev = s
        present = sorted({sg["speaker"] for sg in segs}, key=int)  # planned speakers may get no turn
        meetings.append({"id": f"meeting_{m + 1:02d}", "speakers": present, "segments": segs})

    audio = _mls_audio({sg["utt"] for mt in meetings for sg in mt["segments"]})
    for mt in meetings:
        segs = mt["segments"]
        total = segs[-1]["start"] + len(audio[segs[-1]["utt"]]) / C.SAMPLE_RATE + 1.0
        y = np.zeros(int(total * C.SAMPLE_RATE) + 1, dtype=np.float32)
        for sg in segs:
            x = _rms_normalize(audio[sg["utt"]], -26.0 + float(rng.uniform(-3, 3)))
            a = int(round(sg["start"] * C.SAMPLE_RATE))
            y[a:a + len(x)] += x
            sg["end"] = round(sg["start"] + len(x) / C.SAMPLE_RATE, 3)
            sg["speech"] = [[round(sg["start"] + s, 3), round(sg["start"] + e, 3)]
                            for s, e in _speech_regions(audio[sg["utt"]])]
        # shared low-level room noise (~-60 dBFS) so silences are not digital zero
        y += rng.normal(0, 10 ** (-60 / 20), size=len(y)).astype(np.float32)
        y = np.clip(y, -1, 1)
        wav = C.AUDIO_DIR / "meetings" / f"{mt['id']}.wav"
        _write_wav(wav, y)
        mt["wav"] = str(wav.relative_to(C.BENCH_DIR))
        mt["duration"] = round(len(y) / C.SAMPLE_RATE, 3)
        rttm = MANIFEST_DIR / "meetings" / f"{mt['id']}.rttm"
        rttm.parent.mkdir(parents=True, exist_ok=True)
        with open(rttm, "w") as f:
            for sg in segs:
                f.write(f"SPEAKER {mt['id']} 1 {sg['start']:.3f} {sg['end'] - sg['start']:.3f} "
                        f"<NA> <NA> spk{sg['speaker']} <NA> <NA>\n")
        with open(rttm.with_suffix(".vad.rttm"), "w") as f:
            for sg in segs:
                for s, e in sg["speech"]:
                    f.write(f"SPEAKER {mt['id']} 1 {s:.3f} {e - s:.3f} "
                            f"<NA> <NA> spk{sg['speaker']} <NA> <NA>\n")
    for mt in meetings:
        mt["speaker_genders"] = {s: genders.get(s, "?") for s in mt["speakers"]}
    return meetings


def prepare() -> dict:
    rng = np.random.default_rng(C.SEED)
    MANIFEST_DIR.mkdir(parents=True, exist_ok=True)
    rows = _mls_table()
    genders = _mls_genders()
    meeting_spk, all_spk = _split_mls_speakers(rows, genders, rng)

    print("FLEURS subset ...", flush=True)
    fleurs = _fleurs_subset(rng)
    print("MLS subset ...", flush=True)
    mls = _mls_asr_subset(rows, all_spk, genders, rng)
    with open(MANIFEST_DIR / "asr.jsonl", "w", encoding="utf-8") as f:
        for it in fleurs + mls:
            f.write(json.dumps(it, ensure_ascii=False) + "\n")

    print("Synthetic meetings ...", flush=True)
    meetings = _build_meetings(rows, meeting_spk, genders, rng,
                               exclude={i["id"][4:] for i in mls})
    summary = {
        "seed": C.SEED,
        "datasets": {k: {"repo": v["repo"], "revision": v["revision"], "license": v["license"],
                         "split": v["split"]} for k, v in C.DATASETS.items()},
        "asr": {
            "fleurs": {"n": len(fleurs), "hours": sum(i["duration"] for i in fleurs) / 3600},
            "mls": {"n": len(mls), "hours": sum(i["duration"] for i in mls) / 3600,
                    "speakers": len({i["speaker"] for i in mls})},
        },
        "meetings": {
            "n": len(meetings),
            "speaker_pool": meeting_spk,
            "hours": sum(m["duration"] for m in meetings) / 3600,
        },
    }
    with open(MANIFEST_DIR / "meetings.json", "w", encoding="utf-8") as f:
        json.dump({"summary": summary, "meetings": meetings}, f, ensure_ascii=False, indent=1)
    with open(MANIFEST_DIR / "data_summary.json", "w") as f:
        json.dump(summary, f, indent=1)
    print(json.dumps(summary, indent=1))
    return summary


def load_asr_manifest() -> list[dict]:
    with open(MANIFEST_DIR / "asr.jsonl", encoding="utf-8") as f:
        return [json.loads(line) for line in f]


def load_meetings() -> list[dict]:
    with open(MANIFEST_DIR / "meetings.json", encoding="utf-8") as f:
        return json.load(f)["meetings"]
