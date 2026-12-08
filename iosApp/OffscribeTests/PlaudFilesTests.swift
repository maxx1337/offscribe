import Security
import Shared
import XCTest
@testable import Offscribe

/// Plaud downloads in the recording folder (E-016) and the Keychain-backed account key, in the simulator. The
/// "PLAUD.AI" file is synthetic, around testdata/opus/tone-plaud.opus; the Bluetooth part needs a real recorder.
@MainActor
final class PlaudFilesTests: XCTestCase {
    private var root: URL!
    private var store: RecordingStore!
    private let serial = "8810ABCDEF012345"
    private let contentKey = Data((0..<32).map { UInt8(($0 * 7 + 1) & 0xff) })

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("plaud-\(UUID().uuidString)")
        store = RecordingStore(root: root)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func ogg() throws -> Data {
        let bundle = Bundle(for: Self.self)
        let url = try XCTUnwrap(bundle.url(forResource: "tone-plaud.opus", withExtension: nil, subdirectory: "opus")
            ?? bundle.url(forResource: "tone-plaud.opus", withExtension: nil))
        return try Data(contentsOf: url)
    }

    /// Header as the recorder writes it; the stand-in "RSA" below returns the key bytes stored at offset 256.
    private func plaudFile() throws -> Data {
        var header = Data(count: 512)
        header.replaceSubrange(0..<8, with: Data("PLAUD.AI".utf8))
        func put16(_ value: UInt16, _ at: Int) { header[at] = UInt8(value & 0xff); header[at + 1] = UInt8(value >> 8) }
        put16(1, 8); put16(512, 10); put16(1, 48); put16(1, 50); put16(1, 52)
        header[54] = 3 // 3 s
        let nonce = Data((0..<12).map { UInt8($0 + 3) })
        header.replaceSubrange(132..<144, with: nonce)
        header.replaceSubrange(256..<288, with: contentKey)
        let plain = KotlinByteArray(data: try ogg())
        let body = ChaCha20(key: KotlinByteArray(data: contentKey), nonce: KotlinByteArray(data: nonce), initialCounter: 0)
            .process(data: plain, offset: 0, length: plain.size, out: KotlinByteArray(size: plain.size), outOffset: 0).data
        return header + body
    }

    private final class StandInRsa: NSObject, RsaPkcs1Decryptor {
        let fixed: Data?
        init(fixed: Data? = nil) { self.fixed = fixed }
        func decrypt(ciphertext: KotlinByteArray) -> KotlinByteArray {
            KotlinByteArray(data: fixed ?? ciphertext.data.prefix(32))
        }
    }

    func testDownloadInPiecesKeepsOriginalAndConverts() throws {
        let file = try plaudFile()
        let sessionId: Int64 = 1_765_000_000
        let files = PlaudRecordingFiles(store: store)
        XCTAssertFalse(files.isDownloaded(serial: serial, sessionId: sessionId, sizeBytes: Int64(file.count)))
        try files.append(serial: serial, sessionId: sessionId, startedAtSeconds: sessionId, offset: 0, bytes: KotlinByteArray(data: file.prefix(700)))
        files.closeOutput() // connection lost

        let again = PlaudRecordingFiles(store: store) // app restarted
        XCTAssertEqual(again.partialLength(serial: serial, sessionId: sessionId), 700)
        let dir = try XCTUnwrap(again.folder(serial: serial, sessionId: sessionId))
        XCTAssertEqual(store.get(dir.lastPathComponent)?.plaud, .incomplete)
        try again.append(serial: serial, sessionId: sessionId, startedAtSeconds: sessionId, offset: 700,
                         bytes: KotlinByteArray(data: file.subdata(in: 700..<file.count)))
        try again.complete(serial: serial, sessionId: sessionId, sizeBytes: Int64(file.count), tailCheck: 0xffff)
        XCTAssertTrue(again.isDownloaded(serial: serial, sessionId: sessionId, sizeBytes: Int64(file.count)))
        XCTAssertEqual(store.get(dir.lastPathComponent)?.plaud, .notConverted)

        let seconds = try PlaudRecordingFiles.convert(dir, rsa: StandInRsa())
        XCTAssertGreaterThan(seconds, 0.5)
        let stored = try XCTUnwrap(store.get(dir.lastPathComponent))
        XCTAssertEqual(stored.plaud, .ready)
        XCTAssertEqual(stored.source, .plaud)
        XCTAssertEqual(stored.durationSeconds, 3, accuracy: 0.001)
        XCTAssertEqual(try store.audioURL(dir.lastPathComponent).lastPathComponent, "audio.ogg")
        XCTAssertEqual(try Data(contentsOf: store.audioURL(dir.lastPathComponent)), try ogg())
        XCTAssertEqual(try Data(contentsOf: dir.appendingPathComponent("plaud.bin")), file)
    }

    func testWrongKeyLeavesNoAudio() throws {
        let file = try plaudFile()
        let files = PlaudRecordingFiles(store: store)
        try files.append(serial: serial, sessionId: 7, startedAtSeconds: 1_765_000_100, offset: 0, bytes: KotlinByteArray(data: file))
        try files.complete(serial: serial, sessionId: 7, sizeBytes: Int64(file.count), tailCheck: -1)
        let dir = try XCTUnwrap(files.folder(serial: serial, sessionId: 7))
        XCTAssertThrowsError(try PlaudRecordingFiles.convert(dir, rsa: StandInRsa(fixed: Data(repeating: 1, count: 32))))
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.appendingPathComponent("audio.ogg").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: dir.appendingPathComponent("plaud.bin").path))
        // A key that fails in Security.framework (empty result) is reported, not a crash.
        XCTAssertThrowsError(try PlaudRecordingFiles.convert(dir, rsa: StandInRsa(fixed: Data())))
    }

    func testKeychainKeyDecrypts() throws {
        // Generated here, never a real Plaud key (hard rule 3).
        let attributes: [String: Any] = [kSecAttrKeyType as String: kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits as String: 2048]
        var error: Unmanaged<CFError>?
        let privateKey = try XCTUnwrap(SecKeyCreateRandomKey(attributes as CFDictionary, &error))
        let publicKey = try XCTUnwrap(SecKeyCopyPublicKey(privateKey))
        let pkcs1 = try XCTUnwrap(SecKeyCopyExternalRepresentation(privateKey, &error) as Data?)
        let pem = Pem.shared.encode(label: "PRIVATE KEY", der: Pem.shared.wrapPkcs1InPkcs8(pkcs1: KotlinByteArray(data: pkcs1)))
        // Decryption with the key itself; also runs where the Keychain is missing (unsigned CI build).
        let secret = Data((0..<80).map { UInt8($0) })
        let wrapped = try XCTUnwrap(SecKeyCreateEncryptedData(publicKey, .rsaEncryptionPKCS1, secret as CFData, &error) as Data?)
        XCTAssertEqual(KeychainRsaDecryptor(key: privateKey).decrypt(ciphertext: KotlinByteArray(data: wrapped)).data, secret)

        let secrets = PlaudSecrets.app
        secrets.clear()
        defer { secrets.clear() }
        XCTAssertNil(secrets.account())
        let account = try PlaudAccount(bindingToken: "u_test", publicKeyPem: "-----BEGIN PUBLIC KEY-----\nAA==\n-----END PUBLIC KEY-----\n",
                                       signatures: [serial: KotlinByteArray(data: Data(repeating: 5, count: 256))])
        do {
            try secrets.save(account, privateKeyPem: pem)
        } catch let error as SpeechToTextError where error.message.contains("\(errSecMissingEntitlement)") {
            // The CI runs the simulator tests unsigned (CODE_SIGNING_ALLOWED=NO): no Keychain access there.
            // Signed builds (Xcode, AltStore) have it.
            throw XCTSkip("Kein Schlüsselbund ohne Signatur: \(error.message)")
        } catch {
            return XCTFail("save: \(error)")
        }
        XCTAssertEqual(secrets.account()?.bindingToken, "u_test")
        XCTAssertNotNil(secrets.account()?.identity(serial: serial))

        let decryptor = try XCTUnwrap(secrets.decryptor())
        XCTAssertEqual(decryptor.decrypt(ciphertext: KotlinByteArray(data: wrapped)).data, secret)
    }
}
