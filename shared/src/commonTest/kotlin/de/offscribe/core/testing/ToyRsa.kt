package de.offscribe.core.testing

import de.offscribe.core.crypto.RsaPkcs1Decryptor

/**
 * Stand-in for RSA in common tests (which also run on iOS): "wraps" by length-prefixing and padding to
 * 256 bytes. The JVM tests use real RSA-2048 instead.
 */
object ToyRsa {
    fun wrap(plain: ByteArray): ByteArray {
        require(plain.size < 255)
        return byteArrayOf(plain.size.toByte()) + plain + ByteArray(255 - plain.size) { 0x5a }
    }

    val decryptor = RsaPkcs1Decryptor { cipher ->
        val length = cipher[0].toInt() and 0xff
        cipher.copyOfRange(1, 1 + length)
    }
}
