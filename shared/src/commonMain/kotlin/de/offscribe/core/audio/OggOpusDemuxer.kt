package de.offscribe.core.audio

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u64le
import de.offscribe.core.bytes.u8

/** The file is Ogg, but holds no Opus stream (e.g. Ogg Vorbis): let the platform's own reader try it. */
class NotOpusException(message: String) : Exception(message)

/** Opus identification header (RFC 7845, section 5.1). */
class OpusHead(
    val channels: Int,
    /** Samples at 48 kHz to drop from the start of the decoder output. */
    val preSkip: Int,
    /** Sample rate of the original input; informational only, Opus always decodes at 48 kHz here. */
    val inputSampleRate: Long,
    /** Output gain in Q7.8 dB. */
    val outputGain: Int,
    val mappingFamily: Int,
    /** The header packet as stored in the file (Android passes it to MediaCodec as `csd-0`). */
    val bytes: ByteArray,
) {
    /** The same header with pre-skip 0, for decoders that would otherwise drop samples themselves ([OpusTrimmer] does that). */
    fun withoutPreSkip(): ByteArray = bytes.copyOf().also { it[10] = 0; it[11] = 0 }

    companion object {
        fun parse(packet: ByteArray): OpusHead {
            if (packet.size < 19 || packet.decodeToString(0, 8) != "OpusHead") throw InvalidAudioException("Invalid Opus header")
            if (packet.u8(8) shr 4 != 0) throw InvalidAudioException("Unsupported Opus header version ${packet.u8(8)}")
            val channels = packet.u8(9)
            val family = packet.u8(18)
            if (channels == 0) throw InvalidAudioException("Opus header announces 0 channels")
            // Mono and stereo (family 0). Plaud's channel count is unconfirmed (docs/plaud-protokoll.md);
            // surround layouts would need the channel mapping table.
            if (family != 0 || channels > 2) throw InvalidAudioException("Opus with $channels channels (mapping family $family) is not supported")
            val gain = packet.u16le(16).let { if (it >= 0x8000) it - 0x10000 else it }
            return OpusHead(channels, packet.u16le(10), packet.u32le(12), gain, family, packet.copyOf())
        }

        /**
         * Samples at 48 kHz in one Opus packet, from its TOC byte (RFC 6716, section 3.1).
         * Returns 0 for an empty packet.
         */
        fun packetSamples(packet: ByteArray): Int {
            if (packet.isEmpty()) return 0
            val toc = packet.u8(0)
            val config = toc shr 3
            val frameSize = when {
                config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3] // SILK: 10/20/40/60 ms
                config < 16 -> intArrayOf(480, 960)[config and 1] // Hybrid: 10/20 ms
                else -> intArrayOf(120, 240, 480, 960)[config and 3] // CELT: 2.5/5/10/20 ms
            }
            val frames = when (toc and 3) {
                0 -> 1
                1, 2 -> 2
                else -> {
                    if (packet.size < 2) throw InvalidAudioException("Truncated Opus packet")
                    packet.u8(1) and 0x3f
                }
            }
            val samples = frameSize * frames
            if (samples > 5760) throw InvalidAudioException("Opus packet longer than 120 ms")
            return samples
        }
    }
}

/** One compressed Opus packet and the number of 48 kHz samples it decodes to. */
class OpusPacket(val data: ByteArray, val samples: Int)

/**
 * Streaming Ogg Opus reader: takes the file in arbitrary pieces and returns the Opus packets in order, ready for a
 * platform decoder (Android MediaCodec, iOS AVAudioConverter). Other logical streams in the file, like the extra
 * non-Opus stream in Plaud recordings that Android's MediaExtractor rejects, are skipped.
 *
 * Every page's CRC and the page sequence of the Opus stream are checked, so a corrupt file fails loudly instead of
 * decoding to noise. A file that is merely cut off (no end-of-stream page, half a page at the end) is accepted up to
 * its last complete packet; Plaud downloads are checked separately and strictly by [OggValidator].
 * Pre-skip and end trimming (RFC 7845, section 4) are left to [OpusTrimmer].
 *
 * Chained Opus streams (a new first page with an `OpusHead` after the Opus stream has ended, RFC 7845 section 3)
 * are read as one continuous recording: their packets follow on, so the decoder gets one long stream. The end
 * padding of every link is cut, but only the first link's pre-skip (a later link's few ms stay in). A link must
 * match the first link's channel count and output gain, since the decoder stays set up for the first header.
 * A second Opus stream starting while the first is still open (grouping) is ignored, as before.
 *
 * A missing page (sequence number skipped) is filled with lost frames, so the time after it stays right. A recording
 * paused from the app lacked one page (user report, 2026-12-11); whether that always happens at a pause is unbestätigt.
 */
class OggOpusDemuxer {
    private var pending = ByteArray(0)
    private var pagesRead = 0
    private var opusSerial: Long? = null
    private var nextSequence = 0L
    private var packetsSeen = 0
    private var partial: ByteArray? = null
    /** Samples returned in the current link. */
    private var samplesEmitted = 0L
    /** Samples returned in the links before the current one. */
    private var earlierLinksSamples = 0L
    /** Granule where the current link's audio starts (for the first link this is [startGranule]). */
    private var linkStartGranule: Long? = null
    private var linkEnded = false
    private var gapPending = false
    private var droppingLostPacket = false
    /** Sequence numbers skipped in a gap; only these may still come late. */
    private val gapNumbers = LinkedHashSet<Long>()
    /** [linkStartGranule] was set at an end-of-stream page without a real start (undone if the stream goes on). */
    private var startGuessedAtEnd = false
    private var lastToc: Int? = null

    /** Pages of the Opus stream that came after a later one and were skipped. */
    var latePages = 0
        private set

    /** Times the Opus stream went on after an end-of-stream page. */
    var reopened = 0
        private set

    /** Pages of the Opus stream that were missing (their time is filled with lost frames). */
    var missingPages = 0
        private set

    /** Padding at the end of each ended link, in decoded frames counted over all links ([OpusTrimmer] cuts it). */
    internal class Padding(val from: Long, var until: Long?)

    internal val paddings = ArrayList<Padding>()

    /** Opus links read so far: 1 for a normal file, more for chained streams. */
    var links = 0
        private set

    /** The identification header, once the first page of the Opus stream has been read. */
    var head: OpusHead? = null
        private set

    /** Granule position of the first decoded sample (normally 0; larger for streams cut out of a longer one). */
    var startGranule: Long? = null
        private set

    /**
     * Granule position at the end of the stream, known once its last page has been read, on the first link's clock:
     * decoded frame i (counted over all links) sits at granule [startGranule] + i. Cleared when a chained link begins.
     */
    var endGranule: Long? = null
        private set

    val ended: Boolean get() = endGranule != null

    /**
     * Feeds the next bytes of the file and returns the Opus audio packets that are now complete.
     * Throws [NotOpusException] once it is clear the file has no Opus stream, [InvalidAudioException] if it is broken.
     */
    @Throws(Exception::class) // Swift: any failure becomes an Error instead of a crash
    fun feed(bytes: ByteArray): List<OpusPacket> {
        pending = if (pending.isEmpty()) bytes.copyOf() else pending + bytes
        val out = ArrayList<OpusPacket>()
        var offset = 0
        while (true) {
            val length = completePageLength(pending, offset) ?: break
            readPage(pending.copyOfRange(offset, offset + length), out)
            offset += length
        }
        pending = pending.copyOfRange(offset, pending.size)
        return out
    }

    /**
     * Call at the end of the file. Throws [NotOpusException] if there was no Opus stream at all. A cut-off end
     * (half a page, no end-of-stream page) is tolerated: everything complete has been returned by [feed] already.
     */
    @Throws(Exception::class) // Swift: any failure becomes an Error instead of a crash
    fun finish() {
        if (opusSerial == null) throw NotOpusException("No Opus stream in this Ogg file")
        pending = ByteArray(0)
        partial = null
    }

    private fun completePageLength(buffer: ByteArray, offset: Int): Int? {
        if (buffer.size - offset < 27) return null
        if (buffer.decodeToString(offset, offset + 4) != "OggS" || buffer[offset + 4] != 0.toByte()) {
            throw InvalidAudioException("Invalid Ogg page header")
        }
        val segments = buffer.u8(offset + 26)
        if (buffer.size - offset < 27 + segments) return null
        var payload = 0
        for (i in 0 until segments) payload += buffer.u8(offset + 27 + i)
        val total = 27 + segments + payload
        return if (buffer.size - offset < total) null else total
    }

    private fun readPage(page: ByteArray, out: MutableList<OpusPacket>) {
        val expectedCrc = page.u32le(22)
        val zeroed = page.copyOf().also { it.fill(0, 22, 26) }
        if ((OggCrc.compute(zeroed).toLong() and 0xffffffffL) != expectedCrc) throw InvalidAudioException("Ogg page checksum mismatch")

        val flags = page.u8(5)
        val granule = page.u64le(6)
        val serial = page.u32le(14)
        val sequence = page.u32le(18)
        val beginOfStream = flags and 0x02 != 0
        val segments = page.u8(26)

        pagesRead++
        if (beginOfStream && segments > 0) {
            // The first page of an Opus stream holds exactly the OpusHead packet (RFC 7845, section 3).
            val start = 27 + segments
            if (page.u8(27) >= 8 && page.decodeToString(start, start + 8) == "OpusHead" && (opusSerial == null || linkEnded)) {
                startLink(serial)
            }
        }
        // RFC 3533 puts all first pages up front. Plaud's extra stream may not keep to that (unconfirmed), so give
        // the Opus stream some pages before deciding the file holds none.
        if (opusSerial == null && pagesRead >= MAX_PAGES_BEFORE_OPUS) throw NotOpusException("No Opus stream in this Ogg file")
        if (serial != opusSerial) return
        // Recordings paused from the app (user reports, 2026-12-11; layout unbestätigt): a page is missing, the stream
        // is marked ended and goes on after that, pages may come a little late. Late pages are skipped (their time is
        // already filled), a page after the end reopens the stream, a gap is filled with lost frames (see below).
        // Only the header pages must be complete and in order.
        if (packetsSeen >= 2 && sequence < nextSequence) {
            // Only a page that was missing before may come late (its time is filled already); anything else is broken.
            if (!gapNumbers.remove(sequence)) throw InvalidAudioException("Repeated Ogg page in Opus stream")
            latePages++
            return
        }
        if (linkEnded) reopen()
        if (sequence < nextSequence || (sequence > nextSequence && packetsSeen < 2)) throw InvalidAudioException("Missing Ogg page in Opus stream")
        val skipped = sequence > nextSequence
        if (skipped) {
            missingPages += (sequence - nextSequence).toInt()
            for (n in nextSequence until sequence) gapNumbers += n
            while (gapNumbers.size > MAX_GAP_NUMBERS) gapNumbers.remove(gapNumbers.first())
            gapPending = true
            partial = null
        }
        nextSequence = sequence + 1

        val completed = ArrayList<ByteArray>()
        var position = 27 + segments
        var current = partial
        // After a gap the first piece may continue a packet from the missing page: it is dropped, over as many pages
        // as that packet still runs.
        if (skipped) droppingLostPacket = flags and 0x01 != 0
        var dropFirst = droppingLostPacket
        if (current != null && flags and 0x01 == 0) throw InvalidAudioException("Opus packet is cut off")
        if (current == null && flags and 0x01 != 0 && !dropFirst) throw InvalidAudioException("Unexpected continued Ogg packet")
        var segmentStart = position
        for (i in 0 until segments) {
            val lace = page.u8(27 + i)
            position += lace
            if (lace < 255) {
                val piece = page.copyOfRange(segmentStart, position)
                if (!dropFirst) completed += current?.plus(piece) ?: piece
                dropFirst = false
                current = null
                segmentStart = position
            }
        }
        if (dropFirst) {
            // The whole page continues the lost packet, which goes on on the next page: nothing of it is usable.
            segmentStart = position
        } else {
            droppingLostPacket = false
        }
        partial = if (segmentStart < position) (current ?: ByteArray(0)) + page.copyOfRange(segmentStart, position) else current

        var pageSamples = 0L
        val pageOut = out.size
        for (packet in completed) {
            when (packetsSeen++) {
                0 -> {
                    val parsed = OpusHead.parse(packet)
                    val first = head
                    if (first == null) {
                        head = parsed
                    } else if (parsed.channels != first.channels || parsed.outputGain != first.outputGain) {
                        throw InvalidAudioException("Chained Opus stream does not match the first one (channels, gain)")
                    }
                }
                1 -> if (packet.size < 8 || packet.decodeToString(0, 8) != "OpusTags") throw InvalidAudioException("Missing Opus comment header")
                else -> {
                    val samples = OpusHead.packetSamples(packet)
                    if (samples == 0) continue
                    pageSamples += samples
                    out += OpusPacket(packet, samples)
                    lastToc = packet.u8(0)
                }
            }
        }
        if (gapPending && granule != -1L) {
            gapPending = false
            // With the first audio page missing the start is unknown: the stream then starts with this page (below).
            val linkStart = linkStartGranule
            if (linkStart != null) {
                val fill = lostFrames(granule - linkStart - samplesEmitted - pageSamples)
                out.addAll(pageOut, fill)
                samplesEmitted += fill.sumOf { it.samples.toLong() }
            }
        }
        if (pageSamples > 0 && linkStartGranule == null && granule != -1L) {
            // RFC 7845, section 4.5: the first audio page's granule minus its samples is where the stream starts.
            // A stream ending on its first page may legitimately be shorter (end trimming), then it starts at 0.
            startGuessedAtEnd = flags and 0x04 != 0
            linkStartGranule = if (startGuessedAtEnd) 0L else (granule - samplesEmitted - pageSamples).coerceAtLeast(0)
            if (startGranule == null) startGranule = linkStartGranule
        }
        samplesEmitted += pageSamples
        if (flags and 0x04 != 0) {
            // A packet open at the end stays in [partial]: if the stream goes on after all (see [reopen]), it completes.
            if (packetsSeen < 2) throw InvalidAudioException("Opus stream ends before its headers")
            val linkStart = linkStartGranule ?: 0L
            if (linkStartGranule == null) {
                linkStartGranule = 0L
                startGuessedAtEnd = true
            }
            if (startGranule == null) startGranule = 0L
            val linkEnd = granule.takeIf { it != -1L } ?: (linkStart + samplesEmitted)
            // On the first link's clock: where this link starts in the decoded output plus its own length.
            endGranule = startGranule!! + earlierLinksSamples + (linkEnd - linkStart)
            paddings += Padding(earlierLinksSamples + (linkEnd - linkStart), null)
            linkEnded = true
        }
    }

    /**
     * Packets standing in for [missing] samples of lost audio: Opus packets with an empty frame, which a decoder treats
     * as lost and fills by concealment (RFC 6716, section 3.2.1), so the time after the gap stays right.
     */
    private fun lostFrames(missing: Long): List<OpusPacket> {
        if (missing <= 0) return emptyList()
        // Same mode, bandwidth and channels as the last packet, one frame (code 0), no frame data.
        val toc = (lastToc ?: CELT_FULLBAND_20MS) and 0xfc
        val tocByte = byteArrayOf(toc.toByte())
        val frame = OpusHead.packetSamples(tocByte)
        if (missing > MAX_LOST_SAMPLES) throw InvalidAudioException("Gap of ${missing / 48_000} s in Opus stream")
        val count = ((missing + frame / 2) / frame).toInt()
        return List(count) { OpusPacket(tocByte.copyOf(), frame) }
    }

    /** A page of the Opus stream after its end-of-stream page: the stream goes on, its end is not known yet. */
    private fun reopen() {
        linkEnded = false
        endGranule = null
        paddings.removeLastOrNull()
        reopened++
        if (startGuessedAtEnd) {
            // The start was only assumed because the stream seemed to end on its first audio page: work it out anew
            // from the next page with a granule.
            startGuessedAtEnd = false
            if (links == 1) startGranule = null
            linkStartGranule = null
        }
    }

    /** A first page with an OpusHead: the first Opus stream, or a chained link after it. */
    private fun startLink(serial: Long) {
        if (opusSerial != null) {
            earlierLinksSamples += samplesEmitted
            paddings.lastOrNull()?.until = earlierLinksSamples
        }
        opusSerial = serial
        nextSequence = 0L
        packetsSeen = 0
        partial = null
        samplesEmitted = 0L
        linkStartGranule = null
        linkEnded = false
        endGranule = null
        gapNumbers.clear()
        startGuessedAtEnd = false
        links++
    }

    private companion object {
        const val MAX_PAGES_BEFORE_OPUS = 64
        const val MAX_GAP_NUMBERS = 16
        /** TOC config 31 (CELT fullband 20 ms), mono, code 0. */
        const val CELT_FULLBAND_20MS = 0xf8
        /** At most 10 minutes of filler: a longer gap means the granule is nonsense. */
        const val MAX_LOST_SAMPLES = 10 * 60 * 48_000L
    }
}

/**
 * Cuts decoded 48 kHz Opus audio to the playable part (RFC 7845, section 4): drops the encoder's pre-skip at the
 * start and the padding of the last packet after the stream's final granule position.
 *
 * Feed it the frame count (samples per channel) of every decoded block in order; it answers which part of the block
 * to keep. The end is only known once the demuxer has read the last page, which always happens before the last
 * packets reach the decoder.
 */
class OpusTrimmer(private val demuxer: OggOpusDemuxer) {
    /** The part of a decoded block to keep: [count] frames from frame [start] on (count 0 = drop the block). */
    data class Kept(val start: Int, val count: Int)

    private var position = 0L

    /** Which part of the next block of [frames] decoded frames belongs to the audio. */
    @Throws(IllegalStateException::class)
    fun keep(frames: Int): Kept {
        val head = demuxer.head ?: throw IllegalStateException("Opus header not read yet")
        val blockStart = position
        position += frames
        var first = maxOf(blockStart, head.preSkip.toLong())
        var end = position
        // Cut the end padding of each link (decoded frame i of all links together; known before those frames decode).
        // A block spanning padding with audio on both sides keeps only the part before it.
        for (padding in demuxer.paddings) {
            val until = padding.until ?: Long.MAX_VALUE
            if (until <= first) continue
            if (padding.from <= first) {
                first = until
            } else {
                end = minOf(end, padding.from)
                break
            }
        }
        if (end <= first) return Kept(0, 0)
        return Kept((first - blockStart).toInt(), (end - first).toInt())
    }
}
