#!/usr/bin/env bash
# Pocket Libre desktop sync — one-command setup for a 2014 Intel MacBook (x86_64).
# Requires: macOS with Python 3.10+ (Big Sur 11+ preferred) and openssl on PATH.
# No Homebrew packages are required for the default sync companion.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

echo "Pocket Libre · Desktop sync (Intel Mac)"
echo

if ! command -v python3 >/dev/null 2>&1; then
  cat <<'EOF'
Python 3 was not found.

On an older Intel Mac you can install it without Homebrew:
  1. Open https://www.python.org/downloads/macos/
  2. Download the latest Python 3.12 (or 3.11) *macOS 64-bit universal2* installer
  3. Run the .pkg, then re-open Terminal and run this script again

Or from Apple’s Command Line Tools (may be too old on very old macOS):
  xcode-select --install
EOF
  exit 1
fi

PYVER=$(python3 -c 'import sys; print("%d.%d"%sys.version_info[:2])')
python3 - <<'PY'
import sys
if sys.version_info < (3, 10):
    raise SystemExit(
        "Python %d.%d found; need 3.10+.\n"
        "Install a newer python.org macOS build, then re-run."
        % sys.version_info[:2]
    )
print("Python OK:", sys.version.split()[0])
PY

if ! command -v openssl >/dev/null 2>&1; then
  echo "openssl not found (needed once to mint a local TLS certificate)." >&2
  echo "It normally ships with macOS. Install Command Line Tools: xcode-select --install" >&2
  exit 1
fi

chmod +x "$ROOT/desktop_sync.py" "$ROOT/run-mac.sh" 2>/dev/null || true

# Create a dedicated venv only if the user wants optional deps later; stdlib is enough.
# Keep friction low: no pip install required for sync.

DATA_DIR="${HOME}/.pocket-libre/desktop-sync"
mkdir -p "$DATA_DIR"

cat <<EOF

Install complete.

Start the companion:
  $ROOT/run-mac.sh

Then open the browser UI it prints (https://127.0.0.1:8787/),
click “Enable pairing”, and follow PAIRING.md to connect the Android phone.

EOF
