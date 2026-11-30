package com.lowbyte.aikit.internal

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowbyte.aikit.Language
import com.lowbyte.aikit.TranscribeOptions
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Measures word timing against known word positions: audio/timing.wav is 14 words spoken one by
 * one with measured gaps, and timing.json holds where each word really starts and ends.
 *
 * Needs the base model at files/aikit/models in the test app (copy it with adb run-as);
 * skipped otherwise. Results are logged with tag AiKitTiming.
 */
@RunWith(AndroidJUnit4::class)
class WordTimingAccuracyTest {

    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext

    private data class Truth(val word: String, val startMs: Long, val endMs: Long)

    private fun normal(s: String) = s.lowercase().filter { it.isLetter() }

    @Test
    fun wordTimesMatchTheAudio() = runBlocking {
        val model = WhisperModel.BASE
        val file = File(targetContext.filesDir, "aikit/models/${model.fileName}")
        assumeTrue("model not copied to the test app", file.isFile)

        val samples = testContext.assets.open("audio/timing.wav").use { WavReader.read(it) }
        val json = JSONArray(testContext.assets.open("audio/timing.json").bufferedReader().readText())
        val truth = (0 until json.length()).map { json.getJSONObject(it) }
            .map { Truth(it.getString("word"), it.getLong("startMs"), it.getLong("endMs")) }

        val results = mutableMapOf<String, Pair<Double, Double>>()
        for (dtw in listOf(false, true)) {
            val engine = WhisperEngine()
            engine.load(file, model, dtwTiming = dtw)
            for (snap in listOf(false, true)) {
                val t0 = System.nanoTime()
                val words = engine.transcribe(samples, TranscribeOptions(Language.ENGLISH), 4, snapToAudio = snap).words
                val ms = (System.nanoTime() - t0) / 1_000_000
                // Pair recognised words with the truth by text, in order.
                var j = 0
                val startErr = ArrayList<Long>()
                val endErr = ArrayList<Long>()
                for (w in words) {
                    while (j < truth.size && normal(truth[j].word) != normal(w.text)) j++
                    if (j == truth.size) break
                    startErr += abs(w.startMs - truth[j].startMs)
                    endErr += abs(w.endMs - truth[j].endMs)
                    j++
                }
                val name = "dtw=$dtw snap=$snap"
                val s = startErr.average()
                val e = endErr.average()
                results[name] = s to e
                Log.i("AiKitTiming", "$name: matched ${startErr.size}/${truth.size} words, mean start error ${s.toInt()} ms, " +
                    "mean end error ${e.toInt()} ms, max start error ${startErr.maxOrNull()} ms, time $ms ms, " +
                    "words=${words.joinToString(" ") { "${it.text}@${it.startMs}-${it.endMs}" }}")
                assertTrue("$name matched words", startErr.size >= truth.size - 2)
            }
            engine.release()
        }
        // The SDK uses snapping without DTW: DTW was later and slower on this model (see the log).
        val default = results.getValue("dtw=false snap=true")
        val plain = results.getValue("dtw=false snap=false")
        assertTrue("snapped timing within 50 ms on average: $default", default.first < 50 && default.second < 50)
        assertTrue("snapping helps: $default vs $plain", default.first < plain.first)
    }
}
