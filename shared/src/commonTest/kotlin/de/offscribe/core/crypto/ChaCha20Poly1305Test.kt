package de.offscribe.core.crypto

import de.offscribe.core.bytes.hexToBytes
import de.offscribe.core.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChaCha20Poly1305Test {
    // RFC 8439 section 2.8.2.
    private val key = (0x80..0x9f).map { it.toByte() }.toByteArray()
    private val nonce = "070000004041424344454647".hexToBytes()
    private val aad = "50515253c0c1c2c3c4c5c6c7".hexToBytes()
    private val plaintext = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip " +
        "for the future, sunscreen would be it.").encodeToByteArray()

    @Test
    fun rfc8439AeadVector() {
        val sealed = ChaCha20Poly1305.seal(key, nonce, aad, plaintext)
        assertEquals(plaintext.size + 16, sealed.size)
        assertEquals("d31a8d34648e60db7b86afbc53ef7ec2", sealed.copyOfRange(0, 16).toHex())
        assertEquals("1ae10b594f09e26a7e902ecbd0600691", sealed.copyOfRange(plaintext.size, sealed.size).toHex())
        assertContentEquals(plaintext, ChaCha20Poly1305.open(key, nonce, aad, sealed))
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val sealed = ChaCha20Poly1305.seal(key, nonce, aad, plaintext)
        sealed[10] = (sealed[10].toInt() xor 1).toByte()
        assertFailsWith<AeadException> { ChaCha20Poly1305.open(key, nonce, aad, sealed) }
    }

    @Test
    fun wrongAadIsRejected() {
        val sealed = ChaCha20Poly1305.seal(key, nonce, aad, plaintext)
        assertFailsWith<AeadException> { ChaCha20Poly1305.open(key, nonce, ByteArray(12), sealed) }
    }

    @Test
    fun emptyPlaintextRoundTrips() {
        val sealed = ChaCha20Poly1305.seal(key, nonce, ByteArray(0), ByteArray(0))
        assertEquals(16, sealed.size)
        assertContentEquals(ByteArray(0), ChaCha20Poly1305.open(key, nonce, ByteArray(0), sealed))
    }
}
