package de.offscribe.core.plaud

import de.offscribe.core.bytes.u32le
import de.offscribe.core.crypto.AeadException
import de.offscribe.core.crypto.ChaCha20Poly1305

/**
 * Encrypted Bluetooth session for protocol version 20.
 *
 * The device sends 80 bytes of RSA-wrapped material: key[32] | nonce[12] | AAD[12] | a 24-byte
 * ChaCha20-Poly1305 ciphertext of "PLAUD.AI" that proves the material is intact. Every packet in
 * either direction is then ChaCha20-Poly1305 over `seq u32 || packet` with that fixed nonce.
 * Our first sequence number is 2; incoming sequence numbers must strictly increase.
 */
class PlaudSessionCipher(material: ByteArray) : SessionCipher {
    private val key: ByteArray
    private val nonce: ByteArray
    private val aad: ByteArray
    private var sendCounter = 1L
    private var receiveCounter = -1L
    private var closed = false

    init {
        if (material.size != MATERIAL_SIZE) throw PlaudProtocolException("Session material is ${material.size} bytes, expected $MATERIAL_SIZE")
        key = material.copyOfRange(0, 32)
        nonce = material.copyOfRange(32, 44)
        aad = material.copyOfRange(44, 56)
        val marker = try {
            ChaCha20Poly1305.open(key, nonce, aad, material.copyOfRange(56, 80))
        } catch (e: AeadException) {
            close()
            throw PlaudProtocolException("Session key verification failed")
        }
        if (!marker.contentEquals(MARKER)) {
            close()
            throw PlaudProtocolException("Session key verification marker mismatch")
        }
    }

    override fun encrypt(packet: ByteArray): ByteArray {
        check(!closed) { "Session closed" }
        check(sendCounter < 0xffffffffL) { "Send counter exhausted" }
        sendCounter++
        return ChaCha20Poly1305.seal(key, nonce, aad, u32le(sendCounter) + packet)
    }

    override fun decrypt(packet: ByteArray): ByteArray {
        check(!closed) { "Session closed" }
        val plain = try {
            ChaCha20Poly1305.open(key, nonce, aad, packet)
        } catch (e: AeadException) {
            throw PlaudProtocolException("Packet failed authentication")
        }
        if (plain.size < 5) throw PlaudProtocolException("Truncated encrypted packet")
        val counter = plain.u32le(0)
        if (counter <= receiveCounter) throw PlaudProtocolException("Replayed or out-of-order packet")
        receiveCounter = counter
        return plain.copyOfRange(4, plain.size)
    }

    override fun close() {
        closed = true
        key.fill(0); nonce.fill(0); aad.fill(0)
    }

    companion object {
        const val MATERIAL_SIZE = 80
        val MARKER = "PLAUD.AI".encodeToByteArray()
    }
}
