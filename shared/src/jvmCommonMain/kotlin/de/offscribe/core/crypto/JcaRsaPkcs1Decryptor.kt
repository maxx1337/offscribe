package de.offscribe.core.crypto

import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher

/** RSA PKCS#1 v1.5 decryption via the Java Cryptography Architecture (JVM and Android). */
class JcaRsaPkcs1Decryptor(private val privateKey: PrivateKey) : RsaPkcs1Decryptor {
    override fun decrypt(ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, privateKey)
        return cipher.doFinal(ciphertext)
    }

    companion object {
        fun fromPem(pem: String): JcaRsaPkcs1Decryptor {
            val der = Pem.rsaPrivateKeyPkcs8(pem)
            try {
                val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
                return JcaRsaPkcs1Decryptor(key)
            } finally {
                der.fill(0)
            }
        }
    }
}
