package de.offscribe.core.plaud

import kotlin.io.encoding.Base64

/**
 * Describes the answer of `user-safe-key` (E-035) without revealing secrets, so the format can be learned from a
 * screenshot: one line per field with its type and size, and what a text looks like (PEM, Base64, hex). Only public
 * keys (PEM `PUBLIC KEY`, or a field whose name says "pub" and not "priv") are shown in full.
 */
object PlaudEccKeyInfo {
    fun describe(data: Map<*, *>): String = buildList { describe("", data, this) }.joinToString("\n")

    /** [describe] for the stored JSON ([PlaudKeySetup.eccKeyJson]); null if it is not a JSON object. */
    fun describeJson(json: String): String? =
        (runCatching { de.offscribe.core.json.Json.parse(json) }.getOrNull() as? Map<*, *>)?.let(::describe)

    private fun describe(prefix: String, value: Any?, out: MutableList<String>) {
        when (value) {
            is Map<*, *> -> {
                if (value.isEmpty()) out += "$prefix: leeres Objekt"
                value.entries.sortedBy { it.key.toString() }.forEach { (k, v) ->
                    describe(if (prefix.isEmpty()) k.toString() else "$prefix.$k", v, out)
                }
            }
            is List<*> -> {
                out += "$prefix: Liste mit ${value.size} Einträgen"
                value.take(3).forEachIndexed { i, v -> describe("$prefix[$i]", v, out) }
            }
            is String -> out += "$prefix: ${text(prefix, value)}"
            null -> out += "$prefix: null"
            else -> out += "$prefix: ${value::class.simpleName} $value"
        }
    }

    private fun text(name: String, value: String): String {
        // Only the field's own name counts, not its parents (`pub_info.secret` is not public).
        val lower = name.substringAfterLast('.').substringBefore('[').lowercase()
        val publicName = "pub" in lower && "priv" !in lower && "secret" !in lower
        val decoded = base64(value)
        val decodedText = decoded?.takeIf { bytes -> bytes.all { it in 0x09..0x7e } }?.decodeToString()
        val pem = pemType(value) ?: decodedText?.let(::pemType)
        val shape = when {
            pemType(value) != null -> "PEM ${pemType(value)}"
            pem != null -> "Base64 von PEM $pem (${decoded!!.size} Byte)"
            value.length % 2 == 0 && value.isNotEmpty() && value.all { it in "0123456789abcdefABCDEF" } -> "Hex, ${value.length / 2} Byte"
            decoded != null -> "Base64, ${decoded.size} Byte" + if (decoded.size == 256) " (vielleicht RSA-verschlüsselt)" else ""
            else -> "Text, ${value.length} Zeichen"
        }
        // Never print anything that holds a private key block, whatever the name or first PEM header says.
        val hasPrivate = "PRIVATE" in value || decodedText?.contains("PRIVATE") == true
        val showValue = !hasPrivate && (publicName || pem == "PUBLIC KEY")
        return if (showValue) "$shape = $value" else shape
    }

    private fun pemType(text: String): String? =
        Regex("-----BEGIN ([A-Z ]+)-----").find(text)?.groupValues?.get(1)

    private fun base64(text: String): ByteArray? {
        val clean = text.filterNot { it.isWhitespace() }
        if (clean.length < 8 || !clean.all { it.isLetterOrDigit() || it in "+/=-_" }) return null
        return try {
            Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(clean.replace('-', '+').replace('_', '/'))
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
