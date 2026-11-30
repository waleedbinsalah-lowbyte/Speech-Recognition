package com.lowbyte.aikit

/** Emitted by [Transcriber.transcribe]. */
public sealed interface TranscriptionState {
    /** Work in progress, [percent] from 0 to 100. */
    public data class Progress(val stage: Stage, val percent: Int) : TranscriptionState

    /** Finished. This is always the last value. */
    public data class Completed(val transcript: Transcript) : TranscriptionState

    public enum class Stage { LOADING_MODEL, READING_AUDIO, RECOGNIZING }
}
