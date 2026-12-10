package de.offscribe.android.recording

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.offscribe.android.ui.AppIcons
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.audio.PlaybackSpeed
import de.offscribe.core.audio.Waveform

/** Seconds the skip buttons jump. */
private const val SKIP_SECONDS = 10.0

/**
 * The player of a recording: a waveform as the progress bar (speech shows as spikes, pauses between transcribed
 * pieces are dimmed, the current piece is underlaid), times, skip buttons, play/pause and speed. Tapping the
 * waveform jumps there; dragging scrubs and jumps on release.
 */
@Composable
fun WaveformPlayer(
    playback: PlaybackState,
    segments: List<TranscriptSegment>,
    /** Index of the highlighted transcript piece, -1 for none. */
    currentPiece: Int,
    onSeek: (seconds: Double) -> Unit,
    onToggle: () -> Unit,
    onSkip: (deltaSeconds: Double) -> Unit,
    onCycleSpeed: () -> Unit,
    modifier: Modifier = Modifier,
    /** Marks set on the Plaud recorder, in seconds; drawn as small flags above the bars. */
    marks: List<Double> = emptyList(),
) {
    val duration = playback.durationSeconds.coerceAtLeast(0.001)
    var dragging by remember { mutableStateOf<Double?>(null) }
    val shown = dragging ?: playback.positionSeconds.coerceIn(0.0, duration)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            WaveformBar(
                waveform = playback.waveform,
                segments = segments,
                current = segments.getOrNull(currentPiece),
                durationSeconds = duration,
                positionSeconds = shown,
                onDrag = { dragging = it },
                onSeek = { dragging = null; onSeek(it) },
                onCancel = { dragging = null },
                marks = marks,
                modifier = Modifier.fillMaxWidth().height(64.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(
                    TranscriptFormat.timestamp(shown),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (dragging != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (dragging != null) FontWeight.Bold else null,
                    modifier = Modifier.semantics { contentDescription = "Position ${TranscriptFormat.timestamp(shown)}" },
                )
                Spacer(Modifier.weight(1f))
                val remaining = (playback.durationSeconds - shown).coerceAtLeast(0.0)
                Text(
                    "−" + TranscriptFormat.timestamp(remaining),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { contentDescription = "Noch ${TranscriptFormat.timestamp(remaining)}" },
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    val label = PlaybackSpeed.label(playback.speed)
                    TextButton(
                        onClick = onCycleSpeed,
                        modifier = Modifier.semantics { contentDescription = "Geschwindigkeit $label, tippen zum Ändern" },
                    ) {
                        Text(label, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkipButton(AppIcons.Replay, "${SKIP_SECONDS.toInt()} Sekunden zurück") { onSkip(-SKIP_SECONDS) }
                    FilledIconButton(onClick = onToggle, modifier = Modifier.size(56.dp)) {
                        Icon(
                            if (playback.playing) AppIcons.Pause else AppIcons.Play,
                            contentDescription = if (playback.playing) "Pause" else "Abspielen",
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    SkipButton(AppIcons.Forward, "${SKIP_SECONDS.toInt()} Sekunden vor") { onSkip(SKIP_SECONDS) }
                }
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SkipButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = description, modifier = Modifier.size(32.dp))
            // The arrow's circle sits a little below the middle of the 24 dp icon grid.
            Text(
                SKIP_SECONDS.toInt().toString(),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.offset(y = 1.5.dp),
            )
        }
    }
}

@Composable
private fun WaveformBar(
    waveform: Waveform?,
    segments: List<TranscriptSegment>,
    current: TranscriptSegment?,
    durationSeconds: Double,
    positionSeconds: Double,
    onDrag: (Double) -> Unit,
    onSeek: (Double) -> Unit,
    onCancel: () -> Unit,
    marks: List<Double>,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val markColor = colors.tertiary
    val played = colors.primary
    val playedQuiet = colors.primary.copy(alpha = 0.45f)
    val unplayed = colors.onSurfaceVariant.copy(alpha = 0.5f)
    val unplayedQuiet = colors.onSurfaceVariant.copy(alpha = 0.22f)
    val currentTint = colors.primary.copy(alpha = 0.12f)
    // The gesture handlers live as long as the composable; they must see the current duration and callbacks.
    val durationNow by rememberUpdatedState(durationSeconds)
    val dragNow by rememberUpdatedState(onDrag)
    val seekNow by rememberUpdatedState(onSeek)
    val cancelNow by rememberUpdatedState(onCancel)
    var dragAt by remember { mutableStateOf(0.0) }
    var widthPx by remember { mutableStateOf(0) }
    val widthNow by rememberUpdatedState(widthPx)
    fun secondsAt(x: Float) = (x / widthNow.coerceAtLeast(1)).coerceIn(0f, 1f) * durationNow

    // Bars of 3 dp with 2 dp gaps; heights and speech mask only change with the width or the data, not per frame.
    val density = LocalDensity.current
    val barWidth = with(density) { 3.dp.toPx() }
    val gap = with(density) { 2.dp.toPx() }
    val count = ((widthPx + gap) / (barWidth + gap)).toInt().coerceAtLeast(1)
    val heights = remember(waveform, count) { waveform?.bars(count) }
    val speech = remember(segments, count, durationSeconds) { Waveform.speechMask(count, durationSeconds, segments) }

    val position = TranscriptFormat.timestamp(positionSeconds)
    val total = TranscriptFormat.timestamp(durationSeconds)
    Box(
        modifier
            .onSizeChanged { widthPx = it.width }
            .semantics {
                contentDescription = "Position in der Aufnahme"
                stateDescription = "$position von $total"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    positionSeconds.toFloat(),
                    0f..durationSeconds.toFloat().coerceAtLeast(0.001f),
                )
                setProgress("Position ändern") { target -> seekNow(target.toDouble()); true }
            }
            .pointerInput(Unit) {
                detectTapGestures { seekNow(secondsAt(it.x)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAt = secondsAt(it.x); dragNow(dragAt) },
                    onHorizontalDrag = { change, _ -> change.consume(); dragAt = secondsAt(change.position.x); dragNow(dragAt) },
                    onDragEnd = { seekNow(dragAt) },
                    onDragCancel = { cancelNow() },
                )
            },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val minHeight = 3.dp.toPx()
            val step = size.width / count
            val progressX = (positionSeconds / durationSeconds).toFloat().coerceIn(0f, 1f) * size.width

            current?.let {
                val from = (it.startSeconds / durationSeconds).toFloat().coerceIn(0f, 1f) * size.width
                val to = (it.endSeconds / durationSeconds).toFloat().coerceIn(0f, 1f) * size.width
                if (to > from) {
                    drawRoundRect(currentTint, Offset(from, 0f), Size(maxOf(to - from, barWidth), size.height), CornerRadius(6.dp.toPx()))
                }
            }
            for (i in 0 until count) {
                val x = i * step + (step - barWidth) / 2
                val h = maxOf(minHeight, (heights?.get(i) ?: 0f) * size.height)
                val isPlayed = x + barWidth / 2 <= progressX
                val color = when {
                    isPlayed && speech[i] -> played
                    isPlayed -> playedQuiet
                    speech[i] -> unplayed
                    else -> unplayedQuiet
                }
                drawRoundRect(color, Offset(x, (size.height - h) / 2), Size(barWidth, h), CornerRadius(barWidth / 2))
            }
            // Marks: a thin line with a small flag at the top.
            val markWidth = 1.5.dp.toPx()
            val flag = 5.dp.toPx()
            for (mark in marks) {
                val x = (mark / durationSeconds).toFloat().coerceIn(0f, 1f) * size.width
                drawRect(markColor, Offset(x - markWidth / 2, 0f), Size(markWidth, size.height))
                drawPath(
                    androidx.compose.ui.graphics.Path().apply {
                        moveTo(x, 0f)
                        lineTo(x + flag * 1.4f, flag / 2)
                        lineTo(x, flag)
                        close()
                    },
                    markColor,
                )
            }
            // Playhead
            val head = 2.dp.toPx()
            drawRoundRect(
                played,
                Offset((progressX - head / 2).coerceIn(0f, size.width - head), 0f),
                Size(head, size.height),
                CornerRadius(head / 2),
            )
        }
    }
}
