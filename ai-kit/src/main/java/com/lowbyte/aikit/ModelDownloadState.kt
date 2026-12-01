package com.lowbyte.aikit

import java.io.File

/** Emitted by [ModelManager.download] and [ModelManager.ensureInstalled]. */
public sealed interface ModelDownloadState {

    /**
     * Bytes are arriving. [totalBytes] is -1 when the server does not say the size.
     * A resumed download starts at the bytes already on the phone, not at 0.
     */
    public data class Downloading(val bytesDownloaded: Long, val totalBytes: Long) : ModelDownloadState {
        /** 0 to 100, or -1 when the size is unknown. */
        val percent: Int
            get() = if (totalBytes > 0) ((bytesDownloaded * 100) / totalBytes).toInt().coerceIn(0, 100) else -1

        /** 0f to 1f for a progress bar, or null when the size is unknown. */
        val fraction: Float?
            get() = if (totalBytes > 0) (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else null
    }

    /**
     * A background download is waiting to start: for a network connection (or Wi-Fi, if asked),
     * or for WorkManager to try again after an error.
     */
    public data class Queued(val attempt: Int) : ModelDownloadState

    /** The connection failed. The SDK waits [delayMs] and then continues from where it stopped. */
    public data class Retrying(val attempt: Int, val maxAttempts: Int, val delayMs: Long, val cause: Throwable) :
        ModelDownloadState

    /**
     * Paused until the user agrees, for example to download a large file over mobile data.
     * Only used by delivery through Google Play (`PlayModelDelivery.showConfirmation`).
     */
    public data object WaitingForConfirmation : ModelDownloadState

    /** All bytes are on the phone and the checksum is being checked. */
    public data object Verifying : ModelDownloadState

    /** The model is installed at [file]. This is always the last value. */
    public data class Installed(val file: File) : ModelDownloadState
}
