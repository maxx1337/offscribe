import AVFoundation
import Foundation
import Observation
import Shared

/// Imports audio files the user picked in "Dateien" or shared to the app (E-021): reads them with
/// `AudioFileReader` (WAV, M4A/AAC, MP3, CAF, AIFF, FLAC, Ogg Opus, …) as 16 kHz mono and writes `audio.wav`,
/// the format of iPhone recordings. Each file is built in a temporary folder and moved into the recordings when
/// complete, so an interrupted import leaves no half recording. Files added while one runs are queued.
/// Nothing goes over the network.
@MainActor
@Observable
final class AudioImporter {
    /// Name of the file being imported, nil when nothing runs.
    private(set) var fileName: String?
    /// 1-based position of the current file and the number of files in this run.
    private(set) var index = 0
    private(set) var count = 0
    /// Share of the current file read (0…1).
    private(set) var fraction: Double?

    var isRunning: Bool { task != nil }

    /// Called for each finished recording with its id.
    var onImported: ((String) -> Void)?
    /// Called once at the end of a run: number imported, last title, errors (one line per file), cancelled.
    var onFinished: ((ImportSummary) -> Void)?

    private let store: RecordingStore
    private var queue: [PendingFile] = []
    private var task: Task<Void, Never>?
    private var summary = ImportSummary()

    init(store: RecordingStore = .app) {
        self.store = store
    }

    /// Imports [urls] in order (at most `AudioImport.MAX_FILES`); while an import runs they are added to it.
    /// [removeAfterwards]: files iOS copied into the app's inbox for us ("Öffnen in"), deleted once read.
    /// Returns how many were accepted.
    @discardableResult
    func importFiles(_ urls: [URL], removeAfterwards: Bool = false) -> Int {
        let accepted = urls.filter(\.isFileURL).prefix(Int(AudioImport.shared.MAX_FILES))
        guard !accepted.isEmpty else { return 0 }
        queue += accepted.map { PendingFile(url: $0, removeAfterwards: removeAfterwards) }
        count += accepted.count
        if task == nil {
            summary = ImportSummary()
            index = 0
            task = Task { await run() }
        }
        return accepted.count
    }

    /// Stops the running import and drops the queued files; what was imported stays.
    func cancel() {
        for file in queue where file.removeAfterwards { try? FileManager.default.removeItem(at: file.url) }
        queue.removeAll()
        count = index
        task?.cancel()
    }

    /// Leftovers of an import the app did not finish, and old inbox files. Call at app start, before any import.
    nonisolated static func clearTemp() {
        try? FileManager.default.removeItem(at: tempRoot)
        clearOldInbox()
    }

    /// Files iOS copied into Documents/Inbox ("Öffnen in") more than 15 minutes ago and that were never imported.
    /// By the date they were added (a copy keeps the original's modification date); fresh ones may still be on
    /// their way to `onOpenURL`.
    nonisolated static func clearOldInbox() {
        let files = FileManager.default
        guard let documents = files.urls(for: .documentDirectory, in: .userDomainMask).first else { return }
        let inbox = documents.appendingPathComponent("Inbox", isDirectory: true)
        let keys: [URLResourceKey] = [.addedToDirectoryDateKey, .creationDateKey]
        let old = Date().addingTimeInterval(-15 * 60)
        for url in (try? files.contentsOfDirectory(at: inbox, includingPropertiesForKeys: keys)) ?? [] {
            let values = try? url.resourceValues(forKeys: Set(keys))
            let added = values?.addedToDirectoryDate ?? values?.creationDate ?? .distantFuture
            if added < old { try? files.removeItem(at: url) }
        }
    }

    nonisolated static var tempRoot: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("import", isDirectory: true)
    }

    private func run() async {
        while !queue.isEmpty {
            let file = queue.removeFirst()
            index += 1
            fraction = nil
            let name = file.url.lastPathComponent
            fileName = name.isEmpty ? "Audiodatei" : name
            let store = store
            let job = Task.detached(priority: .userInitiated) { [weak self] in
                try Self.importOne(file.url, name: name, store: store) { value in
                    Task { @MainActor in self?.fraction = value }
                }
            }
            do {
                let (id, title) = try await withTaskCancellationHandler {
                    try await job.value
                } onCancel: {
                    job.cancel()
                }
                summary.imported += 1
                summary.lastTitle = title
                summary.lastId = id
                onImported?(id)
            } catch is CancellationError {
                summary.cancelled = true
            } catch {
                summary.errors.append("\(name): \(Self.describe(error))")
            }
            if file.removeAfterwards { try? FileManager.default.removeItem(at: file.url) }
            if Task.isCancelled {
                summary.cancelled = true
                break
            }
        }
        fileName = nil
        fraction = nil
        task = nil
        onFinished?(summary)
        Self.clearOldInbox()
        // Files added after "Abbrechen", while the cancelled run was winding down: a run of their own.
        if !queue.isEmpty {
            count = queue.count
            index = 0
            summary = ImportSummary()
            task = Task { await run() }
        } else {
            count = 0
            index = 0
        }
    }

    /// Returns id and title of the new recording. Runs off the main thread.
    private nonisolated static func importOne(
        _ url: URL, name: String, store: RecordingStore, progress: @escaping @Sendable (Double) -> Void
    ) throws -> (String, String) {
        // Files from "Dateien" and other providers need security-scoped access; inbox copies do not.
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }

        let space = StorageCheck.shared.beforeImport(freeBytes: UserErrors.freeBytes(),
                                                     durationSeconds: duration(of: url).map { KotlinDouble(value: $0) })
        if let blocked = space as? StorageVerdict.Blocked { throw SpeechToTextError(message: blocked.message) }

        let now = Date()
        let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: now)
        let year = Int32(c.year ?? 2000), month = Int32(c.month ?? 1), day = Int32(c.day ?? 1)
        let hour = Int32(c.hour ?? 0), minute = Int32(c.minute ?? 0), second = Int32(c.second ?? 0)
        let id = RecordingFiles.shared.createId(year: year, month: month, day: day, hour: hour, minute: minute, second: second)
        let title = AudioImport.shared.title(fileName: name, year: year, month: month, day: day, hour: hour, minute: minute)

        let work = tempRoot.appendingPathComponent(id, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: work) }
        try? FileManager.default.removeItem(at: work)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)

        let writer = try WavFileWriter(url: work.appendingPathComponent(RecordingFiles.shared.AUDIO),
                                       sampleRate: RecordingStore.sampleRate)
        var checkedAt: Int64 = 0
        do {
            try AudioFileReader.read(url, sampleRate: Double(RecordingStore.sampleRate), onProgress: progress) { samples in
                try Task.checkCancellation()
                try writer.append(samples)
                if writer.dataBytes - checkedAt >= Int64(RecordingStore.sampleRate) * 2 * 30 {
                    checkedAt = writer.dataBytes
                    if StorageCheck.shared.mustStopImport(freeBytes: UserErrors.freeBytes()) {
                        throw SpeechToTextError(message: "Import abgebrochen: Der Speicher ist fast voll.")
                    }
                }
            }
            try writer.finish()
        } catch {
            try? writer.finish()
            throw error
        }
        guard writer.dataBytes > 0 else { throw SpeechToTextError(message: "Die Datei enthält keinen Ton") }

        let info = RecordingInfo(id: id, source: .imported, title: title,
                                 startedAtMillis: Int64(now.timeIntervalSince1970 * 1000))
        try Data(RecordingInfoCodec.shared.encode(info: info).utf8)
            .write(to: work.appendingPathComponent(RecordingFiles.shared.INFO), options: .atomic)
        try Task.checkCancellation()
        try store.adopt(work, as: id)
        return (id, title)
    }

    /// Duration from the file, for the storage check; nil when AVFoundation cannot tell (e.g. Ogg).
    private nonisolated static func duration(of url: URL) -> Double? {
        guard let file = try? AVAudioFile(forReading: url), file.fileFormat.sampleRate > 0 else { return nil }
        return Double(file.length) / file.fileFormat.sampleRate
    }

    private nonisolated static func describe(_ error: Error) -> String {
        if let own = error as? SpeechToTextError { return own.message }
        if UserErrors.isStorageFull(error) { return UserErrors.describe(error) }
        let ns = error as NSError
        // AVAudioFile and ExtAudioFile report unknown or broken files with OSStatus codes.
        if ns.domain == NSOSStatusErrorDomain || ns.domain == "com.apple.coreaudio.avfaudio" {
            return "Keine lesbare Audiodatei (Format nicht unterstützt oder Datei beschädigt)"
        }
        if ns.domain == NSCocoaErrorDomain && (ns.code == NSFileReadNoPermissionError || ns.code == NSFileReadNoSuchFileError) {
            return "Die Datei lässt sich nicht lesen (kein Zugriff oder nicht mehr vorhanden)"
        }
        return UserErrors.describe(error)
    }
}

/// How a run of imports ended.
struct ImportSummary: Sendable {
    var imported = 0
    var lastTitle: String?
    /// Id of the last imported recording, to open it after a single import.
    var lastId: String?
    var errors: [String] = []
    var cancelled = false
}

private struct PendingFile: Sendable {
    let url: URL
    let removeAfterwards: Bool
}
