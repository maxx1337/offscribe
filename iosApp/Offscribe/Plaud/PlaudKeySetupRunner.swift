import CryptoKit
import Foundation
import Shared

/// The only network code in the app (E-016): sends the requests of the shared `PlaudKeySetup` to `*.plaud.ai`
/// over HTTPS. No audio, transcript, speaker or recording data is ever passed in here.
@MainActor
enum PlaudKeySetupRunner {
    struct Outcome {
        let account: PlaudAccount
        /// One line per field of the ECC key answer, no secrets (E-035), or why it is missing.
        let eccNote: String
    }

    /// Fetches the signature for `serial` (and the key pair on the first setup) with the user token from the
    /// login view, plus the account's ECC key (E-035), and saves the result in `secrets`.
    static func run(secrets: PlaudSecrets, userToken: String, serial: String, undecryptedOriginals: Int) async throws -> Outcome {
        let existing = secrets.account()
        let probe = try PlaudKeySetup(userToken: userToken, serial: serial, needKeyPair: false, needEccKey: true)
        // A new key pair only when there is none yet or another Plaud account signed in.
        let needKeys = existing == nil || !secrets.hasPrivateKey || existing?.bindingToken != probe.bindingToken
        if needKeys && secrets.hasPrivateKey && undecryptedOriginals > 0 {
            // The old key is the only one that opens those originals; replacing it would lose them.
            throw SpeechToTextError(message: "Anderes Plaud-Konto: \(undecryptedOriginals) Aufnahmen sind noch nicht entschlüsselt und bräuchten den bisherigen Schlüssel. Erst mit dem bisherigen Konto verbinden oder diese Aufnahmen löschen.")
        }
        let flow = needKeys ? try PlaudKeySetup(userToken: userToken, serial: serial, needKeyPair: true, needEccKey: true) : probe
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        while let request = flow.nextRequest() {
            guard PlaudKeySetup.Companion.shared.isAllowedUrl(url: request.url), let url = URL(string: request.url) else {
                throw SpeechToTextError(message: "Unerlaubte Adresse")
            }
            var urlRequest = URLRequest(url: url, timeoutInterval: 30)
            urlRequest.httpMethod = request.method
            for (name, value) in request.headers { urlRequest.setValue(value, forHTTPHeaderField: name) }
            if request.method == "POST" { urlRequest.httpBody = Data(request.body.utf8) }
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
        // Optional (E-035): a failure here never fails the RSA setup. A key from an earlier setup or account goes.
        secrets.clearEccKey()
        let note: String
        if let json = flow.eccKeyJson {
            do {
                try secrets.saveEccKey(json: json)
                note = "ECC-Schlüssel erhalten:\n\(EccKeyProbe.note(json: json) ?? "")"
            } catch {
                note = "ECC-Schlüssel erhalten, aber nicht gespeichert: \(error.localizedDescription)"
            }
        } else {
            note = "ECC-Schlüssel nicht erhalten: \(flow.eccKeyProblem ?? "unbekannt")"
        }
        return Outcome(account: account, eccNote: note)
    }

    /// The API answers redirects in its JSON body (-302); HTTP redirects are not followed.
    private final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? { nil }
    }
}

/// Finds a P-256 private key in the `user-safe-key` answer (PEM, Base64 of PEM, or 32 raw bytes as Base64/hex) and
/// returns its public key as uncompressed hex (`04…`). The format is unconfirmed (E-035); public keys are not secret.
enum EccKeyProbe {
    /// The fields of the stored answer without secrets, plus the public key if a private key was found.
    static func note(json: String) -> String? {
        guard var text = PlaudEccKeyInfo.shared.describeJson(json: json) else { return nil }
        if let pub = publicKeyHex(json: json) { text += "\nÖffentlicher ECC-Schlüssel: \(pub)" }
        return text
    }

    static func publicKeyHex(json: String) -> String? {
        guard let object = try? JSONSerialization.jsonObject(with: Data(json.utf8)) else { return nil }
        for text in strings(in: object) {
            if let key = privateKey(text) { return key.publicKey.x963Representation.map { String(format: "%02x", $0) }.joined() }
        }
        return nil
    }

    private static func strings(in value: Any) -> [String] {
        if let text = value as? String { return [text] }
        if let map = value as? [String: Any] { return map.keys.sorted().flatMap { strings(in: map[$0]!) } }
        if let list = value as? [Any] { return list.flatMap { strings(in: $0) } }
        return []
    }

    private static func privateKey(_ text: String) -> P256.Signing.PrivateKey? {
        if let key = try? P256.Signing.PrivateKey(pemRepresentation: text) { return key }
        let clean = text.filter { !$0.isWhitespace }
        if let data = Data(base64Encoded: clean, options: .ignoreUnknownCharacters) {
            if let pem = String(data: data, encoding: .utf8), let key = try? P256.Signing.PrivateKey(pemRepresentation: pem) { return key }
            if data.count == 32, let key = try? P256.Signing.PrivateKey(rawRepresentation: data) { return key }
            if let key = try? P256.Signing.PrivateKey(derRepresentation: data) { return key }
        }
        if clean.count == 64, let data = Data(hex: clean), let key = try? P256.Signing.PrivateKey(rawRepresentation: data) { return key }
        return nil
    }
}

private extension Data {
    init?(hex: String) {
        var bytes = [UInt8]()
        var index = hex.startIndex
        while index < hex.endIndex {
            let next = hex.index(index, offsetBy: 2)
            guard let byte = UInt8(hex[index..<next], radix: 16) else { return nil }
            bytes.append(byte)
            index = next
        }
        self.init(bytes)
    }
}
