import Foundation
import Shared

/// Where the speaker models are (E-013): pyannote segmentation and CAM++ inside the app (`speakers/` folder,
/// filled by scripts/fetch-sherpa-onnx-ios.sh and scripts/fetch-speaker-model.sh --ios). A build without CAM++
/// takes a copy from Application Support/models/speakers/. Every file is checked against `BundledModels` once.
enum SpeakerModels {
    struct Paths: Sendable {
        let segmentation: String
        let embedding: String
    }

    nonisolated(unsafe) private static var checked: Paths?
    private static let lock = NSLock()

    static var devDirectory: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("models/speakers", isDirectory: true)
    }

    static func locate() throws -> Paths {
        lock.lock()
        defer { lock.unlock() }
        if let checked { return checked }
        let seg = BundledModels.shared.PYANNOTE_SEGMENTATION
        let emb = BundledModels.shared.CAMPPLUS_ZH_EN
        guard let segURL = bundled(seg.name) else {
            throw SpeechToTextError(message: "Segmentierungsmodell fehlt in der App")
        }
        try verify(segURL, seg)
        let embURL = bundled(emb.name) ?? devDirectory.appendingPathComponent(emb.name)
        guard FileManager.default.fileExists(atPath: embURL.path) else {
            throw SpeechToTextError(message: "Sprechermodell fehlt. Diese Version enthält es nicht (siehe docs/sprechererkennung.md).")
        }
        try verify(embURL, emb)
        let paths = Paths(segmentation: segURL.path, embedding: embURL.path)
        checked = paths
        return paths
    }

    private static func bundled(_ name: String) -> URL? {
        let url = Bundle.main.bundleURL.appendingPathComponent("speakers/\(name)")
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    private static func verify(_ url: URL, _ expected: ModelFile) throws {
        let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? -1
        guard size == expected.size, try ModelInstaller.sha256(of: url) == expected.sha256 else {
            throw SpeechToTextError(message: "Sprechermodell \(expected.name) ist beschädigt oder falsch")
        }
    }
}

/// Speaker diarization with sherpa-onnx (C API): pyannote segmentation, CAM++ embeddings, FastClustering.
/// Same settings as Android (`DiarizationSettings`, values from the benchmark). Not thread-safe.
final class SpeakerDiarizer {
    static let defaultThreads: Int32 = 4
    private let rate = Int(DiarizationSettings.shared.SAMPLE_RATE)
    private let diarization: OpaquePointer
    private let extractor: OpaquePointer
    /// Length of an embedding (192 for CAM++).
    let dimension: Int

    init(paths: SpeakerModels.Paths, numThreads: Int32 = SpeakerDiarizer.defaultThreads) throws {
        var strings: [UnsafeMutablePointer<CChar>] = []
        defer { strings.forEach { free($0) } }
        func c(_ value: String) -> UnsafePointer<CChar> {
            let pointer = strdup(value)!
            strings.append(pointer)
            return UnsafePointer(pointer)
        }
        let settings = DiarizationSettings.shared
        var embedding = SherpaOnnxSpeakerEmbeddingExtractorConfig()
        embedding.model = c(paths.embedding)
        embedding.num_threads = numThreads
        embedding.debug = 0
        embedding.provider = c("cpu")

        var config = SherpaOnnxOfflineSpeakerDiarizationConfig()
        config.segmentation.pyannote.model = c(paths.segmentation)
        config.segmentation.num_threads = numThreads
        config.segmentation.debug = 0
        config.segmentation.provider = c("cpu")
        config.embedding = embedding
        config.clustering.num_clusters = -1
        config.clustering.threshold = settings.CLUSTER_THRESHOLD
        config.min_duration_on = settings.MIN_DURATION_ON
        config.min_duration_off = settings.MIN_DURATION_OFF

        guard let diarization = SherpaOnnxCreateOfflineSpeakerDiarization(&config) else {
            throw SpeechToTextError(message: "sherpa-onnx konnte die Sprechermodelle nicht laden")
        }
        guard let extractor = SherpaOnnxCreateSpeakerEmbeddingExtractor(&embedding) else {
            SherpaOnnxDestroyOfflineSpeakerDiarization(diarization)
            throw SpeechToTextError(message: "sherpa-onnx konnte das Sprechermodell nicht laden")
        }
        self.diarization = diarization
        self.extractor = extractor
        dimension = Int(SherpaOnnxSpeakerEmbeddingExtractorDim(extractor))
    }

    deinit {
        SherpaOnnxDestroyOfflineSpeakerDiarization(diarization)
        SherpaOnnxDestroySpeakerEmbeddingExtractor(extractor)
    }

    /// Diarizes 16-kHz audio of one chunk; turn times are relative to the chunk.
    /// Throws when the shared code rejects the result. Stops embedding early when the task is cancelled.
    func diarize(_ samples: [Float], offsetSeconds: Double) throws -> ChunkSpeakers {
        var turns: [SpeakerTurn] = []
        if !samples.isEmpty {
            let result = samples.withUnsafeBufferPointer { buffer in
                SherpaOnnxOfflineSpeakerDiarizationProcess(diarization, buffer.baseAddress, Int32(buffer.count))
            }
            if let result {
                let n = Int(SherpaOnnxOfflineSpeakerDiarizationResultGetNumSegments(result))
                if n > 0, let segments = SherpaOnnxOfflineSpeakerDiarizationResultSortByStartTime(result) {
                    for i in 0..<n {
                        let s = segments[i]
                        turns.append(SpeakerTurn(startSeconds: Double(s.start), endSeconds: Double(s.end), speaker: s.speaker))
                    }
                    SherpaOnnxOfflineSpeakerDiarizationDestroySegment(segments)
                }
                SherpaOnnxOfflineSpeakerDiarizationDestroyResult(result)
            }
        }
        return try ChunkSpeakers.Companion.shared.compute(offsetSeconds: offsetSeconds, turns: turns) { turn in
            if Task.isCancelled { return nil }
            let from = min(max(Int(turn.startSeconds * Double(self.rate)), 0), samples.count)
            let to = min(max(Int(turn.endSeconds * Double(self.rate)), from), samples.count)
            guard to > from else { return nil }
            let embedding = self.embed(Array(samples[from..<to]))
            // Empty when sherpa-onnx could not compute one; the shared code skips nil and unusable vectors.
            return embedding.isEmpty ? nil : Self.kotlin(embedding)
        }
    }

    /// Embedding of 16-kHz audio.
    func embed(_ samples: [Float]) -> [Float] {
        guard let stream = SherpaOnnxSpeakerEmbeddingExtractorCreateStream(extractor) else { return [] }
        defer { SherpaOnnxDestroyOnlineStream(stream) }
        samples.withUnsafeBufferPointer { buffer in
            SherpaOnnxOnlineStreamAcceptWaveform(stream, Int32(rate), buffer.baseAddress, Int32(buffer.count))
        }
        SherpaOnnxOnlineStreamInputFinished(stream)
        guard let pointer = SherpaOnnxSpeakerEmbeddingExtractorComputeEmbedding(extractor, stream) else { return [] }
        defer { SherpaOnnxSpeakerEmbeddingExtractorDestroyEmbedding(pointer) }
        return Array(UnsafeBufferPointer(start: pointer, count: dimension))
    }

    static func kotlin(_ values: [Float]) -> KotlinFloatArray {
        let array = KotlinFloatArray(size: Int32(values.count))
        for (i, v) in values.enumerated() { array.set(index: Int32(i), value: v) }
        return array
    }
}

/// Finds the speakers of a recording of any length, like `LongFormDiarizer` on Android: 16-kHz audio is
/// collected in chunks (`DiarizationSettings.CHUNK_SECONDS`), each chunk is diarized when full, and
/// `RecordingSpeakers` (shared code) joins the chunks' speakers. Not thread-safe.
final class LongFormDiarizer {
    private let diarizer: SpeakerDiarizer
    private let rate = Int(DiarizationSettings.shared.SAMPLE_RATE)
    private let chunkSamples: Int
    private let onChunk: (Double) -> Void
    private var chunk: [Float] = []
    private var offset = 0
    private let speakers = RecordingSpeakers()
    private(set) var millis = 0
    /// First error of a chunk; later audio is ignored and `finish` rethrows it.
    private var failure: Error?

    init(diarizer: SpeakerDiarizer, chunkSeconds: Int = Int(DiarizationSettings.shared.CHUNK_SECONDS), onChunk: @escaping (Double) -> Void = { _ in }) {
        self.diarizer = diarizer
        self.onChunk = onChunk
        chunkSamples = chunkSeconds * rate
        chunk.reserveCapacity(chunkSamples)
    }

    /// Never throws, so a speaker failure cannot stop the transcription; see `finish`.
    func accept(_ samples: [Float]) {
        guard failure == nil else { return }
        var pos = 0
        while pos < samples.count {
            let n = min(chunkSamples - chunk.count, samples.count - pos)
            chunk.append(contentsOf: samples[pos..<(pos + n)])
            pos += n
            if chunk.count == chunkSamples { process() }
            if failure != nil { return }
        }
    }

    /// Diarizes what is left. Throws the first error of any chunk, or `CancellationError`.
    func finish() throws -> RecordingDiarization {
        if !chunk.isEmpty && failure == nil { process() }
        if let failure { throw failure }
        return speakers.result()
    }

    private func process() {
        let start = Double(offset) / Double(rate)
        defer {
            offset += chunk.count
            chunk.removeAll(keepingCapacity: true)
        }
        if Task.isCancelled {
            failure = CancellationError()
            return
        }
        onChunk(start)
        let clock = ContinuousClock()
        let t0 = clock.now
        do {
            try speakers.add(chunk: diarizer.diarize(chunk, offsetSeconds: start))
        } catch {
            failure = Task.isCancelled ? CancellationError() : error
        }
        millis += (clock.now - t0).millis
    }
}
