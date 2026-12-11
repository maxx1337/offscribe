import AVFoundation
import Shared

/// Where captured 16-kHz samples go: a WAV file (`WavFileWriter`) or memory (`SampleCollector`). Used on one queue only.
protocol SampleSink: AnyObject {
    var seconds: Double { get }
    func append(_ samples: [Float]) throws
    func finish() throws
}

extension WavFileWriter: SampleSink {}

/// Keeps captured samples in memory, up to `maxSeconds` (e.g. the own voice, E-028: never written to a file).
final class SampleCollector: SampleSink {
    private let rate: Int
    private let capacity: Int
    private(set) var samples: [Float] = []

    init(sampleRate: Int, maxSeconds: Int) {
        rate = sampleRate
        capacity = sampleRate * maxSeconds
        samples.reserveCapacity(capacity)
    }

    var seconds: Double { Double(samples.count) / Double(rate) }
    var isFull: Bool { samples.count >= capacity }

    func append(_ new: [Float]) throws {
        samples.append(contentsOf: new.prefix(max(0, capacity - samples.count)))
    }

    func finish() throws {}
}

/// Captures the microphone with AVAudioEngine and writes 16 kHz mono (the ASR format) to a WAV file or memory.
///
/// Deliberately not main-actor isolated: the tap runs on the audio thread, file writes on [queue]. A closure
/// written inside a `@MainActor` type would be main-actor isolated and trap when the audio thread calls it
/// (same reason as in `ContinuedProcessing`).
final class MicrophoneCapture: @unchecked Sendable {
    struct Update: Sendable {
        let seconds: Double
        /// Loudest sample of the last buffer, in dBFS.
        let levelDb: Double
    }

    private let engine = AVAudioEngine()
    private let queue = DispatchQueue(label: "de.offscribe.recorder", qos: .userInitiated)
    private let rate = Double(RecordingStore.sampleRate)
    // Set in start(), then only read on the audio thread.
    private var converter: AVAudioConverter?
    private var outputFormat: AVAudioFormat?
    private var onUpdate: (@Sendable (Update) -> Void)?
    // Only on [queue].
    private var writer: (any SampleSink)?
    private var failure: Error?
    private var paused = false

    /// `enhance`: noise reduction and level with the shared `AudioEnhancer` before writing (E-031).
    func start(url: URL, enhance: Bool, onUpdate: @escaping @Sendable (Update) -> Void) throws {
        let file = try WavFileWriter(url: url, sampleRate: RecordingStore.sampleRate)
        try start(sink: enhance ? EnhancingSink(file) : file, onUpdate: onUpdate)
    }

    /// Starts capturing into `sink`; it is only touched on the capture's own queue until `stop` returns.
    func start(sink writer: any SampleSink, onUpdate: @escaping @Sendable (Update) -> Void) throws {
        let input = engine.inputNode
        let inputFormat = input.outputFormat(forBus: 0)
        guard inputFormat.sampleRate > 0, inputFormat.channelCount > 0 else {
            throw SpeechToTextError(message: "Kein Mikrofon verfügbar")
        }
        guard let outputFormat = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: rate, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: inputFormat, to: outputFormat)
        else { throw SpeechToTextError(message: "Mikrofon-Format wird nicht unterstützt") }
        converter.downmix = true
        self.converter = converter
        self.outputFormat = outputFormat
        self.onUpdate = onUpdate

        queue.sync {
            self.writer = writer
            self.failure = nil
            self.paused = false
        }
        input.installTap(onBus: 0, bufferSize: 4096, format: inputFormat) { [weak self] buffer, _ in
            self?.process(buffer)
        }
        engine.prepare()
        do {
            try engine.start()
        } catch {
            input.removeTap(onBus: 0)
            queue.sync {
                try? self.writer?.finish()
                self.writer = nil
            }
            throw error
        }
    }

    /// Pause: the microphone stays open (so resuming works with the app in the background, where iOS would not let
    /// it start again), but nothing is written and the level shows silence. Takes effect for every buffer that is
    /// handed to the writer after this returns.
    func setPaused(_ paused: Bool) {
        queue.sync { self.paused = paused }
    }

    /// Stops the microphone and completes the file. Returns the recorded seconds.
    @discardableResult
    func stop() throws -> Double {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        return try queue.sync {
            defer { self.writer = nil }
            guard let writer else { return 0 }
            try writer.finish()
            if let failure { throw failure }
            return writer.seconds
        }
    }

    /// Audio thread: convert to 16 kHz mono, hand the samples to [queue].
    private func process(_ buffer: AVAudioPCMBuffer) {
        guard let converter, let outputFormat else { return }
        let ratio = rate / buffer.format.sampleRate
        let capacity = AVAudioFrameCount((Double(buffer.frameLength) * ratio).rounded(.up)) + 64
        guard let output = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: capacity) else { return }
        let source = OneShotInput(buffer)
        var error: NSError?
        // .noDataNow (not .endOfStream) keeps the converter's state for the next buffer.
        _ = converter.convert(to: output, error: &error) { _, status in
            guard let next = source.take() else {
                status.pointee = .noDataNow
                return nil
            }
            status.pointee = .haveData
            return next
        }
        guard output.frameLength > 0, let channel = output.floatChannelData?[0] else { return }
        let samples = Array(UnsafeBufferPointer(start: channel, count: Int(output.frameLength)))
        let peak = samples.reduce(Float(0)) { max($0, abs($1)) }
        let floor = AudioLevel.shared.FLOOR_DB
        let level = peak > 0 ? max(floor, min(0, 20 * log10(Double(peak)))) : floor
        let onUpdate = self.onUpdate
        queue.async { [self] in
            guard let writer, failure == nil else { return }
            if paused {
                onUpdate?(Update(seconds: writer.seconds, levelDb: AudioLevel.shared.FLOOR_DB))
                return
            }
            do {
                try writer.append(samples)
            } catch {
                failure = error
            }
            onUpdate?(Update(seconds: writer.seconds, levelDb: level))
        }
    }
}

/// Hands one buffer to the converter's input block, then reports "no data for now".
private final class OneShotInput: @unchecked Sendable {
    private var buffer: AVAudioPCMBuffer?
    init(_ buffer: AVAudioPCMBuffer) { self.buffer = buffer }

    func take() -> AVAudioPCMBuffer? {
        defer { buffer = nil }
        return buffer
    }
}
