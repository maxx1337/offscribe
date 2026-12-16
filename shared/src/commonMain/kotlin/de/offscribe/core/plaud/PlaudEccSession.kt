package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import de.offscribe.core.crypto.AeadException
import de.offscribe.core.crypto.ChaCha20Poly1305
import de.offscribe.core.crypto.Hkdf
import de.offscribe.core.json.Json
import kotlin.io.encoding.Base64

/** Encryption of one Bluetooth session after the unlock: RSA (protocol 20, [PlaudSessionCipher]) or ECC ([PlaudEccSessionCipher]). */
interface SessionCipher {
    fun encrypt(packet: ByteArray): ByteArray
    fun decrypt(packet: ByteArray): ByteArray
    fun close()
}

/**
 * The ECC session of firmware V1.1.6 / protocol 22 (E-035, docs/plaud-protokoll.md).
 *
 * Confirmed from a capture of the Plaud app (2026-12-16): the app sends `0xFE36 00`, the recorder answers `0xFE30`
 * (auth_mode, one unknown byte, nonce_dev 16, sig 64, eph_dev_pub 65), the app sends `0xFE31` (nonce_app 16, sig2 64,
 * eph_app_pub 65) and the recorder confirms with `0xFE34 00 ..`. `sig2` is ECDSA P-256/SHA-256 with the account key over
 * [signedMessage] (checked against the capture with the account's public key).
 *
 * Unconfirmed, from [PA] plaude-archiver `PLAUD_NOTE_PRO_PROTOCOL.md`: the session material is
 * HKDF-SHA256(salt = nonce_dev || nonce_app, ikm = ECDH secret, info = `plaud-v2:ble-session`, 56 bytes) = key 32 |
 * nonce 12 | AAD 12 ([deriveMaterial]).
 */
object PlaudEcc {
    const val AUTH_RECONNECT = 2
    const val NONCE_SIZE = 16
    const val SIGNATURE_SIZE = 64
    const val POINT_SIZE = 65
    private val SESSION_INFO = "plaud-v2:ble-session".encodeToByteArray()

    fun request(): ByteArray = u16le(PlaudCommand.ECC_REQUEST) + byteArrayOf(0)

    /**
     * [signature] is the recorder's own (device key) and is not verified: Offscribe does not have the device key
     * (E-035). The recorder's ephemeral key is therefore not authenticated; the session only proves the account to it.
     */
    class DeviceHello(val authMode: Int, val nonce: ByteArray, val signature: ByteArray, val ephemeralKey: ByteArray)

    fun parseHello(packet: ByteArray): DeviceHello {
        val body = 2 + 2 + NONCE_SIZE + SIGNATURE_SIZE + POINT_SIZE
        if (packet.size < body) throw PlaudProtocolException("Truncated 0xFE30 (${packet.size} bytes)")
        var at = 4
        val nonce = packet.copyOfRange(at, at + NONCE_SIZE).also { at += NONCE_SIZE }
        val signature = packet.copyOfRange(at, at + SIGNATURE_SIZE).also { at += SIGNATURE_SIZE }
        val key = packet.copyOfRange(at, at + POINT_SIZE)
        if (key[0] != 4.toByte()) throw PlaudProtocolException("0xFE30 without an uncompressed P-256 key")
        return DeviceHello(packet[2].toInt() and 0xff, nonce, signature, key)
    }

    fun signedMessage(hello: DeviceHello, appNonce: ByteArray, serial: String, appKey: ByteArray): ByteArray =
        hello.nonce + appNonce + serial.encodeToByteArray() + hello.ephemeralKey + appKey

    fun answer(appNonce: ByteArray, signature: ByteArray, appKey: ByteArray): ByteArray =
        u16le(PlaudCommand.ECC_ANSWER) + appNonce + signature + appKey

    fun deriveMaterial(sharedSecret: ByteArray, deviceNonce: ByteArray, appNonce: ByteArray): ByteArray =
        Hkdf.expand(Hkdf.extract(deviceNonce + appNonce, sharedSecret), SESSION_INFO, 56)

    /** The account's ECC private key (PEM) from the stored `user-safe-key` answer, or null. */
    fun accountKeyPem(json: String): String? {
        val data = runCatching { Json.parse(json) }.getOrNull() as? Map<*, *> ?: return null
        val text = data["user_ecc_priv_base64"] as? String ?: return null
        val pem = runCatching { Base64.Default.decode(text.filterNot { it.isWhitespace() }).decodeToString() }.getOrNull()
        return pem?.takeIf { "PRIVATE KEY-----" in it }
    }
}

/**
 * Packets after the ECC unlock: `seq u32 LE` in clear (app 1, 2, …; recorder with bit 31 set), then ChaCha20-Poly1305
 * ciphertext and tag (capture 2026-12-16: the first app packet has 38 bytes of plaintext, the handshake). How nonce and
 * AAD change per packet is unconfirmed, so [Variant] lists the candidates: incoming packets are tried with all of them
 * and the first that authenticates is kept ([variant]); outgoing ones use [sendVariant] until then.
 */
class PlaudEccSessionCipher(material: ByteArray) : SessionCipher {
    /**
     * Candidates for the per-packet nonce and AAD, most likely first. A fixed nonce (as in protocol 20) is ruled out:
     * in the capture of 2026-12-16, app packets with the same command header XOR to unrelated bytes, so the keystream
     * changes per packet.
     */
    enum class Variant(val label: String) {
        XOR_END_LE("Nonce XOR seq LE (Ende)"),
        XOR_START_LE("Nonce XOR seq LE (Anfang)"),
        XOR_END_BE("Nonce XOR seq BE (Ende)"),
        REPLACE_END_LE("Nonce mit seq LE (Ende)"),
        XOR_END_LE_AAD_SEQ("Nonce XOR seq LE (Ende), AAD || seq"),
        ;

        fun nonce(base: ByteArray, seq: ByteArray): ByteArray {
            val n = base.copyOf()
            when (this) {
                XOR_END_LE, XOR_END_LE_AAD_SEQ -> for (i in 0..3) n[8 + i] = (n[8 + i].toInt() xor seq[i].toInt()).toByte()
                XOR_START_LE -> for (i in 0..3) n[i] = (n[i].toInt() xor seq[i].toInt()).toByte()
                XOR_END_BE -> for (i in 0..3) n[8 + i] = (n[8 + i].toInt() xor seq[3 - i].toInt()).toByte()
                REPLACE_END_LE -> for (i in 0..3) n[8 + i] = seq[i]
            }
            return n
        }

        fun aad(base: ByteArray, seq: ByteArray): ByteArray = if (this == XOR_END_LE_AAD_SEQ) base + seq else base
    }

    private val key = material.copyOfRange(0, 32)
    private val nonce = material.copyOfRange(32, 44)
    private val aad = material.copyOfRange(44, 56)
    private var sendCounter = 0L
    private var receiveCounter = -1L
    private var closed = false

    /** The variant that authenticated an incoming packet, or null while unknown. */
    var variant: Variant? = null
        private set

    /** Used for outgoing packets while [variant] is unknown. */
    var sendVariant: Variant = Variant.entries.first()

    /** Sends the next packet with sequence number 1 again: a probe the recorder could not authenticate did not count. */
    fun restartSendSequence() {
        check(variant == null) { "Variant already known" }
        sendCounter = 0
    }

    init {
        if (material.size != 56) throw PlaudProtocolException("ECC session material is ${material.size} bytes, expected 56")
    }

    override fun encrypt(packet: ByteArray): ByteArray {
        check(!closed) { "Session closed" }
        check(sendCounter < 0x7fffffffL) { "Send counter exhausted" }
        sendCounter++
        val seq = u32le(sendCounter)
        val v = variant ?: sendVariant
        return seq + ChaCha20Poly1305.seal(key, v.nonce(nonce, seq), v.aad(aad, seq), packet)
    }

    override fun decrypt(packet: ByteArray): ByteArray {
        check(!closed) { "Session closed" }
        if (packet.size < 4 + 16 + 1) throw PlaudProtocolException("Truncated encrypted packet")
        val seq = packet.copyOfRange(0, 4)
        val body = packet.copyOfRange(4, packet.size)
        val candidates = variant?.let { listOf(it) } ?: Variant.entries
        for (v in candidates) {
            val plain = try {
                ChaCha20Poly1305.open(key, v.nonce(nonce, seq), v.aad(aad, seq), body)
            } catch (e: AeadException) {
                continue
            }
            val counter = packet.u32le(0)
            if (counter <= receiveCounter) throw PlaudProtocolException("Replayed or out-of-order packet")
            receiveCounter = counter
            variant = v
            return plain
        }
        throw PlaudProtocolException(
            if (variant == null) "ECC packet failed authentication with every known variant" else "Packet failed authentication",
        )
    }

    override fun close() {
        closed = true
        key.fill(0); nonce.fill(0); aad.fill(0)
    }
}
