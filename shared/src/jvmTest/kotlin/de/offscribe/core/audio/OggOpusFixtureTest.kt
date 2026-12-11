package de.offscribe.core.audio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The demuxer on real libopus output (testdata/opus, made by scripts/make-opus-testdata.py). */
class OggOpusFixtureTest {
    private fun fixture(name: String): ByteArray {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "testdata/opus") }.first { it.isDirectory }
        return File(dir, name).readBytes()
    }

    private fun demux(bytes: ByteArray): Pair<OggOpusDemuxer, List<OpusPacket>> {
        val demuxer = OggOpusDemuxer()
        val packets = bytes.toList().chunked(1000).flatMap { demuxer.feed(it.toByteArray()) }
        demuxer.finish()
        return demuxer to packets
    }

    @Test
    fun ffmpegFileDemuxesToTwoSecondsOfTwentyMillisecondPackets() {
        val (demuxer, packets) = demux(fixture("tone.opus"))
        val head = demuxer.head!!
        assertEquals(1, head.channels)
        assertEquals(16_000L, head.inputSampleRate)
        assertEquals(setOf(960), packets.map { it.samples }.toSet())
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(96_000, packets.sumOf { trimmer.keep(it.samples).count }) // 2.0 s at 48 kHz
    }

    @Test
    fun plaudStyleExtraStreamYieldsTheSamePackets() {
        val plain = demux(fixture("tone.opus")).second.map { it.data.toList() }
        val plaud = demux(fixture("tone-plaud.opus")).second.map { it.data.toList() }
        assertEquals(plain, plaud)
        assertContentEquals(demux(fixture("tone.opus")).first.head!!.bytes, demux(fixture("tone-plaud.opus")).first.head!!.bytes)
    }

    @Test
    fun missingPageKeepsTheTimeline() {
        // tone-gap.opus: tone.opus without the page of 0.4-0.6 s (scripts/make-opus-testdata.py).
        val (demuxer, packets) = demux(fixture("tone-gap.opus"))
        assertEquals(1, demuxer.missingPages)
        assertEquals(10, packets.count { it.data.size == 1 })
        val trimmer = OpusTrimmer(demuxer)
        assertEquals(96_000, packets.sumOf { trimmer.keep(it.samples).count })
    }
}
