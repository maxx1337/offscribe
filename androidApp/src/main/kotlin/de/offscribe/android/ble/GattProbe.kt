package de.offscribe.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import de.offscribe.core.diagnostics.GattCharacteristic
import de.offscribe.core.diagnostics.GattReport
import de.offscribe.core.diagnostics.GattService
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout

/**
 * Read-only GATT probe: connect, request MTU 247, discover services, disconnect.
 * It never writes a characteristic or descriptor and never enables notifications,
 * so the recorder's state cannot change.
 */
class GattProbe(private val context: Context) {
    private sealed interface Event {
        data class Connection(val status: Int, val state: Int) : Event
        data class Mtu(val mtu: Int, val status: Int) : Event
        data class Services(val status: Int) : Event
    }

    @SuppressLint("MissingPermission")
    suspend fun probe(address: String): GattReport {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return GattReport(null, emptyList(), "Kein Bluetooth")
        val device = adapter.getRemoteDevice(address)
        val events = Channel<Event>(Channel.UNLIMITED)
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                events.trySend(Event.Connection(status, newState))
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                events.trySend(Event.Mtu(mtu, status))
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                events.trySend(Event.Services(status))
            }
        }
        @Suppress("DEPRECATION") // Deprecated in API 37; the replacement is not available on our minSdk 31.
        val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: return GattReport(null, emptyList(), "Verbindung konnte nicht gestartet werden")
        return try {
            withTimeout(30_000) {
                awaitEvent<Event.Connection>(events) { it.state == BluetoothProfile.STATE_CONNECTED }
                    .also { if (it.status != BluetoothGatt.GATT_SUCCESS) error("Verbindung fehlgeschlagen (Status ${it.status})") }
                var mtu: Int? = null
                if (gatt.requestMtu(247)) {
                    val event = awaitEvent<Event.Mtu>(events) { true }
                    if (event.status == BluetoothGatt.GATT_SUCCESS) mtu = event.mtu
                }
                check(gatt.discoverServices()) { "Dienstsuche konnte nicht starten" }
                val discovered = awaitEvent<Event.Services>(events) { true }
                check(discovered.status == BluetoothGatt.GATT_SUCCESS) { "Dienstsuche fehlgeschlagen (Status ${discovered.status})" }
                GattReport(
                    mtu = mtu,
                    services = gatt.services.map { service ->
                        GattService(
                            uuid = service.uuid.toString(),
                            characteristics = service.characteristics.map { GattCharacteristic(it.uuid.toString(), propertyNames(it.properties)) },
                        )
                    },
                )
            }
        } catch (e: Exception) {
            GattReport(null, emptyList(), e.message ?: e::class.simpleName)
        } finally {
            gatt.disconnect()
            gatt.close()
        }
    }

    private suspend inline fun <reified T : Event> awaitEvent(events: Channel<Event>, accept: (T) -> Boolean): T {
        while (true) {
            when (val event = events.receive()) {
                is Event.Connection -> if (event.state == BluetoothProfile.STATE_DISCONNECTED) {
                    error("Gerät hat die Verbindung getrennt (Status ${event.status})")
                } else if (event is T && accept(event)) return event
                else -> if (event is T && accept(event)) return event
            }
        }
    }

    private fun propertyNames(properties: Int): Set<String> = buildSet {
        if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("writeWithoutResponse")
        if (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
        if (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
    }
}
