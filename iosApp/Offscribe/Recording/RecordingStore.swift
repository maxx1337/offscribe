import Foundation
import Shared

/// A recording in the folder, with what the list shows. Counterpart of `StoredRecording` on Android.
struct StoredRecording: Identifiable, Equatable, Sendable {
    enum Source: Sendable { case phone, plaud, imported, joined }
    /// Plaud recordings only: how far download and decryption got (E-016).
    enum PlaudState: Sendable { case incomplete, notConverted, ready }

    let id: String
    let title: String
    let source: Source
    let startedAt: Date
    let durationSeconds: Double
    /// Nil until transcribed.
    let transcript: [TranscriptPiece]?
    /// Recognized speakers as `sprecher.tsv` text (E-015), decoded by the screen; nil when none were recognized.
    var speakersText: String? = nil
    /// Nil for phone recordings and imports.
    var plaud: PlaudState? = nil
    /// Why the last transcription gave no transcript (failed, cancelled, interrupted); hidden while one runs.
    var transcriptionNote: String? = nil
    /// The user corrected the transcript; the recognized version is kept next to it.
    var edited: Bool = false
    /// Plaud and joined recordings: marks set with the recorder's button, ms from the start.
    var marksMillis: [Int64] = []
    /// Joined recordings (E-033): the parts in playing order.
    var parts: [JoinedPart] = []

    /// Phone recordings and imports always; Plaud recordings once `audio.ogg` exists.
    var audioReady: Bool { plaud == nil || plaud == .ready }
}

/// A part of a joined recording (E-033), with its title while the part's folder is still there.
struct JoinedPart: Equatable, Sendable, Identifiable {
    let id: String
    let offsetSeconds: Double
    let durationSeconds: Double
    var title: String?
    var startedAt: Date?

    var endSeconds: Double { offsetSeconds + durationSeconds }
}

/// The recording folder (layout and file formats from the shared `RecordingFiles`): phone recordings now,
/// Plaud recordings later, in one list. Inside Application Support, excluded from backups; nothing leaves the phone.
struct RecordingStore: Sendable {
    let root: URL

    /// The app's folder. Default file protection (until first unlock), so a recording keeps writing when locked.
    static let app: RecordingStore = {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return RecordingStore(root: support.appendingPathComponent(RecordingFiles.shared.FOLDER, isDirectory: true))
    }()

    static var sampleRate: Int32 { RecordingFiles.shared.PHONE_SAMPLE_RATE }

    func dir(_ id: String) throws -> URL {
        guard RecordingFiles.shared.isValidId(id: id) else { throw SpeechToTextError(message: "Ungültige Aufnahme-ID") }
        return root.appendingPathComponent(id, isDirectory: true)
    }

    /// The audio to transcribe: `audio.ogg` of a Plaud recording, else `audio.wav` (phone recordings and imports).
    func audioURL(_ id: String) throws -> URL {
        let ogg = try dir(id).appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO)
        if FileManager.default.fileExists(atPath: ogg.path) { return ogg }
        return try dir(id).appendingPathComponent(RecordingFiles.shared.AUDIO)
    }
    func transcriptURL(_ id: String) throws -> URL { try dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPT) }

    /// Creates the folder and its info file; the recorder writes the audio.
    func create(id: String, title: String, startedAt: Date) throws {
        let info = RecordingInfo(id: id, source: .phone, title: title, startedAtMillis: Int64(startedAt.timeIntervalSince1970 * 1000))
        _ = try create(info)
    }

    /// Creates the folder of [info] with its info file and returns the folder.
    func create(_ info: RecordingInfo) throws -> URL {
        try prepareRoot()
        let dir = try dir(info.id)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: false)
        try Data(RecordingInfoCodec.shared.encode(info: info).utf8)
            .write(to: dir.appendingPathComponent(RecordingFiles.shared.INFO), options: .atomic)
        return dir
    }

    /// Moves the finished folder [prepared] (info and audio, built by `AudioImporter`) into the recordings as [id].
    /// One move, so the list never sees half an import.
    func adopt(_ prepared: URL, as id: String) throws {
        try prepareRoot()
        let target = try dir(id)
        guard !FileManager.default.fileExists(atPath: target.path) else {
            throw SpeechToTextError(message: "Aufnahme \(id) gibt es schon")
        }
        try FileManager.default.moveItem(at: prepared, to: target)
    }

    /// Folders and info of all Plaud recordings (to find a download again by serial and session).
    func allPlaudInfos() -> [(dir: URL, info: RecordingInfo)] {
        allDirs().compactMap { dir in
            guard let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.INFO), encoding: .utf8),
                  let info = try? RecordingInfoCodec.shared.decode(text: text),
                  info.id == dir.lastPathComponent, info.source == .plaud
            else { return nil }
            return (dir, info)
        }
    }

    /// All readable recordings, newest first, without [skip] (the one being recorded) and without the parts of
    /// joined recordings (E-033): they show inside the joined recording until it is split.
    /// Repairs WAV headers left behind when the app ended while recording.
    func list(skip: String? = nil) -> [StoredRecording] {
        let dirs = (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        let all = dirs
            .filter { RecordingFiles.shared.isValidId(id: $0.lastPathComponent) && $0.lastPathComponent != skip }
            .compactMap { load($0, scanMarks: true) }
        let byId = Dictionary(all.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let hidden = Set(all.flatMap { $0.parts.map(\.id) })
        return all
            .filter { !hidden.contains($0.id) }
            .map { recording in
                var r = recording
                r.parts = r.parts.map { part in
                    var p = part
                    p.title = byId[p.id]?.title
                    p.startedAt = byId[p.id]?.startedAt
                    return p
                }
                return r
            }
            .sorted { $0.startedAt > $1.startedAt }
    }

    /// One recording; does not scan `audio.ogg` for missing marks (called on the main actor), `list` does.
    func get(_ id: String) -> StoredRecording? {
        guard var recording = (try? dir(id)).flatMap({ load($0, scanMarks: false) }) else { return nil }
        recording.parts = recording.parts.map { part in
            var p = part
            let info = self.info(p.id)
            p.title = info?.title
            p.startedAt = info.map { Date(timeIntervalSince1970: Double($0.startedAtMillis) / 1000) }
            return p
        }
        return recording
    }

    /// The info of recording [id], or nil when it is gone or unreadable.
    func info(_ id: String) -> RecordingInfo? {
        guard let dir = try? dir(id),
              let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.INFO), encoding: .utf8),
              let info = try? RecordingInfoCodec.shared.decode(text: text), info.id == id
        else { return nil }
        return info
    }

    /// The parts of joined recording [id] from `teile.txt`; empty for any other recording.
    func parts(_ id: String) -> [RecordingPart] {
        guard let dir = try? dir(id) else { return [] }
        return Self.partsOf(dir)
    }

    private static func partsOf(_ dir: URL) -> [RecordingPart] {
        guard let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.PARTS), encoding: .utf8) else { return [] }
        return RecordingPartsCodec.shared.decodeOrNull(text: text) ?? []
    }

    /// Ids of all recordings that are parts of a joined recording (hidden from the list).
    func hiddenIds() -> Set<String> {
        let texts = allDirs().compactMap { try? String(contentsOf: $0.appendingPathComponent(RecordingFiles.shared.PARTS), encoding: .utf8) }
        return RecordingMerge.shared.hiddenIds(partsFiles: texts)
    }

    /// Folders of all recordings, readable or not (for deleting all voice data).
    func allDirs() -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [])
            .filter { RecordingFiles.shared.isValidId(id: $0.lastPathComponent) }
    }

    /// Deletes the recording's folder. A Plaud recording is remembered as deleted (`DeletedPlaudRecordings`), so
    /// automatic transfer does not load it from the recorder again (E-025, Nachtrag 2026-12-12).
    func delete(_ id: String) throws {
        let info = info(id)
        try FileManager.default.removeItem(at: dir(id))
        if let info, info.source == .plaud, let serial = info.plaudSerial, let sessionId = info.plaudSessionId?.int64Value {
            try? updateDeletedPlaud { $0.adding(serial: serial, sessionId: sessionId) }
        }
    }

    /// Plaud recordings the user deleted here (automatic transfer skips them).
    func deletedPlaud() -> DeletedPlaudRecordings {
        Self.deletedLock.withLock { readDeletedPlaud() }
    }

    /// Changes the list of deleted Plaud recordings (written atomically).
    func updateDeletedPlaud(_ change: (DeletedPlaudRecordings) -> DeletedPlaudRecordings) throws {
        try Self.deletedLock.withLock {
            let current = readDeletedPlaud()
            let next = change(current)
            guard next != current else { return }
            try prepareRoot()
            try Data(next.encode().utf8).write(to: root.appendingPathComponent(DeletedPlaudRecordings.companion.FILE), options: .atomic)
        }
    }

    private func readDeletedPlaud() -> DeletedPlaudRecordings {
        let text = try? String(contentsOf: root.appendingPathComponent(DeletedPlaudRecordings.companion.FILE), encoding: .utf8)
        return DeletedPlaudRecordings.companion.decode(text: text)
    }

    /// Several stores (recordings, Plaud) share the list of deleted Plaud recordings.
    private static let deletedLock = NSLock()

    /// Writes the transcript (shared `TranscriptCodec`, keeps the times for the speaker assignment later).
    func saveTranscript(_ pieces: [TranscriptPiece], for id: String) throws {
        let segments = pieces.map { TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
        // A new transcription replaces the user's corrections and the version they were made on. Removed first,
        // so a crash in between can never pair the new transcript with an old "original".
        let original = try dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPT_ORIGINAL)
        if FileManager.default.fileExists(atPath: original.path) { try FileManager.default.removeItem(at: original) }
        try Data(TranscriptCodec.shared.encode(segments: segments).utf8).write(to: transcriptURL(id), options: .atomic)
    }

    /// Saves the user's corrections; the first one keeps the recognized version (TRANSCRIPT_ORIGINAL).
    func saveEditedTranscript(_ segments: [TranscriptSegment], for id: String) throws {
        let current = try transcriptURL(id)
        let original = try dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPT_ORIGINAL)
        let files = FileManager.default
        guard files.fileExists(atPath: current.path) else { throw SpeechToTextError(message: "Kein Transkript zum Bearbeiten") }
        if !files.fileExists(atPath: original.path) {
            // Atomic, so a crash never leaves half an original that would be kept for good.
            try Data(contentsOf: current).write(to: original, options: .atomic)
        }
        try Data(TranscriptCodec.shared.encode(segments: segments).utf8).write(to: current, options: .atomic)
    }

    /// Back to the recognized version; the corrections are dropped.
    func restoreOriginalTranscript(for id: String) throws {
        let original = try dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPT_ORIGINAL)
        guard FileManager.default.fileExists(atPath: original.path) else { return }
        try replaceFile(at: transcriptURL(id), with: original)
    }

    /// New title in `info.txt`.
    func rename(_ id: String, title: String) throws {
        let url = try dir(id).appendingPathComponent(RecordingFiles.shared.INFO)
        let info = try RecordingInfoCodec.shared.decode(text: String(contentsOf: url, encoding: .utf8))
        let renamed = info.withTitle(title: title)
        try Data(RecordingInfoCodec.shared.encode(info: renamed).utf8).write(to: url, options: .atomic)
    }

    private func load(_ dir: URL, scanMarks: Bool) -> StoredRecording? {
        guard let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.INFO), encoding: .utf8),
              let info = try? RecordingInfoCodec.shared.decode(text: text),
              info.id == dir.lastPathComponent
        else { return nil }
        let audio = dir.appendingPathComponent(RecordingFiles.shared.AUDIO)
        Self.repairHeader(audio)
        let size = (try? FileManager.default.attributesOfItem(atPath: audio.path)[.size] as? NSNumber)?.int64Value ?? 0
        let plaud = info.source == .plaud ? Self.plaudState(dir) : nil
        var transcript: [TranscriptPiece]?
        if let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.TRANSCRIPT), encoding: .utf8),
           let segments = try? TranscriptCodec.shared.decode(text: text) {
            transcript = segments.map { TranscriptPiece(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
        }
        return StoredRecording(
            id: info.id,
            title: info.title,
            source: Self.source(info.source),
            startedAt: Date(timeIntervalSince1970: Double(info.startedAtMillis) / 1000),
            durationSeconds: plaud != nil ? Self.plaudDuration(dir) : Pcm16Wav.shared.durationSeconds(fileSize: size, sampleRate: Self.sampleRate),
            transcript: transcript,
            speakersText: transcript == nil ? nil : SpeakerStore.loadRecordingText(dir),
            plaud: plaud,
            transcriptionNote: Self.transcriptionStatus(dir)?.describe(jobRunning: false),
            edited: transcript != nil && FileManager.default.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.TRANSCRIPT_ORIGINAL).path),
            marksMillis: plaud == .ready ? Self.plaudMarks(dir, scan: scanMarks)
                : info.source == .joined ? Self.storedMarks(dir) : [],
            parts: info.source == .joined
                ? Self.partsOf(dir).map { JoinedPart(id: $0.id, offsetSeconds: $0.offsetSeconds, durationSeconds: $0.durationSeconds) }
                : []
        )
    }

    private static func storedMarks(_ dir: URL) -> [Int64] {
        guard let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.MARKS), encoding: .utf8),
              let marks = RecordingMarksCodec.shared.decodeOrNull(text: text)
        else { return [] }
        return marks.map { $0.int64Value }
    }

    /// Marks of a converted Plaud recording. Recordings converted before marks were known have no file yet: scan
    /// `audio.ogg` once and store the result (an empty list too).
    private static func plaudMarks(_ dir: URL, scan: Bool) -> [Int64] {
        let file = dir.appendingPathComponent(RecordingFiles.shared.MARKS)
        if let text = try? String(contentsOf: file, encoding: .utf8), let marks = RecordingMarksCodec.shared.decodeOrNull(text: text) {
            return marks.map { $0.int64Value }
        }
        guard scan, let input = try? FileHandle(forReadingFrom: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO)) else { return [] }
        defer { try? input.close() }
        let scanner = PlaudMarkScanner()
        do {
            while let chunk = try input.read(upToCount: 64 * 1024), !chunk.isEmpty {
                scanner.feed(bytes: KotlinByteArray(data: chunk))
            }
        } catch {
            return []
        }
        let marks = scanner.marksMillis
        try? Data(RecordingMarksCodec.shared.encode(marksMillis: marks).utf8).write(to: file, options: .atomic)
        return marks.map { $0.int64Value }
    }

    private static func source(_ source: RecordingSource) -> StoredRecording.Source {
        switch source {
        case .plaud: return .plaud
        case .imported: return .imported
        case .joined: return .joined
        default: return .phone
        }
    }

    static func transcriptionStatus(_ dir: URL) -> TranscriptionStatus? {
        guard let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.TRANSCRIPTION_STATUS), encoding: .utf8)
        else { return nil }
        return TranscriptionStatusCodec.shared.decodeOrNull(text: text)
    }

    /// `transkription-status.txt` next to the recording; nil removes it (transcript saved).
    func setTranscriptionStatus(_ outcome: TranscriptionOutcome?, message: String? = nil, for id: String) {
        guard let dir = try? dir(id) else { return }
        let url = dir.appendingPathComponent(RecordingFiles.shared.TRANSCRIPTION_STATUS)
        guard let outcome else {
            try? FileManager.default.removeItem(at: url)
            return
        }
        let status = TranscriptionStatus(outcome: outcome, atMillis: Int64(Date().timeIntervalSince1970 * 1000), message: message)
        try? Data(TranscriptionStatusCodec.shared.encode(status: status).utf8).write(to: url, options: .atomic)
    }

    private static func plaudState(_ dir: URL) -> StoredRecording.PlaudState {
        let files = FileManager.default
        if files.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO).path) { return .ready }
        if files.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL).path) { return .notConverted }
        return .incomplete
    }

    /// Duration from the recorder's plaintext file header, without decrypting anything.
    private static func plaudDuration(_ dir: URL) -> Double {
        let size = Int(PlaudAudioHeader.Companion.shared.SIZE)
        for name in [RecordingFiles.shared.PLAUD_ORIGINAL, RecordingFiles.shared.PLAUD_PARTIAL] {
            guard let handle = try? FileHandle(forReadingFrom: dir.appendingPathComponent(name)) else { continue }
            defer { try? handle.close() }
            guard let header = try? handle.read(upToCount: size), header.count == size,
                  let parsed = try? PlaudAudioHeader.Companion.shared.parse(bytes: KotlinByteArray(data: header))
            else { continue }
            return Double(parsed.durationSeconds)
        }
        return 0
    }

    /// Rewrites the WAV header if it does not match the file (`Pcm16Wav.needsRepair`).
    static func repairHeader(_ url: URL) {
        guard let handle = try? FileHandle(forUpdating: url) else { return }
        defer { try? handle.close() }
        let headerSize = Int(Pcm16Wav.shared.HEADER_SIZE)
        guard let size = try? handle.seekToEnd(), size >= UInt64(headerSize) else { return }
        try? handle.seek(toOffset: 0)
        guard let header = try? handle.read(upToCount: headerSize), header.count == headerSize else { return }
        let kotlinHeader = KotlinByteArray(data: header)
        let rate = Pcm16Wav.shared.sampleRate(header: kotlinHeader)
        guard rate > 0, Pcm16Wav.shared.needsRepair(header: kotlinHeader, fileSize: Int64(size)) else { return }
        let fixed = Pcm16Wav.shared.header(sampleRate: rate, dataBytes: Pcm16Wav.shared.dataBytes(fileSize: Int64(size)))
        try? handle.seek(toOffset: 0)
        try? handle.write(contentsOf: fixed.data)
    }

    private func prepareRoot() throws {
        var root = root
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? root.setResourceValues(values)
    }
}

extension KotlinByteArray {
    var data: Data {
        Data((0..<size).map { UInt8(bitPattern: get(index: $0)) })
    }
}
