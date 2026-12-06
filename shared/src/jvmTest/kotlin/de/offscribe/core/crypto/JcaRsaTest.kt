package de.offscribe.core.crypto

import java.security.KeyPairGenerator
import java.security.PublicKey
import javax.crypto.Cipher
import kotlin.test.Test
import kotlin.test.assertContentEquals

class JcaRsaTest {
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    @Test
    fun decryptsWithPkcs8AndPkcs1Pem() {
        val secret = ByteArray(80) { it.toByte() }
        val ciphertext = encrypt(keyPair.public, secret)
        val pkcs8 = keyPair.private.encoded
        val pkcs8Pem = Pem.encode("PRIVATE KEY", pkcs8)
        val pkcs1Pem = Pem.encode("RSA PRIVATE KEY", Pem.unwrapPkcs8ToPkcs1(pkcs8))
        assertContentEquals(secret, JcaRsaPkcs1Decryptor.fromPem(pkcs8Pem).decrypt(ciphertext))
        assertContentEquals(secret, JcaRsaPkcs1Decryptor.fromPem(pkcs1Pem).decrypt(ciphertext))
    }

    companion object {
        fun encrypt(key: PublicKey, plain: ByteArray): ByteArray =
            Cipher.getInstance("RSA/ECB/PKCS1Padding").run { init(Cipher.ENCRYPT_MODE, key); doFinal(plain) }
    }
}
