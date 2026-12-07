"""Diagnose: does the WeSpeaker ONNX model need per-utterance CMN that sherpa-onnx skips?

Compares speaker-verification EER (reference turns of the synthetic meetings) for
 (a) sherpa-onnx SpeakerEmbeddingExtractor
 (b) onnxruntime + kaldi fbank (80 dim, int16 scale, no dither) WITHOUT mean normalisation
 (c) the same WITH per-utterance cepstral mean normalisation (WeSpeaker recipe)
Run: .venv/bin/python tools/check_wespeaker_cmn.py [max_segments]
Diagnostic only; needs `pip install onnxruntime kaldi-native-fbank` (not in requirements.txt).
"""

import sys
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from offbench import config as C  # noqa: E402
from offbench.data import load_meetings  # noqa: E402
from offbench.diarize import _embed, _extractor  # noqa: E402
from offbench.download import embedding_path  # noqa: E402
from offbench.metrics import eer, l2norm  # noqa: E402


def fbank(x):
    import kaldi_native_fbank as knf

    opts = knf.FbankOptions()
    opts.frame_opts.dither = 0
    opts.frame_opts.samp_freq = 16000
    opts.mel_opts.num_bins = 80
    f = knf.OnlineFbank(opts)
    f.accept_waveform(16000, (x * 32768).tolist())
    f.input_finished()
    return np.stack([f.get_frame(i) for i in range(f.num_frames_ready)])


def main():
    import onnxruntime as ort

    limit = int(sys.argv[1]) if len(sys.argv) > 1 else 120
    name = "wespeaker-resnet34-LM-voxceleb"
    sess = ort.InferenceSession(str(embedding_path(name)), providers=["CPUExecutionProvider"])
    ext = _extractor(name, 4)
    segs = []
    for mt in load_meetings():
        y = sf.read(C.BENCH_DIR / mt["wav"], dtype="float32")[0]
        for sg in mt["segments"]:
            segs.append((sg["speaker"], y[int(sg["start"] * 16000):int(sg["end"] * 16000)]))
    segs = segs[:limit]
    labels = np.array([s for s, _ in segs])
    variants = {"sherpa": [], "ort_no_cmn": [], "ort_cmn": []}
    for _, x in segs:
        variants["sherpa"].append(_embed(ext, x))
        F = fbank(x).astype(np.float32)
        variants["ort_no_cmn"].append(sess.run(None, {"feats": F[None]})[0][0])
        variants["ort_cmn"].append(sess.run(None, {"feats": (F - F.mean(0))[None]})[0][0])
    iu = np.triu_indices(len(segs), 1)
    same = (labels[:, None] == labels[None, :])[iu].astype(int)
    for k, E in variants.items():
        E = l2norm(np.stack(E))
        print(f"{k:12s} EER={eer((E @ E.T)[iu], same)[0]:.4f}  (n={len(segs)})")


if __name__ == "__main__":
    main()
