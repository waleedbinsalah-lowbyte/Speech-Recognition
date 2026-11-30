package com.lowbyte.aikit

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowbyte.aikit.internal.WavReader
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end checks of the public API on a phone: language checks and piece progress.
 * Needs the base model at files/aikit/models in the test app (copy it with adb run-as);
 * skipped otherwise.
 */
@RunWith(AndroidJUnit4::class)
class TranscriberDeviceTest {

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

    private fun wav(name: String) = testContext.assets.open("audio/$name").use { WavReader.read(it) }

    private fun run(samples: FloatArray, options: TranscribeOptions): List<TranscriptionState> = runBlocking {
        aiKit.transcriber.transcribe(AudioInput.Pcm16k(samples), options).toList()
    }

    private fun result(states: List<TranscriptionState>): Transcript =
        (states.last() as TranscriptionState.Completed).transcript.also {
            Log.i("AiKitTest", "${it.language} ${it.languageCheck} :: ${it.text}")
        }

    @Test
    fun wrongLanguageChosenIsReported() {
        val t = result(run(wav("speech.wav"), TranscribeOptions(language = Language.URDU)))
        val check = t.languageCheck!!
        assertEquals(Language.ENGLISH, check.detected)
        assertTrue("mismatch reported: $check", check.mismatch)
    }

    @Test
    fun autoDetectsEnglishConfidently() {
        val t = result(run(wav("speech.wav"), TranscribeOptions()))
        assertEquals(Language.ENGLISH, t.language)
        assertFalse(t.languageCheck!!.uncertain)
        assertTrue(t.text.contains("fox", ignoreCase = true))
    }

    @Test
    fun candidatesTurnHindustaniSpeechIntoUrdu() {
        val options = TranscribeOptions(languageCandidates = setOf(Language.URDU, Language.ENGLISH))
        val t = result(run(wav("hindustani.wav"), options))
        assertEquals(Language.URDU, t.language)
        assertTrue("Urdu script: ${t.text}", t.text.any { it in '؀'..'ۿ' })
    }

    @Test
    fun autoDetectsArabic() {
        val t = result(run(wav("arabic.wav"), TranscribeOptions()))
        assertEquals(Language.ARABIC, t.language)
    }

    @Test
    fun longAudioReportsPieces() {
        val speech = wav("speech.wav")
        val pause = FloatArray(16_000)
        val long = (0 until 13).flatMap { speech.toList() + pause.toList() }.toFloatArray() // 70 s
        val states = run(long, TranscribeOptions(language = Language.ENGLISH))
        val partials = states.filterIsInstance<TranscriptionState.Partial>()
        val pieces = partials.size
        assertTrue("several pieces: $pieces", pieces >= 3)
        assertEquals((1..pieces).toList(), partials.map { it.piece })
        val recognising = states.filterIsInstance<TranscriptionState.Progress>()
            .filter { it.stage == TranscriptionState.Stage.RECOGNIZING }
        assertTrue(recognising.all { it.piece in 1..pieces && it.pieceCount >= it.piece })
        assertEquals(pieces, recognising.last().pieceCount)
        assertEquals(100, recognising.last().percent)
        val text = result(states).text
        assertEquals(13, Regex("fox", RegexOption.IGNORE_CASE).findAll(text).count())
    }
}
