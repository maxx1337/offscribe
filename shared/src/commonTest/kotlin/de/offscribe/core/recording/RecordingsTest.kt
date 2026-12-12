package de.offscribe.core.recording

import de.offscribe.core.asr.TranscriptSegment
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordingsTest {
    @Test
    fun idsAreSortableAndValid() {
        val a = RecordingFiles.createId(2026, 12, 7, 9, 5, 3, Random(1))
        val b = RecordingFiles.createId(2026, 12, 7, 21, 15, 30, Random(2))
        assertTrue(a.startsWith("20261207-090503-"))
        assertTrue(RecordingFiles.isValidId(a))
        assertTrue(RecordingFiles.isValidId(b))
        assertTrue(a < b)
    }

    @Test
    fun rejectsIdsThatCouldEscapeTheFolder() {
        for (bad in listOf("", "..", "../x", "20261207-090503-zzzz", "20261207-090503-abcd/..", "a/b")) {
            assertFalse(RecordingFiles.isValidId(bad), bad)
        }
    }

    @Test
    fun phoneTitle() {
        assertEquals("Aufnahme 07.12.2026, 09:05", RecordingTitles.phone(2026, 12, 7, 9, 5))
    }

    @Test
    fun infoRoundTrip() {
        val info = RecordingInfo("20261207-211530-3fa2", RecordingSource.PHONE, "Team\tmeeting \\ Teil 1\nneu", 1_796_000_000_000)
        assertEquals(info, RecordingInfoCodec.decode(RecordingInfoCodec.encode(info)))
    }

    @Test
    fun plaudInfoRoundTrip() {
        val info = RecordingInfo("20261207-211530-3fa2", RecordingSource.PLAUD, RecordingTitles.plaud(2026, 12, 7, 21, 15), 1_765_000_000_000, "8810ABCDEF012345", 1_765_000_000)
        val text = RecordingInfoCodec.encode(info)
        assertEquals(info, RecordingInfoCodec.decode(text))
        assertEquals("Plaud 07.12.2026, 21:15", info.title)
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode(text.replace("plaud-sitzung=1765000000\n", "")) }
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode(text.replace("8810ABCDEF012345", "../x")) }
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode(text.replace("plaud-sitzung=1765000000", "plaud-sitzung=x")) }
        assertFailsWith<IllegalArgumentException> { RecordingInfo("20261207-211530-3fa2", RecordingSource.PLAUD, "x", 5) }
    }

    @Test
    fun infoIgnoresUnknownKeysAndRejectsBrokenFiles() {
        val text = RecordingInfoCodec.encode(RecordingInfo("20261207-211530-3fa2", RecordingSource.PLAUD, "x", 5, "8810ABCDEF012345", 7)) + "spaeter=1\n"
        assertEquals(RecordingSource.PLAUD, RecordingInfoCodec.decode(text).source)
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode("") }
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode(text.replace("quelle=plaud", "quelle=cloud")) }
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode(text.replace("20261207-211530-3fa2", "../../etc")) }
        assertFailsWith<IllegalArgumentException> { RecordingInfoCodec.decode(text.replace("beginn=5", "")) }
    }

    @Test
    fun transcriptRoundTrip() {
        val segments = listOf(
            TranscriptSegment(0.0, 4.25, "Guten Morgen."),
            TranscriptSegment(4.25, 9.5, "Tab\tund\nZeile \\ Ende"),
            TranscriptSegment(9.5, 10.0, ""),
        )
        val decoded = TranscriptCodec.decode(TranscriptCodec.encode(segments))
        assertEquals(segments.map { Triple(it.startSeconds, it.endSeconds, it.text) }, decoded.map { Triple(it.startSeconds, it.endSeconds, it.text) })
    }

    @Test
    fun transcriptKeepsWordTimesAndReadsOldLines() {
        val text = TranscriptCodec.encode(listOf(
            TranscriptSegment(1.5, 3.0, "Hallo du", listOf(1.62, 2.1)),
            TranscriptSegment(4.0, 5.0, "ohne"),
        ))
        assertTrue(text.contains("Hallo du\t120,600\n"))
        val decoded = TranscriptCodec.decode(text)
        assertEquals(listOf(1.62, 2.1), decoded[0].wordStarts.map { kotlin.math.round(it * 1000) / 1000 })
        assertEquals(emptyList(), decoded[1].wordStarts)
        assertEquals("ohne", decoded[1].text)
        assertFailsWith<IllegalArgumentException> { TranscriptCodec.decode("offscribe-transkript 1\n1.0\t2.0\ta\tx\n") }
        assertEquals(listOf(0.5, 2.5), TranscriptSegment(1.0, 3.0, "a b", listOf(1.5, 3.5)).shifted(-1.0).wordStarts)
    }

    @Test
    fun emptyTranscriptAndBrokenFiles() {
        assertEquals(0, TranscriptCodec.decode(TranscriptCodec.encode(emptyList())).size)
        assertFailsWith<IllegalArgumentException> { TranscriptCodec.decode("x") }
        assertFailsWith<IllegalArgumentException> { TranscriptCodec.decode("offscribe-transkript 1\n1.0\t2.0\n") }
        assertFailsWith<IllegalArgumentException> { TranscriptCodec.decode("offscribe-transkript 1\n1.0\t2.0\ta\\x\n") }
    }
}
