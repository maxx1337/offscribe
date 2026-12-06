package de.offscribe.core.crypto

import de.offscribe.core.bytes.u32le

/**
 * Poly1305 one-time authenticator, RFC 8439 section 2.5.
 *
 * 26-bit limb arithmetic (the "donna-32" layout). Products fit in a signed 64-bit Long:
 * limbs stay below 2^27 and r*5 below 2^29, so each sum of five products stays below 2^59.
 */
class Poly1305(key: ByteArray) {
    private val r0: Long
    private val r1: Long
    private val r2: Long
    private val r3: Long
    private val r4: Long
    private val pad = LongArray(4)
    private var h0 = 0L
    private var h1 = 0L
    private var h2 = 0L
    private var h3 = 0L
    private var h4 = 0L
    private val buffer = ByteArray(16)
    private var buffered = 0
    private var finished = false

    init {
        require(key.size == 32) { "Poly1305 key must be 32 bytes" }
        r0 = key.u32le(0) and 0x3ffffff
        r1 = (key.u32le(3) ushr 2) and 0x3ffff03
        r2 = (key.u32le(6) ushr 4) and 0x3ffc0ff
        r3 = (key.u32le(9) ushr 6) and 0x3f03fff
        r4 = (key.u32le(12) ushr 8) and 0x00fffff
        for (i in 0 until 4) pad[i] = key.u32le(16 + i * 4)
    }

    fun update(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        check(!finished) { "Poly1305 already finished" }
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Input range out of bounds" }
        var pos = offset
        var remaining = length
        if (buffered > 0) {
            val take = minOf(16 - buffered, remaining)
            data.copyInto(buffer, buffered, pos, pos + take)
            buffered += take; pos += take; remaining -= take
            if (buffered == 16) { block(buffer, 0, FULL_BLOCK_BIT); buffered = 0 }
        }
        while (remaining >= 16) {
            block(data, pos, FULL_BLOCK_BIT)
            pos += 16; remaining -= 16
        }
        if (remaining > 0) {
            data.copyInto(buffer, 0, pos, pos + remaining)
            buffered = remaining
        }
    }

    fun finish(): ByteArray {
        check(!finished) { "Poly1305 already finished" }
        finished = true
        if (buffered > 0) {
            buffer[buffered] = 1
            buffer.fill(0, buffered + 1, 16)
            block(buffer, 0, 0)
        }
        val mask = 0x3ffffffL
        var c: Long
        c = h1 ushr 26; h1 = h1 and mask
        h2 += c; c = h2 ushr 26; h2 = h2 and mask
        h3 += c; c = h3 ushr 26; h3 = h3 and mask
        h4 += c; c = h4 ushr 26; h4 = h4 and mask
        h0 += c * 5; c = h0 ushr 26; h0 = h0 and mask
        h1 += c

        // Compute h + -p and keep it if it did not go negative, i.e. reduce h modulo 2^130 - 5.
        var g0 = h0 + 5; c = g0 ushr 26; g0 = g0 and mask
        var g1 = h1 + c; c = g1 ushr 26; g1 = g1 and mask
        var g2 = h2 + c; c = g2 ushr 26; g2 = g2 and mask
        var g3 = h3 + c; c = g3 ushr 26; g3 = g3 and mask
        val g4 = h4 + c - (1L shl 26)
        val keepH = g4 shr 63 // all ones if g4 < 0 (h < p), else 0
        h0 = (h0 and keepH) or (g0 and keepH.inv())
        h1 = (h1 and keepH) or (g1 and keepH.inv())
        h2 = (h2 and keepH) or (g2 and keepH.inv())
        h3 = (h3 and keepH) or (g3 and keepH.inv())
        h4 = (h4 and keepH) or (g4 and keepH.inv())

        val m32 = 0xffffffffL
        val w0 = (h0 or (h1 shl 26)) and m32
        val w1 = ((h1 ushr 6) or (h2 shl 20)) and m32
        val w2 = ((h2 ushr 12) or (h3 shl 14)) and m32
        val w3 = ((h3 ushr 18) or (h4 shl 8)) and m32

        val tag = ByteArray(16)
        var f = w0 + pad[0]
        writeLe32(tag, 0, f)
        f = w1 + pad[1] + (f ushr 32)
        writeLe32(tag, 4, f)
        f = w2 + pad[2] + (f ushr 32)
        writeLe32(tag, 8, f)
        f = w3 + pad[3] + (f ushr 32)
        writeLe32(tag, 12, f)
        return tag
    }

    private fun block(m: ByteArray, at: Int, hibit: Long) {
        h0 += m.u32le(at) and 0x3ffffff
        h1 += (m.u32le(at + 3) ushr 2) and 0x3ffffff
        h2 += (m.u32le(at + 6) ushr 4) and 0x3ffffff
        h3 += (m.u32le(at + 9) ushr 6) and 0x3ffffff
        h4 += (m.u32le(at + 12) ushr 8) or hibit

        val s1 = r1 * 5
        val s2 = r2 * 5
        val s3 = r3 * 5
        val s4 = r4 * 5
        var d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
        var d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
        var d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
        var d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
        var d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0

        val mask = 0x3ffffffL
        var c = d0 ushr 26; h0 = d0 and mask
        d1 += c; c = d1 ushr 26; h1 = d1 and mask
        d2 += c; c = d2 ushr 26; h2 = d2 and mask
        d3 += c; c = d3 ushr 26; h3 = d3 and mask
        d4 += c; c = d4 ushr 26; h4 = d4 and mask
        h0 += c * 5; c = h0 ushr 26; h0 = h0 and mask
        h1 += c
    }

    private fun writeLe32(out: ByteArray, at: Int, value: Long) {
        for (i in 0 until 4) out[at + i] = (value ushr (8 * i)).toByte()
    }

    private companion object {
        const val FULL_BLOCK_BIT = 1L shl 24
    }
}
