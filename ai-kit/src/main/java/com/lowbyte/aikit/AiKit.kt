package com.lowbyte.aikit

import android.content.Context
import com.lowbyte.aikit.internal.VadEngine
import com.lowbyte.aikit.internal.WhisperEngine
import java.io.Closeable

/**
 * Entry point of the AI module. Create one instance (for example in your Application class)
 * and keep it for the life of the app.
 *
 * ```
 * val aiKit = AiKit.create(context)
 * aiKit.transcriber.transcribe(AudioInput.WavFile(file), TranscribeOptions(Language.URDU))
 *     .collect { state -> ... }
 * ```
 */
public class AiKit private constructor(
    context: Context,
    public val config: AiKitConfig,
) : Closeable {

    private val appContext = context.applicationContext
    private val engine = WhisperEngine()

    /** Download, import, check and delete speech models. */
    public val models: ModelManager = ModelManager(appContext, config)

    /** Hears in a few seconds whether audio has speech (voice activity detection). */
    public val speech: SpeechDetector = SpeechDetector(appContext, models, VadEngine())

    /** Turns speech into text with word timings. */
    public val transcriber: Transcriber = Transcriber(appContext, config, models, engine, speech)

    /** Frees the loaded models. Call when the app no longer needs AI features. */
    override fun close() {
        engine.release()
        speech.release()
    }

    public companion object {
        /** SDK version. */
        public const val VERSION: String = "0.1.0"

        public fun create(context: Context, config: AiKitConfig = AiKitConfig()): AiKit =
            AiKit(context, config)

        /** CPU features the native library was built with. Useful in bug reports. */
        public fun systemInfo(): String = WhisperEngine.systemInfo()
    }
}
