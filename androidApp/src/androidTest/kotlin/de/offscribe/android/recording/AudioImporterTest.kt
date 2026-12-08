package de.offscribe.android.recording

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Importing audio files (E-021): a file becomes a 16 kHz mono WAV recording with source "import"; a broken file
 * is reported and leaves nothing behind. Test file: testdata/opus/tone.opus (synthetic).
 */
@RunWith(AndroidJUnit4::class)
class AudioImporterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var store: RecordingStore
    private lateinit var scratch: File

    @Before
    fun setUp() {
        AudioImporter.takeFinished()
        store = RecordingStore(context)
        store.allDirs().forEach { it.deleteRecursively() }
        scratch = File(context.cacheDir, "import-test").apply { deleteRecursively(); mkdirs() }
    }

    @After
    fun tearDown() {
        store.allDirs().forEach { it.deleteRecursively() }
        scratch.deleteRecursively()
        AudioImporter.takeFinished()
    }

    private fun asset(name: String, as_: String = name): File {
        val file = File(scratch, as_)
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private fun runImport(vararg files: File): ImportState {
        assertEquals(files.size, AudioImporter.import(context, files.map { Uri.fromFile(it) }))
        val deadline = System.currentTimeMillis() + 60_000
        while (AudioImporter.isRunning && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertFalse("import did not end", AudioImporter.isRunning)
        return AudioImporter.takeFinished().single()
    }

    @Test
    fun oggBecomesWavRecordingAndBrokenFileIsReported() {
        val broken = File(scratch, "kaputt.mp3").apply { writeText("keine Audiodatei") }
        val ogg = asset("tone.opus", "Stadtrat_2026-12-08.opus")
        val state = runImport(broken, ogg)

        assertEquals(1, state.imported)
        assertEquals(1, state.errors.size)
        assertTrue(state.errors[0], state.errors[0].startsWith("kaputt.mp3: "))
        assertEquals("Stadtrat 2026-12-08", state.lastTitle)

        val recording = store.list().single()
        assertEquals(RecordingSource.IMPORTED, recording.info.source)
        assertEquals("Stadtrat 2026-12-08", recording.info.title)
        assertTrue("${recording.durationSeconds}", recording.durationSeconds > 0.5)
        val wav = File(store.dir(recording.info.id), RecordingFiles.AUDIO)
        val header = ByteArray(Pcm16Wav.HEADER_SIZE)
        RandomAccessFile(wav, "r").use { it.readFully(header) }
        assertEquals(RecordingFiles.PHONE_SAMPLE_RATE, Pcm16Wav.sampleRate(header))
        assertFalse(Pcm16Wav.needsRepair(header, wav.length()))
        // Sources stay; nothing of the import is left in the cache.
        assertTrue(ogg.isFile)
        assertTrue(File(context.cacheDir, "import").listFiles().isNullOrEmpty())
    }
}
