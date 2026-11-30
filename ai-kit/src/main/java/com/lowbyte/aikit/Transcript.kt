package com.lowbyte.aikit

/** The result of a transcription. All times are milliseconds from the start of the audio. */
public data class Transcript(
    /** The language that was used or detected, such as "ur" or "en". */
    val language: Language,
    val durationMs: Long,
    val segments: List<Segment>,
    /** What the language detection heard, when it ran. See [LanguageCheck]. */
    val languageCheck: LanguageCheck? = null,
) {
    /** All words in order, across segments. */
    val words: List<Word> get() = segments.flatMap { it.words }

    /** The whole text as one string. */
    val text: String get() = segments.joinToString(" ") { it.text }.trim()
}

/** A sentence-like piece of speech, as Whisper splits it. */
public data class Segment(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val words: List<Word>,
)

/** One word with its timing. [confidence] is 0.0 to 1.0. */
public data class Word(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val confidence: Float,
)

/**
 * Result of listening for the spoken language at the start of the audio.
 *
 * @param requested the language asked for ([Language.AUTO] if none).
 * @param detected the most likely spoken language (among the candidates, if any were given).
 * @param probability how sure the detection is about [detected], 0.0 to 1.0.
 * @param top the most likely languages with their probabilities, best first.
 */
public data class LanguageCheck(
    val requested: Language,
    val detected: Language,
    val probability: Float,
    val top: List<Pair<Language, Float>>,
) {
    /**
     * True when a language was asked for but the audio clearly sounds like another one,
     * for example Urdu chosen for English speech. Worth telling the user.
     */
    val mismatch: Boolean
        get() = requested != Language.AUTO && detected != requested && probability >= 0.5f &&
            (top.firstOrNull { it.first == requested }?.second ?: 0f) < 0.1f

    /** True when even the best guess is unsure (below 0.5), for example for music or noise. */
    val uncertain: Boolean get() = probability < 0.5f
}
