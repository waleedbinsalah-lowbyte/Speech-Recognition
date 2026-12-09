package com.lowbyte.aikit.internal

import android.content.Context
import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.AudioInput

/** Turns any [AudioInput] into 16 kHz mono samples. Shared by the transcriber and the speech check. */
internal class AudioReader(private val context: Context) {

    /** Feeds 16 kHz mono samples of [input] to [sink], piece by piece where the format allows. */
    fun read(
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

    private companion object {
        /** WAV files up to this size are read whole by WavReader. */
        const val WAV_IN_MEMORY_BYTES = 64L * 1024 * 1024
    }
}
