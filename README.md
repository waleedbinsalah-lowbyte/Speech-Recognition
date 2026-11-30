# AiKit

On-device AI SDK for the LowByte video editor. Version 0.1.0 = week 1 of the build plan:
Whisper speech recognition running on the phone, with word timings.

## Modules

| Module | What it is |
| --- | --- |
| `:ai-kit` | The SDK (Android library). Kotlin API plus whisper.cpp built with the NDK. |
| `:sample` | A small test app: download (or import) a model, pick a WAV file, transcribe. |
| `third_party/whisper.cpp` | whisper.cpp v1.9.6 (MIT), vendored. See `VENDORED.md`. |

## Try it

1. Open this folder in Android Studio and let Gradle sync. The NDK and CMake 3.22.1 are installed
   from the SDK Manager if missing. The first native build takes a few minutes.
2. Run `:sample` on a real phone (arm64). In the app: tap Download model (57 MB) or just
   pick a WAV file and tap Transcribe, which downloads the model first. Pausing keeps the bytes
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
    .transcribe(AudioInput.WavFile(file), TranscribeOptions(language = Language.URDU))
    .collect { state ->
        when (state) {
            is TranscriptionState.Progress -> showProgress(state.percent)
            is TranscriptionState.Completed -> showWords(state.transcript.words)
        }
    }
```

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
- The download runs in the caller's coroutine, so it stops if the screen's scope ends. A background
  WorkManager download is still on the week 4 list.

Cancel the collecting coroutine to stop a transcription. Errors are `AiKitException` subclasses.

Public: `AiKit`, `AiKitConfig`, `ModelManager`, `Transcriber`, `Transcript` / `Segment` / `Word`,
`ModelDownloadState`, `AudioInput`, `TranscribeOptions`, `TranscriptionState`, `Language`, `WhisperModel`, `AiKitException`.
Everything in `com.lowbyte.aikit.internal` is private to the SDK.

## Next (from the build plan)

- Week 2: decode audio from video files with MediaExtractor + MediaCodec, 30 s chunks.
- Week 3: better word timing, language checks, chunk progress.
- Week 4: move the model download (done, in-app) to WorkManager so it survives leaving the app.
- Week 5: speed tuning on a low-end phone, error handling, connect to VideoEditor.
