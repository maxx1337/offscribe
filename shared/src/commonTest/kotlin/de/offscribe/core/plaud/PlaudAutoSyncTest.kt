package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaudAutoSyncTest {
    private val recorder = AutoSyncRecorder("8810ABCDEF012345", "AA:BB:CC:DD:EE:FF", "PLAUD NOTE", 20, 1_765_000_000L)

    @Test
    fun recorderSurvivesEncoding() {
        assertEquals(recorder, AutoSyncRecorder.decode(recorder.encode()))
        val noName = recorder.copy(name = null, address = "6F1C2D3E-0000-4000-8000-123456789ABC")
        assertEquals(noName, AutoSyncRecorder.decode(noName.encode()))
        // Tabs and line breaks in the name do not break the line.
        assertEquals("A B C", AutoSyncRecorder.decode(recorder.copy(name = "A\tB\nC").encode())?.name)
    }

    @Test
    fun brokenOrForeignValuesMeanOff() {
        assertNull(AutoSyncRecorder.decode(null))
        assertNull(AutoSyncRecorder.decode(""))
        assertNull(AutoSyncRecorder.decode("2\t8810ABCDEF012345\tAA\t20\t1\tx"))
        assertNull(AutoSyncRecorder.decode("1\t8810ABCDEF012345\tAA\tzwanzig\t1\tx"))
        assertNull(AutoSyncRecorder.decode("1\t\tAA\t20\t1\tx"))
    }

    @Test
    fun markIsTheNewestRecordingWhenSwitchedOn() {
        val listing = listOf(DeviceRecording(100, 10, 0, 0), DeviceRecording(300, 10, 0, 0), DeviceRecording(200, 10, 0, 0))
        assertEquals(300, AutoSyncRecorder.newerThan(listing))
        assertEquals(0, AutoSyncRecorder.newerThan(emptyList()))
    }

    @Test
    fun loadsOnlyNewNonEmptyRecordingsNotOnThePhoneOldestFirst() {
        val listing = listOf(
            DeviceRecording(400, 10, 0, 0),
            DeviceRecording(100, 10, 0, 0), // before switching on
            DeviceRecording(300, 0, 0, 0), // empty
            DeviceRecording(350, 10, 0, 0), // already loaded
            DeviceRecording(250, 10, 0, 0),
        )
        assertEquals(listOf(250L, 400L), AutoSyncPolicy.toLoad(listing, newerThan = 200) { it.sessionId == 350L })
    }

    @Test
    fun skipsRecordingsTheUserDeletedOnlyForThatRecorder() {
        val listing = listOf(DeviceRecording(400, 10, 0, 0), DeviceRecording(250, 10, 0, 0))
        val deleted = DeletedPlaudRecordings.EMPTY.adding("8810ABCDEF012345", 250)
        assertEquals(listOf(400L), AutoSyncPolicy.toLoad(listing, 200, "8810ABCDEF012345", deleted) { false })
        assertEquals(listOf(250L, 400L), AutoSyncPolicy.toLoad(listing, 200, "8810FFFFFFFFFFFF", deleted) { false })
    }

    @Test
    fun failuresSpaceOutAttemptsThenPause() {
        val policy = AutoSyncPolicy()
        assertEquals(AutoSyncPolicy.Decision.Connect, policy.decide(0))
        assertEquals(AutoSyncPolicy.Decision.Later(30_000), policy.failed(0, recorderRecording = false))
        assertEquals(AutoSyncPolicy.Decision.Later(30_000), policy.decide(29_999))
        assertEquals(AutoSyncPolicy.Decision.Connect, policy.decide(30_000))
        assertEquals(AutoSyncPolicy.Decision.Later(31_000 + 60_000), policy.failed(31_000, recorderRecording = false))
        repeat(AutoSyncPolicy.MAX_FAILURES - 3) { policy.failed(1_000_000, recorderRecording = false) }
        assertFalse(policy.paused)
        assertEquals(AutoSyncPolicy.Decision.Paused, policy.failed(2_000_000, recorderRecording = false))
        assertTrue(policy.paused)
        assertEquals(AutoSyncPolicy.Decision.Paused, policy.decide(99_000_000))
        policy.resume()
        assertEquals(AutoSyncPolicy.Decision.Connect, policy.decide(99_000_000))
        assertEquals(0, policy.consecutiveFailures)
        repeat(AutoSyncPolicy.MAX_FAILURES) { policy.failed(0, recorderRecording = true) }
        policy.recorderAppeared()
        assertEquals(AutoSyncPolicy.Decision.Connect, policy.decide(0))
    }

    @Test
    fun successResetsTheDelays() {
        val policy = AutoSyncPolicy()
        policy.failed(0, recorderRecording = false)
        policy.failed(0, recorderRecording = false)
        policy.succeeded()
        assertEquals(AutoSyncPolicy.Decision.Later(1_000 + 30_000), policy.failed(1_000, recorderRecording = false))
    }

    @Test
    fun recordingRecorderWaitsAtLeastAMinute() {
        assertEquals(60_000, AutoSyncPolicy.retryDelayMillis(1, recorderRecording = true))
        assertEquals(30_000, AutoSyncPolicy.retryDelayMillis(1, recorderRecording = false))
        assertEquals(600_000, AutoSyncPolicy.retryDelayMillis(20, recorderRecording = true))
    }

    @Test
    fun userDisconnectPausesUntilResume() {
        val policy = AutoSyncPolicy()
        policy.userDisconnected()
        assertEquals(AutoSyncPolicy.Decision.Paused, policy.decide(0))
        // Coming into range again does not undo the user's "Trennen".
        policy.recorderAppeared()
        assertEquals(AutoSyncPolicy.Decision.Paused, policy.decide(0))
        policy.resume()
        assertEquals(AutoSyncPolicy.Decision.Connect, policy.decide(0))
    }
}
