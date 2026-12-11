package de.offscribe.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AudioEnhancerTest {
    private val rate = AudioEnhancer.SAMPLE_RATE

    /** Deterministic white noise (LCG), RMS ≈ amplitude / √3. */
    private fun noise(n: Int, amplitude: Double, seed: Long = 1): FloatArray {
        var x = seed
        return FloatArray(n) {
            x = (x * 6364136223846793005L + 1442695040888963407L)
            ((((x ushr 11).toDouble() / (1L shl 53)) * 2 - 1) * amplitude).toFloat()
        }
    }

    private fun sine(n: Int, hz: Double, amplitude: Double) =
        FloatArray(n) { (amplitude * sin(2 * PI * hz * it / rate)).toFloat() }

    /**
     * Like speech for the noise estimate: 250 ms tone, 300 ms pause. A tone that never stops is steady noise to
     * the minimum search and goes down like any hum. Add some room noise: digital silence does not count.
     */
    private fun speechLike(n: Int, hz: Double, amplitude: Double) =
        FloatArray(n) { if (it % 8800 < 4000) (amplitude * sin(2 * PI * hz * it / rate)).toFloat() else 0f }

    private fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Double {
        var s = 0.0
        for (i in from until to) s += x[i].toDouble() * x[i]
        return sqrt(s / (to - from))
    }

    private fun db(ratio: Double) = 20 * log10(ratio)

    private fun AudioEnhancer.all(input: FloatArray, chunk: Int = input.size): FloatArray {
        var out = FloatArray(0)
        var pos = 0
        while (pos < input.size) {
            val n = minOf(chunk, input.size - pos)
            out += process(input.copyOfRange(pos, pos + n))
            pos += n
        }
        return out + flush()
    }

    @Test
    fun outputHasTheInputLengthAndChunksDoNotMatter() {
        val input = sine(rate * 2 + 123, 300.0, 0.3).zip(noise(rate * 2 + 123, 0.05)) { a, b -> a + b }.toFloatArray()
        val whole = AudioEnhancer().all(input)
        assertEquals(input.size, whole.size)
        for (chunk in listOf(1, 100, 256, 1600, 4097)) {
            assertContentEquals(whole, AudioEnhancer().all(input, chunk), "chunk $chunk")
        }
        assertEquals(0, AudioEnhancer().all(FloatArray(0)).size)
        assertEquals(10, AudioEnhancer().all(FloatArray(10)).size)
    }

    @Test
    fun whileRecordingAtMost32MsAreHeldBack() {
        val enhancer = AudioEnhancer()
        var out = 0
        repeat(50) { out += enhancer.process(FloatArray(1600)).size }
        assertTrue(50 * 1600 - out < 512, "held back ${50 * 1600 - out}")
    }

    @Test
    fun steadyNoiseGoesDownByAboutTheMaximum() {
        val input = noise(rate * 4, 0.1)
        val settled = rate * 2 // after the 1.5 s minimum search
        val reduction = db(rms(input, settled) / rms(AudioEnhancer(level = false).all(input), settled))
        assertTrue(reduction in 4.5..6.5, "reduction $reduction dB")
        val strong = db(rms(input, settled) / rms(AudioEnhancer(maxReductionDb = 12.0, level = false).all(input), settled))
        assertTrue(strong in 9.0..13.0, "reduction $strong dB")
    }

    @Test
    fun aToneWellAboveTheNoiseStays() {
        val n = rate * 4
        val noiseOnly = noise(n, 0.01)
        val tone = speechLike(n, 440.0, 0.3)
        val input = FloatArray(n) { noiseOnly[it] + if (it >= rate * 2) tone[it] else 0f }
        val out = AudioEnhancer(level = false).all(input)
        val from = rate * 2 + rate / 2
        val change = db(rms(out, from) / rms(input, from))
        assertTrue(abs(change) < 0.5, "tone changed by $change dB")
    }

    @Test
    fun rumbleBelowSpeechIsRemoved() {
        val input = sine(rate * 2, 30.0, 0.3)
        val out = AudioEnhancer(maxReductionDb = 0.0, level = false).all(input)
        assertTrue(db(rms(out, rate) / rms(input, rate)) < -10, "30 Hz not attenuated")
        val speech = sine(rate * 2, 1000.0, 0.3)
        val kept = AudioEnhancer(maxReductionDb = 0.0, level = false).all(speech)
        assertTrue(abs(db(rms(kept, rate) / rms(speech, rate))) < 0.3, "1 kHz changed")
    }

    @Test
    fun quietSpeechGetsLouderButNeverClips() {
        // Bursts of a quiet tone (-45 dBFS) with pauses, like a distant speaker; a quiet room (-75 dBFS) between.
        val n = rate * 30
        val room = noise(n, 0.0003)
        val input = FloatArray(n) { i ->
            val inBurst = (i / (rate / 2)) % 3 != 2
            (if (inBurst) 0.0079 * sin(2 * PI * 300 * i / rate) else 0.0).toFloat() + room[i]
        }
        val out = AudioEnhancer().all(input)
        val gain = db(rms(out, n - rate * 5) / rms(input, n - rate * 5))
        assertTrue(gain > 12, "gain $gain dB")
        assertTrue(gain <= 18.1, "gain $gain dB")

        val loud = sine(rate * 5, 300.0, 0.99)
        val outLoud = AudioEnhancer().all(loud)
        assertTrue(outLoud.all { abs(it) <= 0.892f }, "peak above -1 dBFS")
    }

    @Test
    fun levelNeverMakesSpeechQuieterThanTheInput() {
        val tone = speechLike(rate * 5, 300.0, 0.1) // a bit louder than -23 dBFS
        val room = noise(rate * 5, 0.0003)
        val input = FloatArray(tone.size) { tone[it] + room[it] }
        val out = AudioEnhancer().all(input)
        assertTrue(db(rms(out, rate * 2) / rms(input, rate * 2)) > -0.5)
    }

    @Test
    fun digitalSilenceAtTheStartDoesNotSpoilTheEstimates() {
        // Zeros first (a microphone starting up), then steady noise: reduced like without the zeros.
        val noiseOnly = noise(rate * 4, 0.01)
        val input = FloatArray(rate / 2) + noiseOnly
        val out = AudioEnhancer().all(input)
        val from = rate / 2 + rate * 2
        val change = db(rms(out, from) / rms(input, from))
        assertTrue(change < -4.5, "noise only changed by $change dB")
    }

    @Test
    fun onlySixteenKilohertz() {
        assertFailsWith<IllegalArgumentException> { AudioEnhancer(sampleRate = 48_000) }
    }

    @Test
    fun fftRoundTrip() {
        val fft = Fft(512)
        val re = DoubleArray(512) { sin(it * 0.1) + it % 7 }
        val im = DoubleArray(512)
        val orig = re.copyOf()
        fft.forward(re, im)
        // DC equals the sum.
        assertEquals(orig.sum(), re[0], 1e-9)
        fft.inverse(re, im)
        for (i in orig.indices) assertEquals(orig[i], re[i], 1e-9)
    }
}
