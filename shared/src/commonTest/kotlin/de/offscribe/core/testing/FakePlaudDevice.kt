package de.offscribe.core.testing

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.u8
import de.offscribe.core.crypto.ChaCha20Poly1305
import de.offscribe.core.plaud.PlaudCommand
import de.offscribe.core.plaud.PlaudPackets
import kotlin.random.Random

/**
 * Device side of protocol version 20 (or another version of the RSA family, [Options.protocolVersion]), written from the published protocol notes, so the whole
 * client flow can be tested without hardware. [wrap] stands in for RSA encryption to the
 * account's public key; the test pairs it with the matching decryptor.
 */
class FakePlaudDevice(
    private val link: InMemoryLink,
    private val wrap: (ByteArray) -> ByteArray,
    private val expectedSignature: ByteArray,
    private val expectedToken: String,
    private val recordings: Map<Long, ByteArray>,
    private val options: Options = Options(),
) {
    data class Options(
        val asksForPublicKey: Boolean = false,
        val sendsSerialCheck: Boolean = false,
        val sendsUnsolicitedReports: Boolean = true,
        val handshakeStatus: Int = 0,
        /** Reported in the handshake answer; 22 since a firmware update of the Note Pro (2026-12-16). */
        val protocolVersion: Int = 20,
        /** Opens with the protocol-30 ECDH start packet (0xFE30) instead of the RSA exchange. */
        val startsWithEcdh: Boolean = false,
        /** Drops the connection once the signature is in, as seen with protocol 22 (2026-12-16, cause unknown). */
        val dropsAfterSignature: Boolean = false,
        val dataChunk: Int = 200,
        /** Simulates a dropped packet at this file offset (non-contiguous data). */
        val skipPacketAtOffset: Long? = null,
        /** Simulates a lost connection: no more packets from this file offset on. */
        val goSilentAtOffset: Long? = null,
    )

    var receivedPublicKey: String? = null
        private set
    val receivedCommands = mutableListOf<Int>()

    /** Settings written with command 8 (id → value), like "Autom. App-Übertragung" (0x31). */
    val settings = mutableMapOf<Int, Long>()

    private val random = Random(42)
    private val key = random.nextBytes(32)
    private val nonce = random.nextBytes(12)
    private val aad = random.nextBytes(12)
    private var sendCounter = 0L
    private val signatureChunks = HashMap<Int, ByteArray>()
    private val publicKeyChunks = HashMap<Int, ByteArray>()

    /** Runs until the link is cancelled. Silently ignores a wrong signature, like real firmware is believed to. */
    suspend fun run() {
        while (true) {
            val packet = link.toDevice.receive()
            if (packet.size >= 4 && packet.u16le(0) == PlaudCommand.SIGNATURE) onSignatureChunk(packet)
            else if (packet.size >= 4 && packet.u16le(0) == PlaudCommand.KEY_EXCHANGE) onPublicKeyChunk(packet)
            else onEncrypted(packet)
        }
    }

    private suspend fun onSignatureChunk(packet: ByteArray) {
        val total = packet.u8(2)
        signatureChunks[packet.u8(3)] = packet.copyOfRange(4, packet.size)
        if (signatureChunks.size < total) return
        val signature = (0 until total).fold(ByteArray(0)) { acc, i -> acc + signatureChunks.getValue(i) }
        if (options.dropsAfterSignature) {
            link.toApp.close(de.offscribe.core.plaud.PlaudLinkClosedException("Verbindung getrennt"))
            return
        }
        if (!signature.contentEquals(expectedSignature)) return
        if (options.startsWithEcdh) {
            link.toApp.send(u16le(PlaudCommand.ECDH_START) + byteArrayOf(2) + ByteArray(16 + 64 + 65))
            return
        }
        if (options.asksForPublicKey) link.toApp.send(u16le(PlaudCommand.PUBLIC_KEY_REQUEST)) else sendSessionSecret()
    }

    private suspend fun onPublicKeyChunk(packet: ByteArray) {
        val total = packet.u8(2)
        publicKeyChunks[packet.u8(3)] = packet.copyOfRange(4, packet.size)
        if (publicKeyChunks.size < total) return
        receivedPublicKey = (0 until total).fold(ByteArray(0)) { acc, i -> acc + publicKeyChunks.getValue(i) }.decodeToString()
        sendSessionSecret()
    }

    private suspend fun sendSessionSecret() {
        val marker = ChaCha20Poly1305.seal(key, nonce, aad, "PLAUD.AI".encodeToByteArray())
        val wrapped = wrap(key + nonce + aad + marker)
        check(wrapped.size == 256)
        // Three chunks: 100 + 100 + 56 bytes.
        for (index in 0 until 3) {
            val part = wrapped.copyOfRange(index * 100, minOf(256, (index + 1) * 100))
            link.toApp.send(u16le(PlaudCommand.KEY_EXCHANGE) + byteArrayOf(3, index.toByte()) + part)
        }
    }

    private suspend fun onEncrypted(sealed: ByteArray) {
        val plain = ChaCha20Poly1305.open(key, nonce, aad, sealed)
        val packet = plain.copyOfRange(4, plain.size)
        val command = packet.u16le(1)
        receivedCommands += command
        when (command) {
            PlaudCommand.HANDSHAKE -> onHandshake(packet)
            PlaudCommand.SESSION_LIST -> onList(packet)
            PlaudCommand.DOWNLOAD -> onDownload(packet)
            PlaudCommand.SETTING -> onSetting(packet)
            PlaudCommand.BATTERY -> send(byteArrayOf(1, 9, 0, 1, 0x62)) // charging, 98 %
            PlaudCommand.RECORD_START -> onRecordStart()
            PlaudCommand.RECORD_PAUSE, PlaudCommand.RECORD_RESUME -> onPauseOrResume(command, packet.u32le(3))
            PlaudCommand.RECORD_STOP -> onRecordStop()
        }
    }

    /** Recording control as captured from the Plaud app (docs/plaud-protokoll.md, 2026-12-11). */
    var recordingSessionId: Long? = null
        private set
    var recordingPaused = false
        private set

    private suspend fun onRecordStart() {
        val id = 1_765_400_000L
        recordingSessionId = id
        recordingPaused = false
        send(byteArrayOf(1, PlaudCommand.RECORD_START.toByte(), 0) + u32le(id) + byteArrayOf(0, 4, 0, 0, 0, 1))
    }

    private suspend fun onPauseOrResume(command: Int, id: Long) {
        if (id != recordingSessionId) return
        recordingPaused = command == PlaudCommand.RECORD_PAUSE
        // A report in between: the client must not take it for the answer.
        if (options.sendsUnsolicitedReports) send(byteArrayOf(1, 9, 0, 0, 0x5d))
        send(byteArrayOf(1, command.toByte(), 0) + u32le(id) + byteArrayOf(0, 0x60, 1, 0, 0, 1))
    }

    private suspend fun onRecordStop() {
        val id = recordingSessionId ?: return
        recordingSessionId = null
        send(byteArrayOf(1, PlaudCommand.RECORD_STOP.toByte(), 0) + u32le(id) + byteArrayOf(2, 1) + u32le(0x4ba00))
    }

    /** As captured from the Plaud app (docs/plaud-protokoll.md): op 1 read, op 2 write; answer `id u16 | value u32`. */
    private suspend fun onSetting(packet: ByteArray) {
        val id = packet.u16le(4)
        if (packet.u8(3) == 2) settings[id] = packet.u32le(6)
        // A report in between, as the real recorder sends them at any time.
        if (options.sendsUnsolicitedReports) send(byteArrayOf(1, 9, 0, 0, 0x5d))
        send(byteArrayOf(1, PlaudCommand.SETTING.toByte(), 0) + u16le(id) + u32le(settings[id] ?: 0))
    }

    private suspend fun onHandshake(packet: ByteArray) {
        val confirm = packet.u8(5) == 1
        val token = packet.copyOfRange(6, packet.size).decodeToString()
        check(token == expectedToken.padEnd(32, '0').take(32)) { "Fake device got token '$token'" }
        if (options.sendsUnsolicitedReports) send(byteArrayOf(1, 9, 0, 0, 0x5d)) // battery 93 %
        if (options.sendsSerialCheck && !confirm) {
            send(byteArrayOf(1, PlaudCommand.SERIAL_CHECK.toByte(), 0) + ByteArray(56))
            return
        }
        // Observed on a real Note Pro: status 0, protocol 20, tz +5:30, mono, Wi-Fi, Ogg.
        val response = "010100001400051e0101000156000701".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        response[3] = options.handshakeStatus.toByte()
        response[4] = options.protocolVersion.toByte()
        response[5] = (options.protocolVersion shr 8).toByte()
        send(response)
    }

    private suspend fun onList(packet: ByteArray) {
        val requestId = packet.u32le(3)
        val entries = recordings.entries.toList()
        val header = byteArrayOf(1, PlaudCommand.SESSION_LIST.toByte(), 0) + u32le(requestId) + u16le(entries.size)
        if (entries.isEmpty()) {
            send(header + u16le(0))
            return
        }
        // Two entries per page so multi-page assembly is exercised.
        entries.chunked(2).forEachIndexed { page, chunk ->
            var body = ByteArray(0)
            for ((id, bytes) in chunk) body += u32le(id) + u32le(bytes.size.toLong()) + byteArrayOf(0, 1)
            send(header + u16le(page * 2) + body)
        }
    }

    private suspend fun onDownload(packet: ByteArray) {
        val sessionId = packet.u32le(3)
        val from = packet.u32le(7)
        val to = packet.u32le(11)
        val file = recordings[sessionId]
        val ok = file != null && from < to && to <= file.size
        send(byteArrayOf(1, PlaudCommand.DOWNLOAD.toByte(), 0) + u32le(sessionId) + byteArrayOf(if (ok) 0 else 1))
        if (!ok) return
        var offset = from
        while (offset < to) {
            if (offset == options.goSilentAtOffset) return
            val length = minOf(options.dataChunk.toLong(), to - offset).toInt()
            if (offset != options.skipPacketAtOffset) {
                send(byteArrayOf(PlaudPackets.TYPE_DATA.toByte()) + u32le(sessionId) + u32le(offset) +
                    byteArrayOf(length.toByte()) + file.copyOfRange(offset.toInt(), offset.toInt() + length))
            }
            offset += length
            if (options.sendsUnsolicitedReports && offset == from + length) send(byteArrayOf(1, 0x8d.toByte(), 0, 0, 0, 0, 0))
        }
        send(byteArrayOf(PlaudPackets.TYPE_DATA.toByte()) + u32le(sessionId) + u32le(0xffffffffL) + byteArrayOf(0, 1))
        send(byteArrayOf(1, PlaudCommand.DOWNLOAD_TAIL.toByte(), 0) + u32le(sessionId) + u16le(0xffff))
    }

    /** A packet the device sends on its own, e.g. a status change while idle. */
    suspend fun sendUnsolicited(packet: ByteArray) = send(packet)

    private suspend fun send(packet: ByteArray) {
        sendCounter++
        link.toApp.send(ChaCha20Poly1305.seal(key, nonce, aad, u32le(sendCounter) + packet))
    }
}
