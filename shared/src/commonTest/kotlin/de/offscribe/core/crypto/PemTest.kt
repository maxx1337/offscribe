package de.offscribe.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PemTest {
    private val fakePkcs1 = ByteArray(300) { (it * 31).toByte() }

    @Test
    fun pkcs1WrapsIntoPkcs8AndBack() {
        val pkcs8 = Pem.wrapPkcs1InPkcs8(fakePkcs1)
        assertContentEquals(fakePkcs1, Pem.unwrapPkcs8ToPkcs1(pkcs8))
    }

    @Test
    fun bothPemLabelsYieldPkcs8() {
        val pkcs8 = Pem.wrapPkcs1InPkcs8(fakePkcs1)
        assertContentEquals(pkcs8, Pem.rsaPrivateKeyPkcs8(Pem.encode("PRIVATE KEY", pkcs8)))
        assertContentEquals(pkcs8, Pem.rsaPrivateKeyPkcs8(Pem.encode("RSA PRIVATE KEY", fakePkcs1)))
    }

    @Test
    fun decodeToleratesSurroundingText() {
        val pem = "junk\n" + Pem.encode("PUBLIC KEY", byteArrayOf(1, 2, 3)) + "trailer"
        val block = Pem.decode(pem)
        assertEquals("PUBLIC KEY", block.label)
        assertContentEquals(byteArrayOf(1, 2, 3), block.der)
    }

    @Test
    fun otherKeyTypesAreRejected() {
        assertFailsWith<IllegalArgumentException> { Pem.rsaPrivateKeyPkcs8(Pem.encode("EC PRIVATE KEY", byteArrayOf(1))) }
    }
}
