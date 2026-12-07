import CryptoKit
import Foundation

enum ModelCheck: Equatable, Sendable {
    case missing([String])
    case corrupt([String])
    case ready
}

struct ModelImportError: LocalizedError, Equatable {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// Checks and installs model files, like `ModelInstaller` in the shared Kotlin code does on Android.
///
/// Every file is checked against the [ModelSpec] (size and SHA-256) before anything replaces an existing
/// installation; on any error the old installation stays as it was. Sources can be
/// - the ZIP from the download page (entries must be stored, which is how that ZIP is built),
/// - a folder, for example that ZIP unpacked by the Files app,
/// - the model files themselves.
/// Only files named in the spec are taken, by their base name, so nothing is written outside the target.
enum ModelInstaller {
    static let chunkSize = 1 << 20

    /// Sizes first (cheap), then hashes (reads every file).
    static func check(_ spec: ModelSpec, dir: URL) -> ModelCheck {
        let missing = spec.files.filter { fileSize(dir.appendingPathComponent($0.name)) != $0.size }
        if !missing.isEmpty { return .missing(missing.map(\.name)) }
        let corrupt = spec.files.filter { (try? sha256(of: dir.appendingPathComponent($0.name))) != $0.sha256 }
        return corrupt.isEmpty ? .ready : .corrupt(corrupt.map(\.name))
    }

    /// Installs the model into [target]. [progress] gets the share of model bytes written (0...1), once per percent.
    static func install(
        _ spec: ModelSpec,
        sources: [URL],
        target: URL,
        progress: @escaping (Double) -> Void = { _ in }
    ) throws {
        let fm = FileManager.default
        let parent = target.deletingLastPathComponent()
        try fm.createDirectory(at: parent, withIntermediateDirectories: true)
        let staging = parent.appendingPathComponent(target.lastPathComponent + ".import")
        try? fm.removeItem(at: staging)
        try fm.createDirectory(at: staging, withIntermediateDirectories: false)
        defer { try? fm.removeItem(at: staging) }

        let importer = Importer(spec: spec, staging: staging, progress: progress)
        for source in sources {
            try importer.add(source)
        }
        let missing = spec.files.map(\.name).filter { !importer.done.contains($0) }
        if !missing.isEmpty {
            throw ModelImportError("Es fehlen: \(missing.joined(separator: ", "))")
        }

        // Swap in: the old installation is only removed once the new one is complete and verified.
        let old = parent.appendingPathComponent(target.lastPathComponent + ".old")
        try? fm.removeItem(at: old)
        if fm.fileExists(atPath: target.path) {
            do { try fm.moveItem(at: target, to: old) } catch {
                throw ModelImportError("Kann altes Modell nicht ersetzen")
            }
        }
        do { try fm.moveItem(at: staging, to: target) } catch {
            try? fm.moveItem(at: old, to: target)
            throw ModelImportError("Kann Modell nicht nach \(target.path) verschieben")
        }
        try? fm.removeItem(at: old)
    }

    static func sha256(of url: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hasher = SHA256()
        while let data = try handle.read(upToCount: chunkSize), !data.isEmpty {
            hasher.update(data: data)
        }
        return hasher.finalize().hex
    }

    private static func fileSize(_ url: URL) -> Int64? {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: url.path),
              attributes[.type] as? FileAttributeType == .typeRegular,
              let size = attributes[.size] as? NSNumber
        else { return nil }
        return size.int64Value
    }
}

/// One import run: collects verified files in the staging folder.
private final class Importer {
    private static let localHeader: UInt32 = 0x0403_4B50
    private static let centralHeader: UInt32 = 0x0201_4B50
    private static let endOfCentralDirectory: UInt32 = 0x0605_4B50

    let spec: ModelSpec
    let staging: URL
    let progress: (Double) -> Void
    private(set) var done = Set<String>()
    private var written: Int64 = 0
    private var lastPercent = -1

    init(spec: ModelSpec, staging: URL, progress: @escaping (Double) -> Void) {
        self.spec = spec
        self.staging = staging
        self.progress = progress
    }

    func add(_ source: URL) throws {
        // URLs from the file picker are security-scoped; plain file URLs (tests) return false here.
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }

        var isDirectory: ObjCBool = false
        guard FileManager.default.fileExists(atPath: source.path, isDirectory: &isDirectory) else {
            throw ModelImportError("\(source.lastPathComponent) nicht gefunden")
        }
        if isDirectory.boolValue {
            try addFolder(source)
        } else {
            try addFile(source)
        }
    }

    /// A folder, e.g. the ZIP unpacked by the Files app: takes the model files found in it, at any depth.
    private func addFolder(_ folder: URL) throws {
        let keys: [URLResourceKey] = [.isRegularFileKey]
        guard let items = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: keys, options: [.skipsHiddenFiles]) else {
            throw ModelImportError("Ordner \(folder.lastPathComponent) lässt sich nicht lesen")
        }
        var found = false
        while let url = items.nextObject() as? URL {
            guard spec.file(named: url.lastPathComponent) != nil,
                  (try? url.resourceValues(forKeys: Set(keys)).isRegularFile) == true
            else { continue }
            try addFile(url)
            found = true
        }
        if !found {
            throw ModelImportError("Im Ordner \(folder.lastPathComponent) liegen keine Modelldateien")
        }
    }

    private func addFile(_ url: URL) throws {
        let name = url.lastPathComponent
        let handle: FileHandle
        do { handle = try FileHandle(forReadingFrom: url) } catch {
            throw ModelImportError("\(name) lässt sich nicht öffnen")
        }
        defer { try? handle.close() }

        let head = try handle.read(upToCount: 4) ?? Data()
        try handle.seek(toOffset: 0)
        if head.count == 4 && head.uint32LE(at: 0) == Self.localHeader {
            try readZip(handle, name: name)
            return
        }
        guard let file = spec.file(named: name) else {
            throw ModelImportError(
                "\(name) gehört nicht zum Modell. Erwartet: ZIP oder \(spec.files.map(\.name).joined(separator: ", "))"
            )
        }
        if done.contains(file.name) { return }
        try take(file, from: handle, length: nil)
    }

    /// Walks the local file headers of a ZIP. Only stored (uncompressed) entries with sizes in the header are
    /// supported: that is how the download page's ZIP is built (`zip -0`, see offscribe-models/scripts/build-zip.sh).
    private func readZip(_ handle: FileHandle, name zipName: String) throws {
        let unsupported = "\(zipName) ist komprimiert oder hat ein anderes ZIP-Format. Bitte die ZIP von der " +
            "Download-Seite nehmen, oder sie in der Dateien-App entpacken und den Ordner wählen."
        while true {
            guard let signature = try handle.read(upToCount: 4), signature.count == 4 else { return }
            let sig = signature.uint32LE(at: 0)
            if sig == Self.centralHeader || sig == Self.endOfCentralDirectory { return }
            guard sig == Self.localHeader else { throw ModelImportError("\(zipName) ist keine gültige ZIP-Datei") }

            let header = try readExactly(handle, count: 26, zipName: zipName)
            let flags = header.uint16LE(at: 2)
            let method = header.uint16LE(at: 4)
            let compressedSize = Int64(header.uint32LE(at: 14))
            let uncompressedSize = Int64(header.uint32LE(at: 18))
            let nameLength = Int(header.uint16LE(at: 22))
            let extraLength = Int(header.uint16LE(at: 24))
            let entryName = String(decoding: try readExactly(handle, count: nameLength, zipName: zipName), as: UTF8.self)
            try skip(handle, Int64(extraLength))

            // Bit 3: sizes follow the data, so the entry cannot even be skipped without decompressing it.
            if flags & 0x08 != 0 || compressedSize == 0xFFFF_FFFF { throw ModelImportError(unsupported) }

            let baseName = entryName.split(whereSeparator: { $0 == "/" || $0 == "\\" }).last.map(String.init) ?? ""
            guard !entryName.hasSuffix("/"), let file = spec.file(named: baseName), !done.contains(file.name) else {
                try skip(handle, compressedSize) // licence text, manifest, folders
                continue
            }
            if flags & 0x01 != 0 { throw ModelImportError("\(file.name) in \(zipName) ist verschlüsselt") }
            if method != 0 { throw ModelImportError(unsupported) }
            if compressedSize != uncompressedSize || compressedSize != file.size {
                throw ModelImportError("\(file.name) in \(zipName) hat \(uncompressedSize) statt \(file.size) Byte")
            }
            try take(file, from: handle, length: compressedSize)
        }
    }

    /// Copies [file] into staging, at most its expected size (+1 to notice oversized input), and checks the hash.
    private func take(_ file: ModelSpec.File, from input: FileHandle, length: Int64?) throws {
        let out = staging.appendingPathComponent(file.name)
        guard FileManager.default.createFile(atPath: out.path, contents: nil) else {
            throw ModelImportError("Kann \(file.name) nicht anlegen")
        }
        let output = try FileHandle(forWritingTo: out)
        defer { try? output.close() }

        var hasher = SHA256()
        var total: Int64 = 0
        let limit = length ?? (file.size + 1)
        while total < limit {
            let want = Int(min(Int64(ModelInstaller.chunkSize), limit - total))
            guard let data = try input.read(upToCount: want), !data.isEmpty else { break }
            total += Int64(data.count)
            if total > file.size {
                throw ModelImportError("\(file.name) ist größer als erwartet (\(file.size) Byte)")
            }
            hasher.update(data: data)
            try output.write(contentsOf: data)
            report(written + total)
        }
        if total != file.size {
            throw ModelImportError("\(file.name) ist unvollständig (\(total) von \(file.size) Byte)")
        }
        if hasher.finalize().hex != file.sha256 {
            throw ModelImportError("\(file.name): Prüfsumme stimmt nicht")
        }
        written += file.size
        done.insert(file.name)
    }

    private func report(_ bytes: Int64) {
        let percent = Int(bytes * 100 / max(spec.totalSize, 1))
        if percent != lastPercent {
            lastPercent = percent
            progress(Double(percent) / 100)
        }
    }

    private func readExactly(_ handle: FileHandle, count: Int, zipName: String) throws -> Data {
        if count == 0 { return Data() }
        guard let data = try handle.read(upToCount: count), data.count == count else {
            throw ModelImportError("\(zipName) ist unvollständig")
        }
        return data
    }

    private func skip(_ handle: FileHandle, _ count: Int64) throws {
        if count > 0 { try handle.seek(toOffset: try handle.offset() + UInt64(count)) }
    }
}

extension Data {
    func uint16LE(at offset: Int) -> UInt16 {
        let i = startIndex + offset
        return UInt16(self[i]) | UInt16(self[i + 1]) << 8
    }

    func uint32LE(at offset: Int) -> UInt32 {
        let i = startIndex + offset
        return UInt32(self[i]) | UInt32(self[i + 1]) << 8 | UInt32(self[i + 2]) << 16 | UInt32(self[i + 3]) << 24
    }
}

extension SHA256.Digest {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}
