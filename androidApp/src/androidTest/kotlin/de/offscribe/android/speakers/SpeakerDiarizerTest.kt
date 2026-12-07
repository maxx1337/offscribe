package de.offscribe.android.speakers

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.offscribe.core.asr.BundledModels
import de.offscribe.core.audio.Resampler
import de.offscribe.core.audio.WavReader
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.cosineSimilarity
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Speaker diarization with the bundled pyannote model and CAM++ on the device (E-013).
 * Needs `scripts/fetch-speaker-model.sh --test` (CAM++) and `scripts/fetch-asr-model.sh --test` (German clip); CI does both.
 * Only one real voice is available as test audio, so the checks are about plumbing and stability, not accuracy
 * (accuracy: docs/benchmark.md).
 */
@RunWith(AndroidJUnit4::class)
class SpeakerDiarizerTest {
    companion object {
        private lateinit var dir: File
        private lateinit var diarizer: SpeakerDiarizer
        private val rate = DiarizationSettings.SAMPLE_RATE

        @BeforeClass
        @JvmStatic
        fun load() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext
            dir = File(app.cacheDir, "speaker-test").apply { mkdirs() }
            val seg = File(dir, BundledModels.PYANNOTE_SEGMENTATION.name)
            app.assets.open("${SpeakerModelLocator.ASSET_DIR}/${seg.name}").use { i -> seg.outputStream().use { i.copyTo(it) } }
            val emb = File(dir, BundledModels.CAMPPLUS_ZH_EN.name)
            instrumentation.context.assets.open("speakers/${emb.name}").use { i -> emb.outputStream().use { i.copyTo(it) } }
            assertEquals(BundledModels.CAMPPLUS_ZH_EN.size, emb.length())
            diarizer = SpeakerDiarizer(SpeakerModels(null, seg.absolutePath, emb.absolutePath), numThreads = 2)
        }

        @AfterClass
        @JvmStatic
        fun release() {
            diarizer.close()
            dir.deleteRecursively()
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** "Alles hat ein Ende, nur die Wurst hat zwei." at 16 kHz (~3 s). */
    private fun clip16k(): FloatArray {
        val wav = WavReader.read(instrumentation.context.assets.open("fastconformer-de-int8/de.wav").use { it.readBytes() })
        val r = Resampler(wav.sampleRate, rate)
        return r.process(wav.samples) + r.flush()
    }

    /** The clip repeated with pauses: one voice, [repeats] turns. */
    private fun repeated(clip: FloatArray, repeats: Int): FloatArray {
        var audio = FloatArray(rate / 2)
        repeat(repeats) { audio += clip + FloatArray(rate * 3 / 2) }
        return audio
    }

    @Test
    fun embeddingsAreStableForTheSameVoice() {
        val clip = clip16k()
        val noise = Random(1)
        val noisy = FloatArray(clip.size) { clip[it] + (noise.nextFloat() - 0.5f) * 0.002f }
        // Played 25 % slower: lower pitch, a crude "other voice".
        val slower = Resampler(rate, rate * 5 / 4).let { it.process(clip) + it.flush() }
        val a = diarizer.embed(clip)
        assertEquals(diarizer.dimension, a.size)
        val same = cosineSimilarity(a, diarizer.embed(noisy))
        val other = cosineSimilarity(a, diarizer.embed(slower))
        println("speakers: same=$same other=$other dim=${diarizer.dimension}")
        assertTrue("same=$same", same > 0.9)
        assertTrue("same=$same other=$other", other < same)
    }

    @Test
    fun oneVoiceGivesOneMainSpeaker() {
        val audio = repeated(clip16k(), 5)
        val result = LongFormDiarizer(diarizer).apply { accept(audio) }.finish()
        println("speakers (one chunk): ${result.speakers.map { "${it.key}=${it.speechSeconds}" }}")
        assertTrue(result.speakers.isNotEmpty())
        val total = result.speakers.sumOf { it.speechSeconds }
        assertTrue("speech $total s", total > 8)
        assertTrue(result.speakers.maxOf { it.speechSeconds } >= 0.8 * total)
        assertTrue(result.turns.all { it.startSeconds >= 0 && it.endSeconds <= audio.size.toDouble() / rate + 0.1 })
        // A stray speaker with only very short turns has no embedding (MIN_EMBEDDING_SECONDS); the main one must have one.
        assertTrue(result.speakers.maxBy { it.speechSeconds }.embedding != null)
    }

    @Test
    fun chunksOfOneVoiceAreJoined() {
        val audio = repeated(clip16k(), 6) // ~27 s
        val chunks = mutableListOf<Double>()
        val diarization = LongFormDiarizer(diarizer, chunkSeconds = 10) { chunks += it }.apply {
            var pos = 0
            while (pos < audio.size) { // odd piece size on purpose
                val n = minOf(7919, audio.size - pos)
                accept(audio.copyOfRange(pos, pos + n))
                pos += n
            }
        }.finish()
        println("speakers (10-s chunks): ${diarization.speakers.map { "${it.key}=${it.speechSeconds}" }}")
        assertEquals(listOf(0.0, 10.0, 20.0), chunks)
        val main = diarization.speakers.indices.maxBy { diarization.speakers[it].speechSeconds }
        val mainChunks = diarization.turns.filter { it.speaker == main }.map { (it.startSeconds / 10).toInt() }.toSet()
        assertTrue("main speaker in chunks $mainChunks", mainChunks.size >= 2)
    }
}
