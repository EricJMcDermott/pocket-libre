# To-do test

A small, separate Android app for one question: how well do small language models find to-dos in Italian, German and
English transcripts when they run on a Pixel 8? It is a throwaway test and not part of Pochette. It has its own
application ID (`org.pocketlibre.todotest`), so it installs beside Pochette and can't see its recordings.

- Models are downloaded in the app from Hugging Face, at fixed revisions and with a checksum: Gemma 4 E2B (2.5 GB,
  Apache 2.0), LFM3-1.7B (1.4 GB, LFM Open License 1.0) and Qwen3.5-0.8B (0.5 GB, Apache 2.0). None is in the app or in
  this repository.
- Transcripts come in by share, paste or file. They, the marks and the results stay on the phone. Only model downloads
  use the network. Results leave the phone when you export them, without transcript text unless you add it.

## Layout

| Folder | What it is |
| --- | --- |
| `core` | Reading transcripts, splitting, prompt, answer checking, scores, export. Plain Kotlin. |
| `engine` | The one place that talks to LiteRT-LM. Compiled into both the app and the desktop evaluation. |
| `evaluate` | Runs the app's own prompt and parser with the real models on a computer. |
| `app` | The Android app. |
| `samples` | Synthetic transcripts and answer keys written for this test. Nobody's real recordings. |

## Build

Android SDK 36 and JDK 21:

    ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

`./gradlew :app:recordRoborazziDebug` draws every screen into `app/build/screens/`. A release build needs a signing key outside the repository;
`TODOTEST_KEYSTORE_PROPERTIES` names a file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

## Evaluate on a computer

LiteRT-LM's desktop library needs Java 25 to run:

    ./gradlew :evaluate:installDist
    JAVA_HOME=/path/to/jdk-25 evaluate/build/install/evaluate/bin/evaluate MODELS samples out.jsonl gemma-4-e2b,lfm3-1.7b de4,it4,en4,de5,it5,en5

On an Intel processor with AMX (`grep amx /proc/cpuinfo`), put `python3 evaluate/without-amx.py` before the command. With AMX, LiteRT-LM
0.21.0 gives garbled answers that differ from run to run. Phones have no AMX.

`MODELS` is a folder with the `.litertlm` files under their original names. The match by line that it prints is only a
first look; whether a suggestion is right has to be read by a person. Speeds on a computer say nothing about a phone.
