package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaudAdvertisementTest {
    // Manufacturer data as iOS reports it: company ID 0x005D first, then the Plaud payload.
    private fun advertisement(project: Int = 881, protocol: Int = 20, serial: String = "8810ABCDEF012345"): ByteArray {
        val data = ByteArray(24)
        data[0] = 0x5d; data[1] = 0x00
        data[2] = 2
        data[3] = project.toByte(); data[4] = (project shr 8).toByte()
        data[5] = 4
        data[10] = 8
        serial.chunked(2).forEachIndexed { i, hex -> data[11 + i] = hex.toInt(16).toByte() }
        data[20] = protocol.toByte(); data[21] = (protocol shr 8).toByte()
        return data
    }

    @Test
    fun parsesNotePro() {
        val ad = PlaudAdvertisement.parse(advertisement())!!
        assertEquals(881, ad.project)
        assertEquals("8810ABCDEF012345", ad.serial)
        assertEquals(20, ad.protocolVersion)
        assertEquals(PlaudModel.NOTE_PRO, ad.model)
        assertTrue(ad.usesVerifiedProtocol)
    }

    @Test
    fun reportsUnverifiedProtocolsInsteadOfDroppingThem() {
        // A newer recorder (e.g. the Flow Edition) may use protocol 30; we want to see it in diagnostics.
        val ad = PlaudAdvertisement.parse(advertisement(project = 999, protocol = 30))!!
        assertEquals(30, ad.protocolVersion)
        assertEquals(false, ad.usesVerifiedProtocol)
    }

    @Test
    fun rsaFamilyIsSupportedEcdhIsNot() {
        // Protocol 22 after a firmware update of the Note Pro (2026-12-16): ECC session (E-035).
        val ad22 = PlaudAdvertisement.parse(advertisement(protocol = 22))!!
        assertTrue(ad22.isSupported)
        assertEquals(false, ad22.usesVerifiedProtocol)
        assertTrue(PlaudAdvertisement.isEccSession(22))
        assertEquals(false, PlaudAdvertisement.isRsaSession(22))
        assertTrue(PlaudAdvertisement.isRsaSession(20) && PlaudAdvertisement.isRsaSession(21))
        assertEquals(false, PlaudAdvertisement.isEccSession(30))
        assertTrue(PlaudAdvertisement.parse(advertisement())!!.isSupported)
        assertEquals(false, PlaudAdvertisement.parse(advertisement(protocol = 30))!!.isSupported)
        assertEquals(false, PlaudAdvertisement.parse(advertisement(protocol = 10))!!.isSupported)
    }

    @Test
    fun androidPayloadWithoutCompanyIdCanBeNormalised() {
        val full = advertisement()
        val androidValue = full.copyOfRange(2, full.size)
        assertEquals(PlaudAdvertisement.parse(full), PlaudAdvertisement.parse(PlaudAdvertisement.withCompanyId(0x005D, androidValue)))
    }

    @Test
    fun rejectsForeignOrTruncatedData() {
        assertNull(PlaudAdvertisement.parse(advertisement().copyOf(21)))
        assertNull(PlaudAdvertisement.parse(advertisement().also { it[0] = 0x4c })) // Apple company ID
        assertNull(PlaudAdvertisement.parse(advertisement().also { it[2] = 3 }))
    }

    @Test
    fun modelFromSerialPrefix() {
        assertEquals(PlaudModel.NOTEPIN_S, PlaudModel.fromSerial("8820000000000000"))
        assertEquals(PlaudModel.UNKNOWN, PlaudModel.fromSerial("1230000000000000"))
    }
}
