package com.lowbyte.aikit

/**
 * Result of [SpeechDetector.check].
 *
 * @param hasSpeech true when someone is heard talking in the checked part.
 * @param speechMs how much of the checked part is speech.
 * @param checkedMs how much audio was checked (from the start, or from `fromMs`). Shorter than
 *   the file when `maxSeconds` stopped the check early: then `hasSpeech = false` only says the
 *   checked part is quiet.
 * @param segments the speech parts, in ms from the start of the file.
 */
public data class SpeechCheck(
    val hasSpeech: Boolean,
    val speechMs: Long,
    val checkedMs: Long,
    val segments: List<LongRange>,
)
