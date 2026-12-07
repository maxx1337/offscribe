import Foundation
import Shared

/// Writes PCM 16 bit mono WAV while recording. The header (shared `Pcm16Wav`) is rewritten every few seconds
/// and at the end, so if the app ends while recording, at most the last seconds are lost
/// (`RecordingStore.repairHeader` fixes the rest). Not thread-safe: use from one queue.
final class WavFileWriter {
    private let handle: FileHandle
    private let sampleRate: Int32
    private(set) var dataBytes: Int64 = 0
    private var headerAt: Int64 = 0
    private var finished = false

    init(url: URL, sampleRate: Int32) throws {
        self.sampleRate = sampleRate
        guard FileManager.default.createFile(atPath: url.path, contents: Pcm16Wav.shared.header(sampleRate: sampleRate, dataBytes: 0).data) else {
            throw SpeechToTextError(message: "Audiodatei lässt sich nicht anlegen")
        }
        handle = try FileHandle(forWritingTo: url)
        try handle.seekToEnd()
    }

    var seconds: Double { Double(dataBytes) / 2 / Double(sampleRate) }

    /// Appends samples in [-1, 1] (clipped) as little-endian 16 bit.
    func append(_ samples: [Float]) throws {
        guard !samples.isEmpty else { return }
        var data = Data(count: samples.count * 2)
        data.withUnsafeMutableBytes { raw in
            let out = raw.bindMemory(to: Int16.self)
            for (i, sample) in samples.enumerated() {
                out[i] = Int16((max(-1, min(1, sample)) * 32767).rounded()).littleEndian
            }
        }
        try handle.write(contentsOf: data)
        dataBytes += Int64(data.count)
        if dataBytes - headerAt >= Int64(sampleRate) * 2 * 5 { try writeHeader() }
    }

    /// Final header, flushed to disk, file closed.
    func finish() throws {
        guard !finished else { return }
        finished = true
        defer { try? handle.close() }
        try writeHeader()
        try handle.synchronize()
    }

    private func writeHeader() throws {
        try handle.seek(toOffset: 0)
        try handle.write(contentsOf: Pcm16Wav.shared.header(sampleRate: sampleRate, dataBytes: dataBytes).data)
        try handle.seekToEnd()
        headerAt = dataBytes
    }
}
