package de.offscribe.core.audio

import de.offscribe.core.crypto.RsaPkcs1Decryptor

/**
 * Turns a downloaded "PLAUD.AI" original into Ogg Opus, in chunks of any size, and checks every Ogg
 * page on the way ([OggValidator]): the file encryption has no MAC, so a wrong key or a damaged
 * transfer only shows here. The platform writes what [feed] returns to a new file and keeps the
 * original; if [feed] or [finish] throws, it deletes the new file. A failed or finished converter is
 * closed (content key wiped) and cannot be fed again.
 */
class PlaudAudioConverter(private val rsa: RsaPkcs1Decryptor) {
    private var headerBytes = ByteArray(0)
    private var decryptor: PlaudAudioDecryptor? = null
    private var validator: OggValidator? = null
    private val marks = PlaudMarkScanner()
    private var closed = false
    var header: PlaudAudioHeader? = null
        private set

    /** Marks set with the recorder's button (ms from the start), complete after [finish]. */
    val marksMillis: List<Long> get() = marks.marksMillis

    /** Returns the decrypted Ogg bytes of this chunk (empty while the header is still incomplete). */
    @Throws(InvalidAudioException::class)
    fun feed(chunk: ByteArray): ByteArray {
        check(!closed) { "Converter closed" }
        try {
            return feedOpen(chunk)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun feedOpen(chunk: ByteArray): ByteArray {
        var body = chunk
        if (decryptor == null) {
            val need = PlaudAudioHeader.SIZE - headerBytes.size
            if (chunk.size < need) {
                headerBytes += chunk
                return ByteArray(0)
            }
            headerBytes += chunk.copyOfRange(0, need)
            body = chunk.copyOfRange(need, chunk.size)
            val parsed = PlaudAudioHeader.parse(headerBytes)
            val key = try {
                parsed.contentKey(rsa)
            } catch (e: InvalidAudioException) {
                throw e
            } catch (e: Exception) {
                // Platform RSA (JCA BadPaddingException, Security.framework) with a key that does not fit.
                throw InvalidAudioException("Content key does not match this identity")
            }
            try {
                decryptor = PlaudAudioDecryptor(parsed, key)
            } finally {
                key.fill(0)
            }
            validator = OggValidator(parsed.channels)
            header = parsed
        }
        if (body.isEmpty()) return body
        val ogg = decryptor!!.decrypt(body)
        validator!!.feed(ogg)
        marks.feed(ogg)
        return ogg
    }

    /** Checks that the file ended cleanly and returns what the validator found. */
    @Throws(InvalidAudioException::class)
    fun finish(): OggValidator.Summary {
        val v = validator ?: throw InvalidAudioException("Plaud audio header truncated")
        try {
            return v.finish()
        } finally {
            close()
        }
    }

    fun close() {
        closed = true
        decryptor?.close()
        decryptor = null
    }
}
