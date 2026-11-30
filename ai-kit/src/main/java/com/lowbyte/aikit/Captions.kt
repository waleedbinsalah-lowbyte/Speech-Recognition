package com.lowbyte.aikit

/** One subtitle line: [text] is shown from [startMs] to [endMs] (milliseconds from the start). */
public data class Caption(val startMs: Long, val endMs: Long, val text: String)

/**
 * Splits the transcript into subtitle lines that are easy to read: a new line starts after a
 * sentence ends, after a pause, or when the line would get too long. Each line stays on screen
 * at least [minDurationMs] if the next line leaves room.
 *
 * @param maxChars longest line, in characters.
 * @param maxDurationMs longest time one line stays on screen.
 * @param pauseMs a silence at least this long starts a new line.
 */
public fun Transcript.captions(
    maxChars: Int = 42,
    maxDurationMs: Long = 5_000,
    pauseMs: Long = 800,
    minDurationMs: Long = 1_000,
): List<Caption> {
    val lines = ArrayList<Caption>()
    for (segment in segments) {
        if (segment.words.isEmpty()) {
            if (segment.text.isNotBlank()) lines += Caption(segment.startMs, segment.endMs, segment.text.trim())
            continue
        }
        var start = 0L
        var end = 0L
        val text = StringBuilder()
        fun flush() {
            if (text.isNotEmpty()) lines += Caption(start, end, text.toString())
            text.clear()
        }
        for (word in segment.words) {
            val w = word.text.trim()
            if (w.isEmpty()) continue
            if (text.isNotEmpty()) {
                val tooLong = text.length + 1 + w.length > maxChars
                val tooSlow = word.endMs - start > maxDurationMs
                val pause = word.startMs - end >= pauseMs
                if (tooLong || tooSlow || pause) flush()
            }
            if (text.isEmpty()) start = word.startMs else text.append(' ')
            text.append(w)
            end = maxOf(end, word.endMs)
            if (w.last() in SENTENCE_END) flush()
        }
        flush()
    }
    // Give short lines a little more time, without running into the next line.
    return lines.mapIndexed { i, c ->
        val limit = lines.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
        val end = maxOf(c.endMs, minOf(c.startMs + minDurationMs, limit))
        c.copy(endMs = maxOf(end, c.startMs + 1))
    }
}

/** The subtitles as an SRT file (the most widely supported format). */
public fun Transcript.toSrt(): String = captions().toSrt()

/** The subtitles as a WebVTT file (for web players and HTML5 video). */
public fun Transcript.toWebVtt(): String = captions().toWebVtt()

public fun List<Caption>.toSrt(): String = buildString {
    this@toSrt.forEachIndexed { i, c ->
        append(i + 1).append('\n')
        append(time(c.startMs, ',')).append(" --> ").append(time(c.endMs, ',')).append('\n')
        append(c.text).append("\n\n")
    }
}

public fun List<Caption>.toWebVtt(): String = buildString {
    append("WEBVTT\n\n")
    this@toWebVtt.forEach { c ->
        append(time(c.startMs, '.')).append(" --> ").append(time(c.endMs, '.')).append('\n')
        append(c.text).append("\n\n")
    }
}

private val SENTENCE_END = setOf('.', '!', '?', '۔', '؟', '।', '。', '！', '？')

private fun time(ms: Long, sep: Char): String {
    val h = ms / 3_600_000
    val m = ms / 60_000 % 60
    val s = ms / 1_000 % 60
    return "%02d:%02d:%02d%c%03d".format(h, m, s, sep, ms % 1_000)
}
