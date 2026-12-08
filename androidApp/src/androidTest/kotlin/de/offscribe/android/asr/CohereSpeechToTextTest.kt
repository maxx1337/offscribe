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
 * Cohere Transcribe 2 Nano (E-022) with the native sherpa-onnx library: the 4-bit weights need onnxruntime's
 * MatMulNBits, which only a device or emulator run can show. Needs `scripts/fetch-asr-model.sh --test` (CI does this).
 */
@RunWith(AndroidJUnit4::class)
class CohereSpeechToTextTest {
    companion object {
        private val model = AsrModelSpec.COHERE_NANO_DE
        private lateinit var modelDir: File

        @BeforeClass
        @JvmStatic
        fun installModel() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val testAssets = instrumentation.context.assets
            modelDir = File(instrumentation.targetContext.cacheDir, "models-cohere/${model.id}")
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

    /** The clip lies in the FastConformer folder of the test assets. */
    private fun testClip() = InstrumentationRegistry.getInstrumentation().context.assets
        .open("${AsrModelSpec.FASTCONFORMER_DE.id}/de.wav").use { WavReader.read(it.readBytes()) }

    @Test
    fun modelFilesMatchTheirHashes() {
        assertEquals(ModelCheck.Ready, ModelInstaller.check(model, modelDir))
    }

    @Test
    fun transcribesGermanClip() {
        // Expected text: output of sherpa-onnx 1.13.4 and 2.0.3 (Python) for the same model and clip.
        SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
            assertEquals("Alles hat ein Ende, nur die Wurst hat zwei.", stt.transcribe(testClip()))
            assertEquals("Alles hat ein Ende, nur die Wurst hat zwei.", stt.transcribe(testClip()))
            assertTrue(stt.transcribe(PcmAudio(FloatArray(16000 * 2), 16000)).isEmpty())
        }
    }
}
