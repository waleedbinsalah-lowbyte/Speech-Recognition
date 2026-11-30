package com.lowbyte.aikit.internal

import com.lowbyte.aikit.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class WordTimingTest {

    /** Silence with faint noise, and tones at the given (startMs, endMs) spans. */
    private fun audio(totalMs: Int, vararg spans: Pair<Int, Int>): FloatArray {
        val rnd = Random(7)
        val x = FloatArray(totalMs * 16) { (rnd.nextFloat() - 0.5f) * 0.001f }
        spans.forEach { (s, e) -> for (i in s * 16 until e * 16) x[i] += (0.3 * sin(i * 0.07)).toFloat() }
        return x
    }

    private fun w(text: String, s: Long, e: Long) = Word(text, s, e, 0.9f)

    @Test
    fun snapsToTheSound() {
        val samples = audio(3000, 300 to 700, 1000 to 1600, 2000 to 2400)
        // Whisper-like guesses: early starts, ends that run into the next word.
        val guess = listOf(w("one", 200, 950), w("two", 1100, 1950), w("three", 1900, 2900))
        val fixed = WordTiming.refine(guess, samples)
        val expected = listOf(300L to 700L, 1000L to 1600L, 2000L to 2400L)
        fixed.zip(expected).forEach { (word, exp) ->
            assertEquals("${word.text} start", exp.first.toDouble(), word.startMs.toDouble(), 20.0)
            assertEquals("${word.text} end", exp.second.toDouble(), word.endMs.toDouble(), 20.0)
        }
    }

    @Test
    fun keepsOrderAndMinimumLength() {
        val samples = audio(1000, 100 to 900)
        val guess = listOf(w("a", 100, 100), w("b", 120, 130), w("c", 125, 126))
        val fixed = WordTiming.refine(guess, samples)
        fixed.forEach { assertTrue(it.endMs - it.startMs >= 40) }
        fixed.zipWithNext().forEach { (a, b) -> assertTrue(a.endMs <= b.startMs) }
        assertEquals(listOf("a", "b", "c"), fixed.map { it.text })
    }

    @Test
    fun silentAudioLeavesWordsUsable() {
        val fixed = WordTiming.refine(listOf(w("x", 100, 300)), FloatArray(16_000))
        assertEquals(1, fixed.size)
        assertTrue(fixed[0].endMs > fixed[0].startMs)
    }
}
