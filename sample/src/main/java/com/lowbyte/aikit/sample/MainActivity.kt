package com.lowbyte.aikit.sample

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.unit.dp
import com.lowbyte.aikit.AiKit
import com.lowbyte.aikit.AiKitConfig
import com.lowbyte.aikit.AudioInput
import com.lowbyte.aikit.Language
import com.lowbyte.aikit.ModelDownloadState
import com.lowbyte.aikit.TranscribeOptions
import com.lowbyte.aikit.TranscriptionState
import com.lowbyte.aikit.Transcript
import com.lowbyte.aikit.WhisperModel
import com.lowbyte.aikit.toSrt
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import com.lowbyte.aikit.play.PlayModelDelivery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Test screen for the AI module:
 * 1. Get the Whisper model from Google Play Asset Delivery (over HTTP when not installed from Play),
 *    or import a .bin file from the phone as a fallback.
 *    Transcribe also downloads it first if it is still missing.
 * 2. Pick an audio file (MP3, M4A, OGG, Opus, FLAC, WAV, ...) or a video (MP4, MKV, WebM, 3GP, ...).
 * 3. Transcribe and see each word with its timing.
 */
class MainActivity : ComponentActivity() {

    private val aiKit by lazy {
        AiKit.create(this, AiKitConfig(model = WhisperModel.BASE))
    }
    private val delivery by lazy { PlayModelDelivery(this, aiKit) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { SampleScreen(aiKit, delivery) }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) aiKit.close()
        super.onDestroy()
    }
}


@Composable
private fun SampleScreen(aiKit: AiKit, delivery: PlayModelDelivery) {
    val activity = LocalContext.current as ComponentActivity
    val scope = rememberCoroutineScope()
    val model = aiKit.config.model

    var modelReady by remember { mutableStateOf(aiKit.models.isInstalled(model)) }
    var audioUri by remember { mutableStateOf<Uri?>(null) }
    var language by remember { mutableStateOf(Language.AUTO) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Float?>(null) }
    var output by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Transcript?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadProgress by remember { mutableStateOf<Float?>(null) }

    fun onDownloadState(state: ModelDownloadState) {
                when (state) {
                    is ModelDownloadState.Queued ->
                        status = if (state.attempt == 0) "Download queued, starts when there is a connection..."
                        else "Download will continue shortly (attempt ${state.attempt + 1})"
                    is ModelDownloadState.Downloading -> {
                        downloadProgress = state.fraction ?: 0f
                        status = "Downloading model: %.1f / %.1f MB".format(
                            state.bytesDownloaded / 1e6, state.totalBytes.coerceAtLeast(0) / 1e6,
                        )
                    }
                    is ModelDownloadState.Retrying ->
                        status = "Network problem, retrying in ${state.delayMs / 1000} s (${state.attempt}/${state.maxAttempts})"
                    ModelDownloadState.WaitingForConfirmation -> {
                        status = "Waiting for your OK to download over mobile data"
                        delivery.showConfirmation(activity)
                    }
                    ModelDownloadState.Verifying -> status = "Checking model..."
                    is ModelDownloadState.Installed -> {
                        modelReady = true
                        status = "Model ready: ${model.fileName}"
                    }
                }
    }

    /**
     * Downloads the model if missing, showing progress. Returns true when it is installed.
     * The download runs in the background (WorkManager), so leaving the app does not stop it.
     */
    suspend fun ensureModel(): Boolean {
        if (aiKit.models.isInstalled(model)) return true
        return try {
            delivery.ensureInstalled(model).collect { onDownloadState(it) }
            true
        } catch (e: CancellationException) {
            status = "Download paused. Tap download again to continue."
            throw e
        } catch (e: Exception) {
            status = "Download failed: ${e.message}. Tap download to retry, or import the file."
            false
        } finally {
            downloadProgress = null
        }
    }

    // The background download shows a progress notification; Android 13+ needs permission for it.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // If a background download was started before (even before the app was closed), show it.
    LaunchedEffect(Unit) {
        if (modelReady) return@LaunchedEffect
        downloadJob = coroutineContext[Job]
        try {
            aiKit.models.backgroundDownload(model).collect { onDownloadState(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            status = "Download failed: ${e.message}. Tap download to retry."
        } finally {
            downloadProgress = null
            downloadJob = null
        }
    }

    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Importing model..."
            status = try {
                aiKit.models.importModel(model, uri)
                modelReady = true
                "Model ready: ${model.fileName}"
            } catch (e: Exception) {
                "Import failed: ${e.message}"
            }
        }
    }
    val saveSrt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        val t = result
        if (uri == null || t == null) return@rememberLauncherForActivityResult
        status = try {
            activity.contentResolver.openOutputStream(uri)!!.use { it.write(t.toSrt().toByteArray()) }
            "Subtitles saved"
        } catch (e: Exception) {
            "Could not save subtitles: ${e.message}"
        }
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        audioUri = uri
        result = null
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("AiKit ${AiKit.VERSION} sample", style = MaterialTheme.typography.titleLarge)
        val recommended = remember { WhisperModel.recommendedFor(activity) }
        Text(
            "Recommended for this phone's RAM: ${recommended.name.lowercase()} (${recommended.approxSizeMb} MB)" +
                if (recommended != model) ". This sample ships base." else "",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            if (modelReady) "Model: ${model.fileName} installed" else "Model: ${model.fileName} missing",
            style = MaterialTheme.typography.bodyMedium,
        )

        if (!modelReady) {
            val downloading = downloadJob != null
            Button(
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (downloading) {
                        aiKit.models.cancelBackgroundDownload(model)
                        downloadJob?.cancel()
                        return@Button
                    }
                    askForNotifications()
                    downloadJob = scope.launch {
                        try { ensureModel() } finally { downloadJob = null }
                    }
                },
            ) {
                val resumeMb = aiKit.models.partialBytes(model) / 1e6
                Text(
                    when {
                        downloading -> "Pause download"
                        resumeMb > 0 -> "1. Continue download (%.0f of %d MB)".format(resumeMb, model.approxSizeMb)
                        else -> "1. Download model (${model.approxSizeMb} MB)"
                    },
                )
            }
            downloadProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
            OutlinedButton(
                enabled = !downloading,
                onClick = { pickModel.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Or import ${model.fileName} from the phone")
            }
        }
        OutlinedButton(onClick = { pickAudio.launch(arrayOf("audio/*", "video/*", "application/ogg")) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (audioUri == null) "2. Pick an audio or video file" else "2. File picked (tap to change)")
        }

        LanguagePicker(selected = language, onSelected = { language = it })

        Button(
            enabled = audioUri != null && downloadJob == null,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (running) {
                    job?.cancel()
                    return@Button
                }
                output = ""
                result = null
                val started = System.currentTimeMillis()
                running = true
                job = scope.launch {
                    try {
                        // First use: fetch the model before transcribing.
                        if (!ensureModel()) return@launch
                        aiKit.transcriber
                            .transcribe(inputFor(activity, audioUri!!), TranscribeOptions(language = language))
                            .collect { state ->
                                when (state) {
                                    is TranscriptionState.Progress -> {
                                        status = when (state.stage) {
                                            TranscriptionState.Stage.READING_AUDIO -> "Decoding audio  ${state.percent}%"
                                            TranscriptionState.Stage.RECOGNIZING ->
                                                if (state.piece > 0) "Recognizing piece ${state.piece} of ${state.pieceCount}  ${state.percent}%"
                                                else "Recognizing  ${state.percent}%"
                                            else -> "${state.stage}  ${state.percent}%"
                                        }
                                        progress = state.percent / 100f
                                    }
                                    is TranscriptionState.Partial -> {
                                        val t = state.transcript
                                        output = "So far (%.0f s):\n%s".format(t.durationMs / 1000.0, t.text)
                                    }
                                    is TranscriptionState.Completed -> {
                                        val t = state.transcript
                                        result = t
                                        val secs = (System.currentTimeMillis() - started) / 1000.0
                                        status = "Done in %.1f s for %.1f s of audio (language: %s)"
                                            .format(secs, t.durationMs / 1000.0, t.language.englishName) +
                                            languageNote(t)
                                        output = buildString {
                                            appendLine(t.text)
                                            appendLine()
                                            t.words.forEach { w ->
                                                appendLine("%6d–%6d ms  %s  (%.2f)".format(w.startMs, w.endMs, w.text, w.confidence))
                                            }
                                        }
                                        progress = null
                                    }
                                }
                            }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        status = "Cancelled"
                        progress = null
                        throw e
                    } catch (e: Exception) {
                        status = "Error: ${e.message}"
                        progress = null
                    } finally {
                        running = false
                    }
                }
            },
        ) { Text(if (running) "Cancel" else "3. Transcribe") }

        progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium)
        val finished = result
        if (finished != null && audioUri != null) {
            SubtitledPlayer(audioUri!!, finished)
            OutlinedButton(
                onClick = { saveSrt.launch("subtitles-${finished.language.code}.srt") },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save subtitles (.srt)") }
        }
        if (output.isNotEmpty()) {
            Text(output, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Text("Native: ${remember { AiKit.systemInfo() }}", style = MaterialTheme.typography.labelSmall)
    }
}

/** Button showing the chosen language. Opens a list of all Whisper languages with a search box on top. */
@Composable
private fun LanguagePicker(selected: Language, onSelected: (Language) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Language: ${label(selected)}  ▾")
    }
    if (!open) return

    var query by remember { mutableStateOf("") }
    val options = remember(query) {
        (listOf(Language.AUTO) + Language.allSortedByName).filter { it.matches(query) }
    }
    Dialog(onDismissRequest = { open = false }) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
            Column(Modifier.padding(16.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search ${Language.all.size} languages") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (options.isEmpty()) {
                    Text("No language matches \"$query\"", Modifier.padding(top = 16.dp))
                }
                LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    items(options, key = { it.code }) { lang ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelected(lang); open = false }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                label(lang),
                                fontWeight = if (lang == selected) FontWeight.Bold else FontWeight.Normal,
                            )
                            Text(lang.code, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

/** "Urdu (اردو)", or just "English" when the two names are the same. */
private fun label(lang: Language): String =
    if (lang.nativeName == lang.englishName) lang.englishName else "${lang.englishName} (${lang.nativeName})"

/** Videos and audio go through the same decoder; the type only makes the intent clear. */
private fun inputFor(context: android.content.Context, uri: Uri): AudioInput =
    if (context.contentResolver.getType(uri)?.startsWith("video/") == true) AudioInput.VideoUri(uri)
    else AudioInput.AudioUri(uri)

/**
 * Plays [uri] with Media3 ExoPlayer and shows [transcript] as subtitles, synced to playback.
 * The transcript is handed to the player as an SRT side-loaded subtitle track.
 */
@OptIn(UnstableApi::class)
@Composable
private fun SubtitledPlayer(uri: Uri, transcript: Transcript) {
    val context = LocalContext.current
    val player = remember(uri, transcript) {
        val srt = File(context.cacheDir, "subtitles-${System.nanoTime()}.srt").apply { writeText(transcript.toSrt()) }
        val language = transcript.language.code.takeIf { it != "auto" }
        val subtitles = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(srt))
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLanguage(language)
            .setLabel("AiKit")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        ExoPlayer.Builder(context).build().apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage(language)
                .build()
            setMediaItem(MediaItem.Builder().setUri(uri).setSubtitleConfigurations(listOf(subtitles)).build())
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(
        factory = { PlayerView(it).apply { setShowSubtitleButton(true) } },
        update = { it.player = player },
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
    )
}

/** A warning line when the spoken language does not match the chosen one, or is unclear. */
private fun languageNote(t: Transcript): String {
    val check = t.languageCheck ?: return ""
    return when {
        check.mismatch -> "\n⚠ This sounds like ${check.detected.englishName}, not ${check.requested.englishName}. " +
            "Pick ${check.detected.englishName} or Auto-detect for a better result."
        check.uncertain -> "\n⚠ Not sure which language this is (best guess ${check.detected.englishName}, " +
            "%.0f%%). Choose the language for a better result.".format(check.probability * 100)
        else -> ""
    }
}
