package com.lowbyte.aikit.internal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class StreamingResamplerTest {

    private fun signal(n: Int, rate: Int) = FloatArray(n) { i ->
        (0.5 * sin(2 * Math.PI * 440 * i / rate) + 0.1 * sin(2 * Math.PI * 3000 * i / rate)).toFloat()
    }

    /** Pushes [input] in random-sized pieces and checks the result equals the one-shot resampler. */
    private fun check(fromRate: Int, seconds: Double = 1.3) {
        val input = signal((fromRate * seconds).toInt(), fromRate)
        val expected = Resampler.resample(input, fromRate, WavReader.TARGET_SAMPLE_RATE)

        val r = StreamingResampler(fromRate, WavReader.TARGET_SAMPLE_RATE)
        val rnd = Random(fromRate)
        var pos = 0
        while (pos < input.size) {
            val n = minOf(input.size - pos, 1 + rnd.nextInt(5000))
            val piece = FloatArray(n + 7) // bigger than needed, like a reused decode buffer
            input.copyInto(piece, 0, pos, pos + n)
            r.push(piece, n)
            pos += n
        }
        val actual = r.finish()
        assertEquals("length for $fromRate Hz", expected.size, actual.size)
        assertArrayEquals("samples for $fromRate Hz", expected, actual, 0f)
    }

    @Test fun from48k() = check(48_000)
    @Test fun from44k1() = check(44_100)
    @Test fun from22k05() = check(22_050)
    @Test fun from8kUpsamples() = check(8_000)
    @Test fun from16kPassesThrough() = check(16_000)
    @Test fun from24k() = check(24_000)

    @Test
    fun emptyInput() {
        assertEquals(0, StreamingResampler(44_100, 16_000).finish().size)
    }
}
