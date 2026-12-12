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
import de.offscribe.core.plaud.RecordingMode
import de.offscribe.android.ui.AppIcons
import androidx.compose.ui.semantics.heading
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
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
fun PlaudScreen(onOpenRecording: (String) -> Unit, viewModel: PlaudViewModel = viewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(context.hasPermissions()) }
    var confirmForget by remember { mutableStateOf(false) }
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

    PlaudScreenContent(
        state = state,
        granted = granted,
        actions = PlaudScreenActions(
            scan = ::scan,
            stopScan = viewModel::stopScan,
            select = viewModel::select,
            forget = { confirmForget = true },
            reconnect = viewModel::reconnect,
            dismissLost = viewModel::dismiss,
            cancel = viewModel::cancel,
            downloadAll = viewModel::downloadAll,
            downloadSelected = viewModel::downloadSelected,
            refresh = viewModel::refresh,
            disconnect = viewModel::disconnect,
            toggle = viewModel::toggle,
            play = viewModel::downloadAndPlay,
            setMode = viewModel::setRecordingMode,
            reportsText = viewModel::reportsText,
            recorder = RecorderActions(
                start = viewModel::startRecording,
                pause = viewModel::pauseRecording,
                resume = viewModel::resumeRecording,
                stop = viewModel::stopRecording,
            ),
        ),
        autoSyncCard = { PlaudAutoSyncCard(state, viewModel) },
    )
}

/** What the Plaud screen's buttons do; separate from [PlaudViewModel] so the screenshot test can show the screen. */
internal class PlaudScreenActions(
    val scan: () -> Unit = {},
    val stopScan: () -> Unit = {},
    val select: (FoundRecorder) -> Unit = {},
    val forget: () -> Unit = {},
    val reconnect: () -> Unit = {},
    val dismissLost: () -> Unit = {},
    val cancel: () -> Unit = {},
    val downloadAll: () -> Unit = {},
    val downloadSelected: () -> Unit = {},
    val refresh: () -> Unit = {},
    val disconnect: () -> Unit = {},
    val toggle: (Long) -> Unit = {},
    val play: (DeviceRecordingRow) -> Unit = {},
    val setMode: (RecordingMode) -> Unit = {},
    val reportsText: () -> String = { "" },
    val recorder: RecorderActions = RecorderActions(),
)

private const val HOW_IT_WORKS =
    "Offscribe lädt Aufnahmen per Bluetooth vom Rekorder aufs Handy und transkribiert sie hier. Auf dem Rekorder wird " +
        "nichts gelöscht. Vorher die Plaud-App schließen und am Rekorder „Sync in idle“ ausschalten. Das Laden läuft " +
        "auch weiter, wenn du die App verlässt."

/**
 * The Plaud screen without the view model. Order by what the user needs most (user, 2026-12-12): messages, the
 * recorder with its controls, loading new recordings, the recordings on the recorder, then settings (automatic
 * transfer, recording mode) and last the rarely used things (device details, recorder messages, disconnect).
 */
@Composable
internal fun PlaudScreenContent(
    state: PlaudState,
    granted: Boolean,
    actions: PlaudScreenActions,
    autoSyncCard: @Composable () -> Unit,
    now: () -> Long = System::currentTimeMillis,
    ticking: Boolean = true,
) {
    val connected = state.connected
    val idle = state.busy == null && !state.refreshing
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
    ) {
        // Messages first, only when there is something to say; while not connected also what runs (connecting).
        val showsLost = state.lost != null && state.busy == null && connected == null
        if ((connected == null && state.busy != null) || state.error != null || state.info != null || showsLost) {
            item(key = "notices") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (connected == null && state.busy != null) BusyCard(state, actions.cancel)
                    state.error?.let { NoticeBanner(it) }
                    state.info?.let { NoticeBanner(it, error = false) }
                    state.lost?.takeIf { showsLost }?.let { lost ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = actions.reconnect) { Text("Erneut verbinden mit ${lost.name ?: "Plaud"}") }
                            TextButton(onClick = actions.dismissLost) { Text("OK") }
                        }
                    }
                }
            }
        }
        if (connected != null) {
            item(key = "recorder") { RecorderCardContent(connected.name ?: "Plaud-Rekorder", state, actions.recorder, now, ticking) }
            item(key = "transfer") { TransferCard(state, idle, actions) }
            item(key = "list-header") {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Auf dem Rekorder", Modifier.weight(1f))
                    if (state.refreshing) {
                        CircularProgressIndicator(
                            Modifier.padding(12.dp).size(24.dp).semantics { contentDescription = "Liste wird aktualisiert" },
                            strokeWidth = 2.dp,
                        )
                    } else {
                        IconButton(onClick = actions.refresh, enabled = idle) {
                            Icon(AppIcons.Refresh, contentDescription = "Liste aktualisieren")
                        }
                    }
                }
            }
            val rows = state.rows.orEmpty()
            if (rows.isEmpty()) {
                item(key = "list-empty") {
                    Text("Keine Aufnahmen auf dem Rekorder.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(rows, key = { it.recording.sessionId }) { row ->
                PlaudRecordingCard(
                    row,
                    selected = row.recording.sessionId in state.selected,
                    idle = idle,
                    onToggle = { actions.toggle(row.recording.sessionId) },
                    onPlay = { actions.play(row) },
                )
            }
            if (state.selected.isEmpty() && rows.any { !it.complete && it.recording.sizeBytes > 0 }) {
                item(key = "list-hint") {
                    Text(
                        "Haken setzen, um nur einzelne Aufnahmen zu laden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(key = "settings-header") { SectionTitle("Einstellungen", Modifier.padding(top = 8.dp)) }
            item(key = "auto") { autoSyncCard() }
            item(key = "mode") { RecordingModeCard(state, actions.setMode) }
            item(key = "more") { MoreCard(state, actions) }
            item(key = "how") { HowItWorks() }
        } else {
            item(key = "search") { SearchCard(state, granted, actions) }
            items(state.recorders, key = { it.address }) { r -> FoundRecorderCard(r, state, actions.select) }
            if (state.autoSync != null) item(key = "auto") { autoSyncCard() }
            if (state.setUpSerials.isNotEmpty()) {
                item(key = "forget") { TextButton(onClick = actions.forget) { Text("Plaud-Zugang vom Handy löschen") } }
            }
            if (state.reports.isNotEmpty()) item(key = "reports") { ReportLog(state.reports, actions.reportsText) }
            item(key = "how") { HowItWorks() }
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
private fun HowItWorks() {
    Text(HOW_IT_WORKS, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What runs right now (connecting, loading) with progress and "Abbrechen". */
@Composable
private fun BusyCard(state: PlaudState, cancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(state.busy.orEmpty(), modifier = Modifier.weight(1f))
            TextButton(onClick = cancel) { Text("Abbrechen") }
        }
        state.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
    }
}

/** The main job of the screen: load what is new. Shows the progress instead while loading. */
@Composable
private fun TransferCard(state: PlaudState, idle: Boolean, actions: PlaudScreenActions) {
    // What "Neue Aufnahmen laden" would load: not on the phone, not deleted there (PlaudSync.pending).
    val newCount = state.rows.orEmpty().count { !it.complete && it.recording.sizeBytes > 0 && !it.deleted }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.busy != null) {
                BusyCard(state, actions.cancel)
                return@Column
            }
            if (state.rows != null && newCount == 0 && state.selected.isEmpty()) {
                Text("Alle Aufnahmen sind auf dem Handy.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Button(onClick = actions.downloadAll, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                    Icon(AppIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (newCount) {
                            0 -> "Neue Aufnahmen laden"
                            1 -> "1 neue Aufnahme laden"
                            else -> "$newCount neue Aufnahmen laden"
                        },
                    )
                }
            }
            if (state.selected.isNotEmpty()) {
                FilledTonalButton(onClick = actions.downloadSelected, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                    Text("Auswahl laden (${state.selected.size})")
                }
            }
        }
    }
}

/** Rarely needed: device details, what the recorder sent on its own, disconnecting. */
@Composable
private fun MoreCard(state: PlaudState, actions: PlaudScreenActions) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            if (state.status.isNotEmpty()) {
                TextButton(onClick = { showDetails = !showDetails }) {
                    Text(if (showDetails) "Gerätedetails ausblenden" else "Gerätedetails")
                }
                if (showDetails) {
                    Column(Modifier.padding(horizontal = 12.dp)) {
                        state.status.forEach {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (state.reports.isNotEmpty()) ReportLog(state.reports, actions.reportsText)
            TextButton(onClick = actions.disconnect) { Text("Verbindung trennen") }
        }
    }
}

@Composable
private fun SearchCard(state: PlaudState, granted: Boolean, actions: PlaudScreenActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Rekorder verbinden")
        if (state.scanning) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Suche Rekorder …", modifier = Modifier.weight(1f))
                OutlinedButton(onClick = actions.stopScan) { Text("Stoppen") }
            }
        } else {
            Button(onClick = actions.scan, enabled = state.busy == null, modifier = Modifier.fillMaxWidth()) {
                Text(if (granted) "Rekorder suchen" else "Bluetooth erlauben und suchen")
            }
        }
        if (!state.scanning && state.recorders.isEmpty()) {
            Text(
                "Noch kein Rekorder gefunden. Rekorder aufwecken (Taste drücken).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FoundRecorderCard(r: FoundRecorder, state: PlaudState, select: (FoundRecorder) -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(enabled = state.busy == null) { select(r) }) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(r.name ?: "Plaud-Rekorder", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (r.advertisement.serial in state.setUpSerials) "Eingerichtet: tippen zum Verbinden" else "Tippen zum Einrichten (einmalig mit Plaud-Login)",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Seriennummer …${r.advertisement.serial.takeLast(4)} · Protokoll ${r.advertisement.protocolVersion} · ${r.rssi} dBm",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
                    row.deleted -> "gelöscht, wird nicht automatisch geladen"
                    row.onPhone > 0 -> "teilweise geladen (${row.onPhone * 100 / row.recording.sizeBytes.coerceAtLeast(1)} %)"
                    else -> "neu"
                }
                Text("${formatSize(row.recording.sizeBytes)} · $status", style = MaterialTheme.typography.bodySmall)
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
