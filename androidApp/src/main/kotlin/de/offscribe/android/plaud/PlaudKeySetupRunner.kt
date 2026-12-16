package de.offscribe.android.plaud

import de.offscribe.core.plaud.PlaudAccount
import de.offscribe.core.plaud.PlaudKeySetup
import de.offscribe.core.plaud.PlaudSetupException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The only network code in the app (E-016): sends the requests of [PlaudKeySetup] to `*.plaud.ai` over HTTPS.
 * No audio, transcript, speaker or recording data is ever passed in here.
 */
object PlaudKeySetupRunner {
    /** [eccNote]: one line per field of the ECC key answer without secrets (E-035), or why it is missing. */
    class Outcome(val account: PlaudAccount, val eccNote: String)

    /**
     * Fetches the signature for [serial] (and the key pair on the first setup) with the user token from the
     * login web view, plus the account's ECC key (E-035), and saves the result in [secrets].
     */
    suspend fun run(secrets: PlaudSecrets, userToken: String, serial: String, undecryptedOriginals: Int): Outcome = withContext(Dispatchers.IO) {
        val existing = secrets.account()
        val setup = PlaudKeySetup(userToken, serial, needKeyPair = false, needEccKey = true)
        // A new key pair only when there is none yet or the user signed in with another Plaud account.
        val needKeys = existing == null || !secrets.hasPrivateKey || existing.bindingToken != setup.bindingToken
        if (needKeys && secrets.hasPrivateKey && undecryptedOriginals > 0) {
            // The old key is the only one that opens those originals; replacing it would lose them.
            throw PlaudSetupException(
                "Anderes Plaud-Konto: $undecryptedOriginals Aufnahmen sind noch nicht entschlüsselt und bräuchten den bisherigen " +
                    "Schlüssel. Erst mit dem bisherigen Konto verbinden oder diese Aufnahmen löschen.",
            )
        }
        val flow = if (needKeys) PlaudKeySetup(userToken, serial, needKeyPair = true, needEccKey = true) else setup
        while (true) {
            val request = flow.nextRequest() ?: break
            if (!PlaudKeySetup.isAllowedUrl(request.url)) throw PlaudSetupException("Unerlaubte Adresse")
            val connection = URL(request.url).openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = request.method
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                request.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
                if (request.method == "POST") {
                    connection.doOutput = true
                    connection.outputStream.use { it.write(request.body.encodeToByteArray()) }
                }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.use { it.readBytes().decodeToString() } ?: ""
                flow.accept(status, connection.getHeaderField("x-encrypt-response"), body)
            } catch (e: IOException) {
                throw PlaudSetupException("Keine Verbindung zu Plaud (${e.message ?: e::class.simpleName})")
            } finally {
                connection.disconnect()
            }
        }
        val signature = checkNotNull(flow.serialSignature)
        val account = if (needKeys) {
            PlaudAccount(flow.bindingToken, checkNotNull(flow.publicKeyPem), mapOf(serial to signature))
        } else {
            existing!!.withSignature(serial, signature)
        }
        secrets.save(account, if (needKeys) flow.privateKeyPem else null)
        // Optional (E-035): a failure here never fails the RSA setup. A key from an earlier setup or account goes.
        secrets.clearEccKey()
        val eccJson = flow.eccKeyJson
        val note = if (eccJson != null) {
            runCatching { secrets.saveEccKey(eccJson) }.fold(
                onSuccess = { "ECC-Schlüssel erhalten:\n${flow.eccKeySummary.orEmpty()}" },
                onFailure = { "ECC-Schlüssel erhalten, aber nicht gespeichert: ${it.message}" },
            )
        } else {
            "ECC-Schlüssel nicht erhalten: ${flow.eccKeyProblem ?: "unbekannt"}"
        }
        Outcome(account, note)
    }
}
