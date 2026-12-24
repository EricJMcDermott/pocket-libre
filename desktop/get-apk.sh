#!/bin/bash
# Downloads the Pochette Android app, puts it together and checks it.
#
# GitHub takes no file over 100 MB and the app is larger, because the speech
# models are inside it. So it is kept in parts on a branch of its own.
set -euo pipefail

main() {
  local base="${POCKETLIBRE_APK_URL:-https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/cursor/android-apk-c675}"
  local target="${1:-$HOME/Downloads}/Pochette-Android.apk"
  local work part expected found version
  mkdir -p "$(dirname "$target")"
  work=$(mktemp -d "$(dirname "$target")/.pocket-libre.XXXXXX")
  # shellcheck disable=SC2064
  trap "rm -rf '$work'" EXIT

  curl -fsSL "$base/parts.txt" -o "$work/parts.txt"
  curl -fsSL "$base/Pochette-Android.apk.sha256" -o "$work/sha256"
  version=$(curl -fsSL "$base/version.txt")
  echo "Pochette $version for Android"
  while read -r part; do
    [ -n "$part" ] || continue
    echo "Downloading $part"
    curl -fL --retry 3 --progress-bar "$base/$part" >> "$work/app"
  done < "$work/parts.txt"

  expected=$(cut -d ' ' -f 1 "$work/sha256")
  if command -v shasum > /dev/null; then found=$(shasum -a 256 "$work/app"); else found=$(sha256sum "$work/app"); fi
  if [ "${found%% *}" != "$expected" ]; then
    echo "The download is damaged. Please run this again." >&2
    exit 1
  fi
  mv "$work/app" "$target"
  echo
  echo "Done: $target (version $version)"
  echo "Copy it to the phone and open it there."
}

main "$@"
