package com.lowbyte.aikit.internal

import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.ModelDownloadState
import com.lowbyte.aikit.WhisperModel
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.Collections
import kotlin.random.Random

class ModelDownloaderTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private val body: ByteArray = "lmgg".toByteArray() + Random(42).nextBytes(300_000)
    private val sha: String by lazy { sha256Of(body) }
    private val rangeHeaders: MutableList<String?> = Collections.synchronizedList(mutableListOf())

    /** What the test server does for each request to /model.bin. */
    private var handler: (HttpExchange, attempt: Int) -> Unit = { ex, _ -> serve(ex, honourRange = true) }
    private var requests = 0

    private val model = WhisperModel.BASE
    private val url get() = "http://127.0.0.1:${server.address.port}/model.bin"
    private val downloader = ModelDownloader(maxAttempts = 3, backoffMs = { 0L })

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/model.bin") { ex ->
            rangeHeaders += ex.requestHeaders.getFirst("Range")
            handler(ex, ++requests)
        }
        server.createContext("/redirect") { ex ->
            ex.responseHeaders.add("Location", "/model.bin")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun serve(ex: HttpExchange, honourRange: Boolean, cutAfter: Int? = null) {
        val range = ex.requestHeaders.getFirst("Range")
        val start = if (honourRange && range != null) range.removePrefix("bytes=").removeSuffix("-").toInt() else 0
        if (start > 0) {
            ex.responseHeaders.add("Content-Range", "bytes $start-${body.size - 1}/${body.size}")
            ex.sendResponseHeaders(206, (body.size - start).toLong())
        } else {
            ex.sendResponseHeaders(200, body.size.toLong())
        }
        val end = cutAfter?.let { minOf(body.size, start + it) } ?: body.size
        try {
            ex.responseBody.write(body, start, end - start)
            ex.responseBody.flush()
        } catch (_: Exception) {
        }
        ex.close()
    }

    private fun run(target: java.io.File, sha256: String? = sha, size: Long? = body.size.toLong(), from: String = url) =
        runBlocking { downloader.download(model, from, target, sha256, size).toList() }

    @Test
    fun downloadsWholeFileWithProgress() {
        val target = tmp.root.resolve("m.bin")
        val states = run(target)

        assertArrayEquals(body, target.readBytes())
        assertFalse(ModelDownloader.partFileFor(target).exists())
        assertEquals(ModelDownloadState.Installed(target), states.last())
        assertEquals(ModelDownloadState.Verifying, states[states.size - 2])
        val progress = states.filterIsInstance<ModelDownloadState.Downloading>()
        assertEquals(0L, progress.first().bytesDownloaded)
        assertEquals(body.size.toLong(), progress.last().bytesDownloaded)
        assertEquals(100, progress.last().percent)
        assertTrue("progress only goes up", progress.zipWithNext().all { (a, b) -> b.bytesDownloaded >= a.bytesDownloaded })
        assertTrue("progress is throttled", progress.size <= 102)
        assertNull(rangeHeaders.single())
    }

    @Test
    fun resumesFromPartFile() {
        val target = tmp.root.resolve("m.bin")
        ModelDownloader.partFileFor(target).writeBytes(body.copyOfRange(0, 100_000))

        val states = run(target)

        assertArrayEquals(body, target.readBytes())
        assertEquals("bytes=100000-", rangeHeaders.single())
        assertEquals(100_000L, states.filterIsInstance<ModelDownloadState.Downloading>().first().bytesDownloaded)
    }

    @Test
    fun startsOverWhenServerIgnoresRange() {
        handler = { ex, _ -> serve(ex, honourRange = false) }
        val target = tmp.root.resolve("m.bin")
        ModelDownloader.partFileFor(target).writeBytes(ByteArray(50_000) { 7 })

        run(target)

        assertArrayEquals(body, target.readBytes())
    }

    @Test
    fun retriesAfterDroppedConnectionAndContinues() {
        handler = { ex, attempt -> serve(ex, honourRange = true, cutAfter = if (attempt == 1) 120_000 else null) }
        val target = tmp.root.resolve("m.bin")

        val states = run(target)

        assertArrayEquals(body, target.readBytes())
        assertEquals(2, requests)
        assertTrue(states.any { it is ModelDownloadState.Retrying })
        assertTrue("second request resumes", rangeHeaders[1]!!.startsWith("bytes="))
    }

    @Test
    fun givesUpAfterMaxAttemptsWithoutProgress() {
        handler = { ex, _ -> ex.sendResponseHeaders(503, -1); ex.close() }
        try {
            run(tmp.root.resolve("m.bin"))
            fail("expected DownloadFailed")
        } catch (e: AiKitException.DownloadFailed) {
            assertEquals(3, requests)
        }
    }

    @Test
    fun notFoundFailsAtOnce() {
        handler = { ex, _ -> ex.sendResponseHeaders(404, -1); ex.close() }
        try {
            run(tmp.root.resolve("m.bin"))
            fail("expected DownloadFailed")
        } catch (e: AiKitException.DownloadFailed) {
            assertEquals(404, e.httpCode)
            assertEquals(1, requests)
        }
    }

    @Test
    fun checksumMismatchDeletesFile() {
        val target = tmp.root.resolve("m.bin")
        try {
            run(target, sha256 = "0".repeat(64))
            fail("expected ChecksumMismatch")
        } catch (e: AiKitException.ChecksumMismatch) {
            assertEquals(sha, e.actual)
        }
        assertFalse(target.exists())
        assertFalse(ModelDownloader.partFileFor(target).exists())
    }

    @Test
    fun followsRedirectAndKeepsRange() {
        val target = tmp.root.resolve("m.bin")
        ModelDownloader.partFileFor(target).writeBytes(body.copyOfRange(0, 10))

        run(target, from = "http://127.0.0.1:${server.address.port}/redirect")

        assertArrayEquals(body, target.readBytes())
        assertEquals("bytes=10-", rangeHeaders.single())
    }

    @Test
    fun alreadyCompletePartIsJustVerified() {
        val target = tmp.root.resolve("m.bin")
        ModelDownloader.partFileFor(target).writeBytes(body)

        run(target)

        assertArrayEquals(body, target.readBytes())
        assertEquals(0, requests)
    }

    @Test
    fun parsesContentRange() {
        assertEquals(100L to 1000L, ModelDownloader.parseContentRange("bytes 100-999/1000"))
        assertEquals(0L to -1L, ModelDownloader.parseContentRange("bytes 0-9/*"))
        assertNull(ModelDownloader.parseContentRange("nonsense"))
        assertNull(ModelDownloader.parseContentRange(null))
    }

    @Test
    fun publishedChecksumsLookLikeSha256() {
        WhisperModel.entries.forEach { assertTrue(it.name, Regex("[0-9a-f]{64}").matches(it.sha256)) }
    }

    private fun sha256Of(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
