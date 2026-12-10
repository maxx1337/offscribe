package de.offscribe.core.audio

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u8

/**
 * Finds the marks set with the recorder's button while recording. They are 23-byte packets in Plaud's extra
 * (non-Opus) Ogg stream: `PTAG` | 01 01 | time in ms u32 LE | 00 00 00 03 | zeros (observed on the device,
 * docs/plaud-protokoll.md; the meaning of `01 01` and `03`, and whether other packet kinds exist, is unbestätigt).
 * Packets of the Opus stream and of other sizes are ignored; the same time twice counts once.
 *
 * Feed the decrypted Ogg in chunks of any size. Pages are not checked here (that is [OggValidator]'s job).
 */
class PlaudMarkScanner {
    private var pending = ByteArray(0)
    private val found = LinkedHashSet<Long>()
    private val opusSerials = HashSet<Long>()

    /** Mark times in milliseconds from the start of the recording, in file order, each time once. */
    val marksMillis: List<Long> get() = found.toList()

    fun feed(bytes: ByteArray) {
        pending = if (pending.isEmpty()) bytes.copyOf() else pending + bytes
        var offset = 0
        while (true) {
            if (pending.size - offset < 27) break
            if (!isCapture(pending, offset)) {
                // Not at a page start (should not happen in a valid file): skip to the next one.
                var next = offset + 1
                while (next + 4 <= pending.size && !isCapture(pending, next)) next++
                offset = next
                continue
            }
            val segments = pending.u8(offset + 26)
            if (pending.size - offset < 27 + segments) break
            var payload = 0
            for (i in 0 until segments) payload += pending.u8(offset + 27 + i)
            val total = 27 + segments + payload
            if (pending.size - offset < total) break
            page(offset, segments)
            offset += total
        }
        pending = pending.copyOfRange(offset, pending.size)
    }

    private fun page(start: Int, segments: Int) {
        val serial = pending.u32le(start + 14)
        var body = start + 27 + segments
        // The first packet of a page that continues one from the page before is only a tail: never a mark.
        var skip = pending.u8(start + 5) and 0x01 != 0
        var packetStart = body
        for (i in 0 until segments) {
            val length = pending.u8(start + 27 + i)
            body += length
            if (length < 255) {
                val size = body - packetStart
                if (isOpusHead(packetStart, size)) opusSerials += serial
                if (!skip && serial !in opusSerials) packet(packetStart, size)
                skip = false
                packetStart = body
            }
        }
    }

    private fun isOpusHead(at: Int, length: Int) =
        length >= 8 && pending.decodeToString(at, at + 8) == "OpusHead"

    private fun packet(at: Int, length: Int) {
        // Exactly the 23-byte layout seen on the device; anything else is not taken as a mark.
        if (length != 23) return
        if (pending[at] != 'P'.code.toByte() || pending[at + 1] != 'T'.code.toByte() ||
            pending[at + 2] != 'A'.code.toByte() || pending[at + 3] != 'G'.code.toByte()
        ) return
        found += pending.u32le(at + 6)
    }

    private fun isCapture(buffer: ByteArray, at: Int) =
        buffer[at] == 'O'.code.toByte() && buffer[at + 1] == 'g'.code.toByte() &&
            buffer[at + 2] == 'g'.code.toByte() && buffer[at + 3] == 'S'.code.toByte()
}

object PlaudMarks {
    /**
     * The transcript piece each mark belongs to: the piece that contains it, else the last one that starts before
     * it (a mark in a pause), else the first. Empty transcript: empty map. Key: piece index, value: marks there.
     */
    fun byPiece(segments: List<TranscriptSegment>, marksMillis: List<Long>): Map<Int, List<Long>> {
        if (segments.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Int, MutableList<Long>>()
        for (mark in marksMillis.sorted()) {
            val seconds = mark / 1000.0
            val inside = segments.indexOfFirst { seconds >= it.startSeconds && seconds < it.endSeconds }
            val index = if (inside >= 0) inside else segments.indexOfLast { it.startSeconds <= seconds }.coerceAtLeast(0)
            result.getOrPut(index) { ArrayList() } += mark
        }
        return result
    }

    /** "1 Markierung", "3 Markierungen"; null for none (nothing to show). */
    fun countLabel(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> "1 Markierung"
        else -> "$count Markierungen"
    }

    /** Swift: the piece indexes with at least one mark, as a list (a Kotlin map with Int keys breaks in Swift). */
    fun markedPieces(segments: List<TranscriptSegment>, marksMillis: List<Long>): List<Int> =
        byPiece(segments, marksMillis).keys.sorted()
}
