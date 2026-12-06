package de.offscribe.core.audio

import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u64le
import de.offscribe.core.bytes.u8
import de.offscribe.core.bytes.u16le

class InvalidAudioException(message: String) : Exception(message)

/**
 * Streaming integrity check for decrypted Plaud audio.
 *
 * Plaud's file encryption is plain ChaCha20 without an authentication tag, so a wrong key or a
 * corrupted transfer is only detectable here: every Ogg page must carry a valid CRC, sequence
 * numbers must be continuous per stream, every stream must end, and there must be an Opus stream
 * with the channel count the file header announced.
 */
class OggValidator(private val expectedChannels: Int) {
    data class Summary(
        val pages: Int,
        val streamSerials: Set<Long>,
        val opusStreamSerial: Long,
        val opusChannels: Int,
        /** Playable duration from the last granule position (48 kHz clock) minus pre-skip. */
        val durationSeconds: Double,
    )

    private class Stream(var sequence: Long, var ended: Boolean)

    private var pending = ByteArray(0)
    private val streams = HashMap<Long, Stream>()
    private var pages = 0
    private var opusSerial: Long? = null
    private var opusChannels = 0
    private var opusPreSkip = 0
    private var opusLastGranule = 0L

    fun feed(bytes: ByteArray) {
        pending = if (pending.isEmpty()) bytes.copyOf() else pending + bytes
        var offset = 0
        while (true) {
            val pageLength = completePageLength(pending, offset) ?: break
            checkPage(pending, offset, pageLength)
            offset += pageLength
        }
        pending = pending.copyOfRange(offset, pending.size)
    }

    fun finish(): Summary {
        if (pending.isNotEmpty()) throw InvalidAudioException("Truncated Ogg page at end of file")
        val serial = opusSerial ?: throw InvalidAudioException("No Opus stream found")
        if (streams.isEmpty() || streams.values.any { !it.ended }) throw InvalidAudioException("Incomplete Ogg stream (missing end-of-stream)")
        val samples = (opusLastGranule - opusPreSkip).coerceAtLeast(0)
        return Summary(pages, streams.keys.toSet(), serial, opusChannels, samples / 48_000.0)
    }

    /** Length of the page starting at [offset] if it is completely buffered, else null. */
    private fun completePageLength(buffer: ByteArray, offset: Int): Int? {
        if (buffer.size - offset < 27) return null
        if (buffer[offset] != 'O'.code.toByte() || buffer[offset + 1] != 'g'.code.toByte() ||
            buffer[offset + 2] != 'g'.code.toByte() || buffer[offset + 3] != 'S'.code.toByte() || buffer[offset + 4] != 0.toByte()
        ) {
            throw InvalidAudioException("Invalid Ogg page header (wrong key or corrupt data)")
        }
        val segments = buffer.u8(offset + 26)
        if (buffer.size - offset < 27 + segments) return null
        var payload = 0
        for (i in 0 until segments) payload += buffer.u8(offset + 27 + i)
        val total = 27 + segments + payload
        return if (buffer.size - offset < total) null else total
    }

    private fun checkPage(buffer: ByteArray, offset: Int, length: Int) {
        val page = buffer.copyOfRange(offset, offset + length)
        val expectedCrc = page.u32le(22)
        page.fill(0, 22, 26)
        if ((OggCrc.compute(page).toLong() and 0xffffffffL) != expectedCrc) throw InvalidAudioException("Ogg page checksum mismatch")

        val flags = page.u8(5)
        val granule = page.u64le(6)
        val serial = page.u32le(14)
        val sequence = page.u32le(18)
        val beginOfStream = flags and 0x02 != 0
        val endOfStream = flags and 0x04 != 0
        val stream = streams[serial]
        if (stream == null) {
            if (!beginOfStream || sequence != 0L) throw InvalidAudioException("Ogg stream does not start with a first page")
            streams[serial] = Stream(sequence, endOfStream)
            val payloadStart = 27 + page.u8(26)
            if (length - payloadStart >= 19 && page.decodeToString(payloadStart, payloadStart + 8) == "OpusHead") {
                val channels = page.u8(payloadStart + 9)
                if (channels != expectedChannels) throw InvalidAudioException("Opus has $channels channels, header announced $expectedChannels")
                if (opusSerial != null) throw InvalidAudioException("More than one Opus stream")
                opusSerial = serial
                opusChannels = channels
                opusPreSkip = page.u16le(payloadStart + 10)
            }
        } else {
            if (stream.ended || beginOfStream || sequence != stream.sequence + 1) throw InvalidAudioException("Discontinuous Ogg stream")
            stream.sequence = sequence
            stream.ended = endOfStream
        }
        if (serial == opusSerial && granule != -1L) opusLastGranule = granule
        pages++
    }
}
