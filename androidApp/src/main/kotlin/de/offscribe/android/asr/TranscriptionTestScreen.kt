package de.offscribe.android.asr

import de.offscribe.android.ui.NoticeBanner
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.android.security.AppLockGate
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.BundledModels
import de.offscribe.core.asr.TranscriptFormat

@Composable
fun TranscriptionTestScreen(
    startImport: Boolean = false,
    onImportStarted: () -> Unit = {},
    viewModel: TranscriptionTestViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val job by viewModel.job.collectAsStateWithLifecycle()
    val running = job?.running == true
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.transcribe(uri, displayName(context, uri))
    }
    // The progress notification needs this on Android 13+. Without it the transcription still runs, just silently.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        AppLockGate.expectExternalActivity(); picker.launch(arrayOf("audio/*", "application/ogg"))
    }
    val pickAudio = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            AppLockGate.expectExternalActivity(); picker.launch(arrayOf("audio/*", "application/ogg"))
        }
    }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.importModel(uris.map { it to displayName(context, it) })
    }
    // Opened from the download page (offscribe://modell-import): go straight to the file picker, once.
    LaunchedEffect(startImport) {
        if (startImport) {
            onImportStarted()
            AppLockGate.expectExternalActivity(); modelPicker.launch(MODEL_MIME_TYPES)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Transkribiert eine Audiodatei (WAV, MP3, M4A, Ogg Opus, …, beliebig lang) auf diesem Handy, ohne Netz. " +
                "Dient zum Messen von Geschwindigkeit und Speicher. Aufnahmen vom Rekorder kommen später direkt hierher. " +
                "Die Transkription läuft weiter, wenn du die App verlässt oder das Handy sperrst; den Fortschritt zeigt eine Mitteilung.",
            style = MaterialTheme.typography.bodyMedium,
        )

        ModelChoiceCard(
            state = state,
            enabled = !running && state.model !is ModelStatus.Importing,
            onSelect = viewModel::select,
            onDelete = viewModel::delete,
        )
        ModelCard(
            viewModel = viewModel,
            spec = state.selected,
            status = state.model,
            onDownload = { openDownloadPage(context, state.selected) },
            onImport = { AppLockGate.expectExternalActivity(); modelPicker.launch(MODEL_MIME_TYPES) },
        )
        if (state.importedDownloads.isNotEmpty()) {
            DeleteDownloadCard(state.importedDownloads, viewModel::deleteImportedDownloads, viewModel::dismissImportedDownloads)
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sprecher erkennen", modifier = Modifier.weight(1f))
            Switch(checked = state.recognizeSpeakers, onCheckedChange = viewModel::setRecognizeSpeakers, enabled = !running)
        }
        Text(BundledModels.SPEAKER_ATTRIBUTION, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = pickAudio,
                enabled = state.model is ModelStatus.Ready && !running,
            ) { Text("Audiodatei wählen") }
            if (running) {
                OutlinedButton(onClick = viewModel::cancelTranscription) { Text("Abbrechen") }
            }
        }
        job?.let { current ->
            if (current.running) {
                Text("${current.fileName}: ${current.stage}", style = MaterialTheme.typography.bodySmall)
                val fraction = current.fraction
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            current.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (current.partial.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        TranscriptFormat.withTimestamps(current.partial),
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            current.result?.let { ResultCard(it, viewModel.deviceDescription, context) }
        }
        state.error?.let { NoticeBanner(it) }
        Spacer(Modifier.padding(16.dp))
    }
}

// Some file managers report .onnx and .txt with odd types; "*/*" keeps them selectable.
private val MODEL_MIME_TYPES = arrayOf("application/zip", "application/octet-stream", "text/plain", "*/*")

private fun openDownloadPage(context: Context, spec: AsrModelSpec) {
    // The browser downloads the model; this app itself has no INTERNET permission. The anchor jumps to the model.
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AsrModelSpec.DOWNLOAD_PAGE + "#" + spec.id)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "Kein Browser gefunden: ${AsrModelSpec.DOWNLOAD_PAGE}", Toast.LENGTH_LONG).show()
    }
}

/** The models to choose from (E-022): one is used for every transcription, the others can stay installed. */
@Composable
private fun ModelChoiceCard(
    state: TranscriptionTestState,
    enabled: Boolean,
    onSelect: (AsrModelSpec) -> Unit,
    onDelete: (AsrModelSpec) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp).selectableGroup()) {
            Text(
                "Modell für alle Transkriptionen",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            for (spec in AsrModelSpec.ALL) {
                val selected = spec == state.selected
                val installed = spec.id in state.installed
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { onSelect(spec) }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RadioButton(selected = selected, onClick = null, enabled = enabled)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(spec.displayName, style = MaterialTheme.typography.bodyLarge)
                        Text(spec.summary, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "${spec.totalSize / 1_000_000} MB · " + if (installed) "installiert" else "nicht installiert",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (installed && !selected) {
                        TextButton(onClick = { onDelete(spec) }, enabled = enabled) { Text("Löschen") }
                    }
                }
            }
            Text(
                "Neue Transkriptionen nutzen das gewählte Modell. Vorhandene Transkripte bleiben, bis du sie neu transkribierst.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun ModelCard(
    viewModel: TranscriptionTestViewModel,
    spec: AsrModelSpec,
    status: ModelStatus,
    onDownload: () -> Unit,
    onImport: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(spec.displayName, style = MaterialTheme.typography.titleMedium)
            when (status) {
                ModelStatus.Checking -> Text("Prüfe Modelldateien …")
                is ModelStatus.Importing -> {
                    Text("Importiere und prüfe … ${(status.fraction * 100).toInt()} %")
                    LinearProgressIndicator(progress = { status.fraction }, modifier = Modifier.fillMaxWidth())
                }
                is ModelStatus.Ready -> {
                    Text("Bereit, Prüfsummen stimmen." + if (status.copiedByAdb) " (per adb kopiert)" else "")
                    Text(spec.attribution, style = MaterialTheme.typography.bodySmall)
                }
                is ModelStatus.Missing, is ModelStatus.Corrupt -> {
                    if (status is ModelStatus.Corrupt) {
                        Text("Prüfsumme falsch: ${status.files.joinToString()}", color = MaterialTheme.colorScheme.error)
                    } else {
                        Text("Dieses Modell ist noch nicht installiert (${spec.totalSize / 1_000_000} MB).")
                    }
                    Text(
                        "1. Modell im Browser herunterladen. 2. Hier importieren und die ZIP aus „Downloads“ wählen.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) { Text("Modell herunterladen") }
                }
            }
            if (status !is ModelStatus.Checking && status !is ModelStatus.Importing) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onImport) {
                        Text(if (status is ModelStatus.Ready) "Neu importieren" else "Modell importieren")
                    }
                    TextButton(onClick = viewModel::checkModel) { Text("Erneut prüfen") }
                }
            }
        }
    }
}

@Composable
private fun DeleteDownloadCard(downloads: List<ImportedDownload>, onDelete: () -> Unit, onKeep: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Modell importiert. Die heruntergeladene Datei wird nicht mehr gebraucht:")
            Text(downloads.joinToString { it.name }, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onDelete) { Text("Löschen") }
                TextButton(onClick = onKeep) { Text("Behalten") }
            }
        }
    }
}

@Composable
private fun ResultCard(result: TranscriptionResult, device: String, context: Context) {
    val summary = buildString {
        appendLine("Datei: ${result.fileName}")
        appendLine("Modell: ${result.modelName}")
        appendLine("Audio: ${"%.1f".format(result.audioSeconds)} s")
        result.loadMillis?.let { appendLine("Modell laden: $it ms") }
        appendLine("Abschnitte: ${result.segments.size}")
        appendLine("Transkription (inkl. Dekodieren): ${result.decodeMillis} ms (RTF ${"%.3f".format(result.realTimeFactor)})")
        result.speakers?.let { appendLine("Sprecher: ${it.diarization.speakers.size}, Sprechererkennung ${it.diarizeMillis} ms (zusätzlich)") }
        result.peakRssMb?.let { appendLine("Speicher-Spitze (RSS): $it MB") }
        append("Gerät: $device")
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer { Text(result.text.ifEmpty { "(kein Text erkannt)" }, style = MaterialTheme.typography.bodyLarge) }
            result.speakers?.let { speakers ->
                Text("Sprecher (Vorschläge, noch nicht bestätigt)", style = MaterialTheme.typography.titleSmall)
                Text(speakers.description.ifEmpty { "Keine Sprache gefunden" }, style = MaterialTheme.typography.bodySmall)
                speakers.databaseNote?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            result.speakerError?.let {
                Text("Sprechererkennung: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Text(summary, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            // Only the measurements are copied, never the transcript: it may contain personal data.
            OutlinedButton(onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("Offscribe-Messwerte", summary))
                Toast.makeText(context, "Messwerte kopiert", Toast.LENGTH_SHORT).show()
            }) { Text("Messwerte kopieren") }
        }
    }
}

private fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment ?: "Audio"
