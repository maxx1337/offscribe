#!/usr/bin/env bash
# Downloads the speaker embedding model 3D-Speaker CAM++ zh_en advanced (28 MB, Apache-2.0) at a pinned
# Hugging Face revision and checks SHA-256 (same file as bench/offbench/config.py, E-013).
#
#   scripts/fetch-speaker-model.sh          -> models/speakers/                          (adb push for Android debug builds)
#   scripts/fetch-speaker-model.sh --test   -> androidApp/src/androidTest/assets/speakers/ (instrumented tests)
#   scripts/fetch-speaker-model.sh --ios    -> iosApp/Vendor/models/speakers/            (into the iOS app, see project.yml)
#
# Android release builds fetch it themselves (Gradle task fetchSpeakerEmbeddingModel). All targets are gitignored.
# Only a public model file is fetched. Nothing is uploaded.
set -euo pipefail

REPO="csukuangfj/speaker-embedding-models"
REVISION="a8055d6daef723a6a4ecf4de233708575bf4994f"
FILE="3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
SHA256="53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
case "${1:-}" in
  --test) DEST="$ROOT/androidApp/src/androidTest/assets/speakers" ;;
  --ios) DEST="$ROOT/iosApp/Vendor/models/speakers" ;;
  "") DEST="$ROOT/models/speakers" ;;
  *) echo "Unbekannte Option: $1"; exit 2 ;;
esac
mkdir -p "$DEST"

if command -v shasum >/dev/null; then SHA256_CMD=(shasum -a 256); else SHA256_CMD=(sha256sum); fi
sha256_of() { "${SHA256_CMD[@]}" "$1" | cut -d' ' -f1; }

target="$DEST/$FILE"
if [[ -f "$target" && "$(sha256_of "$target")" == "$SHA256" ]]; then
  echo "ok      $FILE"
else
  echo "fetch   $FILE"
  curl -fsSL --retry 4 -o "$target.part" "https://huggingface.co/$REPO/resolve/$REVISION/$FILE"
  actual="$(sha256_of "$target.part")"
  [[ "$actual" == "$SHA256" ]] || { echo "SHA-256 von $FILE stimmt nicht: $actual"; exit 1; }
  mv "$target.part" "$target"
fi
echo "Sprechermodell in $DEST"
if [[ -z "${1:-}" ]]; then
  echo "Aufs Handy (Debug-Build): adb push \"$target\" /sdcard/Android/data/de.offscribe.android/files/models/speakers/$FILE"
fi
