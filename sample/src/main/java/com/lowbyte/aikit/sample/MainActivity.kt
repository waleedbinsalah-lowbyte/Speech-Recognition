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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lowbyte.aikit.AiKit
import com.lowbyte.aikit.AiKitConfig
import com.lowbyte.aikit.AudioInput
import com.lowbyte.aikit.Language
import com.lowbyte.aikit.TranscribeOptions
import com.lowbyte.aikit.TranscriptionState
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Test screen for the AI module:
 * 1. Import a Whisper model file (.bin) from the phone.
 * 2. Pick a WAV file.
 * 3. Transcribe and see each word with its timing.
 */
class MainActivity : ComponentActivity() {

    private val aiKit by lazy {
        AiKit.create(this, AiKitConfig(model = WhisperModel.BASE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { SampleScreen(aiKit) }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) aiKit.close()
        super.onDestroy()
    }
}

private val languages = listOf(
    "Auto" to Language.AUTO,
    "English" to Language.ENGLISH,
    "Urdu" to Language.URDU,
    "Arabic" to Language.ARABIC,
    "Hindi" to Language.HINDI,
)

@Composable
private fun SampleScreen(aiKit: AiKit) {
    val scope = rememberCoroutineScope()
    val model = aiKit.config.model

    var modelReady by remember { mutableStateOf(aiKit.models.isInstalled(model)) }
    var wavUri by remember { mutableStateOf<Uri?>(null) }
    var language by remember { mutableStateOf(Language.AUTO) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Float?>(null) }
    var output by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf(false) }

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
    val pickWav = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        wavUri = uri
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("AiKit ${AiKit.VERSION} sample", style = MaterialTheme.typography.titleLarge)
        Text(
            if (modelReady) "Model: ${model.fileName} installed" else "Model: ${model.fileName} missing",
            style = MaterialTheme.typography.bodyMedium,
        )

        OutlinedButton(onClick = { pickModel.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text("1. Import ${model.fileName}")
        }
        OutlinedButton(onClick = { pickWav.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (wavUri == null) "2. Pick a WAV file" else "2. WAV picked (tap to change)")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            languages.forEach { (label, lang) ->
                FilterChip(selected = language == lang, onClick = { language = lang }, label = { Text(label) })
            }
        }

        Button(
            enabled = modelReady && wavUri != null,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (running) {
                    job?.cancel()
                    return@Button
                }
                output = ""
                val started = System.currentTimeMillis()
                running = true
                job = scope.launch {
                    try {
                        aiKit.transcriber
                            .transcribe(AudioInput.WavUri(wavUri!!), TranscribeOptions(language = language))
                            .collect { state ->
                                when (state) {
                                    is TranscriptionState.Progress -> {
                                        status = "${state.stage}  ${state.percent}%"
                                        progress = state.percent / 100f
                                    }
                                    is TranscriptionState.Completed -> {
                                        val t = state.transcript
                                        val secs = (System.currentTimeMillis() - started) / 1000.0
                                        status = "Done in %.1f s for %.1f s of audio (language: %s)"
                                            .format(secs, t.durationMs / 1000.0, t.language.code)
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
        if (output.isNotEmpty()) {
            Text(output, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Text("Native: ${remember { AiKit.systemInfo() }}", style = MaterialTheme.typography.labelSmall)
    }
}
