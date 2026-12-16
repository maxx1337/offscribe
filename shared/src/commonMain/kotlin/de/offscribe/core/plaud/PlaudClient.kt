package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.bytes.toHex
import de.offscribe.core.crypto.EccP256
import de.offscribe.core.crypto.RsaPkcs1Decryptor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Receives downloaded bytes. [write] calls arrive in order and are contiguous. */
fun interface RecordingSink {
    suspend fun write(offset: Long, bytes: ByteArray)
}

/**
 * Talks to one recorder over an established [PlaudLink]: RSA session for protocol 20/21, ECC session for 22–29
 * (firmware V1.1.6, E-035, needs [ecc]); see [PlaudAdvertisement.isRsaSession] and [PlaudAdvertisement.isEccSession].
 *
 * It unlocks, lists and downloads. The only changes it can make are the ones the user approved: recording control
 * (E-024), the recording mode (E-030) and "Autom. App-Übertragung" (E-029). It never deletes, resets, binds or updates.
 */
class PlaudClient(
    private val link: PlaudLink,
    private val identity: PlaudIdentity,
    private val rsa: RsaPkcs1Decryptor,
    private val protocolVersion: Int,
    private val timeouts: Timeouts = Timeouts(),
    /** The account's ECC key (E-035); needed for the ECC session, null if the setup did not get it. */
    private val ecc: EccP256? = null,
) {
    data class Timeouts(
        val unlock: Duration = 30.seconds,
        val handshake: Duration = 15.seconds,
        val listing: Duration = 15.seconds,
        /** Maximum silence between two packets during a download. */
        val downloadIdle: Duration = 15.seconds,
    )

    private var cipher: SessionCipher? = null
    private var nextRequestId = 1L

    var handshake: HandshakeInfo? = null
        private set

    /** Called for every packet the recorder sends on its own (battery, status, ...), see also [pollReports]. */
    var onReport: ((DeviceReport) -> Unit)? = null

    /** One exchange at a time: [pollReports] must not take a packet that answers a request. */
    private val exchange = Mutex()

    private fun report(packet: ByteArray) {
        DeviceReport.from(packet)?.let { onReport?.invoke(it) }
    }

    /**
     * Steps of the last [unlock], for the error text when the recorder drops the connection on the way (protocol 22
     * after a firmware update, 2026-12-16: we need to know where). Only opcodes and sizes, never key material.
     */
    private val unlockSteps = mutableListOf<String>()

    private fun step(text: String) {
        if (unlockSteps.size < 20) unlockSteps += text
    }

    /** Runs the signature/key exchange and the handshake. Must succeed before anything else. */
    suspend fun unlock(): HandshakeInfo = exchange.withLock {
        unlockSteps.clear()
        try {
            unlockLocked()
        } catch (e: PlaudUnlockInterrupted) {
            throw e
        } catch (e: PlaudLinkClosedException) {
            throw PlaudUnlockInterrupted(e.message ?: "", unlockSteps.toList(), protocolVersion)
        }
    }

    private suspend fun unlockLocked(): HandshakeInfo {
        check(cipher == null) { "Already unlocked" }
        if (link.maxWriteLength < PlaudLink.MIN_WRITE_LENGTH) {
            throw PlaudProtocolException("Bluetooth packets too small (${link.maxWriteLength} bytes)")
        }
        if (PlaudAdvertisement.isEccSession(protocolVersion)) return eccUnlock()
        val signatureChunks = PlaudPackets.preHandshakeChunks(PlaudCommand.SIGNATURE, identity.serialSignature)
        signatureChunks.forEach { link.write(it) }
        step("Signatur gesendet (${identity.serialSignature.size} B, ${signatureChunks.size} Pakete, MTU ${link.maxWriteLength})")
        val assembler = KeyExchangeAssembler()
        var publicKeySent = false
        val secret = withTimeout(timeouts.unlock) {
            var result: ByteArray? = null
            while (result == null) {
                val packet = link.receive()
                if (packet.size < 2) throw PlaudProtocolException("Truncated pre-handshake packet")
                step("empfangen 0x${packet.u16le(0).toString(16)} (${packet.size} B)")
                when (packet.u16le(0)) {
                    PlaudCommand.PUBLIC_KEY_REQUEST -> if (!publicKeySent) {
                        PlaudPackets.preHandshakeChunks(PlaudCommand.KEY_EXCHANGE, identity.publicKeyPem.encodeToByteArray())
                            .forEach { link.write(it) }
                        publicKeySent = true
                        step("öffentlicher Schlüssel gesendet")
                    }
                    PlaudCommand.KEY_EXCHANGE -> result = assembler.add(packet)
                    PlaudCommand.ECDH_START -> throw PlaudEcdhSessionRequired()
                    else -> throw PlaudProtocolException("Unexpected pre-handshake packet 0x${packet.u16le(0).toString(16)}")
                }
            }
            result
        }
        val material = rsa.decrypt(secret)
        step("Sitzungsschlüssel entschlüsselt")
        cipher = try {
            PlaudSessionCipher(material)
        } finally {
            material.fill(0)
        }
        return performHandshake().also { handshake = it }
    }

    /**
     * ECC session (E-035): `0xFE36` → `0xFE30` → `0xFE31` → `0xFE34`, then the handshake. Only auth_mode 2 (a recorder
     * already bound to this account); a first bind would bind the recorder and is not allowed (rule 2).
     */
    private suspend fun eccUnlock(): HandshakeInfo {
        val ecc = ecc ?: throw PlaudEccKeyMissing()
        val hello = withTimeout(timeouts.unlock) {
            link.write(PlaudEcc.request())
            step("ECC angefragt (0xFE36)")
            var hello: PlaudEcc.DeviceHello? = null
            while (hello == null) {
                val packet = link.receive()
                if (packet.size < 2) throw PlaudProtocolException("Truncated pre-handshake packet")
                step("empfangen 0x${packet.u16le(0).toString(16)} (${packet.size} B)")
                if (packet.u16le(0) != PlaudCommand.ECDH_START) {
                    throw PlaudProtocolException("Unexpected ECC packet 0x${packet.u16le(0).toString(16)}")
                }
                hello = PlaudEcc.parseHello(packet)
            }
            hello
        }
        if (hello.authMode != PlaudEcc.AUTH_RECONNECT) throw PlaudEccBindRequired(hello.authMode)
        val ephemeral = ecc.createEphemeral()
        val appNonce = ecc.randomBytes(PlaudEcc.NONCE_SIZE)
        if (ephemeral.publicKey.size != PlaudEcc.POINT_SIZE || appNonce.size != PlaudEcc.NONCE_SIZE) {
            throw PlaudProtocolException("ECC key generation failed")
        }
        val signature = ecc.signWithAccountKey(PlaudEcc.signedMessage(hello, appNonce, identity.serial, ephemeral.publicKey))
        if (signature.size != PlaudEcc.SIGNATURE_SIZE) throw PlaudProtocolException("ECC signature failed (account key unusable)")
        withTimeout(timeouts.unlock) {
            link.write(PlaudEcc.answer(appNonce, signature, ephemeral.publicKey))
            step("ECC-Antwort gesendet (0xFE31)")
            while (true) {
                val packet = link.receive()
                if (packet.size < 3) throw PlaudProtocolException("Truncated pre-handshake packet")
                step("empfangen 0x${packet.u16le(0).toString(16)} ${packet.copyOfRange(2, minOf(packet.size, 4)).toHex()}")
                if (packet.u16le(0) != PlaudCommand.ECC_CONFIRM) throw PlaudProtocolException("Unexpected ECC packet 0x${packet.u16le(0).toString(16)}")
                if (packet[2].toInt() != 0) throw PlaudProtocolException("Recorder rejected the ECC session (status ${packet[2].toInt() and 0xff})")
                break
            }
        }
        val shared = ephemeral.agree(hello.ephemeralKey)
        if (shared.size != 32) throw PlaudProtocolException("ECDH failed")
        val material = PlaudEcc.deriveMaterial(shared, hello.nonce, appNonce)
        shared.fill(0)
        val session = try {
            PlaudEccSessionCipher(material)
        } finally {
            material.fill(0)
        }
        cipher = session
        return performHandshake(firstReply = probeEccVariant(session)).also { handshake = it }
    }

    /**
     * Sends the handshake with each candidate [PlaudEccSessionCipher.Variant] (each with sequence number 1) until the
     * recorder answers; its answer is tried with every variant and fixes the one in use. Returns that first decrypted
     * answer. A recorder may drop the link on a packet it cannot authenticate instead of ignoring it: [EccProbeMemory]
     * then starts the next connection with the next variant, and keeps the one that worked.
     */
    private suspend fun probeEccVariant(ecc: PlaudEccSessionCipher): ByteArray {
        val variants = PlaudEccSessionCipher.Variant.entries
        val first = EccProbeMemory.start(identity.serial, variants.size)
        for (offset in variants.indices) {
            val index = (first + offset) % variants.size
            val variant = variants[index]
            ecc.sendVariant = variant
            ecc.restartSendSequence()
            EccProbeMemory.tried(identity.serial, index, variants.size)
            send(PlaudPackets.handshake(identity.bindingToken, protocolVersion, confirm = false))
            step("Handshake gesendet (Variante ${index + 1}/${variants.size}: ${variant.label})")
            val packet = withTimeoutOrNull(ECC_PROBE_WAIT) { link.receive() } ?: continue
            val plain = try {
                ecc.decrypt(packet)
            } catch (e: PlaudProtocolException) {
                step("Antwort nicht entschlüsselbar (${packet.size} B, seq ${packet.copyOfRange(0, minOf(4, packet.size)).toHex()})")
                throw e
            }
            val found = ecc.variant ?: variant
            EccProbeMemory.worked(identity.serial, variants.indexOf(found))
            step("Verschlüsselung erkannt: ${found.label}")
            return plain
        }
        throw PlaudProtocolException("Recorder did not answer the ECC handshake in any variant")
    }

    private suspend fun performHandshake(firstReply: ByteArray? = null): HandshakeInfo = withTimeout(timeouts.handshake) {
        if (firstReply == null) {
            send(PlaudPackets.handshake(identity.bindingToken, protocolVersion, confirm = false))
            step("Handshake gesendet")
        }
        var pending = firstReply
        var confirmed = false
        var result: HandshakeInfo? = null
        while (result == null) {
            val reply = pending ?: receive()
            pending = null
            step("Antwort ${reply.firstOrNull()?.toInt()?.and(0xff)}/${reply.getOrNull(1)?.toInt()?.and(0xff)} (${reply.size} B)")
            if (reply.isResponse(PlaudCommand.SERIAL_CHECK) && !confirmed) {
                confirmed = true
                send(PlaudPackets.handshake(identity.bindingToken, protocolVersion, confirm = true))
            } else if (reply.isResponse(PlaudCommand.HANDSHAKE)) {
                result = HandshakeInfo.parse(reply)
            } else {
                // An unsolicited status report (battery etc.).
                report(reply)
            }
        }
        result
    }

    /**
     * While idle: reads what the recorder sends on its own for up to [window] and hands it to [onReport], so a
     * report is seen when it arrives, not at the next request. Waits for a running request first.
     */
    suspend fun pollReports(window: Duration) {
        exchange.withLock {
            requireCipher()
            withTimeoutOrNull(window) {
                while (true) report(receive())
            }
        }
    }

    suspend fun listRecordings(): List<DeviceRecording> = exchange.withLock { listLocked() }

    /** Asks for the battery (command 9, read-only). The answer also reaches [onReport]. Short timeout: it is extra. */
    suspend fun battery(): RecorderBattery = request(PlaudPackets.batteryQuery(), timeout = 3.seconds) { packet ->
        DeviceReport.from(packet)?.battery?.also { report(packet) }
    }

    /**
     * Starts a recording on the recorder (E-024). Returns its `session_id`; the answers also reach [onReport]. Like the
     * Plaud app (capture 2026-12-11), "resume" (22) follows the start; whether the recorder needs it is unconfirmed.
     */
    suspend fun startRecording(): Long {
        val id = request(PlaudPackets.startRecording()) { packet ->
            DeviceReport.from(packet)?.takeIf { it.recordingStarted }?.also { report(packet) }?.recordingSessionId
        }
        resumeRecording(id)
        return id
    }

    /** Pauses the recording [sessionId] (E-024). */
    suspend fun pauseRecording(sessionId: Long) {
        request(PlaudPackets.pauseRecording(sessionId)) { packet ->
            DeviceReport.from(packet)?.takeIf { it.recordingPaused && it.recordingSessionId == sessionId }?.also { report(packet) }
        }
    }

    /** Continues the paused recording [sessionId] (E-024). */
    suspend fun resumeRecording(sessionId: Long) {
        request(PlaudPackets.resumeRecording(sessionId)) { packet ->
            DeviceReport.from(packet)?.takeIf { it.recordingResumed && it.recordingSessionId == sessionId }?.also { report(packet) }
        }
    }

    /** Stops the running recording (E-024). Returns its `session_id`; the answer also reaches [onReport]. */
    suspend fun stopRecording(): Long = request(PlaudPackets.stopRecording()) { packet ->
        DeviceReport.from(packet)?.takeIf { it.recordingStopped }?.also { report(packet) }?.recordingSessionId
    }

    /** The recorder's recording mode (setting 0x20); null for a value Offscribe does not know. */
    suspend fun recordingMode(): RecordingMode? = request(PlaudPackets.readRecordingMode()) { packet ->
        settingValue(packet, PlaudSetting.RECORDING_MODE)?.let { Result.success(RecordingMode.fromValue(it)) }
    }.getOrNull()

    /** Sets the recording mode (setting 0x20, E-030). Throws if the recorder answers with another mode. */
    suspend fun setRecordingMode(mode: RecordingMode) {
        val confirmed = request(PlaudPackets.writeRecordingMode(mode)) { packet -> settingValue(packet, PlaudSetting.RECORDING_MODE) }
        if (confirmed != mode.value.toLong()) throw PlaudProtocolException("Der Rekorder hat den Aufnahmemodus nicht übernommen.")
    }

    private fun settingValue(packet: ByteArray, id: Int): Long? =
        if (packet.isResponse(PlaudCommand.SETTING) && packet.size >= 9 && packet.u16le(3) == id) packet.u32le(5) else null

    /** Sends [packet] and waits for the answer [accept] returns non-null for; everything else is a report. */
    private suspend fun <T : Any> request(packet: ByteArray, timeout: Duration = timeouts.listing, accept: (ByteArray) -> T?): T = exchange.withLock {
        send(packet)
        withTimeout(timeout) {
            var result: T? = null
            while (result == null) {
                val reply = receive()
                result = accept(reply)
                if (result == null) report(reply)
            }
            result
        }
    }

    /**
     * Switches the recorder's "Autom. App-Übertragung" (its iBeacon) on or off, the one setting Offscribe may write
     * (E-029). Returns true once the recorder confirms the value. The answer carries no request ID: a late answer to
     * an earlier write with the other value is skipped.
     */
    suspend fun setAutoTransfer(on: Boolean): Boolean = exchange.withLock {
        send(PlaudPackets.writeAutoTransfer(on))
        withTimeout(timeouts.listing) {
            var confirmed: Boolean? = null
            while (confirmed == null) {
                val packet = receive()
                if (packet.isResponse(PlaudCommand.SETTING) && packet.size >= 9 && packet.u16le(3) == PlaudSetting.AUTO_TRANSFER) {
                    if ((packet.u32le(5) != 0L) == on) confirmed = on
                } else {
                    report(packet)
                }
            }
            confirmed
        }
    }

    private suspend fun listLocked(): List<DeviceRecording> {
        val requestId = nextRequestId++
        val assembler = SessionListAssembler(requestId, protocolVersion)
        send(PlaudPackets.sessionList(requestId))
        return withTimeout(timeouts.listing) {
            var result: List<DeviceRecording>? = null
            while (result == null) {
                val packet = receive()
                when {
                    // A late page of an earlier list that timed out: skip it.
                    packet.isResponse(PlaudCommand.SESSION_LIST) && packet.size >= 7 && packet.u32le(3) != requestId -> Unit
                    packet.isResponse(PlaudCommand.SESSION_LIST) -> result = assembler.add(packet)
                    else -> report(packet)
                }
            }
            result
        }
    }

    /**
     * Downloads [recording] from [fromOffset] to its end into [sink]. Returns the device's
     * transfer-tail check value (its algorithm is not confirmed yet; record it, do not reject on it).
     */
    suspend fun download(
        recording: DeviceRecording,
        sink: RecordingSink,
        fromOffset: Long = 0,
        onProgress: (received: Long, total: Long) -> Unit = { _, _ -> },
    ): Int = exchange.withLock { downloadLocked(recording, sink, fromOffset, onProgress) }

    private suspend fun downloadLocked(
        recording: DeviceRecording,
        sink: RecordingSink,
        fromOffset: Long,
        onProgress: (received: Long, total: Long) -> Unit,
    ): Int {
        val tracker = DownloadTracker(recording.sessionId, fromOffset, recording.sizeBytes, protocolVersion)
        send(PlaudPackets.download(recording.sessionId, fromOffset, recording.sizeBytes))
        while (true) {
            // Not withTimeout: its TimeoutCancellationException would look like a cancelled caller.
            val packet = withTimeoutOrNull(timeouts.downloadIdle) { receive() }
                ?: throw PlaudTimeoutException("No data for ${timeouts.downloadIdle} at byte ${tracker.position}")
            when (val event = tracker.accept(packet)) {
                is DownloadTracker.Event.Data -> {
                    sink.write(event.offset, event.bytes)
                    onProgress(tracker.position, recording.sizeBytes)
                }
                is DownloadTracker.Event.Completed -> return event.tailCheck
                DownloadTracker.Event.Ignored -> report(packet)
            }
        }
    }

    suspend fun close() {
        cipher?.close()
        cipher = null
        link.close()
    }

    private suspend fun send(packet: ByteArray) = link.write(requireCipher().encrypt(packet))

    private suspend fun receive(): ByteArray = requireCipher().decrypt(link.receive())

    private fun requireCipher(): SessionCipher = cipher ?: throw IllegalStateException("Not unlocked")

    private companion object {
        /** How long to wait for an answer to the handshake before trying the next ECC variant. */
        val ECC_PROBE_WAIT = 4.seconds
    }
}

/**
 * Which ECC variant to send first per recorder serial, for this app run (E-035). Only touched from the thread that
 * drives the client (main thread in both apps).
 */
internal object EccProbeMemory {
    private val next = mutableMapOf<String, Int>()

    fun start(serial: String, count: Int): Int = (next[serial] ?: 0).mod(count)

    /** Before sending [index]: if the link drops now, the next connection starts with the one after it. */
    fun tried(serial: String, index: Int, count: Int) {
        next[serial] = (index + 1) % count
    }

    fun worked(serial: String, index: Int) {
        next[serial] = index
    }

    fun reset() = next.clear()
}
