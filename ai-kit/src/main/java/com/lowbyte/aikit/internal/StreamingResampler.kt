package com.lowbyte.aikit.internal

/**
 * The same conversion as [Resampler.resample], fed in pieces. Used while decoding so the
 * full-rate audio (for example 48 kHz stereo) never has to be held in memory at once.
 * Gives exactly the same samples as [Resampler.resample] on the joined input.
 */
internal class StreamingResampler(fromRate: Int, private val toRate: Int) {
    private val fromRate = fromRate
    private val ratio = fromRate.toDouble() / toRate
    private val window = if (fromRate > toRate) maxOf(1, fromRate / toRate) else 1
    private val ring = FloatArray(window)
    private var sum = 0f
    private var seen = 0L
    private var prev = 0f
    private var nextOut = 0L

    private var out = FloatArray(1 shl 16)
    private var size = 0

    fun push(samples: FloatArray, count: Int = samples.size) {
        if (fromRate == toRate) {
            for (j in 0 until count) add(samples[j])
            seen += count
            return
        }
        for (j in 0 until count) {
            val idx = seen
            val s = filter(samples[j], idx)
            seen++
            while (true) {
                val x = nextOut * ratio
                val i0 = x.toLong()
                if (i0 + 1 > idx) break
                val frac = (x - i0).toFloat()
                // i0 == idx - 1 here, so prev is sample i0 and s is sample i0 + 1.
                add(prev * (1 - frac) + s * frac)
                nextOut++
            }
            prev = s
        }
    }

    /** All output samples. Call once, after the last [push]. */
    fun finish(): FloatArray {
        flushTail()
        return out.copyOf(size)
    }

    /** Hands the output produced since the last call to [sink] and forgets it, to keep memory low. */
    fun drain(sink: (FloatArray, Int) -> Unit) {
        if (size > 0) sink(out, size)
        size = 0
    }

    /** Call once at the end of the input, then [drain] a last time. */
    fun flushTail() {
        if (fromRate != toRate) {
            val total = (seen / ratio).toLong()
            while (nextOut < total) {
                add(prev)
                nextOut++
            }
        }
    }

    private fun filter(v: Float, i: Long): Float {
        if (window <= 1) return v
        val slot = (i % window).toInt()
        val old = ring[slot]
        sum += v
        if (i >= window) sum -= old
        ring[slot] = v
        return sum / minOf(i + 1, window.toLong())
    }

    private fun add(v: Float) {
        if (size == out.size) out = out.copyOf(out.size * 2)
        out[size++] = v
    }
}
