"""Real recordings with reference speaker labels, in a plain folder format (see docs/sprecher-benchmark.md).

    <folder>/
      dataset.json        optional: {"name": ..., "order": [ids], "note": ...}
      <id>.wav|.flac|.ogg|.mp3   audio, any sample rate, mono or stereo (mixed down)
      <id>.rttm           reference: SPEAKER <id> 1 <start> <duration> <NA> <NA> <speaker> <NA> <NA>
        or <id>.txt       Audacity label track: <start>\\t<end>\\t<speaker> (seconds)
      <id>.uem            optional scored region(s): <id> 1 <start> <end>  (default: whole file)

Speaker names must be the same across recordings when the same person speaks (e.g. "anna", "ben"); that is what
the recurring-speaker test uses. Unknown/other voices: any name starting with "_" (e.g. "_unbekannt") is scored
for DER but never counted as a recurring speaker. Recordings are processed in `order` (default: sorted ids),
which should be the order in which they were recorded.

Nothing here leaves the machine; the 16-kHz copies go to bench/.cache/real/<name>/ (gitignored).
"""

from __future__ import annotations

import hashlib
import json
from pathlib import Path

import numpy as np
import soundfile as sf

from . import config as C

AUDIO_EXT = (".wav", ".flac", ".ogg", ".opus", ".mp3")


def _read_rttm(path: Path) -> list[tuple[float, float, str]]:
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        p = line.split()
        if not p or p[0] != "SPEAKER":
            continue
        s, d = float(p[3]), float(p[4])
        out.append((s, s + d, p[7]))
    return out


def _read_labels(path: Path) -> list[tuple[float, float, str]]:
    """Audacity label track (tab separated). Lines starting with '\\' (frequency rows) are skipped."""
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("\\"):
            continue
        p = line.split("\t")
        if len(p) < 3:
            raise ValueError(f"{path}: Zeile ohne Sprecher: {line!r}")
        s, e, k = float(p[0].replace(",", ".")), float(p[1].replace(",", ".")), p[2].strip()
        if not k:
            raise ValueError(f"{path}: Label ohne Sprecher bei {s:.2f} s")
        if e > s:
            out.append((s, e, k))
    return out


def _read_uem(path: Path) -> list[tuple[float, float]]:
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        p = line.split()
        if len(p) >= 4:
            out.append((float(p[2]), float(p[3])))
    return out


def write_rttm(path: Path, rid: str, segs: list[tuple[float, float, str]]) -> None:
    with open(path, "w", encoding="utf-8") as f:
        for s, e, k in sorted(segs):
            f.write(f"SPEAKER {rid} 1 {s:.3f} {e - s:.3f} <NA> <NA> {k} <NA> <NA>\n")


def to_16k_mono(y: np.ndarray, sr: int) -> np.ndarray:
    from scipy.signal import resample_poly

    if y.ndim == 2:
        y = y.mean(1)
    if sr != C.SAMPLE_RATE:
        g = np.gcd(sr, C.SAMPLE_RATE)
        y = resample_poly(y, C.SAMPLE_RATE // g, sr // g)
    return y.astype(np.float32)


def load(folder: Path) -> dict:
    """Returns {"name", "folder", "recordings": [{"id", "wav", "duration", "ref", "uem", "speakers"}]}."""
    folder = Path(folder).resolve()
    meta = {}
    if (folder / "dataset.json").exists():
        meta = json.loads((folder / "dataset.json").read_text(encoding="utf-8"))
    name = meta.get("name") or folder.name
    audio = {}
    for p in sorted(folder.iterdir()):
        if p.suffix.lower() in AUDIO_EXT:
            if p.stem in audio:
                raise SystemExit(f"Zwei Audiodateien heißen {p.stem}: {audio[p.stem].name}, {p.name}")
            audio[p.stem] = p
    if not audio:
        raise SystemExit(f"Keine Audiodateien in {folder} ({', '.join(AUDIO_EXT)})")
    order = meta.get("order") or sorted(audio)
    cache = C.CACHE_DIR / "real" / name
    cache.mkdir(parents=True, exist_ok=True)
    recs = []
    for rid in order:
        if rid not in audio:
            raise SystemExit(f"{rid}: Audiodatei fehlt")
        if (folder / f"{rid}.rttm").exists():
            ref = _read_rttm(folder / f"{rid}.rttm")
        elif (folder / f"{rid}.txt").exists():
            ref = _read_labels(folder / f"{rid}.txt")
        else:
            raise SystemExit(f"{rid}: Referenz fehlt ({rid}.rttm oder {rid}.txt)")
        if not ref:
            raise SystemExit(f"{rid}: Referenz ist leer")
        src = audio[rid]
        h = hashlib.sha256(f"{src.stat().st_size}:{src.stat().st_mtime_ns}".encode()).hexdigest()[:12]
        wav = cache / f"{rid}.{h}.16k.wav"
        if not wav.exists():
            y, sr = sf.read(src, dtype="float32", always_2d=False)
            sf.write(wav, to_16k_mono(y, sr), C.SAMPLE_RATE, subtype="FLOAT")
        dur = sf.info(wav).duration
        uem = _read_uem(folder / f"{rid}.uem") if (folder / f"{rid}.uem").exists() else [(0.0, dur)]
        # speakers = those with speech in the scored region (oracle speaker count, recurring speakers)
        scored = [(s, e, k) for s, e, k in ref if any(min(e, ue) - max(s, us) > 0 for us, ue in uem)]
        if not scored:
            raise SystemExit(f"{rid}: keine Referenz-Sprache im gewerteten Bereich ({rid}.uem)")
        recs.append({"id": rid, "wav": str(wav), "duration": dur, "ref": ref, "uem": uem,
                     "speakers": sorted({k for *_, k in scored})})
    return {"name": name, "folder": str(folder), "meta": meta, "recordings": recs}


def recurring(recs: list[dict]) -> bool:
    """True if at least one named speaker appears in more than one recording."""
    seen: dict[str, int] = {}
    for r in recs:
        for k in r["speakers"]:
            if not k.startswith("_"):
                seen[k] = seen.get(k, 0) + 1
    return any(v > 1 for v in seen.values())
