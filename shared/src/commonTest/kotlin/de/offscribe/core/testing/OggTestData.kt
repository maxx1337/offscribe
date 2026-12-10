package de.offscribe.core.testing

import de.offscribe.core.audio.OggCrc
import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u64le

/** Builds small but structurally valid Ogg Opus files for tests. */
object OggTestData {
    fun page(serial: Long, sequence: Long, granule: Long, flags: Int, payload: ByteArray): ByteArray {
        require(payload.size <= 255 * 255)
        val lacing = mutableListOf<Byte>()
        var remaining = payload.size
        while (remaining >= 255) { lacing += 255.toByte(); remaining -= 255 }
        lacing += remaining.toByte()
        val header = "OggS".encodeToByteArray() + byteArrayOf(0, flags.toByte()) + u64le(granule) +
            u32le(serial) + u32le(sequence) + ByteArray(4) + byteArrayOf(lacing.size.toByte()) + lacing.toByteArray()
        val page = header + payload
        val crc = OggCrc.compute(page).toLong() and 0xffffffffL
        u32le(crc).copyInto(page, 22)
        return page
    }

    fun opusHead(channels: Int, preSkip: Int = 312): ByteArray =
        "OpusHead".encodeToByteArray() + byteArrayOf(1, channels.toByte()) + u16le(preSkip) +
            u32le(16_000) + byteArrayOf(0, 0, 0)

    /**
     * An Opus stream with [frames] fake 80-byte frames (20 ms each) plus, like real Plaud files,
     * an extra non-Opus stream.
     */
    /** A mark packet as seen on the device (docs/plaud-protokoll.md), with a synthetic time. */
    fun markPacket(millis: Long): ByteArray = "PTAG".encodeToByteArray() + byteArrayOf(1, 1) +
        byteArrayOf(millis.toByte(), (millis shr 8).toByte(), (millis shr 16).toByte(), (millis shr 24).toByte()) +
        byteArrayOf(0, 0, 0, 3) + ByteArray(9)

    /**
     * Like a Plaud file seen on the device: Opus plus an extra stream with a 300-byte first packet and one 23-byte
     * packet per audio page, zero except for the [marks] (pages 2, 3, …).
     */
    fun withMarks(vararg marks: Long): ByteArray {
        val pages = arrayListOf(page(0x3E9, 0, 0, 0x02, opusHead(1)))
        pages += page(0x3EA, 0, 0, 0x02, "PLAUD.AI".encodeToByteArray() + ByteArray(292))
        for (i in 1..6) {
            val last = if (i == 6) 0x04 else 0
            pages += page(0x3E9, i.toLong(), 312L + i * 960L, last, ByteArray(80) { i.toByte() })
            val packet = if (i >= 2) marks.getOrNull(i - 2)?.let { markPacket(it) } else null
            pages += page(0x3EA, i.toLong(), i * 960L, last, packet ?: ByteArray(23))
        }
        return pages.fold(ByteArray(0)) { acc, p -> acc + p }
    }

    fun opusFile(channels: Int = 1, frames: Int = 100, framesPerPage: Int = 25, withExtraStream: Boolean = true): ByteArray {
        val serial = 0x1234L
        val out = mutableListOf<ByteArray>()
        out += page(serial, 0, 0, 0x02, opusHead(channels))
        if (withExtraStream) out += page(0x9999L, 0, 0, 0x02, "PLAUDMETA".encodeToByteArray())
        out += page(serial, 1, 0, 0, "OpusTags".encodeToByteArray() + ByteArray(8))
        var sequence = 2L
        var written = 0
        while (written < frames) {
            val count = minOf(framesPerPage, frames - written)
            written += count
            val last = written == frames
            val payload = ByteArray(count * 80) { (it + written).toByte() }
            out += page(serial, sequence++, 312L + written * 960L, if (last) 0x04 else 0, payload)
        }
        if (withExtraStream) out += page(0x9999L, 1, 0, 0x04, ByteArray(4))
        return out.fold(ByteArray(0)) { acc, p -> acc + p }
    }
}
