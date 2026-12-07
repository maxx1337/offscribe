"""Download pinned datasets and models from Hugging Face into bench/.cache."""

from __future__ import annotations

from pathlib import Path

from huggingface_hub import hf_hub_download

from . import config as C


def _get(repo: str, filename: str, revision: str, repo_type: str, local_dir: Path) -> Path:
    local_dir.mkdir(parents=True, exist_ok=True)
    target = local_dir / filename
    if target.exists() and target.stat().st_size > 0:
        return target
    print(f"  download {repo}@{revision[:8]}:{filename}", flush=True)
    p = hf_hub_download(repo_id=repo, filename=filename, revision=revision,
                        repo_type=repo_type, local_dir=str(local_dir))
    return Path(p)


def dataset_file(name: str, filename: str) -> Path:
    d = C.DATASETS[name]
    return _get(d["repo"], filename, d["revision"], "dataset", C.DATA_DIR / name)


def download_datasets() -> None:
    for name, d in C.DATASETS.items():
        for f in d["files"]:
            dataset_file(name, f)


def asr_model_dir(name: str) -> Path:
    return C.MODEL_DIR / "asr" / name


def asr_model_paths(name: str) -> dict[str, Path]:
    m = C.ASR_MODELS[name]
    d = asr_model_dir(name)
    return {k: _get(m["repo"], f, m["revision"], "model", d) for k, f in m["files"].items()}


def vad_path() -> Path:
    v = C.VAD_MODEL
    return _get(v["repo"], v["file"], v["revision"], "model", C.MODEL_DIR / "vad")


def segmentation_path(name: str = C.SEGMENTATION_DEFAULT) -> Path:
    s = C.SEGMENTATION_MODELS[name]
    sub = "segmentation" if name == C.SEGMENTATION_DEFAULT else f"segmentation/{name}"
    return _get(s["repo"], s["file"], s["revision"], "model", C.MODEL_DIR / sub)


def embedding_path(name: str) -> Path:
    e = C.EMBEDDING_MODELS[name]
    return _get(C.EMBEDDING_REPO, e["file"], C.EMBEDDING_REVISION, "model", C.MODEL_DIR / "embedding")


def download_models(asr: list[str] | None = None) -> None:
    for name in asr or list(C.ASR_MODELS):
        asr_model_paths(name)
    vad_path()
    segmentation_path()
    # further candidates (diarize-real) are downloaded on demand
    for name in C.EMBEDDING_BASELINE:
        embedding_path(name)


def dir_size(path: Path) -> int:
    return sum(p.stat().st_size for p in Path(path).rglob("*") if p.is_file() and ".cache" not in p.relative_to(path).parts[:1])


def files_size(paths) -> int:
    return sum(Path(p).stat().st_size for p in paths)
