package de.offscribe.android.asr

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.cos

/**
 * Ogg Opus through the shared demuxer and MediaCodec. Test files: testdata/opus (synthetic tones,
 * scripts/make-opus-testdata.py), packed into the test APK as assets.
 */
@RunWith(AndroidJUnit4::class)
class OggOpusDecoderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Decoded(val samples: FloatArray, val rates: Set<Int>, val progress: List<Double>)

    private fun decode(asset: String): Decoded {
        val file = File(instrumentation.targetContext.cacheDir, asset)
        instrumentation.context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            var all = FloatArray(0)
            val rates = mutableSetOf<Int>()
            val progress = mutableListOf<Double>()
            AudioDecoder.decode(instrumentation.targetContext, Uri.fromFile(file), onProgress = { progress += it }) { samples, rate ->
                rates += rate
                all += samples
            }
            return Decoded(all, rates, progress)
        } finally {
            file.delete()
        }
    }

    /** Power of [frequency] in a window, relative to the window's total power (Goertzel). */
    private fun share(samples: FloatArray, rate: Int, from: Double, to: Double, frequency: Double): Double {
        val window = samples.copyOfRange((from * rate).toInt(), (to * rate).toInt())
        val coefficient = 2 * cos(2 * PI * frequency / rate)
        var s1 = 0.0
        var s2 = 0.0
        for (x in window) {
            val s = x + coefficient * s1 - s2
            s2 = s1
            s1 = s
        }
        val power = s1 * s1 + s2 * s2 - coefficient * s1 * s2
        val total = window.sumOf { it.toDouble() * it } * window.size / 2
        return power / total
    }

    @Test
    fun decodesOggOpusToTrimmedPcm() {
        val decoded = decode("tone.opus")
        assertEquals(setOf(48_000), decoded.rates)
        // Pre-skip and end padding removed: exactly the 2.0 s that were encoded.
        assertEquals(96_000, decoded.samples.size)
        assertTrue(share(decoded.samples, 48_000, 0.2, 0.8, 440.0) > 0.9)
        assertTrue(share(decoded.samples, 48_000, 1.2, 1.8, 1000.0) > 0.9)
        assertTrue(share(decoded.samples, 48_000, 0.2, 0.8, 1000.0) < 0.05)
        assertTrue(decoded.samples.all { it in -1f..1f })
        assertEquals(1.0, decoded.progress.last(), 0.01)
    }

    @Test
    fun plaudExtraStreamDecodesToTheSameAudio() {
        val plain = decode("tone.opus")
        val plaud = decode("tone-plaud.opus")
        assertArrayEquals(plain.samples, plaud.samples, 0f)
    }

    @Test
    fun missingPageIsConcealedAndKeepsTheTime() {
        // tone-gap.opus: the page of 0.4-0.6 s is missing, as after a pause from the app; filled with lost frames.
        val decoded = decode("tone-gap.opus")
        assertEquals(96_000, decoded.samples.size)
        assertTrue(share(decoded.samples, 48_000, 0.1, 0.35, 440.0) > 0.9)
        assertTrue(share(decoded.samples, 48_000, 1.2, 1.8, 1000.0) > 0.9)
        assertTrue(decoded.samples.all { it in -1f..1f })
    }

    @Test
    fun oggVorbisStillDecodesThroughMediaExtractor() {
        val decoded = decode("tone-vorbis.ogg")
        val rate = decoded.rates.single()
        assertEquals(1.0, decoded.samples.size.toDouble() / rate, 0.05)
        assertTrue(share(decoded.samples, rate, 0.2, 0.8, 440.0) > 0.9)
    }
}
