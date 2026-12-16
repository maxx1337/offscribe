package de.offscribe.core.plaud

import de.offscribe.core.crypto.Fernet
import de.offscribe.core.crypto.FernetException
import de.offscribe.core.json.Json
import kotlin.io.encoding.Base64

class PlaudSetupException(message: String) : Exception(message)

/** A request that the platform sends for [PlaudKeySetup]: [method] is "POST" (JSON [body]) or "GET" (no body). */
class PlaudHttpRequest(val url: String, val headers: Map<String, String>, val body: String, val method: String = "POST")

/**
 * The one-time key setup with the user's Plaud account (E-002, E-016), as a state machine without
 * I/O: the platform signs in on web.plaud.ai in a web view, reads the `pld_ut` cookie (the user
 * token), then sends what [nextRequest] returns and feeds each answer to [accept] until
 * [nextRequest] is null. Requests go only to `*.plaud.ai` over HTTPS ([isAllowedUrl]); no audio,
 * transcript or recording data is involved.
 *
 * Endpoints, headers, the Fernet envelope and the region redirect follow plaude-archiver
 * ([PA] in docs/plaud-protokoll.md: `PlaudAPI.swift`, `plaud_cloud_pull.py`, `PLAUD_NOTE_PRO_PROTOCOL.md`).
 *
 * [needKeyPair] = false skips `gen_key`: the key pair is fetched only once per account and reused for
 * every recorder, because it is unknown whether `gen_key` returns a new pair on each call (then
 * recordings wrapped to the old key could no longer be opened).
 *
 * [needEccKey] adds `GET /device-app/device/security/user-safe-key` (E-035): the account's ECC key for the ECC session
 * of firmware V1.1.6 (protocol 22). Its answer format is not documented anywhere ([PA] only names the endpoint), so it
 * is kept as it came ([eccKeyJson]) and described without secret values ([eccKeySummary]). A failure there never
 * fails the setup: recorders with the RSA session do not need it ([eccKeyProblem] says what went wrong).
 */
class PlaudKeySetup @Throws(PlaudSetupException::class, IllegalArgumentException::class) constructor(
    private val userToken: String,
    val serial: String,
    private val needKeyPair: Boolean,
    private val needEccKey: Boolean = false,
) {
    private enum class Step { SIGN, KEYS, ECC, DONE }

    /** The account's user ID (JWT `sub`), which is also the Bluetooth bind token. */
    val bindingToken: String
    private var host: String
    private var step = Step.SIGN
    private var redirects = 0

    var serialSignature: ByteArray? = null
        private set
    var privateKeyPem: String? = null
        private set
    var publicKeyPem: String? = null
        private set

    /** The `data` object of `user-safe-key` as JSON, or null. Secret: store it like the private key. */
    var eccKeyJson: String? = null
        private set

    /** Field names and shapes of the `user-safe-key` answer, no secret values ([PlaudEccKeyInfo.describe]). */
    var eccKeySummary: String? = null
        private set

    /** Why the ECC key is missing, or null. */
    var eccKeyProblem: String? = null
        private set

    init {
        require(Regex("^[0-9A-F]{16}$").matches(serial)) { "Serial must be 16 uppercase hex digits" }
        val claims = tokenClaims(userToken)
        bindingToken = claims.subject
        host = claims.apiHost
    }

    val isDone: Boolean get() = step == Step.DONE

    fun nextRequest(): PlaudHttpRequest? = when (step) {
        Step.SIGN -> request("/device-app/device/sn-sign", mapOf("sns" to listOf(serial)))
        Step.KEYS -> request("/device-app/e2ee/gen_key", emptyMap<String, Any>())
        Step.ECC -> request("/device-app/device/security/user-safe-key", null)
        Step.DONE -> null
    }

    private fun afterKeys(): Step = if (needEccKey) Step.ECC else Step.DONE

    /**
     * Feeds the answer to the last [nextRequest]. [encryptResponseHeader] is the value of the
     * `x-encrypt-response` response header (null if absent).
     */
    @Throws(PlaudSetupException::class)
    fun accept(httpStatus: Int, encryptResponseHeader: String?, body: String) {
        check(step != Step.DONE) { "Setup already finished" }
        if (step == Step.ECC) {
            try {
                acceptChecked(httpStatus, encryptResponseHeader, body)
            } catch (e: PlaudSetupException) {
                eccKeyProblem = e.message
                step = Step.DONE
            }
            return
        }
        acceptChecked(httpStatus, encryptResponseHeader, body)
    }

    private fun acceptChecked(httpStatus: Int, encryptResponseHeader: String?, body: String) {
        if (httpStatus == 401 || httpStatus == 403) throw PlaudSetupException("Plaud-Anmeldung abgelaufen, bitte neu anmelden")
        if (httpStatus !in 200..299) throw PlaudSetupException("Plaud-Server antwortet mit HTTP $httpStatus")
        val envelope = decodeEnvelope(encryptResponseHeader, body)
        val status = (envelope["status"] ?: envelope["code"]) as? Double
        if (status == -302.0) {
            val api = ((envelope["data"] as? Map<*, *>)?.get("domains") as? Map<*, *>)?.get("api") as? String
            if (api == null || !isAllowedUrl(api)) throw PlaudSetupException("Ungültige Regions-Umleitung von Plaud")
            if (++redirects > 2) throw PlaudSetupException("Zu viele Regions-Umleitungen von Plaud")
            host = api.trimEnd('/')
            return
        }
        if (status != 0.0) throw PlaudSetupException("Plaud lehnt ab: ${envelope["msg"] ?: "Status $status"}")
        val data = envelope["data"] as? Map<*, *> ?: throw PlaudSetupException("Antwort von Plaud ohne Daten")
        when (step) {
            Step.SIGN -> {
                val text = (data["signature"] as? Map<*, *>)?.get(serial) as? String
                    ?: throw PlaudSetupException("Plaud liefert keine Signatur für dieses Gerät")
                val signature = decodeBase64(text)
                if (signature.size != 256) throw PlaudSetupException("Signatur hat ${signature.size} statt 256 Byte")
                serialSignature = signature
                step = if (needKeyPair) Step.KEYS else afterKeys()
            }
            Step.KEYS -> {
                val private = (data["private_key_base64"] as? String)?.let { decodeBase64(it).decodeToString() }
                val public = (data["public_key_base64"] as? String)?.let { decodeBase64(it).decodeToString() }
                if (private == null || public == null || !private.contains("PRIVATE KEY-----") || !public.contains("PUBLIC KEY-----")) {
                    throw PlaudSetupException("Plaud liefert kein gültiges Schlüsselpaar")
                }
                privateKeyPem = private
                publicKeyPem = public
                step = afterKeys()
            }
            Step.ECC -> {
                eccKeyJson = Json.write(data)
                eccKeySummary = PlaudEccKeyInfo.describe(data)
                step = Step.DONE
            }
            Step.DONE -> Unit
        }
    }

    /** [body] null: a GET without body. */
    private fun request(path: String, body: Any?): PlaudHttpRequest = PlaudHttpRequest(
        url = host + path,
        headers = buildMap {
            put("Authorization", "Bearer $userToken")
            put("app-platform", "web")
            put("edit-from", "web")
            put("X-Encrypt-Response", "1")
            if (body != null) put("Content-Type", "application/json")
        },
        body = if (body == null) "" else Json.write(body),
        method = if (body == null) "GET" else "POST",
    )

    private fun decodeEnvelope(header: String?, body: String): Map<*, *> {
        val text = if (header?.trim() == "1") {
            try {
                Fernet.decrypt(FERNET_KEY, body).decodeToString()
            } catch (e: FernetException) {
                throw PlaudSetupException("Antwort von Plaud nicht lesbar (${e.message})")
            }
        } else {
            body
        }
        return try {
            Json.parse(text) as? Map<*, *>
        } catch (e: Json.ParseException) {
            null
        } ?: throw PlaudSetupException("Antwort von Plaud ist kein JSON-Objekt")
    }

    class TokenClaims(val subject: String, val apiHost: String)

    companion object {
        const val LOGIN_URL = "https://web.plaud.ai/"
        const val TOKEN_COOKIE = "pld_ut"
        const val DEFAULT_API_HOST = "https://api.plaud.ai"

        /**
         * App-wide Fernet key of Plaud's web/app client for `X-Encrypt-Response: 1` answers. Not a user
         * secret: it is the same for everyone and published in [PA] `plaud_cloud_pull.py` (MIT).
         */
        private val FERNET_KEY = Fernet.key("8rRmMCskL3NaUiGr-UsmEEeI8NKH-ZfeGbpRGqSLpuI=")

        private val REGION_HOSTS = mapOf(
            "aws:ap-southeast-1" to "https://api-apse1.plaud.ai",
            "aws:us-east-1" to "https://api-use1.plaud.ai",
            "aws:eu-central-1" to "https://api-euc1.plaud.ai",
            "aws:us-west-2" to "https://api-usw2.plaud.ai",
        )

        private val ALLOWED = Regex("^https://([a-z0-9-]+\\.)*plaud\\.ai(/.*)?$")

        /** Only HTTPS to plaud.ai and its subdomains: used for the API and to keep the login web view on Plaud. */
        fun isAllowedUrl(url: String): Boolean = ALLOWED.matches(url)

        /** Reads `sub` and `region` from the user token (a JWT; its signature is the server's business). */
        @Throws(PlaudSetupException::class)
        fun tokenClaims(token: String): TokenClaims {
            val parts = token.split('.')
            if (parts.size != 3) throw PlaudSetupException("Plaud-Anmeldung liefert kein gültiges Token")
            val payload = try {
                Json.parse(Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(parts[1]).decodeToString()) as? Map<*, *>
            } catch (e: Exception) {
                null
            } ?: throw PlaudSetupException("Plaud-Token nicht lesbar")
            val subject = payload["sub"] as? String
            if (subject.isNullOrEmpty() || !subject.all { it.code in 0x21..0x7e }) throw PlaudSetupException("Plaud-Token ohne Nutzer-ID")
            val host = REGION_HOSTS[payload["region"] as? String] ?: DEFAULT_API_HOST
            return TokenClaims(subject, host)
        }

        private fun decodeBase64(text: String): ByteArray = try {
            Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(text.filterNot { it.isWhitespace() })
        } catch (e: IllegalArgumentException) {
            throw PlaudSetupException("Antwort von Plaud enthält ungültiges Base64")
        }
    }
}
