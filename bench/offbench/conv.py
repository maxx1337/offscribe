"""Second ASR test set, closer to the app's use (2026-12-08): free speech and a meeting-room microphone.

The first set (data.py) is read speech recorded close to the microphone. Users record meetings with a Plaud
on the table, so this set adds:

  voxpopuli   European Parliament speeches (facebook/voxpopuli, de test, CC0): mostly free speech with
              hesitations and political vocabulary. Caveat: NeMo models (FastConformer, Canary) list
              VoxPopuli in their training data (other recordings), so their value is somewhat optimistic.
  fleurs_room The same FLEURS sentences as in the first set, with a synthetic room (exponential
              reverberation tail, RT60 ~0.5 s, direct sound at 1-2 m) and background noise at 15 dB SNR:
              office hum (pink noise) plus murmur of other MLS speakers. A first try with only babble of four
              voices at 10 dB was too hard (FastConformer 52 % WER, often empty output): that is a cafe, not a
              meeting room. Synthetic: only for comparing models with each other.

Outputs: .cache/audio/asr_conv/*.wav, manifests/asr_conv.jsonl
"""

from __future__ import annotations

import io
import json

import numpy as np
import pyarrow.parquet as pq
import soundfile as sf

from . import config as C
from .data import MANIFEST_DIR, MAX_UTT_SEC, _mls_table, _write_wav, load_asr_manifest
from .download import dataset_file

CONV_MANIFEST = MANIFEST_DIR / "asr_conv.jsonl"
N_VOXPOPULI = 100
ROOM_SNR_DB = 15.0
ROOM_RT60 = 0.5


def _voxpopuli(rng: np.random.Generator) -> list[dict]:
    path = dataset_file("voxpopuli", C.DATASETS["voxpopuli"]["files"][0])
    t = pq.read_table(path, columns=["audio_id", "raw_text", "speaker_id", "gender"]).to_pylist()
    rows = [r for r in t if r["raw_text"] and r["raw_text"].strip()]
    idx = sorted(rng.choice(len(rows), size=min(len(rows), 3 * N_VOXPOPULI), replace=False).tolist())
    wanted = {rows[i]["audio_id"]: rows[i] for i in idx}
    audio = pq.read_table(path, columns=["audio_id", "audio"]).to_pylist()
    items = []
    for r in audio:
        meta = wanted.get(r["audio_id"])
        if meta is None:
            continue
        x, sr = sf.read(io.BytesIO(r["audio"]["bytes"]), dtype="float32")
        if x.ndim > 1:
            x = x.mean(axis=1)
        assert sr == C.SAMPLE_RATE, sr
        dur = len(x) / sr
        if dur > MAX_UTT_SEC or dur < 2.0:
            continue
        items.append({"id": f"voxpopuli_{meta['audio_id']}", "corpus": "voxpopuli", "ref": meta["raw_text"],
                      "duration": dur, "speaker": str(meta["speaker_id"]), "gender": meta["gender"], "_x": x})
    items.sort(key=lambda it: it["id"])
    order = rng.permutation(len(items))[:N_VOXPOPULI]
    items = sorted((items[i] for i in order), key=lambda it: it["id"])
    for it in items:
        wav = C.AUDIO_DIR / "asr_conv" / f"{it['id']}.wav"
        _write_wav(wav, it.pop("_x"))
        it["wav"] = str(wav.relative_to(C.BENCH_DIR))
    return items


def _room_ir(rng: np.random.Generator) -> np.ndarray:
    """Direct sound + a few early reflections + exponentially decaying diffuse tail."""
    n = int(ROOM_RT60 * 1.2 * C.SAMPLE_RATE)
    t = np.arange(n) / C.SAMPLE_RATE
    tail = rng.standard_normal(n) * np.exp(-6.9 * t / ROOM_RT60)  # -60 dB at RT60
    tail[: int(0.005 * C.SAMPLE_RATE)] = 0.0
    ir = 0.35 * tail / np.sqrt(np.sum(tail ** 2))
    ir[0] = 1.0
    for _ in range(6):
        k = int(rng.uniform(0.003, 0.02) * C.SAMPLE_RATE)
        ir[k] += rng.uniform(0.2, 0.5) * rng.choice([-1, 1])
    return ir.astype(np.float32)


def _babble_source() -> list[np.ndarray]:
    """200 MLS test utterances that are not in the ASR set (only as background voices)."""
    used = {it["id"][4:] for it in load_asr_manifest() if it["corpus"] == "mls"}
    ids = {r["id"] for r in sorted(_mls_table(), key=lambda r: r["id"]) if r["id"] not in used}
    ids = set(sorted(ids)[::max(1, len(ids) // 200)][:200])
    pf = pq.ParquetFile(dataset_file("mls", C.DATASETS["mls"]["files"][0]))
    out = []
    for batch in pf.iter_batches(batch_size=64, columns=["id", "audio"]):
        for uid, audio in zip(batch.column("id").to_pylist(), batch.column("audio").to_pylist()):
            if uid in ids:
                x, sr = sf.read(io.BytesIO(audio["bytes"]), dtype="float32")
                assert sr == C.SAMPLE_RATE
                out.append(x)
    assert out, "no babble audio"
    return out


def _babble(pool: list[np.ndarray], n: int, rng: np.random.Generator) -> np.ndarray:
    y = np.zeros(n, np.float32)
    for _ in range(4):
        src = pool[int(rng.integers(len(pool)))]
        src = np.tile(src, int(np.ceil(n / len(src))) + 1)
        off = int(rng.integers(len(src) - n))
        seg = src[off:off + n]
        y += seg / (np.sqrt(np.mean(seg ** 2)) + 1e-9) * rng.uniform(0.5, 1.0)
    return y


def _pink(n: int, rng: np.random.Generator) -> np.ndarray:
    """Pink (1/f) noise, like ventilation or a projector fan."""
    spec = np.fft.rfft(rng.standard_normal(n))
    f = np.arange(len(spec), dtype=np.float64)
    f[0] = 1.0
    return np.fft.irfft(spec / np.sqrt(f), n).astype(np.float32)


def _fleurs_room(rng: np.random.Generator) -> list[dict]:
    pool = _babble_source()
    items = []
    for it in load_asr_manifest():
        if it["corpus"] != "fleurs":
            continue
        x, sr = sf.read(C.BENCH_DIR / it["wav"], dtype="float32")
        wet = np.convolve(x, _room_ir(rng))[: len(x)]
        babble = _babble(pool, len(wet), rng)
        pink = _pink(len(wet), rng)
        noise = 0.7 * pink / np.sqrt(np.mean(pink ** 2)) + 0.7 * babble / np.sqrt(np.mean(babble ** 2))
        p_s = np.mean(wet ** 2)
        noise *= np.sqrt(p_s / (np.mean(noise ** 2) * 10 ** (ROOM_SNR_DB / 10)))
        y = wet + noise
        y *= 10 ** (-26 / 20) / (np.sqrt(np.mean(y ** 2)) + 1e-9)  # -26 dBFS like the meetings
        y = np.clip(y, -1.0, 1.0)
        new = {k: v for k, v in it.items() if k not in ("wav",)}
        new["id"] = it["id"].replace("fleurs_", "fleursroom_", 1)
        new["corpus"] = "fleurs_room"
        wav = C.AUDIO_DIR / "asr_conv" / f"{new['id']}.wav"
        _write_wav(wav, y)
        new["wav"] = str(wav.relative_to(C.BENCH_DIR))
        items.append(new)
    return items


def prepare_conv() -> None:
    rng = np.random.default_rng(C.SEED + 1)
    print("VoxPopuli subset ...", flush=True)
    vox = _voxpopuli(rng)
    print("FLEURS in a room ...", flush=True)
    room = _fleurs_room(rng)
    with open(CONV_MANIFEST, "w", encoding="utf-8") as f:
        for it in vox + room:
            f.write(json.dumps(it, ensure_ascii=False) + "\n")
    print(json.dumps({c: {"n": len(v), "min": round(sum(i["duration"] for i in v) / 60, 1)}
                      for c, v in (("voxpopuli", vox), ("fleurs_room", room))}))


def load_conv_manifest() -> list[dict]:
    with open(CONV_MANIFEST, encoding="utf-8") as f:
        return [json.loads(line) for line in f]
