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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.offscribe.core.asr.TranscriptFollower
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.speakers.SpeakerReview
import kotlinx.coroutines.delay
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
    startAtPiece: Int? = null,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val player = remember(recording.info.id) { RecordingPlayer(context) }
    val playback by player.state.collectAsStateWithLifecycle()
    val pieces = recording.transcript.orEmpty()
    val follower = remember(pieces) { TranscriptFollower(pieces) }
    val labels = remember(pieces, review) { review?.pieceLabels(pieces) }
    val list = rememberLazyListState()
    var dragging by remember { mutableStateOf<Float?>(null) }

    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player) {
        player.open(audio)
        if (startAtPiece != null && startAtPiece in pieces.indices) {
            player.seekTo(follower.seekTarget(startAtPiece), play = false)
            list.scrollToItem(startAtPiece)
        }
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
        }
        Text(recording.info.title, style = MaterialTheme.typography.titleLarge)

        playback.preparing?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.width(20.dp), strokeWidth = 2.dp)
                Text("  $it")
            }
        }
        playback.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (playback.ready) {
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
                        .clickable(enabled = playback.ready) { player.seekTo(follower.seekTarget(index), play = true) }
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
}
