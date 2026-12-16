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
    enum class Variant(val label: String) {
        FIXED("Nonce und AAD fest"),
        NONCE_XOR_SEQ_END("Nonce XOR seq (Ende)"),
        NONCE_XOR_SEQ_START("Nonce XOR seq (Anfang)"),
        AAD_PLUS_SEQ("AAD || seq"),
        SEQ_PLUS_AAD("seq || AAD"),
        AAD_SEQ_ONLY("AAD = seq"),
        ;

        fun nonce(base: ByteArray, seq: ByteArray): ByteArray = when (this) {
            NONCE_XOR_SEQ_END -> base.copyOf().also { n -> for (i in 0..3) n[8 + i] = (n[8 + i].toInt() xor seq[i].toInt()).toByte() }
            NONCE_XOR_SEQ_START -> base.copyOf().also { n -> for (i in 0..3) n[i] = (n[i].toInt() xor seq[i].toInt()).toByte() }
            else -> base
        }

        fun aad(base: ByteArray, seq: ByteArray): ByteArray = when (this) {
            AAD_PLUS_SEQ -> base + seq
            SEQ_PLUS_AAD -> seq + base
            AAD_SEQ_ONLY -> seq
            else -> base
        }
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
    var sendVariant: Variant = Variant.FIXED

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
