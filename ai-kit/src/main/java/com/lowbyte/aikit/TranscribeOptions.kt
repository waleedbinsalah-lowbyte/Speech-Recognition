package com.lowbyte.aikit

/**
 * @param language spoken language, or [Language.AUTO] to detect it.
 * @param translateToEnglish if true, output English text whatever the spoken language.
 * @param hint optional words that help recognition, such as names or brand words.
 * @param languageCandidates with [Language.AUTO], only choose among these languages, for
 *   example `setOf(Language.URDU, Language.ENGLISH)`. Stops Urdu speech being taken for Hindi.
 *   Empty = any language.
 * @param checkLanguage when [language] is set, also listen for the spoken language and report
 *   a mismatch in [Transcript.languageCheck] (costs one extra short model pass).
 */
public data class TranscribeOptions(
    val language: Language = Language.AUTO,
    val translateToEnglish: Boolean = false,
    val hint: String? = null,
    val languageCandidates: Set<Language> = emptySet(),
    val checkLanguage: Boolean = true,
)
