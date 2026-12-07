package de.offscribe.core.asr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SegmentPlannerTest {
    @Test
    fun padsByUpToPaddingButOnlyHalfThePause() {
        val p = SegmentPlanner(padding = 100)
        assertNull(p.add(start = 1000, length = 500)) // [1000, 1500)
        // Next segment 60 samples later: each side may take 30.
        assertEquals(SampleRange(900, 1530), p.add(start = 1560, length = 200))
        // Next one 1000 later: full padding.
        assertEquals(SampleRange(1530, 1860), p.add(start = 2760, length = 100))
        assertEquals(SampleRange(2660, 2900), p.finish(totalSamples = 2900)) // end of audio caps the padding
        assertNull(p.finish(totalSamples = 2900))
    }

    @Test
    fun firstSegmentStopsAtZero() {
        val p = SegmentPlanner(padding = 100)
        assertNull(p.add(start = 40, length = 10))
        assertEquals(SampleRange(0, 150), p.finish(totalSamples = 10_000))
    }

    @Test
    fun adjacentSegmentsGetNoOverlap() {
        val p = SegmentPlanner(padding = 100)
        p.add(start = 0, length = 320_000) // VAD split at max speech length, no pause in between
        assertEquals(SampleRange(0, 320_000), p.add(start = 320_000, length = 1000))
        assertEquals(SampleRange(320_000, 321_000), p.finish(321_000))
    }

    @Test
    fun keepFromFollowsThePendingSegment() {
        val p = SegmentPlanner(padding = 100)
        assertEquals(0L, p.keepFrom)
        p.add(start = 5000, length = 100)
        assertEquals(4900L, p.keepFrom)
        p.add(start = 9000, length = 100)
        assertEquals(8900L, p.keepFrom)
        assertEquals(true, p.hasPending)
        p.finish(10_000)
        assertEquals(9100L, p.keepFrom)
        assertEquals(false, p.hasPending)
    }

    @Test
    fun defaultPaddingIsPointThreeSeconds() {
        val p = SegmentPlanner()
        p.add(start = 16_000, length = 16_000)
        assertEquals(SampleRange(16_000 - 4800, 32_000 + 4800), p.finish(totalSamples = 160_000))
    }

    @Test
    fun rejectsOutOfOrderAndEmptySegments() {
        val p = SegmentPlanner(padding = 10)
        p.add(start = 100, length = 10)
        assertFailsWith<IllegalArgumentException> { p.add(start = 50, length = 10) }
        assertFailsWith<IllegalArgumentException> { p.add(start = 200, length = 0) }
    }

    @Test
    fun formatsTimestampsAndText() {
        assertEquals("0:00", TranscriptFormat.timestamp(0.4))
        assertEquals("2:05", TranscriptFormat.timestamp(125.9))
        assertEquals("1:00:01", TranscriptFormat.timestamp(3601.0))
        val segments = listOf(
            TranscriptSegment(1.0, 3.0, "Hallo zusammen."),
            TranscriptSegment(4.0, 5.0, " "),
            TranscriptSegment(65.0, 70.0, "Los geht's."),
        )
        assertEquals("Hallo zusammen. Los geht's.", TranscriptFormat.plain(segments))
        assertEquals("[0:01] Hallo zusammen.\n[1:05] Los geht's.", TranscriptFormat.withTimestamps(segments))
    }
}
