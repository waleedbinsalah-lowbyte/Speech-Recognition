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

    @JvmStatic external fun nativeInit(modelPath: String): Long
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

    /** Fills [out] with startMs, endMs, isText (1/0), probability x 1000. */
    @JvmStatic external fun nativeTokenInfo(handle: Long, segment: Int, token: Int, out: LongArray)

    @JvmStatic external fun nativeSystemInfo(): String
}
