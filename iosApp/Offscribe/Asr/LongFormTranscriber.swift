import Foundation
import Shared

/// One recognized piece of a long recording. `wordStarts`: start of each word in seconds from the start of the
/// recording, if the model gives token times (FastConformer, not Cohere); see `WordTiming` in the shared code.
struct TranscriptPiece: Sendable, Equatable {
    let startSeconds: Double
    let endSeconds: Double
    let text: String
    var wordStarts: [Double] = []
}

extension TranscriptPiece {
    init(_ segment: TranscriptSegment) {
        self.init(startSeconds: segment.startSeconds, endSeconds: segment.endSeconds, text: segment.text,
                  wordStarts: segment.wordStarts.map { $0.doubleValue })
    }

    /// The shared-code form, word times included.
    var segment: TranscriptSegment {
        TranscriptSegment(startSeconds: startSeconds, endSeconds: endSeconds, text: text,
                          wordStarts: wordStarts.map { KotlinDouble(value: $0) })
    }
}

enum TranscriptPieces {
    /// One line per piece with its start time, e.g. "[1:05] Los geht's." (format from the shared code).
    static func withTimestamps(_ pieces: [TranscriptPiece]) -> String {
        pieces.filter { !$0.text.trimmingCharacters(in: .whitespaces).isEmpty }
            .map { "[\(TranscriptFormat.shared.timestamp(seconds: $0.startSeconds))] \($0.text)" }
            .joined(separator: "\n")
    }

    static func plain(_ pieces: [TranscriptPiece]) -> String {
        pieces.map { $0.text.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: " ")
    }
}

/// Silero VAD from sherpa-onnx (C API). Expects 16 kHz audio.
final class VoiceActivityDetector {
    private let vad: OpaquePointer

    init(modelPath: String) throws {
        let settings = LongFormSettings.shared
        let model = strdup(modelPath)!
        let provider = strdup("cpu")!
        defer {
            free(model)
            free(provider)
        }
        var config = SherpaOnnxVadModelConfig()
        config.silero_vad.model = UnsafePointer(model)
        config.silero_vad.threshold = settings.VAD_THRESHOLD
        config.silero_vad.min_silence_duration = settings.MIN_SILENCE_SECONDS
        config.silero_vad.min_speech_duration = settings.MIN_SPEECH_SECONDS
        config.silero_vad.window_size = settings.VAD_WINDOW_SIZE
        config.silero_vad.max_speech_duration = settings.MAX_SPEECH_SECONDS
        config.sample_rate = settings.SAMPLE_RATE
        config.num_threads = 1
        config.provider = UnsafePointer(provider)
        config.debug = 0
        guard let vad = SherpaOnnxCreateVoiceActivityDetector(&config, settings.VAD_BUFFER_SECONDS) else {
            throw SpeechToTextError(message: "sherpa-onnx konnte das VAD-Modell nicht laden")
        }
        self.vad = vad
    }

    deinit {
        SherpaOnnxDestroyVoiceActivityDetector(vad)
    }

    func accept(_ samples: [Float]) {
        samples.withUnsafeBufferPointer { buffer in
            SherpaOnnxVoiceActivityDetectorAcceptWaveform(vad, buffer.baseAddress, Int32(buffer.count))
        }
    }

    func flush() {
        SherpaOnnxVoiceActivityDetectorFlush(vad)
    }

    /// Speech segments found so far: start (sample index since the first sample) and length.
    func popSegments() -> [(start: Int64, length: Int64)] {
        var segments: [(start: Int64, length: Int64)] = []
        while SherpaOnnxVoiceActivityDetectorEmpty(vad) == 0 {
            if let segment = SherpaOnnxVoiceActivityDetectorFront(vad) {
                segments.append((Int64(segment.pointee.start), Int64(segment.pointee.n)))
                SherpaOnnxDestroySpeechSegment(segment)
            }
            SherpaOnnxVoiceActivityDetectorPop(vad)
        }
        return segments
    }

    /// Path of the VAD model inside the app, after checking it against `BundledModels.SILERO_VAD`.
    static func bundledModelPath() throws -> String {
        let expected = BundledModels.shared.SILERO_VAD
        guard let url = Bundle.main.url(forResource: "silero_vad", withExtension: "onnx") else {
            throw SpeechToTextError(message: "VAD-Modell fehlt in der App")
        }
        guard try ModelInstaller.sha256(of: url) == expected.sha256 else {
            throw SpeechToTextError(message: "Eingebautes VAD-Modell ist beschädigt")
        }
        return url.path
    }
}

/// Transcribes recordings of any length, like `LongFormTranscriber` on Android: Silero VAD cuts the 16 kHz audio
/// at pauses (pieces of at most `LongFormSettings.MAX_SPEECH_SECONDS`), each piece plus a little context
/// (`SegmentPlanner`, shared code) goes to the recognizer on its own. Only audio still needed is kept.
///
/// Feed 16 kHz mono audio in order with `accept`, then call `finish`. Not thread-safe.
final class LongFormTranscriber {
    private let rate = Int(LongFormSettings.shared.SAMPLE_RATE)
    private let windowSize = Int(LongFormSettings.shared.VAD_WINDOW_SIZE)
    private let stt: SpeechToText
    private let vad: VoiceActivityDetector
    private let planner: SegmentPlanner
    private let onPiece: (TranscriptPiece) -> Void
    private let onAudio: ([Float]) -> Void

    private var history: [Float] = []
    private var historyStart: Int64 = 0
    private var window: [Float] = []
    private(set) var totalSamples: Int64 = 0
    private(set) var pieces: [TranscriptPiece] = []

    var seconds: Double { Double(totalSamples) / Double(rate) }

    /// `onAudio` gets every 16-kHz sample in order, e.g. for speaker diarization from the same pass.
    init(
        stt: SpeechToText,
        onPiece: @escaping (TranscriptPiece) -> Void = { _ in },
        onAudio: @escaping ([Float]) -> Void = { _ in }
    ) throws {
        self.stt = stt
        planner = SegmentPlanner(padding: stt.paddingSamples)
        self.onPiece = onPiece
        self.onAudio = onAudio
        vad = try VoiceActivityDetector(modelPath: try VoiceActivityDetector.bundledModelPath())
        window.reserveCapacity(windowSize)
    }

    func accept(_ samples: [Float]) throws {
        if !samples.isEmpty { onAudio(samples) }
        history.append(contentsOf: samples)
        totalSamples += Int64(samples.count)
        var pos = 0
        while pos < samples.count {
            let n = min(windowSize - window.count, samples.count - pos)
            window.append(contentsOf: samples[pos..<(pos + n)])
            pos += n
            if window.count == windowSize {
                vad.accept(window)
                window.removeAll(keepingCapacity: true)
                try drain()
            }
        }
    }

    func finish() throws -> [TranscriptPiece] {
        if !window.isEmpty {
            vad.accept(window)
            window.removeAll()
        }
        vad.flush()
        try drain()
        if let range = planner.finish(totalSamples: totalSamples) {
            try recognize(range)
        }
        return pieces
    }

    private func drain() throws {
        for segment in vad.popSegments() where segment.length > 0 {
            if let range = planner.add(start: segment.start, length: segment.length) {
                try recognize(range)
            }
        }
        trimHistory()
    }

    private func recognize(_ range: SampleRange) throws {
        let from = max(range.start, historyStart)
        let to = min(range.end, historyStart + Int64(history.count))
        guard to > from else { return }
        let samples = Array(history[Int(from - historyStart)..<Int(to - historyStart)])
        let recognized = try stt.transcribeTimed(MonoAudio(samples: samples, sampleRate: Int32(rate)))
        let offset = Double(from) / Double(rate)
        let piece = TranscriptPiece(
            startSeconds: Double(range.start) / Double(rate),
            endSeconds: Double(range.end) / Double(rate),
            text: recognized.text,
            wordStarts: recognized.wordStarts.map { $0 + offset }
        )
        pieces.append(piece)
        onPiece(piece)
    }

    /// Drops audio no future piece can need (see the Android version for the reasoning).
    private func trimHistory() {
        let margin = Int64((LongFormSettings.shared.MAX_SPEECH_SECONDS + 10) * Float(rate))
        let keepFrom = planner.hasPending ? planner.keepFrom : max(planner.keepFrom, totalSamples - margin)
        let drop = Int(min(max(keepFrom - historyStart, 0), Int64(history.count)))
        if drop > 0 {
            history.removeFirst(drop)
            historyStart += Int64(drop)
        }
    }
}
