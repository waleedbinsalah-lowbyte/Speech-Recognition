package com.lowbyte.aikit.internal

import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.Language
import com.lowbyte.aikit.Segment
import com.lowbyte.aikit.TranscribeOptions
import com.lowbyte.aikit.Transcript
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Owns the native Whisper context. One transcription runs at a time (whisper.cpp
 * contexts are not thread safe); other calls wait for the mutex.
 */
internal class WhisperEngine {

    private val mutex = Mutex()

    @Volatile private var handle: Long = 0L
    private var loadedFile: File? = null
    private var loadedDtw = false

    /** [dtwTiming] turns on whisper.cpp's DTW word timing (needs the model's alignment heads). */
    suspend fun load(file: File, model: WhisperModel, dtwTiming: Boolean = false) = mutex.withLock {
        if (handle != 0L && loadedFile == file && loadedDtw == dtwTiming) return@withLock
        freeLocked()
        // whisper.cpp can abort the app on a damaged header, so check it first.
        ModelHeader.problem(file)?.let { throw AiKitException.ModelLoadFailed(model) }
        val heads = if (dtwTiming) model.name.lowercase() else ""
        val h = NativeWhisper.nativeInit(file.absolutePath, heads)
        if (h == 0L) throw AiKitException.ModelLoadFailed(model)
        handle = h
        loadedFile = file
        loadedDtw = dtwTiming
    }

    /**
     * Probability of each language (by code) for the first 30 s of [samples]. Empty on failure.
     */
    suspend fun detectLanguage(samples: FloatArray, threads: Int): Map<String, Float> = mutex.withLock {
        val h = handle
        check(h != 0L) { "Model not loaded" }
        val probs = FloatArray(NativeWhisper.nativeLanguageCount())
        val top = NativeWhisper.nativeDetectLanguage(h, samples, threads, probs)
        if (top < 0) return@withLock emptyMap()
        // whisper.cpp language ids follow the order of Language.all.
        Language.all.withIndex().filter { it.index < probs.size }.associate { it.value.code to probs[it.index] }
    }

    /** [snapToAudio]: move word times onto the actual sound ([WordTiming]). */
    suspend fun transcribe(samples: FloatArray, options: TranscribeOptions, threads: Int, snapToAudio: Boolean = true): Transcript =
        mutex.withLock {
            val h = handle
            check(h != 0L) { "Model not loaded" }

            val rc = NativeWhisper.nativeTranscribe(
                h,
                samples,
                options.language.code,
                threads,
                options.translateToEnglish,
                options.hint,
            )
            when (rc) {
                NativeWhisper.RESULT_OK -> Unit
                NativeWhisper.RESULT_CANCELLED -> throw CancellationException("Transcription cancelled")
                else -> throw AiKitException.EngineFailed("Speech recognition failed (code $rc)")
            }
            val raw = readResult(h, samples.size)
            if (snapToAudio) snap(raw, samples) else raw
        }

    fun cancel() {
        val h = handle
        if (h != 0L) NativeWhisper.nativeCancel(h)
    }

    fun progress(): Int {
        val h = handle
        return if (h != 0L) NativeWhisper.nativeProgress(h) else 0
    }

    fun release() {
        cancel()
        runBlocking { mutex.withLock { freeLocked() } }
    }

    private fun freeLocked() {
        if (handle != 0L) NativeWhisper.nativeFree(handle)
        handle = 0L
        loadedFile = null
    }

    private fun snap(t: Transcript, samples: FloatArray): Transcript {
        val fixed = WordTiming.refine(t.words, samples)
        if (fixed.size != t.words.size) return t
        var i = 0
        val segments = t.segments.map { seg ->
            val words = fixed.subList(i, i + seg.words.size).toList()
            i += seg.words.size
            if (words.isEmpty()) seg else seg.copy(startMs = words.first().startMs, endMs = words.last().endMs, words = words)
        }
        return t.copy(segments = segments)
    }

    private fun readResult(h: Long, sampleCount: Int): Transcript {
        val info = LongArray(5)
        val segments = (0 until NativeWhisper.nativeSegmentCount(h)).map { s ->
            val tokens = (0 until NativeWhisper.nativeTokenCount(h, s)).map { t ->
                NativeWhisper.nativeTokenInfo(h, s, t, info)
                RawToken(
                    bytes = NativeWhisper.nativeTokenBytes(h, s, t),
                    startMs = info[0],
                    endMs = info[1],
                    isText = info[2] == 1L,
                    probability = info[3] / 1000f,
                    dtwMs = info[4],
                )
            }
            val words = WordAssembler.assemble(tokens)
            Segment(
                text = words.joinToString(" ") { it.text },
                startMs = NativeWhisper.nativeSegmentStartMs(h, s),
                endMs = NativeWhisper.nativeSegmentEndMs(h, s),
                words = words,
            )
        }
        return Transcript(
            language = Language.of(NativeWhisper.nativeDetectedLanguage(h)),
            durationMs = sampleCount * 1000L / WavReader.TARGET_SAMPLE_RATE,
            segments = segments,
        )
    }

    companion object {
        fun systemInfo(): String = NativeWhisper.nativeSystemInfo()
    }
}
