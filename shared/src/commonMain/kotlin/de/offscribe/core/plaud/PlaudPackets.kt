package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le

/**
 * Command IDs. Read-only commands, plus what the user allowed Offscribe to change: recording control (E-024, E-030),
 * the recording mode ([PlaudSetting.RECORDING_MODE], E-030) and "Autom. App-Übertragung" ([PlaudSetting.AUTO_TRANSFER],
 * E-029). Offscribe never deletes, resets, binds or updates the recorder.
 */
object PlaudCommand {
    const val HANDSHAKE = 1
    const val SERIAL_CHECK = 2

    /**
     * Read or write a setting: `op u8 | id u16 LE | [value u32 LE]`, op 1 read, 2 write; answer `id u16 LE | value u32 LE`.
     * From a capture of the Plaud app at our own Note Pro (docs/plaud-protokoll.md, 2026-12-11), not in [PA]/[OP].
     */
    const val SETTING = 8

    /** Battery: request without payload, answer `charging u8 | percent u8` (Plaud app capture, 2026-12-11). */
    const val BATTERY = 9

    /**
     * Recording control (Plaud app capture 2026-12-11, docs/plaud-protokoll.md): start `01 00`, pause and resume with
     * the `session_id`, stop `01`. Answers carry the `session_id` first.
     */
    const val RECORD_START = 20
    const val RECORD_PAUSE = 21
    const val RECORD_RESUME = 22
    const val RECORD_STOP = 23
    const val SESSION_LIST = 26
    const val DOWNLOAD = 28
    const val DOWNLOAD_TAIL = 29

    // Pre-handshake opcodes (sent raw, before the session is encrypted).
    const val SIGNATURE = 0xFE10
    const val PUBLIC_KEY_REQUEST = 0xFE11
    const val KEY_EXCHANGE = 0xFE12

    /** First packet of the recorder in the ECC session ([PA] plaude-archiver; seen with firmware V1.1.6, E-035). */
    const val ECDH_START = 0xFE30

    /** ECC session (E-035, capture 2026-12-16): app request, app answer, recorder confirmation. */
    const val ECC_REQUEST = 0xFE36
    const val ECC_ANSWER = 0xFE31
    const val ECC_CONFIRM = 0xFE34
}

/** Builders for app-to-device packets (plaintext; the session cipher encrypts them). */
object PlaudPackets {
    const val TYPE_RESPONSE = 1
    const val TYPE_DATA = 2
    const val PRE_HANDSHAKE_CHUNK = 100

    private val ALLOWED = setOf(PlaudCommand.HANDSHAKE, PlaudCommand.SESSION_LIST, PlaudCommand.DOWNLOAD)

    fun command(id: Int, payload: ByteArray): ByteArray {
        require(id in ALLOWED) { "Command $id is not allowed: Offscribe only sends read-only commands" }
        return byteArrayOf(TYPE_RESPONSE.toByte(), id.toByte(), (id shr 8).toByte()) + payload
    }

    /**
     * Handshake: `[2, 0, confirm] + token`. The token is the account's bind token (the Plaud
     * user ID), cut or right-padded with '0' to 32 ASCII chars (16 for protocol versions below 9).
     * The device may answer with a serial check (command 2); then resend with [confirm] = true.
     */
    fun handshake(bindingToken: String, protocolVersion: Int, confirm: Boolean = false): ByteArray {
        require(bindingToken.isNotEmpty() && bindingToken.all { it.code in 0x21..0x7e }) {
            "The bind token must be non-empty printable ASCII"
        }
        require(protocolVersion >= 1) { "Invalid protocol version" }
        val tokenLength = if (protocolVersion >= 9) 32 else 16
        val token = bindingToken.take(tokenLength).padEnd(tokenLength, '0').encodeToByteArray()
        val options = if (protocolVersion >= 3) byteArrayOf(2, 0, if (confirm) 1 else 0) else byteArrayOf(2, 0)
        return command(PlaudCommand.HANDSHAKE, options + token)
    }

    fun sessionList(requestId: Long, startSessionId: Long = 0, ascending: Boolean = false): ByteArray =
        command(PlaudCommand.SESSION_LIST, u32le(requestId) + u32le(startSessionId) + byteArrayOf(if (ascending) 1 else 0))

    /**
     * Switches the recorder's "Autom. App-Übertragung" (setting 0x31) on or off: with 1 it sends its iBeacon. The only
     * writing command Offscribe has (user's approval 2026-12-10, E-029); it is built here, not through [command], so
     * that no other setting or command can be written.
     */
    fun writeAutoTransfer(on: Boolean): ByteArray = setting(SETTING_WRITE, PlaudSetting.AUTO_TRANSFER, if (on) 1 else 0)

    /** Reads the recording mode (setting 0x20), as the Plaud app does when it connects. */
    fun readRecordingMode(): ByteArray = setting(SETTING_READ, PlaudSetting.RECORDING_MODE, null)

    /** Sets the recording mode (setting 0x20, user's approval 2026-12-11, E-030). */
    fun writeRecordingMode(mode: RecordingMode): ByteArray = setting(SETTING_WRITE, PlaudSetting.RECORDING_MODE, mode.value)

    fun batteryQuery(): ByteArray = fixed(PlaudCommand.BATTERY, ByteArray(0))

    /** Starts a recording on the recorder (E-024), payload `01 00` as sent by the Plaud app. */
    fun startRecording(): ByteArray = fixed(PlaudCommand.RECORD_START, byteArrayOf(1, 0))

    fun pauseRecording(sessionId: Long): ByteArray = fixed(PlaudCommand.RECORD_PAUSE, u32le(sessionId))

    fun resumeRecording(sessionId: Long): ByteArray = fixed(PlaudCommand.RECORD_RESUME, u32le(sessionId))

    /** Stops the running recording, payload `01` as sent by the Plaud app. */
    fun stopRecording(): ByteArray = fixed(PlaudCommand.RECORD_STOP, byteArrayOf(1))

    private const val SETTING_READ = 1
    private const val SETTING_WRITE = 2

    /** The allowed settings only; [command] does not build command 8. */
    private fun setting(op: Int, id: Int, value: Int?): ByteArray {
        require(id == PlaudSetting.AUTO_TRANSFER || id == PlaudSetting.RECORDING_MODE) { "Setting $id is not allowed" }
        return fixed(PlaudCommand.SETTING, byteArrayOf(op.toByte()) + u16le(id) + (value?.let { u32le(it.toLong()) } ?: ByteArray(0)))
    }

    /** For the commands above, each with a fixed shape: not through [command], whose list stays read-only. */
    private fun fixed(id: Int, payload: ByteArray): ByteArray =
        byteArrayOf(TYPE_RESPONSE.toByte(), id.toByte(), (id shr 8).toByte()) + payload

    fun download(sessionId: Long, fromOffset: Long, toOffset: Long): ByteArray {
        require(fromOffset in 0 until toOffset) { "Download range must be non-empty" }
        return command(PlaudCommand.DOWNLOAD, u32le(sessionId) + u32le(fromOffset) + u32le(toOffset))
    }

    /** Splits a raw pre-handshake payload into `[opcode u16][total u8][index u8][<=100 bytes]` chunks. */
    fun preHandshakeChunks(opcode: Int, payload: ByteArray): List<ByteArray> {
        require(opcode == PlaudCommand.SIGNATURE || opcode == PlaudCommand.KEY_EXCHANGE) { "Unsupported pre-handshake opcode" }
        val total = (payload.size + PRE_HANDSHAKE_CHUNK - 1) / PRE_HANDSHAKE_CHUNK
        require(total in 1..255) { "Invalid pre-handshake payload size" }
        return (0 until total).map { index ->
            val header = byteArrayOf(opcode.toByte(), (opcode shr 8).toByte(), total.toByte(), index.toByte())
            header + payload.copyOfRange(index * PRE_HANDSHAKE_CHUNK, minOf(payload.size, (index + 1) * PRE_HANDSHAKE_CHUNK))
        }
    }
}

/** Setting IDs for [PlaudCommand.SETTING] (capture of the Plaud app, docs/plaud-protokoll.md). */
object PlaudSetting {
    /** "Autom. App-Übertragung" of the Plaud app: 1 = the recorder sends its iBeacon ([PlaudBeacon]), 0 = it does not. */
    const val AUTO_TRANSFER = 0x31

    /** Recording mode, values in [RecordingMode] (Plaud app capture 2026-12-11). */
    const val RECORDING_MODE = 0x20
}

/** The recorder's recording modes as the Plaud app names them; [value] is setting 0x20. */
enum class RecordingMode(val value: Int, val label: String) {
    PERFORMANCE(0, "Leistungsmodus"),
    ENERGY_SAVING(1, "Energiesparmodus"),
    ADAPTIVE(2, "Adaptiv");

    companion object {
        fun fromValue(value: Long): RecordingMode? = entries.firstOrNull { it.value.toLong() == value }
    }
}
