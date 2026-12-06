package de.offscribe.core.plaud

/**
 * Everything the recorder checks before it hands out audio, obtained once from the Plaud
 * account (`sn-sign`, `gen_key`, the user ID). The private key itself stays in platform
 * secure storage and is only reachable through an [de.offscribe.core.crypto.RsaPkcs1Decryptor].
 */
class PlaudIdentity(
    /** 16 uppercase hex digits, as in the advertisement. */
    val serial: String,
    /** The account's bind token (Plaud user ID). */
    val bindingToken: String,
    /** Plaud's static RSA-2048 signature over the serial (256 bytes). */
    val serialSignature: ByteArray,
    /** The account's RSA public key as PEM text; sent only if the device asks (0xFE11). */
    val publicKeyPem: String,
) {
    init {
        require(Regex("^[0-9A-F]{16}$").matches(serial)) { "Serial must be 16 uppercase hex digits" }
        require(serialSignature.size == 256) { "Serial signature must be 256 bytes" }
    }
}
