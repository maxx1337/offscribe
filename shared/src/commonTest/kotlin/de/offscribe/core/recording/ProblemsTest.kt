package de.offscribe.core.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProblemsTest {
    @Test
    fun recognizesFullStorageFromSystemMessages() {
        for (m in listOf("write failed: ENOSPC (No space left on device)", "No space left on device", "Disk full")) {
            assertEquals(Problem.STORAGE_FULL, Problems.classify(m), m)
        }
        assertEquals(Problem.OUT_OF_MEMORY, Problems.classify("java.lang.OutOfMemoryError: Failed to allocate"))
        assertNull(Problems.classify("Die Audiodatei ist leer"))
        assertNull(Problems.classify(null))
    }

    @Test
    fun describeKeepsOwnMessagesAndTranslatesSystemOnes() {
        assertEquals("Die Audiodatei ist leer", Problems.describe(null, "Die Audiodatei ist leer"))
        assertEquals(Problems.text(Problem.STORAGE_FULL), Problems.describe(null, "ENOSPC"))
        assertEquals(Problems.text(Problem.MICROPHONE_BUSY), Problems.describe(Problem.MICROPHONE_BUSY, "x"))
        assertEquals(Problems.text(Problem.UNKNOWN), Problems.describe(null, " "))
        for (p in Problem.entries) assertTrue(Problems.text(p).isNotBlank())
    }

    @Test
    fun storageRules() {
        val mb = 1024L * 1024
        assertEquals(0, StorageGuard.recordableSeconds(100 * mb))
        assertEquals(StorageVerdict.FULL, StorageGuard.beforeRecording(StorageGuard.RESERVE_BYTES + 30 * StorageGuard.PHONE_BYTES_PER_SECOND))
        assertEquals(StorageVerdict.LOW, StorageGuard.beforeRecording(StorageGuard.RESERVE_BYTES + 600 * StorageGuard.PHONE_BYTES_PER_SECOND))
        assertEquals(StorageVerdict.OK, StorageGuard.beforeRecording(StorageGuard.RESERVE_BYTES + 3600 * StorageGuard.PHONE_BYTES_PER_SECOND))
        assertTrue(StorageGuard.startMessage(StorageGuard.RESERVE_BYTES + 600 * StorageGuard.PHONE_BYTES_PER_SECOND)!!.contains("10 Minuten"))
        assertNull(StorageGuard.startMessage(10_000 * mb))
        assertTrue(StorageGuard.mustStopRecording(StorageGuard.STOP_BYTES - 1))
        assertFalse(StorageGuard.mustStopRecording(StorageGuard.STOP_BYTES))
        assertTrue(StorageGuard.STOP_BYTES < StorageGuard.RESERVE_BYTES)
        assertEquals(StorageVerdict.OK, StorageGuard.beforeDownload(StorageGuard.RESERVE_BYTES + 20 * mb, 10 * mb))
        assertEquals(StorageVerdict.FULL, StorageGuard.beforeDownload(StorageGuard.RESERVE_BYTES + 19 * mb, 10 * mb))
    }

    @Test
    fun transcriptionStatusRoundTripsAndExplains() {
        val failed = TranscriptionStatus(TranscriptionState.FAILED, 1_765_000_000_000, "Zeile 1\nmit\tTab")
        assertEquals(failed, TranscriptionStatusCodec.decode(TranscriptionStatusCodec.encode(failed)))
        val running = TranscriptionStatus(TranscriptionState.RUNNING, 5, null)
        assertEquals(running, TranscriptionStatusCodec.decode(TranscriptionStatusCodec.encode(running)))
        assertNull(running.message(runningNow = true))
        assertEquals(Problems.text(Problem.INTERRUPTED), running.message(runningNow = false))
        assertTrue(failed.message(false)!!.startsWith("Transkription fehlgeschlagen: Zeile 1"))
        assertTrue(TranscriptionStatus(TranscriptionState.CANCELLED, 5, null).message(false)!!.contains("abgebrochen"))
        assertFailsWith<IllegalArgumentException> { TranscriptionStatusCodec.decode("falsch\nzustand=fehler") }
        assertFailsWith<IllegalArgumentException> { TranscriptionStatusCodec.decode("${TranscriptionStatusCodec.HEADER}\nzustand=x\nzeit=1") }
    }
}
