package de.offscribe.core.crypto

import javax.crypto.Cipher
import javax.crypto.spec.ChaCha20ParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** Our pure-Kotlin ChaCha20 / ChaCha20-Poly1305 must agree byte for byte with the JDK's implementations. */
class JcaCrossCheckTest {
    private val random = Random(2026)

    @Test
    fun chaCha20MatchesJdk() {
        repeat(200) {
            val key = random.nextBytes(32)
            val nonce = random.nextBytes(12)
            val counter = random.nextInt(0, Int.MAX_VALUE)
            val data = random.nextBytes(random.nextInt(0, 2000))
            val jdk = Cipher.getInstance("ChaCha20").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), ChaCha20ParameterSpec(nonce, counter))
                doFinal(data)
            }
            assertContentEquals(jdk, ChaCha20(key, nonce, counter.toLong()).process(data))
        }
    }

    @Test
    fun aeadMatchesJdkInBothDirections() {
        repeat(200) {
            val key = random.nextBytes(32)
            val nonce = random.nextBytes(12)
            val aad = random.nextBytes(random.nextInt(0, 40))
            val data = random.nextBytes(random.nextInt(0, 600))
            val jdk = Cipher.getInstance("ChaCha20-Poly1305").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
                updateAAD(aad)
                doFinal(data)
            }
            assertContentEquals(jdk, ChaCha20Poly1305.seal(key, nonce, aad, data))
            assertContentEquals(data, ChaCha20Poly1305.open(key, nonce, aad, jdk))
        }
    }
}
