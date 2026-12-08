package de.offscribe.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import de.offscribe.core.plaud.PlaudLink
import de.offscribe.core.plaud.PlaudLinkClosedException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class PlaudLinkException(message: String) : Exception(message)

/**
 * [PlaudLink] over Android BLE: GATT service 0x1910, notifications from 0x2BB0, writes to 0x2BB1 ([PA], [OP] in
 * docs/plaud-protokoll.md). MTU 247 is requested; the protocol needs at least 104 bytes per write.
 *
 * Android allows one GATT operation at a time, so writes are serialized and each waits for
 * `onCharacteristicWrite` (Android reports it for writes without response too, as flow control).
 * Notifications are queued without limit; a disconnect fails the waiting [receive].
 */
@SuppressLint("MissingPermission") // Callers hold BLUETOOTH_CONNECT (requested by the Plaud screen).
class AndroidPlaudLink private constructor(
    private val gatt: BluetoothGatt,
    private val events: Channel<Event>,
    private val incoming: Channel<ByteArray>,
    private val writeCharacteristic: BluetoothGattCharacteristic,
    override val maxWriteLength: Int,
) : PlaudLink {
    internal sealed interface Event {
        data class Connection(val status: Int, val state: Int) : Event
        data class Mtu(val mtu: Int, val status: Int) : Event
        data class Services(val status: Int) : Event
        data class DescriptorWritten(val status: Int) : Event
        data class Written(val status: Int) : Event
    }

    private val writeLock = Mutex()
    private val writeType = if (writeCharacteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
    } else {
        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    }
    @Volatile private var closed = false

    override suspend fun write(packet: ByteArray) {
        require(packet.size <= maxWriteLength) { "Packet of ${packet.size} bytes exceeds $maxWriteLength" }
        writeLock.withLock {
            if (closed) throw PlaudLinkClosedException("Verbindung getrennt")
            // Not withTimeout: its exception would look like a cancelled caller.
            val written = withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                // The stack may be busy right after a notification burst; retry briefly.
                var attempts = 0
                while (!startWrite(packet)) {
                    if (++attempts > 20) throw PlaudLinkException("Schreiben an den Rekorder nicht möglich")
                    kotlinx.coroutines.delay(25)
                }
                awaitEvent<Event.Written>()
            }
            if (written == null) {
                // A late confirmation would be taken for the next packet's: the link is unusable now.
                close()
                throw PlaudLinkException("Rekorder bestätigt das Schreiben nicht")
            }
            if (written.status != BluetoothGatt.GATT_SUCCESS) throw PlaudLinkException("Schreiben fehlgeschlagen (Status ${written.status})")
        }
    }

    private fun startWrite(packet: ByteArray): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        gatt.writeCharacteristic(writeCharacteristic, packet, writeType) == BluetoothStatusCodes.SUCCESS
    } else {
        @Suppress("DEPRECATION")
        writeCharacteristic.writeType = writeType
        @Suppress("DEPRECATION")
        writeCharacteristic.value = packet
        @Suppress("DEPRECATION")
        gatt.writeCharacteristic(writeCharacteristic)
    }

    override suspend fun receive(): ByteArray = try {
        incoming.receive()
    } catch (e: kotlinx.coroutines.channels.ClosedReceiveChannelException) {
        throw PlaudLinkClosedException("Verbindung zum Rekorder getrennt")
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
        incoming.close()
        events.close()
    }

    private suspend inline fun <reified T : Event> awaitEvent(): T = awaitEvent(events)

    companion object {
        private val SERVICE: UUID = UUID.fromString(PlaudLink.SERVICE_UUID)
        private val NOTIFY: UUID = UUID.fromString(PlaudLink.NOTIFY_UUID)
        private val WRITE: UUID = UUID.fromString(PlaudLink.WRITE_UUID)
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val WRITE_TIMEOUT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 30_000L

        /** Connects to the recorder at [address] and enables notifications. */
        suspend fun connect(context: Context, address: String): AndroidPlaudLink {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw PlaudLinkException("Dieses Gerät hat kein Bluetooth")
            if (!adapter.isEnabled) throw PlaudLinkException("Bluetooth ist ausgeschaltet")
            val device = adapter.getRemoteDevice(address)
            val events = Channel<Event>(Channel.UNLIMITED)
            val incoming = Channel<ByteArray>(Channel.UNLIMITED)
            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    events.trySend(Event.Connection(status, newState))
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        incoming.close()
                        events.close()
                    }
                }

                override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                    events.trySend(Event.Mtu(mtu, status))
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    events.trySend(Event.Services(status))
                }

                override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                    events.trySend(Event.DescriptorWritten(status))
                }

                override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                    events.trySend(Event.Written(status))
                }

                // API 33+.
                override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                    if (characteristic.uuid == NOTIFY) incoming.trySend(value.copyOf())
                }

                // API 31-32.
                @Deprecated("Replaced in API 33")
                @Suppress("DEPRECATION")
                override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == NOTIFY) {
                        incoming.trySend(characteristic.value?.copyOf() ?: return)
                    }
                }
            }
            @Suppress("DEPRECATION") // The replacement is not available on minSdk 31.
            val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw PlaudLinkException("Verbindung konnte nicht gestartet werden")
            try {
                return withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                    val connected = awaitEvent<Event.Connection>(events)
                    if (connected.status != BluetoothGatt.GATT_SUCCESS || connected.state != BluetoothProfile.STATE_CONNECTED) {
                        throw PlaudLinkException("Verbindung fehlgeschlagen (Status ${connected.status})")
                    }
                    gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    var mtu = 23
                    if (gatt.requestMtu(247)) {
                        val event = awaitEvent<Event.Mtu>(events)
                        if (event.status == BluetoothGatt.GATT_SUCCESS) mtu = event.mtu
                    }
                    if (!gatt.discoverServices()) throw PlaudLinkException("Dienstsuche konnte nicht starten")
                    val discovered = awaitEvent<Event.Services>(events)
                    if (discovered.status != BluetoothGatt.GATT_SUCCESS) throw PlaudLinkException("Dienstsuche fehlgeschlagen (Status ${discovered.status})")
                    val service = gatt.getService(SERVICE) ?: throw PlaudLinkException("Kein Plaud-Dienst (0x1910) gefunden")
                    val notify = service.getCharacteristic(NOTIFY) ?: throw PlaudLinkException("Plaud-Merkmal 0x2BB0 fehlt")
                    val write = service.getCharacteristic(WRITE) ?: throw PlaudLinkException("Plaud-Merkmal 0x2BB1 fehlt")
                    enableNotifications(gatt, notify, events)
                    AndroidPlaudLink(gatt, events, incoming, write, maxWriteLength = mtu - 3)
                } ?: throw PlaudLinkException("Rekorder antwortet nicht (Zeitüberschreitung beim Verbinden)")
            } catch (e: Throwable) {
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
                throw e
            }
        }

        private suspend fun enableNotifications(gatt: BluetoothGatt, notify: BluetoothGattCharacteristic, events: Channel<Event>) {
            if (!gatt.setCharacteristicNotification(notify, true)) throw PlaudLinkException("Benachrichtigungen nicht möglich")
            val cccd = notify.getDescriptor(CCCD) ?: throw PlaudLinkException("Plaud-Merkmal ohne Benachrichtigungs-Deskriptor")
            val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(cccd)
            }
            if (!started) throw PlaudLinkException("Benachrichtigungen konnten nicht eingeschaltet werden")
            val written = awaitEvent<Event.DescriptorWritten>(events)
            if (written.status != BluetoothGatt.GATT_SUCCESS) throw PlaudLinkException("Benachrichtigungen abgelehnt (Status ${written.status})")
        }

        private suspend inline fun <reified T : Event> awaitEvent(events: Channel<Event>): T {
            while (true) {
                val event = try {
                    events.receive()
                } catch (e: kotlinx.coroutines.channels.ClosedReceiveChannelException) {
                    throw PlaudLinkException("Rekorder hat die Verbindung getrennt")
                }
                if (event is Event.Connection && event.state == BluetoothProfile.STATE_DISCONNECTED && T::class != Event.Connection::class) {
                    throw PlaudLinkException("Rekorder hat die Verbindung getrennt (Status ${event.status})")
                }
                if (event is T) return event
            }
        }
    }
}
