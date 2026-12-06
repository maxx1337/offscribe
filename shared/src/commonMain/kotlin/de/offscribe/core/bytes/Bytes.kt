package de.offscribe.core.bytes

// Little-endian helpers. Every integer on the Plaud wire and in its file header is little-endian.

fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xff

fun ByteArray.u16le(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

fun ByteArray.u32le(at: Int): Long =
    u8(at).toLong() or (u8(at + 1).toLong() shl 8) or (u8(at + 2).toLong() shl 16) or (u8(at + 3).toLong() shl 24)

fun ByteArray.i32le(at: Int): Int = u32le(at).toInt()

fun ByteArray.u64le(at: Int): Long = u32le(at) or (u32le(at + 4) shl 32)

fun u16le(value: Int): ByteArray {
    require(value in 0..0xffff) { "Value $value does not fit an unsigned 16-bit integer" }
    return byteArrayOf(value.toByte(), (value shr 8).toByte())
}

fun u32le(value: Long): ByteArray {
    require(value in 0..0xffffffffL) { "Value $value does not fit an unsigned 32-bit integer" }
    return ByteArray(4) { (value shr (it * 8)).toByte() }
}

fun u64le(value: Long): ByteArray = ByteArray(8) { (value ushr (it * 8)).toByte() }

private const val HEX = "0123456789abcdef"

fun ByteArray.toHex(): String = buildString(size * 2) {
    for (b in this@toHex) {
        append(HEX[(b.toInt() shr 4) and 0xf])
        append(HEX[b.toInt() and 0xf])
    }
}

/** Parses hex, ignoring whitespace and ':' separators (so RFC test vectors can be pasted as-is). */
fun String.hexToBytes(): ByteArray {
    val clean = filterNot { it.isWhitespace() || it == ':' }
    require(clean.length % 2 == 0) { "Hex string has an odd number of digits" }
    return ByteArray(clean.length / 2) { i ->
        val hi = clean[i * 2].digitToInt(16)
        val lo = clean[i * 2 + 1].digitToInt(16)
        ((hi shl 4) or lo).toByte()
    }
}

/** Compares in time independent of where the first difference is. */
fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}
