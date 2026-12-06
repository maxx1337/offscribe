package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u8

/**
 * State machine for one download (command 28) of the byte range [startOffset, endOffset).
 *
 * Expected sequence: head (cmd 28, status 0) → contiguous data packets (type 2) → end marker
 * (data offset 0xFFFFFFFF, code 1) → tail (cmd 29 with a 16-bit check value). Packets that
 * belong to nothing here (battery reports etc.) are ignored.
 */
class DownloadTracker(
    private val sessionId: Long,
    startOffset: Long,
    private val endOffset: Long,
    protocolVersion: Int,
) {
    sealed interface Event {
        data class Data(val offset: Long, val bytes: ByteArray) : Event
        data class Completed(val tailCheck: Int) : Event
        data object Ignored : Event
    }

    private val dataHasSessionId = protocolVersion >= 7
    var position: Long = startOffset
        private set
    private var headSeen = false
    private var endMarkerSeen = false

    init {
        require(startOffset in 0 until endOffset) { "Download range must be non-empty" }
    }

    fun accept(packet: ByteArray): Event {
        if (packet.isEmpty()) return Event.Ignored
        return when {
            packet.isResponse(PlaudCommand.DOWNLOAD) -> head(packet)
            packet.isResponse(PlaudCommand.DOWNLOAD_TAIL) -> tail(packet)
            packet.u8(0) == PlaudPackets.TYPE_DATA -> data(packet)
            else -> Event.Ignored
        }
    }

    private fun head(packet: ByteArray): Event {
        if (packet.size < 8) throw PlaudProtocolException("Truncated download head")
        if (packet.u32le(3) != sessionId) throw PlaudProtocolException("Download head for another recording")
        if (headSeen) throw PlaudProtocolException("Duplicate download head")
        val status = packet.u8(7)
        if (status != 0) throw PlaudProtocolException("Device refused the download (status $status)")
        headSeen = true
        return Event.Ignored
    }

    private fun data(packet: ByteArray): Event {
        if (!headSeen) throw PlaudProtocolException("Recording data before download head")
        var at = 1
        if (dataHasSessionId) {
            if (packet.size < 10) throw PlaudProtocolException("Truncated data packet")
            if (packet.u32le(1) != sessionId) throw PlaudProtocolException("Data for another recording")
            at = 5
        } else if (packet.size < 6) {
            throw PlaudProtocolException("Truncated data packet")
        }
        val offset = packet.u32le(at)
        if (offset == END_MARKER) {
            val code = if (packet.size > at + 5) packet.u8(at + 5) else -1
            if (code != 1) throw PlaudProtocolException("Device stopped the transfer (code $code)")
            endMarkerSeen = true
            return Event.Ignored
        }
        val length = packet.u8(at + 4)
        val dataStart = at + 5
        if (length == 0 || packet.size != dataStart + length) throw PlaudProtocolException("Malformed data packet")
        if (offset != position) throw PlaudProtocolException("Non-contiguous data: expected offset $position, got $offset")
        if (position + length > endOffset) throw PlaudProtocolException("Data beyond the requested range")
        position += length
        return Event.Data(offset, packet.copyOfRange(dataStart, packet.size))
    }

    private fun tail(packet: ByteArray): Event {
        if (packet.size < 9) throw PlaudProtocolException("Truncated download tail")
        if (packet.u32le(3) != sessionId) throw PlaudProtocolException("Download tail for another recording")
        if (!headSeen || position != endOffset) throw PlaudProtocolException("Incomplete transfer: $position of $endOffset bytes")
        return Event.Completed(packet.u16le(7))
    }

    private companion object {
        const val END_MARKER = 0xffffffffL
    }
}
