package de.offscribe.core.crypto

import de.offscribe.core.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals

class HkdfTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** RFC 5869, appendix A.1 (test case 1). */
    @Test
    fun rfc5869TestCase1() {
        val prk = Hkdf.extract(hex("000102030405060708090a0b0c"), hex("0b".repeat(22)))
        assertEquals("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5", prk.toHex())
        val okm = Hkdf.expand(prk, hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.toHex())
    }

    /** RFC 5869, appendix A.3 (test case 3: no salt, no info). */
    @Test
    fun rfc5869TestCase3() {
        val prk = Hkdf.extract(ByteArray(0), hex("0b".repeat(22)))
        assertEquals("19ef24a32c717b167f33a91d6f648bdf96596776afdb6377ac434c1c293ccb04", prk.toHex())
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            Hkdf.expand(prk, ByteArray(0), 42).toHex(),
        )
    }
}
