package de.offscribe.core.export

import de.offscribe.core.asr.TranscriptSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TranscriptExportTest {
    private val pieces = listOf(
        TranscriptSegment(1.5, 4.0, "Hallo zusammen."),
        TranscriptSegment(4.0, 4.0, "   "),
        TranscriptSegment(65.25, 65.3, "Kurz <und> & knapp."),
        TranscriptSegment(3700.0, 3702.5, "Zwei\n\nZeilen"),
    )
    private val doc = ExportDocument("Teamrunde", "08.12.2026, 10:00", pieces, listOf("Anna", null, "S2", null))

    @Test
    fun text() {
        assertEquals(
            "Teamrunde\n08.12.2026, 10:00\n\n[0:01] Anna: Hallo zusammen.\n[1:05] S2: Kurz <und> & knapp.\n[1:01:40] Zwei Zeilen\n",
            TranscriptExport.text(doc),
        )
        val noSpeakers = ExportDocument("T", "", pieces.take(1), emptyList())
        assertEquals("T\n\n[0:01] Hallo zusammen.\n", TranscriptExport.render(noSpeakers, ExportFormat.TEXT))
    }

    @Test
    fun srt() {
        assertEquals(
            "1\n00:00:01,500 --> 00:00:04,000\nAnna: Hallo zusammen.\n\n" +
                "2\n00:01:05,250 --> 00:01:05,750\nS2: Kurz <und> & knapp.\n\n" +
                "3\n01:01:40,000 --> 01:01:42,500\nZwei Zeilen\n\n",
            TranscriptExport.srt(doc),
        )
    }

    @Test
    fun vtt() {
        assertEquals(
            "WEBVTT\n\n" +
                "00:00:01.500 --> 00:00:04.000\n<v Anna>Hallo zusammen.\n\n" +
                "00:01:05.250 --> 00:01:05.750\n<v S2>Kurz &lt;und&gt; &amp; knapp.\n\n" +
                "01:01:40.000 --> 01:01:42.500\nZwei Zeilen\n\n",
            TranscriptExport.render(doc, ExportFormat.VTT),
        )
    }

    @Test
    fun lines() {
        val lines = TranscriptExport.lines(doc)
        assertEquals(listOf("0:01", "1:05", "1:01:40"), lines.map { it.timestamp })
        assertEquals(listOf("Anna", "S2", null), lines.map { it.speaker })
    }

    @Test
    fun fileNames() {
        assertEquals("Teamrunde 8_12.txt", TranscriptExport.fileName("  Teamrunde   8/12 ", "txt"))
        assertEquals("Transkript.srt", TranscriptExport.fileName("../..", "srt"))
        assertEquals("Müller_ Budget.vtt", TranscriptExport.fileName("Müller: Budget", "vtt"))
        assertEquals("Transkript.pdf", TranscriptExport.fileName("", "pdf"))
        assertEquals(TranscriptExport.MAX_FILE_NAME_LENGTH + 4, TranscriptExport.fileName("x".repeat(200), "txt").length)
    }

    @Test
    fun speakersMustMatchPieces() {
        assertFailsWith<IllegalArgumentException> { ExportDocument("T", "", pieces, listOf("A")) }
    }
}
