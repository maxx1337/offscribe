package de.offscribe.core.crypto

/**
 * AES-128 (FIPS 197) block cipher and CBC decryption with PKCS#7 padding, in plain Kotlin. Only used
 * to open the Fernet envelope of the one-time Plaud key setup (E-016), never for user data.
 * Checked against the FIPS 197 vector, NIST SP 800-38A and the JDK.
 */
class Aes128(key: ByteArray) {
    private val roundKeys = IntArray(44)

    init {
        require(key.size == 16) { "AES-128 needs a 16-byte key" }
        for (i in 0 until 4) roundKeys[i] = word(key, i * 4)
        for (i in 4 until 44) {
            var t = roundKeys[i - 1]
            if (i % 4 == 0) t = subWord(t.rotateLeft(8)) xor (RCON[i / 4 - 1] shl 24)
            roundKeys[i] = roundKeys[i - 4] xor t
        }
    }

    fun encryptBlock(input: ByteArray, inOffset: Int = 0): ByteArray {
        val s = state(input, inOffset)
        addRoundKey(s, 0)
        for (round in 1 until 10) {
            subBytes(s, SBOX); shiftRows(s); mixColumns(s); addRoundKey(s, round)
        }
        subBytes(s, SBOX); shiftRows(s); addRoundKey(s, 10)
        return s
    }

    fun decryptBlock(input: ByteArray, inOffset: Int = 0): ByteArray {
        val s = state(input, inOffset)
        addRoundKey(s, 10)
        for (round in 9 downTo 1) {
            invShiftRows(s); subBytes(s, INV_SBOX); addRoundKey(s, round); invMixColumns(s)
        }
        invShiftRows(s); subBytes(s, INV_SBOX); addRoundKey(s, 0)
        return s
    }

    /** CBC decryption with PKCS#7 padding. Throws [IllegalArgumentException] on bad length or padding. */
    fun decryptCbcPkcs7(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size == 16) { "IV must be 16 bytes" }
        require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0) { "Ciphertext is not a whole number of blocks" }
        val out = ByteArray(ciphertext.size)
        var previous = iv
        for (at in ciphertext.indices step 16) {
            val plain = decryptBlock(ciphertext, at)
            for (i in 0 until 16) out[at + i] = (plain[i].toInt() xor previous[i].toInt()).toByte()
            previous = ciphertext.copyOfRange(at, at + 16)
        }
        val pad = out.last().toInt() and 0xff
        require(pad in 1..16 && (out.size - pad until out.size).all { (out[it].toInt() and 0xff) == pad }) { "Bad padding" }
        return out.copyOfRange(0, out.size - pad)
    }

    private fun state(input: ByteArray, offset: Int): ByteArray {
        require(input.size - offset >= 16) { "Block must be 16 bytes" }
        return input.copyOfRange(offset, offset + 16)
    }

    private fun addRoundKey(s: ByteArray, round: Int) {
        for (c in 0 until 4) {
            val k = roundKeys[round * 4 + c]
            for (r in 0 until 4) s[c * 4 + r] = (s[c * 4 + r].toInt() xor (k ushr (24 - 8 * r))).toByte()
        }
    }

    private fun subBytes(s: ByteArray, box: IntArray) {
        for (i in 0 until 16) s[i] = box[s[i].toInt() and 0xff].toByte()
    }

    // State is column-major: s[c * 4 + r].
    private fun shiftRows(s: ByteArray) {
        val t = s.copyOf()
        for (r in 1 until 4) for (c in 0 until 4) s[c * 4 + r] = t[((c + r) % 4) * 4 + r]
    }

    private fun invShiftRows(s: ByteArray) {
        val t = s.copyOf()
        for (r in 1 until 4) for (c in 0 until 4) s[((c + r) % 4) * 4 + r] = t[c * 4 + r]
    }

    private fun mixColumns(s: ByteArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4].toInt() and 0xff; val a1 = s[c * 4 + 1].toInt() and 0xff
            val a2 = s[c * 4 + 2].toInt() and 0xff; val a3 = s[c * 4 + 3].toInt() and 0xff
            s[c * 4] = (mul(a0, 2) xor mul(a1, 3) xor a2 xor a3).toByte()
            s[c * 4 + 1] = (a0 xor mul(a1, 2) xor mul(a2, 3) xor a3).toByte()
            s[c * 4 + 2] = (a0 xor a1 xor mul(a2, 2) xor mul(a3, 3)).toByte()
            s[c * 4 + 3] = (mul(a0, 3) xor a1 xor a2 xor mul(a3, 2)).toByte()
        }
    }

    private fun invMixColumns(s: ByteArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4].toInt() and 0xff; val a1 = s[c * 4 + 1].toInt() and 0xff
            val a2 = s[c * 4 + 2].toInt() and 0xff; val a3 = s[c * 4 + 3].toInt() and 0xff
            s[c * 4] = (mul(a0, 14) xor mul(a1, 11) xor mul(a2, 13) xor mul(a3, 9)).toByte()
            s[c * 4 + 1] = (mul(a0, 9) xor mul(a1, 14) xor mul(a2, 11) xor mul(a3, 13)).toByte()
            s[c * 4 + 2] = (mul(a0, 13) xor mul(a1, 9) xor mul(a2, 14) xor mul(a3, 11)).toByte()
            s[c * 4 + 3] = (mul(a0, 11) xor mul(a1, 13) xor mul(a2, 9) xor mul(a3, 14)).toByte()
        }
    }

    private companion object {
        val RCON = intArrayOf(0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1b, 0x36)
        val SBOX = IntArray(256)
        val INV_SBOX = IntArray(256)

        init {
            // S-box from the GF(2^8) inverse and the affine transform (FIPS 197, 5.1.1).
            for (x in 0 until 256) {
                val inv = if (x == 0) 0 else (1 until 256).first { mul(x, it) == 1 }
                var b = inv
                var res = inv
                repeat(4) { b = ((b shl 1) or (b ushr 7)) and 0xff; res = res xor b }
                res = res xor 0x63
                SBOX[x] = res
                INV_SBOX[res] = x
            }
        }

        fun mul(a: Int, b: Int): Int {
            var x = a; var y = b; var p = 0
            while (y != 0) {
                if (y and 1 != 0) p = p xor x
                x = x shl 1
                if (x and 0x100 != 0) x = x xor 0x11b
                y = y ushr 1
            }
            return p
        }

        fun word(b: ByteArray, at: Int) = ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or
            ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)

        fun subWord(w: Int) = (SBOX[(w ushr 24) and 0xff] shl 24) or (SBOX[(w ushr 16) and 0xff] shl 16) or
            (SBOX[(w ushr 8) and 0xff] shl 8) or SBOX[w and 0xff]
    }
}
