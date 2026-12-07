package de.offscribe.android.recording

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.android.asr.TranscriptionJobState
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.audio.AudioLevel
import de.offscribe.core.recording.RecordingSource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Record with the phone, then transcribe; the list of all recordings (phone now, Plaud later). */
@Composable
fun RecordingsScreen(
    onBack: () -> Unit,
    onOpenModelSetup: () -> Unit,
    viewModel: RecordingsViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recorder by viewModel.recorder.collectAsStateWithLifecycle()
    val job by viewModel.job.collectAsStateWithLifecycle()
    val recording = recorder?.running == true
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        // The model may have been imported on the test screen in the meantime.
        viewModel.checkModel()
        viewModel.refresh()
    }

    // Microphone (required) and, on Android 13+, notifications (optional: the recording runs without them).
    // Without the microphone permission, startRecording() reports the error.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.startRecording()
    }
    val startRecording = {
        val needed = buildList {
            if (!granted(context, Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !granted(context, Manifest.permission.POST_NOTIFICATIONS)) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isEmpty()) viewModel.startRecording() else permissions.launch(needed.toTypedArray())
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Zurück") }
            Spacer(Modifier.weight(1f))
            Text("Aufnahmen", style = MaterialTheme.typography.titleLarge)
        }

        RecorderCard(recorder, onStart = startRecording, onStop = viewModel::stopRecording)

        if (state.modelReady == false) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Aufnehmen geht schon. Zum Transkribieren fehlt noch das Sprachmodell.")
                    OutlinedButton(onClick = onOpenModelSetup) { Text("Modell einrichten") }
                }
            }
        }

        job?.takeIf { it.running && it.recordingId != null }?.let { RunningTranscription(it, viewModel::cancelTranscription) }

        state.error?.let { error ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::dismissError) { Text("OK") }
            }
        }
        recorder?.error?.takeIf { !recording }?.let { Text("Aufnahme: $it", color = MaterialTheme.colorScheme.error) }

        if (state.recordings.isEmpty()) {
            Text(
                "Noch keine Aufnahmen. Aufnahmen bleiben auf diesem Handy; die Aufnahme läuft auch bei gesperrtem Bildschirm weiter.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        for (r in state.recordings) {
            val transcribing = job?.let { it.running && it.recordingId == r.info.id } == true
            RecordingCard(
                recording = r,
                transcribing = transcribing,
                canTranscribe = state.modelReady == true && job?.running != true && !recording,
                onTranscribe = { viewModel.transcribe(r.info.id) },
                onDelete = { deleteId = r.info.id },
                context = context,
            )
        }
        Spacer(Modifier.padding(16.dp))
    }

    deleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("Aufnahme löschen?") },
            text = { Text("Audio und Transkript werden von diesem Handy gelöscht. Das lässt sich nicht rückgängig machen.") },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(id); deleteId = null }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun RecorderCard(recorder: RecorderState?, onStart: () -> Unit, onStop: () -> Unit) {
    val recording = recorder?.running == true
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (recording) {
                Text("● Aufnahme läuft", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                Text(TranscriptFormat.timestamp(recorder!!.seconds), style = MaterialTheme.typography.displaySmall)
                LinearProgressIndicator(
                    progress = { AudioLevel.meterFraction(recorder.levelDb).toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Stoppen") }
            } else {
                Text("Mit dem Handy aufnehmen", style = MaterialTheme.typography.titleMedium)
                Text(
                    "16 kHz mono, direkt im Format der Spracherkennung. Danach wird automatisch transkribiert, " +
                        "wenn das Sprachmodell installiert ist.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Aufnahme starten") }
            }
        }
    }
}

@Composable
private fun RunningTranscription(job: TranscriptionJobState, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${job.fileName}: ${job.stage}", style = MaterialTheme.typography.bodySmall)
            val fraction = job.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (job.partial.isNotEmpty()) {
                Text(TranscriptFormat.withTimestamps(job.partial), style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(onClick = onCancel) { Text("Abbrechen") }
        }
    }
}

@Composable
private fun RecordingCard(
    recording: StoredRecording,
    transcribing: Boolean,
    canTranscribe: Boolean,
    onTranscribe: () -> Unit,
    onDelete: () -> Unit,
    context: Context,
) {
    var expanded by remember(recording.info.id) { mutableStateOf(false) }
    val transcript = recording.transcript
    Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(recording.info.title, style = MaterialTheme.typography.titleMedium)
            val source = when (recording.info.source) {
                RecordingSource.PHONE -> "Handy"
                RecordingSource.PLAUD -> "Plaud"
            }
            val status = when {
                transcribing -> "wird transkribiert"
                transcript != null -> "transkribiert"
                else -> "nicht transkribiert"
            }
            Text(
                "${formatStart(recording.info.startedAtMillis)} · ${TranscriptFormat.timestamp(recording.durationSeconds)} · $source · $status",
                style = MaterialTheme.typography.bodySmall,
            )
            if (expanded && transcript != null) {
                val text = TranscriptFormat.withTimestamps(transcript)
                SelectionContainer { Text(text.ifEmpty { "(kein Text erkannt)" }, style = MaterialTheme.typography.bodyMedium) }
            } else if (transcript != null) {
                Text(
                    TranscriptFormat.plain(transcript).take(160).ifEmpty { "(kein Text erkannt)" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!transcribing) {
                    OutlinedButton(onClick = onTranscribe, enabled = canTranscribe) {
                        Text(if (transcript == null) "Transkribieren" else "Neu transkribieren")
                    }
                }
                if (expanded && transcript != null) {
                    // Stays on the phone: the clipboard is local; the user decides where to paste it.
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText(recording.info.title, TranscriptFormat.withTimestamps(transcript)))
                        Toast.makeText(context, "Text kopiert", Toast.LENGTH_SHORT).show()
                    }) { Text("Text kopieren") }
                }
                Spacer(Modifier.weight(1f))
                if (!transcribing) TextButton(onClick = onDelete) { Text("Löschen") }
            }
        }
    }
}

private val START_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

private fun formatStart(millis: Long): String = START_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
