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
) {
    companion object {
        /**
         * iOS shape: CoreBluetooth reports one manufacturer-data blob (`kCBAdvDataManufacturerData`) that starts
         * with the company ID (two bytes, little-endian). This splits the ID off. A blob shorter than two bytes
         * carries no company ID and is kept under [MALFORMED_COMPANY_ID] so it still shows up in the report.
         */
        fun fromRawManufacturerData(
            deviceId: String,
            name: String?,
            rssi: Int,
            rawManufacturerData: ByteArray?,
            serviceUuids: List<String>,
        ): ScanObservation {
            val manufacturer = when {
                rawManufacturerData == null || rawManufacturerData.isEmpty() -> emptyMap()
                rawManufacturerData.size < 2 -> mapOf(MALFORMED_COMPANY_ID to rawManufacturerData.copyOf())
                else -> {
                    val companyId = (rawManufacturerData[0].toInt() and 0xff) or ((rawManufacturerData[1].toInt() and 0xff) shl 8)
                    mapOf(companyId to rawManufacturerData.copyOfRange(2, rawManufacturerData.size))
                }
            }
            return ScanObservation(deviceId, name, rssi, manufacturer, serviceUuids)
        }

        /** Not a real company ID (those are 16 bit): marks manufacturer data too short to contain one. */
        const val MALFORMED_COMPANY_ID = 0x10000
    }
}

/** Result of a read-only GATT probe: connect, negotiate MTU, list services, disconnect. Nothing is written. */
data class GattReport(
    val mtu: Int?,
    val services: List<GattService>,
    val error: String? = null,
)

data class GattService(val uuid: String, val characteristics: List<GattCharacteristic>)

data class GattCharacteristic(val uuid: String, val properties: Set<String>)
