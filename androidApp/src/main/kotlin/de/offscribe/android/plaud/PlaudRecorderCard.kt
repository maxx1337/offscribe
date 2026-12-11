package de.offscribe.android.plaud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.offscribe.android.ui.AppIcons
import de.offscribe.android.ui.StatusColors
import de.offscribe.core.plaud.RecorderBattery
import de.offscribe.core.plaud.RecordingClock
import de.offscribe.core.plaud.RecordingMode
import kotlinx.coroutines.delay

/**
 * The connected recorder at a glance: name, state, battery, round recording controls (E-024) and the recording
 * mode (E-030). Device details (firmware etc.) fold away, they are rarely needed.
 */
@Composable
internal fun PlaudRecorderCard(state: PlaudState, viewModel: PlaudViewModel) {
    val connected = state.connected ?: return
    RecorderCardContent(
        name = connected.name ?: "Plaud-Rekorder",
        state = state,
        actions = RecorderActions(
            start = viewModel::startRecording,
            pause = viewModel::pauseRecording,
            resume = viewModel::resumeRecording,
            stop = viewModel::stopRecording,
            setMode = viewModel::setRecordingMode,
        ),
    )
}

/** What the card's buttons do; separate from [PlaudViewModel] so the screenshot test can show the card. */
internal class RecorderActions(
    val start: () -> Unit = {},
    val pause: () -> Unit = {},
    val resume: () -> Unit = {},
    val stop: () -> Unit = {},
    val setMode: (RecordingMode) -> Unit = {},
)

/** Fill of record and stop in both modes: white on it 6.5:1 (WCAG AA). */
private val RecordRed = Color(0xFFB3261E)

private val Modes = listOf(RecordingMode.PERFORMANCE, RecordingMode.ADAPTIVE, RecordingMode.ENERGY_SAVING)

/** Short names that fit three segments on a small phone; the same words as on iOS. */
private val RecordingMode.shortLabel: String
    get() = when (this) {
        RecordingMode.PERFORMANCE -> "Leistung"
        RecordingMode.ENERGY_SAVING -> "Sparmodus"
        RecordingMode.ADAPTIVE -> "Adaptiv"
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecorderCardContent(
    name: String,
    state: PlaudState,
    actions: RecorderActions,
    now: () -> Long = System::currentTimeMillis,
    ticking: Boolean = true,
) {
    val canControl = state.busy == null && !state.controlling
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Mic, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.semantics { heading() })
                    StatePill(recording = state.recorderRecording, paused = state.recorderPaused)
                }
                BatteryBadge(state.battery)
            }

            val clock = state.recordingClock
            if (state.recorderRecording && clock != null) ElapsedTime(clock, now, ticking)

            Box(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (!state.recorderRecording) {
                        RecorderControl("Aufnahme starten", ControlKind.RECORD, canControl, actions.start)
                    } else {
                        val canPause = canControl && state.recordingSessionId != null
                        if (state.recorderPaused) RecorderControl("Fortsetzen", ControlKind.RESUME, canPause, actions.resume)
                        else RecorderControl("Pausieren", ControlKind.PAUSE, canPause, actions.pause)
                        RecorderControl("Beenden", ControlKind.STOP, canControl, actions.stop)
                    }
                }
                if (state.controlling) {
                    CircularProgressIndicator(
                        Modifier.align(Alignment.TopEnd).size(20.dp).semantics { contentDescription = "Rekorder antwortet" },
                        strokeWidth = 2.dp,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Aufnahmemodus", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    Modes.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = state.recordingMode == mode,
                            onClick = { actions.setMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, Modes.size),
                            enabled = canControl && !state.recorderRecording,
                            icon = {},
                            label = { Text(mode.shortLabel, textAlign = TextAlign.Center) },
                        )
                    }
                }
                Text(
                    when {
                        state.recorderRecording -> "Den Modus kannst du ändern, wenn keine Aufnahme läuft."
                        state.recordingMode == RecordingMode.PERFORMANCE -> "Beste Tonqualität."
                        state.recordingMode == RecordingMode.ENERGY_SAVING -> "Längere Laufzeit des Rekorders."
                        state.recordingMode == RecordingMode.ADAPTIVE -> "Der Rekorder wählt selbst."
                        else -> "Leistung: beste Tonqualität. Sparmodus: längere Laufzeit. Adaptiv: wählt selbst."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (state.status.isNotEmpty()) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TextButton(onClick = { showDetails = !showDetails }) {
                        Text(if (showDetails) "Gerätedetails ausblenden" else "Gerätedetails")
                    }
                    if (showDetails) {
                        state.status.forEach {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** "Bereit", "Nimmt auf" or "Pausiert" as a small tinted capsule; text colors keep 4.5:1 on their wash. */
@Composable
private fun StatePill(recording: Boolean, paused: Boolean) {
    val (text, color) = when {
        paused -> "Pausiert" to StatusColors.warning
        recording -> "Nimmt auf" to MaterialTheme.colorScheme.error
        else -> "Bereit" to StatusColors.success
    }
    Row(
        Modifier
            .background(color.copy(alpha = 0.14f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .clearAndSetSemantics { contentDescription = "Status: $text" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

/**
 * The running recording's time, large and centred like a stopwatch; ticks once a second while running, stands still
 * (dimmed) while paused. Digits are tabular so the number does not jitter.
 */
@Composable
private fun ElapsedTime(clock: RecordingClock, now: () -> Long, ticking: Boolean) {
    var nowMillis by remember { mutableLongStateOf(now()) }
    if (ticking && !clock.paused) {
        LaunchedEffect(clock) {
            while (true) {
                nowMillis = now()
                // Wake right after the next full second, so the display changes in step with the recorder.
                delay(1000 - clock.elapsedMillis(nowMillis) % 1000 + 5)
            }
        }
    }
    val elapsed = clock.elapsedMillis(nowMillis)
    val color = if (clock.paused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
    Column(
        Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = (if (clock.paused) "Pausiert bei " else "Aufnahmezeit ") + RecordingClock.spoken(elapsed)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            RecordingClock.format(elapsed),
            style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
            color = color,
            maxLines = 1,
        )
    }
}

private enum class ControlKind { RECORD, PAUSE, RESUME, STOP }

/** A round transport button with its name below, like on a recorder: record (red dot in a ring), pause, resume, stop. */
@Composable
private fun RecorderControl(title: String, kind: ControlKind, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (container, content, ring) = when (kind) {
        ControlKind.RECORD -> Triple<Color, Color, Dp?>(Color.Transparent, RecordRed, 3.dp)
        ControlKind.STOP -> Triple<Color, Color, Dp?>(RecordRed, Color.White, null)
        ControlKind.RESUME -> Triple<Color, Color, Dp?>(scheme.primary, scheme.onPrimary, null)
        ControlKind.PAUSE -> Triple<Color, Color, Dp?>(scheme.secondaryContainer, scheme.onSecondaryContainer, 1.5.dp)
    }
    val icon: ImageVector? = when (kind) {
        ControlKind.RECORD -> null
        ControlKind.STOP -> AppIcons.Stop
        ControlKind.RESUME -> AppIcons.Play
        ControlKind.PAUSE -> AppIcons.Pause
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        modifier = Modifier.widthIn(min = 88.dp),
    ) {
        Column(
            Modifier.padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val alpha = if (enabled) 1f else 0.38f
            Box(
                Modifier
                    .size(64.dp)
                    .then(if (ring != null) Modifier.border(ring, scheme.outline.copy(alpha = alpha), CircleShape) else Modifier)
                    .background(container.copy(alpha = container.alpha * alpha), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) Icon(icon, contentDescription = null, tint = content.copy(alpha = alpha), modifier = Modifier.size(30.dp))
                else Box(Modifier.size(46.dp).background(RecordRed.copy(alpha = alpha), CircleShape))
            }
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurface.copy(alpha = alpha),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Battery symbol with fill level, a bolt while charging, red when low, and the percentage next to it. */
@Composable
internal fun BatteryBadge(battery: RecorderBattery?) {
    val description = battery?.text ?: "Akku unbekannt"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        BatteryIcon(battery)
        Spacer(Modifier.width(6.dp))
        Text(battery?.let { "${it.percent} %" } ?: "–", style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun BatteryIcon(battery: RecorderBattery?) {
    val outline = MaterialTheme.colorScheme.onSurfaceVariant
    val fill = when {
        battery == null -> Color.Transparent
        battery.low -> MaterialTheme.colorScheme.error
        battery.charging -> Color(0xFF2E9D57)
        else -> MaterialTheme.colorScheme.primary
    }
    val bolt = MaterialTheme.colorScheme.surface
    Canvas(Modifier.size(width = 34.dp, height = 18.dp)) {
        val stroke = 1.6.dp.toPx()
        val nub = 3.dp.toPx()
        val body = Size(size.width - nub - stroke, size.height - stroke)
        val corner = CornerRadius(4.dp.toPx())
        drawRoundRect(outline, topLeft = Offset(stroke / 2, stroke / 2), size = body, cornerRadius = corner, style = Stroke(stroke))
        drawRoundRect(
            outline,
            topLeft = Offset(body.width + stroke / 2, size.height * 0.3f),
            size = Size(nub, size.height * 0.4f),
            cornerRadius = CornerRadius(1.5.dp.toPx()),
        )
        if (battery != null) {
            val inset = stroke + 1.5.dp.toPx()
            val full = body.width - 2 * inset + stroke
            val level = (battery.percent.coerceIn(0, 100) / 100f).coerceAtLeast(0.06f)
            drawRoundRect(
                fill,
                topLeft = Offset(inset, inset),
                size = Size(full * level, size.height - 2 * inset),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            if (battery.charging) {
                val cx = body.width / 2 + stroke / 2
                val h = size.height
                val path = Path().apply {
                    moveTo(cx + h * 0.08f, h * 0.12f)
                    lineTo(cx - h * 0.22f, h * 0.56f)
                    lineTo(cx - h * 0.02f, h * 0.56f)
                    lineTo(cx - h * 0.1f, h * 0.88f)
                    lineTo(cx + h * 0.22f, h * 0.42f)
                    lineTo(cx + h * 0.02f, h * 0.42f)
                    close()
                }
                drawPath(path, bolt)
                drawPath(path, outline, style = Stroke(0.8.dp.toPx()))
            }
        }
    }
}
