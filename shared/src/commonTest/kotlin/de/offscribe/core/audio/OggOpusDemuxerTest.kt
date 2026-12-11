package de.offscribe.core.audio

import de.offscribe.core.testing.OggTestData
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class OggOpusDemuxerTest {
    private val serial = 0x51L

    /** CELT 20 ms, one frame (config 31, code 0): 960 samples at 48 kHz. */
    private fun packet(index: Int, size: Int = 40) = ByteArray(size) { if (it == 0) 0xf8.toByte() else (index + it).toByte() }

    private fun tags() = "OpusTags".encodeToByteArray() + ByteArray(8)

    /** Builds an Ogg page holding several whole packets (and optionally the start of a continued one). */
    private fun page(sequence: Long, granule: Long, flags: Int, packets: List<ByteArray>, serial: Long = this.serial): ByteArray {
        val lacing = ArrayList<Byte>()
        for (p in packets) {
            var remaining = p.size
            while (remaining >= 255) { lacing += 255.toByte(); remaining -= 255 }
            lacing += remaining.toByte()
        }
        return rawPage(serial, sequence, granule, flags, lacing.toByteArray(), packets.fold(ByteArray(0)) { a, b -> a + b })
    }

    private fun rawPage(serial: Long, sequence: Long, granule: Long, flags: Int, lacing: ByteArray, body: ByteArray): ByteArray {
        val page = "OggS".encodeToByteArray() + byteArrayOf(0, flags.toByte()) +
            de.offscribe.core.bytes.u64le(granule) + de.offscribe.core.bytes.u32le(serial) +
            de.offscribe.core.bytes.u32le(sequence) + ByteArray(4) + byteArrayOf(lacing.size.toByte()) + lacing + body
        val crc = OggCrc.compute(page).toLong() and 0xffffffffL
        de.offscribe.core.bytes.u32le(crc).copyInto(page, 22)
        return page
    }

    /** A file with [count] packets, [perPage] per page, pre-skip 312 and an end trimmed by [endTrim] samples. */
    private fun file(
        count: Int = 10,
        perPage: Int = 4,
        preSkip: Int = 312,
        endTrim: Int = 0,
        startGranule: Long = 0,
        withExtraStream: Boolean = true,
    ): ByteArray {
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1, preSkip)))
        if (withExtraStream) pages += OggTestData.page(0x9999L, 0, 0, 0x02, "PLAUDMETA".encodeToByteArray())
        pages += page(1, 0, 0, listOf(tags()))
        var sequence = 2L
        var written = 0
        while (written < count) {
            val n = minOf(perPage, count - written)
            val packets = (written until written + n).map { packet(it) }
            written += n
            val last = written == count
            val granule = startGranule + written * 960L - if (last) endTrim else 0
            pages += page(sequence++, granule, if (last) 0x04 else 0, packets)
            if (withExtraStream && written == perPage) pages += OggTestData.page(0x9999L, 1, 0, 0, ByteArray(3))
        }
        if (withExtraStream) pages += OggTestData.page(0x9999L, 2, 0, 0x04, ByteArray(4))
        return pages.fold(ByteArray(0)) { a, b -> a + b }
    }

    private fun demuxAll(bytes: ByteArray, pieceSize: Int = bytes.size): Pair<OggOpusDemuxer, List<OpusPacket>> {
        val demuxer = OggOpusDemuxer()
        val packets = ArrayList<OpusPacket>()
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(bytes.size, offset + pieceSize)
            packets += demuxer.feed(bytes.copyOfRange(offset, end))
            offset = end
        }
        demuxer.finish()
        return demuxer to packets
    }

    @Test
    fun returnsOpusPacketsAndSkipsPlaudExtraStream() {
        val (demuxer, packets) = demuxAll(file())
        assertEquals(10, packets.size)
        packets.forEachIndexed { i, p ->
            assertContentEquals(packet(i), p.data)
            assertEquals(960, p.samples)
        }
        val head = demuxer.head!!
        assertEquals(1, head.channels)
        assertEquals(312, head.preSkip)
        assertEquals(16_000L, head.inputSampleRate)
        assertEquals(0L, demuxer.startGranule)
        assertEquals(9600L, demuxer.endGranule)
    }

    @Test
    fun anyPieceSizeGivesTheSamePackets() {
        val bytes = file(count = 23, perPage = 5)
        val whole = demuxAll(bytes).second.map { it.data.toList() }
        for (size in listOf(1, 7, 27, 100, 4096)) {
            assertEquals(whole, demuxAll(bytes, size).second.map { it.data.toList() }, "piece size $size")
        }
    }

    @Test
    fun reassemblesPacketsSpanningPages() {
        val big = packet(0, size = 700) // laced as 255, 255, 190
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        // First page carries two full segments (510 bytes) without an end: granule -1, packet continues.
        pages += rawPage(serial, 2, -1, 0, byteArrayOf(255.toByte(), 255.toByte()), big.copyOfRange(0, 510))
        pages += rawPage(serial, 3, 960, 0x01 or 0x04, byteArrayOf(190.toByte(), 40), big.copyOfRange(510, 700) + packet(1))
        val (demuxer, packets) = demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b })
        assertEquals(2, packets.size)
        assertContentEquals(big, packets[0].data)
        assertContentEquals(packet(1), packets[1].data)
        assertEquals(960L, demuxer.endGranule)
    }

    @Test
    fun trimmerDropsPreSkipAndEndPadding() {
        val (demuxer, packets) = demuxAll(file(count = 10, preSkip = 312, endTrim = 500))
        val trimmer = OpusTrimmer(demuxer)
        var kept = 0
        val ranges = packets.map { trimmer.keep(it.samples).also { r -> kept += r.count } }
        assertEquals(OpusTrimmer.Kept(312, 648), ranges.first())
        assertEquals(OpusTrimmer.Kept(0, 460), ranges.last())
        assertEquals(9600 - 500 - 312, kept)
    }

    @Test
    fun trimmerHandlesBlocksSmallerThanPreSkip() {
        val (demuxer, _) = demuxAll(file(count = 2, preSkip = 312))
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(0, trimmer.keep(100).count)
        assertEquals(0, trimmer.keep(200).count)
        assertEquals(OpusTrimmer.Kept(12, 88), trimmer.keep(100))
    }

    @Test
    fun streamCutFromALongerOneStartsAtItsFirstGranule() {
        val (demuxer, packets) = demuxAll(file(count = 8, perPage = 4, startGranule = 48_000))
        assertEquals(48_000L, demuxer.startGranule)
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(8 * 960 - 312, packets.sumOf { trimmer.keep(it.samples).count })
    }

    @Test
    fun packetDurationsFollowTheTocByte() {
        fun samples(vararg bytes: Int) = OpusHead.packetSamples(ByteArray(bytes.size) { bytes[it].toByte() })
        assertEquals(480, samples(0 shl 3)) // SILK 10 ms
        assertEquals(2880, samples(3 shl 3)) // SILK 60 ms
        assertEquals(960, samples(13 shl 3)) // Hybrid 20 ms
        assertEquals(120, samples(16 shl 3)) // CELT 2.5 ms
        assertEquals(1920, samples((31 shl 3) or 1)) // two 20 ms frames
        assertEquals(1920, samples((31 shl 3) or 2))
        assertEquals(5760, samples((31 shl 3) or 3, 6)) // code 3, six frames
        assertEquals(0, samples())
        assertFailsWith<InvalidAudioException> { samples((31 shl 3) or 3, 7) } // 140 ms
        assertFailsWith<InvalidAudioException> { samples((31 shl 3) or 3) }
    }

    @Test
    fun headerWithoutPreSkipKeepsEverythingElse() {
        val head = OpusHead.parse(OggTestData.opusHead(2, preSkip = 3840))
        assertEquals(2, head.channels)
        assertEquals(3840, head.preSkip)
        val stripped = OpusHead.parse(head.withoutPreSkip())
        assertEquals(0, stripped.preSkip)
        assertEquals(2, stripped.channels)
        assertEquals(3840, head.preSkip) // original untouched
    }

    @Test
    fun rejectsCorruptChecksum() {
        val bytes = file()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        assertFailsWith<InvalidAudioException> { demuxAll(bytes) }
    }

    @Test
    fun rejectsMissingHeaderPage() {
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(2, 960, 0x04, listOf(packet(0)))
        assertFailsWith<InvalidAudioException> { demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b }) }
    }

    @Test
    fun missingAudioPageIsFilledWithLostFrames() {
        // Pages of two packets; the page with packets 2 and 3 is missing (seen after a pause from the app).
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(2, 2 * 960L, 0, listOf(packet(0), packet(1)))
        pages += page(4, 6 * 960L, 0x04, listOf(packet(4), packet(5)))
        val (demuxer, packets) = demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b })
        assertEquals(1, demuxer.missingPages)
        assertEquals(6, packets.size)
        assertContentEquals(packet(1), packets[1].data)
        // Two empty CELT 20 ms frames (TOC of the last packet, code 0), then the audio after the gap on time.
        assertContentEquals(byteArrayOf(0xf8.toByte()), packets[2].data)
        assertEquals(960, packets[3].samples)
        assertContentEquals(packet(4), packets[4].data)
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(6 * 960 - 312, packets.sumOf { trimmer.keep(it.samples).count })
    }

    @Test
    fun lostPacketRunningOverSeveralPagesIsDropped() {
        val big = packet(9, size = 600) // 255, 255, 90
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(2, 960, 0, listOf(packet(0)))
        // Page 3 (start of the big packet) is missing; page 4 is only its middle, page 5 its end and one more packet.
        pages += rawPage(serial, 4, -1, 0x01, byteArrayOf(255.toByte()), big.copyOfRange(255, 510))
        pages += rawPage(serial, 5, 3 * 960, 0x01 or 0x04, byteArrayOf(90, 40), big.copyOfRange(510, 600) + packet(2))
        val (_, packets) = demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b })
        assertEquals(listOf(packet(0).toList(), listOf(0xf8.toByte()), packet(2).toList()), packets.map { it.data.toList() })
    }

    @Test
    fun missingFirstAudioPageStartsTheStreamLater() {
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(3, 48_000L * 60 + 960, 0, listOf(packet(1)))
        pages += page(4, 48_000L * 60 + 1920, 0x04, listOf(packet(2)))
        val (demuxer, packets) = demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b })
        assertEquals(2, packets.size) // no minute of filler in front
        assertEquals(48_000L * 60, demuxer.startGranule)
    }

    @Test
    fun streamGoesOnAfterAnEarlyEndAndLatePagesAreSkipped() {
        // 0, 1 header; 2 (packets 0, 1); 4 with end-of-stream (packets 4, 5); 3 late (packets 2, 3); 5 (packets 6, 7) end.
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(2, 2 * 960L, 0, listOf(packet(0), packet(1)))
        pages += page(4, 6 * 960L, 0x04, listOf(packet(4), packet(5)))
        pages += page(3, 4 * 960L, 0, listOf(packet(2), packet(3)))
        pages += page(5, 8 * 960L - 100, 0x04, listOf(packet(6), packet(7)))
        val (demuxer, packets) = demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b })
        assertEquals(1, demuxer.latePages)
        assertEquals(1, demuxer.reopened)
        assertEquals(8, packets.size) // 2 lost frames stand in for the late page
        assertContentEquals(packet(7), packets[7].data)
        assertEquals(8 * 960L - 100, demuxer.endGranule)
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(8 * 960 - 312 - 100, packets.sumOf { trimmer.keep(it.samples).count })
    }

    @Test
    fun repeatedPageIsAnError() {
        val pages = page(0, 0, 0x02, listOf(OggTestData.opusHead(1))) + page(1, 0, 0, listOf(tags())) +
            page(2, 960, 0, listOf(packet(0))) + page(3, 1920, 0, listOf(packet(1))) + page(2, 960, 0x04, listOf(packet(0)))
        assertFailsWith<InvalidAudioException> { demuxAll(pages) }
    }

    @Test
    fun endOnTheFirstAudioPageIsUndoneWhenTheStreamGoesOn() {
        // Stream cut from a longer one (starts at granule 48 000), "ends" on its first audio page, then goes on.
        val pages = page(0, 0, 0x02, listOf(OggTestData.opusHead(1))) + page(1, 0, 0, listOf(tags())) +
            page(2, 48_000L + 960, 0x04, listOf(packet(0))) + page(3, 48_000L + 1920, 0, listOf(packet(1))) +
            page(4, 48_000L + 2880, 0x04, listOf(packet(2)))
        val (demuxer, packets) = demuxAll(pages)
        assertEquals(3, packets.size) // no filler for a made-up gap
        assertEquals(48_000L, demuxer.startGranule)
    }

    @Test
    fun gapEndingInAContinuedPacketDropsItsTail() {
        val big = packet(9, size = 300) // laced as 255, 45
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(2, 960, 0, listOf(packet(0)))
        // Page 3 (start of the big packet) is missing; page 4 starts with its tail.
        pages += rawPage(serial, 4, 3 * 960, 0x01 or 0x04, byteArrayOf(45, 40), big.copyOfRange(255, 300) + packet(2))
        val (_, packets) = demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b })
        assertEquals(listOf(packet(0).toList(), listOf(0xf8.toByte()), packet(2).toList()), packets.map { it.data.toList() })
    }

    @Test
    fun cutOffFileGivesEverythingComplete() {
        val bytes = file(count = 10, perPage = 4, withExtraStream = false)
        val (cut, cutPackets) = demuxAll(bytes.copyOf(bytes.size - 5)) // half of the last page
        assertEquals(8, cutPackets.size)
        assertNull(cut.endGranule)

        val noEnd = page(0, 0, 0x02, listOf(OggTestData.opusHead(1))) + page(1, 0, 0, listOf(tags())) +
            page(2, 1920, 0, listOf(packet(0), packet(1)))
        val (demuxer, packets) = demuxAll(noEnd)
        assertEquals(2, packets.size)
        // Without an end only the pre-skip is cut.
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(1920 - 312, packets.sumOf { trimmer.keep(it.samples).count })
    }

    @Test
    fun foreignStreamStartingLateIsIgnored() {
        val pages = ArrayList<ByteArray>()
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(2, 960, 0, listOf(packet(0)))
        pages += OggTestData.page(0x77L, 0, 0, 0x02, "LATE".encodeToByteArray())
        pages += page(3, 1920, 0x04, listOf(packet(1)))
        assertEquals(2, demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b }).second.size)
    }

    @Test
    fun opusStreamStartingAfterForeignDataPagesIsFound() {
        val pages = ArrayList<ByteArray>()
        pages += OggTestData.page(0x77L, 0, 0, 0x02, "META".encodeToByteArray())
        pages += OggTestData.page(0x77L, 1, 0, 0, ByteArray(5))
        pages += page(0, 0, 0x02, listOf(OggTestData.opusHead(1)))
        pages += page(1, 0, 0, listOf(tags()))
        pages += page(2, 960, 0x04, listOf(packet(0)))
        assertEquals(1, demuxAll(pages.fold(ByteArray(0)) { a, b -> a + b }).second.size)
    }

    @Test
    fun oggWithoutOpusIsReportedAsNotOpus() {
        val vorbis = OggTestData.page(7, 0, 0, 0x02, "\u0001vorbis".encodeToByteArray() + ByteArray(23)) +
            OggTestData.page(7, 1, 0, 0x04, ByteArray(10))
        assertFailsWith<NotOpusException> { demuxAll(vorbis) }
        // A long non-Opus file is given up on after a while, not read to the end.
        val demuxer = OggOpusDemuxer()
        assertFailsWith<NotOpusException> {
            for (sequence in 0L until 100L) demuxer.feed(OggTestData.page(7, sequence, 0, if (sequence == 0L) 0x02 else 0, ByteArray(10)))
        }
        // Also when the file is so short that it ends during the header pages.
        assertFailsWith<NotOpusException> { demuxAll(OggTestData.page(7, 0, 0, 0x06, ByteArray(30))) }
    }

    @Test
    fun rejectsSurroundAndBrokenHeaders() {
        val surround = OggTestData.opusHead(6).also { it[18] = 1 }
        assertFailsWith<InvalidAudioException> { OpusHead.parse(surround) }
        assertFailsWith<InvalidAudioException> { OpusHead.parse("OpusHead".encodeToByteArray()) }
        assertFailsWith<InvalidAudioException> { OpusHead.parse(OggTestData.opusHead(0)) }
    }

    /** One link of [count] packets on [serial], pre-skip 312, ending with end-of-stream unless [end] is false. */
    private fun link(serial: Long, count: Int, first: Int, end: Boolean = true, endTrim: Int = 0): ByteArray =
        page(0, 0, 0x02, listOf(OggTestData.opusHead(1)), serial) + page(1, 0, 0, listOf(tags()), serial) +
            page(2, count * 960L - endTrim, if (end) 0x04 else 0, (first until first + count).map { packet(it) }, serial)

    @Test
    fun chainedLinksAreReadAsOneRecording() {
        val bytes = link(0x51, 4, 0, endTrim = 100) + OggTestData.page(0x9999L, 0, 0, 0x02, "PLAUDMETA".encodeToByteArray()) +
            link(0x52, 3, 4, endTrim = 200)
        for (size in listOf(bytes.size, 17)) {
            val (demuxer, packets) = demuxAll(bytes, size)
            assertEquals((0 until 7).map { packet(it).toList() }, packets.map { it.data.toList() })
            assertEquals(2, demuxer.links)
            val trimmer = OpusTrimmer(demuxer)
            // Pre-skip of the first link and the end padding of both links are cut, whenever link 2 was read.
            val ranges = packets.map { trimmer.keep(it.samples) }
            assertEquals(OpusTrimmer.Kept(0, 860), ranges[3])
            assertEquals(7 * 960 - 312 - 100 - 200, ranges.sumOf { it.count }, "piece size $size")
        }
    }

    @Test
    fun paddingIsCutAlsoWhenTheNextLinkIsReadEarly() {
        // Link 2 is read completely before any block is decoded: the trimmer still knows link 1's end.
        val (demuxer, packets) = demuxAll(link(0x51, 2, 0, endTrim = 500) + link(0x52, 2, 2))
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(listOf(648, 460, 960, 960), packets.map { trimmer.keep(it.samples).count })
    }

    @Test
    fun secondOpusStreamWhileTheFirstIsOpenIsIgnored() {
        val first = page(0, 0, 0x02, listOf(OggTestData.opusHead(1)), 0x51) + page(1, 0, 0, listOf(tags()), 0x51) +
            page(2, 960, 0, listOf(packet(0)), 0x51)
        val (demuxer, packets) = demuxAll(first + link(0x52, 2, 5) + page(3, 1920, 0x04, listOf(packet(1)), 0x51))
        assertEquals(listOf(packet(0).toList(), packet(1).toList()), packets.map { it.data.toList() })
        assertEquals(1, demuxer.links)
    }

    @Test
    fun chainedLinkMustKeepTheChannelCount() {
        val stereo = page(0, 0, 0x02, listOf(OggTestData.opusHead(2)), 0x52)
        assertFailsWith<InvalidAudioException> { demuxAll(link(0x51, 2, 0) + stereo) }
    }

    @Test
    fun headIsKnownAfterTheFirstPage() {
        val demuxer = OggOpusDemuxer()
        assertNull(demuxer.head)
        demuxer.feed(page(0, 0, 0x02, listOf(OggTestData.opusHead(1))))
        assertEquals(1, demuxer.head?.channels)
    }
}
