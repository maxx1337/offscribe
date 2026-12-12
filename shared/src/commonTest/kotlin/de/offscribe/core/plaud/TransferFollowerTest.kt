package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TransferFollowerTest {
    private fun TransferFollower.step(
        recording: Boolean = false,
        connected: Boolean = true,
        auto: Boolean = true,
        downloading: Boolean = false,
        finished: Int = 0,
        failed: Boolean = false,
        now: Long = 0,
    ) = update(recording, connected, auto, downloading, finished, failed, now)

    @Test
    fun nothingFollowedShowsNothing() {
        val f = TransferFollower()
        assertEquals(TransferPhase.IDLE, f.step(recording = true))
        assertEquals(TransferPhase.IDLE, f.step(downloading = true))
        assertNull(f.nextCheckMillis())
    }

    @Test
    fun stopWaitsThenFollowsDownloadToDone() {
        val f = TransferFollower()
        f.recordingShown()
        assertEquals(TransferPhase.IDLE, f.step(recording = true, finished = 2))
        assertEquals(TransferPhase.WAITING, f.step(finished = 2, now = 1_000))
        assertEquals(31_000L, f.nextCheckMillis())
        assertEquals(TransferPhase.WAITING, f.step(finished = 2, now = 5_000))
        assertEquals(TransferPhase.TRANSFERRING, f.step(downloading = true, finished = 2, now = 6_000))
        assertNull(f.nextCheckMillis())
        // Longer than the wait: still transferring.
        assertEquals(TransferPhase.TRANSFERRING, f.step(downloading = true, finished = 2, now = 120_000))
        // Download over but not yet counted.
        assertEquals(TransferPhase.TRANSFERRING, f.step(finished = 2, now = 120_500))
        assertEquals(TransferPhase.DONE, f.step(finished = 3, now = 121_000))
        assertEquals(TransferPhase.IDLE, f.step(finished = 3, now = 122_000))
    }

    @Test
    fun failedDownloadIsReported() {
        val f = TransferFollower()
        f.recordingShown()
        f.step(recording = true)
        f.step(now = 0)
        f.step(downloading = true, now = 1)
        assertEquals(TransferPhase.FAILED, f.step(finished = 1, failed = true, now = 2))
    }

    @Test
    fun noDownloadWithinGraceEnds() {
        val f = TransferFollower(graceMillis = 10)
        f.recordingShown()
        f.step(recording = true)
        assertEquals(TransferPhase.WAITING, f.step(now = 100))
        assertEquals(TransferPhase.IDLE, f.step(now = 110))
        assertEquals(TransferPhase.IDLE, f.step(downloading = true, now = 120))
    }

    @Test
    fun withoutAutomaticTransferEndsRightAway() {
        val f = TransferFollower()
        f.recordingShown()
        f.step(recording = true, auto = false)
        assertEquals(TransferPhase.IDLE, f.step(auto = false, now = 1))
    }

    @Test
    fun newRecordingDuringWaitTakesOver() {
        val f = TransferFollower()
        f.recordingShown()
        f.step(recording = true)
        assertEquals(TransferPhase.WAITING, f.step(now = 0))
        assertEquals(TransferPhase.IDLE, f.step(recording = true, now = 5_000))
        // Its stop starts a fresh wait.
        assertEquals(TransferPhase.WAITING, f.step(now = 40_000))
        assertEquals(70_000L, f.nextCheckMillis())
    }

    @Test
    fun lostConnectionIsNoTransfer() {
        val f = TransferFollower()
        f.recordingShown()
        f.step(recording = true)
        assertEquals(TransferPhase.IDLE, f.step(connected = false, now = 1))
        assertEquals(TransferPhase.IDLE, f.step(downloading = true, now = 2))
    }

    @Test
    fun failureThatDropsTheConnectionIsStillReported() {
        val f = TransferFollower()
        f.recordingShown()
        f.step(recording = true)
        f.step(downloading = true, now = 1)
        assertEquals(TransferPhase.TRANSFERRING, f.step(connected = false, now = 2))
        assertEquals(TransferPhase.FAILED, f.step(connected = false, finished = 1, failed = true, now = 3))
    }

    @Test
    fun dismissedActivityIsNotFollowed() {
        val f = TransferFollower()
        f.recordingShown()
        f.step(recording = true)
        f.forget()
        assertEquals(TransferPhase.IDLE, f.step(downloading = true, now = 1))
    }
}
