package com.lowbyte.aikit

import android.content.Context
import com.lowbyte.aikit.TranscriptionState.Progress
import com.lowbyte.aikit.TranscriptionState.Stage
import com.lowbyte.aikit.internal.MediaAudioDecoder
import com.lowbyte.aikit.internal.WavReader
import com.lowbyte.aikit.internal.WhisperEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Turns speech into text with word timings, on the phone.
 *
 * Collect the returned flow to start. Cancel the collecting coroutine to stop early.
 */
public class Transcriber internal constructor(
    private val context: Context,
    private val config: AiKitConfig,
    private val models: ModelManager,
    private val engine: WhisperEngine,
) {

    public fun transcribe(
        input: AudioInput,
        options: TranscribeOptions = TranscribeOptions(),
    ): Flow<TranscriptionState> = channelFlow {
        val model = config.model
        if (!models.isInstalled(model)) throw AiKitException.ModelMissing(model)

        send(Progress(Stage.LOADING_MODEL, 0))
        withContext(Dispatchers.IO) { engine.load(models.fileFor(model), model) }

        send(Progress(Stage.READING_AUDIO, 0))
        val samples = withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            readSamples(input, checkCancelled = { job.ensureActive() }) { percent ->
                trySend(Progress(Stage.READING_AUDIO, percent))
            }
        }
        if (samples.isEmpty()) throw AiKitException.AudioUnreadable("The audio is empty")

        // The native call blocks and cannot see coroutine cancellation, so this child
        // tells the engine to stop as soon as the collector is cancelled.
        var finished = false
        val canceller = launch {
            try {
                awaitCancellation()
            } finally {
                if (!finished) engine.cancel()
            }
        }

        val poller = launch {
            while (isActive) {
                send(Progress(Stage.RECOGNIZING, engine.progress()))
                delay(PROGRESS_INTERVAL_MS)
            }
        }
        val transcript = try {
            withContext(Dispatchers.Default) { engine.transcribe(samples, options, threadCount()) }
        } finally {
            finished = true
            poller.cancel()
            canceller.cancel()
        }
        send(Progress(Stage.RECOGNIZING, 100))
        send(TranscriptionState.Completed(transcript))
    }

    private fun readSamples(input: AudioInput, checkCancelled: () -> Unit, onProgress: (Int) -> Unit): FloatArray = when (input) {
        is AudioInput.AudioFile ->
            if (isWav { input.file.inputStream() }) input.file.inputStream().use { WavReader.read(it) }
            else MediaAudioDecoder.decode({ it.setDataSource(input.file.absolutePath) }, checkCancelled, onProgress)
        is AudioInput.AudioUri ->
            if (isWav { openUri(input.uri) }) openUri(input.uri).use { WavReader.read(it) }
            else MediaAudioDecoder.decode({ it.setDataSource(context, input.uri, null) }, checkCancelled, onProgress)
        is AudioInput.Pcm16k -> input.samples
        is AudioInput.WavFile -> input.file.inputStream().use { WavReader.read(it) }
        is AudioInput.WavUri -> {
            val stream = context.contentResolver.openInputStream(input.uri)
                ?: throw AiKitException.AudioUnreadable("Cannot open ${input.uri}")
            stream.use { WavReader.read(it) }
        }
    }

    private fun openUri(uri: android.net.Uri): java.io.InputStream =
        context.contentResolver.openInputStream(uri) ?: throw AiKitException.AudioUnreadable("Cannot open $uri")

    /**
     * WAV goes through [WavReader], which also reads float and 24-bit WAV that some phones'
     * decoders reject. Everything else goes through MediaCodec.
     */
    private fun isWav(open: () -> java.io.InputStream): Boolean = try {
        open().use { stream ->
            val head = ByteArray(12)
            var n = 0
            while (n < 12) {
                val r = stream.read(head, n, 12 - n)
                if (r < 0) break
                n += r
            }
            n == 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WAVE"
        }
    } catch (e: AiKitException) {
        throw e
    } catch (e: Exception) {
        throw AiKitException.AudioUnreadable("Cannot open the audio file: ${e.message}", e)
    }

    private fun threadCount(): Int {
        if (config.threads > 0) return config.threads
        // Most phones have 4 fast cores; using the slow cores too usually makes Whisper slower.
        return Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 250L
    }
}
