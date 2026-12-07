package de.offscribe.core.audio

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Pcm16WavTest {
    private val rate = 16_000

    private fun file(samples: FloatArray): ByteArray {
        val data = Pcm16Wav.encode(samples)
        return Pcm16Wav.header(rate, data.size.toLong()) + data
    }

    @Test
    fun roundTripsThroughWavReader() {
        val samples = FloatArray(1600) { kotlin.math.sin(it * 0.05).toFloat() * 0.8f }
        val audio = WavReader.read(file(samples))
        assertEquals(rate, audio.sampleRate)
        assertEquals(samples.size, audio.samples.size)
        for (i in samples.indices) assertTrue(abs(samples[i] - audio.samples[i]) < 1e-4f, "sample $i")
    }

    @Test
    fun clipsAndRoundsToFullScale() {
        val bytes = Pcm16Wav.encode(floatArrayOf(2f, -2f, 0f, 1f, -1f))
        val audio = WavReader.read(Pcm16Wav.header(rate, bytes.size.toLong()) + bytes).samples
        assertEquals(32767f / 32768f, audio[0])
        assertEquals(-32767f / 32768f, audio[1])
        assertEquals(0f, audio[2])
        assertEquals(audio[0], audio[3])
    }

    @Test
    fun encodesOnlyTheRequestedRange() {
        assertEquals(4, Pcm16Wav.encode(FloatArray(10), offset = 3, length = 2).size)
    }

    @Test
    fun headerDescribesFile() {
        val bytes = file(FloatArray(100))
        assertFalse(Pcm16Wav.needsRepair(bytes.copyOf(44), bytes.size.toLong()))
        assertEquals(rate, Pcm16Wav.sampleRate(bytes))
        assertEquals(100.0 / rate, Pcm16Wav.durationSeconds(bytes.size.toLong(), rate))
    }

    @Test
    fun detectsAndRepairsHeaderAfterCrash() {
        // Header written at the start (0 bytes), then the app died after 300 samples and half a sample.
        val data = Pcm16Wav.encode(FloatArray(300) { 0.1f })
        val crashed = Pcm16Wav.header(rate, 0) + data + byteArrayOf(7)
        assertTrue(Pcm16Wav.needsRepair(crashed.copyOf(44), crashed.size.toLong()))
        assertEquals(600L, Pcm16Wav.dataBytes(crashed.size.toLong()))

        val repaired = Pcm16Wav.header(rate, Pcm16Wav.dataBytes(crashed.size.toLong())) + crashed.copyOfRange(44, crashed.size)
        assertFalse(Pcm16Wav.needsRepair(repaired.copyOf(44), repaired.size.toLong()))
        assertEquals(300, WavReader.read(repaired).samples.size)
    }

    @Test
    fun shortFilesNeedRepairAndHaveNoAudio() {
        assertTrue(Pcm16Wav.needsRepair(ByteArray(10), 10))
        assertEquals(0L, Pcm16Wav.dataBytes(10))
    }

    @Test
    fun levelMeter() {
        assertEquals(AudioLevel.FLOOR_DB, AudioLevel.peakDbfs(FloatArray(10)))
        assertEquals(0.0, AudioLevel.peakDbfs(floatArrayOf(0f, -1f, 0.5f)))
        assertEquals(-6.02, AudioLevel.peakDbfs(floatArrayOf(0.5f)), 0.01)
        assertEquals(0.0, AudioLevel.meterFraction(-80.0))
        assertEquals(1.0, AudioLevel.meterFraction(0.0))
        assertEquals(0.5, AudioLevel.meterFraction(-30.0))
    }
}
