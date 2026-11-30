package com.lowbyte.aikit

/**
 * @param language spoken language, or [Language.AUTO] to detect it.
 * @param translateToEnglish if true, output English text whatever the spoken language.
 * @param hint optional words that help recognition, such as names or brand words.
 */
public data class TranscribeOptions(
    val language: Language = Language.AUTO,
    val translateToEnglish: Boolean = false,
    val hint: String? = null,
)
