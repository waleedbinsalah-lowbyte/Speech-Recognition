package com.lowbyte.aikit

import android.net.Uri
import java.io.File

/** Audio to transcribe. Video files are added in week 2. */
public sealed interface AudioInput {
    /** A WAV file (PCM 16-bit or float, any sample rate, mono or stereo). */
    public data class WavFile(val file: File) : AudioInput

    /** A WAV file from a content Uri, such as one picked with the system file picker. */
    public data class WavUri(val uri: Uri) : AudioInput

    /** Raw mono samples at 16 kHz in the range -1..1. */
    public class Pcm16k(public val samples: FloatArray) : AudioInput
}
