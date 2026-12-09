package com.lowbyte.aikit.internal

/**
 * JNI bridge to whisper.cpp (see src/main/cpp/aikit_jni.cpp).
 * Function names must match the C++ side exactly, so they are not `internal`
 * (Kotlin would rename internal functions in the compiled code).
 */
internal object NativeWhisper {
    const val RESULT_OK = 0
    const val RESULT_FAILED = -1
    const val RESULT_CANCELLED = -2

    init {
        System.loadLibrary("aikit")
    }

    /** [alignmentHeads]: "tiny", "base", "small" for DTW word timing, or "" for none. */
    @JvmStatic external fun nativeInit(modelPath: String, alignmentHeads: String): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeCancel(handle: Long)
    @JvmStatic external fun nativeProgress(handle: Long): Int

    @JvmStatic external fun nativeTranscribe(
        handle: Long,
        samples: FloatArray,
        language: String,
        threads: Int,
        translate: Boolean,
        initialPrompt: String?,
    ): Int

    @JvmStatic external fun nativeDetectedLanguage(handle: Long): String
    @JvmStatic external fun nativeSegmentCount(handle: Long): Int
    @JvmStatic external fun nativeSegmentStartMs(handle: Long, segment: Int): Long
    @JvmStatic external fun nativeSegmentEndMs(handle: Long, segment: Int): Long
    @JvmStatic external fun nativeTokenCount(handle: Long, segment: Int): Int
    @JvmStatic external fun nativeTokenBytes(handle: Long, segment: Int, token: Int): ByteArray

    /** Fills [out] (size 5) with startMs, endMs, isText (1/0), probability x 1000, DTW ms or -1. */
    @JvmStatic external fun nativeTokenInfo(handle: Long, segment: Int, token: Int, out: LongArray)

    /** Fills [probs] (size [nativeLanguageCount]) by whisper language id; returns the top id or < 0. */
    @JvmStatic external fun nativeDetectLanguage(handle: Long, samples: FloatArray, threads: Int, probs: FloatArray): Int
    @JvmStatic external fun nativeLanguageCount(): Int

    @JvmStatic external fun nativeSystemInfo(): String

    // Silero voice activity detection. Its handle is separate from the Whisper one.
    @JvmStatic external fun nativeVadInit(modelPath: String, threads: Int): Long
    @JvmStatic external fun nativeVadFree(handle: Long)

    /** Speech parts of 16 kHz [samples] as start, end, start, end... in ms, or null on failure. */
    @JvmStatic external fun nativeVadSegments(
        handle: Long,
        samples: FloatArray,
        threshold: Float,
        minSpeechMs: Int,
        minSilenceMs: Int,
        padMs: Int,
    ): LongArray?
}
