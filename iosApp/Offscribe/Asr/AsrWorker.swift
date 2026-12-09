import Foundation
import Shared

struct TranscriptionResult: Sendable, Equatable {
    let fileName: String
    /// Display name of the speech model that produced the result.
    let modelName: String
    let pieces: [TranscriptPiece]
    let audioSeconds: Double
    let loadMillis: Int?
    let decodeMillis: Int
    let peakMemoryMb: Int?
    /// Nil when speaker recognition was off or failed (`speakerError`).
    var speakers: SpeakerSummary? = nil
    var speakerError: String? = nil

    var realTimeFactor: Double { Double(decodeMillis) / 1000 / audioSeconds }
    var text: String {
        guard let speakers, speakers.pieceSpeakers.count == pieces.count else { return TranscriptPieces.withTimestamps(pieces) }
        return zip(pieces, speakers.pieceSpeakers)
            .filter { !$0.0.text.trimmingCharacters(in: .whitespaces).isEmpty }
            .map { piece, speaker in
                let label = speaker.map { "\(speakers.labels[$0]): " } ?? ""
                return "[\(TranscriptFormat.shared.timestamp(seconds: piece.startSeconds))] \(label)\(piece.text)"
            }
            .joined(separator: "\n")
    }
}

/// Owns the recognizer and the model folder. sherpa-onnx recognizers are not thread-safe and imports must
/// not race a decode, so both run here, one at a time.
actor AsrWorker {
    /// The selected model (E-022) and its folder. Changed with `select`, between transcriptions.
    private(set) var spec: ModelSpec
    private(set) var modelDir: URL
    private let fixedDir: Bool
    /// Id of the model whose files were last checked and found complete (hashes are the trust anchor).
    private var verifiedId: String?
    private var speechToText: SpeechToText?
    private var speakerDiarizer: SpeakerDiarizer?

    /// The one recognizer of the app, shared by the test screen and the recordings: the model is large.
    static let shared = AsrWorker(spec: .selected)

    /// `modelDir` only for tests: a fixed folder that `select` does not change.
    init(spec: ModelSpec, modelDir: URL? = nil) {
        self.spec = spec
        self.modelDir = modelDir ?? Self.defaultModelDir(for: spec)
        fixedDir = modelDir != nil
    }

    /// Switches to another model; the next transcription loads it. Also stores the choice.
    func select(_ newSpec: ModelSpec) {
        guard newSpec != spec else { return }
        ModelSpec.selected = newSpec
        spec = newSpec
        if !fixedDir { modelDir = Self.defaultModelDir(for: newSpec) }
        speechToText = nil
        verifiedId = nil
    }

    /// Ids of the models whose files are there (sizes only, no hashing), for the list of models.
    func installedIds() -> Set<String> {
        Set(ModelSpec.all.filter { model in
            let dir = Self.defaultModelDir(for: model)
            return model.files.allSatisfy { file in
                let size = (try? FileManager.default.attributesOfItem(atPath: dir.appendingPathComponent(file.name).path)[.size]) as? Int64
                return size == file.size
            }
        }.map(\.id))
    }

    /// Deletes the files of a model that is not selected.
    func delete(_ model: ModelSpec) throws {
        guard model != spec else { return }
        let dir = Self.defaultModelDir(for: model)
        if FileManager.default.fileExists(atPath: dir.path) { try FileManager.default.removeItem(at: dir) }
    }

    /// App-internal folder, removed with the app and kept out of iCloud/device backups.
    static func defaultModelDir(for spec: ModelSpec) -> URL {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        var models = support.appendingPathComponent("models", isDirectory: true)
        try? FileManager.default.createDirectory(at: models, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? models.setResourceValues(values)
        return models.appendingPathComponent(spec.id, isDirectory: true)
    }

    func check() -> ModelCheck {
        let result = ModelInstaller.check(spec, dir: modelDir)
        verifiedId = result == .ready ? spec.id : nil
        return result
    }

    /// True if the selected model is complete; hashes only once per selection.
    func isReady() -> Bool {
        verifiedId == spec.id || check() == .ready
    }

    func install(_ sources: [URL], progress: @escaping @Sendable (Double) -> Void) throws {
        speechToText = nil // the files underneath are about to be replaced
        verifiedId = nil
        try ModelInstaller.install(spec, sources: sources, target: modelDir, progress: progress)
    }

    /// Transcribes a recording of any length piece by piece (`LongFormTranscriber`).
    /// Stops with `CancellationError` at the next piece of audio when the calling task is cancelled.
    func transcribe(
        _ url: URL,
        recognizeSpeakers: Bool = true,
        stage: @escaping @Sendable (String) -> Void,
        progress: @escaping @Sendable (Double) -> Void = { _ in },
        piece: @escaping @Sendable (TranscriptPiece) -> Void
    ) throws -> TranscriptionResult {
        // The selection may have changed since the caller last checked (E-022): never load unchecked files.
        guard isReady() else {
            throw SpeechToTextError(message: "Das gewählte Sprachmodell fehlt oder ist unvollständig (Einstellungen → Sprachmodell)")
        }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }

        let clock = ContinuousClock()
        var loadMillis: Int?
        let stt: SpeechToText
        if let existing = speechToText {
            stt = existing
        } else {
            stage("Lade Modell …")
            let start = clock.now
            stt = try SpeechToText(spec: spec, dir: modelDir)
            loadMillis = (clock.now - start).millis
            speechToText = stt
        }

        // Speakers (E-013) from the same decoding pass. Without the model, transcription goes on without speakers.
        var speakerError: String?
        var diarizer: SpeakerDiarizer?
        if recognizeSpeakers {
            do {
                if speakerDiarizer == nil {
                    stage("Lade Sprechermodelle …")
                    speakerDiarizer = try SpeakerDiarizer(paths: try SpeakerModels.locate())
                }
                diarizer = speakerDiarizer
            } catch {
                speakerError = error.localizedDescription
            }
        }
        let longFormDiarizer = diarizer.map { d in
            LongFormDiarizer(diarizer: d) { at in stage("Erkenne Sprecher ab \(Int(at)) s …") }
        }

        let start = clock.now
        let transcriber = try LongFormTranscriber(stt: stt, onPiece: piece, onAudio: { samples in
            longFormDiarizer?.accept(samples)
        })
        var lastPercent = -1
        stage("Transkribiere …")
        try AudioFileReader.read(url, onProgress: { fraction in
            let percent = Int(fraction * 100)
            if percent != lastPercent {
                lastPercent = percent
                progress(fraction)
                stage("Transkribiere … \(percent) % (\(Int(transcriber.seconds)) s Audio)")
            }
        }, onChunk: { chunk in
            try Task.checkCancellation()
            try transcriber.accept(chunk)
        })
        stage("Transkribiere letzten Abschnitt …")
        let pieces = try transcriber.finish()
        var speakers: SpeakerSummary?
        if let longFormDiarizer, let diarizer {
            try Task.checkCancellation()
            stage("Erkenne Sprecher im letzten Abschnitt …")
            // A failing speaker step must not cost the transcript: note it and go on without speakers.
            do {
                speakers = try SpeakerStore.recognize(
                    try longFormDiarizer.finish(), pieces: pieces, dimension: diarizer.dimension,
                    diarizeMillis: longFormDiarizer.millis
                )
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                speakerError = "Sprechererkennung fehlgeschlagen: \(error.localizedDescription)"
            }
        }
        // Transcription time without speaker recognition, so the RTF stays comparable with the benchmark.
        let decodeMillis = (clock.now - start).millis - (longFormDiarizer?.millis ?? 0)
        return TranscriptionResult(
            fileName: url.lastPathComponent,
            modelName: spec.displayName,
            pieces: pieces,
            audioSeconds: transcriber.seconds,
            loadMillis: loadMillis,
            decodeMillis: decodeMillis,
            peakMemoryMb: Self.peakMemoryMb(),
            speakers: speakers,
            speakerError: speakerError
        )
    }

    /// Peak resident memory of the app process (`ru_maxrss`, bytes on Darwin); Android reports VmHWM.
    static func peakMemoryMb() -> Int? {
        var usage = rusage()
        guard getrusage(RUSAGE_SELF, &usage) == 0 else { return nil }
        return Int(usage.ru_maxrss) / 1_048_576
    }

    static var deviceDescription: String {
        var size = 0
        sysctlbyname("hw.machine", nil, &size, nil, 0)
        var machine = [UInt8](repeating: 0, count: max(size, 1))
        sysctlbyname("hw.machine", &machine, &size, nil, 0)
        let model = String(decoding: machine.prefix { $0 != 0 }, as: UTF8.self)
        let os = ProcessInfo.processInfo.operatingSystemVersion
        return "\(model), iOS \(os.majorVersion).\(os.minorVersion).\(os.patchVersion), " +
            "\(ProcessInfo.processInfo.activeProcessorCount) Kerne, \(SpeechToText.defaultThreads) Threads"
    }
}

extension Duration {
    var millis: Int { Int(components.seconds * 1000 + components.attoseconds / 1_000_000_000_000_000) }
}
