#!/usr/bin/env bash
# Downloads the German speech models (and a short German test clip) at pinned revisions and checks SHA-256.
# Both models of the app (E-022): FastConformer DE (136 MB) and Cohere Transcribe 2 Nano (480 MB).
#
#   scripts/fetch-asr-model.sh            -> models/<id>/                                   (for adb push to a phone)
#   scripts/fetch-asr-model.sh --test     -> androidApp/src/androidTest/assets/<id>/
#   scripts/fetch-asr-model.sh --ios-test -> iosApp/OffscribeTests/Model/<id>/
#
# Only public model files are fetched. Nothing is uploaded. All target folders are gitignored.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [[ "${1:-}" == "--test" ]]; then
  BASE="$ROOT/androidApp/src/androidTest/assets"
elif [[ "${1:-}" == "--ios-test" ]]; then
  BASE="$ROOT/iosApp/OffscribeTests/Model"
else
  BASE="$ROOT/models"
fi

# Compare the hex string ourselves: GNU sha256sum (Linux), shasum (macOS); macOS 26's BSD sha256sum lacks --quiet/--status.
if command -v shasum >/dev/null; then SHA256=(shasum -a 256); else SHA256=(sha256sum); fi
sha256_of() { "${SHA256[@]}" "$1" | cut -d' ' -f1; }

# fetch <name> <repo> <revision> <files: "path sha256" per line>
fetch() {
  local name="$1" repo="$2" revision="$3" files="$4"
  local dest="$BASE/$name"
  mkdir -p "$dest"
  while read -r file sha; do
    [[ -z "$file" ]] && continue
    local target
    target="$dest/$(basename "$file")"
    if [[ -f "$target" ]] && [[ "$(sha256_of "$target")" == "$sha" ]]; then
      echo "ok      $name/$(basename "$file")"
      continue
    fi
    echo "fetch   $name/$file"
    curl -fsSL --retry 4 -o "$target.part" "https://huggingface.co/$repo/resolve/$revision/$file"
    local actual
    actual="$(sha256_of "$target.part")"
    [[ "$actual" == "$sha" ]] || { echo "SHA-256 von $file stimmt nicht: $actual"; exit 1; }
    mv "$target.part" "$target"
  done <<< "$files"
  echo "Model in $dest"
}

# FastConformer DE (AsrModelSpec.FASTCONFORMER_DE). de.wav: 22.05 kHz, "Alles hat ein Ende, nur die Wurst hat zwei."
fetch fastconformer-de-int8 \
  csukuangfj/sherpa-onnx-nemo-transducer-stt_de_fastconformer_hybrid_large_pc-int8 \
  df32693bc4328136c455af24035a5ee1ec708df0 "
encoder.int8.onnx 10fbb959c36c461afb02ea87c109119eb001f30e91a130663bd6d5bbcba74ba9
decoder.int8.onnx 4633a4b0a3f21f7ace4df02e772f5b5e63d45f84a71ee1e2660998fc4beb46ad
joiner.int8.onnx 80f493f2885f6ccbd9cf9c20f4b6c616c2eb6dae48df6a5d4a0653354f7fe66b
tokens.txt abb1136142604d6d1766ad5060bd4f4b1048d7a096cd094b2d40eec3e666be9f
test_wavs/de.wav 36d3c4845b9808a1656a2a2e92d884590e2db94389e6fe559643291ae0cd3710
"

# Cohere Transcribe 2 Nano, 4 bit (AsrModelSpec.COHERE_NANO_DE). Tests use the clip of the folder above.
fetch cohere-transcribe-2-nano-int4 \
  Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4 \
  3091c248d38d4a3f4b139c8d08e51c542cc09525 "
encoder.onnx fe9533c8ca1751a387f953dee23630b93af3a4200753e8c9adc024fb8d13f8c2
encoder.onnx.data 11578f6b291907a062353bdd0fdfb96d68bf12283b007d9638e5fbd0ae24d984
decoder.onnx f0db3d94f839be3df57a68ae9141d5581b9ce3925abc3af9a5ff1d7cdffaa8ba
decoder.onnx.data d920308c540eda9bbd5b704ceb0abfc4bc89c8621c86903418baf24c3a786369
tokens.txt 21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899
"
