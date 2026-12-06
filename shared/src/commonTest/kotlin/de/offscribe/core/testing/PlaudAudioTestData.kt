package de.offscribe.core.testing

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.crypto.ChaCha20

/** Builds encrypted "PLAUD.AI" version-1 files the way the recorder does. */
object PlaudAudioTestData {
    fun encrypt(
        ogg: ByteArray,
        contentKey: ByteArray,
        wrap: (ByteArray) -> ByteArray,
        channels: Int = 1,
        counter: Long = 0,
        segmentSize: Int = 0,
        /** What gets RSA-wrapped into the header; the recorder may prepend extra bytes to the key. */
        wrappedKey: ByteArray = contentKey,
    ): ByteArray {
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val header = ByteArray(512)
        "PLAUD.AI".encodeToByteArray().copyInto(header, 0)
        u16le(1).copyInto(header, 8)
        u16le(512).copyInto(header, 10)
        u16le(1).copyInto(header, 48)
        u16le(channels).copyInto(header, 50)
        u16le(1).copyInto(header, 52)
        u32le(2).copyInto(header, 54)
        u32le(counter).copyInto(header, 128)
        nonce.copyInto(header, 132)
        u32le(segmentSize.toLong()).copyInto(header, 144)
        wrap(wrappedKey).copyInto(header, 256)
        val body = if (segmentSize == 0) {
            ChaCha20(contentKey, nonce, counter).process(ogg)
        } else {
            ogg.toList().chunked(segmentSize).map { ChaCha20(contentKey, nonce, 0).process(it.toByteArray()) }
                .fold(ByteArray(0)) { acc, part -> acc + part }
        }
        return header + body
    }
}
