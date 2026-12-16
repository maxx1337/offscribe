package de.offscribe.core.audio

import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import de.offscribe.core.testing.ToyRsa
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PlaudAudioFileTest {
    private val key = ByteArray(32) { (it * 5).toByte() }
    private val ogg = OggTestData.opusFile(channels = 1, frames = 60)

    private fun decryptInChunks(file: ByteArray, chunk: Int, contentKey: ByteArray = key): ByteArray {
        val header = PlaudAudioHeader.parse(file)
        val decryptor = PlaudAudioDecryptor(header, contentKey)
        val body = file.copyOfRange(512, file.size)
        return body.toList().chunked(chunk).map { decryptor.decrypt(it.toByteArray()) }.fold(ByteArray(0)) { a, b -> a + b }
    }

    @Test
    fun decryptsSingleStreamFilesInAnyChunkSize() {
        val file = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap, counter = 0)
        val header = PlaudAudioHeader.parse(file)
        assertEquals(1, header.channels)
        assertContentEquals(key, header.contentKey(ToyRsa.decryptor))
        for (chunk in listOf(1, 63, 64, 1000, file.size)) assertContentEquals(ogg, decryptInChunks(file, chunk))
    }

    @Test
    fun decryptsSegmentedFiles() {
        val file = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap, segmentSize = 80)
        assertContentEquals(ogg, decryptInChunks(file, 37))
    }

    @Test
    fun usesTheLast32BytesOfALongerUnwrappedKey() {
        val file = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap, wrappedKey = ByteArray(8) + key)
        assertContentEquals(key, PlaudAudioHeader.parse(file).contentKey(ToyRsa.decryptor))
    }

    @Test
    fun wrongKeyIsCaughtByTheOggCheck() {
        val file = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap)
        val garbage = decryptInChunks(file, 4096, ByteArray(32))
        assertFailsWith<InvalidAudioException> { OggValidator(1).feed(garbage) }
    }

    @Test
    fun rejectsUnknownContainers() {
        assertFailsWith<InvalidAudioException> { PlaudAudioHeader.parse(ByteArray(600)) }
        val v3 = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap).also { it[8] = 3 }
        assertFailsWith<InvalidAudioException> { PlaudAudioHeader.parse(v3) }
        // Version 2 (firmware V1.1.6, E-035) is read; its key comes from PlaudAudioKeyV2.
        val v2 = PlaudAudioTestData.encrypt(ogg, key, ToyRsa::wrap).also { it[8] = 2 }
        assertEquals(2, PlaudAudioHeader.parse(v2).version)
    }
}
