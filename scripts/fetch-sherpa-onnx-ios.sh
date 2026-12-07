#!/usr/bin/env bash
# Fetches the prebuilt sherpa-onnx iOS libraries (static xcframeworks for sherpa-onnx and onnxruntime)
# into iosApp/Vendor/ (gitignored). Same version as the Android AAR (gradle/libs.versions.toml).
#
#   scripts/fetch-sherpa-onnx-ios.sh
#
# sherpa-onnx publishes no Swift package. Its maintainer mirrors the release archives on Hugging Face
# (csukuangfj/sherpa-onnx-libs); we take a pinned commit and check SHA-256, see docs/entscheidungen.md (E-008).
set -euo pipefail

VERSION="1.12.21"
COMMIT="6fb85123c86ab329d0d63453cec2db0808098d11"
SHA256="5db7eac2e99c920135e5c47b71812efb91215d1dace701bde518fb8d04d3d9c4"
URL="https://huggingface.co/csukuangfj/sherpa-onnx-libs/resolve/$COMMIT/sherpa-onnx-v$VERSION-ios.tar.bz2"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/iosApp/Vendor"
STAMP="$VENDOR/.sherpa-onnx-$VERSION-$SHA256"
if [[ -f "$STAMP" ]]; then
  echo "ok      sherpa-onnx $VERSION liegt schon in iosApp/Vendor"
  exit 0
fi
# Compare the hex string ourselves: macOS 26 ships a BSD sha256sum without GNU's --quiet/--status.
if command -v shasum >/dev/null; then SHA256_CMD=(shasum -a 256); else SHA256_CMD=(sha256sum); fi
sha256_of() { "${SHA256_CMD[@]}" "$1" | cut -d' ' -f1; }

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
echo "sherpa-onnx $VERSION in $VENDOR"
find "$VENDOR" -maxdepth 2 | sed "s|$ROOT/||"
