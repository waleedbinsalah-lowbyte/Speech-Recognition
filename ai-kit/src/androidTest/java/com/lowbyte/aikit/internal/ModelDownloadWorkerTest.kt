package com.lowbyte.aikit.internal

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.lowbyte.aikit.AiKitConfig
import com.lowbyte.aikit.ModelManager
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the background download worker on a phone against Hugging Face (needs internet). */
@RunWith(AndroidJUnit4::class)
class ModelDownloadWorkerTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val model = WhisperModel.TINY
    private val models = ModelManager(context, AiKitConfig(model = model))

    private fun worker(url: String) = TestListenableWorkerBuilder<ModelDownloadWorker>(context)
        .setInputData(ModelDownloadWorker.input(model, url, model.sha256, notify = false))
        .build()

    @Test
    fun downloadsAndInstallsTheModel(): Unit = runBlocking {
        models.delete(model)
        val result = worker(models.urlFor(model)).doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(models.isInstalled(model))
        assertEquals(model.sizeBytes, models.fileFor(model).length())
        models.delete(model)
    }

    @Test
    fun missingFileFailsWithoutRetrying(): Unit = runBlocking {
        val result = worker("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/no-such-file.bin").doWork()
        assertTrue("got $result", result is ListenableWorker.Result.Failure)
    }
}
