package de.offscribe.core.audio

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WavReaderTest {
    private fun chunk(id: String, body: ByteArray): ByteArray {
        val pad = if (body.size % 2 == 1) byteArrayOf(0) else byteArrayOf()
        return id.encodeToByteArray() + u32le(body.size.toLong()) + body + pad
    }

    private fun fmt(format: Int, channels: Int, rate: Int, bits: Int): ByteArray {
        val blockAlign = channels * bits / 8
        return chunk(
            "fmt ",
            u16le(format) + u16le(channels) + u32le(rate.toLong()) + u32le((rate * blockAlign).toLong()) +
                u16le(blockAlign) + u16le(bits),
        )
    }

    private fun wav(vararg chunks: ByteArray): ByteArray {
        val body = "WAVE".encodeToByteArray() + chunks.fold(byteArrayOf()) { acc, c -> acc + c }
        return "RIFF".encodeToByteArray() + u32le(body.size.toLong()) + body
    }

    private fun pcm16(vararg values: Int) = values.fold(byteArrayOf()) { acc, v -> acc + u16le(v and 0xffff) }

    @Test
    fun readsMonoPcm16() {
        val audio = WavReader.read(wav(fmt(1, 1, 16000, 16), chunk("data", pcm16(0, 16384, -32768, 32767))))
        assertEquals(16000, audio.sampleRate)
        assertContentEquals(floatArrayOf(0f, 0.5f, -1f, 32767f / 32768f), audio.samples)
    }

    @Test
    fun mixesStereoToMono() {
        val audio = WavReader.read(wav(fmt(1, 2, 22050, 16), chunk("data", pcm16(16384, 0, -16384, -16384))))
        assertEquals(22050, audio.sampleRate)
        assertContentEquals(floatArrayOf(0.25f, -0.5f), audio.samples)
    }

    @Test
    fun readsFloat32AndSkipsUnknownOddSizedChunks() {
        val data = u32le(0.25f.toBits().toLong() and 0xffffffffL) + u32le((-1f).toBits().toLong() and 0xffffffffL)
        val audio = WavReader.read(wav(chunk("LIST", byteArrayOf(1, 2, 3)), fmt(3, 1, 48000, 32), chunk("data", data)))
        assertContentEquals(floatArrayOf(0.25f, -1f), audio.samples)
        assertEquals(2.0 / 48000, audio.durationSeconds)
    }

    @Test
    fun toleratesOversizedDataLength() {
        val bytes = wav(fmt(1, 1, 16000, 16), chunk("data", pcm16(16384, 16384)))
        // Streaming writers sometimes leave 0xFFFFFFFF in the data size.
        val dataSizeAt = bytes.size - 4 - 4
        u32le(0xffffffffL).copyInto(bytes, dataSizeAt)
        assertEquals(2, WavReader.read(bytes).samples.size)
    }

    @Test
    fun rejectsUnsupportedOrBrokenFiles() {
        assertFailsWith<WavFormatException> { WavReader.read("nope".encodeToByteArray()) }
        assertFailsWith<WavFormatException> { WavReader.read(wav(fmt(1, 1, 16000, 24), chunk("data", ByteArray(6)))) }
        assertFailsWith<WavFormatException> { WavReader.read(wav(chunk("data", pcm16(1)))) }
        assertFailsWith<WavFormatException> { WavReader.read(wav(fmt(1, 1, 16000, 16))) }
    }
}
