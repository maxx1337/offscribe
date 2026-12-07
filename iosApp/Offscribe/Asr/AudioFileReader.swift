import AVFoundation

/// Reads any audio file AVFoundation understands (WAV, M4A, MP3, …) and Ogg Opus (Plaud recordings,
/// `OggOpusFileReader`) piece by piece and converts it to 16 kHz mono floats, so an hour-long recording never has
/// to be in memory as a whole.
enum AudioFileReader {
    /// Calls [onChunk] with 16 kHz mono samples in order and [onProgress] with the share read (0…1).
    /// Returns the file's duration in seconds.
    @discardableResult
    static func read(
        _ url: URL,
        sampleRate: Double = 16_000,
        onProgress: (Double) -> Void = { _ in },
        onChunk: ([Float]) throws -> Void
    ) throws -> Double {
        if OggOpusFileReader.isOgg(url) {
            do {
                return try OggOpusFileReader.read(url, sampleRate: sampleRate, onProgress: onProgress, onChunk: onChunk)
            } catch where OggOpusFileReader.isNotOpus(error) {
                // Ogg without Opus (e.g. Vorbis): nothing delivered yet, let AVAudioFile try.
            }
        }
        let file = try AVAudioFile(forReading: url)
        let inputFormat = file.processingFormat
        guard file.length > 0 else { throw SpeechToTextError(message: "Die Audiodatei ist leer") }
        guard let outputFormat = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: sampleRate, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: inputFormat, to: outputFormat),
              let output = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: AVAudioFrameCount(sampleRate))
        else { throw SpeechToTextError(message: "Audioformat wird nicht unterstützt") }
        converter.downmix = true
        let source = try ConverterSource(file: file)

        while true {
            output.frameLength = 0
            var error: NSError?
            let status = converter.convert(to: output, error: &error) { _, inputStatus in
                source.next(inputStatus)
            }
            if let readError = source.error { throw readError }
            if status == .error { throw error ?? SpeechToTextError(message: "Audio lässt sich nicht umwandeln") }
            if output.frameLength > 0, let channel = output.floatChannelData?[0] {
                try onChunk(Array(UnsafeBufferPointer(start: channel, count: Int(output.frameLength))))
                onProgress(min(1, Double(source.framesRead) / Double(file.length)))
            }
            if status == .endOfStream || (status == .inputRanDry && source.finished) { break }
        }
        return Double(file.length) / inputFormat.sampleRate
    }
}

/// Feeds the converter from the file. A class so the converter's input block can share it.
private final class ConverterSource: @unchecked Sendable {
    private let file: AVAudioFile
    private let buffer: AVAudioPCMBuffer
    private(set) var framesRead: AVAudioFramePosition = 0
    private(set) var finished = false
    private(set) var error: Error?

    init(file: AVAudioFile) throws {
        self.file = file
        guard let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 32_768) else {
            throw SpeechToTextError(message: "Audioformat wird nicht unterstützt")
        }
        self.buffer = buffer
    }

    func next(_ status: UnsafeMutablePointer<AVAudioConverterInputStatus>) -> AVAudioBuffer? {
        if finished {
            status.pointee = .endOfStream
            return nil
        }
        do {
            try file.read(into: buffer, frameCount: buffer.frameCapacity)
        } catch {
            if framesRead < file.length { self.error = error } // some versions throw at the end of the file
            buffer.frameLength = 0
        }
        if buffer.frameLength == 0 {
            finished = true
            status.pointee = .endOfStream
            return nil
        }
        framesRead += AVAudioFramePosition(buffer.frameLength)
        status.pointee = .haveData
        return buffer
    }
}
