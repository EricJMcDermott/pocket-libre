#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID="$ROOT/android"
MODEL_DIR="$ANDROID/app/src/main/assets/models"
WHISPER_DIR="$ANDROID/app/src/main/cpp/third_party/whisper.cpp"
mkdir -p "$MODEL_DIR" "$(dirname "$WHISPER_DIR")"

# Multilingual models only (never *.en).
# Primary: Small Q8_0 for DE/IT/EN quality on personal sideload builds.
# Fallback: Base Q8_0 if POCKETLIBRE_WHISPER_BASE=1 or small cannot be fetched.
SMALL_NAME="ggml-small-q8_0.bin"
SMALL_SHA="49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f"
SMALL_URL="https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q8_0.bin"

BASE_NAME="ggml-base-q8_0.bin"
BASE_SHA="c577b9a86e7e048a0b7eada054f4dd79a56bbfa911fbdacf900ac5b567cbb7d9"
BASE_URL="https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q8_0.bin"

fetch_model() {
  local name="$1" url="$2" expected="$3"
  local path="$MODEL_DIR/$name"
  if [[ -f "$path" ]]; then
    local got
    got=$(sha256sum "$path" | awk '{print $1}')
    if [[ -n "$expected" && "$got" != "$expected" ]]; then
      echo "Checksum mismatch for $name; re-downloading"
      rm -f "$path"
    else
      echo "OK $name ($got)"
      return 0
    fi
  fi
  echo "Downloading $name (multilingual)..."
  wget -q -O "$path" "$url"
  got=$(sha256sum "$path" | awk '{print $1}')
  if [[ -n "$expected" && "$got" != "$expected" ]]; then
    echo "Bad checksum for $name: $got (expected $expected)" >&2
    exit 1
  fi
  sha256sum "$path" | tee "$path.sha256"
}

FORCE_BASE="${POCKETLIBRE_WHISPER_BASE:-0}"
if [[ "$FORCE_BASE" == "1" ]]; then
  echo "POCKETLIBRE_WHISPER_BASE=1 — fetching Base Q8_0 only"
  fetch_model "$BASE_NAME" "$BASE_URL" "$BASE_SHA"
else
  fetch_model "$SMALL_NAME" "$SMALL_URL" "$SMALL_SHA"
  # Keep Base as on-device fallback asset for constrained runtimes
  fetch_model "$BASE_NAME" "$BASE_URL" "$BASE_SHA"
fi

if [[ ! -d "$WHISPER_DIR/.git" ]]; then
  git clone --depth 1 --branch v1.7.5 https://github.com/ggml-org/whisper.cpp.git "$WHISPER_DIR"
fi
echo "Android native deps ready (multilingual Whisper Small Q8_0 primary)."
