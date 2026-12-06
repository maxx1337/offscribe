package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class DownloadTrackerTest {
    private val id = 0x6adb9df4L
    private fun head(status: Int = 0) = byteArrayOf(1, 28, 0) + u32le(id) + byteArrayOf(status.toByte())
    private fun data(offset: Long, length: Int) = byteArrayOf(2) + u32le(id) + u32le(offset) + byteArrayOf(length.toByte()) + ByteArray(length) { 7 }
    private fun end(code: Int = 1) = byteArrayOf(2) + u32le(id) + u32le(0xffffffffL) + byteArrayOf(0, code.toByte())
    private fun tail() = "011d00f49ddb6affff".chunked(2).map { it.toInt(16).toByte() }.toByteArray() // observed on hardware

    @Test
    fun completeTransfer() {
        val tracker = DownloadTracker(id, 0, 300, 20)
        assertIs<DownloadTracker.Event.Ignored>(tracker.accept(head()))
        assertEquals(DownloadTracker.Event.Data(0, ByteArray(200) { 7 }).offset, (tracker.accept(data(0, 200)) as DownloadTracker.Event.Data).offset)
        assertIs<DownloadTracker.Event.Ignored>(tracker.accept(byteArrayOf(1, 9, 0, 0, 0x5d))) // battery report
        assertIs<DownloadTracker.Event.Data>(tracker.accept(data(200, 100)))
        assertIs<DownloadTracker.Event.Ignored>(tracker.accept(end()))
        assertEquals(DownloadTracker.Event.Completed(0xffff), tracker.accept(tail()))
    }

    @Test
    fun resumesFromAnOffset() {
        val tracker = DownloadTracker(id, 200, 300, 20)
        tracker.accept(head())
        assertFailsWith<PlaudProtocolException> { DownloadTracker(id, 200, 300, 20).apply { accept(head()) }.accept(data(0, 100)) }
        assertIs<DownloadTracker.Event.Data>(tracker.accept(data(200, 100)))
    }

    @Test
    fun gapsRefusalsAndEarlyTailsFail() {
        val gap = DownloadTracker(id, 0, 300, 20).apply { accept(head()); accept(data(0, 100)) }
        assertFailsWith<PlaudProtocolException> { gap.accept(data(200, 100)) }
        assertFailsWith<PlaudProtocolException> { DownloadTracker(id, 0, 300, 20).accept(head(status = 1)) }
        assertFailsWith<PlaudProtocolException> { DownloadTracker(id, 0, 300, 20).accept(data(0, 10)) }
        val early = DownloadTracker(id, 0, 300, 20).apply { accept(head()); accept(data(0, 100)) }
        assertFailsWith<PlaudProtocolException> { early.accept(tail()) }
        assertFailsWith<PlaudProtocolException> { DownloadTracker(id, 0, 300, 20).apply { accept(head()) }.accept(end(code = 2)) }
    }

    @Test
    fun olderProtocolsOmitTheSessionIdInDataPackets() {
        val tracker = DownloadTracker(id, 0, 10, 6)
        tracker.accept(head())
        val packet = byteArrayOf(2) + u32le(0) + byteArrayOf(10) + ByteArray(10)
        assertIs<DownloadTracker.Event.Data>(tracker.accept(packet))
        assertEquals(10, tracker.position)
        assertEquals(0xffff, (tracker.accept(byteArrayOf(1, 29, 0) + u32le(id) + u16le(0xffff)) as DownloadTracker.Event.Completed).tailCheck)
    }
}
