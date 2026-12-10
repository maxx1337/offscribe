package de.offscribe.core.plaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaudStatusTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // Handshake answer as published by plaude-archiver for a Note Pro (synthetic copy, no serial or key).
    private val observed = "010100001400051e0101000156000701"

    @Test
    fun handshakeReadsNoiseSuppressionAndVersionBytes() {
        val info = HandshakeInfo.parse(bytes(observed))
        assertFalse(info.withoutNoiseSuppression)
        assertEquals("56000701", info.versionHex)
        assertEquals(
            listOf("Rauschunterdrückung und Pegelregelung: an", "Protokoll 20, Mono", "Versionsbytes: 56000701"),
            PlaudStatus.lines(info),
        )
        val off = bytes(observed).also { it[10] = 1 }
        assertTrue(HandshakeInfo.parse(off).withoutNoiseSuppression)
        assertEquals("Rauschunterdrückung und Pegelregelung: aus", PlaudStatus.lines(HandshakeInfo.parse(off)).first())
    }

    @Test
    fun shortHandshakeHasNoVersionBytes() {
        val info = HandshakeInfo.parse(bytes(observed).copyOf(12))
        assertEquals("", info.versionHex)
        assertEquals(2, PlaudStatus.lines(info).size)
    }

    @Test
    fun reportsDescribeBatteryAndOthers() {
        assertEquals("Akku 93 %", DeviceReport.from(bytes("010900005d"))!!.describe())
        assertEquals("Akku 100 % (lädt)", DeviceReport.from(bytes("0109000164"))!!.describe())
        assertEquals("Meldung 141: 00000000", DeviceReport.from(bytes("018d0000000000"))!!.describe())
        assertEquals("Meldung 3: (leer)", DeviceReport.from(bytes("010300"))!!.describe())
        assertNull(DeviceReport.from(bytes("0201020304")))
        // Late answers to our own commands are not reports.
        assertNull(DeviceReport.from(bytes(observed)))
        assertNull(DeviceReport.from(bytes("011a0001000000")))
        assertEquals("Akku 80 % (lädt)", DeviceReport.from(bytes("01090001500000"))!!.describe())
    }

    @Test
    fun recordingStartAndStopAsSeenAtTheRecorder() {
        // Payloads as observed at our own Note Pro, with a made-up session_id (start time) in front.
        val started = DeviceReport.from(bytes("011400" + "00e1f505" + "000400000001"))!!
        assertTrue(started.recordingStarted)
        assertFalse(started.recordingStopped)
        assertEquals(100_000_000L, started.recordingSessionId)
        assertEquals("Aufnahme gestartet (20: 00e1f505000400000001)", started.describe())
        val stopped = DeviceReport.from(bytes("011700" + "00e1f505" + "0101009a0000"))!!
        assertTrue(stopped.recordingStopped)
        assertEquals(100_000_000L, stopped.recordingSessionId)
        assertEquals(39_424L, stopped.recordingSizeBytes)
        assertEquals("Aufnahme beendet, etwa 39 kB (23: 00e1f5050101009a0000)", stopped.describe())
        assertNull(started.recordingSizeBytes)
        assertNull(DeviceReport.from(bytes("011700" + "00e1f505"))!!.recordingSizeBytes)
        assertNull(DeviceReport.from(bytes("011400"))!!.recordingSessionId)
        assertNull(DeviceReport.from(bytes("018a00ff010000"))!!.recordingSessionId)
    }

    @Test
    fun logKeepsNewestFirstWithinLimit() {
        val log = DeviceReportLog(limit = 2)
        log.add(DeviceReport(9, bytes("0050")), "10:00:00")
        log.add(DeviceReport(9, bytes("0051")), "10:00:01")
        log.add(DeviceReport(141, bytes("00")), "10:00:02")
        assertEquals(listOf("10:00:02  Meldung 141: 00", "10:00:01  Akku 81 %"), log.entries)
        assertEquals("10:00:01  Akku 81 %\n10:00:02  Meldung 141: 00", log.text())
        log.clear()
        assertTrue(log.entries.isEmpty())
    }
}
