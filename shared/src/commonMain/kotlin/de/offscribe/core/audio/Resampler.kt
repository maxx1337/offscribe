package de.offscribe.core.audio

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Streaming sample-rate converter (windowed-sinc, polyphase), e.g. 44.1 or 48 kHz to the 16 kHz that Silero VAD
 * and the speech models need. Feed it chunks with [process] and end with [flush]; chunked and one-shot input
 * give the same output.
 *
 * Android uses it for decoded recordings (iOS converts with AVAudioConverter).
 */
class Resampler(val inputRate: Int, val outputRate: Int, zeroCrossings: Int = 12) {
    private val inStep: Long // input advance per output sample, in units of 1/outStep input samples
    private val outStep: Long
    private val halfTaps: Int
    private val taps: Int
    private val filters: Array<FloatArray> // one filter per phase
    private val passThrough = inputRate == outputRate

    private var buffer = FloatArray(4096)
    private var bufferStart = 0L // absolute index of buffer[0]
    private var bufferLength = 0
    private var inputCount = 0L
    private var outputCount = 0L
    private var flushed = false

    init {
        require(inputRate > 0 && outputRate > 0) { "sample rates must be positive" }
        val g = gcd(inputRate.toLong(), outputRate.toLong())
        inStep = inputRate / g
        outStep = outputRate / g
        require(outStep <= MAX_PHASES) { "Abtastrate $inputRate Hz → $outputRate Hz wird nicht unterstützt" }
        // Low-pass at the lower Nyquist frequency, with a small margin against aliasing.
        val cutoff = 0.95 * min(1.0, outputRate.toDouble() / inputRate)
        val halfWidth = zeroCrossings / cutoff
        halfTaps = ceil(halfWidth).toInt()
        taps = 2 * halfTaps
        filters = Array(outStep.toInt()) { phase ->
            val frac = phase.toDouble() / outStep
            FloatArray(taps) { j ->
                // Tap j multiplies input sample (i - halfTaps + 1 + j); its distance to the output instant i + frac:
                val d = frac + halfTaps - 1 - j
                kernel(d, cutoff, halfWidth).toFloat()
            }
        }
    }

    /** Resamples the next [count] samples of [samples]; returns the output that is complete so far. */
    fun process(samples: FloatArray, count: Int = samples.size): FloatArray {
        check(!flushed) { "already flushed" }
        require(count in 0..samples.size)
        if (passThrough) {
            inputCount += count
            outputCount += count
            return samples.copyOf(count)
        }
        append(samples, count)
        inputCount += count
        return drain(availableUpTo = inputCount)
    }

    /** Returns the rest of the output; afterwards the output has ceil(input × outputRate / inputRate) samples. */
    fun flush(): FloatArray {
        check(!flushed) { "already flushed" }
        flushed = true
        if (passThrough) return FloatArray(0)
        val zeros = FloatArray(taps)
        append(zeros, zeros.size)
        val total = (inputCount * outStep + inStep - 1) / inStep
        return drain(availableUpTo = inputCount + taps, limit = total)
    }

    private fun drain(availableUpTo: Long, limit: Long = Long.MAX_VALUE): FloatArray {
        // Output n sits at input position n * inStep / outStep = i + phase / outStep.
        var out = FloatArray(0)
        var produced = 0
        while (outputCount < limit) {
            val position = outputCount * inStep
            val i = position / outStep
            if (i + halfTaps >= availableUpTo) break // needs samples up to i + halfTaps
            val phase = (position % outStep).toInt()
            val filter = filters[phase]
            val first = i - halfTaps + 1
            var acc = 0f
            for (j in 0 until taps) {
                val k = first + j
                if (k >= bufferStart) acc += buffer[(k - bufferStart).toInt()] * filter[j]
                // k < bufferStart only happens before the first sample (implicit zeros)
            }
            if (produced == out.size) out = out.copyOf(maxOf(256, out.size * 2))
            out[produced++] = acc
            outputCount++
        }
        discardBefore(outputCount * inStep / outStep - halfTaps + 1)
        return out.copyOf(produced)
    }

    private fun append(samples: FloatArray, count: Int) {
        if (bufferLength + count > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, bufferLength + count))
        samples.copyInto(buffer, bufferLength, 0, count)
        bufferLength += count
    }

    private fun discardBefore(index: Long) {
        val drop = (index - bufferStart).coerceIn(0, bufferLength.toLong()).toInt()
        if (drop == 0) return
        buffer.copyInto(buffer, 0, drop, bufferLength)
        bufferLength -= drop
        bufferStart += drop
    }

    companion object {
        const val MAX_PHASES = 8192L

        private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

        /** Hann-windowed sinc low-pass with normalized [cutoff] (1 = input Nyquist). */
        private fun kernel(d: Double, cutoff: Double, halfWidth: Double): Double {
            if (d <= -halfWidth || d >= halfWidth) return 0.0
            val x = PI * cutoff * d
            val sinc = if (d == 0.0) 1.0 else sin(x) / x
            val window = 0.5 * (1 + cos(PI * d / halfWidth))
            return cutoff * sinc * window
        }
    }
}
