package de.offscribe.core.audio

import de.offscribe.core.testing.OggTestData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaudFileDetailsTest {
    private fun header(): ByteArray = ByteArray(512).also { h ->
        "PLAUD.AI".encodeToByteArray().copyInto(h)
        h[8] = 1; h[10] = 0; h[11] = 2
        h[20] = 0x2A; h[100] = 0x07; h[200] = 0x10
        // The wrapped key is never shown.
        for (i in 256 until 512) h[i] = 0x55
    }

    @Test
    fun showsOnlyUnknownNonZeroHeaderBytes() {
        assertEquals("Kopf: 014=2A 064=07 0C8=10", PlaudFileDetails.headerLine(header()))
        val empty = ByteArray(512).also { "PLAUD.AI".encodeToByteArray().copyInto(it) }
        assertEquals("Kopf: unbekannte Felder alle 0", PlaudFileDetails.headerLine(empty))
    }

    @Test
    fun describesTheExtraStreamAndTheOpusComments() {
        val text = PlaudFileDetails.oggLines(OggTestData.opusFile(frames = 60))
        assertTrue(text.startsWith("Opus-Stream 00001234: 5 Seiten; 1 Kanal/Kanäle, Eingangsrate 16000 Hz"), text)
        assertTrue("Anderer Stream 00009999: 2 Seiten, 2 Pakete" in text, text)
        assertTrue("Pakete ab 2: 0 nicht 0, 1 nur 0" in text, text)
        assertFalse("55 55" in PlaudFileDetails.describe(header(), OggTestData.opusFile()))
    }

    /** Like the files seen on the device: a 300-byte first packet, then one 23-byte packet per page, mostly zero. */
    @Test
    fun listsOnlyExtraPacketsThatAreNotZero() {
        val first = "PLAUD.AI".encodeToByteArray() + ByteArray(292).also { it[40] = 3 }
        val marked = ByteArray(23).also { it[0] = 1; it[4] = 0x10 }
        val pages = listOf(OggTestData.page(0x3EA, 0, 0, 0x02, first)) +
            (1..5).map { i -> OggTestData.page(0x3EA, i.toLong(), i * 960L, 0, if (i == 3) marked else ByteArray(23)) }
        val text = PlaudFileDetails.oggLines(pages.fold(ByteArray(0)) { acc, p -> acc + p })
        assertTrue("Paket 1 (300 Byte), nicht 0: 030=03" in text, text)
        assertTrue("Pakete ab 2: 1 nicht 0, 4 nur 0" in text, text)
        assertTrue("Paket 4 (Granule 2880, 23 Byte): 01 00 00 00 10" in text, text)
    }

    @Test
    fun notDecryptedYet() {
        assertTrue(PlaudFileDetails.describe(header(), null).endsWith("Ogg: noch nicht entschlüsselt"))
    }
}
