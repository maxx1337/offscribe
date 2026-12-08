import Foundation
import Shared

/// A recording in the folder, with what the list shows. Counterpart of `StoredRecording` on Android.
struct StoredRecording: Identifiable, Equatable, Sendable {
    enum Source: Sendable { case phone, plaud }

    let id: String
    let title: String
    let source: Source
    let startedAt: Date
    let durationSeconds: Double
    /// Nil until transcribed.
    let transcript: [TranscriptPiece]?
    /// Recognized speakers as `sprecher.tsv` text (E-015), decoded by the screen; nil when none were recognized.
    var speakersText: String? = nil
    /// `transkription.txt` (shared `TranscriptionStatusCodec`): set while a transcription runs or after it was
    /// cancelled, failed or interrupted.
    var transcriptionStatusText: String? = nil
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

    func audioURL(_ id: String) throws -> URL { try dir(id).appendingPathComponent(RecordingFiles.shared.AUDIO) }
    func transcriptURL(_ id: String) throws -> URL { try dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPT) }

    /// Creates the folder and its info file; the recorder writes the audio.
    func create(id: String, title: String, startedAt: Date) throws {
        try prepareRoot()
        let dir = try dir(id)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: false)
        let info = RecordingInfo(id: id, source: .phone, title: title, startedAtMillis: Int64(startedAt.timeIntervalSince1970 * 1000))
        try Data(RecordingInfoCodec.shared.encode(info: info).utf8)
            .write(to: dir.appendingPathComponent(RecordingFiles.shared.INFO), options: .atomic)
    }

    /// All readable recordings, newest first, without [skip] (the one being recorded).
    /// Repairs WAV headers left behind when the app ended while recording.
    func list(skip: String? = nil) -> [StoredRecording] {
        let dirs = (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        return dirs
            .filter { RecordingFiles.shared.isValidId(id: $0.lastPathComponent) && $0.lastPathComponent != skip }
            .compactMap(load)
            .sorted { $0.startedAt > $1.startedAt }
    }

    func get(_ id: String) -> StoredRecording? {
        (try? dir(id)).flatMap(load)
    }

    /// Folders of all recordings, readable or not (for deleting all voice data).
    func allDirs() -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [])
            .filter { RecordingFiles.shared.isValidId(id: $0.lastPathComponent) }
    }

    func delete(_ id: String) throws {
        try FileManager.default.removeItem(at: dir(id))
    }

    /// Notes the state of a transcription next to the audio, so the list can explain it after the app was closed.
    /// Failing here must not stop the transcription.
    func writeTranscriptionStatus(_ state: TranscriptionState, reason: String?, for id: String) {
        let status = TranscriptionStatus(state: state, atMillis: Int64(Date().timeIntervalSince1970 * 1000), reason: reason)
        guard let url = try? dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPTION_STATUS) else { return }
        try? Data(TranscriptionStatusCodec.shared.encode(status: status).utf8).write(to: url, options: .atomic)
    }

    func clearTranscriptionStatus(for id: String) {
        guard let url = try? dir(id).appendingPathComponent(RecordingFiles.shared.TRANSCRIPTION_STATUS) else { return }
        try? FileManager.default.removeItem(at: url)
    }

    /// Writes the transcript (shared `TranscriptCodec`, keeps the times for the speaker assignment later).
    func saveTranscript(_ pieces: [TranscriptPiece], for id: String) throws {
        let segments = pieces.map { TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
        try Data(TranscriptCodec.shared.encode(segments: segments).utf8).write(to: transcriptURL(id), options: .atomic)
    }

    private func load(_ dir: URL) -> StoredRecording? {
        guard let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.INFO), encoding: .utf8),
              let info = try? RecordingInfoCodec.shared.decode(text: text),
              info.id == dir.lastPathComponent
        else { return nil }
        let audio = dir.appendingPathComponent(RecordingFiles.shared.AUDIO)
        Self.repairHeader(audio)
        let size = (try? FileManager.default.attributesOfItem(atPath: audio.path)[.size] as? NSNumber)?.int64Value ?? 0
        var transcript: [TranscriptPiece]?
        if let text = try? String(contentsOf: dir.appendingPathComponent(RecordingFiles.shared.TRANSCRIPT), encoding: .utf8),
           let segments = try? TranscriptCodec.shared.decode(text: text) {
            transcript = segments.map { TranscriptPiece(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
        }
        return StoredRecording(
            id: info.id,
            title: info.title,
            source: info.source == .plaud ? .plaud : .phone,
            startedAt: Date(timeIntervalSince1970: Double(info.startedAtMillis) / 1000),
            durationSeconds: Pcm16Wav.shared.durationSeconds(fileSize: size, sampleRate: Self.sampleRate),
            transcript: transcript,
            speakersText: transcript == nil ? nil : SpeakerStore.loadRecordingText(dir),
            transcriptionStatusText: try? String(
                contentsOf: dir.appendingPathComponent(RecordingFiles.shared.TRANSCRIPTION_STATUS), encoding: .utf8
            )
        )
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
