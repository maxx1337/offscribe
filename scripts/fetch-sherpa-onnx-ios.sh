#!/usr/bin/env bash
# Fetches the prebuilt sherpa-onnx iOS libraries (static xcframeworks for sherpa-onnx and onnxruntime)
# into iosApp/Vendor/ (gitignored). Same version as the Android AAR (gradle/libs.versions.toml).
# Also fetches the small models that ship inside the app (E-009) into iosApp/Vendor/models/.
#
#   scripts/fetch-sherpa-onnx-ios.sh
#
# sherpa-onnx publishes no Swift package. Its maintainer mirrors the release archives on Hugging Face
# (csukuangfj2/sherpa-onnx-libs); we take a pinned commit and check SHA-256, see docs/entscheidungen.md (E-008).
set -euo pipefail

VERSION="1.13.4"
# Since 1.12.23 the maintainer mirrors the releases in csukuangfj2/sherpa-onnx-libs (E-022).
COMMIT="211ea017bb074571dc03aa134e5f334e9bc5a696"
SHA256="e03602895eee89aaac143848fa545f40f21376599e9116078e308c3b9b783199"
URL="https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/$COMMIT/sherpa-onnx-v$VERSION-ios.tar.bz2"

# Silero VAD (MIT), same file as bench/offbench/config.py and androidApp/build.gradle.kts (fetchSileroVad).
VAD_URL="https://huggingface.co/csukuangfj/vad/resolve/fba88cd2e921609e7675c3aaf51e0b9b295da4bc/silero_vad.onnx"
VAD_SHA256="a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28"
# Segmentation of pyannote community-1 (CC BY 4.0), our ONNX export in maxx1337/offscribe-models at a fixed commit
# (E-026); same file as bench/ and androidApp/build.gradle.kts (fetchPyannoteSegmentation).
# The speaker embedding model (28 MB) comes from scripts/fetch-speaker-model.sh --ios (E-013).
SEG_URL="https://raw.githubusercontent.com/maxx1337/offscribe-models/f5d2ca08ad967cd99490e06253fb6d18f45172a3/speakers/pyannote-community-1-segmentation/segmentation-community-1.onnx"
SEG_SHA256="4025bba0905b13ac24f2530aac4892c85a0371895ff40e2fb8347d172c9e401c"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/iosApp/Vendor"
STAMP="$VENDOR/.sherpa-onnx-$VERSION-$SHA256"
# Compare the hex string ourselves: macOS 26 ships a BSD sha256sum without GNU's --quiet/--status.
if command -v shasum >/dev/null; then SHA256_CMD=(shasum -a 256); else SHA256_CMD=(sha256sum); fi
sha256_of() { "${SHA256_CMD[@]}" "$1" | cut -d' ' -f1; }

fetch_model() { # url sha256 target
  local url="$1" sha="$2" target="$3"
  if [[ -f "$target" && "$(sha256_of "$target")" == "$sha" ]]; then
    echo "ok      $(basename "$target")"
    return
  fi
  mkdir -p "$(dirname "$target")"
  echo "fetch   $(basename "$target")"
  curl -fsSL --retry 4 -o "$target.part" "$url"
  local actual; actual="$(sha256_of "$target.part")"
  [[ "$actual" == "$sha" ]] || { echo "SHA-256 von $(basename "$target") stimmt nicht: $actual"; exit 1; }
  mv "$target.part" "$target"
}

fetch_vad() {
  local target="$VENDOR/models/silero_vad.onnx"
  if [[ -f "$target" && "$(sha256_of "$target")" == "$VAD_SHA256" ]]; then
    echo "ok      silero_vad.onnx"
    return
  fi
  mkdir -p "$VENDOR/models"
  echo "fetch   silero_vad.onnx"
  curl -fsSL --retry 4 -o "$target.part" "$VAD_URL"
  local actual; actual="$(sha256_of "$target.part")"
  [[ "$actual" == "$VAD_SHA256" ]] || { echo "SHA-256 von silero_vad.onnx stimmt nicht: $actual"; exit 1; }
  mv "$target.part" "$target"
}

if [[ -f "$STAMP" ]]; then
  echo "ok      sherpa-onnx $VERSION liegt schon in iosApp/Vendor"
  fetch_vad
  fetch_model "$SEG_URL" "$SEG_SHA256" "$VENDOR/models/speakers/segmentation-community-1.onnx"
  rm -f "$VENDOR/models/speakers/model.int8.onnx"  # segmentation-3.0 before E-026
  exit 0
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
echo "fetch   sherpa-onnx-v$VERSION-ios.tar.bz2"
curl -fsSL --retry 4 -o "$WORK/sherpa-onnx.tar.bz2" "$URL"
ACTUAL="$(sha256_of "$WORK/sherpa-onnx.tar.bz2")"
if [[ "$ACTUAL" != "$SHA256" ]]; then
  echo "SHA-256 stimmt nicht: $ACTUAL"; exit 1
fi
mkdir "$WORK/x"
tar -xjf "$WORK/sherpa-onnx.tar.bz2" -C "$WORK/x"

# Locate the pieces instead of hard-coding the archive layout.
SHERPA="$(find "$WORK/x" -type d -name 'sherpa-onnx.xcframework' -prune | head -n 1)"
ORT="$(find "$WORK/x" -type d -name 'onnxruntime.xcframework' -prune | head -n 1)"
HEADER="$(find "$WORK/x" -type f -path '*sherpa-onnx/c-api/c-api.h' | head -n 1)"
if [[ -z "$SHERPA" || -z "$ORT" || -z "$HEADER" ]]; then
  echo "Unerwarteter Aufbau des Archivs:"; find "$WORK/x" -maxdepth 4 | head -n 80; exit 1
fi

rm -rf "$VENDOR"
mkdir -p "$VENDOR/include/sherpa-onnx/c-api"
cp -R "$SHERPA" "$ORT" "$VENDOR/"
cp "$HEADER" "$VENDOR/include/sherpa-onnx/c-api/"
touch "$STAMP"
fetch_vad
fetch_model "$SEG_URL" "$SEG_SHA256" "$VENDOR/models/speakers/segmentation-community-1.onnx"
rm -f "$VENDOR/models/speakers/model.int8.onnx"  # segmentation-3.0 before E-026
echo "sherpa-onnx $VERSION in $VENDOR"
find "$VENDOR" -maxdepth 2 | sed "s|$ROOT/||"
