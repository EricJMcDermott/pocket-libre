# What has been tested

Pochette 1.3.0, December 2026.

> **Pocket hardware unverified for this version.** 1.0.0 was used on a Pixel 8
> with a PKT01 on firmware 1.8: pairing, fetching and transcribing ran, with
> problems. 1.1.0 fixed them and 1.3.0 builds on it, but this version has itself
> run only on the JVM, against a simulated recorder, and never on an Android
> device.

## By area

| Area | Result | Evidence |
| --- | --- | --- |
| Install | **Partly** | Build, lint without errors and unit tests pass. Signature, 16 KB alignment and permissions checked in the finished APK. The certificate is the one 1.0.0 has, and a library from 1.0 is brought up to date in a test. *Not run: installing and starting on a device.* |
| Offline first run | **Partly** | On the JVM: import, transcribe a real recording, find a known phrase at its time, edit a note, restart, export byte for byte. *Not run: the same on a phone in airplane mode.* |
| Speakers | **Pass** on a computer | See below. |
| Reliability | **Pass** on a computer | Silence, noise, damaged and duplicate files, full disk, stopping, a killed process, a hot phone, an hour of speech. *Not run: battery and heat on a phone.* |
| Protocol | **Pass** simulated | Split and doubled packets, incomplete lists, truncated files, lost connections, silent connections, stalls, cancelling, firmware 1.7 and 1.8 WiFi limits, a refused key, deleting. Duplicate packets, a full queue and a missing WiFi end marker go through the real download code. *Not run: 1.3.0 with a real Pocket.* |
| Cloud | **Pass** simulated | Streaming, wrong key, 429, truncation, made-up references, cancelling, against a mock server. Recordings marked private send nothing, and no audio is ever in a request. *Not run: a real request.* |
| Sync | **Pass** on Linux | The app's client against the real companion over TLS: pairing, declining, a wrong certificate, unpairing on either side, duplicate operations, edits on both sides, restarts. The companion was installed with the published command and used in Chrome. *Not run: a Mac, Safari, a phone.* |
| Offline model | **Partly** | On Linux: see [below](#summaries-from-the-mac). *Not run: any of it on a Mac, or from a phone.* |
| Screens | **Pass** rendered | 73 screens in five variants: Pixel 8 light and dark, a small phone light and dark, and large text. *Not run: a real display, scrolling smoothness, the keyboard over the screen.* |

## The three problems from the Pixel 8

| Problem | What was wrong | How it is tested |
| --- | --- | --- |
| Recordings can't be deleted on the Pocket | It wasn't there. | The list is read before and after; an answer that has no effect isn't taken for a deletion; a missing or damaged copy on the phone stops it; a lost connection is reported. |
| Fetching freezes or fails | A silent connection could be asked again and again, Cancel waited for the connection to close, one bad recording ended every sync, and a deleted one came back if its length was listed differently. | A connection that goes silent, a transfer that stalls every time, cancelling in the middle, deleting and fetching again repeatedly. |
| The app closes by itself | Found by reading the code, since there was no crash log: deleting a recording after playing one used the player from the wrong thread, which Android answers with a crash. Bluetooth callbacks, starting services and freeing the speech model had similar gaps. | The crash log has tests. The Bluetooth and service changes can only be proven on a phone. If it happens again, **Settings, Copy last crash log** will say where. |

## Closing the speech model while it works

Freeing Whisper's memory while it was still transcribing could crash the app.
Closing now refuses new work, asks the running work to stop and waits until it
has. `NativeCloseTest` closes the real library in the middle of transcribing,
again and again, and runs with the real models (see "Run it yourself").

To make sure that this test can fail, the waiting was taken out on purpose:

| Build | Normal run | With AddressSanitizer |
| --- | --- | --- |
| As shipped | passes | passes, no report |
| Without the wait | crashes (SIGSEGV) | `heap-use-after-free` in `whisper.cpp:3220` |

## Work without a foreground service

Android can refuse to let work go on in the background, or end it. In both cases
transcribing pauses and fetching stops, and the app says so. `ServicesTest`
refuses and ends the services through Robolectric; what a Pixel really does with
a long transcription can only be seen on one.

## Summaries from the Mac

New in 1.3.0. On a four-core server with 16 GB and AVX2, with the scripts
run by bash 3.2, the version macOS has:

- `install.sh --with-llm` built `llama-server`, downloaded the 10.7 GB from
  Hugging Face, went on at 2.9 GB after being interrupted, and checked the
  SHA-256. Setting up again, removing and uninstalling left the notes in place.
- Two paired clients sent three transcripts at once over TLS. They were written
  one after the other, 25 to 50 seconds each, each in its own language.
- A transcript of 210 lines was split: 11 minutes in six steps, and every to-do
  still pointed at a real line.
- After the idle time `llama-server` was gone. It took 10.8 GB while loaded.

| Transcript | Time | To-dos |
| --- | --- | --- |
| Italian memo | 47 s | 4 |
| German move | 71 s | 7, of which 4 open |
| Italian chat, English lecture, German interview | 44 to 49 s | none, as it should be |

With so small a file, a sentence can come out wrong: the summary of the German
interview ended in one that made no sense.

The app's client runs against the real companion with a stand-in for the model
(`tests/fake_llama_server.py`): waiting in line, stopping, a companion that is
started again, unpairing, a crash, nonsense as an answer, a taken port.

`AutoSummariesTest` does the same for **Summarise every new recording**: after
transcribing, with the Mac away and back, with a Mac that goes away in the
middle, and with the model stopped there. Each transcript is counted at the
model, so one that is sent twice fails the test. *Not run: with the app closed
on a phone, where Android decides how long it may go on.*

## Speech

The app's own code with the bundled models on a four-core server, no phone
involved. Real speech is from [FLEURS](https://huggingface.co/datasets/google/fleurs)
(CC BY 4.0); the dialogues use synthetic voices. Times include finding speech,
language and speakers. The tests now use as many threads as the app would, which
is two on this server; with four, as in the report for 1.1.0, the same
recordings took a little more than half as long.

| Recording | Length | Time | Word errors | Wrong speaker |
| --- | --- | --- | --- | --- |
| Real Italian speakers | 5:37 | 10:00 | 5.1% | |
| Real German speakers | 4:03 | 7:03 | 7.3% | |
| Italian phrase | 0:09 | 1:09 | 9.1% (2 words) | |
| German phrase | 0:09 | 1:09 | 12.0% (3 words) | |
| English dialogue 1 | 0:39 | 2:52 | 6.1% | 0.0% |
| English dialogue 2 | 0:41 | 2:19 | 3.4% | 3.3% |
| Two voices, long | 25:02 | 45:41 | 7.2% | 0.0% |
| An hour of real German (*) | 60:19 | 26:54 | 5.5% | |
| Silence and noise | 0:40 | 0:01 | no text, as it should be | |

"Neunten" written as "9." counts as an error, which is most of what is wrong in
the short phrases. Memory of the whole test process, Java included, peaked at
1.7 GB. In the hour, no line was written twice.

(*) Run with the `q8_0` file of the same model, which is faster on this server,
to test length. All others ran with the model in the app.

### Why this model

The same 40 passages of real speech (20 in each language) with each model,
without the rest of the app. Times are for all of them on the same server.

| Model | Size | Italian | German | Time it / de |
| --- | --- | --- | --- | --- |
| small `q8_0` (version 1.0) | 264 MB | 10.4% | 9.8% | 22 s / 23 s |
| **large-v3-turbo `q5_0`** (in the app) | 574 MB | **4.3%** | **5.1%** | 357 s / 412 s |
| large-v3-turbo `q5_K`, made for this test | 574 MB | 4.1% | 5.9% | 88 s / 91 s |

#### `q5_K` or `q5_0`

`q5_K` is as large as `q5_0`, and whisper.cpp has faster code for it: on ARM,
`q5_0` is worked through row by row, while `q5_K` takes several rows at once on
processors with `dotprod` or `i8mm`, as in the Pixel 8. It would replace `q5_0`
if German got at most 0.8 percentage points worse and Italian no worse. For
that decision both ran on 100 passages in each language, which include the 40
above:

| Word errors | `q5_0` | `q5_K` | Difference | Likely range (95%) |
| --- | --- | --- | --- | --- |
| German, 3,326 words | 5.0% (167) | 5.3% (175) | +0.24 | −0.09 to +0.60 |
| Italian, 3,262 words | 3.1% (101) | 3.3% (107) | +0.18 | −0.40 to +1.02 |

**`q5_0` stays**, because Italian got slightly worse. The difference is six
words, too few to say that one is really better. What speaks for `q5_K` is
speed, about four times on this server, and that can only be judged on a phone.
[BUILDING.md](BUILDING.md#a-note-on-speed) says how to try it there.

#### Beam search

Since 1.3.0 Whisper decodes with beam search (`beam_size = 5`) instead of
greedily. Both on 20 passages of FLEURS in each language, one at a time through
the app's native code with the bundled `q5_0` model and four threads:

| | Greedy (1.2.0) | Beam search (1.3.0) |
| --- | --- | --- |
| Italian, 463 words | 2.2% (10) | 2.2% (10) |
| German, 427 words | 4.4% (19) | 4.9% (21) |
| Time it / de | 391 s / 381 s | 395 s / 394 s |
| Without capitals and punctuation | 0 of 40 | 2 of 40, both Italian |

That is too little text to tell the two apart by word errors; four of the German
ones are "n. Chr." written out as "nach Christus". An earlier try with `q5_K`
also changed the errors by less than half a percentage point. The passages
aren't the ones in the tables above, and the tables of whole recordings were
made with greedy decoding. How long it takes on a phone hasn't been measured.

### Found and fixed by these tests

- Where two stretches of audio overlap, a phrase said again could swallow the
  words in between, and lines could end up slightly out of order.
- In long recordings, a few percent of a voice was split off as extra speakers.
- A sentence said twice within the overlap of two stretches could lose one copy.
  Lines now only count as the same if they touch the seam on both sides and
  start within 0.8 seconds. For longer lines the limit is their own length, up to
  two seconds, because Whisper's times for the same words differed by a full
  second in real speech.

### Known limits

- **Speed on a phone hasn't been measured.** This model does many times the work
  of the small one, and each window costs the same even if it is short. On this
  server, with two threads, it takes almost twice as long as the recording. Long recordings are best
  transcribed while charging.
- **The same model exists in faster formats.** On the server, `q8_0` (published,
  874 MB) and `q5_K` (same size as now, not published) took about a quarter of
  the time. A phone has different instructions, so the gain there may differ.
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

Results for 1.3.0: **548 passed, 15 skipped** (the ones that need the real
models; of those, `NativeCloseTest`, the known phrase and the silence test ran
separately with beam search and passed), lint without errors, **513** Python
tests passed, `ruff` clean.

Results after adding the offline model: **522 passed, 15 skipped**, lint without
errors, **513** Python tests passed, `ruff` clean.

Results for 1.2.0: **478 passed, 15 skipped** (the ones that need the real
models, run separately above), lint without errors, **441** Python tests passed,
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
6. During a long transcription, leave the app and lock the phone for a few
   minutes. It goes on, or says that Android paused it and offers **Go on**.
7. Press and hold a line in a transcript and try **Add to Tasks**.
8. Try **Fast transfer over WiFi** with a long recording.
9. If the app ever closes by itself: **Settings, Copy last crash log**.
