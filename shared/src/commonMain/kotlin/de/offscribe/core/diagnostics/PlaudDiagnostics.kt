package de.offscribe.core.diagnostics

import de.offscribe.core.bytes.toHex
import de.offscribe.core.plaud.PlaudAdvertisement
import de.offscribe.core.plaud.PlaudLink
import de.offscribe.core.plaud.PlaudModel

/** How far Offscribe can go with a device, judged from what it advertises (and optionally its GATT layout). */
enum class Verdict(val label: String) {
    SUPPORTED("Unterstützt (Protokoll 20–29)"),
    UNVERIFIED_PROTOCOL("Plaud erkannt, Protokoll noch nicht unterstützt"),
    UNKNOWN_FORMAT("Plaud-Hinweise, aber unbekanntes Datenformat"),
    NOT_PLAUD("Kein Plaud-Gerät"),
}

class DeviceDiagnosis(
    val observation: ScanObservation,
    val advertisement: PlaudAdvertisement?,
    val verdict: Verdict,
    val findings: List<String>,
)

/** Turns raw scan and GATT observations into a verdict and a shareable text report. Pure logic, no I/O. */
object PlaudDiagnostics {
    private const val SERVICE_SHORT = "1910"
    private const val NOTIFY_SHORT = "2bb0"
    private const val WRITE_SHORT = "2bb1"

    fun isCandidate(observation: ScanObservation): Boolean =
        PlaudAdvertisement.COMPANY_ID in observation.manufacturerData ||
            observation.name?.contains("plaud", ignoreCase = true) == true ||
            observation.serviceUuids.any { shortUuid(it) == SERVICE_SHORT }

    fun diagnose(observation: ScanObservation): DeviceDiagnosis {
        val findings = mutableListOf<String>()
        val payload = observation.manufacturerData[PlaudAdvertisement.COMPANY_ID]
        val advertisement = payload?.let { PlaudAdvertisement.parse(PlaudAdvertisement.withCompanyId(PlaudAdvertisement.COMPANY_ID, it)) }

        if (!isCandidate(observation)) return DeviceDiagnosis(observation, null, Verdict.NOT_PLAUD, emptyList())

        if (payload == null) findings += "Keine Herstellerdaten mit Plaud-ID 0x005D (nur Name oder Dienst passt)."
        val verdict = when {
            advertisement == null -> {
                if (payload != null) findings += "Herstellerdaten 0x005D haben ein unbekanntes Format (${payload.size} Byte)."
                Verdict.UNKNOWN_FORMAT
            }
            advertisement.isSupported -> Verdict.SUPPORTED
            else -> Verdict.UNVERIFIED_PROTOCOL
        }
        if (advertisement != null) {
            findings += "Modell laut Seriennummer: ${modelName(advertisement.model)} (Präfix ${advertisement.serial.take(3)}), Projekt ${advertisement.project}."
            findings += when (advertisement.protocolVersion) {
                PlaudAdvertisement.PROTOCOL_RSA_SESSION -> "Protokoll 20: RSA-Sitzung, entspricht den getesteten Note-Pro-Geräten."
                PlaudAdvertisement.PROTOCOL_ECDH_SESSION -> "Protokoll 30: ECDH-Sitzung (wie Plaud One). Braucht eine eigene Implementierung."
                PlaudAdvertisement.PROTOCOL_ECC_NOTE_PRO ->
                    "Protokoll 22: ECC-Sitzung (Firmware V1.1.6), braucht den ECC-Schlüssel des Plaud-Kontos (E-035)."
                in PlaudAdvertisement.PROTOCOL_RSA_SESSION..<PlaudAdvertisement.PROTOCOL_ECDH_SESSION ->
                    "Protokoll ${advertisement.protocolVersion}: noch nicht am Gerät gesehen, behandelt wie " +
                        (if (PlaudAdvertisement.isEccSession(advertisement.protocolVersion)) "22 (ECC)." else "20 (RSA).")
                else -> "Protokoll ${advertisement.protocolVersion}: bisher nirgends dokumentiert."
            }
        }
        return DeviceDiagnosis(observation, advertisement, verdict, findings)
    }

    /**
     * One line per manufacturer-data entry for the screen ("0x005d: 0203…", "ohne ID: 01"), sorted by company ID.
     * Built here because Swift cannot iterate [ScanObservation.manufacturerData] safely: the bridged map's keys are
     * plain `NSNumber`s, and casting them to `KotlinInt` aborted the iOS app (crash report from the iPhone, 2026-12-09).
     */
    fun manufacturerLines(observation: ScanObservation): List<String> =
        observation.manufacturerData.entries.sortedBy { it.key }.map { (id, value) ->
            val label = if (id == ScanObservation.MALFORMED_COMPANY_ID) "ohne ID" else "0x${id.toString(16).padStart(4, '0')}"
            "$label: ${value.toHex()}"
        }

    /** Checks a GATT probe against the layout the protocol needs. */
    fun gattFindings(report: GattReport): List<String> {
        if (report.error != null) return listOf("GATT-Prüfung fehlgeschlagen: ${report.error}")
        val findings = mutableListOf<String>()
        val mtu = report.mtu
        findings += if (mtu == null) "MTU unbekannt." else if (mtu - 3 >= PlaudLink.MIN_WRITE_LENGTH) "MTU $mtu: ausreichend." else "MTU $mtu: zu klein (mindestens ${PlaudLink.MIN_WRITE_LENGTH + 3} nötig)."
        val service = report.services.firstOrNull { shortUuid(it.uuid) == SERVICE_SHORT }
        if (service == null) {
            findings += "Plaud-Dienst 0x1910 fehlt."
            return findings
        }
        val notify = service.characteristics.firstOrNull { shortUuid(it.uuid) == NOTIFY_SHORT }
        val write = service.characteristics.firstOrNull { shortUuid(it.uuid) == WRITE_SHORT }
        findings += if (notify != null && "notify" in notify.properties) "Notify 0x2BB0 vorhanden." else "Notify 0x2BB0 fehlt oder kann nicht benachrichtigen."
        findings += if (write != null && ("write" in write.properties || "writeWithoutResponse" in write.properties)) "Write 0x2BB1 vorhanden." else "Write 0x2BB1 fehlt oder ist nicht beschreibbar."
        return findings
    }

    /**
     * Plain-text report to paste into an issue or chat. The serial number is cut to its model prefix,
     * and the serial bytes are masked in the raw advertisement.
     */
    fun report(platform: String, appVersion: String, diagnoses: List<DeviceDiagnosis>, gatt: Map<String, GattReport>): String = buildString {
        appendLine("Offscribe Gerätediagnose")
        appendLine("App $appVersion, $platform")
        if (diagnoses.isEmpty()) appendLine("Keine Plaud-Geräte gefunden.")
        diagnoses.forEachIndexed { index, d ->
            appendLine()
            appendLine("Gerät ${index + 1}: ${d.observation.name ?: "(ohne Namen)"}, RSSI ${d.observation.rssi} dBm")
            appendLine("Ergebnis: ${d.verdict.label}")
            d.advertisement?.let {
                appendLine("Seriennummer: ${maskSerial(it.serial)}")
                appendLine("Projekt: ${it.project}, Protokoll: ${it.protocolVersion}")
            }
            d.findings.forEach { appendLine("- $it") }
            d.observation.manufacturerData.forEach { (id, value) ->
                val hex = if (id == PlaudAdvertisement.COMPANY_ID && d.advertisement != null) maskedPayloadHex(value) else value.toHex()
                val label = if (id == ScanObservation.MALFORMED_COMPANY_ID) "(ohne Firmen-ID)" else "0x${id.toString(16).padStart(4, '0')}"
                appendLine("Herstellerdaten $label: $hex")
            }
            if (d.observation.serviceUuids.isNotEmpty()) appendLine("Beworbene Dienste: ${d.observation.serviceUuids.joinToString()}")
            gatt[d.observation.deviceId]?.let { report ->
                appendLine("GATT: MTU ${report.mtu ?: "?"}")
                report.services.forEach { s ->
                    appendLine("  Dienst ${s.uuid}")
                    s.characteristics.forEach { c -> appendLine("    ${c.uuid} [${c.properties.sorted().joinToString(",")}]") }
                }
                gattFindings(report).forEach { appendLine("- $it") }
            }
        }
    }

    fun maskSerial(serial: String): String = serial.take(4) + "*".repeat((serial.length - 4).coerceAtLeast(0))

    /** Payload without company ID: serial occupies bytes 9..16. */
    private fun maskedPayloadHex(payload: ByteArray): String {
        val hex = payload.toHex()
        if (payload.size < 17) return hex
        return hex.substring(0, 9 * 2 + 4) + "x".repeat(8 * 2 - 4) + hex.substring(17 * 2)
    }

    private fun modelName(model: PlaudModel): String = when (model) {
        PlaudModel.NOTE_PRO -> "Note Pro"
        PlaudModel.NOTE -> "Note"
        PlaudModel.NOTEPIN -> "NotePin"
        PlaudModel.NOTEPIN_S -> "NotePin S"
        PlaudModel.PLAUD_ONE -> "Plaud One"
        PlaudModel.UNKNOWN -> "unbekannt"
    }

    /** "00001910-0000-1000-8000-00805f9b34fb" or "1910" → "1910". */
    fun shortUuid(uuid: String): String {
        val lower = uuid.lowercase()
        return if (lower.length == 36 && lower.endsWith("-0000-1000-8000-00805f9b34fb") && lower.startsWith("0000")) lower.substring(4, 8) else lower
    }
}
