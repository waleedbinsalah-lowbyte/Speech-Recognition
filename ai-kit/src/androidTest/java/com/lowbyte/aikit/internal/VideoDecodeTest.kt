package com.lowbyte.aikit.internal

import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowbyte.aikit.AiKitException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.sqrt

/** Runs on a phone: videos built with the phone's encoders, then decoded back to 16 kHz speech. */
@RunWith(AndroidJUnit4::class)
class VideoDecodeTest {

    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext

    private val speech: FloatArray by lazy {
        testContext.assets.open("audio/speech.wav").use { WavReader.read(it) }
    }

    private fun decode(file: File): FloatArray =
        MediaAudioDecoder.decode({ it.setDataSource(file.absolutePath) })

    private fun rms(x: FloatArray) = sqrt(x.fold(0.0) { s, v -> s + v * v } / maxOf(1, x.size))

    @Test
    fun mp4WithSound() {
        val file = File(targetContext.cacheDir, "speech.mp4")
        TestVideos.make(file, speech, speech.size / 16_000.0)
        val audio = decode(file)
        assertEquals(speech.size / 16_000.0, audio.size / 16_000.0, 0.2)
        assertTrue(rms(audio) / rms(speech) in 0.6..1.4)
    }

    @Test
    fun threeGpWithSound() {
        val file = File(targetContext.cacheDir, "speech.3gp")
        TestVideos.make(file, speech, speech.size / 16_000.0, MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP)
        val audio = decode(file)
        assertEquals(speech.size / 16_000.0, audio.size / 16_000.0, 0.2)
    }

    @Test
    fun videoWithoutSoundSaysSo() {
        val file = File(targetContext.cacheDir, "silent.mp4")
        TestVideos.make(file, null, 3.0)
        try {
            decode(file)
            fail("expected AudioUnreadable")
        } catch (e: AiKitException.AudioUnreadable) {
            assertEquals("This video has no sound", e.message)
        }
    }

    /**
     * A 75 s video (the sentence 13 times with pauses) decoded in pieces through the chunker,
     * like Transcriber does. Also saved to the app's external files folder so it can be pulled
     * with adb and tried in the sample app.
     */
    @Test
    fun longVideoIsChunkedAtPauses() {
        val pause = FloatArray(16_000)
        val long = (0 until 13).flatMap { speech.toList() + pause.toList() }.toFloatArray()
        val file = File(targetContext.getExternalFilesDir(null), "long-speech.mp4")
        TestVideos.make(file, long, long.size / 16_000.0)

        val chunks = mutableListOf<AudioChunker.Chunk>()
        val chunker = AudioChunker { chunks += it }
        var durationMs = -1L
        MediaAudioDecoder.decodeStreaming(
            { it.setDataSource(file.absolutePath) },
            onDurationMs = { durationMs = it },
        ) { samples, n -> chunker.push(samples, n) }
        chunker.finish()

        assertEquals(long.size / 16.0, durationMs.toDouble(), 300.0)
        assertTrue("several pieces: ${chunks.size}", chunks.size >= 3)
        chunks.forEach { assertTrue(it.samples.size <= 30 * 16_000) }
        // Every cut lands in quiet audio, not in the middle of a word.
        chunks.dropLast(1).forEach { c ->
            val end = c.samples.copyOfRange(c.samples.size - 800, c.samples.size)
            assertTrue("cut ${c.index} is quiet: ${rms(end)}", rms(end) < 0.02)
        }
    }
}
