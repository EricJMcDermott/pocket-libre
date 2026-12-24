#!/bin/bash
# Makes the `q5_K` form of the speech model, which nobody publishes, from the
# full one. The app doesn't use it; docs/TESTING.md compares the two. The file
# works in the app under Settings, Speech model, Add your own model.
#
#   CC=gcc CXX=g++ scripts/make-model.sh [the full model, if it's already here]
set -euo pipefail
cd "$(dirname "$0")/.."
FULL_URL=https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-large-v3-turbo.bin
FULL_SHA256=1fc70f774d38eb169993ac391eea357ef47c88757ef72ee5943879b7e8e2bc69
SHA256=fcacbe37c8ddd49a137b3ef7cccd2743bea1f9a9dd20d2b9755978972a02bb0b
sha() { if command -v sha256sum > /dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d ' ' -f 1; }

work=app/build/make-model
mkdir -p "$work"
full="${1:-$work/ggml-large-v3-turbo.bin}"
[ -f "$full" ] || curl -fL "$FULL_URL" -o "$full"
[ "$(sha "$full")" = "$FULL_SHA256" ] || { echo "This isn't the published full model: $full" >&2; exit 1; }

./gradlew -q fetchDeps
cmake -S third_party/whisper.cpp-1.9.6 -B "$work/cmake" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_SERVER=OFF > /dev/null
cmake --build "$work/cmake" --target whisper-quantize -j 4 > /dev/null
out="$work/ggml-large-v3-turbo-q5_k.bin"
"$work/cmake/bin/whisper-quantize" "$full" "$out" q5_k > "$work/log" 2>&1
if [ "$(sha "$out")" = "$SHA256" ]; then echo "Identical to the one that was tested: $out"; else
  echo "Differs from the one that was tested. Another compiler or processor can round differently: $out" >&2; exit 1
fi
