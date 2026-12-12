package de.offscribe.android.asr

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ImportSource
import de.offscribe.core.asr.ModelCheck
import de.offscribe.core.asr.ModelInstaller
import de.offscribe.core.audio.PcmAudio
import de.offscribe.core.audio.WavReader
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs the native sherpa-onnx library with the German model on a device or emulator.
 * Needs the model in the test assets: `scripts/fetch-asr-model.sh --test` (CI does this).
 */
@RunWith(AndroidJUnit4::class)
class SpeechToTextTest {
    companion object {
        private val model = AsrModelSpec.FASTCONFORMER_DE
        private lateinit var modelDir: File

        /** Installs the model from the test APK's assets with the same importer the app uses for downloads. */
        @BeforeClass
        @JvmStatic
        fun installModel() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val testAssets = instrumentation.context.assets
            modelDir = File(instrumentation.targetContext.cacheDir, "models/${model.id}")
            modelDir.parentFile!!.mkdirs()
            val sources = model.files.map { f -> ImportSource(f.name) { testAssets.open("${model.id}/${f.name}") } }
            ModelInstaller.install(model, sources, modelDir)
        }

        @AfterClass
        @JvmStatic
        fun deleteModel() {
            modelDir.parentFile!!.deleteRecursively()
        }
    }

    private fun testClip() = InstrumentationRegistry.getInstrumentation().context.assets
        .open("${model.id}/de.wav").use { WavReader.read(it.readBytes()) }

    @Test
    fun modelFilesMatchTheirHashes() {
        assertEquals(ModelCheck.Ready, ModelInstaller.check(model, modelDir))
    }

    @Test
    fun transcribesGermanClip() {
        val audio = testClip()
        assertEquals(22050, audio.sampleRate)
        // Expected text: output of sherpa-onnx 2.0.3 (Python) for the same model and clip, see docs/benchmark.md.
        SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
            assertEquals("Alles hat ein Ende, nur die Wurst hat zwei.", stt.transcribe(audio))
            // A second call on the same recognizer must work too (the app keeps one instance).
            assertEquals("Alles hat ein Ende, nur die Wurst hat zwei.", stt.transcribe(audio))
        }
    }

    @Test
    fun givesTheStartOfEveryWord() {
        // sherpa-onnx 1.13.4 (Python) on the same clip: words start at 0.16, 0.4, … 2.32 s (clip 2.75 s long).
        SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
            val result = stt.transcribeTimed(testClip())
            assertEquals(9, result.wordStarts.size)
            assertEquals(0.16, result.wordStarts.first(), 0.1)
            assertEquals(2.32, result.wordStarts.last(), 0.1)
            assertTrue(result.wordStarts.zipWithNext().all { (a, b) -> a < b })
        }
    }

    @Test
    fun silenceGivesNoText() {
        SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
            val silence = PcmAudio(FloatArray(16000 * 2), 16000)
            assertTrue(stt.transcribe(silence).isEmpty())
        }
    }
}
