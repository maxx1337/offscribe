import Foundation
import Shared

/// The speakers of a transcribed recording as plain Swift values (Kotlin objects are not `Sendable`).
struct SpeakerSummary: Sendable, Equatable {
    /// Shown label per speaker, e.g. "S1 (Anna?)".
    let labels: [String]
    /// Speaker index per transcript piece (most overlap), nil where no speech turn overlaps.
    let pieceSpeakers: [Int?]
    /// One line per speaker for the result screen.
    let description: String
    let diarizeMillis: Int
    /// Set when the stored database could not be used.
    let databaseNote: String?
    /// The recording's speakers as `sprecher.tsv` (shared `RecordingSpeakersCodec`, E-015), for the recording list.
    var recordingFile: String? = nil
}

struct SpeakerStoreError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// The speaker database file (E-011) and the speakers of each recording (`sprecher.tsv`, E-015): Application Support,
/// excluded from backups, never sent anywhere. Every read and write holds `lock`, so the screens and a running
/// transcription never see half a change; files are written atomically.
enum SpeakerStore {
    private static let lock = NSLock()

    static var file: URL {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return support.appendingPathComponent("speakers/\(DiarizationSettings.shared.EMBEDDING_MODEL_ID).ofspk")
    }

    static func load(dimension: Int = Int(DiarizationSettings.shared.EMBEDDING_DIMENSION)) -> (SpeakerDatabase, String?) {
        lock.lock()
        defer { lock.unlock() }
        return loadUnlocked(dimension: dimension)
    }

    private static func loadUnlocked(dimension: Int = Int(DiarizationSettings.shared.EMBEDDING_DIMENSION)) -> (SpeakerDatabase, String?) {
        let modelId = DiarizationSettings.shared.EMBEDDING_MODEL_ID
        let empty = SpeakerDatabase(embeddingModelId: modelId, dimension: Int32(dimension))
        excludeFolderFromBackup()
        guard let data = try? Data(contentsOf: file) else { return (empty, nil) }
        let bytes = KotlinByteArray(size: Int32(data.count))
        for (i, b) in data.enumerated() { bytes.set(index: Int32(i), value: Int8(bitPattern: b)) }
        do {
            let db = try SpeakerDatabaseCodec.shared.decode(data: bytes)
            guard db.embeddingModelId == modelId, Int(db.dimension) == dimension else {
                return (empty, "Sprecher-Datenbank gehört zu einem anderen Modell (\(db.embeddingModelId), \(db.dimension) Werte)")
            }
            return (db, nil)
        } catch {
            return (empty, "Sprecher-Datenbank unlesbar: \(error.localizedDescription)")
        }
    }

    /// Loads the database, lets `change` modify it, and saves it. Refuses to touch a database that could not be read
    /// (it would be overwritten with an empty one).
    @discardableResult
    static func update<T>(_ change: (SpeakerDatabase) throws -> T) throws -> T {
        lock.lock()
        defer { lock.unlock() }
        return try updateUnlocked(change)
    }

    private static func updateUnlocked<T>(_ change: (SpeakerDatabase) throws -> T) throws -> T {
        let (db, note) = loadUnlocked()
        if let note { throw SpeakerStoreError(message: note) }
        let result = try change(db)
        try save(db)
        return result
    }

    private static func save(_ db: SpeakerDatabase) throws {
        excludeFolderFromBackup()
        try SpeakerDatabaseCodec.shared.encode(db: db).data.write(to: file, options: .atomic)
    }

    static func recordingFile(_ recordingDir: URL) -> URL {
        recordingDir.appendingPathComponent(RecordingFiles.shared.SPEAKERS)
    }

    /// The raw `sprecher.tsv` of a recording, or nil. Decoded on the main actor (Kotlin objects are not `Sendable`).
    static func loadRecordingText(_ recordingDir: URL) -> String? {
        lock.lock()
        defer { lock.unlock() }
        return try? String(contentsOf: recordingFile(recordingDir), encoding: .utf8)
    }

    /// Runs [block] under the lock of all speaker files (splitting a joined recording writes several at once, E-033).
    static func locked<T>(_ block: () throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try block()
    }

    /// Saves (or with nil removes) the speakers of a recording.
    static func saveRecordingText(_ text: String?, in recordingDir: URL) throws {
        lock.lock()
        defer { lock.unlock() }
        try saveRecordingTextUnlocked(text, in: recordingDir)
    }

    private static func saveRecordingTextUnlocked(_ text: String?, in recordingDir: URL) throws {
        let url = recordingFile(recordingDir)
        if let text {
            try Data(text.utf8).write(to: url, options: .atomic)
        } else if FileManager.default.fileExists(atPath: url.path) {
            try FileManager.default.removeItem(at: url)
        }
    }

    /// After transcribing a recording (again): saves the fresh speakers with the earlier decisions carried over
    /// (`RecordingSpeakerData.carryOver`), so a voice is never learned twice from one recording. Without fresh speakers
    /// (recognition off or failed) the earlier file stays: its turns are times in the audio and still fit.
    static func saveAfterTranscription(_ freshText: String?, in recordingDir: URL) throws {
        guard let freshText else { return }
        lock.lock()
        defer { lock.unlock() }
        let fresh = try RecordingSpeakersCodec.shared.decode(text: freshText)
        var merged = fresh
        if let previousText = try? String(contentsOf: recordingFile(recordingDir), encoding: .utf8),
           let previous = try? RecordingSpeakersCodec.shared.decode(text: previousText) {
            merged = fresh.carryOver(previous: previous)
        }
        try saveRecordingTextUnlocked(RecordingSpeakersCodec.shared.encode(data: merged), in: recordingDir)
    }

    /// One decision about a recording's speakers: database and recording file change together under the lock.
    /// The recording file is written first: if the database then fails, a voice is at worst not learned, never twice.
    static func updateRecording(
        _ recordingDir: URL,
        _ change: (RecordingSpeakerData, SpeakerDatabase) throws -> AssignResult
    ) throws -> String? {
        lock.lock()
        defer { lock.unlock() }
        guard let text = try? String(contentsOf: recordingFile(recordingDir), encoding: .utf8) else {
            throw SpeakerStoreError(message: "Keine Sprecher zu dieser Aufnahme gespeichert")
        }
        let data = try RecordingSpeakersCodec.shared.decode(text: text)
        return try updateUnlocked { db in
            let result = try change(data, db)
            try saveRecordingTextUnlocked(RecordingSpeakersCodec.shared.encode(data: result.data), in: recordingDir)
            return result.note
        }
    }

    /// Changes a recording's speakers without the database (joining speakers); returns the new speakers.
    @discardableResult
    static func changeRecording(
        _ recordingDir: URL, _ change: (RecordingSpeakerData) throws -> RecordingSpeakerData
    ) throws -> RecordingSpeakerData {
        lock.lock()
        defer { lock.unlock() }
        guard let text = try? String(contentsOf: recordingFile(recordingDir), encoding: .utf8) else {
            throw SpeakerStoreError(message: "Keine Sprecher zu dieser Aufnahme gespeichert")
        }
        let data = try change(try RecordingSpeakersCodec.shared.decode(text: text))
        try saveRecordingTextUnlocked(RecordingSpeakersCodec.shared.encode(data: data), in: recordingDir)
        return data
    }

    /// Like `updateRecording`, for taking back a decision (no database change).
    static func unassign(_ recordingDir: URL, index: Int) throws {
        lock.lock()
        defer { lock.unlock() }
        guard let text = try? String(contentsOf: recordingFile(recordingDir), encoding: .utf8) else {
            throw SpeakerStoreError(message: "Keine Sprecher zu dieser Aufnahme gespeichert")
        }
        let data = try SpeakerAssignment.shared.unassign(data: try RecordingSpeakersCodec.shared.decode(text: text), index: Int32(index))
        try saveRecordingTextUnlocked(RecordingSpeakersCodec.shared.encode(data: data), in: recordingDir)
    }

    /// "Alle Stimmdaten löschen": every voice print and every embedding kept in a recording. Names, consents and
    /// confirmed speakers stay. An unreadable database is deleted instead; then the recordings' confirmations go too,
    /// because a new database hands out its IDs again from 1. Unreadable speaker files are deleted (they may hold
    /// embeddings); atomic writes leave no partial files behind.
    static func deleteAllVoiceData(recordingDirs: [URL]) throws {
        lock.lock()
        defer { lock.unlock() }
        let (db, note) = loadUnlocked()
        let databaseDeleted = note != nil
        if databaseDeleted {
            try FileManager.default.removeItem(at: file)
        } else {
            db.deleteAllVoicePrints(nowMillis: nowMillis())
            try save(db)
        }
        for dir in recordingDirs {
            let url = recordingFile(dir)
            guard FileManager.default.fileExists(atPath: url.path) else { continue }
            guard let text = try? String(contentsOf: url, encoding: .utf8),
                  let data = try? RecordingSpeakersCodec.shared.decode(text: text)
            else {
                try FileManager.default.removeItem(at: url)
                continue
            }
            if databaseDeleted {
                try saveRecordingTextUnlocked(RecordingSpeakersCodec.shared.encode(data: data.cleared()), in: dir)
            } else if data.hasEmbeddings {
                try saveRecordingTextUnlocked(RecordingSpeakersCodec.shared.encode(data: data.withoutEmbeddings()), in: dir)
            }
        }
    }

    static func nowMillis() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    /// Voice prints must never reach iCloud or device backups (CLAUDE.md rule 1): the folder is excluded
    /// before anything is read or written there.
    static func excludeFolderFromBackup() {
        var folder = file.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
    }

    /// Suggestions for the recording's speakers, and which speaker says each piece.
    static func recognize(_ diarization: RecordingDiarization, pieces: [TranscriptPiece], dimension: Int, diarizeMillis: Int) throws -> SpeakerSummary {
        let (db, note) = load(dimension: dimension)
        let suggestions = try db.suggest(clusters: diarization.voiceClusters)
        let pieceSpeakers: [Int?] = pieces.map { piece in
            SpeakerAttribution.shared.speakerOf(startSeconds: piece.startSeconds, endSeconds: piece.endSeconds, turns: diarization.turns)
                .map { Int($0.int32Value) }
        }
        return SpeakerSummary(
            labels: SpeakerLabels.shared.of(diarization: diarization, suggestions: suggestions, db: db),
            pieceSpeakers: pieceSpeakers,
            description: SpeakerLabels.shared.describe(diarization: diarization, suggestions: suggestions, db: db),
            diarizeMillis: diarizeMillis,
            databaseNote: note,
            recordingFile: RecordingSpeakersCodec.shared.encode(
                diarization: diarization, modelId: DiarizationSettings.shared.EMBEDDING_MODEL_ID
            )
        )
    }
}
