package de.offscribe.core.plaud

import de.offscribe.core.bytes.toHex
import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u8

/**
 * What a Plaud recorder broadcasts in its BLE manufacturer data (company ID 0x005D).
 *
 * [parse] expects the manufacturer data *including* the two company-ID bytes, which is what
 * iOS reports as `kCBAdvDataManufacturerData`. On Android, prepend the ID to the value from
 * `ScanRecord.getManufacturerSpecificData(id)` (see [withCompanyId]).
 */
data class PlaudAdvertisement(
    val project: Int,
    val serial: String,
    val protocolVersion: Int,
) {
    val model: PlaudModel get() = PlaudModel.fromSerial(serial)

    /** Protocol version 20 (RSA-wrapped session) is the only one verified on real hardware so far. */
    val usesVerifiedProtocol: Boolean get() = protocolVersion == PROTOCOL_RSA_SESSION

    companion object {
        const val COMPANY_ID = 0x005D
        const val PROTOCOL_RSA_SESSION = 20
        const val PROTOCOL_ECDH_SESSION = 30

        fun withCompanyId(companyId: Int, value: ByteArray): ByteArray =
            byteArrayOf(companyId.toByte(), (companyId shr 8).toByte()) + value

        /** Returns null for anything that is not a structurally valid Plaud advertisement. */
        fun parse(manufacturerData: ByteArray): PlaudAdvertisement? {
            val d = manufacturerData
            if (d.size < 22) return null
            if (d.u16le(0) != COMPANY_ID) return null
            // Field markers observed on the Note Pro (OpenPlod, plaude-archiver).
            if (d.u8(2) != 2 || d.u8(5) != 4 || d.u8(10) != 8) return null
            return PlaudAdvertisement(
                project = d.u16le(3),
                serial = d.copyOfRange(11, 19).toHex().uppercase(),
                protocolVersion = d.u16le(20),
            )
        }
    }
}
