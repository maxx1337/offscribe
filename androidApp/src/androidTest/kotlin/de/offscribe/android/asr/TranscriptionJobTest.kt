package de.offscribe.android.asr

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ImportSource
import de.offscribe.core.asr.ModelInstaller
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.audio.WavReader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The process-wide transcription job behind the foreground service (E-010): runs to the end without a screen,
 * reports pieces as they come, and stops when cancelled. Needs `scripts/fetch-asr-model.sh --test` (CI does this).
 */
@RunWith(AndroidJUnit4::class)
class TranscriptionJobTest {
    companion object {
        private val model = AsrModelSpec.FASTCONFORMER_DE
        private lateinit var modelDir: File

        @BeforeClass
        @JvmStatic
        fun installModel() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val testAssets = instrumentation.context.assets
            modelDir = File(instrumentation.targetContext.cacheDir, "job-models/${model.id}")
            modelDir.parentFile!!.mkdirs()
            val sources = model.files.map { f -> ImportSource(f.name) { testAssets.open("${model.id}/${f.name}") } }
            ModelInstaller.install(model, sources, modelDir)
        }

        @AfterClass
        @JvmStatic
        fun cleanUp() {
            runBlocking { TranscriptionJob.releaseRecognizer() }
            modelDir.parentFile!!.deleteRecursively()
        }

        private fun words(text: String) = text.lowercase().replace(Regex("[^a-zäöüß ]"), " ").split(" ").filter { it.isNotEmpty() }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** The test clip [repeats] times with 1.5 s pauses, as a 16-bit mono WAV file. */
    private fun wavFile(name: String, repeats: Int): File {
        val clip = instrumentation.context.assets.open("${model.id}/de.wav").use { WavReader.read(it.readBytes()) }
        val pause = FloatArray(clip.sampleRate * 3 / 2)
        var audio = FloatArray(0)
        repeat(repeats) { audio += clip.samples + pause }
        val data = ByteBuffer.allocate(audio.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        audio.forEach { data.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.capacity()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(clip.sampleRate); putInt(clip.sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.capacity())
        }
        return File(context.cacheDir, name).apply { writeBytes(header.array() + data.array()) }
    }

    private fun awaitEnd(): TranscriptionJobState = runBlocking {
        withTimeout(240_000) { TranscriptionJob.state.first { it != null && !it.running }!! }
    }

    @Test
    fun runsToTheEndWithoutAScreen() {
        val file = wavFile("job-short.wav", repeats = 3)
        try {
            assertTrue(TranscriptionJob.start(context, model, modelDir, Uri.fromFile(file), "job-short.wav"))
            assertFalse("second start while running", TranscriptionJob.start(context, model, modelDir, Uri.fromFile(file), "x"))
            val end = awaitEnd()
            assertNull(end.error)
            assertNotNull(end.result)
            val result = end.result!!
            println("job: ${TranscriptFormat.withTimestamps(result.segments)}")
            assertEquals("job-short.wav", result.fileName)
            assertEquals(List(3) { words("Alles hat ein Ende, nur die Wurst hat zwei.") }.flatten(), words(result.text))
            assertTrue(end.partial.isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun stopsWhenCancelled() {
        val file = wavFile("job-long.wav", repeats = 40) // ~3 min of audio
        try {
            assertTrue(TranscriptionJob.start(context, model, modelDir, Uri.fromFile(file), "job-long.wav"))
            runBlocking { withTimeout(120_000) { TranscriptionJob.state.first { (it?.partial?.size ?: 0) >= 1 || it?.running == false } } }
            TranscriptionJob.cancel()
            val end = awaitEnd()
            assertNull(end.result)
            assertEquals("Transkription abgebrochen", end.error)
            assertTrue("cancelled early: ${end.partial.size} pieces", end.partial.size < 40)
        } finally {
            file.delete()
        }
    }
}
