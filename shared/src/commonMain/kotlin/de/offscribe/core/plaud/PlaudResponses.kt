package de.offscribe.core.plaud

import de.offscribe.core.bytes.toHex
import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u8

open class PlaudProtocolException(message: String) : Exception(message)

/**
 * The recorder opened with the ECDH start packet (0xFE30) of protocol 30 instead of answering the RSA exchange
 * (plaude-archiver `PLAUD_NOTE_PRO_PROTOCOL.md`). Offscribe has no ECDH session yet.
 */
class PlaudEcdhSessionRequired : PlaudProtocolException("Recorder requires the ECDH session (0xFE30), not supported yet")

/** The recorder needs the ECC session (firmware V1.1.6), but the setup has no ECC account key (E-035). */
class PlaudEccKeyMissing : PlaudProtocolException("ECC session needs the account's ECC key")

/** The recorder asked for a first ECC bind (auth_mode [authMode]); binding is not allowed (rule 2). */
class PlaudEccBindRequired(val authMode: Int) : PlaudProtocolException("Recorder wants a first ECC bind (auth_mode $authMode)")

/** The recorder went silent (connection lost, out of range). A download can be resumed later. */
class PlaudTimeoutException(message: String) : PlaudProtocolException(message)

class PlaudHandshakeRejected(val status: Int) : PlaudProtocolException(
    "Device rejected the handshake: " + when (status) {
        1 -> "bind token mismatch (bound to another account)"
        2 -> "a recording is in progress"
        3 -> "rejected on the device"
        4 -> "serial check failed"
        255 -> "device is not in pairing mode"
        else -> "status $status"
    },
)

/** True for a `[type 1][cmd u16]...` response packet with the given command. */
fun ByteArray.isResponse(command: Int): Boolean =
    size >= 3 && u8(0) == PlaudPackets.TYPE_RESPONSE && u16le(1) == command

/**
 * Handshake response (command 1), field layout from plaude-archiver's protocol notes ([PA],
 * `PLAUD_NOTE_PRO_PROTOCOL.md`): `[10]` "no NS/AGC", last 4 bytes "version type and version code".
 * Meaning of both at our own recorder unbestätigt; [versionHex] stays raw for that reason.
 */
data class HandshakeInfo(
    val status: Int,
    val protocolVersion: Int,
    val timezoneHours: Int,
    val timezoneMinutes: Int,
    val audioChannels: Int,
    val wifiSupported: Boolean,
    val oggAudio: Boolean,
    /** Byte 10 is set: the recorder records without noise suppression and automatic gain control. */
    val withoutNoiseSuppression: Boolean = false,
    /** The last 4 bytes as hex ("version type and version code" per [PA]). */
    val versionHex: String = "",
) {
    companion object {
        fun parse(packet: ByteArray): HandshakeInfo {
            if (!packet.isResponse(PlaudCommand.HANDSHAKE) || packet.size < 4) throw PlaudProtocolException("Malformed handshake response")
            val status = packet.u8(3)
            if (status != 0) throw PlaudHandshakeRejected(status)
            if (packet.size < 12) throw PlaudProtocolException("Truncated handshake response")
            return HandshakeInfo(
                status = status,
                protocolVersion = packet.u16le(4),
                timezoneHours = packet[6].toInt(),
                timezoneMinutes = packet.u8(7),
                audioChannels = packet.u8(8),
                wifiSupported = packet.u8(9) != 0,
                oggAudio = packet.u8(11) == 1,
                withoutNoiseSuppression = packet.u8(10) != 0,
                versionHex = if (packet.size >= 16) packet.copyOfRange(packet.size - 4, packet.size).toHex() else "",
            )
        }
    }
}

/**
 * A packet the recorder sent on its own (not an answer to our request), e.g. battery level. Kept so the user
 * can see what the recorder reports, for example when a recording starts ([PA] lists cmd 9 and 141 as such).
 */
class DeviceReport(val command: Int, val payload: ByteArray) {
    val hex: String get() = payload.toHex()

    /**
     * Command 20 with the new recording's `session_id` first: a recording started on the recorder. Seen at our own
     * Note Pro (docs/plaud-protokoll.md, 2026-12-10); [PD] names 20–23 "recording control". Rest of the payload unknown.
     */
    val recordingStarted: Boolean get() = command == RECORDING_STARTED && payload.size >= 4

    /**
     * Command 23 with the same `session_id`: the recording ended (our own Note Pro, 2026-12-10; seen twice, a mark set
     * in between sends nothing).
     */
    val recordingStopped: Boolean get() = command == RECORDING_STOPPED && payload.size >= 4

    /**
     * With [recordingStopped]: bytes 6..9 as u32, probably the file size (39 424 after ~9 s, 134 656 after ~30 s,
     * about 4.4 kB/s). Unbestätigt: not yet compared with the list.
     */
    val recordingSizeBytes: Long? get() = if (recordingStopped && payload.size >= 10) payload.u32le(6) else null

    /** Command 21 with the `session_id`: the recording is paused (answer to a pause, Plaud app capture 2026-12-11). */
    val recordingPaused: Boolean get() = command == RECORDING_PAUSED && payload.size >= 4

    /** Command 22 with the `session_id`: the recording goes on after a pause (Plaud app capture 2026-12-11). */
    val recordingResumed: Boolean get() = command == RECORDING_RESUMED && payload.size >= 4

    /** The recording's `session_id` (start time, Unix seconds) for start, pause, resume and stop. */
    val recordingSessionId: Long? get() =
        if (recordingStarted || recordingStopped || recordingPaused || recordingResumed) payload.u32le(0) else null

    /** Command 9: the recorder's battery ([PA] `010900005d` = 93 %; [PD]: charging, percent; Plaud app capture). */
    val battery: RecorderBattery? get() =
        if (command == BATTERY && payload.size >= 2 && payload.u8(1) <= 100) RecorderBattery(payload.u8(1), payload.u8(0) != 0) else null

    /** Short German text for the log on the Plaud screen. */
    fun describe(): String = when {
        // [PA]: `010900005d` = battery 93 %; [PD] USB-WIFI-RE: cmd 9 = (charging, percent). unbestätigt.
        battery != null -> battery!!.let { "Akku ${it.percent} %" + if (it.charging) " (lädt)" else "" }
        recordingPaused -> "Aufnahme pausiert ($command: $hex)"
        recordingResumed -> "Aufnahme fortgesetzt ($command: $hex)"
        // Raw bytes stay in the text: their remaining fields are still unknown.
        recordingStarted -> "Aufnahme gestartet ($command: $hex)"
        recordingStopped -> "Aufnahme beendet" + (recordingSizeBytes?.let { ", etwa ${(it + 500) / 1000} kB" } ?: "") + " ($command: $hex)"
        else -> "Meldung $command: ${hex.ifEmpty { "(leer)" }}"
    }

    companion object {
        const val BATTERY = 9
        const val RECORDING_STARTED = 20
        const val RECORDING_PAUSED = 21
        const val RECORDING_RESUMED = 22
        const val RECORDING_STOPPED = 23

        /** Answers to commands Offscribe sends itself; a late or repeated one is not a report. */
        private val OWN = setOf(
            PlaudCommand.HANDSHAKE, PlaudCommand.SERIAL_CHECK, PlaudCommand.SESSION_LIST, PlaudCommand.DOWNLOAD, PlaudCommand.DOWNLOAD_TAIL,
            PlaudCommand.SETTING,
        )

        /** Null for packets that are not command responses (e.g. audio data) and for answers to our own commands. */
        fun from(packet: ByteArray): DeviceReport? {
            if (packet.size < 3 || packet.u8(0) != PlaudPackets.TYPE_RESPONSE) return null
            val command = packet.u16le(1)
            return if (command in OWN) null else DeviceReport(command, packet.copyOfRange(3, packet.size))
        }
    }
}

/** The recorder's battery as it reports it (command 9). */
data class RecorderBattery(val percent: Int, val charging: Boolean) {
    /** Low: shown in red, below 20 %. */
    val low: Boolean get() = percent < 20 && !charging

    /** Text for the screen and for screen readers. */
    val text: String get() = "Akku $percent %" + if (charging) ", lädt" else ""
}

/** One recording as listed by the device. [sessionId] is the start time in Unix seconds. */
data class DeviceRecording(
    val sessionId: Long,
    val sizeBytes: Long,
    val scene: Int,
    val attribute: Int,
)

/** Collects a (possibly multi-packet) session-list response (command 26). */
class SessionListAssembler(private val requestId: Long, protocolVersion: Int) {
    private val stride = when {
        protocolVersion == 1 -> 8
        protocolVersion < 7 -> 9
        else -> 10
    }
    private var total: Int? = null
    private val entries = HashMap<Int, DeviceRecording>()

    /** Returns the complete list once every entry has arrived, else null. */
    fun add(packet: ByteArray): List<DeviceRecording>? {
        if (!packet.isResponse(PlaudCommand.SESSION_LIST) || packet.size < 11) throw PlaudProtocolException("Invalid recording-list response")
        if (packet.u32le(3) != requestId) throw PlaudProtocolException("Recording-list response for another request")
        val count = packet.u16le(7)
        val offset = packet.u16le(9)
        val body = packet.size - 11
        if (body % stride != 0) throw PlaudProtocolException("Truncated recording-list page")
        if (total != null && total != count) throw PlaudProtocolException("Recording count changed during listing")
        if (offset + body / stride > count) throw PlaudProtocolException("Recording-list page out of range")
        total = count
        for (i in 0 until body / stride) {
            val at = 11 + i * stride
            val entry = DeviceRecording(
                sessionId = packet.u32le(at),
                sizeBytes = packet.u32le(at + 4),
                scene = if (stride >= 9) packet.u8(at + stride - 1) else 0,
                attribute = if (stride == 10) packet.u8(at + 8) else 0,
            )
            val existing = entries[offset + i]
            if (existing != null && existing != entry) throw PlaudProtocolException("Conflicting recording-list pages")
            entries[offset + i] = entry
        }
        if (entries.size != count) return null
        val result = (0 until count).map { entries.getValue(it) }
        if (result.map { it.sessionId }.toSet().size != count) throw PlaudProtocolException("Duplicate recording IDs")
        return result
    }
}

/** Reassembles the device's RSA-encrypted session secret from 0xFE12 chunks (256 bytes for RSA-2048). */
class KeyExchangeAssembler {
    private var total: Int? = null
    private val chunks = HashMap<Int, ByteArray>()

    fun add(packet: ByteArray): ByteArray? {
        if (packet.size !in 5..104 || packet.u16le(0) != PlaudCommand.KEY_EXCHANGE) throw PlaudProtocolException("Invalid key-exchange packet")
        val count = packet.u8(2)
        val index = packet.u8(3)
        if (count !in 1..3 || index >= count || (total != null && total != count)) throw PlaudProtocolException("Inconsistent key-exchange chunks")
        val part = packet.copyOfRange(4, packet.size)
        val existing = chunks[index]
        if (existing != null && !existing.contentEquals(part)) throw PlaudProtocolException("Conflicting key-exchange chunk")
        total = count
        chunks[index] = part
        if (chunks.size != count) return null
        val joined = (0 until count).fold(ByteArray(0)) { acc, i -> acc + chunks.getValue(i) }
        if (joined.size != 256) throw PlaudProtocolException("Session secret is ${joined.size} bytes, expected 256 (RSA-2048)")
        return joined
    }
}
