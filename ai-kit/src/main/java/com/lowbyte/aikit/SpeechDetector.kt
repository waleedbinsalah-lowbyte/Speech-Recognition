package com.lowbyte.aikit

import android.content.Context
import com.lowbyte.aikit.internal.AudioReader
import com.lowbyte.aikit.internal.VadEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Hears whether there is speech in audio, in a few seconds and without the Whisper model. Uses
 * whisper.cpp's voice activity detection with the small Silero model, which is downloaded on
 * first use ([ModelManager.ensureSpeechModel]).
 *
 * ```
 * val check = aiKit.speech.check(AudioInput.VideoUri(uri))
 * if (!check.hasSpeech) showNoSpeech()
 * ```
 */
public class SpeechDetector internal constructor(
    context: Context,
    private val models: ModelManager,
    private val engine: VadEngine,
) {
    private val audio = AudioReader(context)

    /**
     * Listens to up to [maxSeconds] of [input], starting [fromMs] into it, and reports the speech
     * heard. Throws [AiKitException.SpeechModelUnavailable] when the voice detector model is
     * missing and cannot be downloaded, and [AiKitException.AudioUnreadable] for audio that
     * cannot be read (also a video without sound).
     *
     * [threshold] is how sure the detector must be that a moment is speech (0..1). Pass
     * [ANY_SPEECH_THRESHOLD] when `hasSpeech = false` decides to skip transcription: the default
     * misses short or noisy speech (for example a 2 s clip) that Whisper still hears.
     */
    public suspend fun check(
        input: AudioInput,
        maxSeconds: Int = 60,
        fromMs: Long = 0,
        threshold: Float = DEFAULT_THRESHOLD,
    ): SpeechCheck {
        prepare()
        val samples = withContext(Dispatchers.IO) { readPart(input, fromMs.coerceAtLeast(0), maxSeconds.coerceAtLeast(1)) }
        val segments = withContext(Dispatchers.Default) { engine.speech(samples, threshold) }
            .map { (it.first + fromMs) until (it.last + 1 + fromMs) }
        val speechMs = segments.sumOf { it.last + 1 - it.first }
        return SpeechCheck(
            hasSpeech = segments.isNotEmpty(),
            speechMs = speechMs,
            checkedMs = samples.size * 1000L / RATE,
            segments = segments,
        )
    }

    /** Gets the voice detector model (downloading it if needed) and loads it. */
    public suspend fun prepare() {
        if (engine.isLoaded) return
        val file = models.ensureSpeechModel()
        withContext(Dispatchers.IO) { engine.load(file) }
    }

    /**
     * For the transcriber: true unless the detector is sure [samples] hold no speech. Uses
     * [ANY_SPEECH_THRESHOLD], so quiet or distant speech is never skipped.
     */
    internal suspend fun mayHaveSpeech(samples: FloatArray): Boolean =
        withContext(Dispatchers.Default) { engine.speech(samples, threshold = ANY_SPEECH_THRESHOLD).isNotEmpty() }

    /** Loads the detector for the transcriber; false when it is not available (then nothing is skipped). */
    internal suspend fun tryPrepare(): Boolean = try {
        prepare()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    internal fun release() = engine.release()

    /** Up to [maxSeconds] of 16 kHz samples from [fromMs] on. Stops decoding once it has them. */
    private suspend fun readPart(input: AudioInput, fromMs: Long, maxSeconds: Int): FloatArray {
        val job = currentCoroutineContext()
        val skip = fromMs * RATE / 1000
        val want = maxSeconds.toLong() * RATE
        val out = FloatArray(want.toInt())
        var seen = 0L // samples read so far, skipped ones included
        var kept = 0
        try {
            audio.read(input, checkCancelled = { job.ensureActive() }, onDurationMs = {}) { samples, n ->
                var from = 0
                if (seen < skip) from = (skip - seen).coerceAtMost(n.toLong()).toInt()
                seen += n
                val take = minOf(n - from, out.size - kept)
                if (take > 0) {
                    System.arraycopy(samples, from, out, kept, take)
                    kept += take
                }
                if (kept >= out.size) throw Enough()
            }
        } catch (_: Enough) {
            // Read as much as needed.
        }
        return if (kept == out.size) out else out.copyOf(kept)
    }

    /** Thrown from the sample sink to stop decoding early. */
    private class Enough : RuntimeException(null, null, false, false)

    public companion object {
        private const val RATE = 16_000

        /** The detector's usual threshold: [check] reports clear speech. */
        public const val DEFAULT_THRESHOLD: Float = 0.5f

        /**
         * Lenient threshold, used where "no speech" skips work: the transcriber's silent pieces, and
         * an app's quick check before transcribing. Quiet, distant or very short speech still counts.
         */
        public const val ANY_SPEECH_THRESHOLD: Float = 0.35f
    }
}
