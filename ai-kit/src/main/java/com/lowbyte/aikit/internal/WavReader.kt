package com.lowbyte.aikit.internal

import com.lowbyte.aikit.AiKitException
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads a WAV file into mono 16 kHz float samples, the format Whisper needs.
 * Supports PCM 16-bit, PCM 24/32-bit and 32-bit float, any channel count and sample rate.
 *
 * Week 2 replaces this for video with a MediaCodec decoder; WAV stays for tests.
 */
internal object WavReader {

    const val TARGET_SAMPLE_RATE = 16_000

    private const val FORMAT_PCM = 1
    private const val FORMAT_FLOAT = 3
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun read(input: InputStream): FloatArray {
        val bytes = input.readBytes()
        return decode(bytes)
    }

    fun decode(bytes: ByteArray): FloatArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun fail(msg: String): Nothing = throw AiKitException.AudioUnreadable(msg)

        if (bytes.size < 12 || tag(buf, 0) != "RIFF" || tag(buf, 8) != "WAVE") fail("Not a WAV file")

        var format = -1
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = tag(buf, pos)
            val size = buf.getInt(pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    format = buf.getShort(body).toInt() and 0xFFFF
                    channels = buf.getShort(body + 2).toInt()
                    sampleRate = buf.getInt(body + 4)
                    bits = buf.getShort(body + 14).toInt()
                    if (format == FORMAT_EXTENSIBLE && size >= 26) {
                        format = buf.getShort(body + 24).toInt() and 0xFFFF
                    }
                }
                "data" -> {
                    dataOffset = body
                    dataSize = minOf(size.toLong() and 0xFFFFFFFFL, (bytes.size - body).toLong()).toInt()
                }
            }
            if (dataOffset >= 0 && format >= 0) break
            pos = body + size + (size and 1)  // chunks are padded to even sizes
        }

        if (format < 0 || dataOffset < 0) fail("WAV file has no audio data")
        if (channels <= 0 || sampleRate <= 0) fail("Invalid WAV header")
        val bytesPerSample = bits / 8
        val supported = (format == FORMAT_PCM && bits in setOf(16, 24, 32)) || (format == FORMAT_FLOAT && bits == 32)
        if (!supported) fail("Unsupported WAV format (format=$format, bits=$bits)")

        val frames = dataSize / (bytesPerSample * channels)
        val mono = FloatArray(frames)
        var p = dataOffset
        for (f in 0 until frames) {
            var sum = 0f
            repeat(channels) {
                sum += readSample(buf, p, format, bits)
                p += bytesPerSample
            }
            mono[f] = sum / channels
        }
        return Resampler.resample(mono, sampleRate, TARGET_SAMPLE_RATE)
    }

    private fun readSample(buf: ByteBuffer, pos: Int, format: Int, bits: Int): Float = when {
        format == FORMAT_FLOAT -> buf.getFloat(pos)
        bits == 16 -> buf.getShort(pos) / 32768f
        bits == 24 -> {
            val v = (buf.get(pos).toInt() and 0xFF) or
                ((buf.get(pos + 1).toInt() and 0xFF) shl 8) or
                (buf.get(pos + 2).toInt() shl 16)
            v / 8388608f
        }
        else -> buf.getInt(pos) / 2147483648f
    }

    private fun tag(buf: ByteBuffer, pos: Int): String =
        String(ByteArray(4) { buf.get(pos + it) }, Charsets.US_ASCII)
}
