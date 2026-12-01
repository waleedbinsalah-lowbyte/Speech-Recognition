package com.lowbyte.aikit

import com.lowbyte.aikit.internal.ModelDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ErrorHandlingTest {

    @Test
    fun threadCountLeavesTwoCoresFree() {
        assertEquals(1, defaultThreads(1))
        assertEquals(4, defaultThreads(4))
        assertEquals(4, defaultThreads(6))
        assertEquals(6, defaultThreads(8)) // Samsung A15: measured fastest
        assertEquals(6, defaultThreads(12))
    }

    @Test
    fun diskFullIsRecognised() {
        assertTrue(ModelDownloader.isDiskFull(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(ModelDownloader.isDiskFull(IOException("wrapped", IOException("No space left on device"))))
        assertFalse(ModelDownloader.isDiskFull(IOException("Connection reset")))
    }
}
