package de.offscribe.android.recording

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.core.asr.TranscriptFollower
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.recording.TranscriptEdits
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
    startAtPiece: Int? = null,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val playback0: PlaybackViewModel = viewModel()
    val player = remember(playback0) { playback0.player() }
    val playback by player.state.collectAsStateWithLifecycle()
    val pieces = recording.transcript.orEmpty()
    val follower = remember(pieces) { TranscriptFollower(pieces) }
    val labels = remember(pieces, review) { review?.pieceLabels(pieces) }
    val list = rememberLazyListState()
    var dragging by remember { mutableStateOf<Float?>(null) }
    var editMode by rememberSaveable { mutableStateOf(false) }
    var editIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var choosingExport by remember { mutableStateOf(false) }
    var exportBusy by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasText = remember(pieces) { pieces.any { it.text.isNotBlank() } }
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
            delay(200)
        }
    }
    val current = follower.indexAt(playback.positionSeconds)
    LaunchedEffect(current, playback.playing) {
        if (playback.playing && current >= 0) {
            val visible = list.layoutInfo.visibleItemsInfo.map { it.index }
            if (current !in visible.dropLast(1)) list.animateScrollToItem(current)
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("‹ Aufnahmen") }
            Spacer(Modifier.weight(1f))
            if (canShare) TextButton(onClick = { choosingExport = true }, enabled = !exportBusy && !editMode) { Text("Teilen") }
            if (editing != null) {
                TextButton(onClick = { renaming = true }) { Text("Titel ändern") }
                if (pieces.isNotEmpty()) {
                    TextButton(onClick = { editMode = !editMode }) { Text(if (editMode) "Fertig" else "Bearbeiten") }
                }
            }
        }
        Text(recording.info.title, style = MaterialTheme.typography.titleLarge)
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
        playback.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (exportBusy) Text("Datei zum Teilen wird vorbereitet …", style = MaterialTheme.typography.bodySmall)
        exportError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (recordingNow) {
            Text("Während einer Aufnahme ist Abspielen nicht möglich.", style = MaterialTheme.typography.bodyMedium)
        } else if (playback.ready) {
            val duration = playback.durationSeconds.coerceAtLeast(0.001)
            Slider(
                value = dragging ?: (playback.positionSeconds / duration).toFloat().coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { player.seekTo(it * duration, play = playback.playing) }
                    dragging = null
                },
                modifier = Modifier.semantics { contentDescription = "Position in der Aufnahme" },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(TranscriptFormat.timestamp(dragging?.let { it * duration } ?: playback.positionSeconds))
                Spacer(Modifier.weight(1f))
                Button(onClick = player::toggle) { Text(if (playback.playing) "Pause" else "Abspielen") }
                Spacer(Modifier.weight(1f))
                Text(TranscriptFormat.timestamp(playback.durationSeconds))
            }
        }

        if (pieces.isEmpty()) {
            Text("Noch kein Transkript. Zum Mitlesen erst transkribieren.", style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(pieces) { index, piece ->
                val highlighted = index == current
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                        .clickable(enabled = editMode || (playback.ready && !recordingNow)) {
                            if (editMode) editIndex = index else player.seekTo(follower.seekTarget(index), play = true)
                        }
                        .padding(8.dp),
                ) {
                    val label = labels?.getOrNull(index)
                    Text(
                        TranscriptFormat.timestamp(piece.startSeconds) + (label?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        piece.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }

    if (choosingExport) {
        ExportDialog(hasTranscript = hasText, hasAudio = audio.isFile, onPick = export, onDismiss = { choosingExport = false })
    }

    if (editing != null) {
        editIndex?.takeIf { it in pieces.indices }?.let { index ->
            TextEditDialog(
                title = "Satz bei ${TranscriptFormat.timestamp(pieces[index].startSeconds)} korrigieren",
                initial = pieces[index].text,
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
