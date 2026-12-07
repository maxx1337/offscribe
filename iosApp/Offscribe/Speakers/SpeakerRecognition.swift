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
}

/// The speaker database file (E-011): Application Support, excluded from backups, never sent anywhere.
/// Only read here; it is written once the speaker screen can confirm suggestions (roadmap Phase 3).
enum SpeakerStore {
    static var file: URL {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return support.appendingPathComponent("speakers/\(DiarizationSettings.shared.EMBEDDING_MODEL_ID).ofspk")
    }

    static func load(dimension: Int) -> (SpeakerDatabase, String?) {
        let modelId = DiarizationSettings.shared.EMBEDDING_MODEL_ID
        let empty = SpeakerDatabase(embeddingModelId: modelId, dimension: Int32(dimension))
        excludeFolderFromBackup()
        guard let data = try? Data(contentsOf: file) else { return (empty, nil) }
        let bytes = KotlinByteArray(size: Int32(data.count))
        for (i, b) in data.enumerated() { bytes.set(index: Int32(i), value: Int8(bitPattern: b)) }
        do {
            let db = try SpeakerDatabaseCodec.shared.decode(data: bytes)
            guard db.embeddingModelId == modelId, Int(db.dimension) == dimension else {
                return (empty, "Sprecher-Datenbank gehört zu einem anderen Modell (\(db.embeddingModelId))")
            }
            return (db, nil)
        } catch {
            return (empty, "Sprecher-Datenbank unlesbar: \(error.localizedDescription)")
        }
    }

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
            databaseNote: note
        )
    }
}
