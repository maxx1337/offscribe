package de.offscribe.core.crypto

import de.offscribe.core.bytes.constantTimeEquals
import kotlin.io.encoding.Base64

class FernetException(message: String) : Exception(message)

/**
 * Opens a Fernet token (spec: github.com/fernet/spec, Spec.md): base64url of
 * `0x80 | timestamp u64 | IV[16] | AES-128-CBC ciphertext | HMAC-SHA256[32]`. The 32-byte key is
 * signing key[16] | encryption key[16]. Plaud's API wraps its answers in this when asked with
 * `X-Encrypt-Response: 1` (E-016). The timestamp is not checked (no clock trust needed here).
 */
object Fernet {
    @Throws(FernetException::class)
    fun decrypt(key: ByteArray, token: String): ByteArray {
        if (key.size != 32) throw FernetException("Fernet key must be 32 bytes")
        val data = try {
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(token.trim())
        } catch (e: IllegalArgumentException) {
            throw FernetException("Fernet token is not base64url")
        }
        if (data.size < 1 + 8 + 16 + 16 + 32 || (data.size - 57) % 16 != 0) throw FernetException("Fernet token has a wrong length")
        if (data[0] != 0x80.toByte()) throw FernetException("Unknown Fernet version")
        val signed = data.copyOfRange(0, data.size - 32)
        val mac = Sha256.hmac(key.copyOfRange(0, 16), signed)
        if (!constantTimeEquals(mac, data.copyOfRange(data.size - 32, data.size))) throw FernetException("Fernet token failed authentication")
        return try {
            Aes128(key.copyOfRange(16, 32)).decryptCbcPkcs7(data.copyOfRange(9, 25), data.copyOfRange(25, data.size - 32))
        } catch (e: IllegalArgumentException) {
            throw FernetException("Fernet token has bad padding")
        }
    }

    /** Fernet keys are written as base64url (44 characters). */
    @Throws(FernetException::class)
    fun key(base64Url: String): ByteArray = try {
        Base64.UrlSafe.decode(base64Url)
    } catch (e: IllegalArgumentException) {
        throw FernetException("Fernet key is not base64url")
    }
}
