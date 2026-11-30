package com.lowbyte.aikit.internal

import com.lowbyte.aikit.Word

/** One Whisper token as read from native code. Text is raw UTF-8 bytes. */
internal class RawToken(
    val bytes: ByteArray,
    val startMs: Long,
    val endMs: Long,
    val isText: Boolean,
    val probability: Float,
    /** DTW time of the token in ms (closer to when it is spoken), or -1 when not computed. */
    val dtwMs: Long = -1,
)

/**
 * Joins Whisper tokens into words.
 *
 * Whisper tokens are pieces of words. A token that starts with a space begins a new word.
 * The bytes of a word are joined before decoding, because a single Urdu or Arabic letter
 * can be split across two tokens.
 */
internal object WordAssembler {

    fun assemble(tokens: List<RawToken>): List<Word> {
        val words = mutableListOf<Word>()
        var bytes = java.io.ByteArrayOutputStream()
        var start = 0L
        var end = 0L
        var probSum = 0f
        var count = 0

        fun flush() {
            if (count == 0) return
            val text = bytes.toByteArray().toString(Charsets.UTF_8).trim()
            if (text.isNotEmpty()) {
                if (isPunctuationOnly(text) && words.isNotEmpty()) {
                    // Attach "," "." "?" etc. to the word before.
                    val last = words.removeAt(words.lastIndex)
                    words += last.copy(text = last.text + text, endMs = maxOf(last.endMs, end))
                } else {
                    words += Word(text, start, maxOf(start, end), probSum / count)
                }
            }
            bytes = java.io.ByteArrayOutputStream()
            probSum = 0f
            count = 0
        }

        for (token in tokens) {
            if (!token.isText || token.bytes.isEmpty()) continue
            val startsWord = token.bytes[0] == SPACE
            if (startsWord || count == 0) {
                flush()
                start = if (token.dtwMs >= 0) token.dtwMs else token.startMs
            }
            bytes.write(token.bytes)
            end = maxOf(token.endMs, start)
            probSum += token.probability
            count++
        }
        flush()
        return words
    }

    private fun isPunctuationOnly(text: String): Boolean =
        text.all { !it.isLetterOrDigit() }

    private const val SPACE: Byte = 0x20
}
