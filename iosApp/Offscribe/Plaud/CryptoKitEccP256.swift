import CryptoKit
import Foundation
import Security
import Shared

/// [EccP256] with CryptoKit for the ECC session of Plaud firmware V1.1.6 (E-035). The account key comes from the
/// stored `user-safe-key` answer in the Keychain (`PlaudSecrets.eccKeyJson`). Failures return an empty array, which
/// the core rejects with a clear message.
final class CryptoKitEccP256: NSObject, EccP256, @unchecked Sendable {
    private let accountKey: P256.Signing.PrivateKey

    init(accountKey: P256.Signing.PrivateKey) {
        self.accountKey = accountKey
    }

    /// From the stored `user-safe-key` answer; nil if it holds no usable P-256 key.
    static func from(json: String?) -> CryptoKitEccP256? {
        guard let json, let pem = PlaudEcc.shared.accountKeyPem(json: json),
              let key = try? P256.Signing.PrivateKey(pemRepresentation: pem) else { return nil }
        return CryptoKitEccP256(accountKey: key)
    }

    var accountPublicKey: KotlinByteArray {
        KotlinByteArray(data: accountKey.publicKey.x963Representation)
    }

    func agreeWithAccountKey(peerPublicKey: KotlinByteArray) -> KotlinByteArray {
        guard let own = try? P256.KeyAgreement.PrivateKey(rawRepresentation: accountKey.rawRepresentation),
              let peer = try? P256.KeyAgreement.PublicKey(x963Representation: peerPublicKey.data),
              let secret = try? own.sharedSecretFromKeyAgreement(with: peer) else { return KotlinByteArray(size: 0) }
        return KotlinByteArray(data: secret.withUnsafeBytes { Data($0) })
    }

    func createEphemeral() -> EccEphemeralKey {
        Ephemeral()
    }

    func signWithAccountKey(message: KotlinByteArray) -> KotlinByteArray {
        guard let signature = try? accountKey.signature(for: message.data) else { return KotlinByteArray(size: 0) }
        return KotlinByteArray(data: signature.rawRepresentation)
    }

    func randomBytes(count: Int32) -> KotlinByteArray {
        var bytes = [UInt8](repeating: 0, count: Int(count))
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { return KotlinByteArray(size: 0) }
        return KotlinByteArray(data: Data(bytes))
    }

    private final class Ephemeral: NSObject, EccEphemeralKey, @unchecked Sendable {
        private let key = P256.KeyAgreement.PrivateKey()

        var publicKey: KotlinByteArray {
            KotlinByteArray(data: key.publicKey.x963Representation)
        }

        func agree(peerPublicKey: KotlinByteArray) -> KotlinByteArray {
            guard let peer = try? P256.KeyAgreement.PublicKey(x963Representation: peerPublicKey.data),
                  let secret = try? key.sharedSecretFromKeyAgreement(with: peer) else { return KotlinByteArray(size: 0) }
            return KotlinByteArray(data: secret.withUnsafeBytes { Data($0) })
        }
    }
}
