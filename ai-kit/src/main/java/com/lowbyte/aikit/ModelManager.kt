package com.lowbyte.aikit

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Keeps speech models on the phone, in the app's private files folder.
 *
 * Week 1: import a model file the user picked. Week 4 adds downloading from [AiKitConfig.modelBaseUrl].
 */
public class ModelManager internal constructor(
    context: Context,
    private val config: AiKitConfig,
) {
    private val appContext = context.applicationContext
    private val dir: File = File(appContext.filesDir, "aikit/models")

    /** Where [model] is stored. The file may not exist yet. */
    public fun fileFor(model: WhisperModel): File = File(dir, model.fileName)

    public fun isInstalled(model: WhisperModel): Boolean = fileFor(model).let { it.isFile && it.length() > 0 }

    public fun installedModels(): List<WhisperModel> = WhisperModel.entries.filter { isInstalled(it) }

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
        val temp = File(dir, "${model.fileName}.part")
        try {
            appContext.contentResolver.openInputStream(source).use { input ->
                requireNotNull(input) { "Cannot open $source" }
                temp.outputStream().use { input.copyTo(it, bufferSize = 1 shl 16) }
            }
            if (!looksLikeWhisperModel(temp)) {
                temp.delete()
                throw AiKitException.ModelLoadFailed(model)
            }
            if (!temp.renameTo(target)) throw IOException("Could not move model into place")
            target
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    public fun delete(model: WhisperModel): Boolean = fileFor(model).delete()

    private fun looksLikeWhisperModel(file: File): Boolean {
        // whisper.cpp model files start with the magic number 0x67676d6c ("lmgg" on disk).
        val head = ByteArray(4)
        file.inputStream().use { if (it.read(head) != 4) return false }
        return head.contentEquals(byteArrayOf('l'.code.toByte(), 'm'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte()))
    }
}
