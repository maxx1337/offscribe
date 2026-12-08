import CryptoKit
import XCTest
@testable import Offscribe

/// Synthetic model files only (CLAUDE.md, rule 3). Mirrors ModelInstallerTest in shared/src/jvmTest.
final class ModelInstallerTests: XCTestCase {
    private var root: URL!
    private let contents: [String: Data] = [
        "encoder.int8.onnx": Data((0..<300_000).map { UInt8(truncatingIfNeeded: $0 &* 31) }),
        "decoder.int8.onnx": Data("decoder".utf8),
        "joiner.int8.onnx": Data("joiner".utf8),
        "tokens.txt": Data("<blk> 0\na 1\n".utf8),
    ]
    private var spec: ModelSpec!
    private var target: URL { root.appendingPathComponent("models/test-model") }

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        spec = ModelSpec(
            id: "test-model",
            displayName: "Test",
            summary: "",
            kind: .transducer,
            encoder: "encoder.int8.onnx",
            decoder: "decoder.int8.onnx",
            joiner: "joiner.int8.onnx",
            tokens: "tokens.txt",
            modelType: "nemo_transducer",
            files: contents.keys.sorted().map { name in
                let data = contents[name]!
                return ModelSpec.File(name: name, size: Int64(data.count), sha256: SHA256.hash(data: data).hex)
            },
            attribution: "",
            featureDim: 80,
            paddingSamples: 4800
        )
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
    }

    func testRealModelSpecComesFromSharedKotlinCode() {
        let real = ModelSpec.fastConformerDe
        XCTAssertEqual(real.id, "fastconformer-de-int8")
        XCTAssertEqual(real.files.count, 4)
        XCTAssertEqual(real.file(named: "tokens.txt")?.sha256, "abb1136142604d6d1766ad5060bd4f4b1048d7a096cd094b2d40eec3e666be9f")
        XCTAssertEqual(ModelSpec.downloadPage.host(), "maxx1337.github.io")
    }

    func testModelListComesFromSharedKotlinCode() {
        XCTAssertEqual(ModelSpec.default, ModelSpec.fastConformerDe)
        let cohere = ModelSpec.byId("cohere-transcribe-2-nano-int4")
        XCTAssertEqual(cohere?.kind, .cohere)
        XCTAssertNil(cohere?.joiner)
        XCTAssertEqual(cohere?.featureDim, 128)
        XCTAssertEqual(ModelSpec.forImportName("cohere-transcribe-2-nano-int4-v1.zip"), cohere)
        XCTAssertNil(ModelSpec.forImportName("tokens.txt"))
    }

    func testDeepLink() {
        XCTAssertTrue(DeepLink.isModelImport(URL(string: "offscribe://modell-import")!))
        XCTAssertFalse(DeepLink.isModelImport(URL(string: "offscribe://anderes")!))
        XCTAssertFalse(DeepLink.isModelImport(URL(string: "https://modell-import")!))
    }

    func testMissingBeforeImport() {
        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .missing(spec.files.map(\.name)))
    }

    func testInstallsFromStoredZipWithFolderAndExtraFiles() throws {
        var entries = [("fastconformer-de-int8-v1/", Data())]
        entries += contents.keys.sorted().map { ("fastconformer-de-int8-v1/\($0)", contents[$0]!) }
        entries.append(("fastconformer-de-int8-v1/LICENSE-MODEL.txt", Data("CC BY 4.0".utf8)))
        entries.append(("../../evil.txt", Data("x".utf8)))
        let zip = try write("model.zip", Self.storedZip(entries))
        var reported: [Double] = []

        try ModelInstaller.install(spec, sources: [zip], target: target) { reported.append($0) }

        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .ready)
        XCTAssertEqual(reported.last, 1.0)
        let installed = try FileManager.default.contentsOfDirectory(atPath: target.path).sorted()
        XCTAssertEqual(installed, contents.keys.sorted())
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent("evil.txt").path))
    }

    func testInstallsFromSingleFiles() throws {
        let urls = try contents.map { try write($0.key, $0.value) }
        try ModelInstaller.install(spec, sources: urls, target: target)
        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .ready)
    }

    func testInstallsFromUnpackedFolder() throws {
        let folder = root.appendingPathComponent("Downloads/fastconformer-de-int8-v1")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for (name, data) in contents { try data.write(to: folder.appendingPathComponent(name)) }
        try Data("x".utf8).write(to: folder.appendingPathComponent("model.json"))
        try ModelInstaller.install(spec, sources: [folder.deletingLastPathComponent()], target: target)
        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .ready)
    }

    func testWrongHashKeepsOldInstallation() throws {
        let good = try contents.map { try write($0.key, $0.value) }
        try ModelInstaller.install(spec, sources: good, target: target)

        var tampered = contents
        tampered["decoder.int8.onnx"] = Data("decodeX".utf8) // same size, other content
        let zip = try write("bad.zip", Self.storedZip(tampered.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }))
        XCTAssertThrowsError(try ModelInstaller.install(spec, sources: [zip], target: target)) { error in
            XCTAssertEqual((error as? ModelImportError)?.message, "decoder.int8.onnx: Prüfsumme stimmt nicht")
        }
        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .ready)
        XCTAssertFalse(FileManager.default.fileExists(atPath: target.path + ".import"))
    }

    func testRejectsCompressedZip() throws {
        let entries = contents.keys.sorted().map { ($0, contents[$0]!) }
        let zip = try write("deflated.zip", Self.storedZip(entries, method: 8))
        XCTAssertThrowsError(try ModelInstaller.install(spec, sources: [zip], target: target)) { error in
            XCTAssertTrue((error as? ModelImportError)?.message.contains("komprimiert") == true)
        }
    }

    func testRejectsOversizedAndUnknownFiles() throws {
        let big = try write("tokens.txt", contents["tokens.txt"]! + Data("more".utf8))
        XCTAssertThrowsError(try ModelInstaller.install(spec, sources: [big], target: target)) { error in
            XCTAssertTrue((error as? ModelImportError)?.message.contains("größer als erwartet") == true)
        }
        let unknown = try write("notes.txt", Data("x".utf8))
        XCTAssertThrowsError(try ModelInstaller.install(spec, sources: [unknown], target: target)) { error in
            XCTAssertTrue((error as? ModelImportError)?.message.contains("gehört nicht zum Modell") == true)
        }
    }

    func testReportsMissingFiles() throws {
        let one = try write("tokens.txt", contents["tokens.txt"]!)
        XCTAssertThrowsError(try ModelInstaller.install(spec, sources: [one], target: target)) { error in
            XCTAssertEqual(
                (error as? ModelImportError)?.message,
                "Es fehlen: decoder.int8.onnx, encoder.int8.onnx, joiner.int8.onnx"
            )
        }
        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .missing(spec.files.map(\.name)))
    }

    func testDetectsCorruptInstallation() throws {
        let urls = try contents.map { try write($0.key, $0.value) }
        try ModelInstaller.install(spec, sources: urls, target: target)
        try Data("joineX".utf8).write(to: target.appendingPathComponent("joiner.int8.onnx"))
        XCTAssertEqual(ModelInstaller.check(spec, dir: target), .corrupt(["joiner.int8.onnx"]))
    }

    // MARK: - Helpers

    private func write(_ name: String, _ data: Data) throws -> URL {
        let dir = root.appendingPathComponent("picked-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(name)
        try data.write(to: url)
        return url
    }

    /// Minimal ZIP like `zip -0`: local headers with sizes, then an (empty) end record. CRCs are not checked
    /// by the installer (SHA-256 is), so they stay 0 here.
    static func storedZip(_ entries: [(String, Data)], method: UInt16 = 0) -> Data {
        var zip = Data()
        func u16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { zip.append(contentsOf: $0) } }
        func u32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { zip.append(contentsOf: $0) } }
        for (name, data) in entries {
            let nameBytes = Data(name.utf8)
            u32(0x0403_4B50); u16(10); u16(0); u16(method); u16(0); u16(0); u32(0)
            u32(UInt32(data.count)); u32(UInt32(data.count))
            u16(UInt16(nameBytes.count)); u16(4)
            zip.append(nameBytes)
            zip.append(contentsOf: [0xCA, 0xFE, 0, 0]) // extra field, skipped by the reader
            zip.append(data)
        }
        u32(0x0605_4B50)
        zip.append(Data(count: 18))
        return zip
    }
}
