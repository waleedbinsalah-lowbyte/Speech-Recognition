package com.lowbyte.aikit.internal

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lowbyte.aikit.Language
import com.lowbyte.aikit.TranscribeOptions
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Speed of one 27 s piece with different thread counts. Only runs when asked:
 *   adb shell am instrument -w -e benchmark true -e class com.lowbyte.aikit.internal.SpeedBenchmarkTest ...
 * Needs the model copied into the test app. Results are logged with tag AiKitSpeed.
 */
@RunWith(AndroidJUnit4::class)
class SpeedBenchmarkTest {

    private val args = InstrumentationRegistry.getArguments()
    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun threads(): Unit = runBlocking {
        assumeTrue("benchmark not requested", args.getString("benchmark") == "true")
        val model = WhisperModel.valueOf(args.getString("model") ?: "BASE")
        val file = File(targetContext.filesDir, "aikit/models/${model.fileName}")
        assumeTrue("model not copied to the test app", file.isFile)
        val threads = (args.getString("threads") ?: "2,4,6,8").split(',').map { it.trim().toInt() }

        val speech = testContext.assets.open("audio/speech.wav").use { WavReader.read(it) }
        val piece = (0 until 5).flatMap { speech.toList() + FloatArray(16_000).toList() }.toFloatArray()
        val engine = WhisperEngine()
        engine.load(file, model)
        engine.transcribe(speech, TranscribeOptions(Language.ENGLISH), 4) // warm up
        Log.i("AiKitSpeed", "system: ${WhisperEngine.systemInfo()}")
        for (n in threads) {
            val runs = (1..2).map {
                val t0 = System.nanoTime()
                engine.transcribe(piece, TranscribeOptions(Language.ENGLISH), n)
                (System.nanoTime() - t0) / 1_000_000
            }
            Log.i("AiKitSpeed", "model=$model threads=$n audio=${piece.size / 16_000.0}s times=$runs ms")
        }
        engine.release()
    }
}
