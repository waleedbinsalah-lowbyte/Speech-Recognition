# AiKit

On-device AI SDK for the LowByte video editor. Version 0.1.0 = week 1 of the build plan:
Whisper speech recognition running on the phone, with word timings.

## Modules

| Module | What it is |
| --- | --- |
| `:ai-kit` | The SDK (Android library). Kotlin API plus whisper.cpp built with the NDK. |
| `:sample` | A small test app: download (or import) a model, pick an audio or video file, transcribe. |
| `:ai-kit-play` | Optional add-on: gets models through Google Play Asset Delivery. |
| `:whisper_base` | Play asset pack (on-demand) holding `ggml-base-q5_1.bin`, used by `:sample`. |
| `third_party/whisper.cpp` | whisper.cpp v1.9.6 (MIT), vendored. See `VENDORED.md`. |

## Try it

1. Open this folder in Android Studio and let Gradle sync. The NDK and CMake 3.22.1 are installed
   from the SDK Manager if missing. The first native build takes a few minutes.
2. Run `:sample` on a real phone (arm64). In the app: tap Download model (57 MB) or just
   pick an audio file and tap Transcribe, which downloads the model first. Pausing keeps the bytes
   already downloaded. Without network, import `ggml-base-q5_1.bin` from
   https://huggingface.co/ggerganov/whisper.cpp/tree/main by hand instead.

The sample uses the base model. Change `WhisperModel.BASE` in `MainActivity` to try tiny or small.

## Public API

```kotlin
val aiKit = AiKit.create(context, AiKitConfig(model = WhisperModel.BASE))

// First use: downloads the model if it is missing (no-op when installed).
aiKit.models.ensureInstalled().collect { state ->
    when (state) {
        is ModelDownloadState.Downloading -> progressBar.progress = state.percent
        is ModelDownloadState.Retrying -> showRetrying(state.delayMs)
        ModelDownloadState.Verifying -> showChecking()
        is ModelDownloadState.Installed -> Unit
    }
}
// Or, offline: aiKit.models.importModel(WhisperModel.BASE, uri)

aiKit.transcriber
    .transcribe(AudioInput.AudioFile(file), TranscribeOptions(language = Language.URDU))
    .collect { state ->
        when (state) {
            is TranscriptionState.Progress -> showProgress(state.percent)
            is TranscriptionState.Completed -> showWords(state.transcript.words)
        }
    }
```

### Languages

`Language.all` lists all 100 languages Whisper supports, each with `code`, `englishName` and
`nativeName` (from the phone's locale data, for example "اردو"). `Language.AUTO` detects the language.
`Language.allSortedByName` and `language.matches(query)` make a searchable picker easy; the sample
app has one.

### Audio formats

`AudioInput.AudioFile(file)` and `AudioInput.AudioUri(uri)` take any audio the phone can decode:
MP3, M4A/AAC, OGG (Vorbis and Opus), FLAC, WAV, AMR/3GP and more. The first audio track is decoded
with MediaExtractor + MediaCodec, mixed to mono and converted to 16 kHz while decoding, so only the
16 kHz result is held in memory. WAV files go through the built-in WAV reader (also float and
24-bit WAV). The same decoder takes the audio track of video files (MP4, MKV, WebM).
`TranscriptionState.Progress` with stage `READING_AUDIO` reports decoding progress.

### Videos and long recordings

`AudioInput.VideoFile(file)` / `AudioInput.VideoUri(uri)` transcribe the sound of MP4, MKV, WebM,
3GP, MOV and other videos the phone can open. A video without a sound track fails with
`AiKitException.AudioUnreadable("This video has no sound")`.

Any input is processed in pieces of up to 30 s, cut at the quietest moment of the last 5 s so
words are not split. The next piece is decoded while the current one is recognised, so memory
stays at a few pieces however long the video is. After each piece a
`TranscriptionState.Partial` carries the text so far (times are from the start of the file), and
`Progress` with stage `RECOGNIZING` covers the whole file. With `Language.AUTO`, the language
found in the first piece with speech is kept for the rest.

On-phone decoder tests: `./gradlew :ai-kit:connectedDebugAndroidTest` (needs a connected phone).

### Word timing and language checks

- Word times are snapped to the audio: where there is a pause between two words, the boundary is
  moved onto it (Whisper often starts a word where the previous one ended). On a test recording
  with known word positions this cut the average error from 174 ms to 6 ms
  (`WordTimingAccuracyTest`). whisper.cpp's DTW timing was also measured and was later and
  slower with these models, so it is not used.
- The spoken language is checked on the first piece with speech: `transcript.languageCheck` has
  the detected language, its probability and the top guesses. `mismatch` is true when a language
  was chosen but the audio is clearly another; `uncertain` when the guess is weak.
- `TranscribeOptions(languageCandidates = setOf(Language.URDU, Language.ENGLISH))` limits
  auto-detection to those languages. Spoken Hindustani then comes out in Urdu script.
- `Progress.piece` / `pieceCount` and `Partial.piece` tell which 30 s piece is running.

Device tests that need the model (`TranscriberDeviceTest`, `WordTimingAccuracyTest`) are skipped
unless the model is copied into the test app:

```
./gradlew :ai-kit:installDebugAndroidTest
adb push whisper_base/src/main/assets/ggml-base-q5_1.bin /data/local/tmp/aikit-base.bin
adb shell "run-as com.lowbyte.aikit.test mkdir -p files/aikit/models && cat /data/local/tmp/aikit-base.bin | run-as com.lowbyte.aikit.test sh -c 'cat > files/aikit/models/ggml-base-q5_1.bin'"
adb shell am instrument -w com.lowbyte.aikit.test/androidx.test.runner.AndroidJUnitRunner
```

### Subtitles

`transcript.captions()` splits the words into readable subtitle lines (new line at sentence ends,
pauses, or 42 characters; at most 5 s each). `transcript.toSrt()` and `transcript.toWebVtt()` give
ready subtitle files. The sample app plays the picked video with Media3 ExoPlayer, shows the
transcript as subtitles (a side-loaded SRT track), and can save the `.srt`.

### Speed and errors (week 5)

- ggml is built three times for arm64 (plain armv8.0, + dotprod/fp16, + i8mm) and AiKit loads the
  best one the phone supports at run time, so new phones get the fast code and old armv8.0 phones
  still work. Threads default to cores - 2 (max 6). On a Samsung A15 a 27 s piece went from
  11.3 s to 8.2 s (base model). Run `SpeedBenchmarkTest` with `-e benchmark true` to measure.
- Every failure from `transcribe()` is an `AiKitException` (out of memory becomes `EngineFailed`
  with a hint to use a smaller model). A damaged model file is caught before it reaches
  whisper.cpp (which would otherwise crash the app) and gives `ModelLoadFailed`. A full disk
  during download gives `NotEnoughStorage` instead of retrying. WAV files over 64 MB stream
  through MediaCodec instead of being read into memory. `ErrorHandlingDeviceTest` covers these
  on a phone, plus cancelling and running two transcriptions at once.

### Model download

- Source: `AiKitConfig.modelBaseUrl` + file name. The default is
  `https://huggingface.co/ggerganov/whisper.cpp/resolve/main/`. To host the models yourself, put the
  same files on your server and set `AiKitConfig(modelBaseUrl = "https://your.cdn/models/")`.
  `download(model, url = ..., sha256 = ...)` overrides one download.
- Stored in app-private storage: `filesDir/aikit/models/`. Unfinished bytes are in `<file>.part`.
- Resume: cancelling the collector pauses; the next call continues with an HTTP Range request.
  Network errors and 5xx are retried with backoff (`AiKitConfig.downloadAttempts`, default 4,
  reset whenever bytes arrive).
- Checks: exact size, SHA-256 (`WhisperModel.sha256`, from Hugging Face) and the whisper.cpp header.
  A mismatch deletes the file and throws `AiKitException.ChecksumMismatch`.
- The library manifest adds the `INTERNET` permission.
- `download()` runs in the caller's coroutine and stops with it; `downloadInBackground()` (below)
  keeps going.

### Background download (WorkManager)

```kotlin
aiKit.models.downloadInBackground().collect { state -> /* Queued, Downloading, Verifying, Installed */ }
aiKit.models.backgroundDownload().collect { ... }   // reattach after the app was reopened
aiKit.models.cancelBackgroundDownload()
```

The download runs as a WorkManager foreground job with a progress notification, so it finishes
after the user leaves the app and continues (from the saved bytes) after the app is killed. It waits
for a connection (`wifiOnly = true` for Wi-Fi only) and retries with backoff. The library manifest
adds the `FOREGROUND_SERVICE_DATA_SYNC` permission and service type; on Android 13+ the app asks
for `POST_NOTIFICATIONS` if it wants the notification visible. `PlayModelDelivery` uses it for its
HTTP fallback.

### Model choice by RAM

`AiKit.create(context, AiKitConfig.forDevice(context))` picks tiny under about 4 GB RAM (and on
low-RAM phones), base up to about 6 GB, small above (`WhisperModel.recommendedFor`).

### Model delivery through Google Play (Play Asset Delivery)

For apps on Google Play, ship the model as an on-demand asset pack so it is not part of the install
and Play downloads it on first use, also in the background:

1. Add an asset pack module like `whisper_base/` (plugin `com.android.asset-pack`, delivery
   `on-demand`, the model file in `src/main/assets/`) and list it in the app:
   `android { assetPacks += listOf(":whisper_base") }`. Here the file is not in git: the
   `fetchWhisperModel` task downloads it at build time and checks its SHA-256.
2. Depend on `:ai-kit-play` and use it instead of `models.ensureInstalled()`:

```kotlin
val delivery = PlayModelDelivery(context, aiKit)
delivery.ensureInstalled().collect { state -> /* same ModelDownloadState values */ }
// On ModelDownloadState.WaitingForConfirmation: delivery.showConfirmation(activity)
```

`PlayModelDelivery` copies the model into AiKit's folder, checks it, and removes the pack so the
model is stored once. When the app was not installed from Play (Android Studio runs, sideloaded
APKs) it uses the HTTP download above instead.

Test the Play path on a phone with bundletool's local testing:

```
./gradlew :sample:bundleDebug
bundletool build-apks --bundle=sample/build/outputs/bundle/debug/sample-debug.aab \
    --output=sample.apks --local-testing --connected-device
bundletool install-apks --apks=sample.apks
```

A normal Run from Android Studio installs a plain APK, which takes the HTTP path.

Cancel the collecting coroutine to stop a transcription. Errors are `AiKitException` subclasses.

Public: `AiKit`, `AiKitConfig`, `ModelManager`, `Transcriber`, `Transcript` / `Segment` / `Word`,
`ModelDownloadState`, `AudioInput`, `TranscribeOptions`, `TranscriptionState`, `Language`, `WhisperModel`, `AiKitException`.
Everything in `com.lowbyte.aikit.internal` is private to the SDK.

## Next (from the build plan)

- Week 2 (done): audio formats and video files with MediaExtractor + MediaCodec, 30 s chunks.
- Week 3 (done): word timing snapped to pauses, language checks and candidates, piece progress.
- Week 4 (done): background model download with WorkManager, model choice by RAM.
- Week 5: speed tuning and error handling (done). Connecting to VideoEditor is next.
