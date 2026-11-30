package com.lowbyte.aikit.internal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class AudioChunkerTest {

    private val rate = AudioChunker.RATE

    private fun run(input: FloatArray, pieceMax: Int = 7_000): List<AudioChunker.Chunk> {
        val chunks = mutableListOf<AudioChunker.Chunk>()
        val chunker = AudioChunker { chunks += it }
        val rnd = Random(1)
        var pos = 0
        while (pos < input.size) {
            val n = minOf(input.size - pos, 1 + rnd.nextInt(pieceMax))
            chunker.push(input.copyOfRange(pos, pos + n))
            pos += n
        }
        chunker.finish()
        return chunks
    }

    private fun tone(seconds: Double) = FloatArray((seconds * rate).toInt()) { (0.3 * sin(it * 0.05)).toFloat() }

    @Test
    fun shortAudioIsOneChunk() {
        val input = tone(12.0)
        val chunks = run(input)
        assertEquals(1, chunks.size)
        assertArrayEquals(input, chunks[0].samples, 0f)
    }

    @Test
    fun longAudioIsSplitWithoutLosingSamples() {
        val input = tone(95.3)
        val chunks = run(input)
        assertTrue(chunks.size >= 4)
        chunks.forEach { assertTrue("chunk ${it.index} <= 30 s", it.samples.size <= 30 * rate) }
        chunks.dropLast(1).forEach { assertTrue("chunk ${it.index} >= 25 s", it.samples.size >= 25 * rate - rate / 10) }
        assertTrue("last chunk not a scrap", chunks.last().samples.size >= 2 * rate)
        // Pieces join back into the input, and start offsets line up.
        var start = 0L
        chunks.forEachIndexed { i, c ->
            assertEquals(i, c.index)
            assertEquals(start, c.startSample)
            start += c.samples.size
        }
        assertArrayEquals(input, chunks.flatMap { it.samples.toList() }.toFloatArray(), 0f)
    }

    @Test
    fun cutsInTheSilence() {
        // Loud everywhere except a 0.5 s pause at 27.0-27.5 s.
        val input = tone(40.0)
        for (i in (27.0 * rate).toInt() until (27.5 * rate).toInt()) input[i] = 0f
        val first = run(input).first()
        val cutSec = first.samples.size.toDouble() / rate
        assertTrue("cut at $cutSec s", cutSec in 27.0..27.5)
    }

    @Test
    fun emptyInputGivesNoChunks() {
        assertEquals(0, run(FloatArray(0)).size)
    }
}
