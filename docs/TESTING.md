# What has been tested

Pochette 1.1.0, December 2026.

> **Pocket hardware unverified for this version.** 1.0.0 was used on a Pixel 8
> with a PKT01 on firmware 1.8: pairing, fetching and transcribing ran, with
> problems. This version fixes them, but has itself run only on the JVM, against
> a simulated recorder, and never on an Android device.

## By area

| Area | Result | Evidence |
| --- | --- | --- |
| Install | **Partly** | Build, lint without errors and unit tests pass. Signature, 16 KB alignment and permissions checked in the finished APK. The certificate is the one 1.0.0 has, and a library from 1.0 is brought up to date in a test. *Not run: installing and starting on a device.* |
| Offline first run | **Partly** | On the JVM: import, transcribe a real recording, find a known phrase at its time, edit a note, restart, export byte for byte. *Not run: the same on a phone in airplane mode.* |
| Speakers | **Pass** on a computer | See below. |
| Reliability | **Pass** on a computer | Silence, noise, damaged and duplicate files, full disk, stopping, a killed process, a hot phone, an hour of speech. *Not run: battery and heat on a phone.* |
| Protocol | **Pass** simulated | Split and doubled packets, incomplete lists, truncated files, lost connections, silent connections, stalls, cancelling, firmware 1.7 and 1.8 WiFi limits, a refused key, deleting. *Not run: 1.1.0 with a real Pocket.* |
| Cloud | **Pass** simulated | Streaming, wrong key, 429, truncation, made-up references, cancelling, against a mock server. Recordings marked private send nothing, and no audio is ever in a request. *Not run: a real request.* |
| Sync | **Pass** on Linux | The app's client against the real companion over TLS: pairing, declining, a wrong certificate, unpairing on either side, duplicate operations, edits on both sides, restarts. The companion was installed with the published command and used in Chrome. *Not run: a Mac, Safari, a phone.* |
| Screens | **Pass** rendered | 55 screens in five variants: Pixel 8 light and dark, a small phone light and dark, and large text. *Not run: a real display, scrolling smoothness, the keyboard over the screen.* |

## The three problems from the Pixel 8

| Problem | What was wrong | How it is tested |
| --- | --- | --- |
| Recordings can't be deleted on the Pocket | It wasn't there. | The list is read before and after; an answer that has no effect isn't taken for a deletion; a missing or damaged copy on the phone stops it; a lost connection is reported. |
| Fetching freezes or fails | A silent connection could be asked again and again, Cancel waited for the connection to close, one bad recording ended every sync, and a deleted one came back if its length was listed differently. | A connection that goes silent, a transfer that stalls every time, cancelling in the middle, deleting and fetching again repeatedly. |
| The app closes by itself | Found by reading the code, since there was no crash log: deleting a recording after playing one used the player from the wrong thread, which Android answers with a crash. Bluetooth callbacks, starting services and freeing the speech model had similar gaps. | The crash log has tests. The Bluetooth and service changes can only be proven on a phone. If it happens again, **Settings, Copy last crash log** will say where. |

## Speech

The app's own code with the bundled models on a four-core server, no phone
involved. Real speech is from [FLEURS](https://huggingface.co/datasets/google/fleurs)
(CC BY 4.0); the dialogues use synthetic voices. Times include finding speech,
language and speakers.

| Recording | Length | Time | Word errors | Wrong speaker |
| --- | --- | --- | --- | --- |
| Real Italian speakers | 5:37 | 5:29 | 5.1% | |
| Real German speakers | 4:03 | 3:51 | 7.3% | |
| Italian phrase | 0:09 | 0:42 | 9.1% (2 words) | |
| German phrase | 0:09 | 0:39 | 12.0% (3 words) | |
| English dialogue 1 | 0:39 | 1:31 | 6.1% | 0.0% |
| English dialogue 2 | 0:41 | 1:13 | 3.4% | 3.3% |
| Two voices, long | 25:02 | 26:59 | 7.1% | 0.0% |
| An hour of real German (*) | 60:19 | 16:26 | 5.5% | |
| Silence and noise | 0:40 | 0:01 | no text, as it should be | |

"Neunten" written as "9." counts as an error, which is most of what is wrong in
the short phrases. Memory of the whole test process, Java included, peaked at
1.4 GB, and 2.0 GB for the hour.

(*) Run with the `q8_0` file of the same model, which is faster on this server,
to test length. All others ran with the model in the app.

### Why this model

The same 40 passages of real speech (20 in each language) with each model,
without the rest of the app. Times are for all of them on the same server.

| Model | Size | Italian | German | Time it / de |
| --- | --- | --- | --- | --- |
| small `q8_0` (version 1.0) | 264 MB | 10.4% | 9.8% | 22 s / 23 s |
| **large-v3-turbo `q5_0`** (this version) | 574 MB | **4.3%** | **5.1%** | 357 s / 412 s |
| large-v3-turbo `q5_K`, made for this test | 574 MB | 4.1% | 5.9% | 88 s / 91 s |

Beam search instead of greedy decoding (tried with `q5_K`) changed the errors by
less than half a percentage point, so decoding stayed greedy.

### Found and fixed by these tests

- Where two stretches of audio overlap, a phrase said again could swallow the
  words in between, and lines could end up slightly out of order.
- In long recordings, a few percent of a voice was split off as extra speakers.

### Known limits

- **Speed on a phone hasn't been measured.** This model does many times the work
  of the small one, and each window costs the same even if it is short. On this
  server it runs at about the speed of the recording. Long recordings are best
  transcribed while charging.
- **The same model exists in faster formats.** On the server, `q8_0` (published,
  874 MB) and `q5_K` (same size as now, not published) took about a quarter of
  the time. This server has special instructions for them, and a phone has
  different ones, so the gain there may differ.
- **A sentence said twice in a row can be written once.** The large model does
  this when the words are exactly the same; every variant and decoding setting
  tried did it at least sometimes. The 40 passages above, where nothing is
  repeated, came out at practically full length.

## Run it yourself

```bash
cd android
./gradlew :core:test :app:testDebugUnitTest :app:lintRelease

# Screenshots, into app/build/screens/
./gradlew :app:testDebugUnitTest --tests '*ScreensTest*' -Proborazzi.test.record=true

# Real models on this computer (Linux, x86-64)
bash scripts/host-native.sh
./gradlew :app:testDebugUnitTest -PnativeTests=1 -PspeechDir=/path/to/speech --tests '*RealSpeechTest'

# The command line, web app and companion
cd .. && pip install --no-deps -e . && pip install -r requirements-test.txt && pytest -q
```

`speechDir` holds `<name>.wav` (16 kHz, mono) and `<name>.json` with `text`,
`language` and, for dialogues, `turns` as `[start ms, end ms, voice]`. Tests
whose file is missing are skipped; `RealSpeechTest` lists the names.

Results for 1.1.0: **409 passed, 10 skipped** (the ones that need the real
models, run separately above), lint without errors, **440** Python tests passed,
`ruff` clean.

## Ten minutes with a real phone and Pocket

1. Install over the old app. Everything that was there is still there.
2. Fetch a new recording. Tap **Cancel** in the middle: it stops at once. Fetch
   again: it arrives whole.
3. Play it, delete it with **Delete on your Pocket as well** off, and fetch
   again. The app stays open and the recording stays away.
4. Open **Free up space**, choose one recording you don't need, delete it, and
   look again: it's gone from the Pocket and still on the phone.
5. Transcribe a minute of Italian and a minute of German, and note how long each
   takes and how warm the phone gets.
6. Try **Fast transfer over WiFi** with a long recording.
7. If the app ever closes by itself: **Settings, Copy last crash log**.
