import Foundation
import Shared

/// The only network code in the app (E-016): sends the requests of the shared `PlaudKeySetup` to `*.plaud.ai`
/// over HTTPS. No audio, transcript, speaker or recording data is ever passed in here.
@MainActor
enum PlaudKeySetupRunner {
    /// Fetches the signature for `serial` (and the key pair on the first setup) with the user token from the
    /// login view, and saves the result in `secrets`.
    static func run(secrets: PlaudSecrets, userToken: String, serial: String, undecryptedOriginals: Int) async throws -> PlaudAccount {
        let existing = secrets.account()
        let probe = try PlaudKeySetup(userToken: userToken, serial: serial, needKeyPair: false)
        // A new key pair only when there is none yet or another Plaud account signed in.
        let needKeys = existing == nil || !secrets.hasPrivateKey || existing?.bindingToken != probe.bindingToken
        if needKeys && secrets.hasPrivateKey && undecryptedOriginals > 0 {
            // The old key is the only one that opens those originals; replacing it would lose them.
            throw SpeechToTextError(message: "Anderes Plaud-Konto: \(undecryptedOriginals) Aufnahmen sind noch nicht entschlüsselt und bräuchten den bisherigen Schlüssel. Erst mit dem bisherigen Konto verbinden oder diese Aufnahmen löschen.")
        }
        let flow = needKeys ? try PlaudKeySetup(userToken: userToken, serial: serial, needKeyPair: true) : probe
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        while let request = flow.nextRequest() {
            guard PlaudKeySetup.Companion.shared.isAllowedUrl(url: request.url), let url = URL(string: request.url) else {
                throw SpeechToTextError(message: "Unerlaubte Adresse")
            }
            var urlRequest = URLRequest(url: url, timeoutInterval: 30)
            urlRequest.httpMethod = "POST"
            for (name, value) in request.headers { urlRequest.setValue(value, forHTTPHeaderField: name) }
            urlRequest.httpBody = Data(request.body.utf8)
            let data: Data
            let response: URLResponse
            do {
                (data, response) = try await session.data(for: urlRequest)
            } catch {
                throw SpeechToTextError(message: "Keine Verbindung zu Plaud (\(error.localizedDescription))")
            }
            guard let http = response as? HTTPURLResponse else { throw SpeechToTextError(message: "Keine HTTP-Antwort von Plaud") }
            try flow.accept(
                httpStatus: Int32(http.statusCode),
                encryptResponseHeader: http.value(forHTTPHeaderField: "x-encrypt-response"),
                body: String(decoding: data, as: UTF8.self)
            )
        }
        guard let signature = flow.serialSignature else { throw SpeechToTextError(message: "Keine Signatur erhalten") }
        let account: PlaudAccount
        if needKeys {
            guard let publicKey = flow.publicKeyPem else { throw SpeechToTextError(message: "Kein Schlüssel erhalten") }
            account = try PlaudAccount(bindingToken: flow.bindingToken, publicKeyPem: publicKey, signatures: [serial: signature])
        } else {
            account = try existing!.withSignature(serial: serial, signature: signature)
        }
        try secrets.save(account, privateKeyPem: needKeys ? flow.privateKeyPem : nil)
        return account
    }

    /// The API answers redirects in its JSON body (-302); HTTP redirects are not followed.
    private final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? { nil }
    }
}
