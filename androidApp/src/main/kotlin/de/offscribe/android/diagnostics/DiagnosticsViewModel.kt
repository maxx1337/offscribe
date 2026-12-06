package de.offscribe.android.diagnostics

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.BuildConfig
import de.offscribe.android.ble.BleScanner
import de.offscribe.android.ble.GattProbe
import de.offscribe.core.diagnostics.DeviceDiagnosis
import de.offscribe.core.diagnostics.GattReport
import de.offscribe.core.diagnostics.PlaudDiagnostics
import de.offscribe.core.diagnostics.Verdict
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class DiagnosticsState(
    val scanning: Boolean = false,
    val showAllDevices: Boolean = false,
    val devices: Map<String, DeviceDiagnosis> = emptyMap(),
    val gatt: Map<String, GattReport> = emptyMap(),
    val probing: Set<String> = emptySet(),
    val error: String? = null,
) {
    /** Plaud candidates first (best verdict first), then everything else by signal strength. */
    val visible: List<DeviceDiagnosis>
        get() = devices.values
            .filter { showAllDevices || it.verdict != Verdict.NOT_PLAUD }
            .sortedWith(compareBy<DeviceDiagnosis> { it.verdict.ordinal }.thenByDescending { it.observation.rssi })
}

class DiagnosticsViewModel(application: Application) : AndroidViewModel(application) {
    private val scanner = BleScanner(application)
    private val probe = GattProbe(application)
    private val _state = MutableStateFlow(DiagnosticsState())
    val state: StateFlow<DiagnosticsState> = _state.asStateFlow()
    private var scanJob: Job? = null

    val bluetoothEnabled: Boolean get() = scanner.isEnabled

    fun startScan() {
        if (scanJob?.isActive == true) return
        _state.update { it.copy(scanning = true, error = null) }
        scanJob = viewModelScope.launch {
            // Android throttles frequent scans; 30 s is enough to catch a recorder that advertises.
            withTimeoutOrNull(SCAN_DURATION_MS) {
                scanner.scan()
                    .catch { e -> _state.update { it.copy(error = e.message) } }
                    .collect { observation ->
                        val diagnosis = PlaudDiagnostics.diagnose(observation)
                        _state.update { it.copy(devices = it.devices + (observation.deviceId to diagnosis)) }
                    }
            }
            _state.update { it.copy(scanning = false) }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _state.update { it.copy(scanning = false) }
    }

    fun setShowAll(show: Boolean) = _state.update { it.copy(showAllDevices = show) }

    fun probeServices(deviceId: String) {
        if (deviceId in _state.value.probing) return
        stopScan()
        _state.update { it.copy(probing = it.probing + deviceId) }
        viewModelScope.launch {
            val report = probe.probe(deviceId)
            _state.update { it.copy(gatt = it.gatt + (deviceId to report), probing = it.probing - deviceId) }
        }
    }

    fun report(): String {
        val current = _state.value
        val plaudDevices = current.visible.filter { it.verdict != Verdict.NOT_PLAUD }
        return PlaudDiagnostics.report(
            platform = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}",
            appVersion = BuildConfig.VERSION_NAME,
            diagnoses = plaudDevices,
            gatt = current.gatt,
        )
    }

    private companion object {
        const val SCAN_DURATION_MS = 30_000L
    }
}
