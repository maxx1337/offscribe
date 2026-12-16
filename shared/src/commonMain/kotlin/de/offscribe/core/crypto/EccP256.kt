package de.offscribe.core.crypto

/**
 * P-256 for the ECC session of Plaud firmware V1.1.6 (E-035). Platform code (CryptoKit on iOS, JCA on Android/JVM)
 * so the account key stays in Keychain/Keystore-protected storage. Failures return an empty array: Kotlin cannot catch
 * a Swift error through this interface, and the core rejects empty results.
 */
interface EccP256 {
    /** A fresh ephemeral key pair for one connection. */
    fun createEphemeral(): EccEphemeralKey

    /** ECDSA P-256 with SHA-256 over [message] with the account key (`user-safe-key`), raw `r || s` (64 bytes). */
    fun signWithAccountKey(message: ByteArray): ByteArray

    /** The account's public key, uncompressed `04 || x || y` (65 bytes), or empty if unknown. */
    val accountPublicKey: ByteArray

    /** ECDH of the account key with [peerPublicKey] (uncompressed): shared x coordinate (32 bytes), or empty. */
    fun agreeWithAccountKey(peerPublicKey: ByteArray): ByteArray

    /** [count] bytes from the platform's secure random generator. */
    fun randomBytes(count: Int): ByteArray
}

interface EccEphemeralKey {
    /** Uncompressed public point `04 || x || y` (65 bytes). */
    val publicKey: ByteArray

    /** ECDH with [peerPublicKey] (uncompressed, 65 bytes): the shared x coordinate (32 bytes), or empty. */
    fun agree(peerPublicKey: ByteArray): ByteArray
}
