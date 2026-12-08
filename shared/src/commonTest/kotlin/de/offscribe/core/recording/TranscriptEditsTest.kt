package de.offscribe.core.recording

import de.offscribe.core.asr.TranscriptSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TranscriptEditsTest {
    private val pieces = listOf(TranscriptSegment(0.0, 2.0, "Hallo Wellt."), TranscriptSegment(2.5, 4.0, "Tschüss."))

    @Test
    fun replacesOnlyTheTextOfOnePiece() {
        val edited = TranscriptEdits.replaceText(pieces, 0, "  Hallo\nWelt.  ")
        assertEquals("Hallo Welt.", edited[0].text)
        assertEquals(0.0, edited[0].startSeconds)
        assertEquals(2.0, edited[0].endSeconds)
        assertEquals("Tschüss.", edited[1].text)
        assertTrue(TranscriptEdits.differs(pieces, edited))
        assertFalse(TranscriptEdits.differs(pieces, pieces))
        assertEquals("", TranscriptEdits.replaceText(pieces, 1, "   ")[1].text)
        assertFailsWith<IllegalArgumentException> { TranscriptEdits.replaceText(pieces, 2, "x") }
    }

    @Test
    fun editedTranscriptRoundTripsThroughTheCodec() {
        val edited = TranscriptEdits.replaceText(pieces, 1, "Bis bald.")
        val decoded = TranscriptCodec.decode(TranscriptCodec.encode(edited))
        assertFalse(TranscriptEdits.differs(edited, decoded))
    }

    @Test
    fun titlesAreCleanedAndLimited() {
        assertEquals("Team Meeting", TranscriptEdits.normalizeTitle("  Team \n Meeting "))
        assertNull(TranscriptEdits.normalizeTitle("   "))
        assertNull(TranscriptEdits.normalizeTitle("x".repeat(TranscriptEdits.MAX_TITLE_LENGTH + 1)))
        assertEquals(TranscriptEdits.MAX_TITLE_LENGTH, TranscriptEdits.normalizeTitle("x".repeat(TranscriptEdits.MAX_TITLE_LENGTH))!!.length)
    }

    @Test
    fun renamingKeepsEverythingElse() {
        val info = RecordingInfo("20261207-211530-3fa2", RecordingSource.PLAUD, "Plaud 07.12.2026, 21:15", 1L, "8810ABCDEF012345", 7L)
        val renamed = info.withTitle("Kundengespräch")
        assertEquals("Kundengespräch", renamed.title)
        assertEquals(RecordingInfoCodec.decode(RecordingInfoCodec.encode(renamed)), renamed)
        assertEquals(info.plaudSessionId, renamed.plaudSessionId)
    }
}
