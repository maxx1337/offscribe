package de.offscribe.android.asr

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.ImportSource
import de.offscribe.core.asr.ModelInstaller
import de.offscribe.core.asr.TranscriptFormat
import de.offscribe.core.audio.WavReader
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Long recordings: bundled Silero VAD + resampling + FastConformer, and decoding with MediaCodec.
 * Needs the speech model in the test assets: `scripts/fetch-asr-model.sh --test` (CI does this).
 */
@RunWith(AndroidJUnit4::class)
class LongFormTranscriberTest {
    companion object {
        private const val SENTENCE = "Alles hat ein Ende, nur die Wurst hat zwei."
        private val model = AsrModelSpec.FASTCONFORMER_DE
        private lateinit var modelDir: File

        @BeforeClass
        @JvmStatic
        fun installModel() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val testAssets = instrumentation.context.assets
            modelDir = File(instrumentation.targetContext.cacheDir, "longform-models/${model.id}")
            modelDir.parentFile!!.mkdirs()
            val sources = model.files.map { f -> ImportSource(f.name) { testAssets.open("${model.id}/${f.name}") } }
            ModelInstaller.install(model, sources, modelDir)
        }

        @AfterClass
        @JvmStatic
        fun deleteModel() {
            modelDir.parentFile!!.deleteRecursively()
        }

        /** Letters only, lower case: VAD may split the sentence at its comma, which changes punctuation. */
        private fun words(text: String) = text.lowercase().replace(Regex("[^a-zäöüß ]"), " ").split(" ").filter { it.isNotEmpty() }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun clipBytes() = instrumentation.context.assets.open("${model.id}/de.wav").use { it.readBytes() }

    @Test
    fun transcribesRepeatedClipWithPausesPieceByPiece() {
        val clip = WavReader.read(clipBytes()) // 22.05 kHz, ~3 s
        val pause = FloatArray(clip.sampleRate * 3 / 2)
        val repeats = 8
        var audio = FloatArray(clip.sampleRate) // 1 s silence first
        repeat(repeats) { audio += clip.samples + pause }

        val seen = mutableListOf<Double>()
        val segments = SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
            LongFormTranscriber(instrumentation.targetContext.assets, stt) { seen += it.startSeconds }.use { t ->
                var pos = 0
                while (pos < audio.size) { // odd chunk size on purpose
                    val n = minOf(3001, audio.size - pos)
                    t.accept(audio.copyOfRange(pos, pos + n), clip.sampleRate)
                    pos += n
                }
                t.finish().also {
                    assertEquals(audio.size.toDouble() / clip.sampleRate, t.seconds, 0.01)
                }
            }
        }
        println("long-form: ${TranscriptFormat.withTimestamps(segments)}")
        assertEquals(seen, segments.map { it.startSeconds })
        assertTrue("pieces: ${segments.size}", segments.size in repeats..2 * repeats)
        assertTrue(segments.zipWithNext().all { (a, b) -> a.endSeconds <= b.startSeconds })
        assertEquals(List(repeats) { words(SENTENCE) }.flatten(), words(TranscriptFormat.plain(segments)))
    }

    @Test
    fun decodesFileAndTranscribes() {
        val file = File(instrumentation.targetContext.cacheDir, "de.wav").apply { writeBytes(clipBytes()) }
        try {
            val rates = mutableSetOf<Int>()
            val segments = SpeechToText(model, modelDir.absolutePath, numThreads = 2).use { stt ->
                LongFormTranscriber(instrumentation.targetContext.assets, stt).use { t ->
                    AudioDecoder.decode(instrumentation.targetContext, Uri.fromFile(file)) { samples, rate ->
                        rates += rate
                        t.accept(samples, rate)
                    }
                    t.finish()
                }
            }
            assertEquals(setOf(22050), rates)
            assertEquals(words(SENTENCE), words(TranscriptFormat.plain(segments)))
        } finally {
            file.delete()
        }
    }
}
