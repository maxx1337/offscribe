package de.offscribe.core.audio

import de.offscribe.core.testing.OggTestData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OggValidatorTest {
    private val ogg = OggTestData.opusFile(channels = 1, frames = 100)

    @Test
    fun acceptsValidFileFedInPieces() {
        val validator = OggValidator(1)
        ogg.toList().chunked(333).forEach { validator.feed(it.toByteArray()) }
        val summary = validator.finish()
        assertEquals(2, summary.streamSerials.size)
        assertEquals(1, summary.opusChannels)
        assertEquals(2.0, summary.durationSeconds, 0.001) // 100 frames * 20 ms
    }

    @Test
    fun detectsBitFlips() {
        val corrupt = ogg.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x10).toByte() }
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(corrupt) }.finish() }
    }

    @Test
    fun detectsTruncation() {
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(ogg.copyOf(ogg.size - 10)) }.finish() }
    }

    @Test
    fun detectsMissingEndOfStream() {
        val head = OggTestData.page(0x1234, 0, 0, 0x02, OggTestData.opusHead(1))
        val audioWithoutEos = OggTestData.page(0x1234, 1, 312 + 960L, 0, ByteArray(80))
        val error = assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(head + audioWithoutEos) }.finish() }
        assertEquals("Incomplete Ogg stream (missing end-of-stream)", error.message)
    }

    @Test
    fun detectsChannelMismatch() {
        assertFailsWith<InvalidAudioException> { OggValidator(2).feed(ogg) }
    }
}
