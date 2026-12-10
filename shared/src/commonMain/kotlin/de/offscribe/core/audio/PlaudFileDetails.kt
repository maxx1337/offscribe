package de.offscribe.core.audio

import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u8

/**
 * Readable details of a downloaded Plaud recording, to find out on the device where the marks set with the
 * recorder's button are stored (unbestätigt, docs/plaud-protokoll.md). Compares nothing itself: the user reads
 * the text for a recording with and one without marks.
 *
 * Shows only what no source explains: non-zero bytes of the unknown header fields (offsets 12–47, 58–127,
 * 148–255; never the wrapped key at 256), the comments of the Opus stream and the streams that are not Opus
 * (pages, the first packet, every later packet that is not all zero). No audio, no key material.
 */
object PlaudFileDetails {
    private val UNKNOWN_HEADER = listOf(12 until 48, 58 until 128, 148 until 256)
    private const val MAX_HEADER_ENTRIES = 48
    private const val PACKET_PREVIEW_BYTES = 24
    private const val MAX_PACKETS_KEPT = 50

    /** The platforms read at most this much of `audio.ogg` (about 4 hours at 32 kbit/s); a longer file is cut. */
    const val MAX_OGG_BYTES = 64 * 1024 * 1024

    fun describe(header: ByteArray, ogg: ByteArray?): String = buildString {
        appendLine(headerLine(header))
        if (ogg == null) {
            append("Ogg: noch nicht entschlüsselt")
        } else {
            append(oggLines(ogg))
        }
    }.trimEnd()

    /** Non-zero bytes of the unknown header fields as `offset=value` (both hex). */
    fun headerLine(header: ByteArray): String {
        if (header.size < PlaudAudioHeader.SIZE) return "Kopf: zu kurz (${header.size} Byte)"
        val entries = UNKNOWN_HEADER.flatMap { range -> range.filter { header[it].toInt() != 0 } }
        if (entries.isEmpty()) return "Kopf: unbekannte Felder alle 0"
        val shown = entries.take(MAX_HEADER_ENTRIES).joinToString(" ") { "${hex(it, 3)}=${hex(header.u8(it), 2)}" }
        val more = entries.size - MAX_HEADER_ENTRIES
        return "Kopf: $shown" + if (more > 0) " (+$more)" else ""
    }

    /** A packet that is not all zero, with its number (from 1) and the granule position of its page. */
    private class Marked(val number: Int, val granule: Long, val bytes: ByteArray)

    private class Stream(val serial: Long) {
        var pages = 0
        var packetCount = 0
        val packets = ArrayList<ByteArray>()
        /** Other streams: packets after the first that are not all zero (the first [MAX_PACKETS_KEPT]). */
        val nonZero = ArrayList<Marked>()
        var nonZeroCount = 0
        var zeroCount = 0
        var open: ByteArray? = null
        var lastGranule = 0L
    }

    /** One block per logical stream: Opus with its comments, every other stream with its first packets. */
    fun oggLines(ogg: ByteArray): String {
        val streams = LinkedHashMap<Long, Stream>()
        var at = 0
        while (at + 27 <= ogg.size) {
            if (ogg[at] != 'O'.code.toByte() || ogg[at + 1] != 'g'.code.toByte() || ogg[at + 2] != 'g'.code.toByte() || ogg[at + 3] != 'S'.code.toByte()) break
            val segments = ogg.u8(at + 26)
            if (at + 27 + segments > ogg.size) break
            var body = at + 27 + segments
            val stream = streams.getOrPut(ogg.u32le(at + 14)) { Stream(ogg.u32le(at + 14)) }
            stream.pages++
            val granule = ogg.u32le(at + 6) or (ogg.u32le(at + 10) shl 32)
            stream.lastGranule = granule
            val keepPackets = stream.packets.size < 2 || !isOpus(stream)
            var piece = stream.open ?: ByteArray(0)
            for (i in 0 until segments) {
                val length = ogg.u8(at + 27 + i)
                if (body + length > ogg.size) break
                if (keepPackets) piece += ogg.copyOfRange(body, body + length)
                body += length
                if (length < 255) {
                    stream.packetCount++
                    if (keepPackets) {
                        if (stream.packets.isEmpty() || (isOpus(stream) && stream.packets.size < 2)) {
                            stream.packets += piece
                        } else if (piece.any { it.toInt() != 0 }) {
                            stream.nonZeroCount++
                            if (stream.nonZero.size < MAX_PACKETS_KEPT) stream.nonZero += Marked(stream.packetCount, granule, piece)
                        } else {
                            stream.zeroCount++
                        }
                    }
                    piece = ByteArray(0)
                }
            }
            stream.open = if (keepPackets && piece.isNotEmpty()) piece else null
            at = body
        }
        if (streams.isEmpty()) return "Ogg: keine Seiten gefunden"
        return streams.values.joinToString("\n") { describe(it, ogg.size) } + if (at < ogg.size) "\nOgg: ${ogg.size - at} Byte nach der letzten Seite" else ""
    }

    private fun isOpus(stream: Stream) = stream.packets.firstOrNull()?.startsWith("OpusHead") == true

    private fun describe(stream: Stream, fileBytes: Int): String = buildString {
        val id = hex(stream.serial, 8)
        if (isOpus(stream)) {
            append("Opus-Stream $id: ${stream.pages} Seiten")
            val head = stream.packets.first()
            if (head.size >= 16) {
                // OpusHead (RFC 7845, 5.1): channels at 9, original input sample rate at 12.
                append("; ${head.u8(9)} Kanal/Kanäle, Eingangsrate ${head.u32le(12)} Hz")
            }
            val seconds = stream.lastGranule / 48_000.0
            if (seconds > 0) append(", Datei im Mittel ${(fileBytes * 8 / seconds / 1000).toInt()} kbit/s")
            stream.packets.getOrNull(1)?.takeIf { it.startsWith("OpusTags") }?.let { append("; Kommentare: ${opusComments(it)}") }
        } else {
            append("Anderer Stream $id: ${stream.pages} Seiten, ${stream.packetCount} Pakete, letzte Granule ${stream.lastGranule}")
            stream.packets.firstOrNull()?.let { first ->
                append("\n  Paket 1 (${first.size} Byte), nicht 0: ${nonZeroBytes(first, skip = 8)}")
            }
            append("\n  Pakete ab 2: ${stream.nonZeroCount} nicht 0, ${stream.zeroCount} nur 0")
            stream.nonZero.forEach { append("\n  Paket ${it.number} (Granule ${it.granule}, ${it.bytes.size} Byte): ${hexAll(it.bytes)}") }
        }
    }

    /** Vendor and user comments of an OpusTags packet (RFC 7845, 5.2). */
    private fun opusComments(packet: ByteArray): String {
        if (packet.size < 16) return "–"
        val vendorLength = packet.u32le(8)
        if (vendorLength > packet.size - 16) return "–"
        var at = 12 + vendorLength.toInt()
        val parts = arrayListOf("Hersteller „${packet.decodeToString(12, at)}“")
        val count = packet.u32le(at).toInt()
        at += 4
        repeat(minOf(count, 20)) {
            if (at + 4 > packet.size) return@repeat
            val length = packet.u32le(at)
            at += 4
            if (length > packet.size - at) return@repeat
            parts += "„${packet.decodeToString(at, at + length.toInt()).take(80)}“"
            at += length.toInt()
        }
        return parts.joinToString(", ")
    }

    /** `offset=value` (hex) of the non-zero bytes, after the first [skip] bytes (the magic). */
    private fun nonZeroBytes(packet: ByteArray, skip: Int): String {
        val entries = (skip until packet.size).filter { packet[it].toInt() != 0 }
        if (entries.isEmpty()) return "keine"
        return entries.take(MAX_HEADER_ENTRIES).joinToString(" ") { "${hex(it, 3)}=${hex(packet.u8(it), 2)}" } +
            if (entries.size > MAX_HEADER_ENTRIES) " (+${entries.size - MAX_HEADER_ENTRIES})" else ""
    }

    private fun hexAll(packet: ByteArray): String = packet.joinToString(" ") { hex(it.toInt() and 0xff, 2) }

    private fun ByteArray.startsWith(prefix: String): Boolean {
        val p = prefix.encodeToByteArray()
        return size >= p.size && p.indices.all { this[it] == p[it] }
    }

    private fun hex(value: Int, digits: Int) = value.toString(16).uppercase().padStart(digits, '0')
    private fun hex(value: Long, digits: Int) = value.toString(16).uppercase().padStart(digits, '0')
}
