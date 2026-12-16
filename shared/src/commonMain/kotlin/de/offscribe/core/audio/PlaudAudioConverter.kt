package de.offscribe.core.audio

import de.offscribe.core.crypto.EccP256
import de.offscribe.core.crypto.RsaPkcs1Decryptor

/**
 * Turns a downloaded "PLAUD.AI" original into Ogg Opus, in chunks of any size, and checks every Ogg
 * page on the way ([OggValidator]): the file encryption has no MAC, so a wrong key or a damaged
 * transfer only shows here. The platform writes what [feed] returns to a new file and keeps the
 * original; if [feed] or [finish] throws, it deletes the new file. A failed or finished converter is
 * closed (content key wiped) and cannot be fed again.
 */
class PlaudAudioConverter(
    private val rsa: RsaPkcs1Decryptor,
    /** The account's ECC key for version 2 files (E-035); null if the setup did not get it. */
    private val ecc: EccP256? = null,
) {
    private var headerBytes = ByteArray(0)
    private var pendingHeader: PlaudAudioHeader? = null
    private var bodyStart = ByteArray(0)

    /** For version 2: which key derivation worked ([PlaudAudioKeyV2]), for the protocol notes. */
    var keyVariant: String? = null
        private set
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
            var parsed = pendingHeader
            if (parsed == null) {
                val need = PlaudAudioHeader.SIZE - headerBytes.size
                if (chunk.size < need) {
                    headerBytes += chunk
                    return ByteArray(0)
                }
                headerBytes += chunk.copyOfRange(0, need)
                body = chunk.copyOfRange(need, chunk.size)
                parsed = PlaudAudioHeader.parse(headerBytes)
                pendingHeader = parsed
            }
            val key = if (parsed.version == 2) {
                bodyStart += body
                if (bodyStart.size < OGG_MAGIC.size) return ByteArray(0)
                body = bodyStart
                bodyStart = ByteArray(0)
                versionTwoKey(parsed, body)
            } else {
                versionOneKey(parsed)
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

    private fun versionOneKey(parsed: PlaudAudioHeader): ByteArray = try {
        parsed.contentKey(rsa)
    } catch (e: InvalidAudioException) {
        throw e
    } catch (e: Exception) {
        // Platform RSA (JCA BadPaddingException, Security.framework) with a key that does not fit.
        throw InvalidAudioException("Content key does not match this identity")
    }

    /** Tries the [PlaudAudioKeyV2] candidates on the first body bytes and keeps the one that yields `OggS`. */
    private fun versionTwoKey(parsed: PlaudAudioHeader, firstBody: ByteArray): ByteArray {
        val ecc = ecc ?: throw InvalidAudioException("Plaud audio version 2 needs the account ECC key (set up Plaud again)")
        val candidates = PlaudAudioKeyV2.candidates(parsed, ecc)
        if (candidates.isEmpty()) throw InvalidAudioException("Plaud audio version 2: ECDH with the account key failed")
        val probe = firstBody.copyOfRange(0, OGG_MAGIC.size)
        var found: PlaudAudioKeyV2.Candidate? = null
        for (candidate in candidates) {
            val test = PlaudAudioDecryptor(parsed, candidate.key)
            val plain = test.decrypt(probe)
            test.close()
            if (found == null && plain.contentEquals(OGG_MAGIC)) found = candidate else candidate.key.fill(0)
        }
        if (found == null) {
            val tail = parsed.wrappedKey.copyOfRange(97, 256).count { it != 0.toByte() }
            throw InvalidAudioException(
                "Plaud audio version 2: no key derivation gave Ogg (${candidates.size} tried; file type ${parsed.fileType}, " +
                    "encrypt type ${parsed.encryptType}, segment ${parsed.segmentSize}, counter ${parsed.counter}, " +
                    "$tail non-zero bytes after the wrapped key)",
            )
        }
        keyVariant = found.label
        return found.key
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

    private companion object {
        val OGG_MAGIC = "OggS".encodeToByteArray()
    }
}
