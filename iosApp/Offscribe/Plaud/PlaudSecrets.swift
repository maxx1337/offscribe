import Foundation
import Security
import Shared

/// What the one-time Plaud setup leaves on the iPhone (E-016): `plaud/konto.txt` in Application Support (bind
/// token, public key, signatures per recorder; excluded from backups) and the account's RSA private key in the
/// Keychain (PKCS#1, "after first unlock, this device only": not in backups, never synced).
struct PlaudSecrets: Sendable {
    static let app = PlaudSecrets()

    private static let service = "de.offscribe.plaud"
    private static let keyAccount = "rsa-privat"
    /// The `user-safe-key` answer as JSON (E-035): the account's ECC key for firmware V1.1.6, format unconfirmed.
    private static let eccAccount = "ecc-konto"

    private var dir: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("plaud", isDirectory: true)
    }

    private var accountURL: URL { dir.appendingPathComponent("konto.txt") }

    func account() -> PlaudAccount? {
        guard let text = try? String(contentsOf: accountURL, encoding: .utf8) else { return nil }
        return try? PlaudAccountCodec.shared.decode(text: text)
    }

    var hasPrivateKey: Bool { (try? readKey()) != nil }

    /// Saves the account; `privateKeyPem` only on the first setup (the key pair is fetched once).
    func save(_ account: PlaudAccount, privateKeyPem: String?) throws {
        var folder = dir
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        // Account file first as ".neu", key next, then the file is moved: a failed step never pairs a key with
        // another account's file.
        let staged = accountURL.appendingPathExtension("neu")
        // Plain write: with a protection option Foundation failed in the simulator ("konto.txt.neu couldn't be
        // removed"). iOS gives app files "complete until first user authentication" by default; the staged file
        // plus rename below makes the switch atomic.
        try? FileManager.default.removeItem(at: staged)
        try Data(PlaudAccountCodec.shared.encode(account: account).utf8).write(to: staged)
        if let privateKeyPem {
            let pkcs8 = try Pem.shared.rsaPrivateKeyPkcs8(pem: privateKeyPem)
            let pkcs1 = try Pem.shared.unwrapPkcs8ToPkcs1(pkcs8: pkcs8).data
            _ = try Self.makeKey(pkcs1) // refuse a key Security.framework cannot use
            try writeKey(pkcs1)
        }
        try replaceFile(at: accountURL, with: staged)
    }

    /// RSA PKCS#1 v1.5 with the account key, or nil before the setup.
    func decryptor() -> KeychainRsaDecryptor? {
        guard let pkcs1 = try? readKey(), let key = try? Self.makeKey(pkcs1) else { return nil }
        return KeychainRsaDecryptor(key: key)
    }

    /// Removes account, keys and signatures (setup again from scratch). Recordings stay.
    func clear() {
        try? FileManager.default.removeItem(at: accountURL)
        SecItemDelete(baseQuery() as CFDictionary)
        SecItemDelete(baseQuery(Self.eccAccount) as CFDictionary)
    }

    func saveEccKey(json: String) throws {
        try writeKey(Data(json.utf8), account: Self.eccAccount)
    }

    func clearEccKey() {
        SecItemDelete(baseQuery(Self.eccAccount) as CFDictionary)
    }

    func eccKeyJson() -> String? {
        guard let data = try? readKey(account: Self.eccAccount) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func baseQuery(_ account: String = Self.keyAccount) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: Self.service,
         kSecAttrAccount as String: account]
    }

    private func writeKey(_ data: Data, account: String = Self.keyAccount) throws {
        SecItemDelete(baseQuery(account) as CFDictionary)
        var query = baseQuery(account)
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(query as CFDictionary, nil)
        guard status == errSecSuccess else { throw SpeechToTextError(message: "Schlüssel nicht im Schlüsselbund gespeichert (\(status))") }
    }

    private func readKey(account: String = Self.keyAccount) throws -> Data {
        var query = baseQuery(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data else { throw SpeechToTextError(message: "Kein Plaud-Schlüssel") }
        return data
    }

    private static func makeKey(_ pkcs1: Data) throws -> SecKey {
        let attributes: [String: Any] = [kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
                                         kSecAttrKeyClass as String: kSecAttrKeyClassPrivate]
        var error: Unmanaged<CFError>?
        guard let key = SecKeyCreateWithData(pkcs1 as CFData, attributes as CFDictionary, &error) else {
            throw SpeechToTextError(message: "Plaud-Schlüssel unbrauchbar")
        }
        return key
    }
}

/// The shared core's RSA interface backed by Security.framework. A failure returns an empty array, which the
/// core rejects as "key does not match" (Kotlin cannot catch a Swift error through this interface).
final class KeychainRsaDecryptor: NSObject, RsaPkcs1Decryptor, @unchecked Sendable {
    private let key: SecKey

    init(key: SecKey) {
        self.key = key
    }

    func decrypt(ciphertext: KotlinByteArray) -> KotlinByteArray {
        var error: Unmanaged<CFError>?
        guard let plain = SecKeyCreateDecryptedData(key, .rsaEncryptionPKCS1, ciphertext.data as CFData, &error) as Data? else {
            return KotlinByteArray(size: 0)
        }
        return KotlinByteArray(data: plain)
    }
}

/// Moves `staged` over `target` in one step (POSIX rename replaces an existing file atomically).
func replaceFile(at target: URL, with staged: URL) throws {
    guard rename(staged.path, target.path) == 0 else {
        throw SpeechToTextError(message: "\(target.lastPathComponent) nicht gespeichert (\(String(cString: strerror(errno))))")
    }
}
