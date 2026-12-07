package de.offscribe.android.asr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun TranscriptionTestScreen(onBack: () -> Unit, viewModel: TranscriptionTestViewModel = viewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.transcribe(uri, displayName(context, uri))
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Zurück") }
            Spacer(Modifier.weight(1f))
            Text("Transkription (Test)", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "Transkribiert eine WAV-Datei auf diesem Handy, ohne Netz. Dient zum Messen von Geschwindigkeit " +
                "und Speicher. Aufnahmen vom Rekorder kommen später direkt hierher.",
            style = MaterialTheme.typography.bodyMedium,
        )

        ModelCard(viewModel, state.model)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { picker.launch(arrayOf("audio/wav", "audio/x-wav", "audio/wave", "audio/*")) },
                enabled = state.model == ModelStatus.Ready && state.busy == null,
            ) { Text("WAV-Datei wählen") }
            if (state.busy != null) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(state.busy!!, style = MaterialTheme.typography.bodySmall)
            }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.result?.let { ResultCard(it, viewModel.deviceDescription, context) }
        Spacer(Modifier.padding(16.dp))
    }
}

@Composable
private fun ModelCard(viewModel: TranscriptionTestViewModel, status: ModelStatus) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(viewModel.model.displayName, style = MaterialTheme.typography.titleMedium)
            when (status) {
                ModelStatus.Checking -> Text("Prüfe Modelldateien …")
                ModelStatus.Ready -> Text("Bereit, Prüfsummen stimmen.")
                is ModelStatus.Missing -> {
                    Text("Modell fehlt: ${status.files.joinToString()}", color = MaterialTheme.colorScheme.error)
                    Text("Per USB kopieren (siehe docs/transkription-test.md):", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer {
                        Text(
                            "adb push ${viewModel.model.dirName} ${viewModel.modelDir.parent}/",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                is ModelStatus.Corrupt ->
                    Text("Prüfsumme falsch: ${status.files.joinToString()}", color = MaterialTheme.colorScheme.error)
            }
            if (status != ModelStatus.Checking) {
                OutlinedButton(onClick = viewModel::checkModel) { Text("Erneut prüfen") }
            }
        }
    }
}

@Composable
private fun ResultCard(result: TranscriptionResult, device: String, context: Context) {
    val summary = buildString {
        appendLine("Datei: ${result.fileName}")
        appendLine("Audio: ${"%.1f".format(result.audioSeconds)} s")
        result.loadMillis?.let { appendLine("Modell laden: $it ms") }
        appendLine("Transkription: ${result.decodeMillis} ms (RTF ${"%.3f".format(result.realTimeFactor)})")
        result.peakRssMb?.let { appendLine("Speicher-Spitze (RSS): $it MB") }
        append("Gerät: $device")
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer { Text(result.text.ifEmpty { "(kein Text erkannt)" }, style = MaterialTheme.typography.bodyLarge) }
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
