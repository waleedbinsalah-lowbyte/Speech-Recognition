package com.lowbyte.aikit

import android.content.Context
import com.lowbyte.aikit.TranscriptionState.Progress
import com.lowbyte.aikit.TranscriptionState.Stage
import com.lowbyte.aikit.internal.AudioChunker
import com.lowbyte.aikit.internal.MediaAudioDecoder
import com.lowbyte.aikit.internal.WavReader
import com.lowbyte.aikit.internal.WhisperEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Turns speech into text with word timings, on the phone.
 *
 * Audio and videos of any length are decoded and recognised in pieces of up to 30 seconds,
 * cut at quiet moments. Decoding the next piece runs while the current one is recognised,
 * and memory stays at a few pieces whatever the length.
 *
 * Collect the returned flow to start. Cancel the collecting coroutine to stop early.
 */
public class Transcriber internal constructor(
    private val context: Context,
    private val config: AiKitConfig,
    private val models: ModelManager,
    private val engine: WhisperEngine,
) {

    /**
     * Emits [TranscriptionState.Progress] (0..100 for the whole file), a
     * [TranscriptionState.Partial] after each piece with the text so far, and finally
     * [TranscriptionState.Completed].
     */
    public fun transcribe(
        input: AudioInput,
        options: TranscribeOptions = TranscribeOptions(),
    ): Flow<TranscriptionState> = channelFlow {
        val model = config.model
        if (!models.isInstalled(model)) throw AiKitException.ModelMissing(model)

        send(Progress(Stage.LOADING_MODEL, 0))
        withContext(Dispatchers.IO) { engine.load(models.fileFor(model), model) }
        send(Progress(Stage.READING_AUDIO, 0))

        // Decoder -> chunks. Capacity 1 keeps memory to about three chunks.
        val chunks = Channel<AudioChunker.Chunk>(capacity = 1)
        val durationMs = AtomicLong(-1L)
        val decodedMs = AtomicLong(0L)
        val producer = launch(Dispatchers.IO) {
            val job = currentCoroutineContext()
            try {
                val chunker = AudioChunker { chunk ->
                    chunks.trySendBlocking(chunk).getOrThrow()
                }
                readSamples(
                    input,
                    checkCancelled = { job.ensureActive() },
                    onDurationMs = { durationMs.set(it) },
                ) { samples, n ->
                    chunker.push(samples, n)
                    decodedMs.set(chunker.received * 1000 / AudioChunker.RATE)
                }
                chunker.finish()
                chunks.close()
            } catch (e: Throwable) {
                chunks.close(e)
                throw e
            }
        }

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

        val piece = java.util.concurrent.atomic.AtomicInteger(0)
        fun pieceCount(): Int {
            val total = durationMs.get()
            val estimate = if (total > 0) ((total + PIECE_ESTIMATE_MS - 1) / PIECE_ESTIMATE_MS).toInt() else 0
            return maxOf(piece.get(), estimate)
        }
        // Read by the progress poller while the loop below runs on another thread.
        val doneMs = AtomicLong(0L)
        val currentMs = AtomicLong(0L) // length of the piece being recognised, 0 between pieces
        fun overallPercent(): Int {
            val done = doneMs.get()
            val current = currentMs.get()
            val total = durationMs.get().takeIf { it > 0 } ?: maxOf(decodedMs.get(), done + current, 1L)
            val inChunk = current * engine.progress() / 100
            return ((done + inChunk) * 100 / total).toInt().coerceIn(0, 99)
        }
        val poller = launch {
            while (isActive) {
                if (currentMs.get() > 0 || doneMs.get() > 0) {
                    send(Progress(Stage.RECOGNIZING, overallPercent(), piece.get(), pieceCount()))
                } else {
                    val total = durationMs.get()
                    val percent = if (total > 0) (decodedMs.get() * 100 / total).toInt().coerceIn(0, 99) else 0
                    send(Progress(Stage.READING_AUDIO, percent))
                }
                delay(PROGRESS_INTERVAL_MS)
            }
        }

        val segments = ArrayList<Segment>()
        var language = options.language
        var detected: Language? = null
        var check: LanguageCheck? = null
        try {
            for (chunk in chunks) {
                piece.set(chunk.index + 1)
                currentMs.set(chunk.durationMs)
                // Until a piece with speech has fixed the language, listen for it first.
                var pieceCheck: LanguageCheck? = null
                if (detected == null && (options.language == Language.AUTO || options.checkLanguage)) {
                    pieceCheck = checkLanguage(chunk.samples, options)
                    if (options.language == Language.AUTO && pieceCheck != null) language = pieceCheck.detected
                }
                val part = withContext(Dispatchers.Default) {
                    engine.transcribe(chunk.samples, options.copy(language = language), threadCount())
                }
                segments += part.segments.map { it.shiftedBy(chunk.startMs) }
                if (detected == null && part.text.isNotBlank()) {
                    // Keep later pieces in the language found in the first piece with speech.
                    detected = if (language != Language.AUTO) language else part.language
                    language = detected!!
                    check = pieceCheck
                }
                doneMs.addAndGet(chunk.durationMs)
                currentMs.set(0)
                send(
                    TranscriptionState.Partial(
                        transcriptOf(segments, detected ?: part.language, doneMs.get(), check),
                        piece.get(),
                        pieceCount(),
                    ),
                )
            }
        } finally {
            finished = true
            poller.cancel()
            canceller.cancel()
            producer.cancel()
            chunks.cancel() // wakes the decoder if it is waiting to hand over a piece
        }
        producer.join()
        if (doneMs.get() == 0L) throw AiKitException.AudioUnreadable("The audio is empty")

        send(Progress(Stage.RECOGNIZING, 100, piece.get(), piece.get()))
        val finalLanguage = detected ?: if (options.language != Language.AUTO) options.language else Language.AUTO
        send(TranscriptionState.Completed(transcriptOf(segments, finalLanguage, doneMs.get(), check)))
    }.catch { e -> throw asAiKitError(e) }

    /** Every failure reaches the app as an [AiKitException] (cancellation stays as it is). */
    private fun asAiKitError(e: Throwable): Throwable = when (e) {
        is AiKitException, is CancellationException -> e
        is OutOfMemoryError -> AiKitException.EngineFailed("Not enough memory to transcribe. Try a smaller model.", e)
        else -> AiKitException.EngineFailed("Transcription failed: ${e.message ?: e.javaClass.simpleName}", e)
    }

    private fun transcriptOf(segments: List<Segment>, language: Language, durationMs: Long, check: LanguageCheck? = null) =
        Transcript(language = language, durationMs = durationMs, segments = segments.toList(), languageCheck = check)

    /**
     * Listens for the spoken language in [samples]. With [TranscribeOptions.languageCandidates],
     * only those languages are considered (their probabilities are rescaled to add up to 1).
     */
    private suspend fun checkLanguage(samples: FloatArray, options: TranscribeOptions): LanguageCheck? {
        val probs = withContext(Dispatchers.Default) { engine.detectLanguage(samples, threadCount()) }
        if (probs.isEmpty()) return null
        val allowed = options.languageCandidates.filter { it != Language.AUTO }.map { it.code }.toSet()
        var ranked = probs.entries
            .filter { allowed.isEmpty() || it.key in allowed }
            .map { Language.of(it.key) to it.value }
            .sortedByDescending { it.second }
        if (ranked.isEmpty()) return null
        if (allowed.isNotEmpty()) {
            val sum = ranked.sumOf { it.second.toDouble() }.toFloat().takeIf { it > 0f } ?: 1f
            ranked = ranked.map { it.first to it.second / sum }
        }
        return LanguageCheck(
            requested = options.language,
            detected = ranked[0].first,
            probability = ranked[0].second,
            top = ranked.take(5),
        )
    }

    private fun Segment.shiftedBy(ms: Long): Segment = if (ms == 0L) this else copy(
        startMs = startMs + ms,
        endMs = endMs + ms,
        words = words.map { it.copy(startMs = it.startMs + ms, endMs = it.endMs + ms) },
    )

    /** Feeds 16 kHz mono samples of [input] to [sink], piece by piece where the format allows. */
    private fun readSamples(
        input: AudioInput,
        checkCancelled: () -> Unit,
        onDurationMs: (Long) -> Unit,
        sink: (FloatArray, Int) -> Unit,
    ) {
        fun whole(samples: FloatArray) {
            onDurationMs(samples.size * 1000L / AudioChunker.RATE)
            sink(samples, samples.size)
        }
        fun media(file: java.io.File) = MediaAudioDecoder.decodeStreaming(
            { it.setDataSource(file.absolutePath) }, checkCancelled, onDurationMs = onDurationMs, sink = sink,
        )
        fun media(uri: android.net.Uri) = MediaAudioDecoder.decodeStreaming(
            { it.setDataSource(context, uri, null) }, checkCancelled, onDurationMs = onDurationMs, sink = sink,
        )
        when (input) {
            // Small WAV files are read whole (this also covers float and 24-bit WAV that some
            // phones' decoders reject); big ones stream through MediaCodec to keep memory low.
            is AudioInput.AudioFile ->
                if (input.file.length() <= WAV_IN_MEMORY_BYTES && isWav { input.file.inputStream() }) {
                    whole(input.file.inputStream().use { WavReader.read(it) })
                } else media(input.file)
            is AudioInput.AudioUri ->
                if (sizeOf(input.uri) in 0..WAV_IN_MEMORY_BYTES && isWav { openUri(input.uri) }) {
                    whole(openUri(input.uri).use { WavReader.read(it) })
                } else media(input.uri)
            is AudioInput.VideoFile -> media(input.file)
            is AudioInput.VideoUri -> media(input.uri)
            is AudioInput.Pcm16k -> whole(input.samples)
            is AudioInput.WavFile -> whole(input.file.inputStream().use { WavReader.read(it) })
            is AudioInput.WavUri -> whole(openUri(input.uri).use { WavReader.read(it) })
        }
    }

    /** Size of the file behind [uri] in bytes, or -1 if unknown. */
    private fun sizeOf(uri: android.net.Uri): Long = try {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (e: Exception) {
        -1L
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

    private fun threadCount(): Int =
        if (config.threads > 0) config.threads else defaultThreads(Runtime.getRuntime().availableProcessors())


    private companion object {
        const val PROGRESS_INTERVAL_MS = 250L
        /** WAV files up to this size are read whole by WavReader. */
        const val WAV_IN_MEMORY_BYTES = 64L * 1024 * 1024
        /** Pieces are 25 to 30 s; used to estimate how many there will be. */
        const val PIECE_ESTIMATE_MS = 28_000L
    }
}

/**
 * CPU threads for Whisper. Measured on a Samsung A15 (2 fast + 6 slow cores), 27 s of speech
 * with the base model: 4 threads 9.6 s, 6 threads 8.2 s, 8 threads 9.3 s. Leaving two cores free
 * for the phone helps; phones with 4 or fewer cores use all of them.
 */
internal fun defaultThreads(cores: Int): Int = if (cores <= 4) cores.coerceAtLeast(1) else minOf(cores - 2, 6)
