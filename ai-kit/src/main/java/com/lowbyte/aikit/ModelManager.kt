package com.lowbyte.aikit

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import com.lowbyte.aikit.internal.ModelDownloadWorker
import com.lowbyte.aikit.internal.ModelDownloader
import com.lowbyte.aikit.internal.ModelHeader
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformWhile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Keeps speech models on the phone, in the app's private files folder (`files/aikit/models`).
 *
 * Models are downloaded on first use with [ensureInstalled] (or [download]), from
 * [AiKitConfig.modelBaseUrl]. A model file can also be imported by hand with [importModel].
 */
public class ModelManager internal constructor(
    context: Context,
    private val config: AiKitConfig,
) {
    private val appContext = context.applicationContext
    private val dir: File = File(appContext.filesDir, "aikit/models")
    private val downloader = ModelDownloader(maxAttempts = config.downloadAttempts.coerceAtLeast(1))
    private val locks = WhisperModel.entries.associateWith { Mutex() }
    private val speechLock = Mutex()

    /** Where [model] is stored. The file may not exist yet. */
    public fun fileFor(model: WhisperModel): File = File(dir, model.fileName)

    public fun isInstalled(model: WhisperModel): Boolean = fileFor(model).let { it.isFile && it.length() > 0 }

    public fun installedModels(): List<WhisperModel> = WhisperModel.entries.filter { isInstalled(it) }

    /** The URL [download] uses for [model] by default: [AiKitConfig.modelBaseUrl] + file name. */
    public fun urlFor(model: WhisperModel): String {
        val base = config.modelBaseUrl.ifBlank { AiKitConfig.DEFAULT_MODEL_BASE_URL }
        return base.trimEnd('/') + "/" + model.fileName
    }

    /** Bytes of [model] already downloaded by an earlier, unfinished download. 0 if none. */
    public fun partialBytes(model: WhisperModel): Long =
        ModelDownloader.partFileFor(fileFor(model)).let { if (it.isFile) it.length() else 0L }

    /**
     * Returns at once with [ModelDownloadState.Installed] if [model] is on the phone,
     * otherwise downloads it. Call this before transcribing, the first time AI is used.
     */
    public fun ensureInstalled(model: WhisperModel = config.model): Flow<ModelDownloadState> = flow {
        if (isInstalled(model)) emit(ModelDownloadState.Installed(fileFor(model))) else emitAll(download(model))
    }

    /**
     * Downloads [model] and installs it. Collect the flow to run it; cancel the collecting
     * coroutine to pause. Bytes already downloaded are kept, and the next call continues from there.
     *
     * Network errors are retried ([AiKitConfig.downloadAttempts]). The file is checked against
     * [sha256] before it is installed. Pass `sha256 = null` only for a file of your own that
     * differs from the published one.
     *
     * Throws [AiKitException.DownloadFailed], [AiKitException.ChecksumMismatch] or
     * [AiKitException.NotEnoughStorage]. Two downloads of the same model never run at once:
     * the second waits for the first and then finds the model installed.
     */
    public fun download(
        model: WhisperModel = config.model,
        url: String = urlFor(model),
        sha256: String? = model.sha256,
    ): Flow<ModelDownloadState> = flow {
        locks.getValue(model).withLock {
            if (isInstalled(model)) {
                emit(ModelDownloadState.Installed(fileFor(model)))
                return@withLock
            }
            dir.mkdirs()
            val stillNeeded = model.sizeBytes - partialBytes(model) + SPACE_MARGIN_BYTES
            if (dir.usableSpace < stillNeeded) {
                throw AiKitException.NotEnoughStorage(
                    "Need about ${stillNeeded / (1024 * 1024)} MB free to download ${model.fileName}",
                )
            }
            // The size is only known for the published file, so skip that check when the checksum is off.
            val size = if (sha256 == model.sha256) model.sizeBytes else null
            emitAll(downloader.download(model, url, fileFor(model), sha256, size))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Downloads [model] in the background with WorkManager. Unlike [download], it keeps going
     * when the user leaves the app or the app process ends, shows a progress notification, waits
     * for a network connection (Wi-Fi only with [wifiOnly]) and retries later after errors,
     * continuing from the bytes already saved.
     *
     * The flow reports progress until the model is installed, then ends with
     * [ModelDownloadState.Installed]. Cancelling the flow only stops watching: the download goes
     * on (use [cancelBackgroundDownload] to stop it). Calling this again while a download runs
     * attaches to it instead of starting a second one.
     *
     * Throws [AiKitException.DownloadFailed] if the download gives up or is cancelled.
     *
     * @param showNotification show the progress notification (needs POST_NOTIFICATIONS on
     *   Android 13+ to be visible). Without it, Android may pause long downloads in the background.
     */
    public fun downloadInBackground(
        model: WhisperModel = config.model,
        url: String = urlFor(model),
        sha256: String? = model.sha256,
        wifiOnly: Boolean = false,
        showNotification: Boolean = true,
    ): Flow<ModelDownloadState> = flow {
        if (isInstalled(model)) {
            emit(ModelDownloadState.Installed(fileFor(model)))
            return@flow
        }
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(ModelDownloadWorker.input(model, url, sha256, showNotification))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // Wait until the work is stored, so watching below sees it and not an older, finished run.
        workManager().enqueueUniqueWork(ModelDownloadWorker.uniqueName(model), ExistingWorkPolicy.KEEP, request).await()
        emitAll(watchWork(model, attachOnly = false))
    }

    /**
     * Watches a background download of [model] started earlier, for example before the app was
     * closed. If none is queued or running, ends at once (with [ModelDownloadState.Installed] if
     * the model is on the phone). See [downloadInBackground].
     */
    public fun backgroundDownload(model: WhisperModel = config.model): Flow<ModelDownloadState> =
        watchWork(model, attachOnly = true)

    /** [attachOnly]: a download that had already finished before watching started is not reported. */
    private fun watchWork(model: WhisperModel, attachOnly: Boolean): Flow<ModelDownloadState> {
        var first = true
        return workManager().getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.uniqueName(model))
            .map { infos -> infos.lastOrNull() }
            .transformWhile { info ->
                val wasFirst = first
                first = false
                if (info == null || (attachOnly && wasFirst && info.state.isFinished)) {
                    if (isInstalled(model)) emit(ModelDownloadState.Installed(fileFor(model)))
                    return@transformWhile false
                }
                when (info.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                        emit(ModelDownloadState.Queued(info.runAttemptCount))
                        true
                    }
                    WorkInfo.State.RUNNING -> {
                        val p = info.progress
                        if (p.getBoolean(ModelDownloadWorker.KEY_VERIFYING, false)) {
                            emit(ModelDownloadState.Verifying)
                        } else {
                            val total = p.getLong(ModelDownloadWorker.KEY_TOTAL, model.sizeBytes)
                            emit(ModelDownloadState.Downloading(p.getLong(ModelDownloadWorker.KEY_BYTES, partialBytes(model)), total))
                        }
                        true
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        if (isInstalled(model)) emit(ModelDownloadState.Installed(fileFor(model)))
                        else throw AiKitException.DownloadFailed(model, "${model.fileName} was removed after downloading")
                        false
                    }
                    WorkInfo.State.FAILED -> throw AiKitException.DownloadFailed(
                        model,
                        info.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: "Background download of ${model.fileName} failed",
                    )
                    WorkInfo.State.CANCELLED -> throw AiKitException.DownloadFailed(
                        model, "Background download of ${model.fileName} was cancelled",
                    )
                }
            }
            .distinctUntilChanged()
    }

    /** Stops a background download of [model]. Bytes already saved are kept for next time. */
    public fun cancelBackgroundDownload(model: WhisperModel = config.model) {
        workManager().cancelUniqueWork(ModelDownloadWorker.uniqueName(model))
    }

    private fun workManager() = WorkManager.getInstance(appContext)

    /**
     * Installs [model] from a file that is already on the phone, for example one delivered by
     * Google Play Asset Delivery. The file is copied (the source is left alone) and checked against
     * [sha256] and the size of the published file. Pass `sha256 = null` to check only the header.
     */
    public suspend fun installFromFile(
        model: WhisperModel,
        source: File,
        sha256: String? = model.sha256,
    ): File = withContext(Dispatchers.IO) {
        locks.getValue(model).withLock {
            dir.mkdirs()
            if (dir.usableSpace < source.length() + SPACE_MARGIN_BYTES) {
                throw AiKitException.NotEnoughStorage(
                    "Need about ${(source.length() + SPACE_MARGIN_BYTES) / (1024 * 1024)} MB free to install ${model.fileName}",
                )
            }
            val target = fileFor(model)
            val temp = File(dir, "${model.fileName}.import")
            try {
                source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it, bufferSize = 1 shl 16) } }
                if (sha256 != null) {
                    if (temp.length() != model.sizeBytes && sha256 == model.sha256) {
                        throw AiKitException.ModelLoadFailed(model)
                    }
                    val actual = ModelDownloader.sha256(temp)
                    if (!actual.equals(sha256, ignoreCase = true)) {
                        throw AiKitException.ChecksumMismatch(model, sha256.lowercase(), actual)
                    }
                }
                if (ModelHeader.problem(temp) != null) throw AiKitException.ModelLoadFailed(model)
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) throw IOException("Could not move model into place")
                ModelDownloader.partFileFor(target).delete()
                target
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * Copies a model file (for example picked with the system file picker) into the SDK's folder.
     * Checks that it really is a whisper.cpp model before keeping it.
     */
    public suspend fun importModel(model: WhisperModel, source: Uri): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val needed = (model.approxSizeMb + 50L) * 1024 * 1024
        if (dir.usableSpace < needed) {
            throw AiKitException.NotEnoughStorage("Need about ${model.approxSizeMb + 50} MB free to import ${model.fileName}")
        }
        val target = fileFor(model)
        val temp = File(dir, "${model.fileName}.import")
        try {
            appContext.contentResolver.openInputStream(source).use { input ->
                requireNotNull(input) { "Cannot open $source" }
                temp.outputStream().use { input.copyTo(it, bufferSize = 1 shl 16) }
            }
            if (ModelHeader.problem(temp) != null) {
                temp.delete()
                throw AiKitException.ModelLoadFailed(model)
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IOException("Could not move model into place")
            ModelDownloader.partFileFor(target).delete()
            target
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    // ---------------------------------------------------------------- Voice detector model

    /** Where the voice detector model (Silero VAD) is stored. The file may not exist yet. */
    public fun speechModelFile(): File = File(dir, SPEECH_MODEL_FILE)

    public fun isSpeechModelInstalled(): Boolean = speechModelFile().let { it.isFile && it.length() > 0 }

    /**
     * Returns the voice detector model used by [SpeechDetector] and
     * [TranscribeOptions.skipSilence], downloading it first if needed (under 1 MB, from
     * [AiKitConfig.speechModelUrl]). Throws [AiKitException.SpeechModelUnavailable] when it cannot
     * be downloaded, for example offline.
     */
    public suspend fun ensureSpeechModel(): File = withContext(Dispatchers.IO) {
        speechLock.withLock {
            val target = speechModelFile()
            if (isSpeechModelInstalled()) return@withLock target
            dir.mkdirs()
            val url = config.speechModelUrl.ifBlank { AiKitConfig.DEFAULT_SPEECH_MODEL_URL }
            // The published file is checked by size and SHA-256; a file of your own only by its header.
            val published = url == AiKitConfig.DEFAULT_SPEECH_MODEL_URL
            val temp = File(dir, "$SPEECH_MODEL_FILE.part")
            var lastError: Exception? = null
            repeat(config.downloadAttempts.coerceAtLeast(1)) { attempt ->
                try {
                    fetchSmall(url, temp)
                    when {
                        published && temp.length() != SPEECH_MODEL_SIZE ->
                            throw IOException("Got ${temp.length()} bytes, expected $SPEECH_MODEL_SIZE")
                        published && !ModelDownloader.sha256(temp).equals(SPEECH_MODEL_SHA256, ignoreCase = true) ->
                            throw IOException("Checksum does not match")
                        !ModelDownloader.looksLikeWhisperModel(temp) -> throw IOException("Not a whisper.cpp model file")
                    }
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) throw IOException("Could not move the voice detector model into place")
                    return@withLock target
                } catch (e: kotlinx.coroutines.CancellationException) {
                    temp.delete()
                    throw e
                } catch (e: Exception) {
                    temp.delete()
                    lastError = e
                    if (attempt < config.downloadAttempts - 1) kotlinx.coroutines.delay(1_000L shl attempt)
                }
            }
            throw AiKitException.SpeechModelUnavailable(
                "The voice detector model could not be downloaded: ${lastError?.message}", lastError,
            )
        }
    }

    /** Installs the voice detector model from a file already on the phone (for example bundled in the app). */
    public suspend fun installSpeechModel(source: File): File = withContext(Dispatchers.IO) {
        speechLock.withLock {
            if (!ModelDownloader.looksLikeWhisperModel(source)) {
                throw AiKitException.SpeechModelUnavailable("${source.name} is not a whisper.cpp voice detector model")
            }
            dir.mkdirs()
            val temp = File(dir, "$SPEECH_MODEL_FILE.import")
            try {
                source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                val target = speechModelFile()
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) throw IOException("Could not move the voice detector model into place")
                target
            } finally {
                temp.delete()
            }
        }
    }

    /** One plain GET into [target] (the file is small, so no resume). */
    private fun fetchSmall(url: String, target: File) {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code != java.net.HttpURLConnection.HTTP_OK) throw IOException("HTTP $code from server")
            conn.inputStream.use { input -> target.outputStream().use { input.copyTo(it, bufferSize = 1 shl 16) } }
        } finally {
            conn.disconnect()
        }
    }

    /** Deletes [model] and any unfinished download of it. */
    public fun delete(model: WhisperModel): Boolean {
        ModelDownloader.partFileFor(fileFor(model)).delete()
        return fileFor(model).delete()
    }

    private companion object {
        const val SPACE_MARGIN_BYTES = 50L * 1024 * 1024

        /** Silero VAD v5.1.2 converted for whisper.cpp (https://huggingface.co/ggml-org/whisper-vad). */
        const val SPEECH_MODEL_FILE = "ggml-silero-v5.1.2.bin"
        const val SPEECH_MODEL_SIZE = 885_098L
        const val SPEECH_MODEL_SHA256 = "29940d98d42b91fbd05ce489f3ecf7c72f0a42f027e4875919a28fb4c04ea2cf"
    }
}
