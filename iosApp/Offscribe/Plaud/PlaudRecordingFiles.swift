import Foundation
import Shared

/// Plaud downloads in the shared recording folder (`RecordingFiles`): the folder is created with the first bytes,
/// the partial file grows at its end and becomes `plaud.bin`, which is kept. `convert` then writes the checked
/// `audio.ogg` next to it. Implements the shared `BlockingPlaudTransferStore` for `PlaudDownloader`.
final class PlaudRecordingFiles: NSObject, BlockingPlaudTransferStore {
    private let store: RecordingStore
    private var folders: [String: URL] = [:]
    private var output: (url: URL, handle: FileHandle)?

    static let checkValueFile = "plaud-pruefwert.txt"

    init(store: RecordingStore) {
        self.store = store
    }

    private func key(_ serial: String, _ sessionId: Int64) -> String { "\(serial)/\(sessionId)" }

    /// Folder of a Plaud recording, or nil if it was never started.
    func folder(serial: String, sessionId: Int64) -> URL? {
        if let known = folders[key(serial, sessionId)], FileManager.default.fileExists(atPath: known.path) { return known }
        let found = store.allPlaudInfos().first { $0.info.plaudSerial == serial && $0.info.plaudSessionId?.int64Value == sessionId }?.dir
        if let found { folders[key(serial, sessionId)] = found }
        return found
    }

    func isDownloaded(serial: String, sessionId: Int64, sizeBytes: Int64) -> Bool {
        guard let dir = folder(serial: serial, sessionId: sessionId) else { return false }
        return FileManager.default.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL).path)
    }

    func partialLength(serial: String, sessionId: Int64) -> Int64 {
        guard let dir = folder(serial: serial, sessionId: sessionId) else { return 0 }
        return Self.size(dir.appendingPathComponent(RecordingFiles.shared.PLAUD_PARTIAL))
    }

    func discardPartial(serial: String, sessionId: Int64) throws {
        closeOutput()
        if let dir = folder(serial: serial, sessionId: sessionId) {
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_PARTIAL))
        }
    }

    func append(serial: String, sessionId: Int64, startedAtSeconds: Int64, offset: Int64, bytes: KotlinByteArray) throws {
        let dir = try folder(serial: serial, sessionId: sessionId) ?? create(serial: serial, sessionId: sessionId, startedAtSeconds: startedAtSeconds)
        let part = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_PARTIAL)
        if output?.url != part {
            closeOutput()
            if !FileManager.default.fileExists(atPath: part.path) { FileManager.default.createFile(atPath: part.path, contents: nil) }
            let handle = try FileHandle(forWritingTo: part)
            output = (part, handle)
        }
        guard let handle = output?.handle else { return }
        let end = try handle.seekToEnd()
        guard end == UInt64(offset) else { throw SpeechToTextError(message: "Teildatei hat \(end) Byte, erwartet \(offset)") }
        try handle.write(contentsOf: bytes.data)
    }

    func complete(serial: String, sessionId: Int64, sizeBytes: Int64, tailCheck: Int32) throws {
        guard let dir = folder(serial: serial, sessionId: sessionId) else { throw SpeechToTextError(message: "Aufnahmeordner fehlt") }
        try? output?.handle.synchronize()
        closeOutput()
        let part = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_PARTIAL)
        guard Self.size(part) == sizeBytes else { throw SpeechToTextError(message: "Teildatei hat \(Self.size(part)) statt \(sizeBytes) Byte") }
        try FileManager.default.moveItem(at: part, to: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL))
        // The check value's algorithm is unconfirmed (docs/plaud-protokoll.md); keep it for later comparison.
        if tailCheck >= 0 {
            try? Data(String(format: "%04x\n", tailCheck).utf8).write(to: dir.appendingPathComponent(Self.checkValueFile))
        }
    }

    /// Closes the open partial file (after a failed or cancelled run).
    func closeOutput() {
        try? output?.handle.close()
        output = nil
    }

    private func create(serial: String, sessionId: Int64, startedAtSeconds: Int64) throws -> URL {
        let start = Date(timeIntervalSince1970: TimeInterval(startedAtSeconds))
        let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: start)
        let id = RecordingFiles.shared.createId(year: Int32(c.year!), month: Int32(c.month!), day: Int32(c.day!),
                                                hour: Int32(c.hour!), minute: Int32(c.minute!), second: Int32(c.second!))
        let title = RecordingTitles.shared.plaud(year: Int32(c.year!), month: Int32(c.month!), day: Int32(c.day!),
                                                 hour: Int32(c.hour!), minute: Int32(c.minute!))
        let info = RecordingInfo(id: id, source: .plaud, title: title, startedAtMillis: startedAtSeconds * 1000,
                                 plaudSerial: serial, plaudSessionId: KotlinLong(value: sessionId))
        let dir = try store.create(info)
        folders[key(serial, sessionId)] = dir
        // Loaded again by hand after the user deleted it: automatic transfer may count it as on the iPhone again.
        try? store.updateDeletedPlaud { $0.removing(serial: serial, sessionId: sessionId) }
        return dir
    }

    private static func size(_ url: URL) -> Int64 {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
    }

    /// Decrypts `plaud.bin` in `dir` to `audio.ogg` and checks every Ogg page. The original stays; a failed
    /// conversion leaves no `audio.ogg`. Returns the playable duration in seconds.
    static func convert(_ dir: URL, rsa: RsaPkcs1Decryptor, ecc: EccP256? = nil) throws -> Double {
        let original = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL)
        let target = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO)
        let part = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO + ".neu")
        let converter = PlaudAudioConverter(rsa: rsa, ecc: ecc)
        do {
            let input = try FileHandle(forReadingFrom: original)
            defer { try? input.close() }
            FileManager.default.createFile(atPath: part.path, contents: nil)
            let out = try FileHandle(forWritingTo: part)
            defer { try? out.close() }
            while let chunk = try input.read(upToCount: 64 * 1024), !chunk.isEmpty {
                let ogg = try converter.feed(chunk: KotlinByteArray(data: chunk))
                try out.write(contentsOf: ogg.data)
            }
            let summary = try converter.finish()
            try out.synchronize()
            try replaceFile(at: target, with: part)
            // After audio.ogg: a missing marks file is filled in from it when the list is read.
            let marks = RecordingMarksCodec.shared.encode(marksMillis: converter.marksMillis)
            try? Data(marks.utf8).write(to: dir.appendingPathComponent(RecordingFiles.shared.MARKS), options: .atomic)
            return summary.durationSeconds
        } catch {
            converter.close()
            try? FileManager.default.removeItem(at: part)
            throw error
        }
    }
}
