#!/usr/bin/env bash
# Start desktop sync on an Intel Mac. Bind to all interfaces so the phone can
# reach it on the LAN after pairing is enabled in the loopback browser UI.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

if ! command -v python3 >/dev/null 2>&1; then
  echo "Python 3 missing. Run ./install-mac.sh first." >&2
  exit 1
fi

PORT="${POCKETLIBRE_SYNC_PORT:-8787}"
exec python3 "$ROOT/desktop_sync.py" --port "$PORT" --bind 0.0.0.0
