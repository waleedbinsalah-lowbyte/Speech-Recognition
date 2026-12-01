package com.lowbyte.aikit

import org.junit.Assert.assertEquals
import org.junit.Test

class WhisperModelTest {
    private val gb = 1024L * 1024 * 1024

    @Test
    fun choosesByRam() {
        // What phones report is a bit under the advertised size.
        assertEquals(WhisperModel.TINY, WhisperModel.recommendedFor((2.8 * gb).toLong()))
        assertEquals(WhisperModel.BASE, WhisperModel.recommendedFor((3.6 * gb).toLong()))  // "4 GB"
        assertEquals(WhisperModel.BASE, WhisperModel.recommendedFor((5.5 * gb).toLong()))  // "6 GB"
        assertEquals(WhisperModel.SMALL, WhisperModel.recommendedFor((7.4 * gb).toLong())) // "8 GB"
    }

    @Test
    fun lowRamPhonesGetTiny() {
        assertEquals(WhisperModel.TINY, WhisperModel.recommendedFor(6L * gb, lowRamDevice = true))
    }
}
