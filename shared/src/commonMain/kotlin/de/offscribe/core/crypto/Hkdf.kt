package de.offscribe.core.crypto

/** HKDF with HMAC-SHA256 (RFC 5869), checked against its test case 1 in `HkdfTest`. */
object Hkdf {
    fun extract(salt: ByteArray, inputKey: ByteArray): ByteArray =
        Sha256.hmac(if (salt.isEmpty()) ByteArray(32) else salt, inputKey)

    fun expand(pseudoRandomKey: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * 32) { "Invalid HKDF length" }
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var counter = 1
        while (written < length) {
            previous = Sha256.hmac(pseudoRandomKey, previous + info + byteArrayOf(counter.toByte()))
            val n = minOf(previous.size, length - written)
            previous.copyInto(out, written, 0, n)
            written += n
            counter++
        }
        return out
    }
}
