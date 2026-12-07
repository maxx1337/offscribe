"""Text normalisation + WER/CER, diarization error rate, speaker-ID helpers."""

from __future__ import annotations

import re
import unicodedata

import jiwer
import numpy as np
from num2words import num2words
from scipy.optimize import linear_sum_assignment

# ---------------------------------------------------------------------------
# German text normalisation (applied identically to reference and hypothesis)
# ---------------------------------------------------------------------------
_SYMBOLS = {"%": " prozent ", "€": " euro ", "$": " dollar ", "&": " und ", "°": " grad ",
            "§": " paragraf ", "+": " plus "}


def _num_to_words(m: re.Match) -> str:
    s = m.group(0)
    if "," in s:  # German decimal comma
        a, b = s.split(",", 1)
        return f" {num2words(int(a), lang='de')} komma " + " ".join(num2words(int(d), lang="de") for d in b) + " "
    n = int(s.replace(".", ""))
    if 1100 <= n <= 1999 and "." not in s:  # read like a year
        return f" {num2words(n, lang='de', to='year')} "
    return f" {num2words(n, lang='de')} "


def normalize_de(text: str) -> str:
    t = unicodedata.normalize("NFC", text)
    for k, v in _SYMBOLS.items():
        t = t.replace(k, v)
    # numbers: 1.000.000 / 2,5 / 1990
    t = re.sub(r"\d{1,3}(?:\.\d{3})+(?!\d)|\d+,\d+|\d+", _num_to_words, t)
    t = t.lower().replace("ß", "ss")
    t = t.replace("-", " ")
    t = re.sub(r"[^\w\s]", " ", t)  # punctuation (keeps umlauts)
    t = t.replace("_", " ")
    return re.sub(r"\s+", " ", t).strip()


def wer_cer(refs: list[str], hyps: list[str]) -> dict:
    r = [normalize_de(x) for x in refs]
    h = [normalize_de(x) for x in hyps]
    # jiwer cannot handle empty references
    pairs = [(a, b) for a, b in zip(r, h) if a]
    r, h = [p[0] for p in pairs], [p[1] for p in pairs]
    out = jiwer.process_words(r, h)
    words = sum(len(x.split()) for x in r)
    return {
        "wer": out.wer,
        "substitutions": out.substitutions,
        "deletions": out.deletions,
        "insertions": out.insertions,
        "ref_words": words,
        "cer": jiwer.cer(r, h),
    }


# ---------------------------------------------------------------------------
# Diarization error rate
# ---------------------------------------------------------------------------
def der(ref: list[tuple[float, float, str]], hyp: list[tuple[float, float, str]],
        collar: float = 0.25, step: float = 0.01, uem: list[tuple[float, float]] | None = None) -> dict:
    """Frame-based DER with optimal one-to-one speaker mapping (Hungarian).

    collar: seconds excluded on *each side* of every reference boundary (NIST md-eval
    convention; equals pyannote.metrics `collar=2*collar`). Overlap in reference and
    hypothesis is supported (frames with several speakers count each speaker, like md-eval).
    uem: scored regions; frames outside are ignored (default: everything).
    """
    end = max([e for _, e, _ in ref] + [e for _, e, _ in hyp] + [0.0])
    n = int(np.ceil(end / step)) + 1
    ref_spk = sorted({s for *_, s in ref})
    hyp_spk = sorted({s for *_, s in hyp})
    R = np.zeros((len(ref_spk), n), bool)
    H = np.zeros((max(len(hyp_spk), 1), n), bool)
    for s, e, k in ref:
        R[ref_spk.index(k), int(round(s / step)):int(round(e / step))] = True
    for s, e, k in hyp:
        H[hyp_spk.index(k), int(round(s / step)):int(round(e / step))] = True
    mask = np.ones(n, bool)
    n_ref_spk, n_hyp_spk = len(ref_spk), len(hyp_spk)
    if uem is not None:
        mask[:] = False
        for s, e in uem:
            mask[int(round(s / step)):int(round(e / step))] = True
        # speakers counted only where scored
        n_ref_spk = int(R[:, mask].any(1).sum())
        n_hyp_spk = int(H[:, mask].any(1).sum()) if hyp_spk else 0
    if collar > 0:
        c = int(round(collar / step))
        for s, e, _ in ref:
            for b in (int(round(s / step)), int(round(e / step))):
                mask[max(0, b - c):b + c] = False
    R, H = R[:, mask], H[:, mask]
    n_ref = R.sum(0)
    n_hyp = H.sum(0)
    total = n_ref.sum()
    # optimal mapping
    overlap = (R[:, None, :] & H[None, :, :]).sum(-1).astype(float)
    ri, hi = linear_sum_assignment(-overlap)
    correct = np.zeros(R.shape[1], int)
    for a, b in zip(ri, hi):
        correct += (R[a] & H[b])
    miss = np.maximum(n_ref - n_hyp, 0).sum()
    fa = np.maximum(n_hyp - n_ref, 0).sum()
    conf = (np.minimum(n_ref, n_hyp) - correct).sum()
    mapping = {hyp_spk[b]: ref_spk[a] for a, b in zip(ri, hi) if overlap[a, b] > 0} if hyp_spk else {}
    return {
        "der": float((miss + fa + conf) / total) if total else 0.0,
        "miss": float(miss / total),
        "false_alarm": float(fa / total),
        "confusion": float(conf / total),
        "ref_seconds": float(total * step),
        "mapping": mapping,
        "n_ref_speakers": n_ref_spk,
        "n_hyp_speakers": n_hyp_spk,
    }


def der_pyannote(ref, hyp, collar: float = 0.25) -> float:
    """Cross-check with pyannote.metrics (collar given per side, converted)."""
    from pyannote.core import Annotation, Segment
    from pyannote.metrics.diarization import DiarizationErrorRate

    def ann(segs):
        a = Annotation()
        for i, (s, e, k) in enumerate(segs):
            a[Segment(s, e), i] = k
        return a

    return float(DiarizationErrorRate(collar=2 * collar, skip_overlap=False)(ann(ref), ann(hyp)))


# ---------------------------------------------------------------------------
# Speaker verification helpers
# ---------------------------------------------------------------------------
def l2norm(x: np.ndarray) -> np.ndarray:
    return x / (np.linalg.norm(x, axis=-1, keepdims=True) + 1e-12)


def eer(scores: np.ndarray, labels: np.ndarray) -> tuple[float, float]:
    """Equal error rate and the threshold where it occurs. labels: 1 = same speaker."""
    order = np.argsort(-scores)
    s, l = scores[order], labels[order]
    tp = np.cumsum(l)
    fp = np.cumsum(1 - l)
    P, N = l.sum(), (1 - l).sum()
    frr = 1 - tp / P
    far = fp / N
    i = int(np.argmin(np.abs(frr - far)))
    return float((frr[i] + far[i]) / 2), float(s[i])
