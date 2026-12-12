package de.offscribe.android.recording

import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import de.offscribe.android.asr.TranscriptionJobState
import de.offscribe.android.speakers.AssignSpeakerDialog
import de.offscribe.android.speakers.SpeakerCountDialog
import de.offscribe.android.speakers.SpeakerSection
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.NoticeBanner
import androidx.compose.material3.SnackbarHostState
import de.offscribe.android.ui.ScreenScaffold
import de.offscribe.core.speakers.SpeakerRow
import de.offscribe.core.speakers.SpeakerTranscript
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.core.asr.TranscriptFollower
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.recording.TranscriptEdits
import de.offscribe.core.recording.RecordingMerge
import androidx.compose.ui.semantics.heading
import de.offscribe.core.audio.PlaudMarks
import androidx.compose.foundation.horizontalScroll
import de.offscribe.core.speakers.SpeakerReview
import de.offscribe.android.errors.UserErrors
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * One recording: play it and read along. The current piece is highlighted and kept in view while playing;
 * tapping a piece jumps there. [startAtPiece] opens at a piece (e.g. from the search).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingDetail(
    recording: StoredRecording,
    audio: File,
    review: SpeakerReview?,
    onClose: () -> Unit,
    /** A phone recording runs: playing would end up in it through the microphone. */
    recordingNow: Boolean,
    /** Corrections; null while the recording is being transcribed (nothing to edit then). */
    editing: TranscriptEditing?,
    /** Transcribe, speakers, copy, delete: the actions of the recording's menu. */
    manage: RecordingManagement,
    startAtPiece: Int? = null,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val playback0: PlaybackViewModel = viewModel()
    val player = remember(playback0) { playback0.player() }
    val playback by player.state.collectAsStateWithLifecycle()
    val stored = recording.transcript.orEmpty()
    // While transcribing, the pieces recognized so far grow here (the list only shows the progress).
    val live = manage.transcription
    val pieces = live?.partial ?: stored
    val marksByPiece = remember(pieces, recording.marksMillis) { PlaudMarks.byPiece(pieces, recording.marksMillis) }
    val follower = remember(pieces) { TranscriptFollower(pieces) }
    // The stored speakers belong to the stored transcript: no labels on the growing one.
    val labels = remember(pieces, review, live != null) { if (live != null) null else review?.pieceLabels(pieces) }
    val list = rememberLazyListState()
    var editMode by rememberSaveable { mutableStateOf(false) }
    var editIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var choosingExport by remember { mutableStateOf(false) }
    var exportBusy by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var showSpeakers by rememberSaveable { mutableStateOf(false) }
    var showParts by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // During a new transcription the stored text is about to be replaced: no copying or sharing of it then.
    val hasText = remember(stored, live != null) { live == null && stored.any { it.text.isNotBlank() } }
    val canShare = hasText || audio.isFile
    val export: (ExportKind) -> Unit = { kind ->
        choosingExport = false
        exportError = null
        exportBusy = true
        scope.launch {
            try {
                val prepared = RecordingExport.prepare(context, recording, review, audio, kind)
                // Android blocks starting the share sheet from the background: wait until the user is back.
                lifecycle.withResumed { RecordingExport.share(context, prepared, recording.info.title) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                exportError = "Teilen nicht möglich: " + UserErrors.describe(e)
            } finally {
                exportBusy = false
            }
        }
    }
    // Transcription started for this recording: nothing to edit any more.
    LaunchedEffect(editing == null) {
        if (editing == null) {
            editMode = false
            editIndex = null
            renaming = false
        }
    }

    // Leaving the screen (also when the app lock hides it) ends playback; a rotation keeps it.
    DisposableEffect(playback0) {
        onDispose { if ((context as? android.app.Activity)?.isChangingConfigurations != true) playback0.close() }
    }
    LaunchedEffect(player, recordingNow) {
        if (recordingNow) {
            player.pause()
            return@LaunchedEffect
        }
        val start = startAtPiece?.takeIf { it in pieces.indices }
        player.open(audio, start?.let { follower.seekTarget(it) })
    }
    LaunchedEffect(Unit) {
        val at = follower.indexAt(player.state.value.positionSeconds).takeIf { it >= 0 } ?: startAtPiece?.takeIf { it in pieces.indices }
        at?.let { list.scrollToItem(it) }
    }
    LaunchedEffect(playback.playing) {
        while (playback.playing) {
            player.poll()
            // Often enough for the word highlight (words last ~0.2–0.5 s).
            delay(100)
        }
    }
    // Live text: a sentence is marked only while playing (the start of the audio is not "current" then).
    val current = if (live != null && !playback.playing) -1 else follower.indexAt(playback.positionSeconds)
    // New text keeps the end in view, unless the user scrolled up to read (or listens somewhere else).
    var followsEnd by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }
            .collect { (scrolling, canScrollForward) -> if (scrolling) followsEnd = !canScrollForward }
    }
    LaunchedEffect(live?.partial?.size) {
        val size = live?.partial?.size ?: return@LaunchedEffect
        if (size > 0 && followsEnd && !playback.playing) list.animateScrollToItem(size - 1)
    }
    LaunchedEffect(current, playback.playing) {
        if (playback.playing && current >= 0) {
            val visible = list.layoutInfo.visibleItemsInfo.map { it.index }
            if (current !in visible.dropLast(1)) list.animateScrollToItem(current)
        }
    }

    val transcribing = manage.transcription != null
    ScreenScaffold(
        title = recording.info.title,
        onBack = onClose,
        snackbar = manage.snackbar,
        actions = {
            if (canShare) {
                IconButton(onClick = { exportError = null; choosingExport = true }, enabled = !exportBusy && !editMode) {
                    Icon(AppIcons.Share, contentDescription = "Teilen")
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) { Icon(AppIcons.More, contentDescription = "Weitere Aktionen") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (editing != null) {
                        DropdownMenuItem(text = { Text("Titel ändern") }, onClick = { menuOpen = false; renaming = true })
                        if (stored.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text(if (editMode) "Korrigieren beenden" else "Text korrigieren") },
                                onClick = { menuOpen = false; editMode = !editMode },
                            )
                        }
                    }
                    if (hasText) {
                        DropdownMenuItem(text = { Text("Text kopieren") }, onClick = { menuOpen = false; manage.onCopy() })
                    }
                    if (!transcribing && manage.audioReady) {
                        DropdownMenuItem(
                            text = { Text(if (recording.transcript == null) "Transkribieren" else "Neu transkribieren") },
                            enabled = manage.canTranscribe,
                            onClick = { menuOpen = false; manage.onTranscribe() },
                        )
                    }
                    if (!transcribing && recording.parts.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text("In Teile trennen") },
                            leadingIcon = { Icon(AppIcons.Split, contentDescription = null) },
                            onClick = { menuOpen = false; manage.onSplit() },
                        )
                    }
                    if (!transcribing) {
                        DropdownMenuItem(
                            text = { Text("Löschen", color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; manage.onDelete() },
                        )
                    }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val meta = recordingMeta(recording, transcribing)
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = spoken(meta) },
            )
            manage.error?.let { NoticeBanner(it, onDismiss = manage.onDismissError) }
            manage.transcription?.let { RunningTranscription(it, manage.onCancelTranscription) }
            recording.transcriptionStatus?.describe(jobRunning = transcribing)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (manage.modelMissing && recording.transcript == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Zum Transkribieren fehlt das Sprachmodell.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = manage.onOpenModelSetup) { Text("Einrichten") }
                }
            } else if (!transcribing && recording.transcript == null && manage.audioReady) {
                OutlinedButton(onClick = manage.onTranscribe, enabled = manage.canTranscribe) { Text("Transkribieren") }
            }
            manage.speakerError?.let { Text("Sprecher: $it", style = MaterialTheme.typography.bodySmall) }
            val speakerRows = remember(review) { review?.rows().orEmpty() }
            val hasSpeakers = speakerRows.isNotEmpty() && !transcribing
            if (hasSpeakers || recording.parts.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasSpeakers) {
                        val open = speakerRows.count { it.confirmedName == null }
                        OutlinedButton(onClick = { showSpeakers = true }) {
                            Text("Sprecher (${speakerRows.size})" + if (open > 0) " · $open offen" else "")
                        }
                    }
                    if (recording.parts.isNotEmpty()) {
                        OutlinedButton(onClick = { showParts = true }) { Text("Teile (${recording.parts.size})") }
                    }
                }
            }
            if (editMode) {
                Text("Tippe auf einen Satz, um ihn zu korrigieren.", style = MaterialTheme.typography.bodySmall)
            }
            if (recording.edited && editing != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Von dir korrigiert.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { confirmRestore = true }) { Text("Original wiederherstellen") }
                }
            }

            playback.preparing?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.width(20.dp), strokeWidth = 2.dp)
                    Text("  $it")
                }
            }
            playback.error?.let { NoticeBanner(it) }
            if (exportBusy) Text("Datei zum Teilen wird vorbereitet …", style = MaterialTheme.typography.bodySmall)
            exportError?.let { NoticeBanner(it, onDismiss = { exportError = null }) }

            if (recordingNow) {
                Text("Während einer Aufnahme ist Abspielen nicht möglich.", style = MaterialTheme.typography.bodyMedium)
            } else if (playback.ready) {
                WaveformPlayer(
                    playback = playback,
                    segments = pieces,
                    currentPiece = current,
                    onSeek = { player.seekTo(it, play = playback.playing) },
                    onToggle = player::toggle,
                    onSkip = player::skip,
                    onCycleSpeed = player::cycleSpeed,
                    marks = recording.marksMillis.map { it / 1000.0 },
                )
            }
            if (recording.marksMillis.isNotEmpty()) {
                // Marks set on the recorder: tap to play from there (also without a transcript).
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Markierungen:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (mark in recording.marksMillis) {
                        val time = TranscriptFormat.timestamp(mark / 1000.0)
                        TextButton(
                            onClick = { player.seekTo(mark / 1000.0, play = true) },
                            enabled = playback.ready && !recordingNow,
                            modifier = Modifier.semantics { contentDescription = "Markierung bei $time abspielen" },
                        ) { Text("⚑ $time", color = MaterialTheme.colorScheme.tertiary) }
                    }
                }
            }

            if (live != null && pieces.isEmpty()) {
                Text(
                    "Der Text erscheint hier, sobald die ersten Sätze erkannt sind.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (pieces.isEmpty()) {
                Text("Noch kein Transkript. Zum Mitlesen erst transkribieren.", style = MaterialTheme.typography.bodyMedium)
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                itemsIndexed(pieces) { index, piece ->
                    val highlighted = index == current
                    val label = labels?.getOrNull(index)
                    val pieceMarks = marksByPiece[index]
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                            .semantics(mergeDescendants = true) {
                                selected = highlighted
                                val states = listOfNotNull(label?.let { "spricht: $it" }, pieceMarks?.let { "markiert" })
                                if (states.isNotEmpty()) stateDescription = states.joinToString(", ")
                            }
                            .clickable(
                                enabled = editMode || (playback.ready && !recordingNow),
                                onClickLabel = if (editMode) "Satz korrigieren" else "Ab hier abspielen",
                            ) {
                                if (editMode) editIndex = index else player.seekTo(follower.seekTarget(index), play = true)
                            }
                            .padding(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                TranscriptFormat.timestamp(piece.startSeconds) + (label?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (pieceMarks != null) {
                                Text(
                                    "  ⚑ Markierung",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.tertiary,
                                )
                            }
                        }
                        // The word being spoken stands out inside the highlighted piece (karaoke-style reading along).
                        val word = if (highlighted && !editMode) follower.wordIndexAt(index, playback.positionSeconds) else -1
                        val wordColors = MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
                        val text = remember(piece, word, wordColors) {
                            val w = follower.words(index).getOrNull(word)
                            if (w == null) {
                                AnnotatedString(piece.text)
                            } else {
                                AnnotatedString.Builder(piece.text).apply {
                                    addStyle(SpanStyle(background = wordColors.first, color = wordColors.second), w.start, w.end)
                                }.toAnnotatedString()
                            }
                        }
                        Text(
                            text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }

    if (showSpeakers && review != null) {
        ModalBottomSheet(onDismissRequest = { showSpeakers = false }) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SpeakerSection(review, manage.onEditSpeaker, manage.onConfirmSuggestion, manage.onLimitSpeakers)
            }
        }
    }

    if (showParts && recording.parts.isNotEmpty()) {
        val currentPart = if (playback.ready) RecordingMerge.partAt(recording.parts.map { it.part }, playback.positionSeconds) else null
        ModalBottomSheet(onDismissRequest = { showParts = false }) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Teile", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text(
                    "Diese Aufnahme ist aus ${recording.parts.size} Aufnahmen verbunden. Die einzelnen bleiben erhalten; " +
                        "tippe auf einen Teil, um ab dort abzuspielen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                recording.parts.forEachIndexed { index, p ->
                    val isCurrent = index == currentPart && playback.playing
                    val range = "${TranscriptFormat.timestamp(p.part.offsetSeconds)} – ${TranscriptFormat.timestamp(p.part.endSeconds)}"
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                            .semantics(mergeDescendants = true) { selected = isCurrent }
                            .clickable(enabled = playback.ready && !recordingNow, onClickLabel = "Ab hier abspielen") {
                                player.seekTo(p.part.offsetSeconds, play = true)
                                showParts = false
                            }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                    ) {
                        Text("${index + 1}. ${p.title ?: "Aufnahme fehlt"}", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            range + (p.startedAtMillis?.let { " · aufgenommen ${formatStart(it)}" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!transcribing) {
                    OutlinedButton(onClick = { showParts = false; manage.onSplit() }) {
                        Icon(AppIcons.Split, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("In Teile trennen")
                    }
                }
            }
        }
    }

    if (choosingExport) {
        ExportDialog(hasTranscript = hasText, hasAudio = audio.isFile, onPick = export, onDismiss = { choosingExport = false })
    }

    if (editing != null) {
        editIndex?.takeIf { it in stored.indices }?.let { index ->
            TextEditDialog(
                title = "Satz bei ${TranscriptFormat.timestamp(stored[index].startSeconds)} korrigieren",
                initial = stored[index].text,
                onDismiss = { editIndex = null },
                onSave = { text -> editing.editPiece(index, text); editIndex = null; null },
            )
        }
        if (renaming) {
            TextEditDialog(
                title = "Titel der Aufnahme",
                initial = recording.info.title,
                singleLine = true,
                onDismiss = { renaming = false },
                onSave = { text ->
                    if (editing.rename(text)) { renaming = false; null } else "Bitte 1 bis ${TranscriptEdits.MAX_TITLE_LENGTH} Zeichen."
                },
            )
        }
        if (confirmRestore) {
            AlertDialog(
                onDismissRequest = { confirmRestore = false },
                title = { Text("Original wiederherstellen?") },
                text = { Text("Deine Korrekturen an diesem Transkript gehen verloren.") },
                confirmButton = { TextButton(onClick = { editing.restoreOriginal(); confirmRestore = false }) { Text("Wiederherstellen") } },
                dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Abbrechen") } },
            )
        }
    }
}

/** Format choice for sharing; says that the file leaves Offscribe (E-018). */
@Composable
private fun ExportDialog(hasTranscript: Boolean, hasAudio: Boolean, onPick: (ExportKind) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Teilen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Die Datei verlässt Offscribe. Wohin, wählst du im nächsten Schritt; die Ziel-App kann sie behalten. " +
                        "Stimmabdrücke werden nie geteilt.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                for (kind in ExportKind.entries) {
                    val available = if (kind.needsTranscript) hasTranscript else hasAudio
                    TextButton(onClick = { onPick(kind) }, enabled = available, modifier = Modifier.fillMaxWidth()) {
                        Text(kind.label, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (!hasTranscript && hasAudio) Text("Ohne Transkript lässt sich nur das Audio teilen.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Actions on a recording beyond playing and correcting; the route below fills them in from the view model. */
class RecordingManagement(
    /** The running transcription of this recording, null when none runs. */
    val transcription: TranscriptionJobState?,
    val audioReady: Boolean,
    val canTranscribe: Boolean,
    val modelMissing: Boolean,
    /** Why the last transcription of this recording found no speakers (e.g. model missing). */
    val speakerError: String?,
    val onTranscribe: () -> Unit,
    val onCancelTranscription: () -> Unit,
    val onCopy: () -> Unit,
    val onDelete: () -> Unit,
    /** Joined recordings (E-033): asks, then splits into the parts. */
    val onSplit: () -> Unit = {},
    val onEditSpeaker: (SpeakerRow) -> Unit,
    val onConfirmSuggestion: (SpeakerRow) -> Unit,
    /** Opens "Wie viele Personen sprechen?" (too many speakers found). */
    val onLimitSpeakers: (() -> Unit)? = null,
    val onOpenModelSetup: () -> Unit,
    /** An error of the last action on recordings (e.g. a speaker could not be saved). */
    val error: String?,
    val onDismissError: () -> Unit,
    /** Short notes after an action. */
    val snackbar: SnackbarHostState,
)

/**
 * One recording as its own screen, from the shared recordings view model. Asks before deleting and before
 * re-transcribing a corrected transcript; names speakers in a dialog.
 */
@Composable
fun RecordingDetailRoute(
    id: String,
    startAtPiece: Int?,
    onClose: () -> Unit,
    onOpenModelSetup: () -> Unit,
    viewModel: RecordingsViewModel = viewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    // A part of a joined recording (e.g. opened from the Plaud screen) shows inside the joined one (E-033).
    val joinedId = if (state.recordings.any { it.info.id == id }) null else
        state.recordings.firstOrNull { r -> r.parts.any { it.part.id == id } }?.info?.id
    if (joinedId != null) {
        RecordingDetailRoute(joinedId, null, onClose, onOpenModelSetup, viewModel)
        return
    }
    val recorder by viewModel.recorder.collectAsStateWithLifecycle()
    val job by viewModel.job.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmSplit by rememberSaveable { mutableStateOf(false) }
    var confirmRetranscribe by rememberSaveable { mutableStateOf(false) }
    var editSpeaker by remember { mutableStateOf<SpeakerRow?>(null) }
    var limitSpeakers by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.info) {
        val info = state.info ?: return@LaunchedEffect
        snackbar.showSnackbar(info)
        viewModel.dismissInfo()
    }
    // False while the list is read again for a recording it does not have yet (just downloaded from the Plaud screen).
    var listChecked by remember(id) {
        mutableStateOf(viewModel.state.value.let { s -> s.loaded && s.recordings.any { it.info.id == id } })
    }
    LaunchedEffect(id) {
        // Opened after the app was restarted: read the list first.
        if (!viewModel.state.value.loaded) viewModel.checkModel()
        if (!listChecked) {
            viewModel.reload()
            listChecked = true
        }
    }
    val open = state.recordings.firstOrNull { it.info.id == id }
    if (open == null) {
        // Deleted, or gone after a restart: back to the list.
        if (state.loaded && listChecked) LaunchedEffect(id) { onClose() }
        return
    }
    val recordingNow = recorder?.running == true
    // With an unusable database, names cannot be shown: no labels rather than wrong ones (the list says why).
    val usable = state.speakerDb?.takeIf { state.speakerDbNote == null }
    val review = remember(open.speakers, usable) { if (open.speakers != null && usable != null) SpeakerReview(open.speakers, usable) else null }
    val transcription = job?.takeIf { it.running && it.recordingId == id }
    val transcribe = { if (open.edited) confirmRetranscribe = true else viewModel.transcribe(id) }
    RecordingDetail(
        open, viewModel.audioFile(id), review, onClose = onClose, recordingNow = recordingNow,
        startAtPiece = startAtPiece,
        editing = if (transcription != null) null else TranscriptEditing(
            editPiece = { index, text -> viewModel.editPiece(id, index, text) },
            restoreOriginal = { viewModel.restoreOriginal(id) },
            rename = { title -> viewModel.rename(id, title) },
        ),
        manage = RecordingManagement(
            transcription = transcription,
            audioReady = open.plaud == null || open.plaud == PlaudFileState.READY,
            canTranscribe = state.modelReady == true && job?.running != true && !recordingNow,
            modelMissing = state.modelReady == false,
            speakerError = job?.takeIf { !it.running && it.recordingId == id }?.result?.speakerError,
            onTranscribe = transcribe,
            onCancelTranscription = viewModel::cancelTranscription,
            onCopy = {
                // Stays on the phone: the clipboard is local; the user decides where to paste it.
                val text = SpeakerTranscript.text(open.transcript.orEmpty(), review)
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(open.info.title, text))
                Toast.makeText(context, "Text kopiert", Toast.LENGTH_SHORT).show()
            },
            onDelete = { confirmDelete = true },
            onSplit = { confirmSplit = true },
            onEditSpeaker = { editSpeaker = it },
            onConfirmSuggestion = { row -> row.suggestedPersonId?.let { viewModel.assignSpeaker(id, row.index, it) } },
            onLimitSpeakers = { limitSpeakers = true },
            onOpenModelSetup = onOpenModelSetup,
            error = state.error,
            onDismissError = viewModel::dismissError,
            snackbar = snackbar,
        ),
    )

    editSpeaker?.let { row ->
        AssignSpeakerDialog(
            row = row,
            people = state.speakerDb?.speakers.orEmpty(),
            onDismiss = { editSpeaker = null },
            onPick = { personId -> viewModel.assignSpeaker(id, row.index, personId); editSpeaker = null },
            onNew = { name, consent -> viewModel.assignNewSpeaker(id, row.index, name, consent); editSpeaker = null },
            onUnassign = { viewModel.unassignSpeaker(id, row.index); editSpeaker = null },
            others = review?.rows().orEmpty().filter { it.index != row.index && review?.data?.canMerge(row.index, it.index) == true },
            onMerge = { other -> viewModel.mergeSpeakers(id, row.index, other.index); editSpeaker = null },
        )
    }
    if (limitSpeakers && review != null) {
        SpeakerCountDialog(
            current = review.data.speakers.size,
            onDismiss = { limitSpeakers = false },
            onPick = { n -> viewModel.limitSpeakers(id, n); limitSpeakers = false },
        )
    }
    if (confirmRetranscribe) {
        AlertDialog(
            onDismissRequest = { confirmRetranscribe = false },
            title = { Text("Neu transkribieren?") },
            text = { Text("Du hast dieses Transkript korrigiert. Ein neues Transkript ersetzt deine Korrekturen und die Originalfassung.") },
            confirmButton = {
                TextButton(onClick = { viewModel.transcribe(id); confirmRetranscribe = false }) { Text("Neu transkribieren") }
            },
            dismissButton = { TextButton(onClick = { confirmRetranscribe = false }) { Text("Abbrechen") } },
        )
    }
    if (confirmSplit) {
        AlertDialog(
            onDismissRequest = { confirmSplit = false },
            title = { Text("In ${open.parts.size} Aufnahmen trennen?") },
            text = {
                Text(
                    "Die verbundene Aufnahme wird entfernt, die einzelnen Aufnahmen erscheinen wieder in der Liste. " +
                        "Deine Korrekturen und Sprecher-Namen werden in die Teile übernommen.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmSplit = false; viewModel.split(id) }) { Text("Trennen") } },
            dismissButton = { TextButton(onClick = { confirmSplit = false }) { Text("Abbrechen") } },
        )
    }
    if (confirmDelete && open.parts.isNotEmpty()) {
        // A joined recording: deleting it with its parts, or only splitting it, so nothing is lost by mistake.
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Verbundene Aufnahme löschen?") },
            text = {
                Text(
                    "Damit werden auch die ${open.parts.size} einzelnen Aufnahmen mit Audio, Transkript und Sprechern von diesem " +
                        "Handy gelöscht. Das lässt sich nicht rückgängig machen. Möchtest du die einzelnen behalten, trenne die Aufnahme stattdessen.",
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; viewModel.deleteWithParts(id) }) {
                    Text("Alle löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmDelete = false; viewModel.split(id) }) { Text("Nur trennen") }
                    TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") }
                }
            },
        )
    } else if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Aufnahme löschen?") },
            text = { Text("Audio, Transkript und Sprecher der Aufnahme werden von diesem Handy gelöscht. Das lässt sich nicht rückgängig machen.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; viewModel.delete(id) }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

/** What the detail screen may change; implemented by the recordings view model. */
class TranscriptEditing(
    val editPiece: (index: Int, text: String) -> Unit,
    val restoreOriginal: () -> Unit,
    /** False for an empty or too long title. */
    val rename: (title: String) -> Boolean,
)

/** [onSave] returns an error text to keep the dialog open, or null when done. */
@Composable
private fun TextEditDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> String?,
    singleLine: Boolean = false,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it; error = null }, singleLine = singleLine, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { error = onSave(text) }) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
