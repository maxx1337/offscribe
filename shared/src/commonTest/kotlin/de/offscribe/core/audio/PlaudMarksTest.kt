package de.offscribe.core.audio

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.recording.RecordingMarksCodec
import de.offscribe.core.testing.OggTestData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaudMarksTest {
    @Test
    fun findsMarksInAnyChunking() {
        val ogg = OggTestData.withMarks(11_700, 24_660)
        for (chunk in listOf(1, 7, 100, ogg.size)) {
            val scanner = PlaudMarkScanner()
            ogg.toList().chunked(chunk).forEach { scanner.feed(it.toByteArray()) }
            assertEquals(listOf(11_700L, 24_660L), scanner.marksMillis, "chunk $chunk")
        }
    }

    @Test
    fun duplicatesAndAudioPacketsAreNoMarks() {
        val scanner = PlaudMarkScanner()
        scanner.feed(OggTestData.withMarks(5_000, 5_000))
        // "PTAG" at the start of an audio packet is no mark.
        val audio = OggTestData.page(0x3E9, 0, 0, 0x02, OggTestData.opusHead(1)) +
            OggTestData.page(0x3E9, 1, 960, 0x04, OggTestData.markPacket(7_000))
        scanner.feed(audio)
        assertEquals(listOf(5_000L), scanner.marksMillis)
    }

    @Test
    fun noMarksWithoutTags() {
        val scanner = PlaudMarkScanner()
        scanner.feed(OggTestData.withMarks())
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
