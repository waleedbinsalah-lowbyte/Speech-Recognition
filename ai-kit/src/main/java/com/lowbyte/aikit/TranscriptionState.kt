package com.lowbyte.aikit

/** Emitted by [Transcriber.transcribe]. */
public sealed interface TranscriptionState {
    /** Work in progress, [percent] from 0 to 100. */
    public data class Progress(val stage: Stage, val percent: Int) : TranscriptionState

    /**
     * The text so far, sent after each piece (up to 30 s) of audio is recognised.
     * Long videos can show text while the rest is still running.
     */
    public data class Partial(val transcript: Transcript) : TranscriptionState

    /** Finished. This is always the last value. */
    public data class Completed(val transcript: Transcript) : TranscriptionState

    public enum class Stage { LOADING_MODEL, READING_AUDIO, RECOGNIZING }
}
