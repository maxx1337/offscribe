package de.offscribe.core.audio

import de.offscribe.core.asr.TranscriptSegment
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WaveformTest {
    private fun tone(seconds: Double, amplitude: Float, rate: Int = 16_000) =
        FloatArray((seconds * rate).toInt()) { (amplitude * sin(2 * PI * 440 * it / rate)).toFloat() }

    @Test
    fun builderComputesRmsPerBinAcrossChunks() {
        val builder = WaveformBuilder(16_000, binsPerSecond = 10)
        val samples = tone(1.0, 0.5f) + FloatArray(16_000)
        // Odd chunk sizes, so bins straddle chunk borders.
        var pos = 0
        while (pos < samples.size) {
            val n = minOf(777, samples.size - pos)
            builder.add(samples, pos, n)
            pos += n
        }
        val wf = builder.build()
        assertEquals(20, wf.levels.size)
        assertEquals(2.0, wf.durationSeconds)
        for (i in 0 until 10) assertEquals(0.5f / kotlin.math.sqrt(2f), wf.levels[i], 0.01f)
        for (i in 10 until 20) assertEquals(0f, wf.levels[i])
    }

    @Test
    fun trailingPartialBinIsKeptOnlyIfLongEnough() {
        val short = WaveformBuilder(1000, binsPerSecond = 10).apply { add(FloatArray(120) { 0.1f }) }.build()
        assertEquals(1, short.levels.size) // 20 samples left of a 100-sample bin: dropped
        val long = WaveformBuilder(1000, binsPerSecond = 10).apply { add(FloatArray(130) { 0.1f }) }.build()
        assertEquals(2, long.levels.size)
        assertEquals(0.1f, long.levels[1], 1e-6f)
    }

    /** Each level held for 5 bins, so it counts as sustained. */
    private fun held(vararg levels: Float) = FloatArray(levels.size * 5) { levels[it / 5] }

    private fun expected(level: Double, ref: Double = 1.0) =
        ((20 * kotlin.math.log10(level / ref) + Waveform.RANGE_DB) / Waveform.RANGE_DB).toFloat().coerceIn(0f, 1f)

    @Test
    fun barsUseLogScaleBelowReference() {
        // 1.0 is the reference; 0.1 is -20 dB; 0.01 is -40 dB, below the floor.
        val bars = Waveform(5, held(1f, 0.1f, 0.01f, 0f)).bars(4)
        assertEquals(1f, bars[0], 1e-4f)
        assertEquals(expected(0.1), bars[1], 1e-4f)
        assertEquals(0f, bars[2], 1e-4f)
        assertEquals(0f, bars[3])
    }

    @Test
    fun barIsRmsOfBinsItCovers() {
        val levels = FloatArray(100) { 0f }
        for (i in 50..59) levels[i] = 1f
        for (i in 30..34) levels[i] = 1f // half of bar 3 loud: RMS sqrt(0.5)
        val bars = Waveform(10, levels).bars(10)
        assertEquals(1f, bars[5], 1e-4f)
        assertEquals(expected(kotlin.math.sqrt(0.5)), bars[3], 1e-4f)
        assertEquals(0f, bars[4])
    }

    @Test
    fun singleClickDoesNotFlattenSpeech() {
        // 200 bins of speech at 0.2, one click at 1.0: speech should still be at full height.
        val levels = FloatArray(200) { 0.2f }.also { it[10] = 1f }
        val bars = Waveform(10, levels).bars(200)
        assertEquals(1f, bars[100], 1e-4f)
        assertEquals(1f, bars[10])
    }

    @Test
    fun moreBarsThanBinsRepeatsBins() {
        val bars = Waveform(1, floatArrayOf(1f, 0.1f)).bars(4)
        assertEquals(1f, bars[0]); assertEquals(1f, bars[1])
        assertEquals(expected(0.1), bars[2], 1e-4f); assertEquals(bars[2], bars[3])
    }

    @Test
    fun emptyAndSilentWaveforms() {
        assertContentEquals(FloatArray(5), Waveform(20, FloatArray(0)).bars(5))
        assertContentEquals(FloatArray(3), Waveform(20, FloatArray(40)).bars(3))
        assertContentEquals(FloatArray(0), Waveform(20, floatArrayOf(0.5f)).bars(0))
        assertFailsWith<IllegalArgumentException> { Waveform(0, FloatArray(1)) }
        assertFailsWith<IllegalArgumentException> { WaveformBuilder(16_000, 0) }
    }

    @Test
    fun speechMaskMarksBarsTouchedBySegments() {
        val segments = listOf(
            TranscriptSegment(1.0, 2.5, "a"),
            TranscriptSegment(7.0, 8.0, "b"),
            TranscriptSegment(9.0, 9.0, "leer"),
        )
        val mask = Waveform.speechMask(10, 10.0, segments)
        assertContentEquals(
            booleanArrayOf(false, true, true, false, false, false, false, true, false, false),
            mask,
        )
    }

    @Test
    fun speechMaskWithoutTranscriptDimsNothing() {
        assertTrue(Waveform.speechMask(4, 10.0, emptyList()).all { it })
        assertTrue(Waveform.speechMask(4, 0.0, listOf(TranscriptSegment(0.0, 1.0, "x"))).all { it })
    }

    @Test
    fun speechMaskClampsSegmentsBeyondDuration() {
        val mask = Waveform.speechMask(4, 4.0, listOf(TranscriptSegment(3.5, 9.0, "x"), TranscriptSegment(-1.0, 0.5, "y")))
        assertContentEquals(booleanArrayOf(true, false, false, true), mask)
    }

    @Test
    fun playbackSpeedCyclesAndFormats() {
        assertEquals(1.25, PlaybackSpeed.next(1.0))
        assertEquals(2.0, PlaybackSpeed.next(1.5))
        assertEquals(1.0, PlaybackSpeed.next(2.0))
        assertEquals(1.0, PlaybackSpeed.next(3.0))
        assertEquals("1×", PlaybackSpeed.label(1.0))
        assertEquals("1,25×", PlaybackSpeed.label(1.25))
        assertEquals("1,5×", PlaybackSpeed.label(1.5))
        assertEquals("2×", PlaybackSpeed.label(2.0))
    }
}
