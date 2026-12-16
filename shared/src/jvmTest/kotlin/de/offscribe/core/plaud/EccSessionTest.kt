package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.crypto.ChaCha20Poly1305
import de.offscribe.core.crypto.JcaEccP256
import de.offscribe.core.crypto.Pem
import de.offscribe.core.testing.InMemoryLink
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyAgreement
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The ECC session of firmware V1.1.6 (E-035) against a simulated recorder with real P-256 (JCA). The recorder checks
 * `sig2` with the account's public key exactly as the capture of 2026-12-16 showed it, derives the session like [PA]
 * says and answers the handshake only when the packet authenticates with its (configurable) per-packet variant.
 */
class EccSessionTest {
    private val serial = "8830000000000001"
    private val token = "u_1"
    private val account: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun sec1Pem(key: ECPrivateKey): String {
        val d = key.s.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
        // SEC 1 ECPrivateKey { version 1, privateKey OCTET STRING } (parameters omitted), as `user-safe-key` labels it.
        val der = byteArrayOf(0x30, 37, 0x02, 0x01, 0x01, 0x04, 32) + d
        return Pem.encode("EC PRIVATE KEY", der)
    }

    private inner class FakeEccRecorder(
        val link: InMemoryLink,
        val variant: PlaudEccSessionCipher.Variant,
        val authMode: Int = 2,
        /** Drops the link on a packet it cannot authenticate, instead of ignoring it. */
        val dropsOnBadPacket: Boolean = false,
    ) {
        var signatureVerified = false
        var handshakesIgnored = 0

        suspend fun run() {
            val request = link.toDevice.receive()
            check(request.contentEquals(u16le(0xFE36) + byteArrayOf(0))) { "Expected 0xFE36 00" }
            val eph = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val ed = JcaEccP256.encodePoint((eph.public as java.security.interfaces.ECPublicKey).w)
            val nd = Random.nextBytes(16)
            link.toApp.send(u16le(0xFE30) + byteArrayOf(authMode.toByte(), 0) + nd + Random.nextBytes(64) + ed)
            val answer = link.toDevice.receive()
            check(answer.size == 2 + 145 && answer[0] == 0x31.toByte() && answer[1] == 0xFE.toByte()) { "Expected 0xFE31" }
            val na = answer.copyOfRange(2, 18)
            val sig2 = answer.copyOfRange(18, 82)
            val ea = answer.copyOfRange(82, 147)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(account.public)
            verifier.update(nd + na + serial.encodeToByteArray() + ed + ea)
            signatureVerified = verifier.verify(JcaEccP256.rawToDer(sig2))
            check(signatureVerified) { "sig2 does not verify" }
            link.toApp.send(u16le(0xFE34) + byteArrayOf(0, 0x0c))
            val agreement = KeyAgreement.getInstance("ECDH").apply { init(eph.private); doPhase(JcaEccP256.decodePoint(ea), true) }
            val material = PlaudEcc.deriveMaterial(agreement.generateSecret(), nd, na)
            val key = material.copyOfRange(0, 32); val nonce = material.copyOfRange(32, 44); val aad = material.copyOfRange(44, 56)
            var sendSeq = 0x80000000L
            while (true) {
                val packet = link.toDevice.receive()
                val seq = packet.copyOfRange(0, 4)
                val plain = runCatching {
                    ChaCha20Poly1305.open(key, variant.nonce(nonce, seq), variant.aad(aad, seq), packet.copyOfRange(4, packet.size))
                }.getOrNull()
                if (plain == null) {
                    if (dropsOnBadPacket) { link.toApp.close(PlaudLinkClosedException("Verbindung getrennt")); return }
                    handshakesIgnored++; continue
                }
                check(plain[0] == 1.toByte() && plain[1] == 1.toByte()) { "Expected the handshake" }
                val response = "010100001600051e0101000156000701".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                sendSeq++
                val out = u32le(sendSeq)
                link.toApp.send(out + ChaCha20Poly1305.seal(key, variant.nonce(nonce, out), variant.aad(aad, out), response))
            }
        }
    }

    private fun identity() = PlaudIdentity(serial, token, ByteArray(256), "-----BEGIN PUBLIC KEY-----\nX\n-----END PUBLIC KEY-----\n")

    @Test
    fun unlocksWithEveryCandidateVariant() = runTest {
        for (variant in PlaudEccSessionCipher.Variant.entries) {
            EccProbeMemory.reset()
            val link = InMemoryLink()
            val recorder = FakeEccRecorder(link, variant)
            val job = backgroundScope.launch { recorder.run() }
            val ecc = JcaEccP256.fromPem(sec1Pem(account.private as ECPrivateKey))
            val client = PlaudClient(link, identity(), { ByteArray(0) }, protocolVersion = 22, ecc = ecc)
            val info = client.unlock()
            assertEquals(22, info.protocolVersion, "variant $variant")
            assertTrue(recorder.signatureVerified)
            assertEquals(variant.ordinal, recorder.handshakesIgnored, "variant $variant")
            job.cancel()
        }
    }

    @Test
    fun nextConnectionTriesTheNextVariantAfterADrop() = runTest {
        EccProbeMemory.reset()
        val ecc = JcaEccP256.fromPem(sec1Pem(account.private as ECPrivateKey))
        val target = PlaudEccSessionCipher.Variant.XOR_END_BE
        repeat(target.ordinal) { attempt ->
            val link = InMemoryLink()
            val job = backgroundScope.launch { FakeEccRecorder(link, target, dropsOnBadPacket = true).run() }
            val e = assertFailsWith<PlaudUnlockInterrupted>("attempt $attempt") {
                PlaudClient(link, identity(), { ByteArray(0) }, 22, ecc = ecc).unlock()
            }
            assertTrue("nächste Verschlüsselungsvariante" in de.offscribe.core.errors.UserMessages.forCoreException(e)!!)
            job.cancel()
        }
        val link = InMemoryLink()
        val job = backgroundScope.launch { FakeEccRecorder(link, target, dropsOnBadPacket = true).run() }
        assertEquals(22, PlaudClient(link, identity(), { ByteArray(0) }, 22, ecc = ecc).unlock().protocolVersion)
        job.cancel()
        // The working variant is remembered: the next connection uses it first.
        val again = InMemoryLink()
        val job2 = backgroundScope.launch { FakeEccRecorder(again, target, dropsOnBadPacket = true).run() }
        assertEquals(22, PlaudClient(again, identity(), { ByteArray(0) }, 22, ecc = ecc).unlock().protocolVersion)
        job2.cancel()
    }

    @Test
    fun firstBindIsRefused() = runTest {
        val link = InMemoryLink()
        backgroundScope.launch { runCatching { FakeEccRecorder(link, PlaudEccSessionCipher.Variant.XOR_END_LE, authMode = 1).run() } }
        val client = PlaudClient(link, identity(), { ByteArray(0) }, 22, ecc = JcaEccP256.fromPem(sec1Pem(account.private as ECPrivateKey)))
        assertFailsWith<PlaudEccBindRequired> { client.unlock() }
    }

    @Test
    fun missingAccountKeyIsReported() = runTest {
        val client = PlaudClient(InMemoryLink(), identity(), { ByteArray(0) }, 22)
        val e = assertFailsWith<PlaudEccKeyMissing> { client.unlock() }
        assertTrue("neu einrichten" in de.offscribe.core.errors.UserMessages.forCoreException(e)!!)
    }

    @Test
    fun accountKeyPemFromStoredAnswer() {
        val pem = sec1Pem(account.private as ECPrivateKey)
        val json = """{"key_type":"x","key_version":1.0,"user_ecc_priv_base64":"${java.util.Base64.getEncoder().encodeToString(pem.toByteArray())}"}"""
        assertEquals(pem, PlaudEcc.accountKeyPem(json))
        val signature = JcaEccP256.fromPem(pem).signWithAccountKey("abc".toByteArray())
        assertEquals(64, signature.size)
        assertTrue(Signature.getInstance("SHA256withECDSA").apply { initVerify(account.public); update("abc".toByteArray()) }.verify(JcaEccP256.rawToDer(signature)))
    }

    @Test
    fun ecdhAgreesWithJca() {
        val ecc = JcaEccP256.fromPem(sec1Pem(account.private as ECPrivateKey))
        val a = ecc.createEphemeral()
        val b = ecc.createEphemeral()
        assertContentEquals(a.agree(b.publicKey), b.agree(a.publicKey))
        assertEquals(32, a.agree(b.publicKey).size)
        assertEquals(0, a.agree(ByteArray(65)).size)
    }
}
