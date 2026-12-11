package de.offscribe.android.plaud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import de.offscribe.core.plaud.RecorderBattery
import de.offscribe.core.plaud.RecordingMode

/**
 * The connected recorder at a glance: name, battery, what it does right now, recording control (E-024) and the
 * recording mode (E-030).
 */
@Composable
internal fun PlaudRecorderCard(state: PlaudState, viewModel: PlaudViewModel) {
    val connected = state.connected ?: return
    val canControl = state.busy == null && !state.controlling
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(connected.name ?: "Plaud-Rekorder", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            state.recorderPaused -> "Aufnahme pausiert"
                            state.recorderRecording -> "● Nimmt auf"
                            else -> "Verbunden"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.recorderRecording && !state.recorderPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BatteryBadge(state.battery)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!state.recorderRecording) {
                    Button(onClick = viewModel::startRecording, enabled = canControl) { Text("Aufnahme starten") }
                } else {
                    if (state.recorderPaused) {
                        Button(onClick = viewModel::resumeRecording, enabled = canControl && state.recordingSessionId != null) { Text("Fortsetzen") }
                    } else {
                        OutlinedButton(onClick = viewModel::pauseRecording, enabled = canControl && state.recordingSessionId != null) { Text("Pausieren") }
                    }
                    Button(
                        onClick = viewModel::stopRecording,
                        enabled = canControl,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) { Text("Beenden") }
                }
                if (state.controlling) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Text("Aufnahmemodus", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(RecordingMode.PERFORMANCE, RecordingMode.ADAPTIVE, RecordingMode.ENERGY_SAVING).forEach { mode ->
                    FilterChip(
                        selected = state.recordingMode == mode,
                        onClick = { viewModel.setRecordingMode(mode) },
                        enabled = canControl && !state.recorderRecording,
                        label = { Text(mode.label) },
                    )
                }
            }
            Text(
                if (state.recorderRecording) "Den Modus kannst du ändern, wenn keine Aufnahme läuft."
                else "Leistungsmodus: beste Tonqualität. Energiesparmodus: längere Laufzeit. Adaptiv: wählt selbst.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.status.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
