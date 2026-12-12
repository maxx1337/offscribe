package de.offscribe.core.asr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TranscriptFollowerTest {
    private val pieces = listOf(
        TranscriptSegment(1.0, 3.0, "Hallo."),
        TranscriptSegment(5.0, 8.0, "Wie geht's?"),
        TranscriptSegment(8.0, 9.5, "Gut."),
    )

    @Test
    fun highlightsTheLastStartedPiece() {
        val f = TranscriptFollower(pieces)
        assertEquals(-1, f.indexAt(0.5))
        assertEquals(0, f.indexAt(1.0))
        assertEquals(0, f.indexAt(4.0), "pause keeps the earlier piece")
        assertEquals(1, f.indexAt(5.0))
        assertEquals(2, f.indexAt(8.0))
        assertEquals(2, f.indexAt(100.0))
    }

    @Test
    fun highlightsTheWordBeingSpoken() {
        val f = TranscriptFollower(listOf(TranscriptSegment(1.0, 3.0, "Alles hat ein Ende.", listOf(1.2, 1.6, 2.0, 2.3))))
        assertEquals(-1, f.wordIndexAt(0, 1.1), "before the first word")
        assertEquals(0, f.wordIndexAt(0, 1.2))
        assertEquals(1, f.wordIndexAt(0, 1.9))
        assertEquals(3, f.wordIndexAt(0, 2.9))
        assertEquals(-1, f.wordIndexAt(0, 3.0), "pause after the piece")
        assertEquals(-1, f.wordIndexAt(5, 2.0), "no such piece")
        assertEquals(TimedWord(14, 19, 2.3), f.words(0)[3])
    }

    @Test
    fun emptyTranscriptHasNothingToHighlight() {
        assertEquals(-1, TranscriptFollower(emptyList()).indexAt(3.0))
    }

    @Test
    fun tapStartsShortlyBeforeThePiece() {
        val f = TranscriptFollower(pieces)
        assertEquals(4.7, f.seekTarget(1), 1e-9)
        assertEquals(0.7, f.seekTarget(0), 1e-9)
        assertEquals(0.0, TranscriptFollower(listOf(TranscriptSegment(0.1, 1.0, "x"))).seekTarget(0))
        assertFailsWith<IllegalArgumentException> { f.seekTarget(3) }
    }

    @Test
    fun unsortedPiecesStillWork() {
        val f = TranscriptFollower(pieces.reversed())
        assertEquals(2, f.indexAt(1.5), "piece starting at 1.0 is at index 2 here")
        assertEquals(1, f.indexAt(6.0))
        assertEquals(0, f.indexAt(9.0))
        assertEquals(-1, f.indexAt(0.0))
    }
}
