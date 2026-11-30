package com.lowbyte.aikit.internal

import com.lowbyte.aikit.Word
import kotlin.math.abs

/**
 * Snaps word times to the audio. Whisper's word times are estimates that often start a word
 * where the previous one ended, before a pause. Using the loudness of 10 ms frames, this moves
 * boundaries onto the real pauses. Times are in ms from the start of the samples.
 *
 * It never reorders words, keeps every word at least 40 ms long, and never lets words overlap.
 */
internal object WordTiming {

    private const val RATE = WavReader.TARGET_SAMPLE_RATE
    private const val FRAME_MS = 10
    private const val FRAME = RATE * FRAME_MS / 1000

    /**
     * Moves word boundaries onto pauses in the audio. Between two words, if there is a pause
     * (at least [minPauseMs] of quiet) near Whisper's boundary, the first word ends where the
     * pause starts and the next word starts where it ends. Where speech runs on without a
     * pause, Whisper's boundary is kept. The first word's start and the last word's end are
     * moved off silence too.
     */
    fun refine(
        words: List<Word>,
        samples: FloatArray,
        minWordMs: Long = 40,
        minPauseMs: Long = 60,
        maxShiftMs: Long = 800,
    ): List<Word> {
        if (words.isEmpty() || samples.size < FRAME * 3) return words
        val voiced = voicedFrames(frameEnergy(samples))
        val frames = voiced.size
        val pauses = pauses(voiced, (minPauseMs / FRAME_MS).toInt().coerceAtLeast(1)) // (startMs, endMs)
        if (pauses.isEmpty()) return words
        val totalMs = frames.toLong() * FRAME_MS

        val start = LongArray(words.size) { words[it].startMs.coerceIn(0, totalMs) }
        val end = LongArray(words.size) { words[it].endMs.coerceIn(0, totalMs) }

        // Boundaries between words.
        for (i in 0 until words.size - 1) {
            val boundary = (end[i] + start[i + 1]) / 2
            val lo = start[i] + minWordMs
            val hi = maxOf(words[i + 1].endMs, start[i + 1] + minWordMs) - minWordMs
            val best = pauses
                .filter { (ps, pe) -> ps >= lo && pe <= hi && minOf(abs(ps - boundary), abs(pe - boundary)) <= maxShiftMs }
                .minByOrNull { (ps, pe) -> if (boundary in ps..pe) 0 else minOf(abs(ps - boundary), abs(pe - boundary)) }
            if (best != null) {
                end[i] = best.first
                start[i + 1] = best.second
            }
        }
        // First word: skip leading silence. Last word: stop at trailing silence.
        pauses.firstOrNull { (ps, pe) -> start[0] in ps until pe && pe < end[0] }?.let { start[0] = it.second }
        val last = words.lastIndex
        pauses.firstOrNull { (ps, pe) -> end[last] in (ps + 1)..pe && ps > start[last] }?.let { end[last] = it.first }

        // Keep order and a minimum length.
        val out = ArrayList<Word>(words.size)
        var prevEnd = 0L
        for (i in words.indices) {
            val s = maxOf(start[i], prevEnd)
            val e = maxOf(end[i], s + minWordMs)
            out += words[i].copy(startMs = s, endMs = e)
            prevEnd = e
        }
        return out
    }

    /** Runs of at least [minFrames] unvoiced frames, as (startMs, endMs). */
    private fun pauses(voiced: BooleanArray, minFrames: Int): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        var runStart = -1
        for (f in 0..voiced.size) {
            val quiet = f < voiced.size && !voiced[f]
            if (quiet && runStart < 0) runStart = f
            if (!quiet && runStart >= 0) {
                if (f - runStart >= minFrames) out += runStart.toLong() * FRAME_MS to f.toLong() * FRAME_MS
                runStart = -1
            }
        }
        return out
    }

    private fun frameEnergy(samples: FloatArray): DoubleArray {
        val n = samples.size / FRAME
        return DoubleArray(n) { f ->
            var sum = 0.0
            for (i in f * FRAME until (f + 1) * FRAME) sum += samples[i] * samples[i].toDouble()
            sum / FRAME
        }
    }

    /** A frame is voiced when it is clearly above the background noise. */
    private fun voicedFrames(energy: DoubleArray): BooleanArray {
        val sorted = energy.sortedArray()
        val noise = sorted[(sorted.size * 0.1).toInt().coerceAtMost(sorted.lastIndex)]
        val peak = sorted[(sorted.size * 0.98).toInt().coerceAtMost(sorted.lastIndex)]
        val threshold = maxOf(noise * 6, peak * 0.003, 1e-7)
        return BooleanArray(energy.size) { energy[it] > threshold }
    }
}
