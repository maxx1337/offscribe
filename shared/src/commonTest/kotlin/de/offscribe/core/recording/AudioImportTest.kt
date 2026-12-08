package de.offscribe.core.recording

import de.offscribe.core.errors.StorageCheck
import de.offscribe.core.errors.StorageVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AudioImportTest {
    private fun title(name: String?) = AudioImport.title(name, 2026, 12, 8, 13, 5)

    @Test
    fun titleFromFileName() {
        assertEquals("Stadtrat 2026-12-08", title("Stadtrat_2026-12-08.m4a"))
        assertEquals("Sitzung Bauausschuss", title("  Sitzung   Bauausschuss .MP3"))
        assertEquals("Interview", title("/storage/emulated/0/Music/Interview.ogg"))
        assertEquals("Notiz", title("C:\\Users\\x\\Notiz.wav"))
        // Dots inside the name stay; only a short extension at the end goes.
        assertEquals("v1.2 Entwurf", title("v1.2 Entwurf.opus"))
        assertEquals("Ohne Endung", title("Ohne Endung"))
    }

    @Test
    fun titleFallsBackToImportTime() {
        assertEquals("Import 08.12.2026, 13:05", title(null))
        assertEquals("Import 08.12.2026, 13:05", title(""))
        assertEquals("Import 08.12.2026, 13:05", title(".m4a"))
        assertEquals("Import 08.12.2026, 13:05", title("__ .mp3"))
    }

    @Test
    fun longNamesAreCutToAValidTitle() {
        val t = title("a".repeat(300) + ".mp3")
        assertEquals(TranscriptEdits.MAX_TITLE_LENGTH, t.length)
        assertTrue(t.endsWith("…"))
        assertEquals(t, TranscriptEdits.normalizeTitle(t))
    }

    @Test
    fun importedRecordingsRoundTrip() {
        val info = RecordingInfo("20261208-130500-00ab", RecordingSource.IMPORTED, "Stadtrat", 1_796_000_000_000)
        assertEquals(info, RecordingInfoCodec.decode(RecordingInfoCodec.encode(info)))
        assertTrue(RecordingInfoCodec.encode(info).contains("quelle=import"))
    }

    @Test
    fun storageForImports() {
        val hour = 3600.0
        val wav = AudioImport.convertedBytes(hour)
        assertEquals(115_200_000L, wav)
        assertIs<StorageVerdict.Blocked>(StorageCheck.beforeImport(wav + StorageCheck.RESERVE_BYTES - 1, hour))
        assertIs<StorageVerdict.Ok>(StorageCheck.beforeImport(wav + StorageCheck.RESERVE_BYTES, hour))
        // Unknown duration: only the reserve.
        assertIs<StorageVerdict.Ok>(StorageCheck.beforeImport(StorageCheck.RESERVE_BYTES, null))
        assertIs<StorageVerdict.Blocked>(StorageCheck.beforeImport(StorageCheck.RESERVE_BYTES - 1, null))
        assertEquals(0L, AudioImport.convertedBytes(-1.0))
    }

    @Test
    fun doneMessages() {
        assertEquals("„Stadtrat“ importiert", AudioImport.doneMessage(1, "Stadtrat", transcribing = false))
        assertEquals("3 Dateien importiert, Transkription läuft", AudioImport.doneMessage(3, "x", transcribing = true))
    }
}
