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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.ui.text.style.TextOverflow
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.NoticeBanner
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.DisposableEffect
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
import de.offscribe.core.audio.PlaudMarks
import de.offscribe.core.audio.AudioLevel
import de.offscribe.core.recording.AudioImport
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
 * The list of all recordings (phone, Plaud, imported) with search; fixed buttons start a phone recording or
 * import audio files from the system's file picker (E-021).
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
    val importing by viewModel.importer.collectAsStateWithLifecycle()
    val recording = recorder?.running == true
    val openRequest by viewModel.openRequest.collectAsStateWithLifecycle()

    // A just stopped or imported recording opens by itself: its transcript appears there, the list stays short.
    DisposableEffect(viewModel) {
        viewModel.listVisible = true
        onDispose { viewModel.listVisible = false }
    }
    LaunchedEffect(openRequest) {
        val id = openRequest ?: return@LaunchedEffect
        viewModel.openHandled()
        onOpen(id, null)
    }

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

    // Audio files from the system's file picker (Files, Drive, downloads, …); read once, copied as WAV.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.importFiles(uris)
    }
    val importFiles = { picker.launch(AudioImport.PICKER_MIME_TYPES.toTypedArray()) }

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
    // Short notes after an action (e.g. "Stimmabdruck ergänzt") as a snackbar; errors stay as a banner.
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.info) {
        val info = state.info ?: return@LaunchedEffect
        snackbar.showSnackbar(info)
        viewModel.dismissInfo()
    }

    ScreenScaffold(
        title = "Aufnahmen",
        snackbar = snackbar,
        actions = { TextButton(onClick = onOpenPlaud) { Text("Plaud") } },
        floatingActionButton = {
            if (!recording) {
                // Recording is the main action; importing sits above it, smaller and in the secondary colour.
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ExtendedFloatingActionButton(
                        onClick = importFiles,
                        icon = { Icon(AppIcons.AudioFile, contentDescription = null) },
                        text = { Text("Importieren") },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    ExtendedFloatingActionButton(
                        onClick = startRecording,
                        icon = { Icon(AppIcons.Mic, contentDescription = null) },
                        text = { Text("Aufnehmen") },
                    )
                }
            }
        },
        // A running recording stays in view with its stop button, also while searching.
        bottomBar = { if (recording) RecorderPanel(recorder!!, onStop = viewModel::stopRecording) },
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.modelReady == false && !searching && state.recordings.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Aufnehmen geht schon. Zum Transkribieren fehlt noch das Sprachmodell.")
                        OutlinedButton(onClick = onOpenModelSetup) { Text("Modell einrichten") }
                    }
                }
            }

            importing?.takeIf { it.running }?.let { RunningImport(it, viewModel::cancelImport) }

            state.error?.let { NoticeBanner(it, onDismiss = viewModel::dismissError) }
            state.speakerDbNote?.let { NoticeBanner("$it. Unter „Sprecher“ lässt sie sich löschen.") }
            recorder?.error?.takeIf { !recording }?.let { NoticeBanner("Aufnahme: $it") }
            recorder?.note?.let { NoticeBanner(it) }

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
                if (state.loaded && state.recordings.isEmpty() && !recording) {
                    EmptyRecordings(
                        modelReady = state.modelReady,
                        onOpenModelSetup = onOpenModelSetup,
                        onRecord = startRecording,
                        onOpenPlaud = onOpenPlaud,
                        onImport = importFiles,
                    )
                }
                for (r in state.recordings) {
                    RecordingRow(
                        recording = r,
                        transcription = job?.takeIf { it.running && it.recordingId == r.info.id },
                        onOpen = { onOpen(r.info.id, null) },
                    )
                }
            }
            // Room for the two floating buttons below the last entry.
            Spacer(Modifier.height(160.dp))
        }
    }
}

/**
 * First start, or all recordings deleted: what Offscribe does and the three steps to the first transcript.
 * The speech model step shows as done once it is installed.
 */
@Composable
private fun EmptyRecordings(
    modelReady: Boolean?,
    onOpenModelSetup: () -> Unit,
    onRecord: () -> Unit,
    onOpenPlaud: () -> Unit,
    onImport: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            AppIcons.Mic, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp),
        )
        Text("Noch keine Aufnahmen", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            "Offscribe schreibt Gespräche auf diesem Handy mit, ohne Internet. Audio und Text bleiben hier.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("So geht’s los", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                SetupStep(
                    number = 1, done = modelReady == true, title = "Sprachmodell einrichten",
                    text = if (modelReady == true) "Installiert." else "Einmalig, etwa 140 MB. Ohne Modell kannst du schon aufnehmen.",
                    action = if (modelReady == false) ("Einrichten" to onOpenModelSetup) else null,
                )
                SetupStep(
                    number = 2, done = false, title = "Mit dem Handy aufnehmen",
                    text = "Läuft auch bei gesperrtem Bildschirm weiter. Danach wird automatisch transkribiert.",
                    action = "Aufnehmen" to onRecord,
                )
                SetupStep(
                    number = 3, done = false, title = "Oder vom Plaud-Rekorder laden",
                    text = "Einmal verbinden, dann kommen Aufnahmen per Bluetooth aufs Handy.",
                    action = "Plaud verbinden" to onOpenPlaud,
                )
                SetupStep(
                    number = 4, done = false, title = "Oder eine Audiodatei importieren",
                    text = "MP3, M4A, WAV, Ogg und mehr, aus Dateien oder über „Teilen“ aus einer anderen App.",
                    action = "Datei wählen" to onImport,
                )
            }
        }
    }
}

@Composable
private fun SetupStep(number: Int, done: Boolean, title: String, text: String, action: Pair<String, () -> Unit>?) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = CircleShape,
            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    if (done) "✓" else "$number",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (done) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
            stateDescription = if (done) "erledigt" else "offen"
        }) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action?.let { (label, onClick) -> TextButton(onClick = onClick, contentPadding = PaddingValues(0.dp)) { Text(label) } }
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
                val time = TranscriptFormat.timestamp(recorder.seconds)
                Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "Aufnahme läuft, $time" }) {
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
                // The level changes many times a second: not read aloud.
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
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

/** Date, length, source and status, separated by " · ". */
internal fun recordingMeta(recording: StoredRecording, transcribing: Boolean): String =
    "${formatStart(recording.info.startedAtMillis)} · ${TranscriptFormat.timestamp(recording.durationSeconds)} · " +
        "${recordingSource(recording)} · ${recordingStatus(recording, transcribing)}" +
        (PlaudMarks.countLabel(recording.marksMillis.size)?.let { " · $it" } ?: "")

/** For screen readers: pauses instead of the middle dot, which TalkBack would read out. */
internal fun spoken(text: String): String = text.replace(" · ", ", ").replace("●", "").trim()

internal fun recordingSource(recording: StoredRecording): String = when (recording.info.source) {
    RecordingSource.PHONE -> "Handy"
    RecordingSource.PLAUD -> "Plaud"
    RecordingSource.IMPORTED -> "Import"
}

/**
 * One line in the list: title, date, length, source, status and the start of the transcript. While it is being
 * transcribed, only the stage and a progress bar; the text grows on the recording's own screen.
 */
@Composable
private fun RecordingRow(recording: StoredRecording, transcription: TranscriptionJobState?, onOpen: () -> Unit) {
    val transcribing = transcription != null
    val transcript = recording.transcript
    Card(Modifier.fillMaxWidth().clickable(onClickLabel = "Aufnahme öffnen", onClick = onOpen)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(recording.info.title, style = MaterialTheme.typography.titleMedium)
            val meta = recordingMeta(recording, transcribing)
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = spoken(meta) },
            )
            recording.transcriptionStatus?.describe(jobRunning = transcribing)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (transcription != null) {
                TranscriptionProgress(transcription)
            } else if (transcript != null) {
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

/** The running import: which file, how far, and a way to stop it. */
@Composable
private fun RunningImport(state: ImportState, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val position = if (state.count > 1) " (${state.index} von ${state.count})" else ""
            Text(
                "Importiere „${state.fileName}“$position",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val fraction = state.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            OutlinedButton(onClick = onCancel) { Text("Abbrechen") }
        }
    }
}

/** Stage and progress bar of a running transcription, in a list row and on the recording's screen. */
@Composable
internal fun TranscriptionProgress(job: TranscriptionJobState) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            job.stage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val fraction = job.fraction
        // The stage text carries the percentage for TalkBack; the bar itself is not read out on every step.
        if (fraction != null) {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().clearAndSetSemantics {})
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().clearAndSetSemantics {})
        }
    }
}

/** The running transcription on the recording's screen: progress and a way to stop it. The text shows below. */
@Composable
internal fun RunningTranscription(job: TranscriptionJobState, onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { TranscriptionProgress(job) }
        OutlinedButton(onClick = onCancel) { Text("Abbrechen") }
    }
}

private val START_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

internal fun formatStart(millis: Long): String = START_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
