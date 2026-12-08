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
    /**
     * Fetches the signature for [serial] (and the key pair on the first setup) with the user token from the
     * login web view, and saves the result in [secrets].
     */
    suspend fun run(secrets: PlaudSecrets, userToken: String, serial: String, undecryptedOriginals: Int): PlaudAccount = withContext(Dispatchers.IO) {
        val existing = secrets.account()
        val setup = PlaudKeySetup(userToken, serial, needKeyPair = false)
        // A new key pair only when there is none yet or the user signed in with another Plaud account.
        val needKeys = existing == null || !secrets.hasPrivateKey || existing.bindingToken != setup.bindingToken
        if (needKeys && secrets.hasPrivateKey && undecryptedOriginals > 0) {
            // The old key is the only one that opens those originals; replacing it would lose them.
            throw PlaudSetupException(
                "Anderes Plaud-Konto: $undecryptedOriginals Aufnahmen sind noch nicht entschlüsselt und bräuchten den bisherigen " +
                    "Schlüssel. Erst mit dem bisherigen Konto verbinden oder diese Aufnahmen löschen.",
            )
        }
        val flow = if (needKeys) PlaudKeySetup(userToken, serial, needKeyPair = true) else setup
        while (true) {
            val request = flow.nextRequest() ?: break
            if (!PlaudKeySetup.isAllowedUrl(request.url)) throw PlaudSetupException("Unerlaubte Adresse")
            val connection = URL(request.url).openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.doOutput = true
                request.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
                connection.outputStream.use { it.write(request.body.encodeToByteArray()) }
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
        account
    }
}
