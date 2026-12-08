package de.offscribe.core.crypto

import kotlin.io.encoding.Base64

/** Minimal PEM and DER helpers for the RSA key formats Plaud hands out. */
object Pem {
    data class Block(val label: String, val der: ByteArray)

    @Throws(IllegalArgumentException::class)
    fun decode(pem: String): Block {
        val begin = Regex("-----BEGIN ([A-Z0-9 ]+)-----").find(pem) ?: throw IllegalArgumentException("No PEM header")
        val label = begin.groupValues[1]
        val endMarker = "-----END $label-----"
        val end = pem.indexOf(endMarker, begin.range.last)
        require(end > 0) { "PEM footer missing" }
        val body = pem.substring(begin.range.last + 1, end).filterNot { it.isWhitespace() }
        return Block(label, Base64.decode(body))
    }

    fun encode(label: String, der: ByteArray): String = buildString {
        append("-----BEGIN ").append(label).append("-----\n")
        Base64.encode(der).chunked(64).forEach { append(it).append('\n') }
        append("-----END ").append(label).append("-----\n")
    }

    /** Returns PKCS#8 DER for an RSA private key given as `PRIVATE KEY` or `RSA PRIVATE KEY` PEM. */
    @Throws(IllegalArgumentException::class)
    fun rsaPrivateKeyPkcs8(pem: String): ByteArray {
        val block = decode(pem)
        return when (block.label) {
            "PRIVATE KEY" -> block.der
            "RSA PRIVATE KEY" -> wrapPkcs1InPkcs8(block.der)
            else -> throw IllegalArgumentException("Unsupported private key type: ${block.label}")
        }
    }

    /** PrivateKeyInfo ::= SEQUENCE { version 0, AlgorithmIdentifier rsaEncryption, OCTET STRING pkcs1 } */
    fun wrapPkcs1InPkcs8(pkcs1: ByteArray): ByteArray {
        val version = byteArrayOf(0x02, 0x01, 0x00)
        val algorithm = "300d06092a864886f70d0101010500".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val octets = der(0x04, pkcs1)
        return der(0x30, version + algorithm + octets)
    }

    /** Extracts the PKCS#1 RSAPrivateKey from PKCS#8 DER (needed by Apple's SecKeyCreateWithData). */
    @Throws(IllegalArgumentException::class)
    fun unwrapPkcs8ToPkcs1(pkcs8: ByteArray): ByteArray {
        val reader = DerReader(pkcs8)
        val outer = reader.read(0x30)
        val inner = DerReader(outer)
        inner.read(0x02) // version
        inner.read(0x30) // algorithm
        return inner.read(0x04)
    }

    private fun der(tag: Int, content: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + derLength(content.size) + content

    private fun derLength(length: Int): ByteArray = when {
        length < 0x80 -> byteArrayOf(length.toByte())
        length <= 0xff -> byteArrayOf(0x81.toByte(), length.toByte())
        length <= 0xffff -> byteArrayOf(0x82.toByte(), (length shr 8).toByte(), length.toByte())
        else -> byteArrayOf(0x83.toByte(), (length shr 16).toByte(), (length shr 8).toByte(), length.toByte())
    }

    private class DerReader(private val bytes: ByteArray) {
        private var pos = 0

        fun read(expectedTag: Int): ByteArray {
            require(pos < bytes.size && (bytes[pos].toInt() and 0xff) == expectedTag) { "Unexpected DER tag" }
            pos++
            var length = bytes[pos++].toInt() and 0xff
            if (length and 0x80 != 0) {
                val count = length and 0x7f
                require(count in 1..3) { "Unsupported DER length" }
                length = 0
                repeat(count) { length = (length shl 8) or (bytes[pos++].toInt() and 0xff) }
            }
            require(pos + length <= bytes.size) { "Truncated DER" }
            return bytes.copyOfRange(pos, pos + length).also { pos += length }
        }
    }
}
