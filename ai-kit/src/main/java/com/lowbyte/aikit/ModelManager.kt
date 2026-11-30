package com.lowbyte.aikit

import android.content.Context
import android.net.Uri
import com.lowbyte.aikit.internal.ModelDownloader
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
                if (!ModelDownloader.looksLikeWhisperModel(temp)) throw AiKitException.ModelLoadFailed(model)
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
            if (!ModelDownloader.looksLikeWhisperModel(temp)) {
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

    /** Deletes [model] and any unfinished download of it. */
    public fun delete(model: WhisperModel): Boolean {
        ModelDownloader.partFileFor(fileFor(model)).delete()
        return fileFor(model).delete()
    }

    private companion object {
        const val SPACE_MARGIN_BYTES = 50L * 1024 * 1024
    }
}
