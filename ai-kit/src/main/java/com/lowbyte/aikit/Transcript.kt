package com.lowbyte.aikit

/** The result of a transcription. All times are milliseconds from the start of the audio. */
public data class Transcript(
    /** The language that was used or detected, such as "ur" or "en". */
    val language: Language,
    val durationMs: Long,
    val segments: List<Segment>,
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
