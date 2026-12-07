package de.offscribe.core.crypto

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** SHA-256, HMAC-SHA256 and AES-128-CBC (setup only, E-016) must agree with the JDK. */
class JcaSetupCryptoCrossCheckTest {
    private val random = Random(816)

    @Test
    fun sha256AndHmacMatchJdk() {
        repeat(300) {
            val data = random.nextBytes(random.nextInt(0, 300))
            val key = random.nextBytes(random.nextInt(0, 150))
            assertContentEquals(MessageDigest.getInstance("SHA-256").digest(data), Sha256.hash(data))
            if (key.isNotEmpty()) {
                val jdk = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
                assertContentEquals(jdk, Sha256.hmac(key, data))
            }
        }
    }

    @Test
    fun aesCbcMatchesJdk() {
        repeat(200) {
            val key = random.nextBytes(16)
            val iv = random.nextBytes(16)
            val data = random.nextBytes(random.nextInt(0, 200))
            val sealed = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(data)
            }
            assertContentEquals(data, Aes128(key).decryptCbcPkcs7(iv, sealed))
            val block = random.nextBytes(16)
            val jdkBlock = Cipher.getInstance("AES/ECB/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")); doFinal(block) }
            assertContentEquals(jdkBlock, Aes128(key).encryptBlock(block))
        }
    }
}
