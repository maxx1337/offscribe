package de.offscribe.core.diagnostics

/**
 * One BLE advertisement as the platform scanner saw it.
 * [manufacturerData] maps company ID to the payload *without* the two ID bytes
 * (Android's `ScanRecord` shape; the iOS scanner splits the ID off before handing it over).
 */
class ScanObservation(
    /** Android MAC address or iOS peripheral UUID; only used to tell devices apart on screen. */
    val deviceId: String,
    val name: String?,
    val rssi: Int,
    val manufacturerData: Map<Int, ByteArray>,
    val serviceUuids: List<String>,
)

/** Result of a read-only GATT probe: connect, negotiate MTU, list services, disconnect. Nothing is written. */
data class GattReport(
    val mtu: Int?,
    val services: List<GattService>,
    val error: String? = null,
)

data class GattService(val uuid: String, val characteristics: List<GattCharacteristic>)

data class GattCharacteristic(val uuid: String, val properties: Set<String>)
