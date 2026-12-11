import Foundation
import Shared

/// Joins recordings into one and splits them again (E-033, shared `RecordingMerge`). The joined recording is built
/// in a temporary folder and moved into the recordings in one step; the parts stay untouched. Runs off the main
/// thread; nothing goes over the network.
enum RecordingJoiner {
    struct Part: Sendable {
        let id: String
        let durationSeconds: Double
    }

    static var tempRoot: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("verbinden", isDirectory: true)
    }

    /// Leftovers of a join the app did not finish.
    static func clearTemp() {
        try? FileManager.default.removeItem(at: tempRoot)
    }

    /// Joins [parts] in this order into a new recording titled [title]. Returns the new id and whether it still has
    /// to be transcribed (not every part had a transcript).
    static func join(
        _ parts: [Part], title: String, store: RecordingStore, progress: @escaping @Sendable (Double) -> Void
    ) throws -> (id: String, needsTranscription: Bool) {
        let infos = try parts.map { part -> RecordingInfo in
            guard let info = store.info(part.id) else { throw SpeechToTextError(message: "Eine Aufnahme gibt es nicht mehr") }
            return info
        }
        let hidden = store.hiddenIds()
        let notReady = try parts.contains { part in
            !FileManager.default.fileExists(atPath: try store.audioURL(part.id).path)
        }
        if let problem = RecordingMerge.shared.problem(
            count: Int32(parts.count),
            joined: infos.contains { $0.source == .joined || hidden.contains($0.id) },
            notReady: notReady, busy: false
        ) {
            throw SpeechToTextError(message: problem)
        }
        let total = parts.reduce(0) { $0 + $1.durationSeconds }
        if let blocked = StorageCheck.shared.beforeJoin(freeBytes: UserErrors.freeBytes(), durationSeconds: total) as? StorageVerdict.Blocked {
            throw SpeechToTextError(message: blocked.message)
        }

        let now = Date()
        let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: now)
        let id = RecordingFiles.shared.createId(
            year: Int32(c.year ?? 2000), month: Int32(c.month ?? 1), day: Int32(c.day ?? 1),
            hour: Int32(c.hour ?? 0), minute: Int32(c.minute ?? 0), second: Int32(c.second ?? 0)
        )
        let work = tempRoot.appendingPathComponent(id, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: work) }
        try? FileManager.default.removeItem(at: work)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)

        // Every part through the same reader as the transcription (16 kHz mono), so the transcript times still fit.
        let rate = RecordingStore.sampleRate
        let writer = try WavFileWriter(url: work.appendingPathComponent(RecordingFiles.shared.AUDIO), sampleRate: rate)
        var counts: [Int64] = []
        var checkedAt: Int64 = 0
        do {
            for part in parts {
                let before = writer.dataBytes
                try AudioFileReader.read(try store.audioURL(part.id), sampleRate: Double(rate)) { samples in
                    try Task.checkCancellation()
                    try writer.append(samples)
                    if total > 0 { progress(min(1, writer.seconds / total)) }
                    if writer.dataBytes - checkedAt >= Int64(rate) * 2 * 30 {
                        checkedAt = writer.dataBytes
                        if StorageCheck.shared.mustStopImport(freeBytes: UserErrors.freeBytes()) {
                            throw SpeechToTextError(message: "Verbinden abgebrochen: Der Speicher ist fast voll.")
                        }
                    }
                }
                counts.append((writer.dataBytes - before) / 2)
            }
            try writer.finish()
        } catch {
            try? writer.finish()
            throw error
        }
        guard writer.dataBytes > 0 else { throw SpeechToTextError(message: "Die Aufnahmen enthalten keinen Ton") }

        let sources = try zip(parts, infos).enumerated().map { index, pair -> MergeSource in
            let dir = try store.dir(pair.0.id)
            func text(_ name: String) -> String? { try? String(contentsOf: dir.appendingPathComponent(name), encoding: .utf8) }
            return MergeSource(
                info: pair.1, sampleCount: counts[index],
                transcript: text(RecordingFiles.shared.TRANSCRIPT),
                transcriptOriginal: text(RecordingFiles.shared.TRANSCRIPT_ORIGINAL),
                // Under the speaker lock: a decision on the same recording may be saved right now.
                speakers: SpeakerStore.loadRecordingText(dir),
                marks: text(RecordingFiles.shared.MARKS)
            )
        }
        let start = infos.map(\.startedAtMillis).min() ?? Int64(now.timeIntervalSince1970 * 1000)
        let result = try RecordingMerge.shared.merge(id: id, title: title, startedAtMillis: start, sources: sources)
        for file in result.files {
            try Data(file.content.utf8).write(to: work.appendingPathComponent(file.name), options: .atomic)
        }
        try Task.checkCancellation()
        try store.adopt(work, as: id)
        return (id, result.needsTranscription)
    }

    /// Splits joined recording [id] into its parts again: corrections and speaker decisions go back into the parts
    /// (`RecordingMerge.split`), then the joined recording is deleted and the parts show up again.
    static func split(_ id: String, store: RecordingStore) throws {
        let dir = try store.dir(id)
        let parts = store.parts(id)
        guard !parts.isEmpty else { throw SpeechToTextError(message: "Die Teile dieser Aufnahme sind nicht lesbar") }
        func text(_ folder: URL, _ name: String) -> String? {
            try? String(contentsOf: folder.appendingPathComponent(name), encoding: .utf8)
        }
        // The speaker lock keeps a speaker decision from landing between reading and writing.
        try SpeakerStore.locked {
            let present = parts.filter { part in
                (try? store.dir(part.id)).map { FileManager.default.fileExists(atPath: $0.path) } ?? false
            }
            let sources = try present.map { part -> SplitSource in
                let folder = try store.dir(part.id)
                return SplitSource(
                    transcript: text(folder, RecordingFiles.shared.TRANSCRIPT),
                    transcriptOriginal: text(folder, RecordingFiles.shared.TRANSCRIPT_ORIGINAL),
                    speakers: text(folder, RecordingFiles.shared.SPEAKERS)
                )
            }
            let files = RecordingMerge.shared.split(
                parts: present, joinedTranscript: text(dir, RecordingFiles.shared.TRANSCRIPT),
                joinedSpeakers: text(dir, RecordingFiles.shared.SPEAKERS), sources: sources
            )
            for (index, part) in present.enumerated() {
                let folder = try store.dir(part.id)
                // The original first: a crash in between then never loses the recognized version.
                let original = RecordingFiles.shared.TRANSCRIPT_ORIGINAL
                let ordered = files[index].sorted { $0.name == original && $1.name != original }
                for file in ordered {
                    try Data(file.content.utf8).write(to: folder.appendingPathComponent(file.name), options: .atomic)
                }
            }
        }
        try FileManager.default.removeItem(at: dir)
    }

    /// Deletes joined recording [id] and its parts. The joined one goes first: a crash leaves parts, never a gap.
    static func deleteWithParts(_ id: String, store: RecordingStore) throws {
        let parts = store.parts(id)
        try store.delete(id)
        for part in parts { try? store.delete(part.id) }
    }
}
