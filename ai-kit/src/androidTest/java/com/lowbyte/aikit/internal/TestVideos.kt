package com.lowbyte.aikit.internal

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds small test videos on the phone with its own encoders: a grey H.264 picture track
 * plus (optionally) an AAC sound track made from 16 kHz mono samples.
 */
internal object TestVideos {

    private class Sample(val data: ByteArray, val timeUs: Long, val flags: Int)

    fun make(out: File, audio16k: FloatArray?, seconds: Double, muxerFormat: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) {
        val (videoFormat, videoSamples) = encodeVideo(seconds)
        val audio = audio16k?.let { encodeAac(it) }

        val muxer = MediaMuxer(out.absolutePath, muxerFormat)
        val videoTrack = muxer.addTrack(videoFormat)
        val audioTrack = audio?.let { muxer.addTrack(it.first) } ?: -1
        muxer.start()
        val all = videoSamples.map { videoTrack to it } + (audio?.second?.map { audioTrack to it } ?: emptyList())
        val info = MediaCodec.BufferInfo()
        all.sortedBy { it.second.timeUs }.forEach { (track, s) ->
            info.set(0, s.data.size, s.timeUs, s.flags)
            muxer.writeSampleData(track, ByteBuffer.wrap(s.data), info)
        }
        muxer.stop()
        muxer.release()
    }

    private fun encodeVideo(seconds: Double): Pair<MediaFormat, List<Sample>> {
        val fps = 5
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 240).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 200_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val frames = (seconds * fps).toInt().coerceAtLeast(1)
        var frame = 0
        return runEncoder(MediaFormat.MIMETYPE_VIDEO_AVC, format) { buffer ->
            if (frame >= frames) null
            else {
                val grey = (60 + (frame * 7) % 120).toByte()
                while (buffer.hasRemaining()) buffer.put(grey)
                (frame++ * 1_000_000L / fps)
            }
        }
    }

    private fun encodeAac(samples: FloatArray): Pair<MediaFormat, List<Sample>> {
        val rate = 16_000
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        }
        var pos = 0
        return runEncoder(MediaFormat.MIMETYPE_AUDIO_AAC, format) { buffer ->
            if (pos >= samples.size) null
            else {
                val time = pos * 1_000_000L / rate
                val pcm = buffer.order(ByteOrder.LITTLE_ENDIAN)
                while (pcm.remaining() >= 2 && pos < samples.size && pcm.position() < 2048 * 2) {
                    pcm.putShort((samples[pos++].coerceIn(-1f, 1f) * 32767).toInt().toShort())
                }
                time
            }
        }
    }

    /** [fill] writes one input into the buffer and returns its time in µs, or null at the end. */
    private fun runEncoder(mime: String, format: MediaFormat, fill: (ByteBuffer) -> Long?): Pair<MediaFormat, List<Sample>> {
        val codec = MediaCodec.createEncoderByType(mime)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val out = ArrayList<Sample>()
        var outFormat: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var lastTime = 0L
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    buf.clear()
                    val time = fill(buf)
                    if (time == null) {
                        codec.queueInputBuffer(i, 0, 0, lastTime, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        lastTime = time
                        codec.queueInputBuffer(i, 0, buf.position(), time, 0)
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outFormat = codec.outputFormat
            } else if (o >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                    val b = codec.getOutputBuffer(o)!!
                    b.position(info.offset)
                    b.limit(info.offset + info.size)
                    val bytes = ByteArray(info.size).also { b.get(it) }
                    out += Sample(bytes, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop()
        codec.release()
        return outFormat!! to out
    }
}
