# Pochette

Pochette is an Android app for the [Pocket](https://heypocket.com) recorder, with
a small companion for the Mac. It fetches recordings, plays them, writes down
what was said and tells the speakers apart, on the phone. The Mac can show and
edit the same notes over your own WiFi.

This repository started as a fork of
[Pocket Libre](https://github.com/shahcolate/pocket-libre). Pochette is a
different app. The inherited Python command-line tool is still here; see
[Command-line tool](#command-line-tool).

[![CI](https://github.com/EricJMcDermott/pocket-libre/actions/workflows/ci.yml/badge.svg)](https://github.com/EricJMcDermott/pocket-libre/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-green)](LICENSE)

## What it does

On the phone, Pochette:

- fetches recordings over Bluetooth, or over the Pocket's own WiFi
- plays them and writes a transcript with speaker labels
- keeps notes, tasks, marked moments and tags
- can ask Claude for a summary or an answer, with your own key
- can delete a recording on the Pocket after the copy on the phone has been
  checked

The Mac companion shows and edits the same notes. Phone and Mac pair with a QR
code and talk over the local network. There is no account.

The Mac can also write summaries and to-dos itself, with Qwen3.5-35B-A3B. That
is optional. The transcript stays on your WiFi. No account or key is needed.

Current release: [Pochette 1.3.0](https://github.com/EricJMcDermott/pocket-libre/releases/tag/v1.3.0).
The APK is for arm64 phones with Android 10 or newer.

## What you need

- An Android phone with Android 10 or newer, about 1 GB of free space, and your
  Pocket
- For the Mac companion: macOS 10.15 or newer
- For summaries on the Mac: macOS 11, 16 GB of memory, 13 GB of free disk
  space, and Apple's Command Line Tools. Intel Macs also need a processor with
  AVX2

[docs/TESTING.md](docs/TESTING.md) records what 1.3.0 has been run against. For
this version the Android app has been exercised on a computer and a simulated
recorder. The Mac companion and the offline model have been run on Linux.

## Install

Step-by-step instructions are in [docs/INSTALL.md](docs/INSTALL.md). Paste only
the command line. It starts with `curl`.

### Phone

1. On the phone, open
   [the releases page](https://github.com/EricJMcDermott/pocket-libre/releases)
   and download `Pochette-Android.apk`. It is about 660 MB, so use WiFi.
2. Open the file and install it. If an older Pochette or "Pocket Libre" 1.0 is
   already there, install over it. Uninstalling first deletes the recordings.
3. Open **Pochette**.

The SHA-256 of the 1.3.0 APK is
`bd63674009a2752bb14dc8dc0a99f779e173dd03db8e9820a81788e30e0f5854`.

### Mac

On the Mac, open Terminal, paste this line and press Return:

```
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/main/desktop/install.sh | bash
```

It needs no password and no other software. Pochette then opens in the browser.
Later, start it from Applications.

If the Mac asks whether Python may accept incoming connections, choose Allow.
On the Mac, click **Connect a phone**. On the phone: **Settings**, **Your Mac**,
**Scan the code**. Then click **Allow** on the Mac. Both devices have to be on
the same WiFi.

To update, paste the same line again. To remove the program and keep the notes:

```
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/main/desktop/install.sh | bash -s -- --uninstall
```

### Summaries on the Mac

Keep the spaces around `--`, so the end of the line is `bash -s -- --with-llm`:

```
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/main/desktop/install.sh | bash -s -- --with-llm
```

If Apple's Command Line Tools are missing, a window offers them. Install them,
then paste the line again. The setup builds `llama-server` and downloads the
model (10.7 GB). After an interruption, paste the line again.

On the phone, open a recording and tap **Summarise on your Mac**. To do that
for every new recording, switch on **Settings**, **Your Mac**, **Summarise
every new recording**.

## Docs

- [Getting started](docs/INSTALL.md)
- [Building Pochette](docs/BUILDING.md)
- [What has been tested](docs/TESTING.md)
- [Changelog](CHANGELOG.md)
- [Security](SECURITY.md)

## Command-line tool

The Python tool from Pocket Libre is still in this repository. It talks to the
Pocket from a computer, transcribes locally, and can open a local web app.
That documentation is in [docs/CLI.md](docs/CLI.md). Protocol notes are in
[PROTOCOL.md](PROTOCOL.md).

## Credit and license

Pochette is built on [Pocket Libre](https://github.com/shahcolate/pocket-libre)
by Shah Baig and its contributors. The protocol work, command-line tool and
MIT license come from that project.

This repository stays under the MIT License. See [LICENSE](LICENSE). The
copyright notice in that file is the upstream notice, and it stays.
