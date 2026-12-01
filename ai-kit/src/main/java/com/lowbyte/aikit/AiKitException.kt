package com.lowbyte.aikit

/**
 * Errors from the AI module. Cancelling the collecting coroutine is not an error:
 * it ends with a normal CancellationException.
 */
public sealed class AiKitException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The model file is not on the phone. Download or import it with [ModelManager]. */
    public class ModelMissing(public val model: WhisperModel) :
        AiKitException("Model ${model.fileName} is not installed")

    /** The model file exists but could not be loaded (damaged or wrong format). */
    public class ModelLoadFailed(public val model: WhisperModel) :
        AiKitException("Model ${model.fileName} could not be loaded")

    /** The audio could not be read or has an unsupported format. */
    public class AudioUnreadable(message: String, cause: Throwable? = null) : AiKitException(message, cause)

    /** Not enough free storage, for example while importing a model. */
    public class NotEnoughStorage(message: String) : AiKitException(message)

    /**
     * The model could not be downloaded: no network after all retries, or the server refused.
     * Bytes already downloaded are kept, so calling download again continues from there.
     * [httpCode] is set when the server answered with an error status.
     */
    public class DownloadFailed(
        public val model: WhisperModel,
        message: String,
        public val httpCode: Int? = null,
        cause: Throwable? = null,
    ) : AiKitException(message, cause)

    /** The downloaded file does not match the expected SHA-256. It was deleted; download again. */
    public class ChecksumMismatch(
        public val model: WhisperModel,
        public val expected: String,
        public val actual: String,
    ) : AiKitException("Checksum of ${model.fileName} does not match (expected $expected, got $actual)")

    /** The speech engine failed for another reason. */
    public class EngineFailed(message: String, cause: Throwable? = null) : AiKitException(message, cause)
}
