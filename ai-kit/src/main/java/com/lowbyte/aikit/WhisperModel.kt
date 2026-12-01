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
    /** Exact file size in bytes of the published file. */
    public val sizeBytes: Long,
    /** SHA-256 of the published file (lowercase hex). Downloads are checked against it. */
    public val sha256: String,
) {
    TINY("ggml-tiny-q5_1.bin", 31, 32_152_673L, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"),
    BASE("ggml-base-q5_1.bin", 57, 59_707_625L, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    SMALL("ggml-small-q5_1.bin", 181, 190_085_487L, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb");

    public companion object {
        /**
         * The model that suits this phone: tiny under about 4 GB RAM (or on phones Android marks
         * as low-RAM), base up to about 6 GB, small above. Phones report a little less than
         * their advertised RAM, so a "4 GB" phone counts as 4 GB here.
         */
        public fun recommendedFor(context: Context): WhisperModel {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            return recommendedFor(info.totalMem, am.isLowRamDevice)
        }

        /** Same as [recommendedFor] from the RAM size in bytes. */
        public fun recommendedFor(totalRamBytes: Long, lowRamDevice: Boolean = false): WhisperModel {
            val gb = totalRamBytes / (1024.0 * 1024 * 1024)
            return when {
                lowRamDevice || gb < 3.5 -> TINY
                gb < 6.5 -> BASE
                else -> SMALL
            }
        }
    }
}
