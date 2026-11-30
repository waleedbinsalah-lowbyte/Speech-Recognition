package com.lowbyte.aikit

/** Emitted by [Transcriber.transcribe]. */
public sealed interface TranscriptionState {
    /**
     * Work in progress, [percent] from 0 to 100 for the whole file.
     * While recognising, [piece] (from 1) of about [pieceCount] tells which 30 s piece is running;
     * both are 0 before recognition starts. [pieceCount] is an estimate until the end.
     */
    public data class Progress(
        val stage: Stage,
        val percent: Int,
        val piece: Int = 0,
        val pieceCount: Int = 0,
    ) : TranscriptionState

    /**
     * The text so far, sent after each piece (up to 30 s) of audio is recognised.
     * Long videos can show text while the rest is still running.
     */
    public data class Partial(val transcript: Transcript, val piece: Int = 0, val pieceCount: Int = 0) : TranscriptionState

    /** Finished. This is always the last value. */
    public data class Completed(val transcript: Transcript) : TranscriptionState

    public enum class Stage { LOADING_MODEL, READING_AUDIO, RECOGNIZING }
}
