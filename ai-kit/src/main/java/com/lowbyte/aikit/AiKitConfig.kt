package com.lowbyte.aikit

/**
 * Settings for [AiKit].
 *
 * @param model which Whisper model to use. [WhisperModel.recommendedFor] picks one by phone RAM.
 * @param threads CPU threads for speech recognition. 0 = choose automatically.
 * @param modelBaseUrl folder URL that [ModelManager] downloads models from. The model's
 *   [WhisperModel.fileName] is added to it. Defaults to the whisper.cpp files on Hugging Face;
 *   point it at your own server (serving the same files) to host them yourself.
 * @param downloadAttempts how many times a download is tried in a row before giving up.
 *   The counter starts again whenever an attempt makes progress.
 * @param speechModelUrl where [ModelManager.ensureSpeechModel] downloads the voice detector
 *   model (Silero VAD for whisper.cpp, under 1 MB) from.
 */
public data class AiKitConfig(
    val model: WhisperModel = WhisperModel.BASE,
    val threads: Int = 0,
    val modelBaseUrl: String = DEFAULT_MODEL_BASE_URL,
    val downloadAttempts: Int = 4,
    val speechModelUrl: String = DEFAULT_SPEECH_MODEL_URL,
) {
    public companion object {
        /**
         * Settings with the model that suits this phone's memory ([WhisperModel.recommendedFor]):
         * tiny under about 4 GB RAM, base up to about 6 GB, small above.
         */
        public fun forDevice(context: android.content.Context): AiKitConfig =
            AiKitConfig(model = WhisperModel.recommendedFor(context))

        public const val DEFAULT_MODEL_BASE_URL: String =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

        public const val DEFAULT_SPEECH_MODEL_URL: String =
            "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v5.1.2.bin"
    }
}
