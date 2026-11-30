package com.lowbyte.aikit

import android.net.Uri
import java.io.File

/** Audio to transcribe. */
public sealed interface AudioInput {
    /**
     * Any audio file the phone can decode: MP3, M4A/AAC, OGG (Vorbis, Opus), Opus, FLAC, WAV,
     * AMR, 3GP and more. Stereo is mixed to mono and any sample rate is converted.
     * Files with a video track work too: the first audio track is used.
     */
    public data class AudioFile(val file: File) : AudioInput

    /** Like [AudioFile], from a content Uri such as one picked with the system file picker. */
    public data class AudioUri(val uri: Uri) : AudioInput

    /**
     * A video file: MP4, MKV, WebM, 3GP, MOV and others the phone can open. Its first audio
     * track is transcribed. A video without sound fails with [AiKitException.AudioUnreadable].
     */
    public data class VideoFile(val file: File) : AudioInput

    /** Like [VideoFile], from a content Uri such as one picked from the gallery. */
    public data class VideoUri(val uri: Uri) : AudioInput

    /** A WAV file (PCM 16-bit or float, any sample rate, mono or stereo). [AudioFile] also reads WAV. */
    public data class WavFile(val file: File) : AudioInput

    /** A WAV file from a content Uri. [AudioUri] also reads WAV. */
    public data class WavUri(val uri: Uri) : AudioInput

    /** Raw mono samples at 16 kHz in the range -1..1. */
    public class Pcm16k(public val samples: FloatArray) : AudioInput
}
