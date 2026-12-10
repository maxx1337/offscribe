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
    # Second ASR set (conv.py): free speech
    "voxpopuli": {
        "repo": "facebook/voxpopuli",
        "revision": "42f01879c780b4a2e90ec0b4f616c2ece526e4f1",
        "files": ["de/test-00000-of-00001.parquet"],
        "license": "CC0-1.0 (Transkripte und Audio laut Datensatzkarte)",
        "split": "de / test",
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
# kind: transducer | whisper | canary | online_transducer | qwen3 | cohere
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
    # --- Second round (2026-12-08): newer and German fine-tuned models, see docs/benchmark.md ------------------
    "whisper-large-v3-turbo-german-int8": {
        "repo": "MolyProduction/whisper-large-v3-turbo-german-sherpa-onnx",
        "revision": "bb2ccd30b11bf0a90cc676920d04da6552a84eb8",
        "kind": "whisper",
        "files": {"encoder": "large-v3-turbo-encoder.int8.onnx", "decoder": "large-v3-turbo-decoder.int8.onnx",
                  "tokens": "large-v3-turbo-tokens.txt"},
        "params": "0.8 B",
        "license": "Apache-2.0 (primeline), Export-Repo: MIT",
        "license_source": "primeline/whisper-large-v3-turbo-german (HF-Karte); Community-Export, nicht vom sherpa-onnx-Projekt",
        "upstream": "primeline/whisper-large-v3-turbo-german",
    },
    "canary-1b-v2-int8": {
        "repo": "fussraider/canary-1b-v2-sherpa-onnx-int8",
        "revision": "4651944c4e30d708a566cd561867925ea0dccfa9",
        "kind": "canary",
        "files": {"encoder": "encoder.int8.onnx", "decoder": "decoder.int8.onnx", "tokens": "tokens.txt"},
        "params": "0.98 B",
        "license": "CC-BY-4.0",
        "license_source": "nvidia/canary-1b-v2 (HF); Community-Export mit Skript im Repo",
        "upstream": "nvidia/canary-1b-v2",
    },
    "qwen3-asr-0.6b-int8": {
        "repo": "csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25",
        "revision": "68818b2313fe77bd06f6a7c5068ff3ef59d02b8a",
        "kind": "qwen3",
        "files": {"conv_frontend": "conv_frontend.onnx", "encoder": "encoder.int8.onnx",
                  "decoder": "decoder.int8.onnx", "merges": "tokenizer/merges.txt",
                  "vocab": "tokenizer/vocab.json", "tokenizer_config": "tokenizer/tokenizer_config.json"},
        "params": "0.6 B",
        "license": "Apache-2.0",
        "license_source": "Qwen/Qwen3-ASR-0.6B (HF-Karte, nicht einzeln geprüft)",
        "upstream": "Qwen/Qwen3-ASR-0.6B",
    },
    "cohere-transcribe-int8": {
        "repo": "csukuangfj2/sherpa-onnx-cohere-transcribe-14-lang-int8-2026-04-01",
        "revision": "156a470cf08eefe706a0004f3c52d9ee567ca7a0",
        "kind": "cohere",
        "files": {"encoder": "encoder.int8.onnx", "encoder_data": "encoder.int8.onnx.data",
                  "decoder": "decoder.int8.onnx", "tokens": "tokens.txt"},
        "params": "2 B",
        "license": "Apache-2.0",
        "license_source": "CohereLabs/cohere-transcribe-03-2026 (HF-Blog), nur als Obergrenze: zu groß fürs Handy",
        "upstream": "CohereLabs/cohere-transcribe-03-2026",
    },
    # Cohere Transcribe 2 Nano (released 2026-12-04), 4-bit export of a third party, created 2026-12-08.
    "cohere-transcribe-2-nano-int4": {
        "repo": "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4",
        "revision": "3091c248d38d4a3f4b139c8d08e51c542cc09525",
        "kind": "cohere",
        "files": {"encoder": "encoder.onnx", "encoder_data": "encoder.onnx.data",
                  "decoder": "decoder.onnx", "decoder_data": "decoder.onnx.data", "tokens": "tokens.txt"},
        "params": "0.45 B",
        "license": "Apache-2.0",
        "license_source": "CohereLabs/cohere-transcribe-2.0-nano (HF-Metadaten); Export Sporer (HF), Gewichte von "
                          "whisperian/melser (int4, nicht neu quantisiert)",
        "upstream": "CohereLabs/cohere-transcribe-2.0-nano",
    },
    "zipformer-de-kroko-streaming": {
        "repo": "csukuangfj/sherpa-onnx-streaming-zipformer-de-kroko-2025-08-06",
        "revision": "887db3d083240198c2d2b99fb66cfcfe6948ced8",
        "kind": "online_transducer",
        "files": {"encoder": "encoder.onnx", "decoder": "decoder.onnx",
                  "joiner": "joiner.onnx", "tokens": "tokens.txt"},
        "params": "≈0.02 B (aus Dateigröße geschätzt)",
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

SEGMENTATION_MODELS = {
    "pyannote-3.0": {
        "repo": "csukuangfj/sherpa-onnx-pyannote-segmentation-3-0",
        "revision": "9403a6902bb58e3d5ae8c7e77c3422de279db2e0",
        "file": "model.int8.onnx",
        "license": "MIT",
        "license_source": "pyannote/segmentation-3.0 (HF-Metadaten mit, Original gated), LICENSE-Datei im Mirror",
    },
    # Alternative segmentation (fine-tuned pyannote architecture). NON-COMMERCIAL licence, only for comparison.
    "reverb-v1": {
        "repo": "csukuangfj/sherpa-onnx-reverb-diarization-v1",
        "revision": "d6a516efb21b1d22cb1c7baae704acacaa3ff71a",
        "file": "model.int8.onnx",
        "license": "nicht kommerziell (Rev 'reverb' Lizenz)",
        "license_source": "README und LICENSE im Mirror; Original Revai/reverb-diarization-v1 (gated)",
    },
}
# Segmentation of pyannote community-1 (CC BY 4.0), the app's model since E-026. Not on HF in sherpa-onnx form:
# exported by tools/export_community1_segmentation.py (to .cache/models/segmentation-community-1/model.onnx, used by
# offbench/diarize_room.py) and published byte-identical in maxx1337/offscribe-models.
SEGMENTATION_COMMUNITY1 = {
    "url": "https://raw.githubusercontent.com/maxx1337/offscribe-models/f5d2ca08ad967cd99490e06253fb6d18f45172a3/"
           "speakers/pyannote-community-1-segmentation/segmentation-community-1.onnx",
    "sha256": "4025bba0905b13ac24f2530aac4892c85a0371895ff40e2fb8347d172c9e401c",
    "source": "pyannote-community/speaker-diarization-community-1@8a527374977391da736e0daaef26855d949d9685",
    "license": "CC-BY-4.0",
}
SEGMENTATION_DEFAULT = "pyannote-3.0"
SEGMENTATION_MODEL = SEGMENTATION_MODELS[SEGMENTATION_DEFAULT]  # used by the synthetic-meeting benchmark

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
    "wespeaker-resnet34-LM-voxceleb": {
        "file": "wespeaker_en_voxceleb_resnet34_LM.onnx",
        "train_data": "VoxCeleb",
        "license": "CC-BY-4.0",
        "license_source": "Wespeaker/wespeaker-voxceleb-resnet34-LM (HF-Metadaten)",
    },
    "nemo-titanet-small": {
        "file": "nemo_en_titanet_small.onnx",
        "train_data": "VoxCeleb, Fisher, Switchboard, LibriSpeech, SRE",
        "license": "CC-BY-4.0",
        "license_source": "NVIDIA TitaNet (titanet_large auf HF: cc-by-4.0; small analog, nicht einzeln geprüft)",
    },
    # --- further candidates (all in the same sherpa-onnx repo and revision) -------------------
    "3dspeaker-campplus-zh-cn-common": {
        "file": "3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx",
        "train_data": "200k Sprecher zh (3D-Speaker 'common')",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand, nicht geprüft)",
    },
    "3dspeaker-eres2net-en-voxceleb": {
        "file": "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx",
        "train_data": "VoxCeleb",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand, nicht geprüft)",
    },
    "3dspeaker-eres2net-base-200k": {
        "file": "3dspeaker_speech_eres2net_base_200k_sv_zh-cn_16k-common.onnx",
        "train_data": "200k Sprecher zh (3D-Speaker 'common')",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand, nicht geprüft)",
    },
    "3dspeaker-eres2netv2-common": {
        "file": "3dspeaker_speech_eres2netv2_sv_zh-cn_16k-common.onnx",
        "train_data": "200k Sprecher zh (3D-Speaker 'common')",
        "license": "Apache-2.0",
        "license_source": "3D-Speaker / ModelScope (nach Kenntnisstand, nicht geprüft)",
    },
    "wespeaker-campplus-LM-voxceleb": {
        "file": "wespeaker_en_voxceleb_CAM++_LM.onnx",
        "train_data": "VoxCeleb",
        "license": "CC-BY-4.0",
        "license_source": "WeSpeaker VoxCeleb-Modelle (nach Kenntnisstand, nicht geprüft)",
    },
    "nemo-titanet-large": {
        "file": "nemo_en_titanet_large.onnx",
        "train_data": "VoxCeleb, Fisher, Switchboard, LibriSpeech, SRE",
        "license": "CC-BY-4.0",
        "license_source": "nvidia/speakerverification_en_titanet_large (HF-Metadaten, nicht geprüft)",
    },
    "nemo-speakernet": {
        "file": "nemo_en_speakerverification_speakernet.onnx",
        "train_data": "VoxCeleb, Fisher, Switchboard, LibriSpeech, SRE",
        "license": "CC-BY-4.0",
        "license_source": "NVIDIA NeMo (nach Kenntnisstand, nicht geprüft)",
    },
}
# The four models measured first (docs/benchmark.md); `run.py diarize` uses them unless told otherwise.
EMBEDDING_BASELINE = ["3dspeaker-campplus-zh_en-advanced", "3dspeaker-campplus-en-voxceleb",
                      "wespeaker-resnet34-LM-voxceleb", "nemo-titanet-small"]
# Larger exports in the repo (ERes2Net large 116 MB, ERes2Net common 221 MB, ResNet152/221/293 79–114 MB)
# are left out: too big for the app next to the ASR model.

# Real German conversations for the speaker comparison (tools/prepare_callhome_de.py).
# TalkBank CallHome German, remastered: full calls in stereo (one side per channel), no speaker labels;
# the reference is derived per channel with Silero VAD. Licence non-commercial: evaluation only, never committed.
CALLHOME_DE = {
    "repo": "BrunoHays/callhome-telephony",
    "revision": "1d5dbbc6b34f9afe00b6f9665c3507499e3a7805",
    "files": ["de-full/test-00000-of-00003.parquet"],
    "license": "CC-BY-NC-SA-4.0",
    "source": "TalkBank CABank CallHome German (LDC), 8 kHz Telefon",
}
