package de.offscribe.android.plaud

import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * "Automatisch übertragen" (E-025): switching on shows Android's companion-device dialog for the connected recorder;
 * after that Android reports the recorder in range and Offscribe connects and loads new recordings on its own.
 */
@Composable
internal fun PlaudAutoSyncCard(state: PlaudState, viewModel: PlaudViewModel) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            viewModel.autoSyncAssociated(associatedAddress(result.data))
        } else {
            viewModel.autoSyncFailed("im Dialog abgebrochen.")
        }
    }
    fun switchOn() {
        val request = viewModel.autoSyncRequest() ?: return
        val manager = context.getSystemService(CompanionDeviceManager::class.java)
        if (manager == null) {
            viewModel.autoSyncFailed("Dieses Handy unterstützt keine Begleitgeräte.")
            return
        }
        manager.associate(
            request,
            object : CompanionDeviceManager.Callback() {
                // Called on all versions (API 33+ through onAssociationPending's default).
                @Deprecated("Replaced by onAssociationPending in API 33")
                override fun onDeviceFound(intentSender: IntentSender) {
                    launcher.launch(IntentSenderRequest.Builder(intentSender).build())
                }

                override fun onFailure(error: CharSequence?) {
                    viewModel.autoSyncFailed(error?.toString()?.takeIf { it.isNotBlank() } ?: "Rekorder nicht gefunden. Ist er eingeschaltet?")
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    AutoSyncCardContent(state) { if (it) switchOn() else viewModel.disableAutoSync() }
}

/** The card without the companion-device dialog, also for the screenshot test. */
@Composable
internal fun AutoSyncCardContent(state: PlaudState, onSwitch: (Boolean) -> Unit) {
    val on = state.autoSync != null
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Automatisch übertragen", style = MaterialTheme.typography.titleMedium)
                    state.autoSync?.let { Text(it.name ?: "Plaud-Rekorder", style = MaterialTheme.typography.bodySmall) }
                }
                Switch(
                    checked = on,
                    onCheckedChange = onSwitch,
                    enabled = on || (state.connected != null && state.busy == null),
                    modifier = Modifier.semantics { contentDescription = "Automatisch übertragen" },
                )
            }
            Text(
                if (on) {
                    state.autoStatus ?: "Wartet auf den Rekorder. Sobald er in der Nähe ist, verbindet sich Offscribe und lädt neue Aufnahmen."
                } else {
                    "Neue Aufnahmen laden, sobald der Rekorder in der Nähe ist, ohne die App zu öffnen. Android fragt einmal, " +
                        "ob Offscribe den Rekorder als Begleitgerät nutzen darf. Ältere Aufnahmen bleiben bei „Neue Aufnahmen laden“."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (on) {
                Text(
                    "Offscribe bleibt dann mit dem Rekorder verbunden (Hinweis in der Benachrichtigungsleiste). Die Plaud-App kann " +
                        "sich währenddessen nicht verbinden.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The address of the device the system dialog associated (BLE: a ScanResult in EXTRA_DEVICE), null if missing. */
@Suppress("DEPRECATION") // getParcelableExtra(String): the typed variant needs API 33.
private fun associatedAddress(data: android.content.Intent?): String? {
    val device = data?.getParcelableExtra<android.os.Parcelable>(CompanionDeviceManager.EXTRA_DEVICE)
    return when (device) {
        is android.bluetooth.le.ScanResult -> device.device.address
        is android.bluetooth.BluetoothDevice -> device.address
        else -> null
    }
}
