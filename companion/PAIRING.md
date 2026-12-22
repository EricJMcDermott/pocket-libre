# Desktop sync — install & pair (2014 Intel MacBook)

Works offline from the Pocket recorder: the Mac never needs Bluetooth. Both
devices keep their own copy of notes; the phone pushes/pulls over your home Wi‑Fi.

Tested target: Intel x86_64 Mac, macOS Big Sur 11+ with Python 3.10+.

## 1. Install (once)

In Terminal:

```bash
cd companion
chmod +x install-mac.sh run-mac.sh desktop_sync.py
./install-mac.sh
```

If Python is missing, the script tells you how to install a python.org macOS
build (no Homebrew required).

## 2. Start on the Mac

```bash
./run-mac.sh
```

Leave this Terminal window open. You should see:

- Browser UI: `https://127.0.0.1:8787/`
- A certificate fingerprint (SHA-256)

## 3. Open the Mac UI

1. In Safari, open `https://127.0.0.1:8787/`
2. Accept the self-signed certificate warning (once)
3. Click **Enable pairing (5 min)**
4. A short JSON block appears (endpoint, fingerprint, token)

Copy that whole JSON block.

## 4. Pair the Android phone

1. On the phone, open **Pocket Libre → Settings → Desktop sync → Pair desktop…**
2. Paste the JSON (or enter endpoint + fingerprint + token if prompted)
3. Confirm. The phone stores a revocable credential; the one-time token is spent

You can also pair manually without QR:

- Endpoint: `https://<mac-lan-ip>:8787/sync` (shown in the JSON)
- Certificate fingerprint: the SHA-256 from the Terminal / JSON
- Enrollment token: from the JSON (single-use, ~5 minutes)

## 5. What syncs

By default after pairing:

- Titles, transcripts, speaker names, personal notes, bookmarks, accepted tasks, summaries

**Not** synced: Anthropic API keys, Pocket session keys, voice embeddings.

Audio transfer is opt-in separately in a later settings toggle.

## 6. Try it

1. Edit a note on the phone for a recording
2. Within a few seconds (both apps open, same Wi‑Fi), refresh the Mac browser UI
   or watch `~/.pocket-libre/desktop-sync/data.json` update
3. Quit and relaunch `./run-mac.sh` — synced notes remain on the Mac

## 7. Unpair / stop

- Mac: delete `~/.pocket-libre/desktop-sync/credentials.json` (or remove one device entry)
- Phone: Settings → Desktop sync → unpair
- Stop the server with Ctrl+C in Terminal

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| Safari won’t open https://127.0.0.1 | Visit once, click Show Details → visit website; cert is local-only |
| Phone can’t connect | Same Wi‑Fi as Mac; Mac firewall allow Python; confirm LAN IP in the JSON |
| “Invalid or expired token” | Click Enable pairing again on the Mac and paste the new JSON |
| Python too old | Install Python 3.12 from python.org (universal2 / 64-bit Intel) |

The Android app stays fully useful without this companion.
