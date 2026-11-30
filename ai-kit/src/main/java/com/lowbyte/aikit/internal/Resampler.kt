package com.lowbyte.aikit.internal

/**
 * Simple linear-interpolation resampler. Good enough for speech recognition.
 * When going down in rate, a short moving average first removes most aliasing.
 */
internal object Resampler {

    fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val source = if (fromRate > toRate) lowPass(input, fromRate / toRate) else input
        val ratio = fromRate.toDouble() / toRate
        val outSize = (input.size / ratio).toInt()
        val out = FloatArray(outSize)
        for (i in 0 until outSize) {
            val x = i * ratio
            val i0 = x.toInt()
            val i1 = minOf(i0 + 1, source.lastIndex)
            val frac = (x - i0).toFloat()
            out[i] = source[i0] * (1 - frac) + source[i1] * frac
        }
        return out
    }

    private fun lowPass(input: FloatArray, window: Int): FloatArray {
        if (window <= 1) return input
        val out = FloatArray(input.size)
        var sum = 0f
        for (i in input.indices) {
            sum += input[i]
            if (i >= window) sum -= input[i - window]
            out[i] = sum / minOf(i + 1, window)
        }
        return out
    }
}
