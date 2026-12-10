package de.offscribe.core.audio

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.recording.RecordingMarksCodec
import de.offscribe.core.testing.OggTestData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaudMarksTest {
    /** A mark packet as seen on the device (docs/plaud-protokoll.md), with a synthetic time. */
    private fun mark(millis: Long) = "PTAG".encodeToByteArray() + byteArrayOf(1, 1) +
        byteArrayOf(millis.toByte(), (millis shr 8).toByte(), (millis shr 16).toByte(), (millis shr 24).toByte()) +
        byteArrayOf(0, 0, 0, 3) + ByteArray(9)

    private fun file(vararg marks: Long): ByteArray {
        val pages = arrayListOf(OggTestData.page(0x3E9, 0, 0, 0x02, OggTestData.opusHead(1)))
        pages += OggTestData.page(0x3EA, 0, 0, 0x02, "PLAUD.AI".encodeToByteArray() + ByteArray(292))
        for (i in 1..6) {
            pages += OggTestData.page(0x3E9, i.toLong(), i * 960L, if (i == 6) 0x04 else 0, ByteArray(80) { i.toByte() })
            val packet = marks.getOrNull(i - 2)?.takeIf { i >= 2 }?.let { mark(it) } ?: ByteArray(23)
            pages += OggTestData.page(0x3EA, i.toLong(), i * 960L, if (i == 6) 0x04 else 0, packet)
        }
        return pages.fold(ByteArray(0)) { acc, p -> acc + p }
    }

    @Test
    fun findsMarksInAnyChunking() {
        val ogg = file(11_700, 24_660)
        for (chunk in listOf(1, 7, 100, ogg.size)) {
            val scanner = PlaudMarkScanner()
            ogg.toList().chunked(chunk).forEach { scanner.feed(it.toByteArray()) }
            assertEquals(listOf(11_700L, 24_660L), scanner.marksMillis, "chunk $chunk")
        }
    }

    @Test
    fun noMarksWithoutTags() {
        val scanner = PlaudMarkScanner()
        scanner.feed(file())
        assertEquals(emptyList(), scanner.marksMillis)
        scanner.feed(OggTestData.opusFile())
        assertEquals(emptyList(), scanner.marksMillis)
    }

    @Test
    fun marksBelongToThePieceThatContainsThemOrComesBefore() {
        val pieces = listOf(TranscriptSegment(0.5, 5.0, "a"), TranscriptSegment(6.0, 12.0, "b"), TranscriptSegment(13.0, 20.0, "c"))
        val byPiece = PlaudMarks.byPiece(pieces, listOf(11_700, 12_500, 100, 30_000))
        assertEquals(mapOf(1 to listOf(11_700L, 12_500L), 0 to listOf(100L), 2 to listOf(30_000L)), byPiece)
        assertEquals(listOf(0, 1, 2), PlaudMarks.markedPieces(pieces, listOf(11_700, 12_500, 100, 30_000)))
        assertEquals(emptyMap(), PlaudMarks.byPiece(emptyList(), listOf(1)))
    }

    @Test
    fun codecRoundTrip() {
        assertEquals(listOf(11_700L, 24_660L), RecordingMarksCodec.decodeOrNull(RecordingMarksCodec.encode(listOf(24_660, 11_700))))
        assertEquals(emptyList(), RecordingMarksCodec.decodeOrNull(RecordingMarksCodec.encode(emptyList())))
        assertNull(RecordingMarksCodec.decodeOrNull("11700\n"))
        assertNull(RecordingMarksCodec.decodeOrNull("offscribe-markierungen 1\nx\n"))
    }
}
