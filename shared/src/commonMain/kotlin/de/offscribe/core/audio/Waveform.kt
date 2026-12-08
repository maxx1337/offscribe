package de.offscribe.core.audio

import de.offscribe.core.asr.TranscriptSegment
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Loudness over time for the player's waveform: the RMS level of each bin of 1/[binsPerSecond] seconds,
 * linear in 0…1. Computed on the phone from the decoded audio each time the player opens; nothing is stored.
 */
class Waveform(val binsPerSecond: Int, val levels: FloatArray) {
    init {
        require(binsPerSecond > 0) { "binsPerSecond must be positive" }
    }

    val durationSeconds: Double get() = levels.size.toDouble() / binsPerSecond

    /**
     * Loudness that maps to a full bar: the loudest level held for [SUSTAIN_BINS] bins in a row, so a single click
     * (one bin) does not flatten the speech around it. Very short waveforms fall back to the loudest bin.
     */
    private val reference: Float by lazy {
        var best = 0f
        for (i in 0..levels.size - SUSTAIN_BINS) {
            var low = levels[i]
            for (j in i + 1 until i + SUSTAIN_BINS) if (levels[j] < low) low = levels[j]
            if (low > best) best = low
        }
        if (best > 0f) best else levels.maxOrNull() ?: 0f
    }

    /**
     * [count] bar heights in 0…1 for a display of [count] bars across the whole recording. Each bar is the RMS of
     * the bins it covers, on a logarithmic scale of [RANGE_DB] dB below the reference level: in a short recording
     * words stand out as spikes, in a long one a bar shows how much is spoken in its stretch (taking the loudest
     * bin instead would turn every bar of a long meeting into a full one). Room noise stays low, silence is 0.
     */
    fun bars(count: Int): FloatArray {
        require(count >= 0) { "count must not be negative" }
        val out = FloatArray(count)
        val n = levels.size
        val ref = reference
        if (n == 0 || count == 0 || ref <= 0f) return out
        for (i in 0 until count) {
            val from = (i.toLong() * n / count).toInt()
            val to = maxOf(from + 1, ((i + 1).toLong() * n / count).toInt()).coerceAtMost(n)
            var squares = 0.0
            for (b in from until to) squares += levels[b].toDouble() * levels[b]
            out[i] = height(sqrt(squares / (to - from)).toFloat(), ref)
        }
        return out
    }

    private fun height(level: Float, ref: Float): Float {
        if (level <= 0f) return 0f
        val db = 20.0 * log10(level.toDouble() / ref)
        return ((db + RANGE_DB) / RANGE_DB).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        /** 20 bins a second: 72,000 floats for an hour, fine enough for a phone-wide display and zooming later. */
        const val DEFAULT_BINS_PER_SECOND = 20
        const val RANGE_DB = 36.0
        private const val SUSTAIN_BINS = 3

        /**
         * Which of [count] bars across [durationSeconds] lie in transcribed speech ([segments], e.g. the pieces of
         * the transcript). Without segments every bar counts as speech (nothing is known, so nothing is dimmed).
         */
        fun speechMask(count: Int, durationSeconds: Double, segments: List<TranscriptSegment>): BooleanArray {
            require(count >= 0) { "count must not be negative" }
            if (segments.isEmpty() || durationSeconds <= 0.0) return BooleanArray(count) { true }
            val mask = BooleanArray(count)
            val perBar = durationSeconds / count
            for (s in segments) {
                if (s.endSeconds <= s.startSeconds) continue
                val from = (s.startSeconds / perBar).toInt().coerceIn(0, count)
                // A bar is speech if the segment reaches into it; a segment ending exactly on a bar edge does not.
                val to = kotlin.math.ceil(s.endSeconds / perBar).toInt().coerceIn(0, count)
                for (i in from until to) mask[i] = true
            }
            return mask
        }
    }
}

/**
 * Builds a [Waveform] from decoded mono samples in [-1, 1] as they arrive, chunk by chunk, so an hour-long
 * recording never has to be in memory. A trailing partial bin is kept if it holds at least a quarter of a bin.
 */
class WaveformBuilder(sampleRate: Int, private val binsPerSecond: Int = Waveform.DEFAULT_BINS_PER_SECOND) {
    private val samplesPerBin: Int

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(binsPerSecond in 1..sampleRate) { "binsPerSecond must be in 1..sampleRate" }
        samplesPerBin = sampleRate / binsPerSecond
    }

    private var levels = FloatArray(1024)
    private var count = 0
    private var sumSquares = 0.0
    private var inBin = 0

    fun add(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) { "range outside samples" }
        for (i in offset until offset + length) {
            val s = samples[i].toDouble()
            sumSquares += s * s
            if (++inBin == samplesPerBin) closeBin()
        }
    }

    private fun closeBin() {
        if (count == levels.size) levels = levels.copyOf(levels.size * 2)
        levels[count++] = sqrt(sumSquares / inBin).toFloat().coerceAtMost(1f)
        sumSquares = 0.0
        inBin = 0
    }

    fun build(): Waveform {
        if (inBin * 4 >= samplesPerBin) closeBin()
        return Waveform(binsPerSecond, levels.copyOf(count))
    }
}

/** Playback speeds offered by both apps, in the order a tap cycles through them. */
object PlaybackSpeed {
    val steps: List<Double> = listOf(1.0, 1.25, 1.5, 2.0)

    /** The step after [current]; after the last (or an unknown speed) back to normal speed. */
    fun next(current: Double): Double {
        val i = steps.indexOfFirst { kotlin.math.abs(it - current) < 0.001 }
        return if (i < 0 || i == steps.lastIndex) steps.first() else steps[i + 1]
    }

    /** German label, e.g. "1,5×". */
    fun label(speed: Double): String {
        val hundredths = kotlin.math.round(speed * 100).toInt()
        val whole = hundredths / 100
        val frac = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
        return if (frac.isEmpty()) "$whole×" else "$whole,$frac×"
    }
}
