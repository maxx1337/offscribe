package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RecordingClockTest {
    // session_id 0x6b1a0219 (little-endian 19021a6b), as in the message seen at our own recorder (synthetic here).
    private val session = 0x6b1a0219L
    private val startMillis = session * 1000

    private fun report(command: Int, sessionId: Long = session): DeviceReport {
        val id = byteArrayOf(
            sessionId.toByte(), (sessionId shr 8).toByte(), (sessionId shr 16).toByte(), (sessionId shr 24).toByte(),
        )
        return DeviceReport(command, id + byteArrayOf(0, 4, 0, 0, 0, 1))
    }

    @Test
    fun startUsesSessionIdWhenPlausible() {
        val clock = RecordingClock.next(null, report(20), startMillis + 1_000)!!
        assertEquals(startMillis, clock.anchorMillis)
        assertEquals("0:01", clock.label(startMillis + 1_000))
        assertEquals("1:05", clock.label(startMillis + 65_400))
        assertEquals("1:02:03", clock.label(startMillis + 3_723_000))
    }

    @Test
    fun startFallsBackToPhoneTimeWhenRecorderClockIsOff() {
        val now = startMillis + RecordingClock.MAX_AGE_MILLIS + 1
        assertEquals(now, RecordingClock.start(session, now).anchorMillis)
        val early = startMillis - 60_000
        assertEquals(early, RecordingClock.start(session, early).anchorMillis)
        // A little ahead (clocks a few seconds apart) counts from now, never negative.
        val slightlyEarly = startMillis - 2_000
        assertEquals(slightlyEarly, RecordingClock.start(session, slightlyEarly).anchorMillis)
        assertEquals("0:00", RecordingClock.start(session, slightlyEarly).label(slightlyEarly))
    }

    @Test
    fun pauseFreezesAndResumeContinues() {
        var clock = RecordingClock.next(null, report(20), startMillis)
        clock = RecordingClock.next(clock, report(21), startMillis + 10_000)
        assertTrue(clock!!.paused)
        assertEquals("0:10", clock.label(startMillis + 500_000))
        clock = RecordingClock.next(clock, report(22), startMillis + 70_000)
        assertFalse(clock!!.paused)
        assertEquals(startMillis + 60_000, clock.anchorMillis)
        assertEquals("0:15", clock.label(startMillis + 75_000))
        assertNull(RecordingClock.next(clock, report(23), startMillis + 80_000))
    }

    @Test
    fun resumeRightAfterStartChangesNothing() {
        // Offscribe sends 22 after its own start, like the Plaud app (E-024).
        val clock = RecordingClock.next(null, report(20), startMillis)
        assertEquals(clock, RecordingClock.next(clock, report(22), startMillis + 300))
        assertEquals(clock, RecordingClock.next(clock, report(20), startMillis + 600))
    }

    @Test
    fun pauseWithoutKnownStartCountsFromSessionId() {
        val clock = RecordingClock.next(null, report(21), startMillis + 30_000)!!
        assertTrue(clock.paused)
        assertEquals("0:30", clock.label(startMillis + 90_000))
    }

    @Test
    fun otherMessagesKeepTheClock() {
        val clock = RecordingClock.next(null, report(20), startMillis)
        assertSame(clock, RecordingClock.next(clock, DeviceReport(9, byteArrayOf(0, 80)), startMillis + 5_000))
        assertNull(RecordingClock.next(null, DeviceReport(9, byteArrayOf(0, 80)), startMillis))
    }

    @Test
    fun newSessionStartsNewClock() {
        val first = RecordingClock.next(null, report(20), startMillis)
        val second = RecordingClock.next(first, report(20, session + 600), startMillis + 600_000)!!
        assertEquals(session + 600, second.sessionId)
        assertEquals("0:00", second.label(startMillis + 600_000))
    }

    @Test
    fun spokenText() {
        assertEquals("0 Sekunden", RecordingClock.spoken(0))
        assertEquals("1 Minute, 5 Sekunden", RecordingClock.spoken(65_000))
        assertEquals("1 Stunde, 2 Minuten", RecordingClock.spoken(3_720_000))
        assertEquals("2 Stunden, 1 Sekunde", RecordingClock.spoken(7_201_000))
    }
}
