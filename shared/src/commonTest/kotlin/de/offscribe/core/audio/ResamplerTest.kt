package de.offscribe.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ResamplerTest {
    private fun sine(rate: Int, hz: Double, seconds: Double, amplitude: Double = 0.5) =
        FloatArray((rate * seconds).toInt()) { (amplitude * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun Resampler.all(input: FloatArray, chunk: Int = input.size): FloatArray {
        var out = FloatArray(0)
        var pos = 0
        while (pos < input.size) {
            val n = minOf(chunk, input.size - pos)
            out += process(input.copyOfRange(pos, pos + n))
            pos += n
        }
        return out + flush()
    }

    /** RMS error against the ideal sine, ignoring the edges where the filter sees implicit zeros. */
    private fun rmsError(out: FloatArray, rate: Int, hz: Double, amplitude: Double = 0.5): Double {
        val skip = rate / 20
        var sum = 0.0
        var n = 0
        for (i in skip until out.size - skip) {
            val d = out[i] - amplitude * sin(2 * PI * hz * i / rate)
            sum += d * d
            n++
        }
        return sqrt(sum / n)
    }

    private fun rms(out: FloatArray): Double {
        val skip = out.size / 10
        val part = out.copyOfRange(skip, out.size - skip)
        return sqrt(part.sumOf { it.toDouble() * it } / part.size)
    }

    @Test
    fun keepsSpeechBandToneAcrossCommonRates() {
        for (rate in listOf(8000, 11025, 22050, 44100, 48000, 96000)) {
            val out = Resampler(rate, 16000).all(sine(rate, 440.0, 1.0))
            assertEquals(16000, out.size, "length for $rate Hz")
            val error = rmsError(out, 16000, 440.0)
            assertTrue(error < 0.01, "RMS error $error for $rate Hz")
        }
    }

    @Test
    fun removesToneAboveNewNyquist() {
        // 12 kHz cannot be represented at 16 kHz; it must not fold back into the speech band.
        val out = Resampler(48000, 16000).all(sine(48000, 12000.0, 1.0))
        assertTrue(rms(out) < 0.01, "aliased RMS ${rms(out)}")
    }

    @Test
    fun chunkedEqualsOneShot() {
        val input = sine(44100, 1000.0, 0.5) + sine(44100, 300.0, 0.3)
        val whole = Resampler(44100, 16000).all(input)
        for (chunk in listOf(1, 7, 512, 4410)) {
            assertContentEquals(whole, Resampler(44100, 16000).all(input, chunk), "chunk $chunk")
        }
    }

    @Test
    fun outputLengthIsCeilOfRatio() {
        for (n in listOf(0, 1, 2, 3, 100, 44101)) {
            val out = Resampler(44100, 16000).all(FloatArray(n) { 0.1f })
            assertEquals(((n.toLong() * 16000 + 44099) / 44100).toInt(), out.size, "input $n")
        }
    }

    @Test
    fun sameRateIsIdentity() {
        val input = sine(16000, 440.0, 0.1)
        assertContentEquals(input, Resampler(16000, 16000).all(input, chunk = 100))
    }

    @Test
    fun keepsDcLevel() {
        val out = Resampler(44100, 16000).all(FloatArray(44100) { 0.25f })
        for (i in 2000 until 14000) assertTrue(abs(out[i] - 0.25f) < 0.005f, "sample $i = ${out[i]}")
    }

    @Test
    fun rejectsUseAfterFlush() {
        val r = Resampler(44100, 16000)
        r.flush()
        assertFailsWith<IllegalStateException> { r.process(FloatArray(10)) }
    }
}
