#!/usr/bin/env bash
# Downloads the German speech model (and a short German test clip) at a pinned revision and checks SHA-256.
#
#   scripts/fetch-asr-model.sh            -> models/fastconformer-de-int8/      (for adb push to a phone)
#   scripts/fetch-asr-model.sh --test     -> androidApp/src/androidTest/assets/fastconformer-de-int8/
#   scripts/fetch-asr-model.sh --ios-test -> iosApp/OffscribeTests/Model/fastconformer-de-int8/
#
# Only public model files are fetched. Nothing is uploaded. Both target folders are gitignored.
set -euo pipefail

REPO="csukuangfj/sherpa-onnx-nemo-transducer-stt_de_fastconformer_hybrid_large_pc-int8"
REVISION="df32693bc4328136c455af24035a5ee1ec708df0"
NAME="fastconformer-de-int8"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [[ "${1:-}" == "--test" ]]; then
  DEST="$ROOT/androidApp/src/androidTest/assets/$NAME"
elif [[ "${1:-}" == "--ios-test" ]]; then
  DEST="$ROOT/iosApp/OffscribeTests/Model/$NAME"
else
  DEST="$ROOT/models/$NAME"
fi
mkdir -p "$DEST"

# Compare the hex string ourselves: GNU sha256sum (Linux), shasum (macOS); macOS 26's BSD sha256sum lacks --quiet/--status.
if command -v shasum >/dev/null; then SHA256=(shasum -a 256); else SHA256=(sha256sum); fi
sha256_of() { "${SHA256[@]}" "$1" | cut -d' ' -f1; }

# file  sha256  (de.wav: 22.05 kHz, "Alles hat ein Ende, nur die Wurst hat zwei.")
FILES="
encoder.int8.onnx 10fbb959c36c461afb02ea87c109119eb001f30e91a130663bd6d5bbcba74ba9
decoder.int8.onnx 4633a4b0a3f21f7ace4df02e772f5b5e63d45f84a71ee1e2660998fc4beb46ad
joiner.int8.onnx 80f493f2885f6ccbd9cf9c20f4b6c616c2eb6dae48df6a5d4a0653354f7fe66b
tokens.txt abb1136142604d6d1766ad5060bd4f4b1048d7a096cd094b2d40eec3e666be9f
test_wavs/de.wav 36d3c4845b9808a1656a2a2e92d884590e2db94389e6fe559643291ae0cd3710
"

while read -r file sha; do
  [[ -z "$file" ]] && continue
  target="$DEST/$(basename "$file")"
  if [[ -f "$target" ]] && [[ "$(sha256_of "$target")" == "$sha" ]]; then
    echo "ok      $(basename "$file")"
    continue
  fi
  echo "fetch   $file"
  curl -fsSL --retry 4 -o "$target.part" "https://huggingface.co/$REPO/resolve/$REVISION/$file"
  actual="$(sha256_of "$target.part")"
  [[ "$actual" == "$sha" ]] || { echo "SHA-256 von $file stimmt nicht: $actual"; exit 1; }
  mv "$target.part" "$target"
done <<< "$FILES"

echo "Model in $DEST"
