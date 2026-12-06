package de.offscribe.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import de.offscribe.core.diagnostics.ScanObservation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class BleUnavailableException(message: String) : Exception(message)

/** Unfiltered BLE scan as a Flow. Callers must hold BLUETOOTH_SCAN (and CONNECT for device names). */
class BleScanner(context: Context) {
    private val manager = context.getSystemService(BluetoothManager::class.java)

    val isEnabled: Boolean get() = manager?.adapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun scan(): Flow<ScanObservation> = callbackFlow {
        val adapter = manager?.adapter ?: throw BleUnavailableException("Dieses Gerät hat kein Bluetooth.")
        if (!adapter.isEnabled) throw BleUnavailableException("Bluetooth ist ausgeschaltet.")
        val scanner = adapter.bluetoothLeScanner ?: throw BleUnavailableException("Bluetooth-Scanner nicht verfügbar.")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toObservation())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toObservation()) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(BleUnavailableException("Bluetooth-Scan fehlgeschlagen (Code $errorCode)."))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (_: IllegalStateException) {
                // Bluetooth was switched off meanwhile; the scan is gone anyway.
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun ScanResult.toObservation(): ScanObservation {
        val record = scanRecord
        val manufacturer = buildMap {
            val data = record?.manufacturerSpecificData ?: return@buildMap
            for (i in 0 until data.size()) put(data.keyAt(i), data.valueAt(i).copyOf())
        }
        return ScanObservation(
            deviceId = device.address,
            name = record?.deviceName ?: runCatching { device.name }.getOrNull(),
            rssi = rssi,
            manufacturerData = manufacturer,
            serviceUuids = record?.serviceUuids?.map { it.uuid.toString() } ?: emptyList(),
        )
    }
}
