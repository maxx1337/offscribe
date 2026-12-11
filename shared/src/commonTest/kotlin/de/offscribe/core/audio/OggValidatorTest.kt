package de.offscribe.core.audio

import de.offscribe.core.testing.OggTestData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OggValidatorTest {
    private val ogg = OggTestData.opusFile(channels = 1, frames = 100)

    @Test
    fun acceptsValidFileFedInPieces() {
        val validator = OggValidator(1)
        ogg.toList().chunked(333).forEach { validator.feed(it.toByteArray()) }
        val summary = validator.finish()
        assertEquals(2, summary.streamSerials.size)
        assertEquals(1, summary.opusChannels)
        assertEquals(2.0, summary.durationSeconds, 0.001) // 100 frames * 20 ms
    }

    @Test
    fun detectsBitFlips() {
        val corrupt = ogg.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x10).toByte() }
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(corrupt) }.finish() }
    }

    @Test
    fun detectsTruncation() {
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(ogg.copyOf(ogg.size - 10)) }.finish() }
    }

    @Test
    fun detectsMissingEndOfStream() {
        val head = OggTestData.page(0x1234, 0, 0, 0x02, OggTestData.opusHead(1))
        val audioWithoutEos = OggTestData.page(0x1234, 1, 312 + 960L, 0, ByteArray(80))
        val error = assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(head + audioWithoutEos) }.finish() }
        assertEquals("Incomplete Ogg stream (missing end-of-stream, 2 pages). Last pages: p1 s1 #0 BOS g0; p2 s1 #1 g1272", error.message)
    }

    /** One Opus link: head, tags, [frames] 20 ms frames on one page, ending with end-of-stream unless [end] is false. */
    private fun link(serial: Long, frames: Int, end: Boolean = true): ByteArray =
        OggTestData.page(serial, 0, 0, 0x02, OggTestData.opusHead(1)) +
            OggTestData.page(serial, 1, 0, 0, "OpusTags".encodeToByteArray() + ByteArray(8)) +
            OggTestData.page(serial, 2, 312L + frames * 960L, if (end) 0x04 else 0, ByteArray(frames * 80))

    @Test
    fun acceptsChainedOpusStreams() {
        // Paused and resumed: a second Opus stream with a new serial follows the first.
        val summary = OggValidator(1).apply { feed(link(0x10, 50) + link(0x11, 25)) }.finish()
        assertEquals(2, summary.opusLinks)
        assertEquals(0x10L, summary.opusStreamSerial)
        // Only the first link's pre-skip comes off (the second link's 312 samples stay, as in the decoder).
        assertEquals((48_000 + 312 + 24_000) / 48_000.0, summary.durationSeconds, 0.0001)
    }

    @Test
    fun acceptsARestartedSerialAfterItsEnd() {
        val summary = OggValidator(1).apply { feed(link(0x10, 50) + link(0x10, 50)) }.finish()
        assertEquals(2, summary.opusLinks)
    }

    @Test
    fun rejectsLinksStartingBeforeTheEnd() {
        // A restart or second Opus stream while the first is open looks like a broken download resume.
        val restarted = assertFailsWith<InvalidAudioException> { OggValidator(1).feed(link(0x10, 50, end = false) + link(0x10, 50)) }
        assertTrue(restarted.message!!.startsWith("Ogg stream restarts before its end (page 4)"))
        val second = assertFailsWith<InvalidAudioException> { OggValidator(1).feed(link(0x10, 50, end = false) + link(0x11, 50)) }
        assertTrue(second.message!!.startsWith("More than one Opus stream (page 4)"))
    }

    @Test
    fun extraStreamMustEndToo() {
        val extra = OggTestData.page(0x9999L, 0, 0, 0x02, "PLAUDMETA".encodeToByteArray())
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(extra + link(0x10, 50)) }.finish() }
    }

    @Test
    fun lastLinkMustEnd() {
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(link(0x10, 50) + link(0x11, 25, end = false)) }.finish() }
    }

    @Test
    fun acceptsAMissingPage() {
        // Like a recording paused from the app: sequence 14 after 12 (user report, 2026-12-11).
        val pages = OggTestData.page(0x10, 0, 0, 0x02, OggTestData.opusHead(1)) +
            OggTestData.page(0x10, 1, 0, 0, "OpusTags".encodeToByteArray() + ByteArray(8)) +
            OggTestData.page(0x10, 2, 312L + 960, 0, ByteArray(80)) +
            OggTestData.page(0x10, 4, 312L + 3 * 960, 0x04, ByteArray(80))
        val summary = OggValidator(1).apply { feed(pages) }.finish()
        assertEquals(1, summary.missingPages)
        assertEquals(0.06, summary.durationSeconds, 0.0001)
    }

    @Test
    fun acceptsAnEndInTheMiddleAndALatePage() {
        // What a pause from the app may look like: 12, 14 with end-of-stream, then 13 late, then on (unbestätigt).
        val head = OggTestData.page(0x10, 0, 0, 0x02, OggTestData.opusHead(1)) +
            OggTestData.page(0x10, 1, 0, 0, "OpusTags".encodeToByteArray() + ByteArray(8))
        val audio = OggTestData.page(0x10, 2, 312L + 960, 0, ByteArray(80)) +
            OggTestData.page(0x10, 4, 312L + 3 * 960, 0x04, ByteArray(80)) +
            OggTestData.page(0x10, 3, 312L + 2 * 960, 0, ByteArray(80)) +
            OggTestData.page(0x10, 5, 312L + 4 * 960, 0x04, ByteArray(80))
        val summary = OggValidator(1).apply { feed(head + audio) }.finish()
        assertEquals(0, summary.missingPages)
        assertEquals(0.08, summary.durationSeconds, 0.0001)
        // A late page after the last one does not undo the end.
        val lateAtEnd = head + OggTestData.page(0x10, 2, 312L + 960, 0, ByteArray(80)) +
            OggTestData.page(0x10, 4, 312L + 3 * 960, 0x04, ByteArray(80)) + OggTestData.page(0x10, 3, 312L + 2 * 960, 0, ByteArray(80))
        assertEquals(0, OggValidator(1).apply { feed(lateAtEnd) }.finish().missingPages)
        // The same page twice, or a page far behind, stays an error.
        val twice = head + OggTestData.page(0x10, 2, 0, 0, ByteArray(8)) + OggTestData.page(0x10, 2, 0, 0x04, ByteArray(8))
        assertFailsWith<InvalidAudioException> { OggValidator(1).feed(twice) }
        // The last page must carry the end.
        val open = head + OggTestData.page(0x10, 2, 312L + 960, 0x04, ByteArray(80)) + OggTestData.page(0x10, 3, 312L + 1920, 0, ByteArray(80))
        assertFailsWith<InvalidAudioException> { OggValidator(1).apply { feed(open) }.finish() }
    }

    @Test
    fun rejectsLongGapsAndMissingHeaders() {
        val head = OggTestData.page(0x10, 0, 0, 0x02, OggTestData.opusHead(1))
        val tags = OggTestData.page(0x10, 1, 0, 0, "OpusTags".encodeToByteArray() + ByteArray(8))
        val long = head + tags + OggTestData.page(0x10, 5, 312L + 960, 0x04, ByteArray(80))
        assertFailsWith<InvalidAudioException> { OggValidator(1).feed(long) }
        val noTags = head + OggTestData.page(0x10, 2, 312L + 960, 0x04, ByteArray(80))
        assertFailsWith<InvalidAudioException> { OggValidator(1).feed(noTags) }
    }

    @Test
    fun errorsNameThePage() {
        val repeated = OggTestData.page(0x10, 0, 0, 0x02, OggTestData.opusHead(1)) +
            OggTestData.page(0x10, 1, 0, 0, ByteArray(10)) + OggTestData.page(0x10, 1, 0, 0x04, ByteArray(10))
        val error = assertFailsWith<InvalidAudioException> { OggValidator(1).feed(repeated) }
        assertTrue(error.message!!.startsWith("Discontinuous Ogg stream: sequence 1 after 1 (page 3)"))
        val late = OggTestData.page(0x10, 3, 0, 0, ByteArray(10))
        assertTrue(assertFailsWith<InvalidAudioException> { OggValidator(1).feed(late) }.message!!.startsWith("Ogg stream does not start with a first page (page 1)"))
    }

    @Test
    fun detectsChannelMismatch() {
        assertFailsWith<InvalidAudioException> { OggValidator(2).feed(ogg) }
    }
}
