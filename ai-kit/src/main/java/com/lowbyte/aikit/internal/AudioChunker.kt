package com.lowbyte.aikit.internal

/**
 * Cuts a stream of 16 kHz samples into pieces of at most [maxSamples] for Whisper, which works
 * on 30-second windows. Each cut is made at the quietest moment of the last [searchSamples]
 * before the limit, so words are rarely split. A cut is only made once [minTailSamples] more
 * audio is buffered, so the last piece is never a tiny scrap.
 *
 * Memory stays at about one chunk, however long the video is.
 */
internal class AudioChunker(
    private val maxSamples: Int = 30 * RATE,
    private val searchSamples: Int = 5 * RATE,
    private val minTailSamples: Int = 2 * RATE,
    private val quietWindow: Int = RATE / 10,
    private val emit: (Chunk) -> Unit,
) {
    /** [samples] start at [startSample] in the whole audio. */
    class Chunk(val index: Int, val startSample: Long, val samples: FloatArray) {
        val startMs: Long get() = startSample * 1000 / RATE
        val durationMs: Long get() = samples.size * 1000L / RATE
    }

    private var buffer = FloatArray(maxSamples + minTailSamples + RATE)
    private var size = 0
    private var bufferStart = 0L
    private var index = 0

    /** Total samples received so far. */
    val received: Long get() = bufferStart + size

    fun push(samples: FloatArray, count: Int = samples.size) {
        var offset = 0
        while (offset < count) {
            if (size == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
            val n = minOf(count - offset, buffer.size - size)
            samples.copyInto(buffer, size, offset, offset + n)
            size += n
            offset += n
            while (size >= maxSamples + minTailSamples) cut(findCut())
        }
    }

    /** Emits what is left. Call once at the end. */
    fun finish() {
        if (size > 0) cut(size)
    }

    private fun cut(at: Int) {
        emit(Chunk(index++, bufferStart, buffer.copyOf(at)))
        buffer.copyInto(buffer, 0, at, size)
        size -= at
        bufferStart += at
    }

    /** Index just after the quietest [quietWindow] in [maxSamples - searchSamples, maxSamples]. */
    private fun findCut(): Int {
        val from = maxOf(quietWindow, maxSamples - searchSamples)
        var bestEnd = maxSamples
        var bestEnergy = Double.MAX_VALUE
        var energy = 0.0
        for (i in from - quietWindow until from) energy += buffer[i] * buffer[i].toDouble()
        var end = from
        while (end <= maxSamples) {
            // Prefer later cuts on ties so chunks stay long.
            if (energy <= bestEnergy) {
                bestEnergy = energy
                bestEnd = end - quietWindow / 2 // middle of the quiet window
            }
            if (end == maxSamples) break
            energy += buffer[end] * buffer[end].toDouble() - buffer[end - quietWindow] * buffer[end - quietWindow].toDouble()
            end++
        }
        return bestEnd.coerceIn(1, maxSamples)
    }

    companion object {
        const val RATE = WavReader.TARGET_SAMPLE_RATE
    }
}
