package de.offscribe.android.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.ui.text.style.TextOverflow
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.ScreenScaffold
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The list of all recordings (phone and Plaud) with search; a fixed button starts a phone recording.
 * Tapping a recording opens it ([onOpen]); everything else about it happens there.
 */
@Composable
fun RecordingsScreen(
    onOpen: (id: String, piece: Int?) -> Unit,
    onOpenModelSetup: () -> Unit,
    onOpenPlaud: () -> Unit,
    viewModel: RecordingsViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recorder by viewModel.recorder.collectAsStateWithLifecycle()
    val job by viewModel.job.collectAsStateWithLifecycle()
    val recording = recorder?.running == true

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

    ScreenScaffold(
        title = "Aufnahmen",
        actions = { TextButton(onClick = onOpenPlaud) { Text("Plaud") } },
        floatingActionButton = {
            if (!recording) {
                ExtendedFloatingActionButton(
                    onClick = startRecording,
                    icon = { Icon(AppIcons.Mic, contentDescription = null) },
                    text = { Text("Aufnehmen") },
                )
            }
        },
        // A running recording stays in view with its stop button, also while searching.
        bottomBar = { if (recording) RecorderPanel(recorder!!, onStop = viewModel::stopRecording) },
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
                    onOpen = { hit -> onOpen(hit.recordingId, hit.pieceIndex.takeIf { it >= 0 }) },
                    formatStart = ::formatStart,
                )
            } else {
                if (state.loaded && state.recordings.isEmpty()) {
                    Text(
                        "Noch keine Aufnahmen. Aufnahmen bleiben auf diesem Handy; die Aufnahme läuft auch bei gesperrtem Bildschirm weiter.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                for (r in state.recordings) {
                    RecordingRow(
                        recording = r,
                        transcribing = job?.let { it.running && it.recordingId == r.info.id } == true,
                        onOpen = { onOpen(r.info.id, null) },
                    )
                }
            }
            // Room for the floating button below the last entry.
            Spacer(Modifier.height(88.dp))
        }
    }
}

/** The running phone recording, fixed at the bottom of the list. */
@Composable
private fun RecorderPanel(recorder: RecorderState, onStop: () -> Unit) {
    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("● Aufnahme läuft", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                    Text(TranscriptFormat.timestamp(recorder.seconds), style = MaterialTheme.typography.headlineMedium)
                }
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(AppIcons.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Stoppen")
                }
            }
            LinearProgressIndicator(
                progress = { AudioLevel.meterFraction(recorder.levelDb).toFloat() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Status of a recording in words, the same in the list and on the recording's own screen. */
internal fun recordingStatus(recording: StoredRecording, transcribing: Boolean): String = when {
    recording.plaud == PlaudFileState.INCOMPLETE -> "Übertragung unvollständig"
    recording.plaud == PlaudFileState.NOT_CONVERTED -> "nicht entschlüsselt"
    transcribing -> "wird transkribiert"
    recording.transcript != null -> "transkribiert"
    else -> "nicht transkribiert"
}

internal fun recordingSource(recording: StoredRecording): String = when (recording.info.source) {
    RecordingSource.PHONE -> "Handy"
    RecordingSource.PLAUD -> "Plaud"
}

/** One line in the list: title, date, length, source, status and the start of the transcript. */
@Composable
private fun RecordingRow(recording: StoredRecording, transcribing: Boolean, onOpen: () -> Unit) {
    val transcript = recording.transcript
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(recording.info.title, style = MaterialTheme.typography.titleMedium)
            Text(
                "${formatStart(recording.info.startedAtMillis)} · ${TranscriptFormat.timestamp(recording.durationSeconds)} · " +
                    "${recordingSource(recording)} · ${recordingStatus(recording, transcribing)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            recording.transcriptionStatus?.describe(jobRunning = transcribing)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (transcript != null) {
                Text(
                    TranscriptFormat.plain(transcript).take(200).ifEmpty { "(kein Text erkannt)" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun RunningTranscription(job: TranscriptionJobState, onCancel: () -> Unit) {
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

private val START_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

internal fun formatStart(millis: Long): String = START_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
