# Building Pochette

The Android app is in `android/`: `:core` is plain Kotlin (recorder protocol,
transcripts, Claude, sync) and `:app` is the app. The Mac companion is
`src/pocket_libre/companion/`, standard-library Python, installed by
`desktop/install.sh`. `desktop/setup-llm.sh` adds the offline model.

## What you need

- JDK 21
- Android SDK with `platforms;android-36`, `build-tools;36.0.0`,
  `ndk;28.2.13676358` and `cmake;3.31.6`, and
  `android/local.properties` with `sdk.dir=/path/to/sdk`
- About 10 GB of free disk space

```bash
cd android
./gradlew :app:fetchDeps          # native sources and models, checked by SHA-256
./gradlew :core:test :app:testDebugUnitTest :app:lintRelease
./gradlew :app:assembleRelease
```

The app is then `app/build/outputs/apk/release/app-release.apk`, or
`app-release-unsigned.apk` without a key.

## Signing

```properties
# keystore.properties, outside the repository
storeFile=/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

```bash
export POCKETLIBRE_KEYSTORE_PROPERTIES=/path/to/keystore.properties
```

Pochette's releases are signed with a private key made for this app. The
certificate's SHA-256 is
`461630ccf560ba0267f9b02859b5eb28dfd7e31b3e76fd2b4f9160a8218e3ef1`.

**Keep the key file and its password.** Android installs an update over the app
only if it carries the same signature. Without the key, everybody has to
uninstall first, and that deletes their recordings. Keep a second copy somewhere
private, never in this repository.

To check a finished app:

```bash
B=$ANDROID_HOME/build-tools/36.0.0
$B/apksigner verify -v --print-certs Pochette-Android.apk
$B/zipalign -c -P 16 4 Pochette-Android.apk     # 16 KB memory pages
$B/aapt2 dump badging Pochette-Android.apk
```

### Publishing a release

`.github/workflows/publish-apk-release.yml` builds the app from a commit on
`main`, signs it, checks it and puts it on the release page. It needs the key
above as two repository secrets:

| Secret | Content |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | the key file: `base64 < release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | `storePassword` from `keystore.properties` |

The workflow expects the alias `pocketlibre` and one password for the file and
the key. Without the secrets, or with another key, it stops before building and
publishes nothing.

1. Raise `versionCode` and `versionName` in `android/app/build.gradle.kts` and
   rewrite the notes in the workflow.
2. Once that is on `main`, push the tag (`v1.3.0` for version 1.3.0), or start
   the workflow by hand under **Actions**, which creates the tag.

Release shrinking (R8) is off on purpose: nearly all of the size is the model,
and shrinking can break the native bridges in ways only a phone shows.

## What is inside

Everything that isn't a Maven artifact is pinned by address and SHA-256 in
[`android/deps.properties`](../android/deps.properties). Maven versions are in
`android/gradle/libs.versions.toml`.

| Part | Version | Licence |
| --- | --- | --- |
| whisper.cpp | 1.9.6 | MIT |
| Whisper large-v3-turbo, `q5_0` | `ggerganov/whisper.cpp` at `5359861c` | MIT |
| Silero voice detection | 5.1.2 | MIT |
| sherpa-onnx (with ONNX Runtime) | 1.13.8 | Apache 2.0 (MIT) |
| pyannote segmentation 3.0 | sherpa-onnx's conversion | MIT |
| CAM++ speaker embedding | 3D-Speaker, zh/en 16 kHz | Apache 2.0 |
| AndroidX, Compose, Room, Media3 | see the version catalogue | Apache 2.0 |
| Kotlin, coroutines, serialization | see the version catalogue | Apache 2.0 |
| OkHttp, ZXing | see the version catalogue | Apache 2.0 |
| Python for the companion | 3.12.16, `python-build-standalone` 20261215 | PSF |

Only on a Mac that was set up with `--with-llm`, pinned in `desktop/setup-llm.sh`
and `companion/llm.py`:

| Part | Version | Licence |
| --- | --- | --- |
| llama.cpp | b13710, built on the Mac | MIT |
| CMake, for the build only | 3.31.10 | BSD 3-Clause |
| Qwen3.5-35B-A3B, `IQ2_XXS` | `bartowski/Qwen_Qwen3.5-35B-A3B-GGUF` at `3d2a22d4` | Apache 2.0 |

The licence texts are in the app under **Settings, Open-source licences**.

## The offline model

```
phone ── TLS :8790 ── companion ── queue ── llama-server on 127.0.0.1:8740
```

| Request | Answer |
| --- | --- |
| `GET /v1/llm` | `installed`, `state` (`missing`, `stopped`, `starting`, `idle`, `busy`), `model`, `waiting`, `problem` |
| `POST /v1/llm/jobs` with `language`, `lines` (`id`, `speaker`, `text`) and `want` (`summary`, `todos`) | the job, 409 without a model, 503 when 20 are waiting |
| `GET /v1/llm/jobs/<id>?since=<version>&wait=25` | the job, once it is past that version |
| `POST /v1/llm/jobs/<id>/cancel` | the job |

All of them need the credential from pairing, and a phone sees only its own
jobs. A failed job has `error` for the user to read, and `loaded`: false if the
model was stopped or broke down, so that a phone doesn't load it again by itself.
A finished job has `result`: `summary`, `todos` (`task`, `line`, `outcome`,
`status`), `language`, `model`. Entries that point at a line that wasn't sent are
dropped.

- One thread uses the model, so there is never more than one answer in the
  making. It also unloads the model when idle.
- Long recordings are split to fit 4,096 tokens. Their parts are summarised
  first, then the whole.
- Transcripts are in memory only, until the job is over. Results are kept for an
  hour, so a phone that lost the connection can fetch them.
- `llama-server` gets a new random key at every start.
- Other builds and models: `python3 -m pocket_libre.companion llm setup --help`.
  The prompts were scored with this model file and these options.

## A note on speed

`q5_0` is the smallest published file of this model. whisper.cpp has faster code
for some other formats: on a server, a self-made `q5_K` file of the same size and
the published `q8_0` file (874 MB) were about four times as fast, with about as
many word errors (see [TESTING.md](TESTING.md#q5_k-or-q5_0)). Whether a phone
gains as much hasn't been measured. To find out:

1. Make the `q5_K` file with `android/scripts/make-model.sh`. It downloads
   1.6 GB and checks that the result is the file that was tested. Or download
   `ggml-large-v3-turbo-q8_0.bin` from the address in `deps.properties`.
2. Copy it to the phone and add it under **Settings, Speech model, Add your own
   model**.
3. Transcribe the same recording with both.

If it turns out better, changing the bundled file takes an edit to
`deps.properties` and to `WhisperEngine.MODEL`. The build downloads only
published files, so `q5_K` would first have to be stored somewhere.
