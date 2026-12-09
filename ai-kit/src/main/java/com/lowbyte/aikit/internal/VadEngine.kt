package com.lowbyte.aikit.internal

import com.lowbyte.aikit.AiKitException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Owns the native Silero voice detector (whisper.cpp's VAD). Separate from [WhisperEngine], so a
 * speech check never waits for a transcription. One detection runs at a time.
 */
internal class VadEngine {

    private val mutex = Mutex()
    private var handle: Long = 0L
    private var loadedFile: File? = null

    suspend fun load(file: File) = mutex.withLock {
        if (handle != 0L && loadedFile == file) return@withLock
        freeLocked()
        // whisper.cpp can abort the app on a damaged file, so check the header first.
        if (!ModelDownloader.looksLikeWhisperModel(file)) {
            throw AiKitException.SpeechModelUnavailable("The voice detector model is damaged")
        }
        val h = NativeWhisper.nativeVadInit(file.absolutePath, THREADS)
        if (h == 0L) throw AiKitException.SpeechModelUnavailable("The voice detector model could not be loaded")
        handle = h
        loadedFile = file
    }

    val isLoaded: Boolean get() = handle != 0L

    /** Speech parts of 16 kHz [samples], in ms from the first sample. */
    suspend fun speech(samples: FloatArray, threshold: Float = 0.5f): List<LongRange> = mutex.withLock {
        val h = handle
        check(h != 0L) { "Voice detector not loaded" }
        if (samples.isEmpty()) return@withLock emptyList()
        val raw = NativeWhisper.nativeVadSegments(h, samples, threshold, MIN_SPEECH_MS, MIN_SILENCE_MS, PAD_MS)
            ?: throw AiKitException.EngineFailed("Voice detection failed")
        (0 until raw.size / 2).map { raw[it * 2] until raw[it * 2 + 1] }.filter { !it.isEmpty() }
    }

    fun release() {
        runBlocking { mutex.withLock { freeLocked() } }
    }

    private fun freeLocked() {
        if (handle != 0L) NativeWhisper.nativeVadFree(handle)
        handle = 0L
        loadedFile = null
    }

    private companion object {
        /** Silero is tiny: two threads are plenty and leave the rest for decoding. */
        const val THREADS = 2
        const val MIN_SPEECH_MS = 250
        const val MIN_SILENCE_MS = 300
        const val PAD_MS = 100
    }
}
