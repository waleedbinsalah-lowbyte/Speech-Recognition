package com.lowbyte.aikit.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavReaderTest {

    private fun wav16(sampleRate: Int, channels: Int, samples: ShortArray): ByteArray {
        val dataSize = samples.size * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            .putInt(sampleRate).putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        buf.put("data".toByteArray()).putInt(dataSize)
        samples.forEach { buf.putShort(it) }
        return buf.array()
    }

    @Test
    fun reads16kMonoAsIs() {
        val out = WavReader.decode(wav16(16_000, 1, shortArrayOf(0, 16384, -16384, 32767)))
        assertEquals(4, out.size)
        assertEquals(0.5f, out[1], 0.001f)
        assertEquals(-0.5f, out[2], 0.001f)
    }

    @Test
    fun mixesStereoToMono() {
        val out = WavReader.decode(wav16(16_000, 2, shortArrayOf(16384, 0, 16384, 0)))
        assertEquals(2, out.size)
        assertEquals(0.25f, out[0], 0.001f)
    }

    @Test
    fun resamples48kTo16k() {
        val out = WavReader.decode(wav16(48_000, 1, ShortArray(48_000)))
        assertTrue(out.size in 15_990..16_000)
    }

    @Test(expected = com.lowbyte.aikit.AiKitException.AudioUnreadable::class)
    fun rejectsNonWav() {
        WavReader.decode(ByteArray(100))
    }
}
