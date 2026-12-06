"""Fixed configuration: paths, pinned dataset/model revisions, licenses, seeds.

Every revision is a Hugging Face commit SHA, so a run is reproducible as long as the
repositories exist. Licenses: from the HF metadata where available, otherwise from the
upstream project (see `license_source`).
"""

from __future__ import annotations

from pathlib import Path

BENCH_DIR = Path(__file__).resolve().parent.parent
CACHE_DIR = BENCH_DIR / ".cache"
DATA_DIR = CACHE_DIR / "data"
MODEL_DIR = CACHE_DIR / "models"
AUDIO_DIR = CACHE_DIR / "audio"
RESULTS_DIR = BENCH_DIR / "results"

SEED = 20261206
NUM_THREADS = 4
SAMPLE_RATE = 16000

# ---------------------------------------------------------------------------
# Datasets
# ---------------------------------------------------------------------------
DATASETS = {
    "fleurs": {
        "repo": "google/fleurs",
        "revision": "70bb2e84b976b7e960aa89f1c648e09c59f894dd",
        "files": ["data/de_de/test.tsv", "data/de_de/audio/test.tar.gz"],
        "license": "CC-BY-4.0",
        "split": "de_de / test",
    },
    "mls": {
        "repo": "facebook/multilingual_librispeech",
        "revision": "2e83e61823b4c47dcbcb1980bb88601274127609",
        "files": ["german/test-00000-of-00001.parquet", "data/mls_german/metainfo.txt"],
        "license": "CC-BY-4.0",
        "split": "german / test",
    },
}

# ASR subset sizes (seeded random sample, see data.py)
ASR_N_FLEURS = 120
ASR_N_MLS = 100

# Synthetic meetings (see data.py)
MEETING_N_SPEAKERS_POOL = 20  # speakers taken from MLS test (10 F, 10 M)
MEETING_COUNT = 14

# ---------------------------------------------------------------------------
# Models
# ---------------------------------------------------------------------------
# kind: transducer | whisper | canary | online_transducer
ASR_MODELS = {
    "parakeet-tdt-0.6b-v3-int8": {
        "repo": "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
        "revision": "ed5d745623472f97cfc2e6c2916ee248798fc5a8",
        "kind": "transducer",
        "model_type": "nemo_transducer",
        "files": {"encoder": "encoder.int8.onnx", "decoder": "decoder.int8.onnx",
                  "joiner": "joiner.int8.onnx", "tokens": "tokens.txt"},
        "params": "0.6 B",
        "license": "CC-BY-4.0",
        "license_source": "nvidia/parakeet-tdt-0.6b-v3 (HF), Mirror-README",
        "upstream": "nvidia/parakeet-tdt-0.6b-v3",
    },
    "whisper-large-v3-turbo-int8": {
        "repo": "csukuangfj/sherpa-onnx-whisper-turbo",
        "revision": "2ca6ff69fc878651b770880507669577ac41c2ff",
        "kind": "whisper",
        "files": {"encoder": "turbo-encoder.int8.onnx", "decoder": "turbo-decoder.int8.onnx",
                  "tokens": "turbo-tokens.txt"},
        "params": "0.8 B",
        "license": "MIT",
        "license_source": "openai/whisper-large-v3-turbo (HF)",
        "upstream": "openai/whisper-large-v3-turbo",
    },
    "whisper-medium-int8": {
        "repo": "csukuangfj/sherpa-onnx-whisper-medium",
        "revision": "8c31d28503847560985df21f90e14f0c736e075e",
        "kind": "whisper",
        "files": {"encoder": "medium-encoder.int8.onnx", "decoder": "medium-decoder.int8.onnx",
                  "tokens": "medium-tokens.txt"},
        "params": "0.77 B",
        "license": "Apache-2.0 (HF-Karte) / MIT (OpenAI-GitHub)",
        "license_source": "openai/whisper-medium (HF-Metadaten: apache-2.0)",
        "upstream": "openai/whisper-medium",
    },
    "whisper-small-int8": {
        "repo": "csukuangfj/sherpa-onnx-whisper-small",
        "revision": "8f3c18b358db4d1f2fc1eae49d75cd20989e4309",
        "kind": "whisper",
        "files": {"encoder": "small-encoder.int8.onnx", "decoder": "small-decoder.int8.onnx",
                  "tokens": "small-tokens.txt"},
        "params": "0.24 B",
        "license": "Apache-2.0 (HF-Karte) / MIT (OpenAI-GitHub)",
        "license_source": "openai/whisper-small (HF-Metadaten: apache-2.0)",
        "upstream": "openai/whisper-small",
    },
    "fastconformer-de-large-int8": {
        "repo": "csukuangfj/sherpa-onnx-nemo-transducer-stt_de_fastconformer_hybrid_large_pc-int8",
        "revision": "df32693bc4328136c455af24035a5ee1ec708df0",
        "kind": "transducer",
        "model_type": "nemo_transducer",
        "files": {"encoder": "encoder.int8.onnx", "decoder": "decoder.int8.onnx",
                  "joiner": "joiner.int8.onnx", "tokens": "tokens.txt"},
        "params": "0.11 B",
        "license": "CC-BY-4.0",
        "license_source": "nvidia/stt_de_fastconformer_hybrid_large_pc (HF), Mirror-README",
        "upstream": "nvidia/stt_de_fastconformer_hybrid_large_pc",
    },
    "canary-180m-flash-int8": {
        "repo": "csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8",
        "revision": "9077164e0d3dd1d5353743e89ceaa1d3a770838c",
        "kind": "canary",
        "files": {"encoder": "encoder.int8.onnx", "decoder": "decoder.int8.onnx",
                  "tokens": "tokens.txt"},
        "params": "0.18 B",
        "license": "CC-BY-4.0",
        "license_source": "nvidia/canary-180m-flash (HF)",
        "upstream": "nvidia/canary-180m-flash",
    },
    "zipformer-de-kroko-streaming": {
        "repo": "csukuangfj/sherpa-onnx-streaming-zipformer-de-kroko-2025-08-06",
        "revision": "887db3d083240198c2d2b99fb66cfcfe6948ced8",
        "kind": "online_transducer",
        "files": {"encoder": "encoder.onnx", "decoder": "decoder.onnx",
                  "joiner": "joiner.onnx", "tokens": "tokens.txt"},
        "params": "~0.07 GB fp32 (Größe)",
        "license": "CC-BY-SA (Kroko Community-Modell; Version nicht genannt)",
        "license_source": "Banafo/Kroko-ASR README (HF); Mirror-README verweist dorthin",
        "upstream": "Banafo/Kroko-ASR",
    },
}

VAD_MODEL = {
    "repo": "csukuangfj/vad",
    "revision": "fba88cd2e921609e7675c3aaf51e0b9b295da4bc",
    "file": "silero_vad.onnx",
    "license": "MIT (snakers4/silero-vad)",
}

SEGMENTATION_MODEL = {
    "repo": "csukuangfj/sherpa-onnx-pyannote-segmentation-3-0",
    "revision": "9403a6902bb58e3d5ae8c7e77c3422de279db2e0",
    "file": "model.int8.onnx",
    "license": "MIT",
    "license_source": "pyannote/segmentation-3.0 (HF-Metadaten mit, Original gated), LICENSE-Datei im Mirror",
}

EMBEDDING_REPO = "csukuangfj/speaker-embedding-models"
EMBEDDING_REVISION = "a8055d6daef723a6a4ecf4de233708575bf4994f"
EMBEDDING_MODELS = {
    "3dspeaker-campplus-zh_en-advanced": {
        "file": "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
        "train_data": "200k Sprecher zh + en (3D-Speaker 'common')",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand)",
    },
    "3dspeaker-campplus-en-voxceleb": {
        "file": "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx",
        "train_data": "VoxCeleb",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand)",
    },
    "3dspeaker-eres2net-en-voxceleb": {
        "file": "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx",
        "train_data": "VoxCeleb",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand)",
    },
    "wespeaker-resnet34-LM-voxceleb": {
        "file": "wespeaker_en_voxceleb_resnet34_LM.onnx",
        "train_data": "VoxCeleb",
        "license": "CC-BY-4.0",
        "license_source": "Wespeaker/wespeaker-voxceleb-resnet34-LM (HF-Metadaten)",
    },
    "wespeaker-campplus-LM-voxceleb": {
        "file": "wespeaker_en_voxceleb_CAM++_LM.onnx",
        "train_data": "VoxCeleb",
        "license": "CC-BY-4.0 (folgt VoxCeleb)",
        "license_source": "WeSpeaker pretrained.md (nach Kenntnisstand)",
    },
    "nemo-titanet-small": {
        "file": "nemo_en_titanet_small.onnx",
        "train_data": "VoxCeleb, Fisher, Switchboard, LibriSpeech, SRE",
        "license": "CC-BY-4.0",
        "license_source": "NVIDIA TitaNet (titanet_large auf HF: cc-by-4.0; small analog, nicht einzeln geprüft)",
    },
}
