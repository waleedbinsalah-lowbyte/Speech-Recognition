package com.lowbyte.aikit.internal

import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.ModelDownloadState
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads one file over HTTP(S) into `<target>.part`, then checks it and moves it to [target].
 *
 * - Resumes: if a `.part` file exists, asks the server for the rest with a Range header.
 *   A server that ignores Range sends the whole file and the download starts over.
 * - Retries network errors and 5xx with backoff. The attempt counter resets when bytes arrive.
 * - Checks the size, SHA-256 and the whisper.cpp magic number before installing.
 *
 * No Android classes here, so it runs in plain JVM unit tests.
 */
internal class ModelDownloader(
    private val maxAttempts: Int = 4,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val backoffMs: (attempt: Int) -> Long = { attempt -> (1_000L shl (attempt - 1)).coerceAtMost(30_000L) },
) {

    fun download(
        model: WhisperModel,
        url: String,
        target: File,
        expectedSha256: String?,
        expectedSize: Long?,
    ): Flow<ModelDownloadState> = flow {
        target.parentFile?.mkdirs()
        val part = partFileFor(target)
        var failures = 0
        while (true) {
            val before = part.length()
            try {
                fetch(model, url, part, expectedSize)
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiKitException) {
                throw e
            } catch (e: IOException) {
                if (isDiskFull(e)) {
                    throw AiKitException.NotEnoughStorage("The phone ran out of storage while downloading ${model.fileName}")
                }
                if (part.length() > before) failures = 0
                failures++
                if (failures >= maxAttempts) {
                    throw AiKitException.DownloadFailed(
                        model, "Download of ${model.fileName} failed after $failures attempts: ${e.message}", cause = e,
                    )
                }
                val wait = backoffMs(failures)
                emit(ModelDownloadState.Retrying(failures, maxAttempts, wait, e))
                delay(wait)
            }
        }

        emit(ModelDownloadState.Verifying)
        verify(model, part, expectedSha256, expectedSize)
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("Could not move ${part.name} into place")
        emit(ModelDownloadState.Installed(target))
    }.flowOn(Dispatchers.IO)

    /** One HTTP attempt. Returns when [part] holds the whole file. */
    private suspend fun FlowCollector<ModelDownloadState>.fetch(
        model: WhisperModel,
        url: String,
        part: File,
        expectedSize: Long?,
    ) {
        var offset = if (part.isFile) part.length() else 0L
        if (expectedSize != null && offset > expectedSize) {
            part.delete()
            offset = 0L
        }
        if (expectedSize != null && offset == expectedSize) return // already complete, just verify

        val conn = open(model, url, offset)
        try {
            val code = conn.responseCode
            val append: Boolean
            val total: Long
            when {
                code == HttpURLConnection.HTTP_PARTIAL -> {
                    val range = parseContentRange(conn.getHeaderField("Content-Range"))
                    if (range == null || range.first != offset) {
                        // Server sent a different piece than asked. Start clean on the next attempt.
                        part.delete()
                        throw IOException("Unexpected Content-Range: ${conn.getHeaderField("Content-Range")}")
                    }
                    append = true
                    total = range.second.takeIf { it > 0 } ?: expectedSize ?: -1L
                }
                code == HttpURLConnection.HTTP_OK -> {
                    append = false // server ignored Range (or there was nothing to resume)
                    offset = 0L
                    total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedSize ?: -1L
                }
                code == 416 -> {
                    // Range not satisfiable: the part file is already whole, or it is wrong.
                    if (expectedSize == null && offset > 0) return
                    part.delete()
                    throw IOException("Server rejected resume at byte $offset")
                }
                code in 500..599 || code == 408 || code == 429 -> throw IOException("HTTP $code from server")
                else -> throw AiKitException.DownloadFailed(
                    model, "Server answered HTTP $code for ${model.fileName}", httpCode = code,
                )
            }

            var done = offset
            emit(ModelDownloadState.Downloading(done, total))
            var lastPercent = percentOf(done, total)
            var lastEmitBytes = done
            val buffer = ByteArray(BUFFER_SIZE)
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val percent = percentOf(done, total)
                        if (percent != lastPercent || (total <= 0 && done - lastEmitBytes >= UNKNOWN_SIZE_STEP)) {
                            lastPercent = percent
                            lastEmitBytes = done
                            emit(ModelDownloadState.Downloading(done, total))
                        }
                    }
                }
            }
            if (total > 0 && done < total) throw IOException("Connection closed at $done of $total bytes")
            if (lastEmitBytes != done) emit(ModelDownloadState.Downloading(done, total))
        } finally {
            conn.disconnect()
        }
    }

    /** Opens [url], following redirects by hand so the Range header survives host changes. */
    private fun open(model: WhisperModel, url: String, offset: Long): HttpURLConnection {
        var current = URL(url)
        repeat(MAX_REDIRECTS + 1) {
            val conn = current.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Accept-Encoding", "identity") // byte offsets must match the file
            if (offset > 0) conn.setRequestProperty("Range", "bytes=$offset-")
            val code = conn.responseCode
            if (code in 300..399 && code != 304) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect without Location from $current")
                current = URL(current, location)
                return@repeat
            }
            return conn
        }
        throw AiKitException.DownloadFailed(model, "Too many redirects for ${model.fileName}")
    }

    private fun verify(model: WhisperModel, part: File, expectedSha256: String?, expectedSize: Long?) {
        if (expectedSize != null && part.length() != expectedSize) {
            part.delete()
            throw AiKitException.DownloadFailed(
                model, "Downloaded ${part.length()} bytes but expected $expectedSize for ${model.fileName}",
            )
        }
        if (expectedSha256 != null) {
            val actual = sha256(part)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                part.delete()
                throw AiKitException.ChecksumMismatch(model, expectedSha256.lowercase(), actual)
            }
        }
        if (!looksLikeWhisperModel(part)) {
            part.delete()
            throw AiKitException.ModelLoadFailed(model)
        }
    }

    companion object {
        private const val BUFFER_SIZE = 1 shl 16
        private const val UNKNOWN_SIZE_STEP = 1L shl 20
        private const val MAX_REDIRECTS = 5

        /** "No space left on device" (ENOSPC) is not worth retrying. */
        fun isDiskFull(e: Throwable): Boolean =
            generateSequence(e) { it.cause }.any { t -> t.message?.let { "ENOSPC" in it || "No space left" in it } == true }

        fun partFileFor(target: File): File = File(target.parentFile, "${target.name}.part")

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** whisper.cpp model files start with the magic number 0x67676d6c ("lmgg" on disk). */
        fun looksLikeWhisperModel(file: File): Boolean {
            val head = ByteArray(4)
            file.inputStream().use { if (it.read(head) != 4) return false }
            return head.contentEquals(byteArrayOf('l'.code.toByte(), 'm'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte()))
        }

        /** "bytes 100-199/1000" -> (100, 1000). Total is -1 for "*". */
        fun parseContentRange(header: String?): Pair<Long, Long>? {
            val m = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").find(header ?: return null) ?: return null
            val start = m.groupValues[1].toLong()
            val total = m.groupValues[3].let { if (it == "*") -1L else it.toLong() }
            return start to total
        }

        private fun percentOf(done: Long, total: Long): Int =
            if (total > 0) ((done * 100) / total).toInt() else -1
    }
}
