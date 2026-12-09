import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

// Play Asset Delivery pack that carries the Whisper base model. Play downloads it on demand
// (the first time the app asks for it), so the model does not add to the install size.
//
// The model file is not in git. fetchWhisperModel downloads it into src/main/assets at build time
// and checks its SHA-256. An app that lists this pack makes its preBuild depend on it.
plugins {
    alias(libs.plugins.android.asset.pack)
}

assetPack {
    packName.set("whisper_base")
    dynamicDelivery {
        deliveryType.set("on-demand")
    }
}

abstract class FetchModel : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputFile abstract val target: RegularFileProperty

    @TaskAction
    fun fetch() {
        val out = target.get().asFile
        if (out.isFile && sha(out) == sha256.get()) return
        out.parentFile.mkdirs()
        val part = File(out.parentFile, out.name + ".part")
        logger.lifecycle("Downloading ${url.get()}")
        var conn = URI(url.get()).toURL().openConnection() as HttpURLConnection
        // HttpURLConnection does not follow https redirects across hosts on every JDK, so follow by hand.
        repeat(5) {
            if (conn.responseCode in 300..399) {
                val next = URI(conn.url.toString()).resolve(conn.getHeaderField("Location")).toURL()
                conn.disconnect()
                conn = next.openConnection() as HttpURLConnection
            }
        }
        check(conn.responseCode == 200) { "HTTP ${conn.responseCode} for ${url.get()}" }
        conn.inputStream.use { input -> part.outputStream().use { input.copyTo(it, 1 shl 16) } }
        val actual = sha(part)
        if (actual != sha256.get()) {
            part.delete()
            throw GradleException("Checksum mismatch for ${out.name}: expected ${sha256.get()}, got $actual")
        }
        out.delete()
        check(part.renameTo(out)) { "Could not move ${part.name}" }
    }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}

// Must match WhisperModel.BASE in :ai-kit.
tasks.register<FetchModel>("fetchWhisperModel") {
    url.set("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin")
    sha256.set("422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898")
    target.set(layout.projectDirectory.file("src/main/assets/ggml-base-q5_1.bin"))
}
