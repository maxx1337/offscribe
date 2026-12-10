package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaudBeaconTest {
    // Synthetic serial, not a real device.
    private val serial = "ABCDEFGHIJKLMNOPQR"

    @Test
    fun uuidIsTheSerialPrefixAsAsciiPlusTheCounter() {
        val uuids = PlaudBeacon.uuids(serial)
        assertEquals(10, uuids.size)
        assertEquals("41424344-4546-4748-494A-4B4C4D4E4F00", uuids[0])
        assertEquals("41424344-4546-4748-494A-4B4C4D4E4F09", uuids[9])
    }

    @Test
    fun onlyTheFirstFifteenCharactersCount() {
        assertEquals(PlaudBeacon.uuids(serial), PlaudBeacon.uuids("ABCDEFGHIJKLMNOXYZ"))
    }

    @Test
    fun shortOrNonAsciiSerialsGiveNothing() {
        assertTrue(PlaudBeacon.uuids("ABCDEFGHIJKLMN").isEmpty())
        assertTrue(PlaudBeacon.uuids("ABCDEFGHIJKLMNÄ").isEmpty())
        assertTrue(PlaudBeacon.uuids("ABCDEFG IJKLMNOP").isEmpty())
    }
}
