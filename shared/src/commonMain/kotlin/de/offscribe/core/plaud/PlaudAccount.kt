package de.offscribe.core.plaud

import kotlin.io.encoding.Base64

/**
 * What the one-time setup (E-016) leaves on the phone, apart from the private key, which the
 * platform keeps in Keystore/Keychain: the bind token (Plaud user ID), the account's public key and
 * one signature per recorder serial. Nothing here is user content; it still stays in the app
 * container and out of backups.
 */
class PlaudAccount @Throws(IllegalArgumentException::class) constructor(
    val bindingToken: String,
    val publicKeyPem: String,
    val signatures: Map<String, ByteArray>,
) {
    init {
        require(bindingToken.isNotEmpty() && bindingToken.all { it.code in 0x21..0x7e }) { "Invalid bind token" }
        require(publicKeyPem.contains("PUBLIC KEY-----")) { "Invalid public key" }
        require(signatures.all { (serial, sig) -> SERIAL.matches(serial) && sig.size == 256 }) { "Invalid signature entry" }
    }

    /** The identity for one recorder, or null if that serial has not been set up yet. */
    fun identity(serial: String): PlaudIdentity? =
        signatures[serial]?.let { PlaudIdentity(serial, bindingToken, it, publicKeyPem) }

    @Throws(IllegalArgumentException::class)
    fun withSignature(serial: String, signature: ByteArray): PlaudAccount =
        PlaudAccount(bindingToken, publicKeyPem, signatures + (serial to signature.copyOf()))

    companion object {
        private val SERIAL = Regex("^[0-9A-F]{16}$")
    }
}

/** `plaud-konto.txt`: a version line, then `key=value` lines (base64 for binary and PEM). */
object PlaudAccountCodec {
    private const val HEADER = "offscribe-plaud-konto 1"

    fun encode(account: PlaudAccount): String = buildString {
        appendLine(HEADER)
        appendLine("nutzer=${account.bindingToken}")
        appendLine("oeffentlich=${Base64.encode(account.publicKeyPem.encodeToByteArray())}")
        for ((serial, sig) in account.signatures.entries.sortedBy { it.key }.map { it.key to it.value }) appendLine("signatur.$serial=${Base64.encode(sig)}")
    }

    @Throws(IllegalArgumentException::class)
    fun decode(text: String): PlaudAccount {
        val lines = text.lines()
        require(lines.firstOrNull() == HEADER) { "Not a Plaud account file" }
        var token: String? = null
        var publicKey: String? = null
        val signatures = LinkedHashMap<String, ByteArray>()
        for (line in lines.drop(1).filter { it.isNotEmpty() }) {
            val at = line.indexOf('=')
            require(at > 0) { "Malformed line" }
            val key = line.substring(0, at)
            val value = line.substring(at + 1)
            when {
                key == "nutzer" -> token = value
                key == "oeffentlich" -> publicKey = Base64.decode(value).decodeToString()
                key.startsWith("signatur.") -> signatures[key.removePrefix("signatur.")] = Base64.decode(value)
            }
        }
        return PlaudAccount(requireNotNull(token) { "Missing user" }, requireNotNull(publicKey) { "Missing public key" }, signatures)
    }
}
