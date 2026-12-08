package de.offscribe.core.audio

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.crypto.ChaCha20
import de.offscribe.core.crypto.RsaPkcs1Decryptor

/**
 * The encrypted container a Plaud recorder stores and transfers ("PLAUD.AI", version 1).
 *
 * Layout (little-endian): magic[8] | version u16 | header size u16 (512) | ... | file type u16 @48 |
 * channels u16 @50 | encrypt type u16 @52 | duration s u32 @54 | ChaCha20 counter u32 @128 |
 * nonce[12] @132 | segment size u32 @144 | RSA-wrapped content key[256] @256 | ciphertext @512.
 * The body decrypts to Ogg Opus.
 */
class PlaudAudioHeader private constructor(
    val channels: Int,
    val durationSeconds: Long,
    val counter: Long,
    val nonce: ByteArray,
    val segmentSize: Long,
    val wrappedKey: ByteArray,
) {
    /** Unwraps the 32-byte content key. If the result is longer, the official app uses the last 32 bytes. */
    fun contentKey(rsa: RsaPkcs1Decryptor): ByteArray {
        val unwrapped = rsa.decrypt(wrappedKey)
        try {
            if (unwrapped.size < 32) throw InvalidAudioException("Content key does not match this identity")
            return unwrapped.copyOfRange(unwrapped.size - 32, unwrapped.size)
        } finally {
            unwrapped.fill(0)
        }
    }

    companion object {
        const val SIZE = 512
        val MAGIC = "PLAUD.AI".encodeToByteArray()

        @Throws(InvalidAudioException::class) // Swift: `try`, not a crash on a broken file
        fun parse(bytes: ByteArray): PlaudAudioHeader {
            if (bytes.size < SIZE) throw InvalidAudioException("Plaud audio header truncated")
            if (!bytes.copyOfRange(0, 8).contentEquals(MAGIC)) throw InvalidAudioException("Not a Plaud audio file")
            val version = bytes.u16le(8)
            if (version != 1) throw InvalidAudioException("Unsupported Plaud audio version $version (only RSA version 1 is implemented)")
            if (bytes.u16le(10) != SIZE) throw InvalidAudioException("Unexpected Plaud header size")
            if (bytes.u16le(48) != 1 || bytes.u16le(52) != 1) throw InvalidAudioException("Unsupported Plaud file or encryption type")
            val channels = bytes.u16le(50)
            if (channels !in 1..2) throw InvalidAudioException("Unsupported channel count $channels")
            return PlaudAudioHeader(
                channels = channels,
                durationSeconds = bytes.u32le(54),
                counter = bytes.u32le(128),
                nonce = bytes.copyOfRange(132, 144),
                segmentSize = bytes.u32le(144),
                wrappedKey = bytes.copyOfRange(256, 512),
            )
        }
    }
}

/**
 * Streaming decryptor for the body after the 512-byte header. Feed ciphertext in any chunk sizes.
 * With segment size 0 (every Note Pro file seen) the body is one ChaCha20 stream starting at the
 * header counter; otherwise each segment is encrypted on its own with the counter at 0.
 */
class PlaudAudioDecryptor(private val header: PlaudAudioHeader, contentKey: ByteArray) {
    private val key = contentKey.copyOf()
    private var cipher = newCipher()
    private var positionInSegment = 0L

    init {
        require(contentKey.size == 32) { "Content key must be 32 bytes" }
    }

    fun decrypt(chunk: ByteArray): ByteArray {
        if (header.segmentSize == 0L) return cipher.process(chunk)
        val out = ByteArray(chunk.size)
        var done = 0
        while (done < chunk.size) {
            if (positionInSegment == header.segmentSize) {
                cipher = newCipher()
                positionInSegment = 0
            }
            val take = minOf((header.segmentSize - positionInSegment).toInt(), chunk.size - done)
            cipher.process(chunk, done, take, out, done)
            done += take
            positionInSegment += take
        }
        return out
    }

    fun close() = key.fill(0)

    private fun newCipher() = ChaCha20(key, header.nonce, if (header.segmentSize == 0L) header.counter else 0)
}
