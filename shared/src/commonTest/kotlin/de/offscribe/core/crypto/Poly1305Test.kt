package de.offscribe.core.crypto

import de.offscribe.core.bytes.hexToBytes
import de.offscribe.core.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals

class Poly1305Test {
    @Test
    fun rfc8439Vector() {
        // RFC 8439 section 2.5.2.
        val key = "85:d6:be:78:57:55:6d:33:7f:44:52:fe:42:d5:06:a8:01:03:80:8a:fb:0d:b2:fd:4a:bf:f6:af:41:49:f5:1b".hexToBytes()
        val mac = Poly1305(key)
        mac.update("Cryptographic Forum Research Group".encodeToByteArray())
        assertEquals("a8061dc1305136c6c22b8baf0c0127a9", mac.finish().toHex())
    }

    @Test
    fun incrementalUpdatesMatchOneShot() {
        val key = ByteArray(32) { (it * 7 + 3).toByte() }
        val message = ByteArray(100) { (it * 13).toByte() }
        val oneShot = Poly1305(key).apply { update(message) }.finish()
        val pieces = Poly1305(key).apply {
            update(message, 0, 5); update(message, 5, 16); update(message, 21, 40); update(message, 61, 39)
        }.finish()
        assertEquals(oneShot.toHex(), pieces.toHex())
    }

    @Test
    fun valuesNearTheModulusAreReduced() {
        // r = 0 makes the accumulator just the final pad addition; s = all ones checks the carry chain.
        val key = ByteArray(16) + ByteArray(16) { 0xff.toByte() }
        assertEquals("ffffffffffffffffffffffffffffffff", Poly1305(key).finish().toHex())
    }
}
