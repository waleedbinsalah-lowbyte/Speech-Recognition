package com.lowbyte.aikit.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class WordAssemblerTest {

    private fun tok(text: String, start: Long, end: Long, isText: Boolean = true) =
        RawToken(text.toByteArray(Charsets.UTF_8), start, end, isText, 0.9f)

    @Test
    fun joinsPiecesIntoWords() {
        val words = WordAssembler.assemble(
            listOf(
                tok("[_BEG_]", 0, 0, isText = false),
                tok(" Hel", 0, 200),
                tok("lo", 200, 400),
                tok(" world", 450, 900),
                tok(".", 900, 950),
            ),
        )
        assertEquals(listOf("Hello", "world."), words.map { it.text })
        assertEquals(0L, words[0].startMs)
        assertEquals(400L, words[0].endMs)
        assertEquals(950L, words[1].endMs)
    }

    @Test
    fun joinsSplitUtf8BytesForUrdu() {
        // "سلام" split in the middle of a 2-byte letter, as Whisper can do.
        val bytes = " سلام".toByteArray(Charsets.UTF_8)
        val tokens = listOf(
            RawToken(bytes.copyOfRange(0, 4), 0, 100, true, 0.8f),
            RawToken(bytes.copyOfRange(4, bytes.size), 100, 300, true, 0.8f),
        )
        val words = WordAssembler.assemble(tokens)
        assertEquals(listOf("سلام"), words.map { it.text })
    }

    @Test
    fun emptyInputGivesNoWords() {
        assertEquals(0, WordAssembler.assemble(emptyList()).size)
    }
}
