package de.offscribe.android.diagnostics

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.offscribe.core.bytes.toHex
import de.offscribe.core.diagnostics.DeviceDiagnosis
import de.offscribe.core.diagnostics.GattReport
import de.offscribe.core.diagnostics.PlaudDiagnostics
import de.offscribe.core.diagnostics.Verdict

private val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

private fun Context.hasPermissions() = PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

@Composable
fun DiagnosticsScreen(onBack: () -> Unit, viewModel: DiagnosticsViewModel = viewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(context.hasPermissions()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.all { it }
        if (granted) viewModel.startScan()
    }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (viewModel.bluetoothEnabled) viewModel.startScan()
    }

    fun start() {
        when {
            !granted -> permissionLauncher.launch(PERMISSIONS)
            !viewModel.bluetoothEnabled -> enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else -> viewModel.startScan()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("‹ Zurück") }
                Spacer(Modifier.weight(1f))
                Text("Gerätediagnose", style = MaterialTheme.typography.titleLarge)
            }
            Text(
                "Sucht per Bluetooth nach Plaud-Rekordern und zeigt, was sie senden. Die Diagnose liest nur und " +
                    "verändert nichts am Gerät. Rekorder vorher aufwecken und die Plaud-App schließen.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.scanning) {
                    OutlinedButton(onClick = viewModel::stopScan) { Text("Suche stoppen") }
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Button(onClick = ::start) { Text(if (granted) "Suche starten" else "Bluetooth erlauben und suchen") }
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { copyReport(context, viewModel.report()) }) { Text("Bericht kopieren") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = state.showAllDevices, onCheckedChange = viewModel::setShowAll)
                Text("  Alle Bluetooth-Geräte zeigen", style = MaterialTheme.typography.bodyMedium)
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!state.scanning && state.visible.isEmpty() && state.devices.isNotEmpty()) {
                Text("Kein Plaud-Gerät gefunden (${state.devices.size} andere Geräte in der Nähe).")
            }
        }
        items(state.visible, key = { it.observation.deviceId }) { diagnosis ->
            DeviceCard(
                diagnosis = diagnosis,
                gatt = state.gatt[diagnosis.observation.deviceId],
                probing = diagnosis.observation.deviceId in state.probing,
                onProbe = { viewModel.probeServices(diagnosis.observation.deviceId) },
            )
        }
        item { Spacer(Modifier.padding(16.dp)) }
    }
}

@Composable
private fun DeviceCard(diagnosis: DeviceDiagnosis, gatt: GattReport?, probing: Boolean, onProbe: () -> Unit) {
    val color = when (diagnosis.verdict) {
        Verdict.SUPPORTED -> Color(0xFF1B7F3B)
        Verdict.UNVERIFIED_PROTOCOL, Verdict.UNKNOWN_FORMAT -> Color(0xFFB26A00)
        Verdict.NOT_PLAUD -> Color.Gray
    }
    val o = diagnosis.observation
    Card(colors = CardDefaults.cardColors(), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(o.name ?: "(ohne Namen)", style = MaterialTheme.typography.titleMedium)
            Text(diagnosis.verdict.label, color = color, style = MaterialTheme.typography.labelLarge)
            diagnosis.advertisement?.let {
                Text("Seriennummer ${it.serial} · Projekt ${it.project} · Protokoll ${it.protocolVersion}")
            }
            Text("Signal ${o.rssi} dBm · ${o.deviceId}", style = MaterialTheme.typography.bodySmall)
            diagnosis.findings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            o.manufacturerData.forEach { (id, value) ->
                Text("0x${id.toString(16).padStart(4, '0')}: ${value.toHex()}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (diagnosis.verdict != Verdict.NOT_PLAUD) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onProbe, enabled = !probing) { Text("Dienste prüfen") }
                    if (probing) CircularProgressIndicator(Modifier.padding(start = 8.dp).size(20.dp), strokeWidth = 2.dp)
                }
            }
            gatt?.let { report ->
                PlaudDiagnostics.gattFindings(report).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                report.services.forEach { s ->
                    Text("Dienst ${PlaudDiagnostics.shortUuid(s.uuid)}: " + s.characteristics.joinToString { "${PlaudDiagnostics.shortUuid(it.uuid)} ${it.properties.sorted()}" },
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun copyReport(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Offscribe Gerätediagnose", text))
    Toast.makeText(context, "Bericht kopiert (Seriennummer gekürzt)", Toast.LENGTH_SHORT).show()
}
