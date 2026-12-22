#!/bin/bash
# Builds the app's native speech code for this Linux computer, so that
# `./gradlew :app:testDebugUnitTest -PnativeTests=1` can run the real models.
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew -q fetchDeps
out="$PWD/app/build/host-native"
mkdir -p "$out"
cmake -S app/src/main/cpp -B app/build/host-cmake -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_C_COMPILER=gcc -DCMAKE_CXX_COMPILER=g++ \
  -DWHISPER_DIR="$PWD/third_party/whisper.cpp-1.9.6" -DCMAKE_LIBRARY_OUTPUT_DIRECTORY="$out" > /dev/null
cmake --build app/build/host-cmake --target pocketwhisper
unzip -qojd "$out" third_party/sherpa-onnx-linux-x64-1.13.8.jar 'sherpa-onnx/native/linux-x64/*.so'
ls "$out"
