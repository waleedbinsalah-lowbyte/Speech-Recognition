package com.lowbyte.aikit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowbyte.aikit.internal.WavReader
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What happens when things go wrong, on a real phone. Needs the base model copied into the test
 * app (see README); skipped otherwise.
 */
@RunWith(AndroidJUnit4::class)
class ErrorHandlingDeviceTest {

    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var aiKit: AiKit

    @Before
    fun setUp() {
        aiKit = AiKit.create(targetContext, AiKitConfig(model = WhisperModel.BASE))
        assumeTrue("model not copied to the test app", aiKit.models.isInstalled(WhisperModel.BASE))
    }

    @After
    fun tearDown() = aiKit.close()

    private val speech by lazy { testContext.assets.open("audio/speech.wav").use { WavReader.read(it) } }

    private suspend fun completed(input: AudioInput, options: TranscribeOptions = TranscribeOptions(Language.ENGLISH)) =
        (aiKit.transcriber.transcribe(input, options).last() as TranscriptionState.Completed).transcript

    @Test
    fun damagedModelGivesModelLoadFailed(): Unit = runBlocking {
        val tiny = AiKit.create(targetContext, AiKitConfig(model = WhisperModel.TINY))
        val file = tiny.models.fileFor(WhisperModel.TINY)
        file.parentFile!!.mkdirs()
        file.writeBytes("lmgg".toByteArray() + ByteArray(4096) { 7 })
        try {
            tiny.transcriber.transcribe(AudioInput.Pcm16k(speech)).toList()
            fail("expected ModelLoadFailed")
        } catch (e: AiKitException.ModelLoadFailed) {
            assertEquals(WhisperModel.TINY, e.model)
        } finally {
            tiny.close()
            file.delete()
        }
    }

    @Test
    fun notAudioGivesAudioUnreadable(): Unit = runBlocking {
        val junk = File(targetContext.cacheDir, "junk.mp4").apply { writeBytes(ByteArray(10_000) { it.toByte() }) }
        try {
            aiKit.transcriber.transcribe(AudioInput.VideoFile(junk)).toList()
            fail("expected AudioUnreadable")
        } catch (e: AiKitException.AudioUnreadable) {
            // expected
        }
    }

    @Test
    fun silenceGivesEmptyTextNotACrash(): Unit = runBlocking {
        val t = completed(AudioInput.Pcm16k(FloatArray(16_000 * 5)))
        assertEquals(5_000L, t.durationMs)
        assertTrue("little or no text: '${t.text}'", t.words.size <= 3)
    }

    @Test
    fun cancelThenTranscribeAgainWorks(): Unit = runBlocking {
        val long = (0 until 6).flatMap { speech.toList() }.toFloatArray()
        val job = launch {
            aiKit.transcriber.transcribe(AudioInput.Pcm16k(long)).collect { }
        }
        // Cancel while recognising.
        withTimeout(30_000) {
            aiKit.transcriber.transcribe(AudioInput.Pcm16k(speech)).filterIsInstance<TranscriptionState.Progress>().first()
        }
        delay(1_500)
        job.cancel()
        job.join()
        val t = completed(AudioInput.Pcm16k(speech))
        assertTrue(t.text.contains("fox", ignoreCase = true))
    }

    @Test
    fun closedKitCanBeUsedAgainAndTwoRunsAtOnceBothFinish(): Unit = runBlocking {
        aiKit.close()
        val results = listOf(
            async { completed(AudioInput.Pcm16k(speech)) },
            async { completed(AudioInput.Pcm16k(speech)) },
        ).awaitAll()
        results.forEach { assertTrue(it.text.contains("fox", ignoreCase = true)) }
    }
}
