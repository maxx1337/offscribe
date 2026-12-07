import Foundation

struct TranscriptionResult: Sendable, Equatable {
    let fileName: String
    let pieces: [TranscriptPiece]
    let audioSeconds: Double
    let loadMillis: Int?
    let decodeMillis: Int
    let peakMemoryMb: Int?

    var realTimeFactor: Double { Double(decodeMillis) / 1000 / audioSeconds }
    var text: String { TranscriptPieces.withTimestamps(pieces) }
}

/// Owns the recognizer and the model folder. sherpa-onnx recognizers are not thread-safe and imports must
/// not race a decode, so both run here, one at a time.
actor AsrWorker {
    let spec: ModelSpec
    let modelDir: URL
    private var speechToText: SpeechToText?

    /// The one recognizer of the app, shared by the test screen and the recordings: the model is large.
    static let shared = AsrWorker(spec: .fastConformerDe, modelDir: defaultModelDir(for: .fastConformerDe))

    init(spec: ModelSpec, modelDir: URL) {
        self.spec = spec
        self.modelDir = modelDir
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
        ModelInstaller.check(spec, dir: modelDir)
    }

    func install(_ sources: [URL], progress: @escaping @Sendable (Double) -> Void) throws {
        speechToText = nil // the files underneath are about to be replaced
        try ModelInstaller.install(spec, sources: sources, target: modelDir, progress: progress)
    }

    /// Transcribes a recording of any length piece by piece (`LongFormTranscriber`).
    /// Stops with `CancellationError` at the next piece of audio when the calling task is cancelled.
    func transcribe(
        _ url: URL,
        stage: @escaping @Sendable (String) -> Void,
        progress: @escaping @Sendable (Double) -> Void = { _ in },
        piece: @escaping @Sendable (TranscriptPiece) -> Void
    ) throws -> TranscriptionResult {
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

        let start = clock.now
        let transcriber = try LongFormTranscriber(stt: stt, onPiece: piece)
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
        let decodeMillis = (clock.now - start).millis
        return TranscriptionResult(
            fileName: url.lastPathComponent,
            pieces: pieces,
            audioSeconds: transcriber.seconds,
            loadMillis: loadMillis,
            decodeMillis: decodeMillis,
            peakMemoryMb: Self.peakMemoryMb()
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
