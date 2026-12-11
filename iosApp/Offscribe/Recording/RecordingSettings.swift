import Foundation
import Shared

/// Settings for recordings with the iPhone microphone. Noise reduction: `AudioEnhancer` (high-pass, noise
/// reduction, level) while recording, E-031. On by default; takes effect with the next recording.
enum RecordingSettings {
    static let noiseReductionKey = "rauschunterdrueckung"

    static var noiseReduction: Bool {
        UserDefaults.standard.object(forKey: noiseReductionKey) as? Bool ?? true
    }
}

/// Runs the samples through the shared `AudioEnhancer` before they reach `inner` (E-031). Used on the capture's
/// queue only, like every `SampleSink`. The enhancer holds back up to 32 ms; `finish` writes them.
final class EnhancingSink: SampleSink {
    private let inner: any SampleSink
    private let enhancer = AudioEnhancer(sampleRate: RecordingStore.sampleRate, maxReductionDb: AudioEnhancer.companion.DEFAULT_REDUCTION_DB, level: true)

    init(_ inner: any SampleSink) {
        self.inner = inner
    }

    var seconds: Double { inner.seconds }

    func append(_ samples: [Float]) throws {
        guard !samples.isEmpty else { return }
        let input = KotlinFloatArray(size: Int32(samples.count))
        for (i, v) in samples.enumerated() { input.set(index: Int32(i), value: v) }
        try write(enhancer.process(input: input, count: input.size))
    }

    /// Completes `inner` even if writing the held-back samples fails (e.g. the disk is full), then reports that error.
    func finish() throws {
        var flushError: Error?
        do {
            try write(enhancer.flush())
        } catch {
            flushError = error
        }
        try inner.finish()
        if let flushError { throw flushError }
    }

    private func write(_ output: KotlinFloatArray) throws {
        let n = Int(output.size)
        guard n > 0 else { return }
        var samples = [Float](repeating: 0, count: n)
        for i in 0..<n { samples[i] = output.get(index: Int32(i)) }
        try inner.append(samples)
    }
}
