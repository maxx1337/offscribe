package de.offscribe.core.plaud

import de.offscribe.core.bytes.u64le
import de.offscribe.core.crypto.Aes128
import de.offscribe.core.crypto.Fernet
import de.offscribe.core.crypto.Sha256
import de.offscribe.core.json.Json
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaudKeySetupTest {
    private val serial = "8810ABCDEF012345"
    private val signature = ByteArray(256) { (it xor 0x5a).toByte() }
    private val privatePem = "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n"
    private val publicPem = "-----BEGIN PUBLIC KEY-----\nBBBB\n-----END PUBLIC KEY-----\n"

    private fun jwt(claims: Map<String, Any>): String {
        val url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        return url.encode("""{"alg":"HS256"}""".encodeToByteArray()) + "." + url.encode(Json.write(claims).encodeToByteArray()) + ".c2ln"
    }

    /** Fernet encryption the way Plaud's server does it (test-only; the app only decrypts). */
    private fun fernet(plain: String): String {
        val key = Fernet.key("8rRmMCskL3NaUiGr-UsmEEeI8NKH-ZfeGbpRGqSLpuI=")
        val iv = ByteArray(16) { (it * 3).toByte() }
        val data = plain.encodeToByteArray()
        val pad = 16 - data.size % 16
        val padded = data + ByteArray(pad) { pad.toByte() }
        val aes = Aes128(key.copyOfRange(16, 32))
        var previous = iv
        var cipher = ByteArray(0)
        for (at in padded.indices step 16) {
            val block = ByteArray(16) { (padded[at + it].toInt() xor previous[it].toInt()).toByte() }
            previous = aes.encryptBlock(block)
            cipher += previous
        }
        val timestamp = u64le(1_700_000_000L).reversedArray()
        val signed = byteArrayOf(0x80.toByte()) + timestamp + iv + cipher
        return Base64.UrlSafe.encode(signed + Sha256.hmac(key.copyOfRange(0, 16), signed))
    }

    private val b64 = Base64.Default

    @Test
    fun fullSetupWithRegionRedirect() {
        val token = jwt(mapOf("sub" to "u_123abc", "region" to "aws:eu-central-1", "typ" to "UT"))
        val setup = PlaudKeySetup(token, serial, needKeyPair = true)
        assertEquals("u_123abc", setup.bindingToken)

        val first = setup.nextRequest()!!
        assertEquals("https://api-euc1.plaud.ai/device-app/device/sn-sign", first.url)
        assertEquals("Bearer $token", first.headers["Authorization"])
        assertEquals("1", first.headers["X-Encrypt-Response"])
        assertEquals("""{"sns":["$serial"]}""", first.body)

        setup.accept(200, "1", fernet("""{"status":-302,"data":{"domains":{"api":"https://api-apse1.plaud.ai"}}}"""))
        assertEquals("https://api-apse1.plaud.ai/device-app/device/sn-sign", setup.nextRequest()!!.url)

        setup.accept(200, "1", fernet("""{"status":0,"data":{"signature":{"$serial":"${b64.encode(signature)}"}}}"""))
        val keys = setup.nextRequest()!!
        assertEquals("https://api-apse1.plaud.ai/device-app/e2ee/gen_key", keys.url)
        assertEquals("{}", keys.body)
        assertFalse(setup.isDone)

        setup.accept(
            200, "1",
            fernet("""{"status":0,"data":{"private_key_base64":"${b64.encode(privatePem.encodeToByteArray())}","public_key_base64":"${b64.encode(publicPem.encodeToByteArray())}"}}"""),
        )
        assertTrue(setup.isDone)
        assertNull(setup.nextRequest())
        assertContentEquals(signature, setup.serialSignature)
        assertEquals(privatePem, setup.privateKeyPem)
        assertEquals(publicPem, setup.publicKeyPem)
    }

    @Test
    fun secondRecorderOnlyNeedsItsSignature() {
        val setup = PlaudKeySetup(jwt(mapOf("sub" to "u_1")), serial, needKeyPair = false)
        assertEquals("https://api.plaud.ai/device-app/device/sn-sign", setup.nextRequest()!!.url)
        // Unencrypted answers are accepted too.
        setup.accept(200, null, """{"status":0,"data":{"signature":{"$serial":"${b64.encode(signature)}"}}}""")
        assertTrue(setup.isDone)
        assertNull(setup.privateKeyPem)
    }

    @Test
    fun refusesRedirectsAwayFromPlaud() {
        for (target in listOf("https://evil.example", "http://api.plaud.ai", "https://plaud.ai.evil.example", "https://api.plaud.ai@evil.example")) {
            val setup = PlaudKeySetup(jwt(mapOf("sub" to "u_1")), serial, needKeyPair = false)
            assertFailsWith<PlaudSetupException>(target) {
                setup.accept(200, "1", fernet("""{"status":-302,"data":{"domains":{"api":"$target"}}}"""))
            }
        }
    }

    @Test
    fun reportsErrors() {
        val token = jwt(mapOf("sub" to "u_1"))
        assertFailsWith<PlaudSetupException> { PlaudKeySetup(token, serial, false).accept(401, null, "") }
        assertFailsWith<PlaudSetupException> { PlaudKeySetup(token, serial, false).accept(200, "1", "kaputt") }
        assertFailsWith<PlaudSetupException> { PlaudKeySetup(token, serial, false).accept(200, null, """{"status":-1,"msg":"nein"}""") }
        assertFailsWith<PlaudSetupException> { PlaudKeySetup(token, serial, false).accept(200, null, """{"status":0,"data":{"signature":{}}}""") }
        assertFailsWith<PlaudSetupException> {
            PlaudKeySetup(token, serial, false).accept(200, null, """{"status":0,"data":{"signature":{"$serial":"${b64.encode(ByteArray(10))}"}}}""")
        }
        assertFailsWith<PlaudSetupException> { PlaudKeySetup("abc", serial, false) }
        assertFailsWith<PlaudSetupException> { PlaudKeySetup(jwt(mapOf("region" to "x")), serial, false) }
    }

    @Test
    fun loginViewStaysOnPlaud() {
        assertTrue(PlaudKeySetup.isAllowedUrl("https://web.plaud.ai/"))
        assertTrue(PlaudKeySetup.isAllowedUrl("https://plaud.ai/login?x=1"))
        assertFalse(PlaudKeySetup.isAllowedUrl("https://accounts.google.com/"))
        assertFalse(PlaudKeySetup.isAllowedUrl("https://web.plaud.ai.evil.com/"))
        assertFalse(PlaudKeySetup.isAllowedUrl("javascript:alert(1)"))
    }

    @Test
    fun accountFileRoundTrip() {
        val account = PlaudAccount("u_123", publicPem, emptyMap()).withSignature(serial, signature)
        val back = PlaudAccountCodec.decode(PlaudAccountCodec.encode(account))
        assertEquals("u_123", back.bindingToken)
        assertEquals(publicPem, back.publicKeyPem)
        assertContentEquals(signature, back.identity(serial)!!.serialSignature)
        assertNull(back.identity("8830000000000000"))
        assertFailsWith<IllegalArgumentException> { PlaudAccountCodec.decode("x") }
    }

    @Test
    fun eccKeyIsFetchedWithGetAndDescribedWithoutSecrets() {
        val setup = PlaudKeySetup(jwt(mapOf("sub" to "u_1")), serial, needKeyPair = false, needEccKey = true)
        setup.accept(200, "1", fernet("""{"status":0,"data":{"signature":{"$serial":"${b64.encode(signature)}"}}}"""))
        val ecc = setup.nextRequest()!!
        assertEquals("https://api.plaud.ai/device-app/device/security/user-safe-key", ecc.url)
        assertEquals("GET", ecc.method)
        assertEquals("", ecc.body)
        assertNull(ecc.headers["Content-Type"])
        val ecPrivate = "-----BEGIN EC PRIVATE KEY-----\nSECRETSECRET\n-----END EC PRIVATE KEY-----\n"
        val ecPublic = "-----BEGIN PUBLIC KEY-----\nPUBPUB\n-----END PUBLIC KEY-----\n"
        setup.accept(
            200, "1",
            fernet("""{"status":0,"data":{"safe_key":"${b64.encode(ecPrivate.encodeToByteArray())}","pub_key":"${b64.encode(ecPublic.encodeToByteArray())}","version":2}}"""),
        )
        assertTrue(setup.isDone)
        assertNull(setup.eccKeyProblem)
        val summary = setup.eccKeySummary!!
        assertTrue("safe_key: Base64 von PEM EC PRIVATE KEY" in summary, summary)
        assertTrue("pub_key: Base64 von PEM PUBLIC KEY" in summary && b64.encode(ecPublic.encodeToByteArray()) in summary, summary)
        assertTrue("version: Double 2.0" in summary, summary)
        assertTrue("SECRET" !in summary && b64.encode(ecPrivate.encodeToByteArray()) !in summary, summary)
        assertTrue(b64.encode(ecPrivate.encodeToByteArray()) in setup.eccKeyJson!!)
    }

    @Test
    fun eccKeyFailureKeepsTheRsaSetup() {
        val setup = PlaudKeySetup(jwt(mapOf("sub" to "u_1")), serial, needKeyPair = false, needEccKey = true)
        setup.accept(200, "1", fernet("""{"status":0,"data":{"signature":{"$serial":"${b64.encode(signature)}"}}}"""))
        setup.accept(404, null, "")
        assertTrue(setup.isDone)
        assertNull(setup.eccKeyJson)
        assertEquals("Plaud-Server antwortet mit HTTP 404", setup.eccKeyProblem)
        assertContentEquals(signature, setup.serialSignature)
    }

    @Test
    fun summaryNeverShowsPrivateKeysEvenUnderPublicNames() {
        val mixed = "-----BEGIN PUBLIC KEY-----\nP\n-----END PUBLIC KEY-----\n-----BEGIN EC PRIVATE KEY-----\nS\n-----END EC PRIVATE KEY-----"
        val text = PlaudEccKeyInfo.describe(mapOf("keys" to mixed, "pub_info" to mapOf("secret" to "abcdefgh12345678"), "pub" to "04ab"))
        assertTrue("BEGIN EC PRIVATE" !in text && "abcdefgh12345678" !in text, text)
        assertTrue("pub: Hex, 2 Byte = 04ab" in text, text)
        assertEquals(text, PlaudEccKeyInfo.describeJson(Json.write(mapOf("keys" to mixed, "pub_info" to mapOf("secret" to "abcdefgh12345678"), "pub" to "04ab"))))
    }
}
