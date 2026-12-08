package de.offscribe.android.security

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.offscribe.core.security.AppLockDelay

/** Covers the whole app while it is locked. Recording and transcription keep running behind it. */
@Composable
fun LockScreen() {
    val activity = LocalContext.current as Activity
    Column(
        modifier = Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            // Swallows every touch the button does not take, so nothing reaches the app underneath.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Offscribe ist gesperrt", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Aufnahmen und Transkription laufen im Hintergrund weiter.",
            style = MaterialTheme.typography.bodyMedium,
        )
        AppLockController.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = { AppLockController.unlock(activity) }, enabled = !AppLockController.authenticatingVisible) {
            Text("Entsperren")
        }
    }
}

/** Setting on the start screen: lock on or off, and after how long in the background. */
@Composable
fun AppLockSettings() {
    val activity = LocalContext.current as Activity
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("App-Sperre", style = MaterialTheme.typography.titleMedium)
                Text("Fingerabdruck, Gesicht oder Gerätecode", style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = AppLockController.enabled,
                onCheckedChange = { on ->
                    if (on) AppLockController.enable(activity, AppLockController.delay) else AppLockController.disable(activity)
                },
            )
        }
        if (AppLockController.enabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (d in AppLockDelay.entries) {
                    FilterChip(
                        selected = AppLockController.delay == d,
                        onClick = { AppLockController.changeDelay(activity, d) },
                        label = { Text(d.label) },
                    )
                }
            }
        }
        AppLockController.message?.takeIf { !AppLockController.locked }?.let { msg ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(msg, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = AppLockController::dismissMessage) { Text("OK") }
            }
        }
    }
}
