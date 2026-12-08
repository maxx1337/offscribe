package de.offscribe.core.crypto

import de.offscribe.core.bytes.hexToBytes
import de.offscribe.core.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Sha256AesFernetTest {
    @Test
    fun sha256Vectors() {
        // FIPS 180-4 examples (NIST CSRC "SHA256.pdf") and the empty string.
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hash(ByteArray(0)).toHex())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hash("abc".encodeToByteArray()).toHex())
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()).toHex(),
        )
        // One million 'a', fed in odd pieces.
        val digest = Sha256()
        val piece = ByteArray(997) { 'a'.code.toByte() }
        var left = 1_000_000
        while (left > 0) { val n = minOf(left, piece.size); digest.update(piece, 0, n); left -= n }
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", digest.digest().toHex())
    }

    @Test
    fun hmacRfc4231() {
        // Test case 1 and 6 (key longer than the block size).
        assertEquals(
            "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            Sha256.hmac(ByteArray(20) { 0x0b }, "Hi There".encodeToByteArray()).toHex(),
        )
        assertEquals(
            "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54",
            Sha256.hmac(ByteArray(131) { 0xaa.toByte() }, "Test Using Larger Than Block-Size Key - Hash Key First".encodeToByteArray()).toHex(),
        )
    }

    @Test
    fun aesFips197AndSp80038a() {
        // FIPS 197 appendix C.1.
        val aes = Aes128("000102030405060708090a0b0c0d0e0f".hexToBytes())
        val plain = "00112233445566778899aabbccddeeff".hexToBytes()
        assertEquals("69c4e0d86a7b0430d8cdb78070b4c55a", aes.encryptBlock(plain).toHex())
        assertEquals(plain.toHex(), aes.decryptBlock("69c4e0d86a7b0430d8cdb78070b4c55a".hexToBytes()).toHex())
        // SP 800-38A F.2.2 (CBC-AES128 decrypt), first block; padding check needs a full padded message,
        // so check the raw block chain here via decryptBlock.
        val key = Aes128("2b7e151628aed2a6abf7158809cf4f3c".hexToBytes())
        val iv = "000102030405060708090a0b0c0d0e0f".hexToBytes()
        val block = key.decryptBlock("7649abac8119b246cee98e9b12e9197d".hexToBytes())
        assertEquals("6bc1bee22e409f96e93d7e117393172a", ByteArray(16) { (block[it].toInt() xor iv[it].toInt()).toByte() }.toHex())
    }

    @Test
    fun fernetSpecVector() {
        // github.com/fernet/spec, generate.json / verify.json.
        val key = Fernet.key("cw_0x689RpI-jtRR7oE8h_eQsKImvJapLeSbXpwF4e4=")
        val token = "gAAAAAAdwJ6wAAECAwQFBgcICQoLDA0ODy021cpGVWKZ_eEwCGM4BLLF_5CV9dOPmrhuVUPgJobwOz7JcbmrR64jVmpU4IwqDA=="
        assertEquals("hello", Fernet.decrypt(key, token).decodeToString())
        // Made with Python cryptography's Fernet (timestamp 1700000000, IV 00..0f): multi-block, UTF-8.
        val long = "gAAAAABlU_EAAAECAwQFBgcICQoLDA0ODzFK_aj5gBxmevtueLN94ZW3WpnyRUzouMTrV15t4kDShQceGsLVW4EreWkHV-qUqdkTlD64j8CPMolPvlxDzB-JyKq33xNV9gzmTGEcDl9IsBFEvZs_6e6hZNwxewxQyw=="
        assertEquals("{\"status\":0,\"data\":{\"x\":\"ä, 32 Bytes und mehr als ein Block\"}}", Fernet.decrypt(key, long).decodeToString())
    }

    @Test
    fun fernetRejectsTamperingAndWrongKeys() {
        val key = Fernet.key("cw_0x689RpI-jtRR7oE8h_eQsKImvJapLeSbXpwF4e4=")
        val token = "gAAAAAAdwJ6wAAECAwQFBgcICQoLDA0ODy021cpGVWKZ_eEwCGM4BLLF_5CV9dOPmrhuVUPgJobwOz7JcbmrR64jVmpU4IwqDA=="
        assertFailsWith<FernetException> { Fernet.decrypt(key, token.replaceRange(30, 31, if (token[30] == 'A') "B" else "A")) }
        assertFailsWith<FernetException> { Fernet.decrypt(ByteArray(32), token) }
        assertFailsWith<FernetException> { Fernet.decrypt(key, "nicht base64 !") }
        assertFailsWith<FernetException> { Fernet.decrypt(key, token.substring(0, 40)) }
    }
}
