"""ASR benchmark. Each model runs in its own subprocess (clean peak-RSS measurement)."""

from __future__ import annotations

import json
import os
import resource
import subprocess
import sys
import time
from pathlib import Path

import numpy as np
import soundfile as sf

from . import config as C
from .data import load_asr_manifest, load_meetings
from .download import asr_model_paths, files_size, vad_path
from .metrics import normalize_de, wer_cer

ASR_RESULTS = C.RESULTS_DIR / "asr"
CONV_RESULTS = C.RESULTS_DIR / "asr_conv"  # second set: free speech and room (conv.py)
LONGFORM_MEETINGS = 4  # first N synthetic meetings are also transcribed long-form (VAD + ASR)


def _rss_mb() -> float:
    with open("/proc/self/status") as f:
        for line in f:
            if line.startswith("VmRSS:"):
                return int(line.split()[1]) / 1024
    return float("nan")


def _peak_rss_mb() -> float:
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024


class Recognizer:
    """Uniform wrapper around sherpa-onnx offline/online recognizers."""

    def __init__(self, name: str, num_threads: int):
        import sherpa_onnx as so

        self.name = name
        m = C.ASR_MODELS[name]
        p = {k: str(v) for k, v in asr_model_paths(name).items()}
        self.files = list(p.values())
        self.kind = m["kind"]
        if self.kind == "transducer":
            self.rec = so.OfflineRecognizer.from_transducer(
                encoder=p["encoder"], decoder=p["decoder"], joiner=p["joiner"], tokens=p["tokens"],
                num_threads=num_threads, model_type=m.get("model_type", "transducer"),
                decoding_method="greedy_search")
        elif self.kind == "whisper":
            self.rec = so.OfflineRecognizer.from_whisper(
                encoder=p["encoder"], decoder=p["decoder"], tokens=p["tokens"],
                language="de", task="transcribe", num_threads=num_threads)
        elif self.kind == "canary":
            self.rec = so.OfflineRecognizer.from_nemo_canary(
                encoder=p["encoder"], decoder=p["decoder"], tokens=p["tokens"],
                src_lang="de", tgt_lang="de", num_threads=num_threads)
        elif self.kind == "qwen3":
            # Qwen3-ASR has no fixed language in sherpa-onnx: it detects the language itself.
            self.rec = so.OfflineRecognizer.from_qwen3_asr(
                conv_frontend=p["conv_frontend"], encoder=p["encoder"], decoder=p["decoder"],
                tokenizer=str(Path(p["vocab"]).parent), num_threads=num_threads)
        elif self.kind == "cohere":
            self.rec = so.OfflineRecognizer.from_cohere_transcribe(
                encoder=p["encoder"], decoder=p["decoder"], tokens=p["tokens"], language="de",
                num_threads=num_threads)
        elif self.kind == "online_transducer":
            self.rec = so.OnlineRecognizer.from_transducer(
                tokens=p["tokens"], encoder=p["encoder"], decoder=p["decoder"], joiner=p["joiner"],
                num_threads=num_threads, sample_rate=C.SAMPLE_RATE, decoding_method="greedy_search")
        else:
            raise ValueError(self.kind)

    def __call__(self, x: np.ndarray) -> str:
        if self.kind == "online_transducer":
            s = self.rec.create_stream()
            s.accept_waveform(C.SAMPLE_RATE, x)
            s.accept_waveform(C.SAMPLE_RATE, np.zeros(int(0.6 * C.SAMPLE_RATE), np.float32))
            s.input_finished()
            while self.rec.is_ready(s):
                self.rec.decode_stream(s)
            return self.rec.get_result(s)
        s = self.rec.create_stream()
        s.accept_waveform(C.SAMPLE_RATE, x)
        self.rec.decode_stream(s)
        return s.result.text


def _vad_segments(x: np.ndarray, num_threads: int) -> list[tuple[float, np.ndarray]]:
    import sherpa_onnx as so

    cfg = so.VadModelConfig()
    cfg.silero_vad.model = str(vad_path())
    cfg.silero_vad.threshold = 0.5
    cfg.silero_vad.min_silence_duration = 0.25
    cfg.silero_vad.min_speech_duration = 0.25
    cfg.silero_vad.max_speech_duration = 20.0  # keep segments < Whisper's 30 s window
    cfg.sample_rate = C.SAMPLE_RATE
    cfg.num_threads = 1
    vad = so.VoiceActivityDetector(cfg, buffer_size_in_seconds=120)
    win = cfg.silero_vad.window_size
    out = []
    for i in range(0, len(x), win):
        vad.accept_waveform(x[i:i + win])
        while not vad.empty():
            out.append((vad.front.start / C.SAMPLE_RATE, np.array(vad.front.samples, np.float32)))
            vad.pop()
    vad.flush()
    while not vad.empty():
        out.append((vad.front.start / C.SAMPLE_RATE, np.array(vad.front.samples, np.float32)))
        vad.pop()
    return out


def worker(name: str, num_threads: int, limit: int | None, longform: int, test_set: str = "base") -> dict:
    """Runs inside the subprocess."""
    import sherpa_onnx as so

    from .conv import load_conv_manifest

    items = load_conv_manifest() if test_set == "conv" else load_asr_manifest()
    if limit:
        items = items[:limit]
    rss0 = _rss_mb()
    t0 = time.perf_counter()
    rec = Recognizer(name, num_threads)
    load_sec = time.perf_counter() - t0
    rss_loaded = _rss_mb()

    # warm-up (not timed)
    x0, _ = sf.read(C.BENCH_DIR / items[0]["wav"], dtype="float32")
    rec(x0)

    per_utt = []
    for it in items:
        x, sr = sf.read(C.BENCH_DIR / it["wav"], dtype="float32")
        t = time.perf_counter()
        hyp = rec(x)
        dt = time.perf_counter() - t
        per_utt.append({"id": it["id"], "corpus": it["corpus"], "duration": it["duration"],
                        "decode_sec": dt, "ref": it["ref"], "hyp": hyp,
                        "ref_norm": normalize_de(it["ref"]), "hyp_norm": normalize_de(hyp)})
        print(f"[{name}] {it['id']} rtf={dt / it['duration']:.3f}", flush=True)

    def agg(rows):
        m = wer_cer([r["ref"] for r in rows], [r["hyp"] for r in rows])
        audio = sum(r["duration"] for r in rows)
        dec = sum(r["decode_sec"] for r in rows)
        m.update({"n": len(rows), "audio_sec": audio, "decode_sec": dec, "rtf": dec / audio})
        return m

    result = {
        "model": name,
        "num_threads": num_threads,
        "sherpa_onnx_version": so.__version__ if hasattr(so, "__version__") else None,
        "model_bytes": files_size(rec.files),
        "load_sec": load_sec,
        "rss_before_load_mb": rss0,
        "rss_after_load_mb": rss_loaded,
        "overall": agg(per_utt),
        "by_corpus": {c: agg([r for r in per_utt if r["corpus"] == c])
                      for c in sorted({r["corpus"] for r in per_utt})},
    }

    # long-form: VAD + ASR on synthetic meetings
    lf = []
    for mt in load_meetings()[:longform]:
        y, _ = sf.read(C.BENCH_DIR / mt["wav"], dtype="float32")
        t = time.perf_counter()
        segs = _vad_segments(y, num_threads)
        t_vad = time.perf_counter() - t
        seg_hyps = [rec(s) for _, s in segs]
        dt = time.perf_counter() - t
        hyp = " ".join(seg_hyps)
        ref = " ".join(sg["text"] for sg in mt["segments"])
        m = wer_cer([ref], [hyp])
        m.update({"meeting": mt["id"], "audio_sec": mt["duration"], "decode_sec": dt,
                  "vad_sec": t_vad, "n_vad_segments": len(segs), "rtf": dt / mt["duration"],
                  "segments": [{"start": round(st, 2), "dur": round(len(s) / C.SAMPLE_RATE, 2), "hyp": h}
                               for (st, s), h in zip(segs, seg_hyps)],
                  "ref_norm": normalize_de(ref), "hyp_norm": normalize_de(hyp)})
        lf.append(m)
        print(f"[{name}] longform {mt['id']} wer={m['wer']:.3f} rtf={m['rtf']:.3f}", flush=True)
    if lf:
        errs = sum(m["substitutions"] + m["deletions"] + m["insertions"] for m in lf)
        words = sum(m["ref_words"] for m in lf)
        result["longform"] = {"meetings": lf, "wer": errs / words,
                              "audio_sec": sum(m["audio_sec"] for m in lf),
                              "rtf": sum(m["decode_sec"] for m in lf) / sum(m["audio_sec"] for m in lf)}
    result["peak_rss_mb"] = _peak_rss_mb()
    result["per_utterance"] = per_utt
    return result


def run(models: list[str], num_threads: int, limit: int | None, longform: int, test_set: str = "base") -> None:
    results = CONV_RESULTS if test_set == "conv" else ASR_RESULTS
    results.mkdir(parents=True, exist_ok=True)
    for name in models:
        out = results / f"{name}.json"
        cmd = [sys.executable, "-I", str(C.BENCH_DIR / "run.py"), "asr-worker", "--model", name,
               "--threads", str(num_threads), "--longform", str(longform), "--out", str(out),
               "--set", test_set]
        if limit:
            cmd += ["--limit", str(limit)]
        print(">>", " ".join(cmd), flush=True)
        env = dict(os.environ, OMP_NUM_THREADS=str(num_threads))
        r = subprocess.run(cmd, env=env)
        if r.returncode != 0:
            print(f"!! {name} failed with exit code {r.returncode}", flush=True)
            with open(out.with_suffix(".failed.json"), "w") as f:
                json.dump({"model": name, "returncode": r.returncode}, f)


def worker_main(name, threads, limit, longform, out, test_set="base") -> None:
    res = worker(name, threads, limit, longform, test_set)
    with open(out, "w", encoding="utf-8") as f:
        json.dump(res, f, ensure_ascii=False, indent=1)
    o = res["overall"]
    print(f"== {name}: WER={o['wer']:.4f} CER={o['cer']:.4f} RTF={o['rtf']:.3f} "
          f"peakRSS={res['peak_rss_mb']:.0f} MB", flush=True)
