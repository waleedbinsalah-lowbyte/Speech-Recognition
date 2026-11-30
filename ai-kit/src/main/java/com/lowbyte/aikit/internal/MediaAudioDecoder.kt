package com.lowbyte.aikit.internal

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.lowbyte.aikit.AiKitException
import java.nio.ByteOrder

/**
 * Decodes the first audio track of any media file the phone supports (MP3, AAC/M4A, Vorbis,
 * Opus, FLAC, AMR, WAV, and the audio of MP4/MKV/WebM videos) with MediaExtractor + MediaCodec,
 * into mono 16 kHz float samples for Whisper.
 *
 * Stereo is mixed down and the rate converted while decoding, so only the 16 kHz result is kept.
 */
internal object MediaAudioDecoder {

    private const val TIMEOUT_US = 10_000L

    /**
     * @param setSource points the extractor at the file, for example `setDataSource(context, uri, null)`.
     * @param checkCancelled called often; throws to stop.
     * @param onProgress 0..100 by media time, when the duration is known.
     */
    fun decode(
        setSource: (MediaExtractor) -> Unit,
        checkCancelled: () -> Unit = {},
        onProgress: (Int) -> Unit = {},
    ): FloatArray {
        var out = FloatArray(1 shl 16)
        var size = 0
        decodeStreaming(setSource, checkCancelled, onProgress) { samples, n ->
            if (size + n > out.size) out = out.copyOf(maxOf(out.size * 2, size + n))
            samples.copyInto(out, size, 0, n)
            size += n
        }
        return out.copyOf(size)
    }

    /**
     * Like [decode], but hands the 16 kHz mono samples to [sink] piece by piece while decoding,
     * so long recordings and videos never sit in memory at full length. The array passed to
     * [sink] is reused: copy what you keep.
     *
     * @param onDurationMs called once with the media duration, or -1 when the file does not say.
     */
    fun decodeStreaming(
        setSource: (MediaExtractor) -> Unit,
        checkCancelled: () -> Unit = {},
        onProgress: (Int) -> Unit = {},
        onDurationMs: (Long) -> Unit = {},
        sink: (FloatArray, Int) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            try {
                setSource(extractor)
            } catch (e: Exception) {
                throw AiKitException.AudioUnreadable("Cannot open the audio file: ${e.message}", e)
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw AiKitException.AudioUnreadable(
                if ((0 until extractor.trackCount).any {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    }
                ) "This video has no sound" else "The file has no audio track",
            )
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
            onDurationMs(if (durationUs > 0) durationUs / 1000 else -1L)

            codec = try {
                MediaCodec.createDecoderByType(mime).also {
                    it.configure(format, null, null, 0)
                    it.start()
                }
            } catch (e: Exception) {
                throw AiKitException.AudioUnreadable("This phone cannot decode $mime audio", e)
            }

            var channels = format.getIntegerOr(MediaFormat.KEY_CHANNEL_COUNT, 1)
            var sampleRate = format.getIntegerOr(MediaFormat.KEY_SAMPLE_RATE, WavReader.TARGET_SAMPLE_RATE)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var resampler: StreamingResampler? = null
            var mono = FloatArray(0)
            var lastPercent = -1

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            try {
                while (!outputDone) {
                    checkCancelled()
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIndex >= 0) {
                            val buffer = codec.getInputBuffer(inIndex)!!
                            val n = extractor.readSampleData(buffer, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val time = extractor.sampleTime
                                codec.queueInputBuffer(inIndex, 0, n, time, 0)
                                extractor.advance()
                                if (durationUs > 0) {
                                    val percent = ((time * 100) / durationUs).toInt().coerceIn(0, 99)
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        onProgress(percent)
                                    }
                                }
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val out = codec.outputFormat
                            channels = out.getIntegerOr(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            val rate = out.getIntegerOr(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            if (rate != sampleRate && resampler != null) {
                                resampler.flushTail()
                                resampler.drain(sink)
                                resampler = null
                            }
                            sampleRate = rate
                            encoding = out.getIntegerOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        }
                        outIndex >= 0 -> {
                            if (info.size > 0) {
                                val buffer = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder())
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                val bytesPerSample = when (encoding) {
                                    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                                    AudioFormat.ENCODING_PCM_8BIT -> 1
                                    else -> 2
                                }
                                val frames = info.size / (bytesPerSample * channels)
                                if (mono.size < frames) mono = FloatArray(frames)
                                for (f in 0 until frames) {
                                    var sum = 0f
                                    repeat(channels) { sum += readSample(buffer, encoding) }
                                    mono[f] = sum / channels
                                }
                                val r = resampler ?: StreamingResampler(sampleRate, WavReader.TARGET_SAMPLE_RATE)
                                    .also { resampler = it }
                                r.push(mono, frames)
                                r.drain(sink)
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } catch (e: AiKitException) {
                throw e
            } catch (e: IllegalStateException) {
                throw AiKitException.AudioUnreadable("Decoding $mime audio failed: ${e.message}", e)
            }
            resampler?.let {
                it.flushTail()
                it.drain(sink)
            }
            onProgress(100)
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            codec?.release()
            extractor.release()
        }
    }

    private fun readSample(buffer: java.nio.ByteBuffer, encoding: Int): Float = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> buffer.getFloat()
        AudioFormat.ENCODING_PCM_32BIT -> buffer.getInt() / 2147483648f
        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xFF) - 128) / 128f
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt()
            ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
        }
        else -> buffer.getShort() / 32768f
    }

    private fun MediaFormat.getIntegerOr(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default
}
