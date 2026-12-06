package de.offscribe.core.crypto

import de.offscribe.core.bytes.hexToBytes
import de.offscribe.core.bytes.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ChaCha20Test {
    private val key = (0 until 32).map { it.toByte() }.toByteArray()

    @Test
    fun rfc8439BlockFunctionVector() {
        // RFC 8439 section 2.3.2: key 00..1f, nonce 000000090000004a00000000, counter 1.
        val nonce = "000000090000004a00000000".hexToBytes()
        val keystream = ChaCha20(key, nonce, 1).process(ByteArray(64))
        assertEquals(
            "10f1e7e4d13b5915500fdd1fa32071c4c7d1f4c733c068030422aa9ac3d46c4e" +
                "d2826446079faa0914c2d705d98b02a2b5129cd1de164eb9cbd083e8a2503c4e",
            keystream.toHex(),
        )
    }

    @Test
    fun chunkedProcessingMatchesOneShot() {
        val nonce = Random(1).nextBytes(12)
        val data = Random(2).nextBytes(1000)
        val whole = ChaCha20(key, nonce, 7).process(data)
        val streaming = ChaCha20(key, nonce, 7)
        val parts = listOf(1, 63, 64, 65, 300, 507)
        var offset = 0
        val out = ByteArray(data.size)
        for (size in parts) {
            streaming.process(data, offset, size, out, offset)
            offset += size
        }
        assertContentEquals(whole, out)
    }

    @Test
    fun decryptionInvertsEncryption() {
        val nonce = Random(3).nextBytes(12)
        val data = Random(4).nextBytes(333)
        val encrypted = ChaCha20(key, nonce).process(data)
        assertContentEquals(data, ChaCha20(key, nonce).process(encrypted))
    }
}
