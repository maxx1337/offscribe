package de.offscribe.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Noise reduction and level for recordings with the phone microphone (E-031), streaming, 16 kHz mono, on the
 * device only. Three steps:
 *
 * 1. High-pass at 80 Hz (2nd-order Butterworth): rumble, handling noise, mains hum below speech.
 * 2. Spectral noise reduction: the noise floor per frequency is the minimum of the smoothed spectrum over the
 *    last ~1.5 s (minimum statistics), the gain a Wiener filter with decision-directed a-priori SNR
 *    (Ephraim–Malah). At most [maxReductionDb] less (6 dB): more made the transcription in rooms with murmur
 *    and the speaker recognition worse (`docs/benchmark.md`, Rauschunterdrückung). Steady noise (ventilation, projector, traffic hum) goes down; murmur of other voices stays.
 * 3. Level ([level]): slow gain towards -23 dBFS speech level, at most +18 dB, peaks never above -1 dBFS.
 *    Down at once, up by at most 1 dB per second, so quiet or distant voices get louder without pumping.
 *
 * 512-point frames, 256 hop (32/16 ms), square-root Hann for analysis and synthesis. Output has the same length
 * as the input (after [flush]) and is aligned with it; up to 32 ms are held back while recording. Digital silence
 * (below -90 dBFS, e.g. the first buffers of a microphone) does not count for the noise and level estimates.
 * Chunked and one-shot input give the same output. Checked against the numpy port in
 * `bench/tools/denoise_eval.py`, which measured the effect on the transcription (`docs/benchmark.md`).
 */
class AudioEnhancer(
    val sampleRate: Int = SAMPLE_RATE,
    maxReductionDb: Double = DEFAULT_REDUCTION_DB,
    private val level: Boolean = true,
) {
    init {
        require(sampleRate == SAMPLE_RATE) { "AudioEnhancer arbeitet mit 16 kHz" }
    }

    private val gainFloor = 10.0.pow(-maxReductionDb / 20)

    // High-pass biquad (RBJ cookbook), transposed direct form II.
    private val hpB0: Double
    private val hpB1: Double
    private val hpB2: Double
    private val hpA1: Double
    private val hpA2: Double
    private var hpZ1 = 0.0
    private var hpZ2 = 0.0

    init {
        val w0 = 2 * PI * HIGH_PASS_HZ / sampleRate
        val alpha = sin(w0) / (2 * sqrt(0.5))
        val cw = cos(w0)
        val a0 = 1 + alpha
        hpB0 = (1 + cw) / 2 / a0
        hpB1 = -(1 + cw) / a0
        hpB2 = (1 + cw) / 2 / a0
        hpA1 = -2 * cw / a0
        hpA2 = (1 - alpha) / a0
    }

    private val window = DoubleArray(FFT) { sqrt(0.5 - 0.5 * cos(2 * PI * it / FFT)) }
    private val fft = Fft(FFT)
    private val re = DoubleArray(FFT)
    private val im = DoubleArray(FFT)

    // Input: the last FFT samples; starts with HOP zeros so the output lines up with the input.
    private val frame = DoubleArray(FFT)
    private var filled = HOP
    private val overlap = DoubleArray(FFT)
    private var skipFirstHop = true
    private var inputCount = 0L
    private var outputCount = 0L

    // Noise estimate per bin.
    private var smoothed: DoubleArray? = null
    private val subMin = Array(SUB_WINDOWS) { DoubleArray(BINS) { Double.POSITIVE_INFINITY } }
    private var frameInSub = 0
    private var subIndex = 0
    private val noise = DoubleArray(BINS)
    private var prevGainSnr: DoubleArray? = null
    private val gain = DoubleArray(BINS)

    // Level.
    private var floorPower = -1.0
    private var speechPower = -1.0
    private var levelGain = 1.0

    private var out = FloatArray(0)
    private var outLength = 0

    /** Processes [count] samples of [input] (-1..1), returns what is complete (a multiple of 256 samples). */
    fun process(input: FloatArray, count: Int = input.size): FloatArray {
        require(count in 0..input.size)
        outLength = 0
        for (i in 0 until count) {
            val v = input[i].toDouble()
            val y = hpB0 * v + hpZ1
            hpZ1 = hpB1 * v - hpA1 * y + hpZ2
            hpZ2 = hpB2 * v - hpA2 * y
            inputCount++
            push(y)
        }
        return out.copyOf(outLength)
    }

    /** Ends the stream: returns the held-back rest, so the whole output is as long as the input. */
    fun flush(): FloatArray {
        outLength = 0
        while (outputCount < inputCount) push(0.0)
        return out.copyOf(outLength)
    }

    private fun push(sample: Double) {
        frame[filled++] = sample
        if (filled < FFT) return
        processFrame()
        frame.copyInto(frame, 0, HOP, FFT)
        filled = FFT - HOP
    }

    private fun processFrame() {
        var energy = 0.0
        for (i in 0 until FFT) {
            re[i] = frame[i] * window[i]
            im[i] = 0.0
            energy += re[i] * re[i]
        }
        fft.forward(re, im)
        if (energy / FFT < SILENCE_POWER) {
            // Digital silence: keep the estimates, output (nearly) nothing.
            gain.fill(gainFloor)
            finishFrame()
            return
        }
        val s = smoothed ?: DoubleArray(BINS).also { smoothed = it }
        val first = prevGainSnr == null
        val current = subMin[subIndex]
        for (k in 0 until BINS) {
            val p = re[k] * re[k] + im[k] * im[k] + 1e-12
            s[k] = if (first) p else POWER_SMOOTHING * s[k] + (1 - POWER_SMOOTHING) * p
            current[k] = if (frameInSub == 0) s[k] else min(current[k], s[k])
        }
        if (++frameInSub == SUB_FRAMES) {
            frameInSub = 0
            subIndex = (subIndex + 1) % SUB_WINDOWS
        }
        val prev = prevGainSnr ?: DoubleArray(BINS).also { prevGainSnr = it }
        for (k in 0 until BINS) {
            var m = Double.POSITIVE_INFINITY
            for (w in 0 until SUB_WINDOWS) m = min(m, subMin[w][k])
            noise[k] = MIN_BIAS * m
            val p = re[k] * re[k] + im[k] * im[k] + 1e-12
            val gamma = p / noise[k]
            val ml = max(gamma - 1, 0.0)
            val xi = max(if (first) ml else PRIOR_SMOOTHING * prev[k] + (1 - PRIOR_SMOOTHING) * ml, 1e-3)
            val g = max(xi / (1 + xi), gainFloor)
            gain[k] = g
            prev[k] = g * g * gamma
        }
        finishFrame()
    }

    /** Applies [gain] to the spectrum in [re]/[im] and adds the frame to the output. */
    private fun finishFrame() {
        // Apply the (real, symmetric) gain to both halves of the spectrum, then back.
        for (k in 0 until FFT) {
            val g = gain[if (k < BINS) k else FFT - k]
            re[k] *= g
            im[k] *= g
        }
        fft.inverse(re, im)
        for (i in 0 until FFT) overlap[i] += re[i] * window[i]
        emitHop()
        overlap.copyInto(overlap, 0, HOP, FFT)
        overlap.fill(0.0, FFT - HOP, FFT)
    }

    /** The first HOP samples of [overlap] are complete. */
    private fun emitHop() {
        if (skipFirstHop) {
            skipFirstHop = false
            return
        }
        val n = min(HOP.toLong(), inputCount - outputCount).toInt()
        if (n <= 0) return
        if (out.size < outLength + n) out = out.copyOf(max(out.size * 2, outLength + n + HOP))
        val start = outLength
        for (i in 0 until n) out[start + i] = overlap[i].toFloat()
        if (level) applyLevel(out, start, n)
        outLength += n
        outputCount += n
    }

    private fun applyLevel(buf: FloatArray, from: Int, n: Int) {
        var sum = 0.0
        var peak = 0.0
        for (i in from until from + n) {
            val v = buf[i].toDouble()
            sum += v * v
            peak = max(peak, abs(v))
        }
        val power = sum / n + 1e-12
        floorPower = when {
            power < SILENCE_POWER -> floorPower
            floorPower < 0 -> power
            power > floorPower -> min(power, floorPower * FLOOR_RISE)
            else -> 0.9 * floorPower + 0.1 * power
        }
        if (power > 4 * floorPower && power > 1e-7) {
            speechPower = if (speechPower < 0) power else SPEECH_SMOOTHING * speechPower + (1 - SPEECH_SMOOTHING) * power
        }
        var want = if (speechPower < 0) 1.0 else min(MAX_GAIN, max(1.0, sqrt(TARGET * TARGET / speechPower)))
        want = min(want, PEAK_LIMIT / (peak + 1e-12))
        levelGain = if (want < levelGain) want else min(want, levelGain * GAIN_RISE)
        for (i in from until from + n) buf[i] = (buf[i] * levelGain).toFloat()
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        /** 6 dB: never worse for transcription and speaker recognition in the benchmark; 12 dB hurt both. */
        const val DEFAULT_REDUCTION_DB = 6.0
        private const val FFT = 512
        private const val HOP = 256
        private const val BINS = FFT / 2 + 1
        private const val HIGH_PASS_HZ = 80.0
        private const val SUB_WINDOWS = 8
        private const val SUB_FRAMES = 12 // 8 × 12 frames × 16 ms ≈ 1.5 s minimum search
        private const val MIN_BIAS = 1.5
        private const val POWER_SMOOTHING = 0.8
        private const val PRIOR_SMOOTHING = 0.98
        private const val BLOCKS_PER_SECOND = SAMPLE_RATE.toDouble() / HOP
        private val TARGET = 10.0.pow(-23.0 / 20)
        private val MAX_GAIN = 10.0.pow(18.0 / 20)
        private val PEAK_LIMIT = 10.0.pow(-1.0 / 20)
        private val FLOOR_RISE = 10.0.pow(3.0 / 10 / BLOCKS_PER_SECOND) // noise floor of the level: +3 dB/s
        private val GAIN_RISE = 10.0.pow(1.0 / 20 / BLOCKS_PER_SECOND) // +1 dB/s
        private const val SPEECH_SMOOTHING = 0.995 // ~3 s
        private const val SILENCE_POWER = 1e-9 // -90 dBFS
    }
}

/** In-place radix-2 complex FFT. */
internal class Fft(private val n: Int) {
    private val cosT: DoubleArray
    private val sinT: DoubleArray
    private val rev: IntArray

    init {
        require(n > 1 && n and (n - 1) == 0) { "FFT size must be a power of two" }
        cosT = DoubleArray(n / 2) { cos(2 * PI * it / n) }
        sinT = DoubleArray(n / 2) { sin(2 * PI * it / n) }
        val bits = n.countTrailingZeroBits()
        rev = IntArray(n) { i ->
            var r = 0
            var x = i
            repeat(bits) { r = (r shl 1) or (x and 1); x = x shr 1 }
            r
        }
    }

    fun forward(re: DoubleArray, im: DoubleArray) = transform(re, im, -1.0)

    /** Inverse, scaled by 1/n. */
    fun inverse(re: DoubleArray, im: DoubleArray) {
        transform(re, im, 1.0)
        for (i in 0 until n) {
            re[i] /= n
            im[i] /= n
        }
    }

    private fun transform(re: DoubleArray, im: DoubleArray, sign: Double) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]
                    val wi = sign * sinT[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += size
            }
            size *= 2
        }
    }
}
