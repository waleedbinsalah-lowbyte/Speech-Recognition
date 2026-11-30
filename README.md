# AiKit

On-device AI SDK for the LowByte video editor. Version 0.1.0 = week 1 of the build plan:
Whisper speech recognition running on the phone, with word timings.

## Modules

| Module | What it is |
| --- | --- |
| `:ai-kit` | The SDK (Android library). Kotlin API plus whisper.cpp built with the NDK. |
| `:sample` | A small test app: import a model, pick a WAV file, transcribe. |
| `third_party/whisper.cpp` | whisper.cpp v1.9.6 (MIT), vendored. See `VENDORED.md`. |

## Try it

1. Open this folder in Android Studio and let Gradle sync. The NDK and CMake 3.22.1 are installed
   from the SDK Manager if missing. The first native build takes a few minutes.
2. Download a model to your phone, for example `ggml-base-q5_1.bin` from
   https://huggingface.co/ggerganov/whisper.cpp/tree/main
3. Run `:sample` on a real phone (arm64). In the app:
   import the model, pick a WAV file, choose a language, tap Transcribe.

The sample uses the base model. Change `WhisperModel.BASE` in `MainActivity` to try tiny or small.

## Public API

```kotlin
val aiKit = AiKit.create(context, AiKitConfig(model = WhisperModel.BASE))

aiKit.models.importModel(WhisperModel.BASE, uri)      // week 4 adds download()

aiKit.transcriber
    .transcribe(AudioInput.WavFile(file), TranscribeOptions(language = Language.URDU))
    .collect { state ->
        when (state) {
            is TranscriptionState.Progress -> showProgress(state.percent)
            is TranscriptionState.Completed -> showWords(state.transcript.words)
        }
    }
```

Cancel the collecting coroutine to stop a transcription. Errors are `AiKitException` subclasses.

Public: `AiKit`, `AiKitConfig`, `ModelManager`, `Transcriber`, `Transcript` / `Segment` / `Word`,
`AudioInput`, `TranscribeOptions`, `TranscriptionState`, `Language`, `WhisperModel`, `AiKitException`.
Everything in `com.lowbyte.aikit.internal` is private to the SDK.

## Next (from the build plan)

- Week 2: decode audio from video files with MediaExtractor + MediaCodec, 30 s chunks.
- Week 3: better word timing, language checks, chunk progress.
- Week 4: model download with WorkManager, checksums, model choice by RAM.
- Week 5: speed tuning on a low-end phone, error handling, connect to VideoEditor.
