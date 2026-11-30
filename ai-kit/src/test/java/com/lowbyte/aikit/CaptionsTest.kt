package com.lowbyte.aikit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionsTest {

    private fun words(vararg w: Pair<String, Long>, len: Long = 300) =
        w.map { (t, s) -> Word(t, s, s + len, 0.9f) }

    private fun transcript(vararg segments: List<Word>) = Transcript(
        Language.ENGLISH, 60_000,
        segments.map { Segment(it.joinToString(" ") { w -> w.text }, it.first().startMs, it.last().endMs, it) },
    )

    @Test
    fun splitsAtSentenceEnds() {
        val t = transcript(words("Hello" to 0, "there." to 400, "How" to 900, "are" to 1200, "you?" to 1500))
        val c = t.captions()
        assertEquals(listOf("Hello there.", "How are you?"), c.map { it.text })
        assertEquals(0L, c[0].startMs)
        assertEquals(900L, c[1].startMs)
        assertEquals(1900L, c[1].endMs) // ends at 1800, stretched to the 1 s minimum
    }

    @Test
    fun splitsAtPausesAndLength() {
        val t = transcript(words("one" to 0, "two" to 400, "three" to 3000))
        assertEquals(listOf("one two", "three"), t.captions().map { it.text })

        val many = (0 until 30).map { "word$it" to it * 350L }.toTypedArray()
        val c = transcript(words(*many)).captions()
        c.forEach { assertTrue(it.text, it.text.length <= 42) }
        assertEquals(many.joinToString(" ") { it.first }, c.joinToString(" ") { it.text })
    }

    @Test
    fun shortLinesGetMoreTimeButNeverOverlap() {
        val c = transcript(words("Hi." to 0, len = 200), words("Next." to 500, len = 200)).captions()
        assertEquals(500L, c[0].endMs) // stretched towards 1 s, stopped at the next line
        assertEquals(1500L, c[1].endMs) // last line gets the full second
        c.zipWithNext().forEach { (a, b) -> assertTrue(a.endMs <= b.startMs) }
    }

    @Test
    fun srtAndVtt() {
        val t = transcript(words("Hello." to 3_723_045, len = 1000))
        assertEquals("1\n01:02:03,045 --> 01:02:04,045\nHello.\n\n", t.toSrt())
        assertEquals("WEBVTT\n\n01:02:03.045 --> 01:02:04.045\nHello.\n\n", t.toWebVtt())
    }

    @Test
    fun urduSentenceEnd() {
        val t = transcript(words("یہ" to 0, "ٹیسٹ" to 300, "ہے۔" to 600, "دوسرا" to 1000))
        assertEquals(2, t.captions().size)
    }
}
