import AVFoundation
import Shared

/// Ogg Opus files (Plaud recordings, voice messages) piece by piece. AVAudioFile cannot open Ogg, so the shared
/// `OggOpusDemuxer` reads the pages, AVAudioConverter decodes the Opus packets to 48 kHz, `OpusTrimmer` cuts
/// pre-skip and end padding, and a second converter makes 16 kHz mono of it.
enum OggOpusFileReader {
    private static let opusRate = 48_000.0
    /// Packets per decoder call: 50 × 20 ms = 1 s of audio.
    private static let packetsPerBatch = 50

    /// True if the file starts like an Ogg file ("OggS").
    static func isOgg(_ url: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        return (try? handle.read(upToCount: 4)) == Data("OggS".utf8)
    }

    /// True if [error] says the Ogg file holds no Opus stream (e.g. Ogg Vorbis).
    static func isNotOpus(_ error: Error) -> Bool {
        (error as NSError).userInfo["KotlinException"] is NotOpusException
    }

    /// Same contract as `AudioFileReader.read`: 16 kHz mono chunks in order, returns the duration in seconds.
    /// A broken file throws a German `SpeechToTextError`; an Ogg file without Opus the shared `NotOpusException`.
    static func read(
        _ url: URL,
        sampleRate: Double,
        onProgress: (Double) -> Void,
        onChunk: ([Float]) throws -> Void
    ) throws -> Double {
        do {
            return try decode(url, sampleRate: sampleRate, onProgress: onProgress, onChunk: onChunk)
        } catch where (error as NSError).userInfo["KotlinException"] is InvalidAudioException {
            throw SpeechToTextError(message: "Die Ogg-Opus-Datei ist beschädigt oder wird nicht unterstützt")
        }
    }

    private static func decode(
        _ url: URL,
        sampleRate: Double,
        onProgress: (Double) -> Void,
        onChunk: ([Float]) throws -> Void
    ) throws -> Double {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let totalBytes = Double(try handle.seekToEnd())
        try handle.seek(toOffset: 0)
        var bytesRead = 0.0
        var queuedBytes = 0.0

        let demuxer = OggOpusDemuxer()
        var queue: [OpusPacket] = []
        var exhausted = false
        func fill() throws {
            guard let data = try handle.read(upToCount: 64 * 1024), !data.isEmpty else {
                try demuxer.finish()
                exhausted = true
                return
            }
            bytesRead += Double(data.count)
            let packets = try demuxer.feed(bytes: KotlinByteArray(data: data))
            queue += packets
            queuedBytes += packets.reduce(0.0) { $0 + Double($1.data.size) }
        }

        while demuxer.head == nil && !exhausted { try fill() }
        guard let head = demuxer.head else { throw SpeechToTextError(message: "Die Datei enthält keine Opus-Tonspur") }
        while queue.isEmpty && !exhausted { try fill() }
        guard let first = queue.first else { throw SpeechToTextError(message: "Die Audiodatei ist leer") }

        let decoder = try OpusPacketDecoder(channels: Int(head.channels), framesPerPacket: Int(first.samples))
        let resampler = try MonoResampler(from: decoder.outputFormat, to: sampleRate)
        let trimmer = OpusTrimmer(demuxer: demuxer)
        var keptFrames = 0

        func deliver(_ decoded: AVAudioPCMBuffer) throws {
            let kept = try trimmer.keep(frames: Int32(decoded.frameLength))
            guard kept.count > 0 else { return }
            keptFrames += Int(kept.count)
            try resampler.push(decoded.slice(start: Int(kept.start), count: Int(kept.count)), onChunk: onChunk)
        }

        while true {
            while queue.count < packetsPerBatch && !exhausted { try fill() }
            if queue.isEmpty { break }
            let batch = Array(queue.prefix(packetsPerBatch))
            queue.removeFirst(batch.count)
            queuedBytes -= batch.reduce(0.0) { $0 + Double($1.data.size) }
            try deliver(try decoder.decode(batch))
            // Bytes up to the packets decoded so far; read-ahead does not count.
            if totalBytes > 0 { onProgress(min(1, (bytesRead - queuedBytes) / totalBytes)) }
        }
        if let rest = try decoder.flush() { try deliver(rest) }
        try resampler.finish(onChunk: onChunk)
        onProgress(1)
        return Double(keptFrames) / opusRate
    }
}

/// Opus packets → 48 kHz Float32 PCM with Apple's Opus decoder (AudioToolbox, iOS 11+).
private final class OpusPacketDecoder {
    let outputFormat: AVAudioFormat
    private let inputFormat: AVAudioFormat
    private let converter: AVAudioConverter
    private let framesPerPacket: Int

    init(channels: Int, framesPerPacket: Int) throws {
        var description = AudioStreamBasicDescription(
            mSampleRate: 48_000, mFormatID: kAudioFormatOpus, mFormatFlags: 0, mBytesPerPacket: 0,
            mFramesPerPacket: UInt32(framesPerPacket), mBytesPerFrame: 0, mChannelsPerFrame: UInt32(channels),
            mBitsPerChannel: 0, mReserved: 0
        )
        guard let input = AVAudioFormat(streamDescription: &description),
              let output = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 48_000,
                                         channels: AVAudioChannelCount(channels), interleaved: false),
              let converter = AVAudioConverter(from: input, to: output)
        else { throw SpeechToTextError(message: "Opus wird auf diesem Gerät nicht unterstützt") }
        inputFormat = input
        outputFormat = output
        self.converter = converter
        self.framesPerPacket = framesPerPacket
    }

    func decode(_ packets: [OpusPacket]) throws -> AVAudioPCMBuffer {
        let maxSize = packets.map { Int($0.data.size) }.max() ?? 0
        let compressed = AVAudioCompressedBuffer(
            format: inputFormat, packetCapacity: AVAudioPacketCount(packets.count), maximumPacketSize: maxSize
        )
        guard let descriptions = compressed.packetDescriptions else {
            throw SpeechToTextError(message: "Opus-Puffer ohne Paketbeschreibung")
        }
        let bytes = compressed.data.assumingMemoryBound(to: Int8.self)
        var offset = 0
        var frames = 0
        for (index, packet) in packets.enumerated() {
            let size = Int(packet.data.size)
            for i in 0..<size { bytes[offset + i] = packet.data.get(index: Int32(i)) }
            let samples = Int(packet.samples)
            descriptions[index] = AudioStreamPacketDescription(
                mStartOffset: Int64(offset),
                mVariableFramesInPacket: samples == framesPerPacket ? 0 : UInt32(samples),
                mDataByteSize: UInt32(size)
            )
            offset += size
            frames += samples
        }
        compressed.packetCount = AVAudioPacketCount(packets.count)
        compressed.byteLength = UInt32(offset)
        return try convert(compressed, frames: frames)
    }

    /// Whatever the decoder still holds at the end of the stream.
    func flush() throws -> AVAudioPCMBuffer? {
        let output = try convert(nil, frames: 5_760)
        return output.frameLength > 0 ? output : nil
    }

    private func convert(_ input: AVAudioCompressedBuffer?, frames: Int) throws -> AVAudioPCMBuffer {
        guard let output = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: AVAudioFrameCount(frames + 5_760)) else {
            throw SpeechToTextError(message: "Kein Speicher für dekodiertes Audio")
        }
        var pending = input
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, inputStatus in
            if let buffer = pending {
                pending = nil
                inputStatus.pointee = .haveData
                return buffer
            }
            inputStatus.pointee = input == nil ? .endOfStream : .noDataNow
            return nil
        }
        if status == .error { throw error ?? SpeechToTextError(message: "Opus lässt sich nicht dekodieren") }
        return output
    }
}

/// 48 kHz PCM (any channel count) → mono Float32 at the target rate, fed piece by piece.
private final class MonoResampler {
    private let converter: AVAudioConverter
    private let outputFormat: AVAudioFormat

    init(from input: AVAudioFormat, to sampleRate: Double) throws {
        guard let output = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: sampleRate, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: input, to: output)
        else { throw SpeechToTextError(message: "Audioformat wird nicht unterstützt") }
        converter.downmix = true
        self.converter = converter
        outputFormat = output
    }

    func push(_ buffer: AVAudioPCMBuffer, onChunk: ([Float]) throws -> Void) throws {
        try run(buffer, frames: Int(Double(buffer.frameLength) * outputFormat.sampleRate / buffer.format.sampleRate), onChunk: onChunk)
    }

    func finish(onChunk: ([Float]) throws -> Void) throws {
        try run(nil, frames: 0, onChunk: onChunk)
    }

    /// Converts [input] (nil = end of stream) and passes on everything the converter returns.
    private func run(_ input: AVAudioPCMBuffer?, frames: Int, onChunk: ([Float]) throws -> Void) throws {
        guard let output = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: AVAudioFrameCount(frames + 4_096)) else {
            throw SpeechToTextError(message: "Kein Speicher für Audio")
        }
        var pending = input
        while true {
            output.frameLength = 0
            var error: NSError?
            let status = converter.convert(to: output, error: &error) { _, inputStatus in
                if let buffer = pending {
                    pending = nil
                    inputStatus.pointee = .haveData
                    return buffer
                }
                inputStatus.pointee = input == nil ? .endOfStream : .noDataNow
                return nil
            }
            if status == .error { throw error ?? SpeechToTextError(message: "Audio lässt sich nicht umwandeln") }
            if output.frameLength > 0, let channel = output.floatChannelData?[0] {
                try onChunk(Array(UnsafeBufferPointer(start: channel, count: Int(output.frameLength))))
            }
            // .haveData: the output buffer was full, there may be more.
            if status != .haveData { break }
        }
    }
}

private extension AVAudioPCMBuffer {
    /// A copy of [count] frames from [start] on.
    func slice(start: Int, count: Int) -> AVAudioPCMBuffer {
        if start == 0 && count == Int(frameLength) { return self }
        let copy = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(count))!
        copy.frameLength = AVAudioFrameCount(count)
        for channel in 0..<Int(format.channelCount) {
            copy.floatChannelData![channel].update(from: floatChannelData![channel] + start, count: count)
        }
        return copy
    }
}
