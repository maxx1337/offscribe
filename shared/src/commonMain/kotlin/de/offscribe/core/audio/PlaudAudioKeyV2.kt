package de.offscribe.core.audio

import de.offscribe.core.crypto.ChaCha20
import de.offscribe.core.crypto.EccP256
import de.offscribe.core.crypto.Hkdf

/**
 * Content key of a version 2 "PLAUD.AI" file (firmware V1.1.6, E-035). Per [PA] (`PLAUD_NOTE_PRO_PROTOCOL.md`) the
 * key cipher holds an ephemeral P-256 public key `[0:65]` and the wrapped content key `[65:97]`, with HKDF info
 * `plaud-v2:audio-encrypt`. Everything else is unconfirmed: which key the ECDH uses (here the account's ECC key),
 * the HKDF salt and how the 32 bytes are unwrapped. [candidates] lists the likely combinations; the caller keeps
 * the one whose decrypted body starts with `OggS` (the file encryption has no MAC, so this is the only check).
 */
object PlaudAudioKeyV2 {
    val INFO = "plaud-v2:audio-encrypt".encodeToByteArray()

    class Candidate(val label: String, val key: ByteArray)

    fun ephemeralKey(header: PlaudAudioHeader): ByteArray = header.wrappedKey.copyOfRange(0, 65)

    fun wrapped(header: PlaudAudioHeader): ByteArray = header.wrappedKey.copyOfRange(65, 97)

    /** Candidate content keys, most likely first; empty if the ECDH fails (account key missing or not matching). */
    fun candidates(header: PlaudAudioHeader, ecc: EccP256): List<Candidate> {
        val ephemeral = ephemeralKey(header)
        if (ephemeral[0] != 4.toByte()) return emptyList()
        val shared = ecc.agreeWithAccountKey(ephemeral)
        if (shared.size != 32) return emptyList()
        val account = ecc.accountPublicKey.takeIf { it.size == 65 }
        val salts = buildList {
            add("ohne Salt" to ByteArray(0))
            add("Salt eph" to ephemeral)
            add("Salt Datei-ID" to header.fileId)
            add("Salt Nonce" to header.nonce)
            if (account != null) {
                add("Salt eph+Konto" to ephemeral + account)
                add("Salt Konto+eph" to account + ephemeral)
            }
        }
        val wrapped = wrapped(header)
        val out = mutableListOf<Candidate>()
        for ((saltLabel, salt) in salts) {
            val okm = Hkdf.expand(Hkdf.extract(salt, shared), INFO, 76)
            val k = okm.copyOfRange(0, 32)
            val n = okm.copyOfRange(32, 44)
            out += Candidate("$saltLabel, XOR", ByteArray(32) { (wrapped[it].toInt() xor k[it].toInt()).toByte() })
            out += Candidate("$saltLabel, ChaCha20 Zähler 0", ChaCha20(k, n, 0).process(wrapped))
            out += Candidate("$saltLabel, ChaCha20-Poly1305", ChaCha20(k, n, 1).process(wrapped))
            out += Candidate("$saltLabel, ChaCha20 Datei-Nonce", ChaCha20(k, header.nonce, 0).process(wrapped))
            out += Candidate("$saltLabel, HKDF direkt", k.copyOf())
            okm.fill(0)
        }
        shared.fill(0)
        return out
    }
}
