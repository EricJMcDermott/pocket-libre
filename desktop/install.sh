#!/bin/bash
# Installs and starts Pochette on a Mac, so the phone's notes can be read
# and edited there. Paste this into Terminal:
#
#   curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/claude/confident-turing-v42gpu/desktop/install.sh | bash
#
# Needs macOS 10.15 or newer, Intel or Apple. No administrator password, no
# Xcode, no Homebrew: it brings its own Python and checks its SHA-256. Run it
# again to update. To remove the program (your notes stay), add --uninstall:
#
#   curl -fsSL .../desktop/install.sh | bash -s -- --uninstall
#
# With --with-llm the Mac also learns to write summaries and to-dos without the
# internet. That needs macOS 11, 16 GB of memory, 13 GB of free disk space and
# Apple's Command Line Tools. What follows it goes to setup-llm.sh.
set -euo pipefail

REF="${POCKETLIBRE_REF:-claude/confident-turing-v42gpu}"
SOURCE="https://codeload.github.com/EricJMcDermott/pocket-libre/tar.gz/$REF"
PYTHON_VERSION="3.12.16"
PYTHON_RELEASE="20261215"

fail() { echo >&2; echo "$1" >&2; exit 1; }

fetch() { curl -fL --retry 3 --progress-bar "$1" -o "$2" || fail "The download failed. Check the internet connection and run this again."; }

sha256() { if command -v shasum > /dev/null; then shasum -a 256 "$1"; else sha256sum "$1"; fi | cut -d ' ' -f 1; }

app_folder() { if [ -w /Applications ]; then echo /Applications; else echo "$HOME/Applications"; fi; }

quit_running() {
  # Only the copy that runs from our own folder.
  pkill -f "$PROGRAM/python/bin/python3" 2> /dev/null || return 0
  # It may have a model to stop first, and holds its port until then.
  local i
  for ((i = 0; i < 30; i++)); do
    pgrep -f "$PROGRAM/python/bin/python3" > /dev/null || return 0
    sleep 0.5
  done
}

# Up to 1.0.1 the app was called Pocket Libre. The notes keep their folder.
remove_apps() {
  rm -rf "/Applications/Pochette.app" "$HOME/Applications/Pochette.app" "/Applications/Pocket Libre.app" "$HOME/Applications/Pocket Libre.app"
}

make_app() {
  local app="$1/Pochette.app"
  remove_apps
  mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
  cp "$PROGRAM/companion/static/icon.icns" "$app/Contents/Resources/icon.icns"
  cat > "$app/Contents/Info.plist" << 'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleName</key><string>Pochette</string>
  <key>CFBundleIdentifier</key><string>org.pocketlibre.companion</string>
  <key>CFBundleExecutable</key><string>pocket-libre</string>
  <key>CFBundleIconFile</key><string>icon</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.2.0</string>
  <key>LSMinimumSystemVersion</key><string>10.15</string>
  <key>LSUIElement</key><true/>
  <key>NSLocalNetworkUsageDescription</key><string>Pochette exchanges notes with your phone over your own WiFi.</string>
</dict></plist>
PLIST
  cat > "$app/Contents/MacOS/pocket-libre" << 'LAUNCH'
#!/bin/bash
exec "$HOME/Library/Application Support/Pocket Libre/program/start"
LAUNCH
  chmod +x "$app/Contents/MacOS/pocket-libre"
}

main() {
  local arch target sum work here with_llm=""
  case "$(uname -s)" in
    Darwin)
      HOME_DIR="$HOME/Library/Application Support/Pocket Libre"
      # A Terminal running under Rosetta says Intel on an Apple Mac.
      arch=$(uname -m)
      [ "$(sysctl -in hw.optional.arm64 2> /dev/null || true)" = 1 ] && arch=arm64
      case "$(sw_vers -productVersion)" in
        10.[0-9] | 10.[0-9].* | 10.1[0-4] | 10.1[0-4].*) fail "This needs macOS 10.15 Catalina or newer. Open System Preferences, then Software Update. A 2014 MacBook can have macOS 11 Big Sur." ;;
      esac
      case "$arch" in
        x86_64) target=x86_64-apple-darwin sum=c6383b7e07bfda82bde259e716b1a66b57e794601bc883c4a60a14d5685fa995 ;;
        arm64) target=aarch64-apple-darwin sum=608715a9847420a9928bdf8d2fb8138b85fdd688880a5f957c25513160597255 ;;
        *) fail "This kind of Mac isn't supported." ;;
      esac
      ;;
    Linux)
      HOME_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/pocket-libre-companion"
      [ "$(uname -m)" = x86_64 ] || fail "Only 64-bit Intel and AMD computers are supported on Linux."
      target=x86_64-unknown-linux-gnu sum=482ab7e324d42b0701f9ae88a8a86e9591b84a9a89d69e91d760796474609aad
      ;;
    *) fail "This runs on a Mac." ;;
  esac
  PROGRAM="$HOME_DIR/program"

  if [ "${1:-}" = --uninstall ]; then
    quit_running
    pkill -f "$HOME_DIR/llm/bin/llama-server" 2> /dev/null || true
    rm -rf "$PROGRAM" "$HOME_DIR/llm"
    remove_apps
    echo "Pochette is removed. Your notes are still in:"
    echo "  $HOME_DIR"
    return
  fi
  if [ "${1:-}" = --with-llm ]; then
    with_llm=1
    shift
  fi
  [ -n "$with_llm" ] || [ $# = 0 ] || fail "Unknown option $1. There are --with-llm and --uninstall."

  mkdir -p "$HOME_DIR"
  chmod 700 "$HOME_DIR"
  work=$(mktemp -d "$HOME_DIR/.install.XXXXXX")
  # shellcheck disable=SC2064
  trap "rm -rf '$work'" EXIT

  if [ "$(cat "$PROGRAM/python/.sha256" 2> /dev/null || true)" != "$sum" ]; then
    echo "Downloading Python (22 MB)"
    fetch "https://github.com/astral-sh/python-build-standalone/releases/download/$PYTHON_RELEASE/cpython-$PYTHON_VERSION+$PYTHON_RELEASE-$target-install_only_stripped.tar.gz" "$work/python.tar.gz"
    [ "$(sha256 "$work/python.tar.gz")" = "$sum" ] || fail "The download is damaged. Please run this again."
    tar -xzf "$work/python.tar.gz" -C "$work"
    echo "$sum" > "$work/python/.sha256"
  fi

  # From a downloaded copy of the project, use what is there; otherwise fetch it.
  here="$(cd "$(dirname "${BASH_SOURCE[0]:-/}")" 2> /dev/null && pwd || true)"
  if [ -f "$here/../src/pocket_libre/companion/server.py" ]; then
    cp -R "$here/../src/pocket_libre/companion" "$work/companion"
    cp "$here/setup-llm.sh" "$work/setup-llm.sh"
  else
    echo "Downloading Pochette"
    fetch "$SOURCE" "$work/source.tar.gz"
    mkdir "$work/source"
    tar -xzf "$work/source.tar.gz" -C "$work/source"
    if ! { mv "$work"/source/*/src/pocket_libre/companion "$work/companion" && mv "$work"/source/*/desktop/setup-llm.sh "$work/setup-llm.sh"; }; then
      fail "The download is incomplete. Please run this again."
    fi
  fi

  quit_running
  mkdir -p "$PROGRAM"
  if [ -d "$work/python" ]; then rm -rf "$PROGRAM/python"; mv "$work/python" "$PROGRAM/python"; fi
  rm -rf "$PROGRAM/companion"
  mv "$work/companion" "$PROGRAM/companion"
  mv -f "$work/setup-llm.sh" "$PROGRAM/setup-llm.sh"
  cat > "$PROGRAM/llm" << 'LLM'
#!/bin/bash
# The offline model: llm setup, status, start, stop or remove.
program="$(cd "$(dirname "$0")" && pwd)"
case "${1:-}" in
  setup) exec "$program/setup-llm.sh" "${@:2}" ;;
  remove) exec "$program/setup-llm.sh" --remove ;;
esac
cd "$program" && exec ./python/bin/python3 -E -s -m companion llm "${@:-status}"
LLM
  cat > "$PROGRAM/start" << 'START'
#!/bin/bash
# Starts Pochette in the background, or shows the copy that is running.
cd "$(dirname "$0")" || exit 1
nohup "$PWD/python/bin/python3" -E -s -m companion "$@" > /dev/null 2> last-error.txt &
START
  chmod +x "$PROGRAM/start" "$PROGRAM/llm" "$PROGRAM/setup-llm.sh"

  echo
  if [ "$(uname -s)" = Darwin ]; then
    local folder
    folder=$(app_folder)
    mkdir -p "$folder"
    make_app "$folder"
    [ -n "${POCKETLIBRE_NO_START:-}" ] || open "$folder/Pochette.app"
    echo "Pochette is installed and opens in your browser."
    echo "From now on, start it from your Applications: \"Pochette\"."
  else
    [ -n "${POCKETLIBRE_NO_START:-}" ] || "$PROGRAM/start"
    echo "Pochette is installed. Start it with:"
    echo "  $PROGRAM/start"
  fi

  if [ -n "$with_llm" ]; then
    echo
    "$PROGRAM/setup-llm.sh" "$@" < /dev/null
  fi
}

main "$@"
