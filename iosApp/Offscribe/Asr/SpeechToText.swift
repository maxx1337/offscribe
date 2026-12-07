import Foundation
import Shared

struct SpeechToTextError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// Offline speech recognition with sherpa-onnx (C API), entirely on the device. Counterpart of
/// `SpeechToText` in the Android app, same settings.
///
/// Not thread-safe: use one instance from one thread or actor (see `AsrWorker`).
/// `transcribe` decodes its input in one pass (memory grows with length); recordings go through
/// `LongFormTranscriber`, which hands over pieces of at most ~21 s. `maxSeconds` guards direct calls.
final class SpeechToText {
    static let defaultThreads: Int32 = 4
    static let maxSeconds: Double = 300

    private let recognizer: OpaquePointer

    init(spec: ModelSpec, dir: URL, numThreads: Int32 = SpeechToText.defaultThreads) throws {
        // The config holds C strings; keep them alive until the recognizer has copied them.
        var strings: [UnsafeMutablePointer<CChar>] = []
        defer { strings.forEach { free($0) } }
        func c(_ value: String) -> UnsafePointer<CChar> {
            let pointer = strdup(value)!
            strings.append(pointer)
            return UnsafePointer(pointer)
        }
        func path(_ name: String) -> UnsafePointer<CChar> { c(dir.appendingPathComponent(name).path) }

        var config = SherpaOnnxOfflineRecognizerConfig()
        config.feat_config.sample_rate = 16000
        config.feat_config.feature_dim = 80
        config.model_config.transducer.encoder = path(spec.encoder)
        config.model_config.transducer.decoder = path(spec.decoder)
        config.model_config.transducer.joiner = path(spec.joiner)
        config.model_config.tokens = path(spec.tokens)
        config.model_config.num_threads = numThreads
        config.model_config.provider = c("cpu")
        config.model_config.model_type = c(spec.modelType)
        config.model_config.debug = 0
        config.decoding_method = c("greedy_search")

        guard let recognizer = SherpaOnnxCreateOfflineRecognizer(&config) else {
            throw SpeechToTextError(message: "sherpa-onnx konnte das Modell nicht laden")
        }
        self.recognizer = recognizer
    }

    deinit {
        SherpaOnnxDestroyOfflineRecognizer(recognizer)
    }

    /// Transcribes mono audio at any sample rate (sherpa-onnx resamples to 16 kHz).
    func transcribe(_ audio: MonoAudio) throws -> String {
        guard audio.seconds <= Self.maxSeconds else {
            throw SpeechToTextError(
                message: "Audio ist \(Int(audio.seconds)) s lang, der Test verarbeitet höchstens \(Int(Self.maxSeconds)) s am Stück"
            )
        }
        guard let stream = SherpaOnnxCreateOfflineStream(recognizer) else {
            throw SpeechToTextError(message: "sherpa-onnx: kein Stream")
        }
        defer { SherpaOnnxDestroyOfflineStream(stream) }
        audio.samples.withUnsafeBufferPointer { buffer in
            SherpaOnnxAcceptWaveformOffline(stream, audio.sampleRate, buffer.baseAddress, Int32(buffer.count))
        }
        SherpaOnnxDecodeOfflineStream(recognizer, stream)
        guard let result = SherpaOnnxGetOfflineStreamResult(stream) else { return "" }
        defer { SherpaOnnxDestroyOfflineRecognizerResult(result) }
        let text = result.pointee.text.map { String(cString: $0) } ?? ""
        return TranscriptText.shared.normalize(text: text)
    }
}
