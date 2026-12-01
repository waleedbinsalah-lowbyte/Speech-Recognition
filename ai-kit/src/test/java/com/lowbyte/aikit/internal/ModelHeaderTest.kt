package com.lowbyte.aikit.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ModelHeaderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The real header of ggml-base-q5_1.bin, padded to a plausible size. */
    private fun model(vararg override: Pair<Int, Int>): java.io.File {
        val h = intArrayOf(51865, 1500, 512, 8, 6, 448, 512, 8, 6, 80, 1009)
        override.forEach { (i, v) -> h[i] = v }
        val b = ByteBuffer.allocate(2_000_000).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x67676d6c); h.forEach { b.putInt(it) }
        return tmp.newFile().apply { writeBytes(b.array()) }
    }

    @Test fun realHeaderPasses() = assertNull(ModelHeader.problem(model()))

    @Test fun badWeightTypeFails() = assertEquals("unsupported weight type 4", ModelHeader.problem(model(10 to 4)))

    @Test
    fun junkFails() {
        assertNotNull(ModelHeader.problem(model(0 to 117901063)))
        assertNotNull(ModelHeader.problem(tmp.newFile().apply { writeBytes("lmgg".toByteArray() + ByteArray(4096) { 7 }) }))
        assertNotNull(ModelHeader.problem(tmp.newFile().apply { writeBytes(ByteArray(10)) }))
    }
}
