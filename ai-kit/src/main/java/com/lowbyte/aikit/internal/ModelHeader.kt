package com.lowbyte.aikit.internal

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Checks a whisper.cpp model file's header before it is handed to native code. whisper.cpp
 * aborts the whole app (not just the call) on some damaged headers, so a bad file must never
 * reach it.
 */
internal object ModelHeader {

    /** ggml file types whisper.cpp can load (ftype % 1000). Others make ggml abort. */
    private val SUPPORTED_FTYPES = setOf(0, 1, 2, 3, 7, 8, 9, 10, 11, 12, 13, 14)

    /** null if the header looks like a whisper model, otherwise what is wrong. */
    fun problem(file: File): String? {
        if (!file.isFile) return "file is missing"
        val header = ByteArray(48)
        val n = file.inputStream().use { input ->
            var read = 0
            while (read < header.size) {
                val r = input.read(header, read, header.size - read)
                if (r < 0) break
                read += r
            }
            read
        }
        if (n < header.size) return "file is too short"
        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x67676d6c) return "not a whisper.cpp model"
        val h = IntArray(11) { b.getInt(4 + it * 4) }
        val (nVocab, nAudioCtx, nAudioState, nAudioHead, nAudioLayer) = h
        val nTextCtx = h[5]; val nTextState = h[6]; val nTextHead = h[7]; val nTextLayer = h[8]
        val nMels = h[9]; val ftype = h[10]
        return when {
            nVocab !in 50_000..60_000 -> "bad vocabulary size $nVocab"
            nAudioCtx != 1500 || nTextCtx != 448 -> "bad context sizes"
            nMels != 80 && nMels != 128 -> "bad mel count $nMels"
            nAudioState !in 64..4096 || nTextState !in 64..4096 -> "bad layer width"
            nAudioHead !in 1..64 || nTextHead !in 1..64 -> "bad head count"
            nAudioLayer !in 1..64 || nTextLayer !in 1..64 -> "bad layer count"
            ftype < 0 || ftype % 1000 !in SUPPORTED_FTYPES -> "unsupported weight type $ftype"
            file.length() < 1_000_000 -> "file is too short"
            else -> null
        }
    }
}
