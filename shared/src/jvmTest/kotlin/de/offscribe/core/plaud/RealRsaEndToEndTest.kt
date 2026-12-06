package de.offscribe.core.plaud

import de.offscribe.core.audio.OggValidator
import de.offscribe.core.audio.PlaudAudioDecryptor
import de.offscribe.core.audio.PlaudAudioHeader
import de.offscribe.core.crypto.JcaRsaPkcs1Decryptor
import de.offscribe.core.crypto.JcaRsaTest
import de.offscribe.core.crypto.Pem
import de.offscribe.core.testing.FakePlaudDevice
import de.offscribe.core.testing.InMemoryLink
import de.offscribe.core.testing.OggTestData
import de.offscribe.core.testing.PlaudAudioTestData
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The full device flow with real RSA-2048 PKCS#1 v1.5, as the recorder does it. */
class RealRsaEndToEndTest {
    @Test
    fun unlockAndDecryptWithRealRsa() = runTest {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val wrap = { plain: ByteArray -> JcaRsaTest.encrypt(keyPair.public, plain) }
        val rsa = JcaRsaPkcs1Decryptor.fromPem(Pem.encode("PRIVATE KEY", keyPair.private.encoded))

        val ogg = OggTestData.opusFile(channels = 2, frames = 75)
        val contentKey = ByteArray(32) { (it * 9).toByte() }
        val file = PlaudAudioTestData.encrypt(ogg, contentKey, wrap, channels = 2)
        val signature = ByteArray(256) { 0x42 }
        val identity = PlaudIdentity("8810000000000001", "u1", signature, Pem.encode("PUBLIC KEY", keyPair.public.encoded))

        val link = InMemoryLink()
        val device = FakePlaudDevice(link, wrap, signature, "u1", mapOf(1L to file), FakePlaudDevice.Options(asksForPublicKey = true))
        backgroundScope.launch { device.run() }

        val client = PlaudClient(link, identity, rsa, protocolVersion = 20)
        client.unlock()
        val recording = client.listRecordings().single()
        val bytes = ArrayList<Byte>()
        client.download(recording, { _, chunk -> bytes.addAll(chunk.toList()) })

        val downloaded = bytes.toByteArray()
        val header = PlaudAudioHeader.parse(downloaded)
        val audio = PlaudAudioDecryptor(header, header.contentKey(rsa)).decrypt(downloaded.copyOfRange(512, downloaded.size))
        assertContentEquals(ogg, audio)
        assertEquals(2, OggValidator(2).apply { feed(audio) }.finish().opusChannels)
    }
}
