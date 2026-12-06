package de.offscribe.core.crypto

import de.offscribe.core.bytes.constantTimeEquals
import de.offscribe.core.bytes.u64le

class AeadException(message: String) : Exception(message)

/** ChaCha20-Poly1305 AEAD, RFC 8439 section 2.8. Output of [seal] is ciphertext followed by the 16-byte tag. */
object ChaCha20Poly1305 {
    const val TAG_SIZE = 16

    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val (oneTimeKey, cipher) = setup(key, nonce)
        val out = ByteArray(plaintext.size + TAG_SIZE)
        cipher.process(plaintext, out = out)
        val tag = tag(oneTimeKey, aad, out, plaintext.size)
        tag.copyInto(out, plaintext.size)
        return out
    }

    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray {
        if (sealed.size < TAG_SIZE) throw AeadException("Ciphertext shorter than the authentication tag")
        val (oneTimeKey, cipher) = setup(key, nonce)
        val length = sealed.size - TAG_SIZE
        val expected = tag(oneTimeKey, aad, sealed, length)
        if (!constantTimeEquals(expected, sealed.copyOfRange(length, sealed.size))) {
            throw AeadException("Authentication tag mismatch")
        }
        return cipher.process(sealed, 0, length)
    }

    private fun setup(key: ByteArray, nonce: ByteArray): Pair<ByteArray, ChaCha20> {
        val oneTimeKey = ChaCha20(key, nonce, 0).process(ByteArray(32))
        return oneTimeKey to ChaCha20(key, nonce, 1)
    }

    private fun tag(oneTimeKey: ByteArray, aad: ByteArray, ciphertext: ByteArray, length: Int): ByteArray {
        val mac = Poly1305(oneTimeKey)
        val zeros = ByteArray(16)
        mac.update(aad)
        if (aad.size % 16 != 0) mac.update(zeros, 0, 16 - aad.size % 16)
        mac.update(ciphertext, 0, length)
        if (length % 16 != 0) mac.update(zeros, 0, 16 - length % 16)
        mac.update(u64le(aad.size.toLong()))
        mac.update(u64le(length.toLong()))
        return mac.finish()
    }
}
