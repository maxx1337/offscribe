package de.offscribe.core.audio

/** CRC-32 as used by Ogg pages: polynomial 0x04C11DB7, no reflection, initial value 0. */
object OggCrc {
    private val table = IntArray(256) { index ->
        var crc = index shl 24
        repeat(8) { crc = if (crc and (1 shl 31) != 0) (crc shl 1) xor 0x04c11db7 else crc shl 1 }
        crc
    }

    fun compute(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int {
        var crc = 0
        for (i in offset until offset + length) {
            crc = (crc shl 8) xor table[((crc ushr 24) xor (bytes[i].toInt() and 0xff)) and 0xff]
        }
        return crc
    }
}
