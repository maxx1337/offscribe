package de.offscribe.core.crypto

import de.offscribe.core.bytes.i32le

/**
 * ChaCha20 stream cipher, RFC 8439 (IETF variant: 32-bit block counter, 96-bit nonce).
 *
 * The cipher is stateful: consecutive [process] calls continue the same keystream, so large
 * recordings can be decrypted chunk by chunk. Encryption and decryption are the same operation.
 */
class ChaCha20(key: ByteArray, nonce: ByteArray, initialCounter: Long = 0) {
    private val input = IntArray(16)
    private val working = IntArray(16)
    private val keystream = ByteArray(BLOCK_SIZE)
    private var keystreamPos = BLOCK_SIZE
    private var counter = initialCounter

    init {
        require(key.size == 32) { "ChaCha20 key must be 32 bytes" }
        require(nonce.size == 12) { "ChaCha20 nonce must be 12 bytes" }
        require(initialCounter in 0..0xffffffffL) { "ChaCha20 counter must be an unsigned 32-bit value" }
        input[0] = 0x61707865
        input[1] = 0x3320646e
        input[2] = 0x79622d32
        input[3] = 0x6b206574
        for (i in 0 until 8) input[4 + i] = key.i32le(i * 4)
        for (i in 0 until 3) input[13 + i] = nonce.i32le(i * 4)
    }

    /** XORs [length] bytes of [data] from [offset] with the keystream into [out] at [outOffset]. */
    fun process(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
        out: ByteArray = ByteArray(length),
        outOffset: Int = 0,
    ): ByteArray {
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Input range out of bounds" }
        require(outOffset >= 0 && outOffset + length <= out.size) { "Output range out of bounds" }
        for (i in 0 until length) {
            if (keystreamPos == BLOCK_SIZE) nextBlock()
            out[outOffset + i] = (data[offset + i].toInt() xor keystream[keystreamPos++].toInt()).toByte()
        }
        return out
    }

    private fun nextBlock() {
        check(counter <= 0xffffffffL) { "ChaCha20 block counter exhausted" }
        input[12] = counter.toInt()
        input.copyInto(working)
        repeat(10) {
            quarterRound(0, 4, 8, 12); quarterRound(1, 5, 9, 13); quarterRound(2, 6, 10, 14); quarterRound(3, 7, 11, 15)
            quarterRound(0, 5, 10, 15); quarterRound(1, 6, 11, 12); quarterRound(2, 7, 8, 13); quarterRound(3, 4, 9, 14)
        }
        for (i in 0 until 16) {
            val v = working[i] + input[i]
            keystream[i * 4] = v.toByte()
            keystream[i * 4 + 1] = (v ushr 8).toByte()
            keystream[i * 4 + 2] = (v ushr 16).toByte()
            keystream[i * 4 + 3] = (v ushr 24).toByte()
        }
        counter++
        keystreamPos = 0
    }

    private fun quarterRound(a: Int, b: Int, c: Int, d: Int) {
        val w = working
        w[a] += w[b]; w[d] = rotl(w[d] xor w[a], 16)
        w[c] += w[d]; w[b] = rotl(w[b] xor w[c], 12)
        w[a] += w[b]; w[d] = rotl(w[d] xor w[a], 8)
        w[c] += w[d]; w[b] = rotl(w[b] xor w[c], 7)
    }

    private fun rotl(x: Int, n: Int): Int = (x shl n) or (x ushr (32 - n))

    companion object {
        const val BLOCK_SIZE = 64
    }
}
