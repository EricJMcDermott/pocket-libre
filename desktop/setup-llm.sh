#!/bin/bash
# Lets Pochette on this Mac write summaries and to-dos by itself: builds
# llama-server from its source, downloads the model (10.7 GB) and checks both.
# Run it again after an interruption; the download goes on where it stopped.
#
#   setup-llm.sh [--model FILE] [--port N] [--idle-seconds N] [--dry-run]
#   setup-llm.sh --remove
#
# Needs macOS 11 or newer, 16 GB of memory and Apple's Command Line Tools. On
# Intel also a processor with AVX2, which came with the MacBook Pro of late 2013.
set -euo pipefail

LLAMA_TAG="b13710"
LLAMA_SHA256="e2d99214ae8c58cb5ff5f10325a5787d4bb314bc7a29ffa0eaba278af838388e"
CMAKE_VERSION="3.31.10"
CMAKE_SHA256="45054456ff4eb3ea844568590426c0c738d343ed081fbf86b0544cbcde3a4dec"
# Raise it when the options below change, so that an update builds again.
BUILD=1

fail() { echo >&2; echo "$1" >&2; exit 1; }

fetch() { curl -fL --retry 3 --progress-bar "$1" -o "$2" || fail "The download failed. Check the internet connection and run this again."; }

sha256() { if command -v shasum > /dev/null; then shasum -a 256 "$1"; else sha256sum "$1"; fi | cut -d ' ' -f 1; }

companion() { (cd "$PROGRAM" && ./python/bin/python3 -E -s -m companion "$@"); }

check_mac() {
  local major
  major=$(sw_vers -productVersion | cut -d . -f 1)
  [ "$major" -ge 11 ] || fail "This needs macOS 11 Big Sur or newer."
  MEMORY=$(sysctl -n hw.memsize)
  CORES=$(sysctl -n hw.physicalcpu)
  if [ "$ARCH" = x86_64 ]; then
    sysctl -n machdep.cpu.leaf7_features | grep -qw AVX2 || fail "This Mac's processor is too old for the model: it has no AVX2."
  fi
  if ! xcrun --find clang++ > /dev/null 2>&1; then
    [ -z "$DRY" ] || fail "Apple's Command Line Tools are needed first: xcode-select --install"
    xcode-select --install 2> /dev/null || true
    fail "Apple's Command Line Tools are needed first. Click \"Install\" in the window that opened, wait until it's done, then run this again."
  fi
}

check_linux() {
  MEMORY=$(($(awk '/^MemTotal/ { print $2 }' /proc/meminfo) * 1024))
  CORES=$(nproc)
  grep -qw avx2 /proc/cpuinfo || fail "This computer's processor is too old for the model: it has no AVX2."
  command -v cmake > /dev/null || fail "Install cmake and g++ first."
  if [ -z "${CXX:-}" ] && command -v g++ > /dev/null; then export CC=gcc CXX=g++; fi
}

build() {
  local work="$1" cmake=cmake options
  if ! command -v cmake > /dev/null; then
    echo "Downloading CMake (79 MB)"
    fetch "https://github.com/Kitware/CMake/releases/download/v$CMAKE_VERSION/cmake-$CMAKE_VERSION-macos10.10-universal.tar.gz" "$work/cmake.tar.gz"
    [ "$(sha256 "$work/cmake.tar.gz")" = "$CMAKE_SHA256" ] || fail "The download is damaged. Please run this again."
    tar -xzf "$work/cmake.tar.gz" -C "$work"
    cmake="$work/cmake-$CMAKE_VERSION-macos10.10-universal/CMake.app/Contents/bin/cmake"
  fi
  echo "Downloading llama.cpp"
  fetch "https://github.com/ggml-org/llama.cpp/archive/refs/tags/$LLAMA_TAG.tar.gz" "$work/llama.tar.gz"
  [ "$(sha256 "$work/llama.tar.gz")" = "$LLAMA_SHA256" ] || fail "The download is damaged. Please run this again."
  tar -xzf "$work/llama.tar.gz" -C "$work"

  options=(
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_OSX_DEPLOYMENT_TARGET=11.0 -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF
    -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_APP=OFF
    -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF
  )
  if [ "$ARCH" = arm64 ]; then
    options+=(-DGGML_METAL=ON -DGGML_METAL_EMBED_LIBRARY=ON)
  else
    # The graphics chips of Intel Macs are slower than the processor here, and
    # Big Sur's Accelerate is older than what llama.cpp expects.
    options+=(
      -DGGML_NATIVE=OFF -DGGML_AVX=ON -DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON -DGGML_BMI2=ON
      -DGGML_METAL=OFF -DGGML_BLAS=OFF -DGGML_ACCELERATE=OFF
    )
  fi
  echo "Building llama-server. This takes a while and keeps the Mac busy."
  if ! {
    "$cmake" -S "$work/llama.cpp-$LLAMA_TAG" -B "$work/build" "${options[@]}" 2>&1 &&
      "$cmake" --build "$work/build" --target llama-server -j "$CORES" 2>&1
  } | tee "$LLM/build.log" | awk '/^\[ *[0-9]+%\]/ { sub(/\].*/, "]"); if ($0 != last) { printf "\r%s", $0; fflush(); last = $0 } }'; then
    echo >&2
    tail -n 15 "$LLM/build.log" >&2
    fail "llama-server couldn't be built. The whole output is in $LLM/build.log"
  fi
  echo
  "$work/build/bin/llama-server" --version > /dev/null 2>&1 || fail "llama-server was built but doesn't run on this computer."
  mkdir -p "$LLM/bin"
  mv -f "$work/build/bin/llama-server" "$LLM/bin/llama-server"
  echo "$VERSION" > "$LLM/bin/version"
  rm -f "$LLM/build.log"
}

main() {
  local work remove="" pass=()
  DRY=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --dry-run) DRY=1 pass+=("$1") ;;
      --remove) remove=1 ;;
      --model)
        [ -f "${2:-}" ] || fail "There is no file ${2:-after --model}."
        pass+=("$1" "$(cd "$(dirname "$2")" && pwd)/$(basename "$2")")
        shift
        ;;
      --port | --idle-seconds)
        [ -n "${2:-}" ] || fail "$1 needs a number."
        pass+=("$1" "$2")
        shift
        ;;
      *) fail "Unknown option $1. There are --model, --port, --idle-seconds, --dry-run and --remove." ;;
    esac
    shift
  done

  ARCH=$(uname -m)
  case "$(uname -s)" in
    Darwin)
      HOME_DIR="$HOME/Library/Application Support/Pocket Libre"
      # A Terminal running under Rosetta would build for Intel.
      if [ "$ARCH" = x86_64 ] && [ "$(sysctl -in hw.optional.arm64 2> /dev/null || true)" = 1 ]; then
        exec arch -arm64 /bin/bash "${BASH_SOURCE[0]}" ${pass[@]+"${pass[@]}"} ${remove:+--remove}
      fi
      ;;
    Linux) HOME_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/pocket-libre-companion" ;;
    *) fail "This runs on a Mac." ;;
  esac
  PROGRAM="$HOME_DIR/program"
  LLM="$HOME_DIR/llm"
  VERSION="$LLAMA_TAG-$ARCH-$BUILD"

  if [ -n "$remove" ]; then
    if [ -x "$PROGRAM/python/bin/python3" ]; then companion llm stop > /dev/null || true; fi
    pkill -f "$LLM/bin/llama-server" 2> /dev/null || true
    rm -rf "$LLM"
    echo "The offline model is removed. Your notes and summaries stay."
    return
  fi

  if [ ! -x "$PROGRAM/python/bin/python3" ] || [ ! -f "$PROGRAM/companion/llm_cli.py" ]; then fail "Install or update Pochette first."; fi
  if [ "$(uname -s)" = Darwin ]; then check_mac; else check_linux; fi
  # Macs with 16 GB say exactly that; Linux leaves out what the kernel took.
  [ "$MEMORY" -ge $((15 * 1024 * 1024 * 1024)) ] || fail "The model needs a computer with 16 GB of memory. This one has $((MEMORY / 1024 / 1024 / 1024)) GB."

  # Finds out about a full disk before anything is built.
  if [ -n "$DRY" ]; then
    if [ "$(cat "$LLM/bin/version" 2> /dev/null || true)" = "$VERSION" ]; then echo "llama-server $LLAMA_TAG is already built"; else echo "Would build llama-server $LLAMA_TAG for $ARCH with $CORES cores"; fi
    companion llm setup --server "$LLM/bin/llama-server" "${pass[@]}"
    return
  fi
  companion llm setup --server "$LLM/bin/llama-server" ${pass[@]+"${pass[@]}"} --dry-run > /dev/null

  mkdir -p "$LLM"
  if [ "$(cat "$LLM/bin/version" 2> /dev/null || true)" != "$VERSION" ] || [ ! -x "$LLM/bin/llama-server" ]; then
    work=$(mktemp -d "$LLM/.build.XXXXXX")
    # shellcheck disable=SC2064
    trap "rm -rf '$work'" EXIT
    build "$work"
    rm -rf "$work"
  fi
  companion llm setup --server "$LLM/bin/llama-server" ${pass[@]+"${pass[@]}"}
}

main "$@"
