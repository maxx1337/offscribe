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
        assertTrue(text.startsWith("Opus-Stream 00001234: 5 Seiten"), text)
        assertTrue("Anderer Stream 00009999: 2 Seiten, 2 Pakete (Größen 9,4)" in text, text)
        assertTrue("|PLAUDMETA|" in text, text)
        assertFalse("55 55" in PlaudFileDetails.describe(header(), OggTestData.opusFile()))
    }

    @Test
    fun notDecryptedYet() {
        assertTrue(PlaudFileDetails.describe(header(), null).endsWith("Ogg: noch nicht entschlüsselt"))
    }
}
