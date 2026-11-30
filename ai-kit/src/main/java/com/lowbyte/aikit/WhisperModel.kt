package com.lowbyte.aikit

import android.app.ActivityManager
import android.content.Context

/**
 * Whisper model sizes. All are multilingual (they support Urdu, Arabic, Hindi and more).
 * The quantized files are smaller and faster with only a small loss in accuracy.
 *
 * Files come from https://huggingface.co/ggerganov/whisper.cpp
 */
public enum class WhisperModel(
    public val fileName: String,
    public val approxSizeMb: Int,
) {
    TINY("ggml-tiny-q5_1.bin", 31),
    BASE("ggml-base-q5_1.bin", 57),
    SMALL("ggml-small-q5_1.bin", 181);

    public companion object {
        /** Tiny under 4 GB RAM, base for 4 to 6 GB, small above 6 GB. */
        public fun recommendedFor(context: Context): WhisperModel {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val gb = info.totalMem / (1024.0 * 1024 * 1024)
            return when {
                gb < 3.5 -> TINY
                gb < 6.5 -> BASE
                else -> SMALL
            }
        }
    }
}
