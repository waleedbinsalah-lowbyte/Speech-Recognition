package com.lowbyte.aikit.internal

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowbyte.aikit.AiKitException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Runs on a phone: decodes the same 4.4 s spoken sentence stored in several formats and checks
 * each result against the WAV version (length, loudness and waveform similarity).
 */
@RunWith(AndroidJUnit4::class)
class MediaAudioDecoderTest {

    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext

    private fun asset(name: String): File {
        val out = File(targetContext.cacheDir, name.substringAfterLast('/'))
        testContext.assets.open(name).use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private val reference: FloatArray by lazy { asset("audio/speech.wav").inputStream().use { WavReader.read(it) } }

    private fun decode(file: File): FloatArray {
        val progress = mutableListOf<Int>()
        val samples = MediaAudioDecoder.decode({ it.setDataSource(file.absolutePath) }, onProgress = { progress += it })
        assertEquals("progress ends at 100", 100, progress.last())
        assertTrue("progress goes up", progress.zipWithNext().all { (a, b) -> b >= a })
        return samples
    }

    private fun assertSameSpeech(name: String, actual: FloatArray, minSimilarity: Double = 0.8) {
        val ref = reference
        val seconds = actual.size / 16_000.0
        assertEquals("$name length (s)", ref.size / 16_000.0, seconds, 0.15)
        val ratio = rms(actual) / rms(ref)
        assertTrue("$name loudness ratio $ratio", ratio in 0.7..1.3)
        val sim = bestCorrelation(ref, actual, maxLag = 16_000 / 5)
        assertTrue("$name similarity $sim", sim >= minSimilarity)
    }

    @Test fun aacM4aStereo44k() = assertSameSpeech("m4a", decode(asset("audio/speech.m4a")))

    @Test fun aacM4aMono22k() = assertSameSpeech("m4a 22k", decode(asset("audio/speech_mono22k.m4a")))

    @Test fun flacStereo44k() = assertSameSpeech("flac", decode(asset("audio/speech.flac")))

    @Test fun wavThroughMediaCodec() = assertSameSpeech("wav", decode(asset("audio/speech.wav")), minSimilarity = 0.99)

    /** Any files dropped into androidTest/assets/audio/extra (not committed) must decode to sound. */
    @Test
    fun extraFilesDecode() {
        // Nothing to check when no extra files were added.
        testContext.assets.list("audio/extra").orEmpty().forEach { name ->
            val samples = decode(asset("audio/extra/$name"))
            android.util.Log.i("AiKitTest", "extra $name: ${samples.size / 16_000.0} s, rms ${rms(samples)}")
            assertTrue("$name decoded something", samples.size > 1_000)
            assertTrue("$name not silent", rms(samples) > 0.001)
        }
    }

    @Test
    fun oggOpusEncodedOnThePhone() {
        val ogg = File(targetContext.cacheDir, "speech.ogg")
        encodeOggOpus(reference, ogg)
        assertSameSpeech("ogg/opus", decode(ogg), minSimilarity = 0.7)
    }

    @Test
    fun oggVorbisSystemSound() {
        val sound = listOf("/system/media/audio/notifications", "/product/media/audio/notifications")
            .map(::File).flatMap { it.listFiles()?.toList().orEmpty() }
            .firstOrNull { it.name.endsWith(".ogg") }
        assumeTrue("no system .ogg sound on this phone", sound != null)
        val samples = decode(sound!!)
        assertTrue("decoded something", samples.size > 1_000)
        assertTrue("not silent", rms(samples) > 0.001)
    }

    @Test(expected = AiKitException.AudioUnreadable::class)
    fun notAudioFails() {
        val junk = File(targetContext.cacheDir, "junk.mp3").apply { writeBytes(ByteArray(5000) { it.toByte() }) }
        MediaAudioDecoder.decode({ it.setDataSource(junk.absolutePath) })
    }

    // --- helpers ---

    private fun rms(x: FloatArray): Double = sqrt(x.fold(0.0) { s, v -> s + v * v } / maxOf(1, x.size))

    /** Highest normalised correlation between [a] and [b] shifted by up to [maxLag] samples (codec delay). */
    private fun bestCorrelation(a: FloatArray, b: FloatArray, maxLag: Int): Double {
        var best = -1.0
        for (lag in -maxLag..maxLag step 4) {
            var dot = 0.0; var na = 0.0; var nb = 0.0
            var i = maxOf(0, -lag)
            while (i < a.size && i + lag < b.size) {
                val x = a[i].toDouble(); val y = b[i + lag].toDouble()
                dot += x * y; na += x * x; nb += y * y
                i += 2
            }
            if (na > 0 && nb > 0) best = maxOf(best, dot / sqrt(na * nb))
        }
        // Refine around the best coarse lag is not needed for these thresholds.
        return best
    }

    /** Encodes 16 kHz mono samples to Opus in an OGG file with the phone's own encoder. */
    private fun encodeOggOpus(samples: FloatArray, out: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 16_000, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        var track = -1
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcm.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        pcm.flip()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var frames = 0L
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val n = minOf(buf.remaining(), pcm.remaining(), 640 * 2)
                    val time = frames * 1_000_000 / 16_000
                    if (n <= 0) {
                        codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val slice = pcm.slice().limit(n) as ByteBuffer
                        buf.put(slice)
                        pcm.position(pcm.position() + n)
                        codec.queueInputBuffer(i, 0, n, time, 0)
                        frames += n / 2
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (o >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                    muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop(); codec.release()
        muxer.stop(); muxer.release()
    }
}
