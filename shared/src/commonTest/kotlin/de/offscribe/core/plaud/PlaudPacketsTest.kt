package de.offscribe.core.plaud

import de.offscribe.core.bytes.hexToBytes
import de.offscribe.core.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PlaudPacketsTest {
    @Test
    fun confirmingHandshakeMatchesTheDocumentedBytes() {
        // plaude-archiver: the second handshake is `01 01 00 02 00 01 + token` (token padded to 32 with '0').
        val packet = PlaudPackets.handshake("abc", protocolVersion = 20, confirm = true)
        assertEquals("010100020001" + "abc".padEnd(32, '0').encodeToByteArray().toHex(), packet.toHex())
    }

    @Test
    fun handshakeTokenLengthDependsOnProtocolVersion() {
        assertEquals(6 + 32, PlaudPackets.handshake("x".repeat(40), 20).size)
        assertEquals(6 + 16, PlaudPackets.handshake("x".repeat(40), 8).size)
        assertEquals(5 + 16, PlaudPackets.handshake("x", 2).size) // no confirm byte below version 3
    }

    @Test
    fun handshakeRejectsNonAsciiTokens() {
        assertFailsWith<IllegalArgumentException> { PlaudPackets.handshake("bad token", 20) }
        assertFailsWith<IllegalArgumentException> { PlaudPackets.handshake("", 20) }
    }

    @Test
    fun sessionListAndDownloadRequests() {
        assertEquals("011a00" + "b19cdb6a" + "00000000" + "00", PlaudPackets.sessionList(0x6adb9cb1).toHex())
        assertEquals("011c00" + "f49ddb6a" + "10000000" + "00880000", PlaudPackets.download(0x6adb9df4, 16, 0x8800).toHex())
    }

    @Test
    fun destructiveCommandsCannotBeBuilt() {
        assertFailsWith<IllegalArgumentException> { PlaudPackets.command(30, ByteArray(4)) } // delete file
        // Settings only through writeAutoTransfer: no other setting can be written.
        assertFailsWith<IllegalArgumentException> { PlaudPackets.command(PlaudCommand.SETTING, ByteArray(7)) }
    }

    @Test
    fun recordingControlAndModeMatchTheCapturedPlaudApp() {
        // docs/plaud-protokoll.md, second capture 2026-12-11.
        assertEquals("01140001" + "00", PlaudPackets.startRecording().toHex())
        assertEquals("011500" + "59421b6b", PlaudPackets.pauseRecording(0x6b1b4259).toHex())
        assertEquals("011600" + "59421b6b", PlaudPackets.resumeRecording(0x6b1b4259).toHex())
        assertEquals("01170001", PlaudPackets.stopRecording().toHex())
        assertEquals("01080002200002000000", PlaudPackets.writeRecordingMode(RecordingMode.ADAPTIVE).toHex())
        assertEquals("01080002200001000000", PlaudPackets.writeRecordingMode(RecordingMode.ENERGY_SAVING).toHex())
        assertEquals("01080002200000000000", PlaudPackets.writeRecordingMode(RecordingMode.PERFORMANCE).toHex())
        assertEquals("010800012000", PlaudPackets.readRecordingMode().toHex())
        assertEquals("010900", PlaudPackets.batteryQuery().toHex())
    }

    @Test
    fun autoTransferPacketsMatchTheCapturedPlaudApp() {
        // docs/plaud-protokoll.md, capture 2026-12-11: "an" and "aus" of the Plaud app.
        assertEquals("01080002310001000000", PlaudPackets.writeAutoTransfer(on = true).toHex())
        assertEquals("01080002310000000000", PlaudPackets.writeAutoTransfer(on = false).toHex())
    }

    @Test
    fun preHandshakeChunksCarryTotalAndIndex() {
        val chunks = PlaudPackets.preHandshakeChunks(PlaudCommand.SIGNATURE, ByteArray(256) { it.toByte() })
        assertEquals(listOf(104, 104, 60), chunks.map { it.size })
        assertEquals("10fe0300", chunks[0].copyOfRange(0, 4).toHex())
        assertEquals("10fe0302", chunks[2].copyOfRange(0, 4).toHex())
        assertEquals("c8", chunks[2].copyOfRange(4, 5).toHex()) // payload byte 200
    }

    @Test
    fun observedRealDeviceResponsesParse() {
        // Captured from a real Note Pro (plaude-archiver, firmware 1.0.0).
        val handshake = HandshakeInfo.parse("010100001400051e0101000156000701".hexToBytes())
        assertEquals(20, handshake.protocolVersion)
        assertEquals(5, handshake.timezoneHours)
        assertEquals(30, handshake.timezoneMinutes)
        assertEquals(1, handshake.audioChannels)
        assertEquals(true, handshake.wifiSupported)
        assertEquals(true, handshake.oggAudio)

        val emptyList = SessionListAssembler(0x6adb9cb1, 20).add("011a00b19cdb6a00000000".hexToBytes())
        assertEquals(emptyList(), emptyList)
    }

    @Test
    fun handshakeRejectionIsExplained() {
        val error = assertFailsWith<PlaudHandshakeRejected> { HandshakeInfo.parse("01010001".hexToBytes()) }
        assertEquals(1, error.status)
    }
}
