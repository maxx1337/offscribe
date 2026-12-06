package de.offscribe.core.plaud

/**
 * The raw Bluetooth link to a recorder: GATT service 0x1910, writes to characteristic 0x2BB1,
 * notifications from 0x2BB0. Platform code implements this (CoreBluetooth, Android BLE).
 */
interface PlaudLink {
    /** Largest packet [write] accepts (ATT MTU - 3). The protocol needs at least 104 bytes. */
    val maxWriteLength: Int

    suspend fun write(packet: ByteArray)

    /** Suspends until the next notification arrives. Callers bound it with a timeout. */
    suspend fun receive(): ByteArray

    suspend fun close()

    companion object {
        const val SERVICE_UUID = "00001910-0000-1000-8000-00805f9b34fb"
        const val NOTIFY_UUID = "00002bb0-0000-1000-8000-00805f9b34fb"
        const val WRITE_UUID = "00002bb1-0000-1000-8000-00805f9b34fb"
        const val MIN_WRITE_LENGTH = 104
    }
}
