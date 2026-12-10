package de.offscribe.core.audio

import de.offscribe.core.crypto.RsaPkcs1Decryptor
import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import de.offscribe.core.testing.ToyRsa
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PlaudAudioConverterTest {
    private val key = ByteArray(32) { (it * 5).toByte() }
    private val ogg = OggTestData.opusFile(frames = 100)
    private val file = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap)

    private fun convert(chunk: Int, rsa: RsaPkcs1Decryptor = ToyRsa.decryptor, bytes: ByteArray = file): Pair<ByteArray, OggValidator.Summary> {
        val converter = PlaudAudioConverter(rsa)
        var out = ByteArray(0)
        var at = 0
        while (at < bytes.size) {
            val end = minOf(bytes.size, at + chunk)
            out += converter.feed(bytes.copyOfRange(at, end))
            at = end
        }
        return out to converter.finish()
    }

    @Test
    fun anyChunkSizeGivesTheSameOgg() {
        for (chunk in listOf(1, 97, 511, 512, 513, 4096, file.size)) {
            val (out, summary) = convert(chunk)
            assertContentEquals(ogg, out, "chunk $chunk")
            assertEquals(2.0, summary.durationSeconds, 0.001)
        }
    }

    @Test
    fun marksComeOutOfTheConverter() {
        val marked = PlaudAudioTestData.encrypt(OggTestData.withMarks(11_700, 24_660), key, ToyRsa::wrap)
        val converter = PlaudAudioConverter(ToyRsa.decryptor)
        marked.toList().chunked(333).forEach { converter.feed(it.toByteArray()) }
        converter.finish()
        assertEquals(listOf(11_700L, 24_660L), converter.marksMillis)
    }

    @Test
    fun wrongKeyIsDetected() {
        val wrong = RsaPkcs1Decryptor { ByteArray(32) { 9 } }
        assertFailsWith<InvalidAudioException> { convert(1000, wrong) }
        val throwing = RsaPkcs1Decryptor { throw IllegalStateException("bad padding") }
        assertFailsWith<InvalidAudioException> { convert(1000, throwing) }
    }

    @Test
    fun failedConverterCannotBeFedAgain() {
        val converter = PlaudAudioConverter(RsaPkcs1Decryptor { ByteArray(32) { 9 } })
        assertFailsWith<InvalidAudioException> { converter.feed(file) }
        assertFailsWith<IllegalStateException> { converter.feed(file) }
    }

    @Test
    fun truncatedDownloadIsDetected() {
        assertFailsWith<InvalidAudioException> { convert(1000, bytes = file.copyOfRange(0, file.size - 10)) }
        assertFailsWith<InvalidAudioException> { convert(1000, bytes = file.copyOfRange(0, 300)) }
    }
}
