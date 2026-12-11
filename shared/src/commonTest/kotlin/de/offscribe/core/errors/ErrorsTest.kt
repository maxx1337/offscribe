package de.offscribe.core.errors

import de.offscribe.core.audio.InvalidAudioException
import de.offscribe.core.plaud.PlaudHandshakeRejected
import de.offscribe.core.plaud.PlaudLinkClosedException
import de.offscribe.core.plaud.PlaudTimeoutException
import de.offscribe.core.recording.TranscriptionOutcome
import de.offscribe.core.recording.TranscriptionStatus
import de.offscribe.core.recording.TranscriptionStatusCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ErrorsTest {
    private val mb = 1024L * 1024

    @Test
    fun recordingNeedsRoomBeyondTheReserve() {
        assertIs<StorageVerdict.Blocked>(StorageCheck.beforeRecording(StorageCheck.RESERVE_BYTES))
        val tight = StorageCheck.beforeRecording(StorageCheck.RESERVE_BYTES + 30 * 60 * StorageCheck.RECORDING_BYTES_PER_SECOND)
        assertIs<StorageVerdict.Ok>(tight)
        assertEquals("Nur noch Platz für etwa 30 Minuten Aufnahme.", tight.warning)
        val plenty = StorageCheck.beforeRecording(10_000 * mb)
        assertIs<StorageVerdict.Ok>(plenty)
        assertNull(plenty.warning)
        assertEquals(0, StorageCheck.recordingMinutesLeft(0))
    }

    @Test
    fun recordingStopsBeforeTheDiskIsFull() {
        assertTrue(StorageCheck.mustStopRecording(StorageCheck.RESERVE_BYTES / 2 - 1))
        assertTrue(!StorageCheck.mustStopRecording(StorageCheck.RESERVE_BYTES))
    }

    @Test
    fun downloadNeedsOriginalAndDecryptedCopy() {
        val pending = 500 * mb
        assertIs<StorageVerdict.Blocked>(StorageCheck.beforeDownload(pending * 2 + StorageCheck.RESERVE_BYTES - 1, pending, pending))
        assertIs<StorageVerdict.Ok>(StorageCheck.beforeDownload(pending * 2 + StorageCheck.RESERVE_BYTES, pending, pending))
        // 90 % already on the phone: the decrypted copy still needs the full size.
        val total = 1000 * mb
        assertIs<StorageVerdict.Blocked>(StorageCheck.beforeDownload(500 * mb, 100 * mb, total))
        assertFailsWith<IllegalArgumentException> { StorageCheck.beforeDownload(0, -1, 0) }
        assertEquals("12 GB", StorageCheck.megabytes(12L * 1024 * mb))
        assertEquals("0 MB", StorageCheck.megabytes(-5))
    }

    @Test
    fun coreExceptionsGetUnderstandableTexts() {
        assertEquals(UserMessages.handshake(2), UserMessages.forCoreException(PlaudHandshakeRejected(2)))
        assertEquals(UserMessages.RECORDER_DISCONNECTED, UserMessages.forCoreException(PlaudLinkClosedException("x")))
        assertTrue(UserMessages.forCoreException(PlaudTimeoutException("x"))!!.startsWith("Der Rekorder antwortet nicht"))
        assertTrue(UserMessages.forCoreException(InvalidAudioException("bad magic"))!!.contains("Original bleibt"))
        assertTrue(UserMessages.forCoreException(InvalidAudioException("bad magic"))!!.endsWith("Technischer Grund: bad magic"))
        assertNull(UserMessages.forCoreException(IllegalStateException("x")))
        assertEquals("Der Rekorder hat die Verbindung abgelehnt (Status 9).", UserMessages.handshake(9))
        assertEquals("Unerwarteter Fehler.", UserMessages.unexpected(" "))
        assertEquals("Unerwarteter Fehler (boom).", UserMessages.unexpected("boom"))
        assertEquals("Schlüssel fehlt. ${UserMessages.RESUME_HINT}", UserMessages.withResumeHint("Schlüssel fehlt"))
        assertEquals(UserMessages.RECORDER_DISCONNECTED, UserMessages.withResumeHint(UserMessages.RECORDER_DISCONNECTED))
        assertEquals("Fertig!", UserMessages.sentence("Fertig! "))
    }

    @Test
    fun transcriptionStatusRoundTripsAndDescribes() {
        for (status in listOf(
            TranscriptionStatus(TranscriptionOutcome.RUNNING, 1, null),
            TranscriptionStatus(TranscriptionOutcome.FAILED, 2, "Zeile 1\nZeile 2\tmit Tab"),
            TranscriptionStatus(TranscriptionOutcome.CANCELLED, 3, null),
        )) {
            assertEquals(status, TranscriptionStatusCodec.decodeOrNull(TranscriptionStatusCodec.encode(status)))
        }
        assertNull(TranscriptionStatusCodec.decodeOrNull("kaputt"))
        assertNull(TranscriptionStatusCodec.decodeOrNull("offscribe-transkription-status 1\nstand=unbekannt\nzeit=1\n"))
        val running = TranscriptionStatus(TranscriptionOutcome.RUNNING, 1, null)
        assertNull(running.describe(jobRunning = true))
        assertTrue(running.describe(jobRunning = false)!!.contains("unterbrochen"))
        assertEquals("Transkription fehlgeschlagen: Modell fehlt", TranscriptionStatus(TranscriptionOutcome.FAILED, 1, "Modell fehlt").describe(false))
    }
}
