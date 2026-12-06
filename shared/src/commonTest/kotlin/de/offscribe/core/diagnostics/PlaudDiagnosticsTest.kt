package de.offscribe.core.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaudDiagnosticsTest {
    /** Plaud payload without the company ID, as Android delivers it. */
    private fun payload(protocol: Int = 20, project: Int = 881, serial: String = "8810ABCDEF012345"): ByteArray {
        val data = ByteArray(22)
        data[0] = 2
        data[1] = project.toByte(); data[2] = (project shr 8).toByte()
        data[3] = 4
        data[8] = 8
        serial.chunked(2).forEachIndexed { i, hex -> data[9 + i] = hex.toInt(16).toByte() }
        data[18] = protocol.toByte(); data[19] = (protocol shr 8).toByte()
        return data
    }

    private fun observation(
        manufacturer: Map<Int, ByteArray> = mapOf(0x005D to payload()),
        name: String? = "PLAUD NOTE",
        services: List<String> = emptyList(),
    ) = ScanObservation("AA:BB", name, -60, manufacturer, services)

    @Test
    fun noteProWithProtocol20IsSupported() {
        val d = PlaudDiagnostics.diagnose(observation())
        assertEquals(Verdict.SUPPORTED, d.verdict)
        assertEquals("8810ABCDEF012345", d.advertisement!!.serial)
        assertTrue(d.findings.any { "Note Pro" in it })
    }

    @Test
    fun protocol30IsFlaggedNotRejected() {
        val d = PlaudDiagnostics.diagnose(observation(mapOf(0x005D to payload(protocol = 30))))
        assertEquals(Verdict.UNVERIFIED_PROTOCOL, d.verdict)
        assertTrue(d.findings.any { "ECDH" in it })
    }

    @Test
    fun unknownPayloadFormatIsReportedWithRawBytes() {
        val d = PlaudDiagnostics.diagnose(observation(mapOf(0x005D to byteArrayOf(9, 9, 9))))
        assertEquals(Verdict.UNKNOWN_FORMAT, d.verdict)
        val report = PlaudDiagnostics.report("Android 16", "0.1.0", listOf(d), emptyMap())
        assertTrue("090909" in report)
    }

    @Test
    fun candidatesByNameOrServiceOnly() {
        assertTrue(PlaudDiagnostics.isCandidate(observation(manufacturer = emptyMap())))
        assertTrue(PlaudDiagnostics.isCandidate(observation(manufacturer = emptyMap(), name = null, services = listOf("00001910-0000-1000-8000-00805f9b34fb"))))
        assertFalse(PlaudDiagnostics.isCandidate(observation(manufacturer = mapOf(0x004C to byteArrayOf(1)), name = "Kopfhörer")))
        assertEquals(Verdict.NOT_PLAUD, PlaudDiagnostics.diagnose(observation(manufacturer = emptyMap(), name = "Uhr")).verdict)
    }

    @Test
    fun reportMasksTheSerialEverywhere() {
        val report = PlaudDiagnostics.report("Android 16", "0.1.0", listOf(PlaudDiagnostics.diagnose(observation())), emptyMap())
        assertTrue("8810************" in report)
        assertFalse("abcdef012345" in report.lowercase())
        assertTrue("1400" in report) // protocol bytes stay visible
    }

    @Test
    fun gattLayoutIsChecked() {
        val good = GattReport(
            mtu = 247,
            services = listOf(
                GattService(
                    "00001910-0000-1000-8000-00805f9b34fb",
                    listOf(
                        GattCharacteristic("00002bb0-0000-1000-8000-00805f9b34fb", setOf("notify")),
                        GattCharacteristic("00002bb1-0000-1000-8000-00805f9b34fb", setOf("write")),
                    ),
                ),
            ),
        )
        assertEquals(listOf("MTU 247: ausreichend.", "Notify 0x2BB0 vorhanden.", "Write 0x2BB1 vorhanden."), PlaudDiagnostics.gattFindings(good))
        val bad = GattReport(mtu = 23, services = emptyList())
        assertEquals(listOf("MTU 23: zu klein (mindestens 107 nötig).", "Plaud-Dienst 0x1910 fehlt."), PlaudDiagnostics.gattFindings(bad))
    }
}
