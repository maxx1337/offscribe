package de.offscribe.android.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.semantics.selected
import de.offscribe.core.recording.RecordingMerge
import de.offscribe.core.recording.TranscriptEdits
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
    val joining by viewModel.joiner.collectAsStateWithLifecycle()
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
    // Choosing recordings to join (E-033): long press on a row or "Auswählen"; the order is the tap order.
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var joinSheet by rememberSaveable { mutableStateOf(false) }
    val endSelection = { selecting = false; selected = emptyList(); joinSheet = false }
    // Recordings that are gone (deleted, joined) drop out of the selection.
    LaunchedEffect(state.recordings) {
        val ids = state.recordings.map { it.info.id }.toSet()
        if (selected.any { it !in ids }) selected = selected.filter { it in ids }
    }
    BackHandler(enabled = selecting, onBack = endSelection)
    val toggle = { id: String -> selected = if (id in selected) selected - id else selected + id }
    // Short notes after an action (e.g. "Stimmabdruck ergänzt") as a snackbar; errors stay as a banner.
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.info) {
        val info = state.info ?: return@LaunchedEffect
        snackbar.showSnackbar(info)
        viewModel.dismissInfo()
    }

    ScreenScaffold(
        title = if (selecting) "${selected.size} ausgewählt" else "Aufnahmen",
        onBack = if (selecting) endSelection else null,
        snackbar = snackbar,
        actions = {
            if (!selecting) {
                if (state.recordings.size >= RecordingMerge.MIN_PARTS && !searching) {
                    TextButton(onClick = { selecting = true }) { Text("Auswählen") }
                }
                TextButton(onClick = onOpenPlaud) { Text("Plaud") }
            }
        },
        floatingActionButton = {
            if (!recording && !selecting) {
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
        bottomBar = {
            if (recording) {
                RecorderPanel(recorder!!, onStop = viewModel::stopRecording)
            } else if (selecting) {
                SelectionBar(count = selected.size, onJoin = { joinSheet = true }, onCancel = endSelection)
            }
        },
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
            joining?.let { RunningJoin(it, viewModel::cancelJoin) }
            if (selecting) {
                Text(
                    "Tippe die Aufnahmen an, die du verbinden möchtest. Die Reihenfolge legst du im nächsten Schritt fest.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            state.error?.let { NoticeBanner(it, onDismiss = viewModel::dismissError) }
            state.speakerDbNote?.let { NoticeBanner("$it. Unter „Sprecher“ lässt sie sich löschen.") }
            recorder?.error?.takeIf { !recording }?.let { NoticeBanner("Aufnahme: $it") }
            recorder?.note?.let { NoticeBanner(it) }

            if ((documents.isNotEmpty() || searching) && !selecting) {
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
                    val id = r.info.id
                    RecordingRow(
                        recording = r,
                        transcription = job?.takeIf { it.running && it.recordingId == id },
                        onOpen = { if (selecting) toggle(id) else onOpen(id, null) },
                        selection = if (selecting) id in selected else null,
                        onSelect = if (recording || joining != null) null else ({ selecting = true; if (id !in selected) selected = selected + id }),
                    )
                }
            }
            // Room for the two floating buttons below the last entry.
            Spacer(Modifier.height(160.dp))
        }
    }

    if (joinSheet && selecting) {
        val chosen = RecordingMerge.defaultOrder(state.recordings.filter { it.info.id in selected }.map { it.info })
            .mapNotNull { info -> state.recordings.firstOrNull { it.info.id == info.id } }
        JoinSheet(
            recordings = chosen,
            problem = { ids -> viewModel.joinProblem(ids) },
            onJoin = { ids, title -> viewModel.join(ids, title).also { if (it) endSelection() } },
            onDismiss = { joinSheet = false },
        )
    }
}

/** Fixed at the bottom while choosing recordings to join. */
@Composable
private fun SelectionBar(count: Int, onJoin: () -> Unit, onCancel: () -> Unit) {
    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (count < RecordingMerge.MIN_PARTS) "Mindestens zwei Aufnahmen wählen" else "$count Aufnahmen",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCancel) { Text("Abbrechen") }
            Button(onClick = onJoin, enabled = count >= RecordingMerge.MIN_PARTS) {
                Icon(AppIcons.Join, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Verbinden")
            }
        }
    }
}

/**
 * Order and title before joining (E-033). The order starts by recording time; arrows move a recording up or down
 * (also with TalkBack, unlike dragging). Says plainly that the single recordings stay and can be split off again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JoinSheet(
    recordings: List<StoredRecording>,
    problem: (List<String>) -> String?,
    onJoin: (ids: List<String>, title: String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var order by rememberSaveable { mutableStateOf(recordings.map { it.info.id }) }
    val byId = recordings.associateBy { it.info.id }
    // A recording that disappears while the sheet is open (deleted elsewhere) drops out of the order.
    LaunchedEffect(recordings) { if (order.any { it !in byId }) order = order.filter { it in byId } }
    val ordered = order.mapNotNull { byId[it] }
    var title by rememberSaveable { mutableStateOf(RecordingMerge.defaultTitle(ordered.map { it.info.title })) }
    var titleEdited by rememberSaveable { mutableStateOf(false) }
    var titleError by remember { mutableStateOf(false) }
    val blocked = problem(order)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Aufnahmen verbinden", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(
                "Die Aufnahmen werden in dieser Reihenfolge zu einer verbunden, mit Transkript und Sprechern. " +
                    "Die einzelnen Aufnahmen bleiben erhalten: Du kannst die verbundene jederzeit wieder trennen.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it; titleEdited = true; titleError = false },
                label = { Text("Titel") },
                singleLine = true,
                isError = titleError,
                supportingText = if (titleError) ({ Text("Bitte 1 bis ${TranscriptEdits.MAX_TITLE_LENGTH} Zeichen.") }) else null,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Reihenfolge", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            ordered.forEachIndexed { index, r ->
                val move = { to: Int ->
                    order = order.toMutableList().apply { add(to, removeAt(index)) }
                    // The proposed title follows the first recording until the user writes their own.
                    if (!titleEdited) title = RecordingMerge.defaultTitle(order.mapNotNull { byId[it]?.info?.title })
                }
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}.", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(28.dp))
                        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            Text(r.info.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${formatStart(r.info.startedAtMillis)} · ${TranscriptFormat.timestamp(r.durationSeconds)}" +
                                    if (r.transcript == null) " · nicht transkribiert" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { move(index - 1) }, enabled = index > 0) {
                            Icon(AppIcons.ArrowUp, contentDescription = "${r.info.title} nach oben")
                        }
                        IconButton(onClick = { move(index + 1) }, enabled = index < ordered.lastIndex) {
                            Icon(AppIcons.ArrowDown, contentDescription = "${r.info.title} nach unten")
                        }
                    }
                }
            }
            val total = ordered.sumOf { it.durationSeconds }
            Text(
                "Gesamtlänge ${TranscriptFormat.timestamp(total)}" +
                    if (ordered.any { it.transcript == null }) ". Nicht alle sind transkribiert: die verbundene Aufnahme wird danach als Ganzes transkribiert." else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            blocked?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Button(
                    onClick = { if (!onJoin(order, title)) titleError = true },
                    enabled = blocked == null,
                ) { Text("Verbinden") }
            }
        }
    }
}

/** The running join: its title, how far the audio got, and a way to stop it. */
@Composable
private fun RunningJoin(state: JoinState, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Verbinde „${state.title}“", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancel) { Text("Abbrechen") }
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
    RecordingSource.JOINED -> "Verbunden aus ${recording.parts.size}"
}

/**
 * One line in the list: title, date, length, source, status and the start of the transcript. While it is being
 * transcribed, only the stage and a progress bar; the text grows on the recording's own screen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordingRow(
    recording: StoredRecording,
    transcription: TranscriptionJobState?,
    onOpen: () -> Unit,
    /** null outside the selection, else whether this row is chosen for joining. */
    selection: Boolean? = null,
    /** Long press: start choosing recordings to join with this one; null when that is not possible now. */
    onSelect: (() -> Unit)? = null,
) {
    val transcribing = transcription != null
    val transcript = recording.transcript
    val click = Modifier.combinedClickable(
        onClickLabel = if (selection == null) "Aufnahme öffnen" else if (selection) "Abwählen" else "Auswählen",
        onLongClickLabel = if (selection == null && onSelect != null) "Zum Verbinden auswählen" else null,
        onLongClick = if (selection == null) onSelect else null,
        onClick = onOpen,
    )
    Card(
        Modifier.fillMaxWidth().then(click).semantics { if (selection != null) selected = selection },
        colors = if (selection == true) androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        else androidx.compose.material3.CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selection != null) {
                    // The whole card toggles; the box only shows the state (not a second TalkBack stop).
                    Checkbox(checked = selection, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp).clearAndSetSemantics {})
                }
                Text(recording.info.title, style = MaterialTheme.typography.titleMedium)
            }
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
