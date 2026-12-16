package de.offscribe.core.audio

import de.offscribe.core.crypto.ChaCha20
import de.offscribe.core.crypto.Hkdf
import de.offscribe.core.crypto.JcaEccP256
import de.offscribe.core.crypto.Pem
import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import de.offscribe.core.testing.ToyRsa
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyAgreement
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Version 2 files (E-035), built with one assumed derivation ([PlaudAudioKeyV2]); synthetic keys only. */
class PlaudAudioV2Test {
    private fun pair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val account = pair()
    private val contentKey = ByteArray(32) { (it * 7 + 3).toByte() }
    private val ogg = OggTestData.opusFile(frames = 100)

    /** SEC 1 with the public key, as `user-safe-key` delivers it. */
    private fun sec1Pem(keys: KeyPair): String {
        val d = (keys.private as ECPrivateKey).s.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
        val point = JcaEccP256.encodePoint((keys.public as ECPublicKey).w)
        val inner = byteArrayOf(0x02, 0x01, 0x01, 0x04, 32) + d + byteArrayOf(0xa1.toByte(), 0x44, 0x03, 0x42, 0x00) + point
        return Pem.encode("EC PRIVATE KEY", byteArrayOf(0x30, inner.size.toByte()) + inner)
    }

    private fun file(): ByteArray {
        val eph = pair()
        val ephPoint = JcaEccP256.encodePoint((eph.public as ECPublicKey).w)
        val shared = KeyAgreement.getInstance("ECDH").apply { init(eph.private); doPhase(account.public, true) }.generateSecret()
        val okm = Hkdf.expand(Hkdf.extract(ephPoint, shared), PlaudAudioKeyV2.INFO, 44)
        val wrapped = ChaCha20(okm.copyOfRange(0, 32), okm.copyOfRange(32, 44), 0).process(contentKey)
        val bytes = PlaudAudioTestData.encrypt(ogg, contentKey, { ephPoint + wrapped + ByteArray(256 - 97) })
        bytes[8] = 2
        return bytes
    }

    private fun convert(bytes: ByteArray, converter: PlaudAudioConverter, chunk: Int): ByteArray {
        var out = ByteArray(0)
        bytes.toList().chunked(chunk).forEach { out += converter.feed(it.toByteArray()) }
        converter.finish()
        return out
    }

    @Test
    fun findsTheDerivationAndDecrypts() {
        val bytes = file()
        for (chunk in listOf(1, 3, 513, 4096)) {
            val converter = PlaudAudioConverter(ToyRsa.decryptor, JcaEccP256.fromPem(sec1Pem(account)))
            assertContentEquals(ogg, convert(bytes, converter, chunk), "chunk $chunk")
            assertEquals("Salt eph, ChaCha20 Zähler 0", converter.keyVariant)
        }
    }

    @Test
    fun publicKeyComesFromTheSec1Key() {
        assertContentEquals(JcaEccP256.encodePoint((account.public as ECPublicKey).w), JcaEccP256.fromPem(sec1Pem(account)).accountPublicKey)
    }

    @Test
    fun missingOrOtherAccountKeyIsReported() {
        val bytes = file()
        val missing = assertFailsWith<PlaudAudioEccKeyMissing> { convert(bytes, PlaudAudioConverter(ToyRsa.decryptor), 4096) }
        assertTrue("neu einrichten" in de.offscribe.core.errors.UserMessages.forCoreException(missing)!!)
        val other = assertFailsWith<InvalidAudioException> {
            convert(bytes, PlaudAudioConverter(ToyRsa.decryptor, JcaEccP256.fromPem(sec1Pem(pair()))), 4096)
        }
        assertTrue("no key derivation" in other.message!!, other.message)
    }
}
