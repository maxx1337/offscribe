package de.offscribe.android.plaud

import de.offscribe.android.ui.NoticeBanner
import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

private fun Context.hasPermissions() = PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

@Composable
fun PlaudScreen(onOpenRecordings: () -> Unit, onOpenRecording: (String) -> Unit, viewModel: PlaudViewModel = viewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(context.hasPermissions()) }
    var confirmForget by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(viewModel) {
        viewModel.screenShown()
        // Rotation recreates the activity: that is not leaving the screen.
        onDispose { if ((context as? android.app.Activity)?.isChangingConfigurations != true) viewModel.screenLeft() }
    }
    LaunchedEffect(state.openRecording) {
        val id = state.openRecording ?: return@LaunchedEffect
        viewModel.openHandled()
        onOpenRecording(id)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.all { it }
        if (granted) viewModel.startScan()
    }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (viewModel.bluetoothEnabled) viewModel.startScan()
    }
    fun scan() = when {
        !granted -> permissionLauncher.launch(PERMISSIONS)
        !viewModel.bluetoothEnabled -> enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        else -> viewModel.startScan()
    }

    val loginFor = state.loginFor
    if (loginFor != null) {
        BackHandler { viewModel.cancelLogin() }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = viewModel::cancelLogin) { Text("Abbrechen") }
                Spacer(Modifier.weight(1f))
                Text("Bei Plaud anmelden", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                "Einmalig: Offscribe holt mit deiner Anmeldung die Signatur für den Rekorder und deinen Schlüssel. " +
                    "Danach braucht die App kein Internet mehr. Es werden keine Aufnahmen übertragen.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            PlaudLoginView(onToken = viewModel::onToken, modifier = Modifier.fillMaxSize())
        }
        return
    }

    details?.let { (title, text) ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text("Dateidetails $title") },
            text = { Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Dateidetails", text))
                    details = null
                }) { Text("Kopieren") }
            },
            dismissButton = { TextButton(onClick = { details = null }) { Text("Schließen") } },
        )
    }

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Plaud-Zugang löschen?") },
            text = {
                val pending = remember { viewModel.undecryptedOriginals() }
                Text(
                    "Signaturen und Schlüssel werden vom Handy gelöscht. Danach ist eine neue Anmeldung bei Plaud nötig. Die Aufnahmen bleiben." +
                        if (pending > 0) " Achtung: $pending Aufnahmen sind noch nicht entschlüsselt und lassen sich danach nicht mehr öffnen." else "",
                )
            },
            confirmButton = { TextButton(onClick = { confirmForget = false; viewModel.forgetAccount() }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Abbrechen") } },
        )
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                "Lädt Aufnahmen per Bluetooth vom Rekorder aufs Handy und transkribiert sie hier. Offscribe löscht nichts " +
                    "auf dem Rekorder. Vorher die Plaud-App schließen und am Rekorder „Sync in idle“ ausschalten. " +
                    "Das Laden läuft auch weiter, wenn du die App verlässt.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        item {
            state.busy?.let { busy ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("  $busy")
                    }
                    state.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                    OutlinedButton(onClick = viewModel::cancel) { Text("Abbrechen") }
                }
            }
            state.error?.let { NoticeBanner(it) }
            state.info?.let { Text(it) }
            state.lost?.takeIf { state.busy == null && state.connected == null }?.let { lost ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::reconnect) { Text("Erneut verbinden mit ${lost.name ?: "Plaud"}") }
                    TextButton(onClick = viewModel::dismiss) { Text("OK") }
                }
            }
        }
        val connected = state.connected
        if (connected == null) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.scanning) {
                        OutlinedButton(onClick = viewModel::stopScan) { Text("Suche stoppen") }
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Button(onClick = ::scan, enabled = state.busy == null) { Text(if (granted) "Rekorder suchen" else "Bluetooth erlauben und suchen") }
                    }
                }
                if (!state.scanning && state.recorders.isEmpty()) Text("Noch kein Rekorder gefunden. Rekorder aufwecken (Taste drücken).", style = MaterialTheme.typography.bodySmall)
            }
            items(state.recorders, key = { it.address }) { r ->
                Card(Modifier.fillMaxWidth().clickable(enabled = state.busy == null) { viewModel.select(r) }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(r.name ?: "Plaud-Rekorder", style = MaterialTheme.typography.titleMedium)
                        Text("Seriennummer …${r.advertisement.serial.takeLast(4)} · Protokoll ${r.advertisement.protocolVersion} · ${r.rssi} dBm", style = MaterialTheme.typography.bodySmall)
                        Text(
                            if (r.advertisement.serial in state.setUpSerials) "Eingerichtet: tippen zum Verbinden" else "Tippen zum Einrichten (einmalig mit Plaud-Login)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (state.setUpSerials.isNotEmpty()) {
                item { TextButton(onClick = { confirmForget = true }) { Text("Plaud-Zugang vom Handy löschen") } }
            }
        } else {
            val idle = state.busy == null && !state.refreshing
            item {
                Text("Verbunden: ${connected.name ?: "Plaud-Rekorder"}", style = MaterialTheme.typography.titleMedium)
                state.status.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (state.recorderRecording) {
                    Text("● Rekorder nimmt gerade auf", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::downloadAll, enabled = idle) { Text("Neue Aufnahmen laden") }
                    OutlinedButton(onClick = viewModel::disconnect) { Text("Trennen") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = viewModel::refresh, enabled = idle) { Text("Liste aktualisieren") }
                    if (state.refreshing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                if (state.selected.isNotEmpty()) {
                    Button(onClick = viewModel::downloadSelected, enabled = idle) { Text("Auswahl laden (${state.selected.size})") }
                } else if (state.rows.orEmpty().any { !it.complete && it.recording.sizeBytes > 0 }) {
                    Text("Haken setzen, um nur einzelne Aufnahmen zu laden.", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = onOpenRecordings) { Text("Zur Aufnahmeliste") }
            }
            val rows = state.rows.orEmpty()
            if (rows.isEmpty()) item { Text("Keine Aufnahmen auf dem Rekorder.") }
            items(rows, key = { it.recording.sessionId }) { row ->
                PlaudRecordingCard(
                    row,
                    selected = row.recording.sessionId in state.selected,
                    idle = idle,
                    onToggle = { viewModel.toggle(row.recording.sessionId) },
                    onPlay = { viewModel.downloadAndPlay(row) },
                    onDetails = {
                        scope.launch {
                            val text = viewModel.fileDetails(row) ?: "Die Aufnahme ist nicht auf dem Handy."
                            details = formatStart(row.recording.sessionId) to text
                        }
                    },
                )
            }
        }
        if (state.reports.isNotEmpty()) item { ReportLog(state.reports, viewModel::reportsText) }
        item { Spacer(Modifier.padding(16.dp)) }
    }
}

/**
 * What the recorder sent on its own (battery, status), newest first. Helps to learn how the recorder reports a
 * started recording; "Kopieren" puts the lines on the clipboard for a bug report.
 */
@Composable
private fun ReportLog(lines: List<String>, text: () -> String) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { open = !open }) { Text(if (open) "Meldungen des Rekorders ausblenden" else "Meldungen des Rekorders (${lines.size})") }
            if (open) TextButton(onClick = { 
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Plaud-Meldungen", text()))
             }) { Text("Kopieren") }
        }
        if (open) lines.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** One recording on the recorder: tick to select it for "Auswahl laden", or load and play just this one. */
@Composable
internal fun PlaudRecordingCard(
    row: DeviceRecordingRow,
    selected: Boolean,
    idle: Boolean,
    onToggle: () -> Unit,
    onPlay: () -> Unit,
    onDetails: () -> Unit = {},
) {
    val title = formatStart(row.recording.sessionId)
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (row.complete || row.recording.sizeBytes <= 0) {
                Spacer(Modifier.size(48.dp))
            } else {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggle() },
                    enabled = idle,
                    modifier = Modifier.semantics { contentDescription = "$title auswählen" },
                )
            }
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                val status = when {
                    row.complete -> "auf dem Handy"
                    row.onPhone > 0 -> "teilweise geladen (${row.onPhone * 100 / row.recording.sizeBytes.coerceAtLeast(1)} %)"
                    else -> "neu"
                }
                Text("${formatSize(row.recording.sizeBytes)} · $status", style = MaterialTheme.typography.bodySmall)
                // The two list bytes whose meaning is unconfirmed (docs/plaud-protokoll.md), shown to compare recordings
                // with and without marks on the device.
                Text(
                    "Zusatzbytes %02X %02X".format(row.recording.attribute and 0xFF, row.recording.scene and 0xFF),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Header and Ogg streams of the downloaded file, to find where the recorder stores marks.
                if (row.complete) {
                    Text(
                        "Dateidetails",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClickLabel = "Dateidetails zeigen", onClick = onDetails).padding(vertical = 4.dp),
                    )
                }
            }
            if (row.recording.sizeBytes > 0) {
                TextButton(onClick = onPlay, enabled = idle) { Text(if (row.playableId != null) "Abspielen" else "Laden und abspielen") }
            }
        }
    }
}

private val START = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

private fun formatStart(sessionId: Long) = START.format(Instant.ofEpochSecond(sessionId).atZone(ZoneId.systemDefault()))

private fun formatSize(bytes: Long) = if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1e6) else "${bytes / 1000} kB"
