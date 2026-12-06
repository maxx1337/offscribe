package de.offscribe.core.crypto

/**
 * RSA PKCS#1 v1.5 decryption with the user key Plaud issued (`gen_key`).
 *
 * The device uses it twice: to wrap the Bluetooth session secret and to wrap each
 * recording's content key. Implementations are platform code (JCA on Android/JVM,
 * Security.framework on iOS) so the private key can live in Keystore/Keychain.
 */
fun interface RsaPkcs1Decryptor {
    fun decrypt(ciphertext: ByteArray): ByteArray
}
