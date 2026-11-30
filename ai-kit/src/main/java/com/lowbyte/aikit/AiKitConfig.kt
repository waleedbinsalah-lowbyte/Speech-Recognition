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
 */
public data class AiKitConfig(
    val model: WhisperModel = WhisperModel.BASE,
    val threads: Int = 0,
    val modelBaseUrl: String = DEFAULT_MODEL_BASE_URL,
    val downloadAttempts: Int = 4,
) {
    public companion object {
        public const val DEFAULT_MODEL_BASE_URL: String =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
    }
}
