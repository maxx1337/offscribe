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
import de.offscribe.core.search.SearchDocument
import de.offscribe.core.search.SearchFilter
import de.offscribe.core.search.SearchPeriod
import de.offscribe.core.search.SearchResult
import de.offscribe.core.search.TranscriptSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import de.offscribe.core.speakers.SpeakerReview
import de.offscribe.core.speakers.SpeakerRow
import de.offscribe.core.speakers.SpeakerTranscript
import de.offscribe.android.speakers.AssignSpeakerDialog
import de.offscribe.android.speakers.SpeakerSection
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
    var retranscribeId by rememberSaveable { mutableStateOf<String?>(null) }
    var editSpeaker by remember { mutableStateOf<Pair<String, SpeakerRow>?>(null) }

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

    // One recording open: play and read along (back returns to the list).
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var openPiece by rememberSaveable { mutableStateOf<Int?>(null) }
    val open = openId?.let { id -> state.recordings.firstOrNull { it.info.id == id } }
    if (open != null) {
        val usable = state.speakerDb?.takeIf { state.speakerDbNote == null }
        val review = remember(open.speakers, usable) { if (open.speakers != null && usable != null) SpeakerReview(open.speakers, usable) else null }
        val id = open.info.id
        val transcribingThis = job?.let { it.running && it.recordingId == id } == true
        RecordingDetail(
            open, viewModel.audioFile(id), review, onClose = { openId = null; openPiece = null }, recordingNow = recording,
            startAtPiece = openPiece,
            editing = if (transcribingThis) null else TranscriptEditing(
                editPiece = { index, text -> viewModel.editPiece(id, index, text) },
                restoreOriginal = { viewModel.restoreOriginal(id) },
                rename = { title -> viewModel.rename(id, title) },
            ),
        )
        return
    }

    // Search over all transcripts: in memory, off the main thread, shortly after the last keystroke.
    var query by rememberSaveable { mutableStateOf("") }
    var periodName by rememberSaveable { mutableStateOf(SearchPeriod.ALL.name) }
    var personId by rememberSaveable { mutableStateOf<Long?>(null) }
    val period = SearchPeriod.entries.firstOrNull { it.name == periodName } ?: SearchPeriod.ALL
    val people = state.speakerDb?.takeIf { state.speakerDbNote == null }?.speakers.orEmpty()
    val person = personId?.takeIf { id -> people.any { it.id == id } }
    val documents = remember(state.recordings) {
        state.recordings.mapNotNull { r -> r.transcript?.let { SearchDocument.of(r.info, it, r.speakers) } }
    }
    var searchResult by remember { mutableStateOf<SearchResult?>(null) }
    LaunchedEffect(documents, query, period, person) {
        // The last hits stay until the new ones are there (no flashing while the list reloads).
        if (TranscriptSearch.terms(query).isEmpty()) {
            searchResult = null
            return@LaunchedEffect
        }
        delay(200)
        val filter = SearchFilter(personId = person, fromMillis = period.fromMillis(System.currentTimeMillis()))
        searchResult = withContext(Dispatchers.Default) { TranscriptSearch.search(documents, query, filter) }
    }
    val searching = query.isNotBlank()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Zurück") }
            Spacer(Modifier.weight(1f))
            Text("Aufnahmen", style = MaterialTheme.typography.titleLarge)
        }

        // A running recording keeps its stop button while searching.
        if (!searching || recording) RecorderCard(recorder, onStart = startRecording, onStop = viewModel::stopRecording)

        if (state.modelReady == false && !searching) {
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
        state.info?.takeIf { state.error == null }?.let { info ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(info, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::dismissError) { Text("OK") }
            }
        }
        state.speakerDbNote?.let { Text("$it. Unter „Sprecher“ lässt sie sich löschen.", color = MaterialTheme.colorScheme.error) }
        recorder?.error?.takeIf { !recording }?.let { Text("Aufnahme: $it", color = MaterialTheme.colorScheme.error) }
        recorder?.note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

        if (documents.isNotEmpty() || searching) {
            TranscriptSearchBar(
                query = query, onQuery = { query = it },
                period = period, onPeriod = { periodName = it.name },
                personId = person, onPerson = { personId = it },
                people = people,
            )
        }
        if (searching) {
            TranscriptSearchResults(
                query, searchResult,
                onOpen = { hit -> openPiece = hit.pieceIndex.takeIf { it >= 0 }; openId = hit.recordingId },
                formatStart = ::formatStart,
            )
            Spacer(Modifier.padding(16.dp))
        } else {
            if (state.recordings.isEmpty()) {
                Text(
                    "Noch keine Aufnahmen. Aufnahmen bleiben auf diesem Handy; die Aufnahme läuft auch bei gesperrtem Bildschirm weiter.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            for (r in state.recordings) {
                val transcribing = job?.let { it.running && it.recordingId == r.info.id } == true
                val db = state.speakerDb
                // With an unusable database, names cannot be shown: no labels rather than wrong ones (the note says why).
                val usable = db?.takeIf { state.speakerDbNote == null }
                val review = remember(r.speakers, usable) { if (r.speakers != null && usable != null) SpeakerReview(r.speakers, usable) else null }
                RecordingCard(
                    recording = r,
                    review = review,
                    // Why the last transcription of this recording found no speakers (e.g. model missing).
                    speakerError = job?.takeIf { !it.running && it.recordingId == r.info.id }?.result?.speakerError,
                    onEditSpeaker = { row -> editSpeaker = r.info.id to row },
                    onConfirmSuggestion = { row -> row.suggestedPersonId?.let { viewModel.assignSpeaker(r.info.id, row.index, it) } },
                    transcribing = transcribing,
                    canTranscribe = state.modelReady == true && job?.running != true && !recording,
                    onTranscribe = { if (r.edited) retranscribeId = r.info.id else viewModel.transcribe(r.info.id) },
                    onDelete = { deleteId = r.info.id },
                    onOpen = { openPiece = null; openId = r.info.id },
                    context = context,
                )
            }
            Spacer(Modifier.padding(16.dp))
        }
    }

    editSpeaker?.let { (id, row) ->
        AssignSpeakerDialog(
            row = row,
            people = state.speakerDb?.speakers.orEmpty(),
            onDismiss = { editSpeaker = null },
            onPick = { personId -> viewModel.assignSpeaker(id, row.index, personId); editSpeaker = null },
            onNew = { name, consent -> viewModel.assignNewSpeaker(id, row.index, name, consent); editSpeaker = null },
            onUnassign = { viewModel.unassignSpeaker(id, row.index); editSpeaker = null },
        )
    }

    retranscribeId?.let { id ->
        AlertDialog(
            onDismissRequest = { retranscribeId = null },
            title = { Text("Neu transkribieren?") },
            text = { Text("Du hast dieses Transkript korrigiert. Ein neues Transkript ersetzt deine Korrekturen und die Originalfassung.") },
            confirmButton = {
                TextButton(onClick = { viewModel.transcribe(id); retranscribeId = null }) { Text("Neu transkribieren") }
            },
            dismissButton = { TextButton(onClick = { retranscribeId = null }) { Text("Abbrechen") } },
        )
    }

    deleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("Aufnahme löschen?") },
            text = { Text("Audio, Transkript und Sprecher der Aufnahme werden von diesem Handy gelöscht. Das lässt sich nicht rückgängig machen.") },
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
    review: SpeakerReview?,
    speakerError: String?,
    onEditSpeaker: (SpeakerRow) -> Unit,
    onConfirmSuggestion: (SpeakerRow) -> Unit,
    transcribing: Boolean,
    canTranscribe: Boolean,
    onTranscribe: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit,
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
            val audioReady = recording.plaud == null || recording.plaud == PlaudFileState.READY
            val status = when {
                recording.plaud == PlaudFileState.INCOMPLETE -> "Übertragung unvollständig"
                recording.plaud == PlaudFileState.NOT_CONVERTED -> "nicht entschlüsselt"
                transcribing -> "wird transkribiert"
                transcript != null -> "transkribiert"
                else -> "nicht transkribiert"
            }
            Text(
                "${formatStart(recording.info.startedAtMillis)} · ${TranscriptFormat.timestamp(recording.durationSeconds)} · $source · $status",
                style = MaterialTheme.typography.bodySmall,
            )
            recording.transcriptionStatus?.describe(jobRunning = transcribing)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (expanded && transcript != null) {
                val text = SpeakerTranscript.text(transcript, review)
                SelectionContainer { Text(text.ifEmpty { "(kein Text erkannt)" }, style = MaterialTheme.typography.bodyMedium) }
                speakerError?.let { Text("Sprecher: $it", style = MaterialTheme.typography.bodySmall) }
                if (review != null && !transcribing) SpeakerSection(review, onEditSpeaker, onConfirmSuggestion)
            } else if (transcript != null) {
                Text(
                    TranscriptFormat.plain(transcript).take(160).ifEmpty { "(kein Text erkannt)" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                )
            }
            if (audioReady && !transcribing) {
                Button(onClick = onOpen) { Text(if (transcript != null) "Abspielen und mitlesen" else "Abspielen") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!transcribing && audioReady) {
                    OutlinedButton(onClick = onTranscribe, enabled = canTranscribe) {
                        Text(if (transcript == null) "Transkribieren" else "Neu transkribieren")
                    }
                }
                if (expanded && transcript != null) {
                    // Stays on the phone: the clipboard is local; the user decides where to paste it.
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText(recording.info.title, SpeakerTranscript.text(transcript, review)))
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
