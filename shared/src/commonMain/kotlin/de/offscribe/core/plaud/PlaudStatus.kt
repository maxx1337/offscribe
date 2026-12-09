package de.offscribe.core.plaud

/**
 * Texts for the status section of the Plaud screen, the same in both apps. Read-only: everything here comes from
 * the handshake answer and from packets the recorder sends on its own.
 */
object PlaudStatus {
    /** Lines about the connected recorder. Byte meanings from [PA]; at our own recorder unbestätigt. */
    fun lines(info: HandshakeInfo): List<String> = listOfNotNull(
        "Rauschunterdrückung und Pegelregelung: " + if (info.withoutNoiseSuppression) "aus" else "an",
        "Protokoll ${info.protocolVersion}, " + if (info.audioChannels == 1) "Mono" else "${info.audioChannels} Kanäle",
        info.versionHex.takeIf { it.isNotEmpty() }?.let { "Versionsbytes: $it" },
    )

    /** Refresh interval of the list while the Plaud screen is open and nothing else runs. */
    const val REFRESH_SECONDS = 30
}

/**
 * The last [limit] packets the recorder sent on its own, newest first, each with the time the app received it
 * ([timeLabel], formatted by the platform). Only in memory, never written to disk.
 */
class DeviceReportLog(private val limit: Int = 50) {
    private val items = ArrayDeque<String>()

    val entries: List<String> get() = items.toList()

    fun add(report: DeviceReport, timeLabel: String) = addDescribed(report.describe(), timeLabel)

    /** Same as [add] with [DeviceReport.describe] already done (Swift hands over only the text across threads). */
    fun addDescribed(description: String, timeLabel: String) {
        items.addFirst("$timeLabel  $description")
        while (items.size > limit) items.removeLast()
    }

    fun clear() = items.clear()

    /** For "Kopieren": oldest first, one line each. */
    fun text(): String = items.reversed().joinToString("\n")
}
