package de.offscribe.core.audio

import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u64le
import de.offscribe.core.bytes.u8
import de.offscribe.core.bytes.u16le

open class InvalidAudioException(message: String) : Exception(message)

/** A version 2 file (firmware V1.1.6) without the account ECC key from the setup (E-035). */
class PlaudAudioEccKeyMissing : InvalidAudioException("Plaud audio version 2 needs the account ECC key")

/**
 * Streaming integrity check for decrypted Plaud audio.
 *
 * Plaud's file encryption is plain ChaCha20 without an authentication tag, so a wrong key or a
 * corrupted transfer is only detectable here: every Ogg page must carry a valid CRC, each sequence
 * number may appear only once per stream, every stream must end with its last page, and the Opus
 * streams must have the channel count the file header announced.
 *
 * Recordings paused from the app break the usual order (user reports, 2026-12-11, Note Pro, protocol 20): first
 * "sequence 14 after 12" at page 29, then "page after end of stream" at page 30. So the recorder seems to end the
 * stream at the pause and write on after it (unbestätigt; which stream and in what order exactly is not known).
 * Tolerated, because the pages themselves are intact:
 * - small gaps ([MAX_PAGES_PER_GAP] pages in a row), never before the second page of an Opus stream (its header);
 * - a page a little out of order ([MAX_LATE] numbers behind the highest so far), if its number was not seen yet;
 * - an end-of-stream page followed by more pages of the same stream: only the last page has to carry the end.
 * [OggOpusDemuxer] fills gaps and skips late pages (their audio is replaced by concealment, not put back in order). A download losing a longer stretch or repeating pages still fails.
 * Errors name the page and end with the headers of the last pages (stream, sequence, flags, granule; no audio), so a
 * report from the device shows the layout.
 *
 * Chained streams (RFC 3533/RFC 7845 "chaining") are accepted: after the Opus stream has ended, a new
 * first page (new serial, or a known serial that has ended, at sequence 0) starts a new link. A second Opus
 * stream while the first is still open, or a stream restarting before its end, stays an error: that is what
 * a broken resume of a download looks like.
 *
 * Error messages name the page (counted from 1), so a report from the device says where the file breaks.
 */
class OggValidator(private val expectedChannels: Int) {
    data class Summary(
        val pages: Int,
        val streamSerials: Set<Long>,
        /** Serial of the first Opus stream. */
        val opusStreamSerial: Long,
        val opusChannels: Int,
        /**
         * Playable duration: per Opus link the last granule position (48 kHz clock), summed, minus the first link's
         * pre-skip (later links keep theirs, like [OggOpusDemuxer]/[OpusTrimmer]).
         */
        val durationSeconds: Double,
        /** Opus links in the file: 1 normally, more for chained streams. */
        val opusLinks: Int = 1,
        /** Pages left out (sequence numbers skipped), in all streams. */
        val missingPages: Int = 0,
    )

    private class Stream(val index: Int, var sequence: Long, var ended: Boolean, val opus: Boolean) {
        val seen = HashSet<Long>().also { it += sequence }
    }

    /** Headers of the last pages, for error messages. */
    private val recent = ArrayDeque<String>()

    private var pending = ByteArray(0)
    private val streams = HashMap<Long, Stream>()
    private val serials = LinkedHashSet<Long>()
    private var pages = 0
    private var missingPages = 0
    private var firstOpusSerial: Long? = null
    private var opusSerial: Long? = null
    private var opusChannels = 0
    private var opusLinks = 0
    private var opusPreSkip = 0
    private var opusLastGranule = 0L
    /** 48 kHz samples of the Opus links before the current one. */
    private var finishedSamples = 0L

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
        if (pending.isNotEmpty()) throw invalid("Truncated Ogg page at end of file (after page $pages)")
        val first = firstOpusSerial ?: throw invalid("No Opus stream found ($pages pages)")
        if (streams.values.any { !it.ended }) throw invalid("Incomplete Ogg stream (missing end-of-stream, $pages pages)")
        missingPages = streams.values.sumOf { stream -> (0..stream.sequence).count { it !in stream.seen } }
        val samples = finishedSamples + currentLinkSamples()
        return Summary(pages, serials.toSet(), first, opusChannels, samples / 48_000.0, opusLinks, missingPages)
    }

    /** Samples of the current link; only the first link's pre-skip is taken off. */
    private fun currentLinkSamples() = (opusLastGranule - if (opusLinks == 1) opusPreSkip else 0).coerceAtLeast(0)

    /** Length of the page starting at [offset] if it is completely buffered, else null. */
    private fun completePageLength(buffer: ByteArray, offset: Int): Int? {
        if (buffer.size - offset < 27) return null
        if (buffer[offset] != 'O'.code.toByte() || buffer[offset + 1] != 'g'.code.toByte() ||
            buffer[offset + 2] != 'g'.code.toByte() || buffer[offset + 3] != 'S'.code.toByte() || buffer[offset + 4] != 0.toByte()
        ) {
            throw invalid("Invalid Ogg page header at page ${pages + 1} (wrong key or corrupt data)")
        }
        val segments = buffer.u8(offset + 26)
        if (buffer.size - offset < 27 + segments) return null
        var payload = 0
        for (i in 0 until segments) payload += buffer.u8(offset + 27 + i)
        val total = 27 + segments + payload
        return if (buffer.size - offset < total) null else total
    }

    private fun checkPage(buffer: ByteArray, offset: Int, length: Int) {
        val number = pages + 1
        val page = buffer.copyOfRange(offset, offset + length)
        val expectedCrc = page.u32le(22)
        page.fill(0, 22, 26)
        if ((OggCrc.compute(page).toLong() and 0xffffffffL) != expectedCrc) throw invalid("Ogg page checksum mismatch at page $number")

        val flags = page.u8(5)
        val granule = page.u64le(6)
        val serial = page.u32le(14)
        val sequence = page.u32le(18)
        val beginOfStream = flags and 0x02 != 0
        val endOfStream = flags and 0x04 != 0
        val stream = streams[serial]
        remember(number, stream?.index ?: (streams.size + 1), sequence, flags, granule)
        if (beginOfStream) {
            // A first page: a new stream, or a new link restarting a known serial that has ended (chaining).
            if (sequence != 0L) throw invalid("First page of Ogg stream has sequence $sequence (page $number)")
            if (stream != null && !stream.ended) throw invalid("Ogg stream restarts before its end (page $number)")
            val payloadStart = 27 + page.u8(26)
            val opus = length - payloadStart >= 19 && page.decodeToString(payloadStart, payloadStart + 8) == "OpusHead"
            if (opus) startOpusLink(page, payloadStart, serial, number)
            streams[serial] = Stream(stream?.index ?: (streams.size + 1), sequence, endOfStream, opus)
            serials += serial
        } else {
            if (stream == null) throw invalid("Ogg stream does not start with a first page (page $number)")
            val broken = "Discontinuous Ogg stream: sequence $sequence after ${stream.sequence} (page $number)"
            if (sequence in stream.seen || sequence < stream.sequence - MAX_LATE) throw invalid(broken)
            val skipped = sequence - stream.sequence - 1
            if (skipped > MAX_PAGES_PER_GAP) throw invalid(broken)
            // The Opus header (sequence 0 and 1) must be complete before audio pages.
            if (stream.opus && sequence > 1 && 1L !in stream.seen) throw invalid(broken)
            stream.seen += sequence
            // The end flag counts on the highest page: a late page after the last one does not reopen the stream.
            if (sequence > stream.sequence) {
                stream.sequence = sequence
                stream.ended = endOfStream
            }
        }
        if (serial == opusSerial && granule != -1L) opusLastGranule = maxOf(opusLastGranule, granule)
        pages++
    }

    private fun startOpusLink(page: ByteArray, payloadStart: Int, serial: Long, number: Int) {
        val channels = page.u8(payloadStart + 9)
        if (channels != expectedChannels) throw invalid("Opus has $channels channels, header announced $expectedChannels (page $number)")
        val previous = opusSerial
        if (previous != null) {
            if (streams[previous]?.ended != true) throw invalid("More than one Opus stream (page $number)")
            finishedSamples += currentLinkSamples()
        }
        if (firstOpusSerial == null) firstOpusSerial = serial
        opusSerial = serial
        opusChannels = channels
        opusLinks++
        opusPreSkip = page.u16le(payloadStart + 10)
        opusLastGranule = 0L
    }

    private fun remember(number: Int, stream: Int, sequence: Long, flags: Int, granule: Long) {
        val marks = listOfNotNull("BOS".takeIf { flags and 0x02 != 0 }, "EOS".takeIf { flags and 0x04 != 0 }, "cont".takeIf { flags and 0x01 != 0 })
        recent.addLast("p$number s$stream #$sequence${marks.joinToString("") { " $it" }} g$granule")
        if (recent.size > HISTORY) recent.removeFirst()
    }

    /** The error with the last page headers appended (no audio content). */
    private fun invalid(message: String) =
        InvalidAudioException(if (recent.isEmpty()) message else "$message. Last pages: ${recent.joinToString("; ")}")

    private companion object {
        /** Seen on the device: 1 (user report, 2026-12-11). One more as margin. */
        const val MAX_PAGES_PER_GAP = 2
        /** How far behind the highest number a page not seen yet may come. */
        const val MAX_LATE = 2
        const val HISTORY = 6
    }
}
