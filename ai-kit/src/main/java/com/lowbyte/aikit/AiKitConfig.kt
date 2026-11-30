package com.lowbyte.aikit

/**
 * Settings for [AiKit].
 *
 * @param model which Whisper model to use. [WhisperModel.recommendedFor] picks one by phone RAM.
 * @param threads CPU threads for speech recognition. 0 = choose automatically.
 * @param modelBaseUrl where [ModelManager] downloads models from (used from week 4).
 */
public data class AiKitConfig(
    val model: WhisperModel = WhisperModel.BASE,
    val threads: Int = 0,
    val modelBaseUrl: String = "",
)
