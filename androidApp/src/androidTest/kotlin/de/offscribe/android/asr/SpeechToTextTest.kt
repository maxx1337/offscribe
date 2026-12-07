package de.offscribe.android.asr

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
        private val model = AsrModel.FASTCONFORMER_DE
        private lateinit var modelDir: File

        /** Copies the model from the test APK to a plain directory, the way the app finds it after `adb push`. */
        @BeforeClass
        @JvmStatic
        fun copyModel() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val testAssets = instrumentation.context.assets
            modelDir = File(instrumentation.targetContext.cacheDir, model.dirName)
            modelDir.mkdirs()
            for (name in model.fileNames) {
                testAssets.open("${model.dirName}/$name").use { input ->
                    File(modelDir, name).outputStream().use { input.copyTo(it) }
                }
            }
        }

        @AfterClass
        @JvmStatic
        fun deleteModel() {
            modelDir.deleteRecursively()
        }
    }

    private fun testClip() = InstrumentationRegistry.getInstrumentation().context.assets
        .open("${model.dirName}/de.wav").use { WavReader.read(it.readBytes()) }

    @Test
    fun modelFilesMatchTheirHashes() {
        assertEquals(emptyList<String>(), model.missingFiles(modelDir))
        assertEquals(emptyList<String>(), model.corruptFiles(modelDir))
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
    fun silenceGivesNoText() {
        SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
            val silence = PcmAudio(FloatArray(16000 * 2), 16000)
            assertTrue(stt.transcribe(silence).isEmpty())
        }
    }
}
